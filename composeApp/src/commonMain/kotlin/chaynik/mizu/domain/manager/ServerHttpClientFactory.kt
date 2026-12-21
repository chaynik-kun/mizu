package chaynik.mizu.domain.manager

import chaynik.mizu.domain.models.ServerConnectionProfile
import chaynik.mizu.domain.models.TimeoutPolicy
import chaynik.mizu.domain.server.SubsonicAlbumDates
import dev.zt64.subsonic.client.SubsonicAuth
import dev.zt64.subsonic.client.SubsonicClient
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.util.AttributeKey

private class ScopedHeadersConfig {
	var serverUrl = ""
	var headers: () -> Map<String, String> = { emptyMap() }
}

private data class RequestHeaders(
	val configured: Map<String, String>,
	val applied: Map<String, String> = emptyMap()
)

private val requestHeaders = AttributeKey<RequestHeaders>("MizuScopedRequestHeaders")

private val ScopedHeaders = createClientPlugin("MizuScopedHeaders", ::ScopedHeadersConfig) {
	val serverUrl = pluginConfig.serverUrl
	val headers = pluginConfig.headers
	onRequest { request, _ ->
		request.attributes.put(requestHeaders, RequestHeaders(headers().toMap()))
	}
	on(SendingRequest) { request, _ ->
		val scoped = request.attributes.getOrNull(requestHeaders) ?: return@on
		// 重定向会复制上一跳的请求头
		scoped.applied.forEach { (name, value) ->
			val remaining = request.headers.getAll(name).orEmpty().filterNot { it == value }
			request.headers.remove(name)
			remaining.forEach { request.headers.append(name, it) }
		}
		val added = headersForDestination(serverUrl, request.url.buildString(), scoped.configured)
			.filterKeys { !request.headers.contains(it) }
		added.forEach { (name, value) -> request.headers.append(name, value) }
		request.attributes.put(requestHeaders, scoped.copy(applied = added))
	}
}

class ServerHttpClientFactory(private val preferenceManager: PreferenceManager) {
	fun profile(baseUrl: String, username: String, serverId: String = "$baseUrl|$username") = ServerConnectionProfile(
		serverId = serverId,
		baseUrl = baseUrl,
		username = username,
		customHeaders = preferenceManager.customHeadersMap()
	)

	fun create(profile: ServerConnectionProfile, headers: () -> Map<String, String> = { profile.customHeaders }) =
		HttpClient { configure(this, profile, headers) }

	internal fun createSubsonic(profile: ServerConnectionProfile, secret: String, headers: () -> Map<String, String>) =
		SubsonicClient(
			baseUrl = profile.baseUrl,
			auth = SubsonicAuth.Token(profile.username, secret),
			client = "Mizu",
			clientConfig = {
				configure(this, profile, headers)
				install(SubsonicAlbumDates)
			}
		)

	fun configure(
		config: HttpClientConfig<*>,
		profile: ServerConnectionProfile,
		headers: () -> Map<String, String> = { profile.customHeaders }
	) = with(config) {
		install(UserAgent) { agent = "Mizu" }
		install(HttpTimeout) {
			connectTimeoutMillis = profile.timeoutPolicy.connectMillis
			requestTimeoutMillis = profile.timeoutPolicy.requestMillis
			socketTimeoutMillis = profile.timeoutPolicy.socketMillis
		}
		if (profile.baseUrl.isNotBlank()) install(ScopedHeaders) {
			serverUrl = profile.baseUrl
			this.headers = headers
		}
	}

	fun create(
		connectTimeoutMillis: Long = 10_000,
		requestTimeoutMillis: Long = 30_000,
		socketTimeoutMillis: Long = 30_000,
		baseUrl: String? = null,
		headers: Map<String, String> = preferenceManager.customHeadersMap()
	) = create(
		ServerConnectionProfile(
			serverId = "", baseUrl = baseUrl.orEmpty(), username = "", customHeaders = headers,
			timeoutPolicy = TimeoutPolicy(connectTimeoutMillis, requestTimeoutMillis, socketTimeoutMillis)
		)
	)
}
