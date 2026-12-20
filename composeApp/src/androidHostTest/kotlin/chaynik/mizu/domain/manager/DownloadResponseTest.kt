package chaynik.mizu.domain.manager

import com.sun.net.httpserver.HttpServer
import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.onDownload
import io.ktor.client.request.prepareGet
import io.ktor.utils.io.readByte
import io.ktor.utils.io.toByteArray
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse

class DownloadResponseTest {
	@Test fun subsonicDownloadNeverRequestsAnEstimatedContentLength() = runBlocking {
		val query = AtomicReference<String?>()
		val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
		server.createContext("/audio") { exchange ->
			query.set(exchange.requestURI.rawQuery)
			exchange.responseHeaders.set("Content-Type", "audio/mpeg")
			exchange.sendResponseHeaders(200, 1)
			exchange.responseBody.use { it.write(42) }
		}
		server.start()
		try {
			HttpClient(OkHttp).use { client ->
				client.prepareAudioDownload("http://127.0.0.1:${server.address.port}/audio") { _, _ -> }
					.saveAudioTo { assertEquals(42.toByte(), it.readByte()) }
			}
			assertEquals(null, query.get())
		} finally {
			server.stop(0)
		}
	}

	@Test fun unauthorizedResponseNeverReachesStorage() = runBlocking {
		withResponse(401, "text/html") { url, client ->
			var written = false
			assertFails { client.prepareGet(url).saveAudioTo { written = true } }
			assertFalse(written)
		}
	}

	@Test fun subsonicErrorEnvelopeNeverReachesStorage() = runBlocking {
		withResponse(200, "application/json") { url, client ->
			var written = false
			assertFails { client.prepareGet(url).saveAudioTo { written = true } }
			assertFalse(written)
		}
	}

	@Test fun audioBodyIsStreamedToStorage() = runBlocking {
		withResponse(200, "audio/mpeg") { url, client ->
			client.prepareGet(url).saveAudioTo { assertEquals(42.toByte(), it.readByte()) }
		}
	}

	@Test fun decodedAudioIsNotComparedWithItsCompressedWireLength() = runBlocking {
		val audio = ByteArray(500) { 42 }
		val compressed = ByteArrayOutputStream().also { bytes ->
			GZIPOutputStream(bytes).use { it.write(audio) }
		}.toByteArray()
		withResponse(200, "audio/mpeg", compressed, contentEncoding = "gzip") { url, client ->
			client.prepareGet(url) { onDownload { _, _ -> } }.saveAudioTo {
				assertContentEquals(audio, it.toByteArray())
			}
		}
	}

	@Test fun oggApplicationMimeIsAccepted() = runBlocking {
		withResponse(200, "application/ogg", "OggS\u0000audio".encodeToByteArray()) { url, client ->
			client.prepareGet(url).saveAudioTo { assertEquals('O'.code.toByte(), it.readByte()) }
		}
	}

	@Test fun genericMimeAcceptsRecognizedAudio() = runBlocking {
		withResponse(200, "application/octet-stream", "fLaCpayload".encodeToByteArray()) { url, client ->
			client.prepareGet(url).saveAudioTo { assertEquals('f'.code.toByte(), it.readByte()) }
		}
	}

	@Test fun missingMimeAcceptsRecognizedAudio() = runBlocking {
		withResponse(200, null, "ID3payload".encodeToByteArray()) { url, client ->
			client.prepareGet(url).saveAudioTo { assertEquals('I'.code.toByte(), it.readByte()) }
		}
	}

	@Test fun genericMimeRejectsDisguisedErrors() = runBlocking {
		for (body in listOf("{\"subsonic-response\":{\"status\":\"failed\"}}", "<html>login</html>", "not audio")) {
			withResponse(200, "application/octet-stream", body.encodeToByteArray()) { url, client ->
				var written = false
				assertFails { client.prepareGet(url).saveAudioTo { written = true } }
				assertFalse(written)
			}
		}
	}

	@Test fun emptyAudioResponseNeverReachesStorage() = runBlocking {
		withResponse(200, "audio/mpeg", byteArrayOf()) { url, client ->
			var written = false
			assertFails { client.prepareGet(url).saveAudioTo { written = true } }
			assertFalse(written)
		}
	}

