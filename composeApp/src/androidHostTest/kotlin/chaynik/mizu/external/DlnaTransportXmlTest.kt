package chaynik.mizu.external

import chaynik.mizu.domain.models.RemotePlaybackItem
import chaynik.mizu.domain.models.RemoteTrack
import kotlinx.coroutines.runBlocking
import org.w3c.dom.Document
import kotlin.test.Test
import kotlin.test.assertEquals

class DlnaTransportXmlTest {
	@Test
	fun soapAndEmbeddedDidlPreserveMetadataAndAuthenticatedUrl() {
		val uri = "https://music.example/rest/stream?id=42&u=listener&t=a%26b&s=one&format=mp3"
		val item = RemotePlaybackItem(
			RemoteTrack("song<&\"'", "Rock & Roll <Live> \"夜\"", "A & B", null, null, 90_000, "audio/mpeg"),
			uri,
			"audio/mpeg"
		)
		val soap = SecureXmlParser.parse(DlnaTransportXml.envelope(
			"SetAVTransportURI", DlnaTransportXml.setTransportUriBody(item), "AVTransport"
		).encodeToByteArray())
		assertEquals(uri, soap.text("CurrentURI"))
		val didl = SecureXmlParser.parse(soap.text("CurrentURIMetaData").encodeToByteArray())
		assertEquals(item.track.title, didl.text("title"))
		assertEquals(item.track.artist, didl.text("artist"))
		assertEquals(item.track.id, didl.getElementsByTagNameNS("*", "item").item(0).attributes.getNamedItem("id").nodeValue)
		assertEquals(uri, didl.text("res"))
		assertEquals("http-get:*:audio/mpeg:*", didl.getElementsByTagNameNS("*", "res").item(0).attributes.getNamedItem("protocolInfo").nodeValue)
	}

	@Test
	fun mimeTypeCannotCreateDidlAttributesOrElements() {
		val mime = "audio/mpeg\" data-extra=\"<&'"
		val item = RemotePlaybackItem(RemoteTrack("1", "Track", null, null, null, null, null), "http://host/stream", mime)
		val soap = SecureXmlParser.parse(DlnaTransportXml.envelope(
			"SetAVTransportURI", DlnaTransportXml.setTransportUriBody(item), "AVTransport"
		).encodeToByteArray())
		val didl = SecureXmlParser.parse(soap.text("CurrentURIMetaData").encodeToByteArray())
		val resource = didl.getElementsByTagNameNS("*", "res").item(0)
		assertEquals(1, resource.attributes.length)
		assertEquals("http-get:*:$mime:*", resource.attributes.getNamedItem("protocolInfo").nodeValue)
	}

	@Test
	fun seeksOnlyAfterStartingTheRenderer() = runBlocking {
		val item = RemotePlaybackItem(RemoteTrack("1", "Song", null, null, null, null, null), "http://host/song", "audio/mpeg")
		val actions = mutableListOf<String>()
		loadDlnaTransport(item, 10_000, { name, _ -> actions.add(name) }, { actions.add("Seek:$it") })
		assertEquals(listOf("SetAVTransportURI", "Play", "Seek:10000"), actions)
	}

	private fun Document.text(name: String): String = getElementsByTagNameNS("*", name).item(0).textContent
}