package chaynik.mizu.ui.core

import chaynik.mizu.domain.manager.InitialSyncFailure
import org.jetbrains.compose.resources.StringResource

sealed class LoginUiState {
	object Idle : LoginUiState()
	object Loading : LoginUiState()
	object Success : LoginUiState()
	data class Syncing(val progress: Float, val message: StringResource) : LoginUiState()
	data class NeedsInitialSync(val failure: InitialSyncFailure? = null) : LoginUiState()
	data class Error(val error: Exception) : LoginUiState()
}
