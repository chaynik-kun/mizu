package chaynik.mizu.domain.repositories

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import chaynik.mizu.data.database.dao.AlbumDao
import chaynik.mizu.data.database.dao.PlaylistDao
import chaynik.mizu.data.database.dao.SongDao
import chaynik.mizu.data.database.mappers.toDomainModel
import chaynik.mizu.domain.manager.SessionIdentity
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.domain.manager.ConnectivityManager
import chaynik.mizu.domain.manager.PlaybackCacheManager
import chaynik.mizu.domain.manager.DownloadManager
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.domain.models.DomainAlbum
import chaynik.mizu.domain.models.DomainPlaylist
import chaynik.mizu.domain.models.DomainSongCollection
import chaynik.mizu.ui.core.UiState
import dev.zt64.subsonic.api.model.AlbumInfo as ApiAlbumInfo

class CollectionRepository(
	private val albumDao: AlbumDao,
	private val playlistDao: PlaylistDao,
	private val songDao: SongDao,
	private val dbRepository: DbRepository,
	private val sessionManager: SessionManager,
	private val downloadManager: DownloadManager,
	private val connectivityManager: ConnectivityManager,
	private val playbackCacheManager: PlaybackCacheManager
) {
	suspend fun getLocalData(collectionId: String): DomainSongCollection {
		val collection = albumDao.getAlbumById(collectionId)?.toDomainModel()
			?: playlistDao.getPlaylistById(collectionId)?.toDomainModel()
			?: error("The collection is not in the library")
		if (connectivityManager.isOnline.value) return collection
		val availableIds = downloadManager.getCurrentDownloads()
			.filter { it.status == DownloadStatus.DOWNLOADED }
			.mapTo(mutableSetOf()) { it.songId } + playbackCacheManager.fullyCachedSongIds.value
		val songs = collection.songs.filter { it.id in availableIds }
		return when (collection) {
			is DomainAlbum -> collection.copy(songs = songs, songCount = songs.size)
			is DomainPlaylist -> collection.copy(songs = songs, songCount = songs.size)
		}
	}

	private suspend fun refreshLocalData(collectionId: String): DomainSongCollection {
		when (val collection = getLocalData(collectionId)) {
			is DomainAlbum -> dbRepository.syncAlbum(collection.id).getOrThrow()
			is DomainPlaylist -> dbRepository.syncPlaylistSongs(collection.id).getOrThrow()
		}
		return getLocalData(collectionId)
	}

	fun getCollectionFlow(
		fullRefresh: Boolean,
		collectionId: String
	): Flow<UiState<DomainSongCollection>> = flow {
		val localData = try {
			getLocalData(collectionId)
		} catch (error: CancellationException) {
			throw error
		} catch (error: Exception) {
			emit(UiState.Error(error))
			return@flow
		}
		if (fullRefresh && connectivityManager.isOnline.value) {
			emit(UiState.Loading(data = localData))
			try {
				emit(UiState.Success(data = refreshLocalData(collectionId)))
			} catch (error: Exception) {
				if (error is CancellationException) throw error
				emit(UiState.Error(error = error, data = localData))
			}
		} else {
			emit(UiState.Success(data = localData))
		}
	}.flowOn(Dispatchers.IO)

	fun getOtherAlbums(artistId: String, albumId: String) = albumDao
		.getAlbumsByArtistExcluding(artistId, albumId)
		.map { it.map { album -> album.toDomainModel() } }

	suspend fun getSongById(songId: String) = songDao
		.getSongById(songId)
		?.toDomainModel()

	internal suspend fun removePlaylistSong(identity: SessionIdentity, playlistId: String, songId: String, position: Int) =
		dbRepository.removePlaylistSong(identity, playlistId, songId, position)

	suspend fun getAlbumInfo(albumId: String): ApiAlbumInfo {
		return sessionManager.withSession { it.getAlbumInfo(albumId) }
	}
}