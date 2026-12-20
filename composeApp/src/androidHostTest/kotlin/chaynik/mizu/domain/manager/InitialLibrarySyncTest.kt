package chaynik.mizu.domain.manager

import chaynik.mizu.domain.server.JellyfinHttpException
import chaynik.mizu.ui.core.LoginUiState
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class InitialLibrarySyncTest {
	private val account = SessionIdentity("first", 1)

	@Test
	fun restoredCredentialsWithoutACompletedPullDoNotOpenHome() {
		val initialSync = InitialLibrarySync(MapSettings())
		assertEquals(LoginUiState.NeedsInitialSync(), initialSync.restoredState(account, hasSyncedLibrary = false))
		assertEquals(LoginUiState.Success, initialSync.restoredState(account, hasSyncedLibrary = true))
		assertEquals(LoginUiState.Idle, initialSync.restoredState(SessionIdentity(), hasSyncedLibrary = true))
	}

	@Test
	fun retryUsesTheSameAccountAndClearsItsPersistedFailureOnlyOnSuccess() = runTest {
		val settings = MapSettings()
		val failed = LoginUiState.NeedsInitialSync(InitialSyncFailure.AuthorizationRequired)
		assertEquals(failed, InitialLibrarySync(settings).complete(account) {
			Result.failure(JellyfinHttpException(401, "GET Items"))
		})

		val restarted = InitialLibrarySync(settings)
		val restored = account.copy(generation = 2)
		assertEquals(failed, restarted.restoredState(restored, hasSyncedLibrary = false))
		assertEquals(LoginUiState.Success, restarted.restoredState(SessionIdentity("other", 3), hasSyncedLibrary = true))
		assertEquals(LoginUiState.Success, restarted.complete(restored) { Result.success(Unit) })
		assertEquals(LoginUiState.Success, InitialLibrarySync(settings).restoredState(restored, hasSyncedLibrary = true))
	}

	@Test
	fun cancellationIsNotSavedAsASyncFailure() = runTest {
		val initialSync = InitialLibrarySync(MapSettings())
		assertFailsWith<CancellationException> { initialSync.complete(account) { throw CancellationException() } }
		assertEquals(LoginUiState.NeedsInitialSync(), initialSync.restoredState(account, hasSyncedLibrary = false))
	}
}
