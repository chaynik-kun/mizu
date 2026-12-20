package chaynik.mizu.ui.screens.share.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.ui.core.UiState
import kotlin.time.Clock
import kotlin.time.Duration

class ShareDialogViewModel(
	private val sessionManager: SessionManager
) : ViewModel() {
	val state: StateFlow<UiState<String?>>
		field = MutableStateFlow<UiState<String?>>(UiState.Success(null))

	fun share(
		id: String,
		expiry: Duration?
	) {
		val identity = sessionManager.sessionIdentity.value
		viewModelScope.launch {
			state.value = UiState.Loading()
			try {
				val expiration = expiry?.let { Clock.System.now() + it }
				val url = sessionManager.withSession(identity) {
					it.createShare(listOf(id), expiresAt = expiration).url
				}
				state.value = UiState.Success(url)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				state.value = UiState.Error(e)
			}
		}
	}
}
