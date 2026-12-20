package chaynik.mizu.shared

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import chaynik.mizu.domain.manager.ConnectivityManager
import chaynik.mizu.domain.manager.DownloadManager
import chaynik.mizu.domain.manager.PreferenceManager
import chaynik.mizu.domain.manager.SessionIdentity
import chaynik.mizu.domain.models.DomainExplicitStatus
import chaynik.mizu.domain.models.DomainRadio
import chaynik.mizu.domain.models.DomainSong
import chaynik.mizu.domain.models.DomainSongCollection
import chaynik.mizu.domain.models.settings.ExplicitContentPlayback
import chaynik.mizu.domain.repositories.PlayerStateRepository
import chaynik.mizu.ui.core.PlayerUiState
import chaynik.mizu.util.core.Logger
import kotlin.time.Duration

internal enum class PreviousPlaybackAction { PreviousItem, RestartCurrent }

internal fun previousPlaybackAction(hasPreviousMediaItem: Boolean): PreviousPlaybackAction =
	if (hasPreviousMediaItem) PreviousPlaybackAction.PreviousItem else PreviousPlaybackAction.RestartCurrent

internal fun timelineSongAt(index: Int, mediaId: String?, queue: List<DomainSong>): DomainSong? =
	queue.getOrNull(index)?.takeIf { mediaId == null || it.id == mediaId }

internal fun timelineItemMatches(index: Int, mediaId: String?, queueIds: List<String>): Boolean =
	queueIds.getOrNull(index) == mediaId

abstract class MediaPlayerViewModel(
	private val stateRepository: PlayerStateRepository,
	protected val connectivityManager: ConnectivityManager,
	protected val downloadManager: DownloadManager,
	protected val preferenceManager: PreferenceManager
) : ViewModel() {

	@Suppress("PropertyName")
	protected val _uiState = MutableStateFlow(PlayerUiState())
	val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

	protected fun isExplicit(song: DomainSong): Boolean {
		return song.explicitStatus == DomainExplicitStatus.Explicit
			&& preferenceManager.explicitContentPlayback != ExplicitContentPlayback.Allowed
	}

	protected fun startPlaybackPersistence(sessionIdentity: StateFlow<SessionIdentity>) {
		viewModelScope.launch {
			sessionIdentity.collectLatest { identity ->
				val namespace = identity.namespace
				if (namespace.isEmpty()) return@collectLatest
				restoreState(identity, sessionIdentity)
				checkpointPlaybackState(uiState, PlayerUiState::checkpointStructure) { state ->
					if (sessionIdentity.value == identity) saveStateInternal(namespace, state)
				}
			}
		}
	}

	abstract fun addToQueueSingle(song: DomainSong, notify: Boolean = true)
	abstract fun addToQueue(collection: DomainSongCollection, notify: Boolean = true)
	abstract fun addToQueue(songs: List<DomainSong>, notify: Boolean = true)
	abstract fun removeFromQueue(index: Int)
	abstract fun moveQueueItem(fromIndex: Int, toIndex: Int)
	abstract fun clearQueue()
	abstract fun playAt(index: Int, autoPlay: Boolean = true)
	abstract fun playNextSingle(song: DomainSong)
	abstract fun playNext(collection: DomainSongCollection)
	abstract fun playRadio(radio: DomainRadio)
	abstract fun pause()
	abstract fun resume()
	abstract fun seek(normalized: Float)
	abstract fun seekTo(position: Duration)
	open fun debugLyricsTap(songId: String, lineIndex: Int, text: String, timestamp: Duration?, metadataDuration: Duration) = Unit
	abstract fun next()
	abstract fun previous()
	abstract fun toggleShuffle()
	abstract fun toggleRepeat()
	abstract fun shufflePlay(collection: DomainSongCollection)
	abstract fun setPlaybackSpeed(value: Float)

	open fun playNow(song: DomainSong) {
		clearQueue()
		addToQueueSingle(song, notify = false)
		playAt(0)
	}

	open fun playNow(collection: DomainSongCollection, startIndex: Int = 0) {
		clearQueue()
		addToQueue(collection, notify = false)
		playAt(startIndex)
	}

	open fun playNow(songs: List<DomainSong>, startIndex: Int = 0) {
		clearQueue()
		addToQueue(songs, notify = false)
		playAt(startIndex)
	}

	fun togglePlay() {
		if (!uiState.value.isPaused) {
			pause()
		} else {
			resume()
		}
	}

	protected abstract suspend fun syncPlayerWithState(identity: SessionIdentity, state: PlayerUiState)

	private suspend fun restoreState(identity: SessionIdentity, sessionIdentity: StateFlow<SessionIdentity>) {
		try {
			val savedJson = stateRepository.loadState(identity.namespace)?.takeIf { it.isNotBlank() } ?: return
			if (sessionIdentity.value != identity || _uiState.value.queue.isNotEmpty()) return
			val restoredState = Json.decodeFromJsonElement<PlayerUiState>(Json.parseToJsonElement(savedJson))
			val stateToApply = restoredState.copy(isPaused = true, isLoading = false)
			syncPlayerWithState(identity, stateToApply)
		} catch (error: CancellationException) {
			throw error
		} catch (error: Exception) {
			Logger.e("MediaPlayerViewModel", "Failed to restore state", error)
		}
	}

	private suspend fun saveStateInternal(namespace: String, state: PlayerUiState) {
		try {
			val jsonString = Json.encodeToString(state)
			stateRepository.saveState(namespace, jsonString)
		} catch (error: CancellationException) {
			throw error
		} catch (error: Exception) {
			Logger.e("MediaPlayerViewModel", "Failed to save state", error)
		}
	}
}

private data class PlaybackStructure(
	val queue: List<DomainSong>,
	val index: Int,
	val paused: Boolean,
	val repeat: Int,
	val shuffle: Boolean,
	val speed: Float,
)

private fun PlayerUiState.checkpointStructure() = PlaybackStructure(queue, currentIndex, isPaused, repeatMode, isShuffleEnabled, playbackSpeed)
