package chaynik.mizu.domain.manager

import io.ktor.http.Url
import io.ktor.http.encodedPath

data class ServerOrigin(val scheme: String, val host: String, val port: Int)

private fun parseHttpUrl(url: String): Url? {
	if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) return null
	val authority = url.substringAfter("://").takeWhile { it !in "/?#" }
	if (authority.isEmpty() || authority.any { it in "@%\\" || it.isWhitespace() || it.isISOControl() }) return null
	val parsed = runCatching { Url(url) }.getOrNull() ?: return null
	if (parsed.host.isBlank() || parsed.user != null || parsed.password != null || parsed.port !in 1..65535) return null
	return parsed
}

private fun Url.origin() = ServerOrigin(protocol.name.lowercase(), host.lowercase(), port)

fun normalizedOrigin(url: String): ServerOrigin? = parseHttpUrl(url)?.origin()

fun headersForDestination(
	serverUrl: String,
	destinationUrl: String,
	headers: Map<String, String>
): Map<String, String> {
	if (headers.isEmpty()) return emptyMap()
	val server = parseHttpUrl(serverUrl) ?: return emptyMap()
	val destination = parseHttpUrl(destinationUrl) ?: return emptyMap()
	if (server.origin() != destination.origin()) return emptyMap()
	val base = server.scopePath() ?: return emptyMap()
	val path = destination.scopePath() ?: return emptyMap()
	return if (path == base || path.startsWith("$base/")) headers else emptyMap()
}

private fun Url.scopePath(): String? {
	val path = encodedPath
	if (path.isEmpty() || path == "/") return ""
	if (!path.startsWith('/')) return null
	val prefix = path.removeSuffix("/")
	return prefix.takeIf { it.substring(1).split('/').all(String::isUnambiguousSegment) }
}

// 只用解码检查歧义，避免把不同的代理路由合并
private fun String.isUnambiguousSegment(): Boolean {
	if (isEmpty()) return false
	val bytes = ByteArray(length)
	var offset = 0
	var size = 0
	while (offset < length) {
		val char = this[offset++]
		bytes[size++] = when {
			char == '%' -> {
				val high = getOrNull(offset++)?.hexValue() ?: return false
				val low = getOrNull(offset++)?.hexValue() ?: return false
				(high * 16 + low).toByte()
			}
			char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~!$&'()*+,=:@" -> char.code.toByte()
			else -> return false
		}
	}
	val decoded = runCatching { bytes.decodeToString(endIndex = size, throwOnInvalidSequence = true) }.getOrNull() ?: return false
	return decoded != "." && decoded != ".." && decoded.none { it in "/\\%?#;" || it.isISOControl() }
}

private fun Char.hexValue(): Int? = when (this) {
	in '0'..'9' -> this - '0'
	in 'a'..'f' -> this - 'a' + 10
	in 'A'..'F' -> this - 'A' + 10
	else -> null
}
