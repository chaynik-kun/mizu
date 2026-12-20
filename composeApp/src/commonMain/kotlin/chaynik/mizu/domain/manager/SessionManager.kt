package chaynik.mizu.domain.manager

import chaynik.mizu.domain.models.ServerConnectionProfile
import chaynik.mizu.domain.models.TimeoutPolicy
import chaynik.mizu.domain.server.JellyfinHttpException
import chaynik.mizu.domain.server.JellyfinServerApi
import chaynik.mizu.domain.server.MusicServerApi
import chaynik.mizu.domain.server.ServerType
import chaynik.mizu.domain.server.SubsonicServerApi
import chaynik.mizu.util.core.synchronized
import com.russhwolf.settings.Settings
import com.russhwolf.settings.set
import dev.zt64.subsonic.client.SubsonicAuth
import dev.zt64.subsonic.client.SubsonicClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Url
import io.ktor.http.encodedPath
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import chaynik.mizu.util.core.Logger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.encodeUtf8
import kotlin.uuid.Uuid

class SessionManager(
	private val settings: Settings,
	private val preferenceManager: PreferenceManager,
	private val credentialStore: CredentialStore,
	private val httpClientFactory: ServerHttpClientFactory
) {
	data class ServerIdentity(
		val product: String,
		val apiVersion: String,
		val serverVersion: String?,
		val openSubsonic: Boolean
	)

	private data class Account(
		val baseUrl: String,
		val username: String,
		val type: ServerType,
		val userId: String = username
	) {
		val namespace = accountNamespace(baseUrl, type, userId)
		val headerNamespace = accountNamespace(baseUrl, type, username)
	}

	private data class ActiveSession(val account: Account, val api: MusicServerApi)

	internal class Connection(
		val api: MusicServerApi,
		val type: ServerType,
		val profile: ServerConnectionProfile
	)

	internal fun connectionFor(identity: SessionIdentity): Connection? {
		if (identity.namespace.isEmpty() || sessionIdentity.value != identity) return null
		val current = active.value ?: return null
		val account = current.account
		if (account.namespace != identity.namespace) return null
		val profile = httpClientFactory.profile(account.baseUrl, account.username, account.namespace)
			.copy(customHeaders = preferenceManager.headersForAccount(account.headerNamespace))
		return Connection(current.api, account.type, profile).takeIf { sessionIdentity.value == identity }
	}

	private val deviceId by lazy {
		settings.getStringOrNull("jellyfinDeviceId") ?: Uuid.random().toString().also {
			settings.putString("jellyfinDeviceId", it)
		}
	}
	private val work = SessionWork()
	private val transitions = Mutex()
	private val listenersLock = Any()
	private val beforeSessionChange = mutableSetOf<suspend () -> Unit>()
	private val active = MutableStateFlow<ActiveSession?>(null)
	private val loggedIn = MutableStateFlow(false)
	val isLoggedIn = loggedIn.asStateFlow()
	val sessionIdentity = work.identity
	val sessionNamespace: String get() = sessionIdentity.value.namespace

	internal fun activeHeaderAccount(): String? = active.value?.account
		?.takeIf { it.namespace == sessionNamespace }?.headerNamespace

	val instanceUrl: String get() = active.value?.account?.baseUrl.orEmpty()
	val username: String get() = active.value?.account?.username.orEmpty()
	val serverType: ServerType get() = active.value?.account?.type ?: lastServerType
	val lastServerType: ServerType get() = ServerType.entries.firstOrNull { it.name == settings.getString("serverType", "") }
		?: ServerType.SUBSONIC
	val serverProduct: String get() = settings.getString("serverProduct", "Subsonic")
	internal val api: MusicServerApi get() = active.value?.takeIf { it.account.namespace == sessionNamespace }?.api
		?: throw CancellationException("The server session ended")

	init {
		val legacyPassword = settings.getString("password", "")
		if (credentialStore.getPassword().isBlank() && legacyPassword.isNotBlank()) {
			credentialStore.setPassword(legacyPassword)
		}
		settings.remove("password")
		val baseUrl = settings.getString("instanceUrl", "")
		val savedUsername = settings.getString("username", "")
		val secret = credentialStore.getPassword()
		val type = lastServerType
		val userId = if (type == ServerType.JELLYFIN) settings.getString("serverUserId", "") else savedUsername
		if (normalizedOrigin(baseUrl) != null && savedUsername.isNotBlank() && secret.isNotBlank() && userId.isNotBlank()) {
			val account = Account(baseUrl, savedUsername, type, userId)
			val owner = settings.getStringOrNull("libraryOwner")
			if (owner == null || owner == account.namespace) {
				preferenceManager.selectHeaderAccount(account.headerNamespace)
				if (owner == null) settings["libraryOwner"] = account.namespace
				activate(account, secret)
			} else {
				settings.remove("username")
				credentialStore.clear()
			}
		}
	}

	fun addBeforeSessionChange(handler: suspend () -> Unit): () -> Unit {
		synchronized(listenersLock) { beforeSessionChange.add(handler) }
		return { synchronized(listenersLock) { beforeSessionChange.remove(handler) } }
	}

	internal suspend fun <T> withSession(
		identity: SessionIdentity = sessionIdentity.value,
		block: suspend (MusicServerApi) -> T
	): T = work.run(identity) { block(api) }

	private fun createClient(account: Account, secret: String): MusicServerApi {
		val profile = httpClientFactory.profile(account.baseUrl, account.username, account.namespace)
		val headers = { preferenceManager.headersForAccount(account.headerNamespace) }
		return when (account.type) {
			ServerType.SUBSONIC -> SubsonicServerApi(SubsonicClient(
				baseUrl = account.baseUrl,
				auth = SubsonicAuth.Token(account.username, secret),
				client = "Mizu",
				clientConfig = { httpClientFactory.configure(this, profile, headers) }
			))
			ServerType.JELLYFIN -> JellyfinServerApi(
				account.baseUrl, account.userId, secret, httpClientFactory.create(profile, headers), deviceId
			)
		}
	}

	private fun activate(account: Account, secret: String) {
		active.value = ActiveSession(account, createClient(account, secret))
		work.open(account.namespace)
		loggedIn.value = true
	}

	private suspend fun probeServer(
		instanceUrl: String,
		username: String,
		password: String,
		profile: ServerConnectionProfile
	): ServerIdentity {
		val auth = SubsonicAuth.Token(username, password)
		val (httpStatus, responseText) = httpClientFactory.create(profile.copy(timeoutPolicy = TimeoutPolicy(requestMillis = 15_000, socketMillis = 15_000))).use { client ->
			val response = client.get("${instanceUrl.trimEnd('/')}/rest/ping.view") {
				parameter("u", auth.username)
				parameter("t", auth.token)
				parameter("s", auth.salt)
				parameter("v", "1.16.1")
				parameter("c", "Mizu")
				parameter("f", "json")
			}
			response.status to response.bodyAsText()
		}
		if (!httpStatus.isSuccess()) {
			throw Exception("Server returned HTTP ${httpStatus.value} instead of a Subsonic response.")
		}
		val root = runCatching { Json.parseToJsonElement(responseText).jsonObject }
			.getOrElse { throw Exception("The address does not return a valid Subsonic JSON response.", it) }
		val payload = root["subsonic-response"]?.jsonObject
			?: throw Exception("No Subsonic server was found at this address.")
		val status = payload["status"]?.jsonPrimitive?.contentOrNull
		if (status != "ok") {
			val message = payload["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
			throw Exception(message ?: "The Subsonic server rejected the login.")
		}
		val apiVersion = payload["version"]?.jsonPrimitive?.contentOrNull
			?: throw Exception("The server response does not contain a Subsonic API version.")
		val rawType = payload["type"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
		val serverVersion = payload["serverVersion"]?.jsonPrimitive?.contentOrNull
		val openSubsonic = payload["openSubsonic"]?.jsonPrimitive?.contentOrNull == "true"
		val product = when {
			rawType.equals("navidrome", ignoreCase = true) -> "Navidrome"
			rawType.isNotBlank() -> rawType.replaceFirstChar { it.uppercase() }
			openSubsonic -> "OpenSubsonic"
			else -> "Subsonic"
		}
		return ServerIdentity(product, apiVersion, serverVersion, openSubsonic)
	}


	suspend fun login(
		instanceUrl: String,
		username: String,
		password: String,
		type: ServerType,
		resetLibrary: suspend () -> Unit
	) = transitions.withLock {
		val url = Url(instanceUrl)
		require(normalizedOrigin(instanceUrl) != null && !url.trailingQuery && url.parameters.isEmpty() && url.fragment.isEmpty()) {
			"Enter an HTTP(S) server URL without credentials, query or fragment"
		}
		val initialAccount = Account(instanceUrl, username, type)
		val rawHeaders = preferenceManager.headersForLogin(initialAccount.headerNamespace)
		val profile = httpClientFactory.profile(instanceUrl, username, initialAccount.namespace)
			.copy(customHeaders = parseCustomHeaders(rawHeaders))
		val (account, secret, identity) = try {
			when (type) {
				ServerType.SUBSONIC -> Triple(initialAccount, password, probeServer(instanceUrl, username, password, profile))
				ServerType.JELLYFIN -> {
					val auth = httpClientFactory.create(profile).use { client ->
						JellyfinServerApi.authenticate(instanceUrl, username, password, client, deviceId)
					}
					Triple(initialAccount.copy(userId = auth.userId), auth.accessToken,
						ServerIdentity("Jellyfin", "", auth.serverVersion, false))
				}
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			throw mapNetworkError(e)
		}

		withContext(NonCancellable) {
			if (active.value != null) endSession()
			if (settings.getString("libraryOwner", "") != account.namespace) {
				resetLibrary()
				preferenceManager.lastFullSyncTime = 0L
			}
			preferenceManager.selectHeaderAccount(account.headerNamespace, rawHeaders)
			credentialStore.setPassword(secret)
			settings["instanceUrl"] = account.baseUrl
			settings["serverType"] = account.type.name
			settings["serverUserId"] = account.userId
			settings["serverProduct"] = identity.product
			settings["serverApiVersion"] = identity.apiVersion
			settings["serverVersion"] = identity.serverVersion.orEmpty()
			settings["serverOpenSubsonic"] = identity.openSubsonic
			settings["libraryOwner"] = account.namespace
			settings["username"] = account.username
			activate(account, secret)
		}
	}

	private fun mapNetworkError(error: Throwable): LoginException {
		val causes = generateSequence(error) { it.cause }.toList()
		val code = when {
			causes.any { it::class.simpleName == "UnknownHostException" } ->
				LoginErrorCode.UnknownHost
			causes.any { it::class.simpleName?.contains("Timeout", ignoreCase = true) == true } ->
				LoginErrorCode.Timeout
			causes.any { it::class.simpleName?.contains("SSL", ignoreCase = true) == true || it::class.simpleName?.contains("Certificate", ignoreCase = true) == true } ->
				LoginErrorCode.Tls
			causes.any { it is JellyfinHttpException && it.statusCode in listOf(401, 403) } -> LoginErrorCode.InvalidCredentials
			error.message?.contains("credential", ignoreCase = true) == true ||
				error.message?.contains("authentication", ignoreCase = true) == true ||
				error.message?.contains("password", ignoreCase = true) == true -> LoginErrorCode.InvalidCredentials
			error.message?.contains("Subsonic", ignoreCase = true) == true -> LoginErrorCode.UnsupportedServer
			else -> LoginErrorCode.Generic
		}
		return LoginException(code, error)
	}


	suspend fun logout(resetLibrary: suspend () -> Unit) = transitions.withLock {
		withContext(NonCancellable) {
			try {
				endSession(revokeRemote = true)
			} finally {
				resetLibrary()
				settings.remove("libraryOwner")
				preferenceManager.lastFullSyncTime = 0L
			}
		}
	}

	private suspend fun endSession(revokeRemote: Boolean = false) {
		work.closeAndJoin()
		try {
			settings.remove("username")
			credentialStore.clear()
			val handlers = synchronized(listenersLock) { beforeSessionChange.toList() }
			var failure: Exception? = null
			for (handler in handlers) {
				try {
					handler()
				} catch (error: Exception) {
					if (failure == null) failure = error else failure.addSuppressed(error)
				}
			}
			failure?.let { throw it }
		} finally {
			val previous = active.value
			active.value = null
			try {
				try {
					val jellyfin = previous?.api as? JellyfinServerApi
					if (revokeRemote && jellyfin != null) {
						withTimeoutOrNull(3_000L) { jellyfin.revokeSession() }
					}
				} catch (error: Exception) {
					Logger.w("SessionManager", "Jellyfin server sign-out failed (${error::class.simpleName})")
				} finally {
					previous?.api?.close()
				}
			} finally {
				preferenceManager.selectHeaderAccount(null)
				loggedIn.value = false
			}
		}
	}

	suspend fun getServerVersion(): String? = settings.getString("serverVersion", "").ifBlank { null }

	internal fun getArtwork(coverArtId: String): ServerArtwork? {
		val current = active.value ?: return null
		val account = current.account
		if (account.namespace != sessionNamespace) return null
		val url = current.api.getCoverArtUrl(coverArtId, auth = true, size = "${preferenceManager.coverArtQuality.value}")
		return ServerArtwork(
			url, accountArtworkKey(account.namespace, coverArtId),
			headersForDestination(account.baseUrl, url, preferenceManager.headersForAccount(account.headerNamespace))
		)
	}

	fun getCoverArtUrl(coverArtId: String): String = getArtwork(coverArtId)?.url.orEmpty()

	fun isInsecureHttpAllowed() = preferenceManager.allowInsecureHttp
}

internal fun accountNamespace(baseUrl: String, type: ServerType, userId: String): String {
	val url = Url(baseUrl)
	return listOf(type.name, url.protocol.name, url.host.lowercase(), url.port.toString(),
		url.encodedPath.trimEnd('/'), userId).joinToString("\n").encodeUtf8().sha256().hex()
}
internal data class ServerArtwork(val url: String, val key: String, val headers: Map<String, String>)

internal fun accountArtworkKey(namespace: String, coverArtId: String) = "$namespace:$coverArtId"
