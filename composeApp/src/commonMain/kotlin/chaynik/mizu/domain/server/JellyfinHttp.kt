package chaynik.mizu.domain.server

import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.accept
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.ParametersBuilder
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class JellyfinHttpException(val statusCode: Int, operation: String) :
	IllegalStateException("Jellyfin $operation returned HTTP $statusCode")

private class JellyfinHeadersConfig {
	var authorization = ""
	var accessToken: String? = null
}

private val JellyfinHeaders = createClientPlugin("MizuJellyfinHeaders", ::JellyfinHeadersConfig) {
	val authorization = pluginConfig.authorization
	val accessToken = pluginConfig.accessToken
	on(SendingRequest) { request, _ ->
		val headers = request.headers
		headers.remove("X-Emby-Authorization")
		headers.remove("X-Emby-Token")
		if (headers.contains(HttpHeaders.Authorization)) {
			headers.append("X-Emby-Authorization", authorization)
		} else {
			headers.append(HttpHeaders.Authorization, authorization)
		}
		accessToken?.let { headers.append("X-Emby-Token", it) }
	}
}

internal class JellyfinHttp(
	baseUrl: String,
	httpClient: HttpClient,
	deviceId: String?,
	accessToken: String? = null,
) : AutoCloseable {
	private val base = Url(baseUrl.trimEnd('/')).also {
		require(baseUrl.startsWith("https://", ignoreCase = true) || baseUrl.startsWith("http://", ignoreCase = true)) {
			"A Jellyfin server requires an HTTP or HTTPS URL"
		}
		require(it.host.isNotBlank() && it.user == null && it.password == null &&
			it.parameters.isEmpty() && !it.trailingQuery && it.fragment.isEmpty()
		) { "Invalid Jellyfin server base URL" }
	}

	private val client = httpClient.config {
		followRedirects = false
		expectSuccess = false
		install(JellyfinHeaders) {
			authorization = buildString {
				append("MediaBrowser Client=\"Mizu\", Device=\"Mizu\", Version=\"1.0\"")
				deviceId?.let { append(", DeviceId=\"${it.encodeURLParameter()}\"") }
				accessToken?.let { append(", Token=\"${it.encodeURLParameter()}\"") }
			}
			this.accessToken = accessToken
		}
	}

	fun url(vararg path: String, query: ParametersBuilder.() -> Unit = {}): Url = URLBuilder(base)
		.apply {
			require(path.none { it.isBlank() || it == "." || it == ".." }) { "Invalid Jellyfin API path" }
			appendPathSegments(path.asList(), encodeSlash = true)
			parameters.query()
		}
		.build()

	suspend fun request(
		method: HttpMethod,
		vararg path: String,
		body: JsonObject? = null,
		allowNotFound: Boolean = false,
		query: ParametersBuilder.() -> Unit = {},
	): HttpResponse {
		val response = client.request(url(*path, query = query)) {
			this.method = method
			accept(ContentType.Application.Json)
			if (body != null) {
				contentType(ContentType.Application.Json)
				setBody(body.toString())
			}
		}
		if (!response.status.isSuccess() && !(allowNotFound && response.status == HttpStatusCode.NotFound)) {
			throw JellyfinHttpException(response.status.value, "${method.value} ${path.first()}")
		}
		return response
	}

	override fun close() = client.close()
}

internal suspend fun HttpResponse.jellyfinObject(): JsonObject {
	val text = bodyAsText()
	val element = try {
		Json.parseToJsonElement(text)
	} catch (_: SerializationException) {
		throw SerializationException("Jellyfin returned invalid JSON")
	}
	return element as? JsonObject ?: throw SerializationException("Jellyfin returned an invalid JSON object")
}

internal fun JsonObject.field(name: String): JsonElement? = this[name] ?: this[name.replaceFirstChar(Char::lowercaseChar)]

internal fun JsonObject.text(name: String): String? = (field(name) as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.obj(name: String): JsonObject? = field(name) as? JsonObject