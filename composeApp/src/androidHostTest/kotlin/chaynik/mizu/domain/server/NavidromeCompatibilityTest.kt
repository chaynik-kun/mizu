package chaynik.mizu.domain.server

import chaynik.mizu.data.database.mappers.toEntity
import chaynik.mizu.domain.manager.PreferenceManager
import chaynik.mizu.domain.manager.ServerHttpClientFactory
import com.russhwolf.settings.MapSettings
import com.sun.net.httpserver.HttpServer
import dev.zt64.subsonic.api.model.AlbumListType
import dev.zt64.subsonic.client.SubsonicClient
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NavidromeCompatibilityTest {
	@Test
	fun albumsWithoutCoverArtCanBeSynced() {
		withClient { client, headers ->
			val album = client.getAlbums(AlbumListType.Newest, 10, 0).single()
			assertNull(album.coverArtId)
			assertEquals("", album.toEntity().coverArtId)
			assertEquals("fixture-account", headers.remove())
		}
	}

	@Test
	fun incompleteDatesDoNotPreventReadingAnAlbum() {
		withClient { client, headers ->
			val album = client.getAlbum("partial")
			assertNull(album.releaseDate)
			assertNull(album.originalReleaseDate)
			assertEquals("fixture-account", headers.remove())
		}
	}

	@Test
	fun completeDatesAndExplicitNullsArePreserved() {
		withClient { client, _ ->
			val album = client.getAlbum("complete")
			assertEquals("2000-12-05", album.releaseDate.toString())
			assertNull(album.originalReleaseDate)
			assertNull(album.coverArtId)
		}
	}

	private fun withClient(block: suspend (SubsonicClient, LinkedBlockingQueue<String>) -> Unit) {
		val headers = LinkedBlockingQueue<String>()
		val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
		server.createContext("/music/rest/") { exchange ->
			exchange.use {
				headers.add(exchange.requestHeaders.getFirst("X-Fixture-Account") ?: "missing")
				val fields = when {
					"id=partial" in exchange.requestURI.rawQuery.orEmpty() -> """, "coverArt":"cover", "releaseDate":{}, "originalReleaseDate":{"year":2000}"""
					"id=complete" in exchange.requestURI.rawQuery.orEmpty() -> """, "coverArt":null, "releaseDate":{"year":2000,"month":12,"day":5}, "originalReleaseDate":null"""
					else -> ""
				}
				val album = """{"id":"album","name":"Album","artist":"Artist","created":"2026-01-01T00:00:00Z"$fields}"""
				val payload = if (exchange.requestURI.path.contains("getAlbumList")) {
					""""albumList2":{"album":[$album]}"""
				} else """"album":$album"""
				val body = """{"subsonic-response":{"status":"ok","version":"1.16.1",$payload}}""".encodeToByteArray()
				exchange.responseHeaders.set("Content-Type", "application/json")
				exchange.sendResponseHeaders(200, body.size.toLong())
				exchange.responseBody.write(body)
			}
		}
		server.start()
		try {
			val baseUrl = "http://127.0.0.1:${server.address.port}/music"
			val factory = ServerHttpClientFactory(PreferenceManager(MapSettings()))
			val profile = factory.profile(baseUrl, "fixture")
			factory.createSubsonic(profile, "fixture") { mapOf("X-Fixture-Account" to "fixture-account") }
				.use { client -> runBlocking { block(client, headers) } }
		} finally {
			server.stop(0)
		}
	}
}
