package chaynik.mizu.domain.manager

import io.ktor.client.HttpClient
import io.ktor.client.plugins.onDownload
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.HttpStatement
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class DownloadResponseException(message: String) : Exception(message)

internal suspend fun HttpClient.prepareAudioDownload(
	url: String,
	onProgress: suspend (Long, Long?) -> Unit
): HttpStatement = prepareGet(url) {
	onDownload { received, total -> onProgress(received, total) }
}

internal suspend fun HttpStatement.saveAudioTo(write: suspend (ByteReadChannel) -> Unit) {
	execute { response ->
		if (!response.status.isSuccess() || response.status == HttpStatusCode.PartialContent) {
			throw DownloadResponseException("Unexpected status ${response.status.value} while downloading audio")
		}
		val type = runCatching { response.contentType()?.withoutParameters()?.toString()?.lowercase() }
			.getOrElse { throw DownloadResponseException("Invalid audio content type") }
		val explicitAudio = type?.startsWith("audio/") == true
		val genericAudio = type == null || type in setOf(
			"application/octet-stream", "binary/octet-stream", "application/binary", "application/ogg"
		)
		if (!explicitAudio && !genericAudio) {
			throw DownloadResponseException("Unexpected audio content type")
		}

		response.bodyAsChannel().validateAndReplayAudio(explicitAudio, response.trustedContentLength(), write)
	}
}

internal suspend fun ByteReadChannel.validateAndReplayAudio(
	explicitAudio: Boolean,
	expectedLength: Long?,
	write: suspend (ByteReadChannel) -> Unit
) {
	val prefix = ByteArray(32)
	var size = 0
	while (size < prefix.size) {
		val read = readAvailable(prefix, size, prefix.size - size)
		if (read < 0) break
		size += read
	}
	closedCause?.let { throw it }
	val bytes = prefix.copyOf(size)
	if (size == 0 || bytes.startsWithErrorEnvelope() || (!explicitAudio && !bytes.hasAudioSignature())) {
		throw DownloadResponseException("Response does not contain audio")
	}

	coroutineScope {
		val replay = ByteChannel(autoFlush = true)
		val producer = launch {
			try {
				replay.writeFully(bytes)
				val actualLength = bytes.size.toLong() + this@validateAndReplayAudio.copyTo(replay)
				// 读取结束不代表成功，先检查源通道的终止状态
				this@validateAndReplayAudio.closedCause?.let { throw it }
				currentCoroutineContext().ensureActive()
				if (expectedLength != null && actualLength != expectedLength) {
					throw DownloadResponseException("Audio response length mismatch: expected $expectedLength bytes, received $actualLength")
				}
				replay.close()
			} catch (error: Throwable) {
				replay.cancel(error)
				throw error
			}
		}
		try {
			write(replay)
			replay.closedCause?.let { throw it }
		} finally {
			producer.cancel()
			replay.cancel(null)
		}
	}
}

private fun HttpResponse.trustedContentLength(): Long? {
	if (headers.contains(HttpHeaders.TransferEncoding) ||
		headers.getAll(HttpHeaders.ContentEncoding).orEmpty().any { !it.trim().equals("identity", ignoreCase = true) }
	) return null
	val length = headers.getAll(HttpHeaders.ContentLength)?.singleOrNull()?.trim() ?: return null
	return length.takeIf { it.all { char -> char in '0'..'9' } }?.toLongOrNull()
}

private fun ByteArray.startsWithErrorEnvelope(): Boolean {
	val start = if (size >= 3 && this[0] == 0xef.toByte() && this[1] == 0xbb.toByte() && this[2] == 0xbf.toByte()) 3 else 0
	for (i in start until size) {
		when (this[i].toInt()) {
			9, 10, 13, 32 -> continue
			'<'.code, '{'.code, '['.code -> return true
			else -> return false
		}
	}
	return false
}

private fun ByteArray.hasAudioSignature(): Boolean {
	fun starts(value: String, offset: Int = 0) = size >= offset + value.length &&
		value.indices.all { this[offset + it].toInt() and 0xff == value[it].code }
	return starts("ID3") || starts("fLaC") || starts("OggS") || starts("caff") ||
		starts("MAC ") || starts("wvpk") || starts("DSD ") || starts("FRM8") || starts("#!AMR") ||
		(starts("RIFF") && starts("WAVE", 8)) ||
		(starts("FORM") && (starts("AIFF", 8) || starts("AIFC", 8))) ||
		starts("ftyp", 4) ||
		(size >= 2 && this[0].toInt() and 0xff == 0xff && this[1].toInt() and 0xe0 == 0xe0) ||
		(size >= 2 && this[0].toInt() and 0xff == 0x0b && this[1].toInt() and 0xff == 0x77) ||
		(size >= 4 && take(4) == listOf(0x30.toByte(), 0x26.toByte(), 0xb2.toByte(), 0x75.toByte()))
}
