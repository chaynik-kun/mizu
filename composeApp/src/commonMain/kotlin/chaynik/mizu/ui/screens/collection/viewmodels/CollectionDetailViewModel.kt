package chaynik.mizu.ui.screens.collection.viewmodels

import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.notice_deleted_download
import mizu.composeapp.generated.resources.notice_download_started
import mizu.composeapp.generated.resources.notice_removed_from_playlist
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.data.database.mappers.toDomainModel
import chaynik.mizu.domain.manager.ConnectivityManager
import chaynik.mizu.domain.manager.DownloadManager
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.domain.manager.SnackBarManager
import chaynik.mizu.domain.manager.PlaybackCacheManager
import chaynik.mizu.domain.models.DomainAlbum
import chaynik.mizu.domain.models.DomainPlaylist
import chaynik.mizu.domain.models.DomainAlbumInfo
import chaynik.mizu.domain.models.DomainSong
import chaynik.mizu.domain.models.DomainSongCollection
import chaynik.mizu.domain.repositories.AlbumRepository
import chaynik.mizu.domain.repositories.CollectionRepository
import chaynik.mizu.domain.repositories.SongRepository
import chaynik.mizu.ui.core.UiState
import chaynik.mizu.util.core.Logger

class CollectionDetailViewModel(
	private val collectionId: String,
	private val repository: CollectionRepository,
	private val songRepository: SongRepository,
	private val albumRepository: AlbumRepository,
	private val downloadManager: DownloadManager,
	private val sessionManager: SessionManager,
	private val snackBarManager: SnackBarManager,
	connectivityManager: ConnectivityManager,
	playbackCacheManager: PlaybackCacheManager
) : ViewModel() {

	val collectionState: StateFlow<UiState<DomainSongCollection>>
		field = MutableStateFlow<UiState<DomainSongCollection>>(UiState.Loading())
	private var refreshJob: Job? = null
	private var refreshingFromServer = false
	private val account = sessionManager.sessionIdentity.value

	val starred: StateFlow<Boolean>
		field = MutableStateFlow(false)

	val selectedSong: StateFlow<DomainSong?>
		field = MutableStateFlow(null)

	val albumInfoState: StateFlow<UiState<DomainAlbumInfo>>
		field = MutableStateFlow<UiState<DomainAlbumInfo>>(UiState.Loading())

	val selectedSongIsStarred: StateFlow<Boolean>
		field = MutableStateFlow(false)

	val selectedSongRating: StateFlow<Int>
		field = MutableStateFlow(0)

	val selectedAlbum: StateFlow<DomainAlbum?>
		field = MutableStateFlow(null)

	val selectedAlbumIsStarred: StateFlow<Boolean>
		field = MutableStateFlow(false)

	val selectedAlbumRating: StateFlow<Int>
		field = MutableStateFlow(0)

	val rating: StateFlow<Int>
		field = MutableStateFlow(0)

	val listState = LazyListState()

	val isOnline = connectivityManager.isOnline

	val allDownloads = downloadManager.allDownloads
		.stateIn(
			scope = viewModelScope,
			started = SharingStarted.Lazily,
			initialValue = emptyList()
		)

	val otherAlbums = collectionState.map { state ->
		(state.data as? DomainAlbum)?.let { it.artistId to it.id }
	}.distinctUntilChanged().flatMapLatest { album ->
		if (album == null) flowOf(emptyList()) else repository.getOtherAlbums(album.first, album.second)
	}.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

	init {
		viewModelScope.launch {
			combine(connectivityManager.isOnline, playbackCacheManager.fullyCachedSongIds) { online, cached -> online to cached }
				.collect { refreshCollection(false) }
		}
	}

	fun refreshCollection(fullRefresh: Boolean) {
		if (refreshingFromServer && !fullRefresh && refreshJob?.isActive == true) return
		refreshJob?.cancel()
		refreshingFromServer = fullRefresh
		refreshJob = viewModelScope.launch {
			sessionManager.withSession(account) {
				repository.getCollectionFlow(fullRefresh, collectionId).collect { state ->
					collectionState.value = state
					val album = state.data as? DomainAlbum ?: return@collect
					starred.value = albumRepository.isAlbumStarred(album)
					rating.value = albumRepository.getAlbumRating(album)
				}
				if (collectionState.value.data is DomainAlbum &&
					(fullRefresh || albumInfoState.value !is UiState.Success) && isOnline.value
				) {
					try {
						albumInfoState.value = UiState.Success(repository.getAlbumInfo(collectionId).toDomainModel())
					} catch (error: CancellationException) {
						throw error
					} catch (error: Exception) {
						albumInfoState.value = UiState.Error(error)
					}
				}
			}
		}
	}

	fun selectSong(song: DomainSong) {
		viewModelScope.launch {
			selectedSong.value = song
			selectedSongIsStarred.value = songRepository.isSongStarred(song)
			selectedSongRating.value = songRepository.getSongRating(song)
		}
	}

	fun selectAlbum(album: DomainAlbum) {
		viewModelScope.launch {
			selectedAlbum.value = album
			selectedAlbumIsStarred.value = albumRepository.isAlbumStarred(album)
			selectedAlbumRating.value = albumRepository.getAlbumRating(album)
		}
	}

	fun clearSelection() {
		selectedSong.value = null
		selectedAlbum.value = null
	}

	fun clearError() {
		collectionState.value.data?.let {
			collectionState.value = UiState.Success(it)
		}
	}

	fun removeFromPlaylist(position: Int, songId: String) {
		val playlist = collectionState.value.data as? DomainPlaylist ?: return
		if (!isOnline.value || playlist.readOnly == true || playlist.songs.getOrNull(position)?.id != songId) return
		clearSelection()
		viewModelScope.launch {
			try {
				repository.removePlaylistSong(account, playlist.id, songId, position)
				snackBarManager.notify(Res.string.notice_removed_from_playlist)
				refreshCollection(false)
			} catch (error: CancellationException) {
				throw error
			} catch (error: Exception) {
				collectionState.value = UiState.Error(error, collectionState.value.data)
			}
		}
	}

	fun starSelectedSong() {
		viewModelScope.launch {
			val selection = selectedSong.value ?: return@launch
			runCatching {
				songRepository.starSong(selection)
				selectedSongIsStarred.value = true
				refreshCollection(false)
			}
		}
	}

	fun unstarSelectedSong() {
		viewModelScope.launch {
			val selection = selectedSong.value ?: return@launch
			runCatching {
				songRepository.unstarSong(selection)
				selectedSongIsStarred.value = false
				refreshCollection(false)
			}
		}
	}

	fun rateSelectedSong(rating: Int) {
		viewModelScope.launch {
			val selection = selectedSong.value ?: return@launch
			runCatching {
				songRepository.rateSong(selection, rating)
				selectedSongRating.value = rating
			}
		}
	}

	fun rateAlbum(newRating: Int) {
		viewModelScope.launch {
			(collectionState.value.data as? DomainAlbum)?.let { album ->
				albumRepository.rateAlbum(album, newRating)
				rating.value = newRating
			}
		}
	}

	fun starAlbum(starred: Boolean) {
		viewModelScope.launch {
			runCatching {
				val collection = collectionState.value.data ?: return@launch
				if (collection !is DomainAlbum) return@launch
				if (starred) {
					albumRepository.starAlbum(collection)
				} else {
					albumRepository.unstarAlbum(collection)
				}
				refreshCollection(false)
			}
		}
	}

	fun rateSelectedAlbum(rating: Int) {
		viewModelScope.launch {
			selectedAlbum.value?.let { album ->
				albumRepository.rateAlbum(album, rating)
				selectedAlbumRating.value = rating
			}
		}
	}

	fun starSelectedAlbum(starred: Boolean) {
		viewModelScope.launch {
			runCatching {
				val collection = selectedAlbum.value ?: return@launch
				if (starred) {
					albumRepository.starAlbum(collection)
				} else {
					albumRepository.unstarAlbum(collection)
				}
				selectedAlbumIsStarred.value = starred
			}
		}
	}

	fun downloadSong(song: DomainSong) {
		downloadManager.downloadSong(song)
		snackBarManager.notify(Res.string.notice_download_started)
	}

	fun cancelDownload(songId: String) {
		downloadManager.cancelDownload(songId)
	}

	fun deleteDownload(songId: String) {
		downloadManager.deleteDownload(songId)
		snackBarManager.notify(Res.string.notice_deleted_download)
	}

	fun downloadAll() {
		val collection = collectionState.value.data ?: return
		viewModelScope.launch {
			downloadManager.downloadCollection(collection)
			snackBarManager.notify(Res.string.notice_download_started)
		}
	}

	fun cancelDownloadAll() {
		collectionState.value.data?.songs?.forEach {
			downloadManager.cancelDownload(it.id)
		}
	}

	fun collectionDownloadStatus(): Flow<DownloadStatus> {
		val songs = collectionState.value.data?.songs.orEmpty()
		return downloadManager.getCollectionDownloadStatus(songs.map { it.id })
	}
}
