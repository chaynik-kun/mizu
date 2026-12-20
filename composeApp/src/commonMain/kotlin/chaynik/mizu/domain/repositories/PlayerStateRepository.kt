package chaynik.mizu.domain.repositories

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import okio.Path.Companion.toPath
import chaynik.mizu.util.core.synchronized

class PlayerStateRepository(
	private val dataStore: DataStore<Preferences>
) {
	private val legacyStateKey = stringPreferencesKey("player_ui_state_key")

	suspend fun saveState(namespace: String, stateJson: String) {
		if (namespace.isBlank()) return
		dataStore.edit { prefs ->
			prefs.remove(legacyStateKey)
			prefs[stateKey(namespace)] = stateJson
		}
	}

	suspend fun loadState(namespace: String): String? {
		if (namespace.isBlank()) return null
		return dataStore.data.map { prefs -> prefs[stateKey(namespace)] }.firstOrNull()
	}

	private fun stateKey(namespace: String) = stringPreferencesKey("player_ui_state_key:$namespace")

	companion object {
		const val DATASTORE_FILE_NAME = "playback_session.preferences_pb"

		private var instance: DataStore<Preferences>? = null

		fun getInstance(producePath: () -> String): DataStore<Preferences> {
			return instance ?: synchronized(this) {
				instance ?: PreferenceDataStoreFactory.createWithPath(
					produceFile = { producePath().toPath() }
				).also { instance = it }
			}
		}
	}
}
