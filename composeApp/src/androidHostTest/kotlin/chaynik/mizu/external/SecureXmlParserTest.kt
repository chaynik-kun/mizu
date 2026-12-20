package chaynik.mizu.external

import org.xml.sax.SAXException
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import kotlin.test.*

class SecureXmlParserTest {
	private val normal = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><URLBase>http://192.168.1.4:1400/</URLBase><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Renderer</friendlyName><UDN>uuid:one</UDN><serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/MediaRenderer/AVTransport/Control</controlURL></service></serviceList></device></root>"""

	@Test fun parsesNamespacedDescriptionAndResolvesRelativeControlUrl() {
		val parsed = assertNotNull(UpnpDescriptionParser.parse(normal.encodeToByteArray(), "http://192.168.1.4/device.xml"))
		assertEquals("http://192.168.1.4:1400/MediaRenderer/AVTransport/Control", parsed.avTransport)
	}

	@Test fun prefixVariationParses() {
		val xml = normal.replace("<root xmlns=", "<d:root xmlns:d=").replace("</root>", "</d:root>")
		assertNotNull(UpnpDescriptionParser.parse(xml.encodeToByteArray(), "http://host/device.xml"))
	}

	@Test fun parsesWithADomProviderThatHasNoOptionalFeatures() {
		val factoryProperty = "javax.xml.parsers.DocumentBuilderFactory"
		val previous = System.getProperty(factoryProperty)
		try {
			System.setProperty(factoryProperty, MinimalDomFactory::class.java.name)
			val parsed = assertNotNull(UpnpDescriptionParser.parse(normal.encodeToByteArray(), "http://host/device.xml"))
			assertEquals("Renderer", parsed.target.name)
		} finally {
			if (previous == null) System.clearProperty(factoryProperty) else System.setProperty(factoryProperty, previous)
		}
	}

	@Test fun preservesNestedNamespacedElementsAndEscapedText() {
		val xml = """<s:Envelope xmlns:s="urn:soap"><s:Body><u:Response xmlns:u="urn:transport"><u:RelTime u:unit="clock">00:00:01</u:RelTime><Metadata><![CDATA[<item>]]> Rock &amp; Roll &lt;/item&gt;</Metadata></u:Response></s:Body></s:Envelope>"""
		val document = SecureXmlParser.parse(xml.encodeToByteArray())
		val position = document.getElementsByTagNameNS("urn:transport", "RelTime").item(0)
		assertEquals("00:00:01", position.textContent)
		assertEquals("clock", position.attributes.getNamedItemNS("urn:transport", "unit").nodeValue)
		assertEquals("<item> Rock & Roll </item>", document.getElementsByTagNameNS("*", "Metadata").item(0).textContent)
	}

	@Test fun rejectsDoctypeWithoutEntityDeclarations() {
		val xml = """<?xml version="1.0"?><!DOCTYPE root><root/>"""
		assertFailsWith<SAXException> { SecureXmlParser.parse(xml.encodeToByteArray()) }
	}

	@Test fun acceptsUtf16Description() {
		val document = SecureXmlParser.parse("<root><name>Музика</name></root>".toByteArray(Charsets.UTF_16))
		assertEquals("Музика", document.getElementsByTagNameNS("*", "name").item(0).textContent)
	}

	class MinimalDomFactory : DocumentBuilderFactory() {
		override fun newDocumentBuilder() = newDefaultInstance().newDocumentBuilder()
		override fun setFeature(name: String, value: Boolean): Unit = throw ParserConfigurationException(name)
		override fun getFeature(name: String): Boolean = throw ParserConfigurationException(name)
		override fun setAttribute(name: String, value: Any?): Unit = throw IllegalArgumentException(name)
		override fun getAttribute(name: String): Any = throw IllegalArgumentException(name)
	}
}
