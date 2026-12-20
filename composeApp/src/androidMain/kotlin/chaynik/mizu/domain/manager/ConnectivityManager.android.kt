package chaynik.mizu.domain.manager

import android.annotation.SuppressLint
import android.content.Context
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import chaynik.mizu.domain.server.ServerType
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import chaynik.mizu.domain.models.NetworkState
import chaynik.mizu.domain.models.NetworkTransport
import chaynik.mizu.domain.models.ServerConnectionState
import chaynik.mizu.domain.models.settings.OfflineMode
import android.net.ConnectivityManager as AndroidConnectivityManager

@SuppressLint("MissingPermission")
actual class ConnectivityManager(
	context: Context,
	private val preferenceManager: PreferenceManager,
	private val sessionManager: SessionManager,
	private val httpClientFactory: ServerHttpClientFactory
) {
	private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
	private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as AndroidConnectivityManager
	private val mutableServerState = kotlinx.coroutines.flow.MutableStateFlow<ServerConnectionState>(ServerConnectionState.Unknown)
	actual val serverState: StateFlow<ServerConnectionState> = mutableServerState

	actual val networkState: StateFlow<NetworkState> = callbackFlow {
		fun publishActiveNetwork() {
			val network = connectivity.activeNetwork
			val caps = network?.let(connectivity::getNetworkCapabilities)
			trySend(caps?.toNetworkState(connectivity.isActiveNetworkMetered) ?: NetworkState(known = true))
		}
		val callback = object : AndroidConnectivityManager.NetworkCallback() {
			override fun onAvailable(network: Network) = publishActiveNetwork()
			override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = publishActiveNetwork()
			override fun onLost(network: Network) = publishActiveNetwork()
		}
		connectivity.registerDefaultNetworkCallback(callback)
		publishActiveNetwork()
		awaitClose { connectivity.unregisterNetworkCallback(callback) }
	}.conflate().distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, NetworkState())

	actual val isCellular = networkState.map { it.transport == NetworkTransport.CELLULAR }
		.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, false)

	actual val isOnline = combine(networkState, serverState, preferenceManager.offlineModeFlow, sessionManager.sessionIdentity) { network, server, mode, identity ->
		if (identity.namespace.isEmpty()) return@combine false
		when (mode) {
			OfflineMode.Forced -> false
			OfflineMode.NoWiFi -> network.available && network.transport != NetworkTransport.CELLULAR && server == ServerConnectionState.Reachable
			else -> network.available && server == ServerConnectionState.Reachable
		}
	}.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, false)

	init {
		scope.launch {
			combine(networkState, sessionManager.sessionIdentity, preferenceManager.customHeadersFlow, preferenceManager.offlineModeFlow) { network, identity, headers, mode ->
				ProbeRequest(network, identity, headers, mode)
			}.collectLatest { (network, identity, _, mode) ->
				mutableServerState.value = ServerConnectionState.Unknown
				if (!network.available || identity.namespace.isEmpty() || mode == OfflineMode.Forced ||
					(mode == OfflineMode.NoWiFi && network.transport == NetworkTransport.CELLULAR)) return@collectLatest
				val connection = sessionManager.connectionFor(identity) ?: return@collectLatest
				val baseUrl = connection.profile.baseUrl.trimEnd('/')
				val path = if (connection.type == ServerType.JELLYFIN) "/System/Info/Public" else "/rest/ping.view"
				val backoff = ReachabilityBackoff()
				httpClientFactory.create(5_000, 8_000, 8_000, baseUrl, connection.profile.customHeaders).use { client ->
					while (sessionManager.sessionIdentity.value == identity) {
						if (mutableServerState.value != ServerConnectionState.Reachable) {
							mutableServerState.value = ServerConnectionState.Connecting
						}
						val result = try {
							val status = client.get(baseUrl + path).status
							when {
								status.isSuccess() -> ServerConnectionState.Reachable
								status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden -> ServerConnectionState.AuthenticationFailed
								else -> ServerConnectionState.Unreachable
							}
						} catch (error: CancellationException) {
							throw error
						} catch (error: Exception) {
							if (error::class.simpleName?.contains("SSL", true) == true) ServerConnectionState.TlsFailure
							else ServerConnectionState.Unreachable
						}
						if (sessionManager.sessionIdentity.value != identity) break
						mutableServerState.value = result
						if (result == ServerConnectionState.Reachable) backoff.reset()
						delay(reachabilityRetryDelay(result, backoff))
					}
				}
			}
		}
	}

	private data class ProbeRequest(val network: NetworkState, val identity: SessionIdentity, val headers: String, val mode: OfflineMode)

}

private fun NetworkCapabilities.toNetworkState(metered: Boolean): NetworkState {
	val transport = when {
		hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetworkTransport.VPN
		hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
		hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
		hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
		else -> NetworkTransport.OTHER
	}
	return NetworkState(
		available = true,
		validated = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
		transport = transport,
		metered = metered,
		known = true
	)
}
