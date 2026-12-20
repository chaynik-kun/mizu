package chaynik.mizu.domain.manager

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import chaynik.mizu.domain.repositories.DbRepository
import chaynik.mizu.domain.server.ServerType
import chaynik.mizu.ui.core.LoginUiState
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.info_syncing

class LoginManager(
	private val repository: DbRepository,
	private val sessionManager: SessionManager,
	private val syncManager: SyncManager,
	settings: Settings,
) {
	val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
	private val initialSync = InitialLibrarySync(settings)

	val loginState: StateFlow<LoginUiState>
		field = MutableStateFlow(initialSync.restoredState(sessionManager.sessionIdentity.value, syncManager.hasSyncedLibrary))

	val instanceState = TextFieldState(sessionManager.instanceUrl)
	val usernameState = TextFieldState(sessionManager.username)
	val passwordState = TextFieldState()
	var serverType by mutableStateOf(sessionManager.lastServerType)

	var instanceError by mutableStateOf(false)
		private set
	var usernameError by mutableStateOf(false)
		private set
	var passwordError by mutableStateOf(false)
		private set

	fun validateInstance() {
		instanceError = instanceState.text.isBlank()
	}

	fun validateUsername() {
		usernameError = usernameState.text.isBlank()
	}

	fun validatePassword() {
		passwordError = passwordState.text.isBlank()
	}

	fun validateStuff(): Boolean {
		validateInstance()
		validateUsername()
		validatePassword()
		return !instanceError && !usernameError && !passwordError
	}

	private fun beginTransition(): Boolean {
		val previous = loginState.value
		if (previous is LoginUiState.Loading || previous is LoginUiState.Syncing) return false
		return loginState.compareAndSet(previous, LoginUiState.Loading)
	}

	private fun loginUrl(): String {
		val url = instanceState.text.toString().trim().trimEnd('/')
		return if (url.startsWith("https://", true) || url.startsWith("http://", true)) url else "https://$url"
	}

	internal fun loginHeaderAccount(): String? {
		val url = loginUrl()
		val user = usernameState.text.toString().trim()
		if (user.isEmpty() || normalizedOrigin(url) == null) return null
		return accountNamespace(url, serverType, user)
	}

	fun login(): Boolean {
		if (loginState.value is LoginUiState.NeedsInitialSync) {
			retryInitialSync()
			return true
		}
		if (!validateStuff()) return false
		if (!beginTransition()) return true
		val url = loginUrl()
		val username = usernameState.text.toString().trim()
		val password = passwordState.text.toString()
		val selectedType = serverType
		scope.launch {
			try {
				if (url.startsWith("http://", true) && !sessionManager.isInsecureHttpAllowed()) {
					throw LoginException(LoginErrorCode.InsecureHttp)
				}

				sessionManager.login(url, username, password, selectedType) {
					repository.removeEverything().getOrThrow()
				}
			} catch (e: CancellationException) {
				loginState.value = restoredState()
				throw e
			} catch (e: Exception) {
				loginState.value = LoginUiState.Error(e)
				return@launch
			}
			val session = sessionManager.sessionIdentity.value
			withContext(Dispatchers.Main) { passwordState.edit { replace(0, length, "") } }
			syncAuthenticatedSession(session)
		}
		return true
	}

	fun retryInitialSync() {
		val previous = loginState.value as? LoginUiState.NeedsInitialSync ?: return
		if (!loginState.compareAndSet(previous, LoginUiState.Syncing(0f, Res.string.info_syncing))) return
		val session = sessionManager.sessionIdentity.value
		scope.launch { syncAuthenticatedSession(session) }
	}

	private suspend fun syncAuthenticatedSession(session: SessionIdentity) {
		loginState.value = LoginUiState.Syncing(0f, Res.string.info_syncing)
		try {
			loginState.value = initialSync.complete(session) {
				syncManager.syncAfterLogin(session) { progress, message ->
					loginState.value = LoginUiState.Syncing(progress, message)
				}
			}
		} catch (e: CancellationException) {
			loginState.value = restoredState()
			throw e
		}
	}

	private fun restoredState() = initialSync.restoredState(sessionManager.sessionIdentity.value, syncManager.hasSyncedLibrary)

	fun logout() {
		if (!beginTransition()) return
		val session = sessionManager.sessionIdentity.value
		scope.launch {
			try {
				sessionManager.logout { repository.removeEverything().getOrThrow() }
				initialSync.clearFailure(session)
				loginState.value = LoginUiState.Idle
			} catch (e: CancellationException) {
				loginState.value = LoginUiState.Idle
				throw e
			} catch (e: Exception) {
				loginState.value = LoginUiState.Error(e)
			}
		}
	}
}
