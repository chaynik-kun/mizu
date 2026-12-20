package chaynik.mizu.domain.manager

import chaynik.mizu.domain.server.JellyfinHttpException
import chaynik.mizu.ui.core.LoginUiState
import com.russhwolf.settings.Settings
import dev.zt64.subsonic.api.model.SubsonicErrorCode
import dev.zt64.subsonic.api.model.SubsonicException
import io.ktor.client.plugins.ClientRequestException
import kotlinx.coroutines.CancellationException

internal class InitialLibrarySync(private val settings: Settings) {
	fun restoredState(session: SessionIdentity, hasSyncedLibrary: Boolean): LoginUiState {
		if (session.namespace.isEmpty()) return LoginUiState.Idle
		val saved = settings.getStringOrNull(failureKey(session))
		val failure = InitialSyncFailure.entries.firstOrNull { it.name == saved }
		return if (hasSyncedLibrary && failure == null) LoginUiState.Success else LoginUiState.NeedsInitialSync(failure)
	}

	suspend fun complete(session: SessionIdentity, sync: suspend () -> Result<Unit>): LoginUiState = try {
		sync().getOrThrow()
		clearFailure(session)
		LoginUiState.Success
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		val failure = InitialSyncFailure.from(e)
		settings.putString(failureKey(session), failure.name)
		LoginUiState.NeedsInitialSync(failure)
	}

	fun clearFailure(session: SessionIdentity) {
		if (session.namespace.isNotEmpty()) settings.remove(failureKey(session))
	}

	private fun failureKey(session: SessionIdentity) = "initialSyncFailure.${session.namespace}"
}

enum class InitialSyncFailure {
	AuthorizationRequired, UnknownHost, Timeout, Tls, Generic;

	companion object {
		internal fun from(error: Exception): InitialSyncFailure {
			val causes = generateSequence<Throwable>(error) { it.cause }.toList()
			return when {
				causes.any { cause ->
					when (cause) {
						is JellyfinHttpException -> cause.statusCode == 401 || cause.statusCode == 403
						is ClientRequestException -> cause.response.status.value.let { it == 401 || it == 403 }
						is SubsonicException -> cause.code in setOf(SubsonicErrorCode.WRONG_USERNAME_OR_PASSWORD, SubsonicErrorCode.UNAUTHORIZED)
						else -> false
					}
				} -> AuthorizationRequired
				causes.any { it::class.simpleName == "UnknownHostException" } -> UnknownHost
				causes.any { it::class.simpleName?.contains("Timeout", ignoreCase = true) == true } -> Timeout
				causes.any { it::class.simpleName?.let { name -> "SSL" in name || "Certificate" in name } == true } -> Tls
				else -> Generic
			}
		}
	}
}
