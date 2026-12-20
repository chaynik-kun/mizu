package chaynik.mizu.domain.repositories

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import chaynik.mizu.data.database.dao.AlbumDao
import chaynik.mizu.domain.manager.DownloadManager
import chaynik.mizu.data.database.dao.SongDao
import chaynik.mizu.data.database.entities.SyncActionType
import chaynik.mizu.data.database.mappers.toDomainModel
import chaynik.mizu.domain.manager.SyncManager
import chaynik.mizu.domain.manager.ratingAction
import chaynik.mizu.domain.manager.ConnectivityManager
import chaynik.mizu.domain.manager.PlaybackCacheManager
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.domain.models.DomainSong
import chaynik.mizu.domain.models.DomainSongListType
import chaynik.mizu.ui.core.UiState
import chaynik.mizu.util.core.sortedByListType
import kotlin.time.Clock

class SongRepository(
	private val songDao: SongDao,
	private val albumDao: AlbumDao,
	private val downloadManager: DownloadManager,
	private val dbRepository: DbRepository,
	private val syncManager: SyncManager,
	private val connectivityManager: ConnectivityManager,
	private val playbackCacheManager: PlaybackCacheManager
) {
	suspend fun getAllSongs(): List<DomainSong> {
		return filterForAvailability(songDao.getAllSongs().map { it.toDomainModel() })
	}

	private suspend fun filterForAvailability(songs: List<DomainSong>): List<DomainSong> {
		if (connectivityManager.isOnline.value) return songs
		val downloadedIds = downloadManager.getCurrentDownloads()
			.filter { it.status == DownloadStatus.DOWNLOADED }
			.mapTo(mutableSetOf()) { it.songId }
		val availableIds = downloadedIds + playbackCacheManager.fullyCachedSongIds.value
		return songs.filter { it.id in availableIds }
	}

	private suspend fun getLocalData(
		listType: DomainSongListType,
		reversed: Boolean
	): ImmutableList<DomainSong> {
		val songs = filterForAvailability(songDao
			.getAllSongs()
			.map { it.toDomainModel() })
		val filtered = songs
			.toImmutableList()
			.sortedByListType(
				listType,
				downloads = downloadManager.getCurrentDownloads(),
				albums = albumDao.getAllAlbumsList().map { it.toDomainModel() }
			)

		return if (reversed) {
			filtered.reversed().toImmutableList()
		} else {
			filtered
		}
	}

	private suspend fun refreshLocalData(
		listType: DomainSongListType,
		reversed: Boolean
	): ImmutableList<DomainSong> {
		dbRepository.syncLibrarySongs().getOrThrow()
		return getLocalData(listType, reversed)
	}

	fun getSongsFlow(
		fullRefresh: Boolean,
		listType: DomainSongListType,
		reversed: Boolean
	): Flow<UiState<ImmutableList<DomainSong>>> = flow {
		val localData = getLocalData(listType, reversed)
		if (fullRefresh) {
			emit(UiState.Loading(data = localData))
			try {
				emit(UiState.Success(data = refreshLocalData(listType, reversed)))
			} catch (error: Exception) {
				if (error is CancellationException) throw error
				emit(UiState.Error(error = error, data = localData))
			}
		} else {
			emit(UiState.Success(data = localData))
		}
	}.flowOn(Dispatchers.IO)

	suspend fun isSongStarred(song: DomainSong) = songDao.isSongStarred(song.id)
	suspend fun getSongRating(song: DomainSong) = songDao.getSongRating(song.id) ?: 0
	suspend fun starSong(song: DomainSong) = syncManager.applyLocalAction(SyncActionType.STAR, song.id) {
		songDao.setStarredAt(song.id, Clock.System.now())
	}

	suspend fun unstarSong(song: DomainSong) = syncManager.applyLocalAction(SyncActionType.UNSTAR, song.id) {
		songDao.setStarredAt(song.id, null)
	}

	suspend fun rateSong(song: DomainSong, rating: Int) = syncManager.applyLocalAction(ratingAction(rating), song.id) {
		songDao.setRating(song.id, rating)
	}
}
