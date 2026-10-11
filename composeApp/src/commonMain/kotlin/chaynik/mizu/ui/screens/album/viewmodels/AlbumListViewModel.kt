package chaynik.mizu.ui.screens.album.viewmodels

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.domain.manager.ConnectivityManager
import chaynik.mizu.domain.manager.PlaybackCacheManager
import chaynik.mizu.domain.models.DomainAlbum
import chaynik.mizu.domain.models.DomainAlbumListType
import chaynik.mizu.domain.repositories.AlbumRepository
import chaynik.mizu.ui.core.UiState

class AlbumListViewModel(
	initialListType: DomainAlbumListType = DomainAlbumListType.AlphabeticalByArtist,
	private val repository: AlbumRepository,
	private val sessionManager: SessionManager,
	connectivityManager: ConnectivityManager,
	playbackCacheManager: PlaybackCacheManager
) : ViewModel() {
	val albumsState: StateFlow<UiState<ImmutableList<DomainAlbum>>>
		field = MutableStateFlow<UiState<ImmutableList<DomainAlbum>>>(UiState.Loading())

	val selectedAlbum: StateFlow<DomainAlbum?>
		field = MutableStateFlow(null)

	val starred: StateFlow<Boolean>
		field = MutableStateFlow(false)

	val rating: StateFlow<Int>
		field = MutableStateFlow(0)

	val listType: StateFlow<DomainAlbumListType>
		field = MutableStateFlow(initialListType)

	val selectedReversed: StateFlow<Boolean>
		field = MutableStateFlow(false)

	val gridState = LazyGridState()

	// Keep RANDOM ordering stable across cache/connectivity emissions. A refresh
	// explicitly requested by the user is the only operation that reshuffles it.
	private var randomSnapshot: ImmutableList<DomainAlbum>? = null
	private var refreshJob: Job? = null

	init {
		viewModelScope.launch {
			combine(
				sessionManager.isLoggedIn,
				connectivityManager.isOnline,
				playbackCacheManager.fullyCachedSongIds
			) { loggedIn, online, cached -> Triple(loggedIn, online, cached) }
				.distinctUntilChanged()
				.collect { if (it.first) refreshAlbums(false) }
		}
	}

	fun refreshAlbums(fullRefresh: Boolean) {
		val type = listType.value
		if (!fullRefresh && type == DomainAlbumListType.Random) {
			randomSnapshot?.let {
				albumsState.value = UiState.Success(it)
				return
			}
		}
		refreshJob?.cancel()
		refreshJob = viewModelScope.launch {
			repository.getAlbumsFlow(fullRefresh, type, selectedReversed.value).collect { state ->
				albumsState.value = state
				if (type == DomainAlbumListType.Random && state is UiState.Success) {
					randomSnapshot = state.data
				}
			}
		}
	}

	fun selectAlbum(album: DomainAlbum) {
		viewModelScope.launch {
			selectedAlbum.value = album
			starred.value = repository.isAlbumStarred(album)
			rating.value = repository.getAlbumRating(album)
		}
	}

	fun clearSelection() {
		selectedAlbum.value = null
	}

	fun starAlbum(isStarred: Boolean) {
		viewModelScope.launch {
			val selection = selectedAlbum.value ?: return@launch
			runCatching {
				if (isStarred) {
					repository.starAlbum(selection)
				} else {
					repository.unstarAlbum(selection)
				}
				starred.value = isStarred
			}
		}
	}

	fun setRating(newRating: Int) {
		viewModelScope.launch {
			val selection = selectedAlbum.value ?: return@launch
			runCatching {
				rating.value = newRating
				repository.rateAlbum(selection, newRating)
			}
		}
	}

	fun setListType(newListType: DomainAlbumListType) {
		if (listType.value != newListType) randomSnapshot = null
		listType.value = newListType
		refreshAlbums(false)
	}

	fun setReversed(reversed: Boolean) {
		selectedReversed.value = reversed
		refreshAlbums(false)
	}

	fun clearError() {
		albumsState.value = UiState.Success(albumsState.value.data ?: persistentListOf())
	}
}