	@Test fun partialAudioResponseNeverReachesStorage() = runBlocking {
		withResponse(206, "audio/mpeg") { url, client ->
			var written = false
			assertFails { client.prepareGet(url).saveAudioTo { written = true } }
			assertFalse(written)
		}
	}

	@Test fun audioMimeDoesNotAllowUtf8BomPrefixedError() = runBlocking {
		withResponse(200, "audio/mpeg", "\uFEFF \n<error>not audio</error>".encodeToByteArray()) { url, client ->
			var written = false
			assertFails { client.prepareGet(url).saveAudioTo { written = true } }
			assertFalse(written)
		}
	}

	@Test fun downloadSendsCapturedHeadersOnlyToTheConfiguredOrigin() = runBlocking {
		val receivedOnOrigin = AtomicReference<String?>()
		val receivedOnPeer = AtomicReference<String?>()
		withResponse(200, "audio/mpeg", onRequest = { receivedOnPeer.set(it) }) { peerUrl, _ ->
			val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
			server.createContext("/audio") { exchange ->
				receivedOnOrigin.set(exchange.requestHeaders.getFirst("X-Route-Test"))
				exchange.responseHeaders.set("Location", peerUrl)
				exchange.sendResponseHeaders(302, -1)
				exchange.close()
			}
			server.start()
			try {
				val url = "http://127.0.0.1:${server.address.port}/audio"
				val factory = ServerHttpClientFactory(PreferenceManager(MapSettings()))
				val profile = factory.profile(url, "test").copy(customHeaders = mapOf("X-Route-Test" to "local"))
				HttpClient(OkHttp) { factory.configure(this, profile) }.use { client ->
					client.prepareGet(url).saveAudioTo { assertEquals(42.toByte(), it.readByte()) }
				}
				assertEquals("local", receivedOnOrigin.get())
				assertEquals(null, receivedOnPeer.get())
			} finally {
				server.stop(0)
			}
		}
	}

	@Test fun downloadUsesCustomHeadersOnlyOnHopsInsideTheProxyMount() = runBlocking {
		val insideBefore = AtomicReference<String?>()
		val outside = AtomicReference<String?>()
		val insideAfter = AtomicReference<String?>()
		val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
		for ((from, to, seen) in listOf(
			Triple("/music/start", "/music-preview/next", insideBefore),
			Triple("/music-preview/next", "/music/audio", outside)
		)) {
			server.createContext(from) { exchange ->
				seen.set(exchange.requestHeaders.getFirst("X-Route-Test"))
				exchange.responseHeaders.set("Location", to)
				exchange.sendResponseHeaders(302, -1)
				exchange.close()
			}
		}
		server.createContext("/music/audio") { exchange ->
			insideAfter.set(exchange.requestHeaders.getFirst("X-Route-Test"))
			exchange.responseHeaders.set("Content-Type", "audio/mpeg")
			exchange.sendResponseHeaders(200, 1)
			exchange.responseBody.use { it.write(42) }
		}
		server.start()
		try {
			val base = "http://127.0.0.1:${server.address.port}/music"
			val factory = ServerHttpClientFactory(PreferenceManager(MapSettings()))
			val profile = factory.profile(base, "test").copy(customHeaders = mapOf("X-Route-Test" to "local"))
			HttpClient(OkHttp) { factory.configure(this, profile) }.use { client ->
				client.prepareGet("$base/start").saveAudioTo { assertEquals(42.toByte(), it.readByte()) }
			}
			assertEquals("local", insideBefore.get())
			assertEquals(null, outside.get())
			assertEquals("local", insideAfter.get())
		} finally {
			server.stop(0)
		}
	}

	private suspend fun withResponse(
		status: Int,
		type: String?,
		body: ByteArray = byteArrayOf(42),
		onRequest: (String?) -> Unit = {},
		contentEncoding: String? = null,
		test: suspend (String, HttpClient) -> Unit
	) {
		val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
		server.createContext("/audio") { exchange ->
			onRequest(exchange.requestHeaders.getFirst("X-Route-Test"))
			type?.let { exchange.responseHeaders.set("Content-Type", it) }
			contentEncoding?.let { exchange.responseHeaders.set("Content-Encoding", it) }
			exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
			exchange.responseBody.use { it.write(body) }
		}
		server.start()
		try {
			HttpClient(OkHttp).use { test("http://127.0.0.1:${server.address.port}/audio", it) }
		} finally {
			server.stop(0)
		}
	}
}
