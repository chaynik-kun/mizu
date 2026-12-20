package chaynik.mizu.domain.repositories

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerStateRepositoryTest {
	@Test
	fun eachAccountRestoresOnlyItsOwnSavedQueue() = runTest {
		val repository = PlayerStateRepository(PlaybackPreferences(preferencesOf()))
		repository.saveState("account-a", "queue-a")
		repository.saveState("account-b", "queue-b")
		repository.saveState("", "logged-out")
		assertEquals("queue-a", repository.loadState("account-a"))
		assertEquals("queue-b", repository.loadState("account-b"))
		assertNull(repository.loadState("account-c"))
		assertNull(repository.loadState(""))
	}

	@Test
	fun unattributedLegacyQueueIsNotRestoredAndIsRemovedOnSave() = runTest {
		val legacyKey = stringPreferencesKey("player_ui_state_key")
		val store = PlaybackPreferences(preferencesOf(legacyKey to "unknown-account-queue"))
		val repository = PlayerStateRepository(store)
		assertNull(repository.loadState("account-a"))
		repository.saveState("account-a", "queue-a")
		assertNull(store.data.value[legacyKey])
		assertEquals("queue-a", repository.loadState("account-a"))
	}

	private class PlaybackPreferences(initial: Preferences) : DataStore<Preferences> {
		override val data = MutableStateFlow(initial)

		override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
			transform(data.value).also { data.value = it }
	}
}
