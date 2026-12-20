package chaynik.mizu.external

import chaynik.mizu.domain.models.RemotePlaybackItem

internal object DlnaTransportXml {
	fun setTransportUriBody(item: RemotePlaybackItem): String {
		val metadata = buildString {
			append("<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">")
			append("<item id=\"${escape(item.track.id)}\" parentID=\"0\" restricted=\"1\">")
			append("<dc:title>${escape(item.track.title)}</dc:title>")
			append("<upnp:artist>${escape(item.track.artist.orEmpty())}</upnp:artist>")
			append("<upnp:class>object.item.audioItem.musicTrack</upnp:class>")
			append("<res protocolInfo=\"${escape("http-get:*:${item.mimeType.orEmpty()}:*")}\">${escape(item.uri)}</res>")
			append("</item></DIDL-Lite>")
		}
		return "<CurrentURI>${escape(item.uri)}</CurrentURI><CurrentURIMetaData>${escape(metadata)}</CurrentURIMetaData>"
	}

	fun envelope(name: String, body: String, service: String): String =
		"<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:$name xmlns:u=\"urn:schemas-upnp-org:service:$service:1\"><InstanceID>0</InstanceID>$body</u:$name></s:Body></s:Envelope>"

	private fun escape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
