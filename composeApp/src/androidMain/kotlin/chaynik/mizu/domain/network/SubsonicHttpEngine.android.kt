@file:OptIn(io.ktor.utils.io.InternalAPI::class)

package chaynik.mizu.domain.network

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.toByteArray

/**
 * Wraps an engine and normalises Navidrome's `releaseDate` / `originalReleaseDate` fields before
 * they reach the JSON deserializer.
 *
 * subsonic-kotlin (as of 1.0.0-beta08) models these fields with
 * `kotlinx.datetime.serializers.LocalDateComponentSerializer`, which requires the complete
 * `{year, month, day}` object. Navidrome sends `{}` for unknown dates and `{year: 2000}` for
 * year-only dates, so the whole `getAlbum` response fails to deserialize and the initial library
 * sync aborts. Mizu does not use these fields, so dropping them is safe.
 *
 * Note: extending [HttpClientEngineBase] (instead of delegating `HttpClientEngine` by
 * implementation) is required because Ktor registers the send-pipeline interceptor from the
 * engine's `install` method; interface delegation would register the wrapped engine instead and
 * bypass [execute].
 */
class ReleaseDateSanitizingEngine(
    private val delegate: HttpClientEngine,
) : HttpClientEngineBase("MizuSanitize") {
    override val config get() = delegate.config
    override val supportedCapabilities get() = delegate.supportedCapabilities

    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val response = delegate.execute(data)
        if (!data.url.encodedPath.contains("/rest/")) return response
        val contentType = response.headers[HttpHeaders.ContentType] ?: return response
        if (!contentType.contains("json", ignoreCase = true)) return response
        val body = response.body as? ByteReadChannel ?: return response
        val text = body.toByteArray().decodeToString()
        val sanitized = DATE_FIELDS.replace(text) { "\"" + it.groupValues[1] + "\":null" }
        // the body has been consumed above, so always rebuild the response with the cleaned bytes
        val bytes = sanitized.encodeToByteArray()
        val headers = Headers.build {
            appendAll(response.headers)
            remove(HttpHeaders.ContentLength)
            append(HttpHeaders.ContentLength, bytes.size.toString())
        }
        return HttpResponseData(
            statusCode = response.statusCode,
            requestTime = response.requestTime,
            headers = headers,
            version = response.version,
            body = ByteReadChannel(bytes),
            callContext = response.callContext,
        )
    }

    override fun close() {
        delegate.close()
    }

    private companion object {
        val DATE_FIELDS = Regex("\"(originalReleaseDate|releaseDate)\"\\s*:\\s*(?:\\{[^{}]*\\}|\"[^\"]*\"|null)")
    }
}

actual fun createSubsonicHttpEngine(): HttpClientEngine =
    ReleaseDateSanitizingEngine(OkHttp.create())
