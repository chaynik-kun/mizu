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
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.data.database.entities.SyncActionType
import chaynik.mizu.data.database.mappers.toDomainModel
import chaynik.mizu.domain.manager.SyncManager
import chaynik.mizu.domain.manager.ratingAction
import chaynik.mizu.domain.manager.ConnectivityManager
import chaynik.mizu.domain.manager.PlaybackCacheManager
import chaynik.mizu.domain.models.DomainAlbum
import chaynik.mizu.domain.models.DomainAlbumListType
import chaynik.mizu.ui.core.UiState
import chaynik.mizu.util.core.toSqlQuery
import kotlin.time.Clock

class AlbumRepository(
	private val albumDao: AlbumDao,
	private val downloadManager: DownloadManager,
	private val syncManager: SyncManager,
	private val dbRepository: DbRepository,
	private val connectivityManager: ConnectivityManager,
	private val playbackCacheManager: PlaybackCacheManager
) {
	private suspend fun getLocalData(
		listType: DomainAlbumListType,
		reversed: Boolean
	): ImmutableList<DomainAlbum> {
		val downloadedSongIds = if (listType == DomainAlbumListType.Downloaded) {
			downloadManager.getCurrentDownloads()
				.filter { it.status == DownloadStatus.DOWNLOADED }
				.map { it.songId }
				.toSet()
		} else null

		val availableOfflineIds = if (!connectivityManager.isOnline.value) {
			downloadManager.getCurrentDownloads()
				.filter { it.status == DownloadStatus.DOWNLOADED }
				.mapTo(mutableSetOf()) { it.songId } + playbackCacheManager.fullyCachedSongIds.value
		} else null

		return albumDao
			.getAlbumsByQuery(listType.toSqlQuery())
			.map { it.toDomainModel() }
			.mapNotNull { album ->
				if (availableOfflineIds == null) album else {
					val songs = album.songs.filter { it.id in availableOfflineIds }
					album.takeIf { songs.isNotEmpty() }?.copy(songs = songs, songCount = songs.size)
				}
			}
			.let { if (reversed) it.asReversed() else it }
			.filter { album -> downloadedSongIds == null || downloadedSongIds.containsAll(album.songs.map { it.id }) }
			.toImmutableList()
	}

	private suspend fun refreshLocalData(
		listType: DomainAlbumListType,
		reversed: Boolean
	): ImmutableList<DomainAlbum> {
		dbRepository.syncLibrarySongs().getOrThrow()
		return getLocalData(listType, reversed)
	}

	fun getAlbumsFlow(
		fullRefresh: Boolean,
		listType: DomainAlbumListType,
		reversed: Boolean
	): Flow<UiState<ImmutableList<DomainAlbum>>> = flow {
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

	suspend fun isAlbumStarred(album: DomainAlbum) = albumDao.isAlbumStarred(album.id)
	suspend fun getAlbumRating(album: DomainAlbum) = albumDao.getAlbumRating(album.id) ?: 0

	suspend fun starAlbum(album: DomainAlbum) = syncManager.applyLocalAction(SyncActionType.STAR, album.id) {
		albumDao.setStarredAt(album.id, Clock.System.now())
	}

	suspend fun unstarAlbum(album: DomainAlbum) = syncManager.applyLocalAction(SyncActionType.UNSTAR, album.id) {
		albumDao.setStarredAt(album.id, null)
	}

	suspend fun rateAlbum(album: DomainAlbum, rating: Int) = syncManager.applyLocalAction(ratingAction(rating), album.id) {
		albumDao.setRating(album.id, rating)
	}
}
