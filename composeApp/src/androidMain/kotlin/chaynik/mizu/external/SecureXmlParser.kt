package chaynik.mizu.external

import org.w3c.dom.Document
import org.w3c.dom.Node
import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory

object SecureXmlParser {
	fun parse(bytes: ByteArray): Document {
		val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
		val handler = DomHandler(document)
		val reader = SAXParserFactory.newInstance().apply {
			isNamespaceAware = true
			setFeature("http://xml.org/sax/features/external-general-entities", false)
			setFeature("http://xml.org/sax/features/external-parameter-entities", false)
		}.newSAXParser().xmlReader.apply {
			// 安卓的文档工厂不支持禁用文档类型声明的开关
			setProperty("http://xml.org/sax/properties/lexical-handler", handler)
			entityResolver = EntityResolver { _, _ -> throw SAXException("External XML resolution is disabled") }
			contentHandler = handler
			errorHandler = handler
		}
		reader.parse(InputSource(ByteArrayInputStream(bytes)).apply { encoding = utf16Encoding(bytes) })
		return document
	}

	// 安卓的事件解析器不会自动识别双字节编码
	private fun utf16Encoding(bytes: ByteArray): String? {
		if (bytes.size < 2) return null
		val prefix = (bytes[0].toInt() and 0xff) shl 8 or (bytes[1].toInt() and 0xff)
		return when (prefix) {
			0xfeff, 0xfffe -> "UTF-16"
			0x003c -> "UTF-16BE"
			0x3c00 -> "UTF-16LE"
			else -> null
		}
	}

	private class DomHandler(private val document: Document) : DefaultHandler2() {
		private var parent: Node = document
		private val namespaces = mutableMapOf<String, String>()

		override fun startDTD(name: String?, publicId: String?, systemId: String?) {
			throw SAXException("DOCTYPE is not allowed")
		}

		override fun skippedEntity(name: String) { throw SAXException("Unresolved XML entity") }
		override fun error(error: SAXParseException) { throw error }
		override fun fatalError(error: SAXParseException) { throw error }

		override fun startPrefixMapping(prefix: String, uri: String) {
			namespaces[if (prefix.isEmpty()) "xmlns" else "xmlns:$prefix"] = uri
		}

		override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
			val element = document.createElementNS(uri.ifEmpty { null }, qName.ifEmpty { localName })
			for ((prefix, namespace) in namespaces) element.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, prefix, namespace)
			namespaces.clear()
			for (index in 0 until attributes.length) {
				val namespace = attributes.getURI(index).ifEmpty { null }
				val name = attributes.getQName(index).ifEmpty { attributes.getLocalName(index) }
				element.setAttributeNS(namespace, name, attributes.getValue(index))
			}
			parent.appendChild(element)
			parent = element
		}

		override fun endElement(uri: String, localName: String, qName: String) {
			parent = parent.parentNode
		}

		override fun characters(characters: CharArray, start: Int, length: Int) {
			if (parent != document) parent.appendChild(document.createTextNode(String(characters, start, length)))
		}
	}
}
