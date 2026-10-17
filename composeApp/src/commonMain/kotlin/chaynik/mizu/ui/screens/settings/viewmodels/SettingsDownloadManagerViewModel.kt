package chaynik.mizu.ui.screens.settings.viewmodels

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import chaynik.mizu.data.database.dao.AlbumDao
import chaynik.mizu.data.database.dao.SongDao
import chaynik.mizu.data.database.entities.AlbumEntity
import chaynik.mizu.data.database.entities.DownloadEntity
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.data.database.entities.SongEntity
import chaynik.mizu.domain.manager.DownloadManager
import chaynik.mizu.domain.manager.StorageManager

@Immutable
data class DownloadedSongItem(
	val songId: String,
	val title: String,
	val artistName: String,
	val coverArtId: String?,
	val sizeBytes: Long
)

@Immutable
data class DownloadedAlbumItem(
	val albumId: String,
	val name: String,
	val artistName: String,
	val coverArtId: String?,
	val songIds: List<String>,
	val totalSongCount: Int,
	val sizeBytes: Long
)

@Immutable
data class DownloadOverview(
	val albums: List<DownloadedAlbumItem> = emptyList(),
	val songs: List<DownloadedSongItem> = emptyList(),
	val usedBytes: Long = 0L,
	val freeBytes: Long = 0L,
	val totalBytes: Long = 0L
)

/**
 * Builds the download manager content from raw database rows.
 * Only [DownloadStatus.DOWNLOADED] entries with a stored file path
 * count. Songs missing from the library database are skipped.
 */
internal fun buildDownloadOverview(
	downloads: List<DownloadEntity>,
	songs: List<SongEntity>,
	albums: List<AlbumEntity>,
	sizeOf: (String) -> Long
): DownloadOverview {
	val filePaths = downloads
		.filter { it.status == DownloadStatus.DOWNLOADED && it.filePath != null }
		.associate { it.songId to it.filePath!! }
	val songsById = songs.associateBy { it.songId }

	val songItems = filePaths.mapNotNull { (songId, path) ->
		val song = songsById[songId] ?: return@mapNotNull null
		DownloadedSongItem(
			songId = songId,
			title = song.title,
			artistName = song.artistName,
			coverArtId = song.coverArtId,
			sizeBytes = sizeOf(path)
		)
	}.sortedBy { it.title.lowercase() }
	val sizeBySongId = songItems.associate { it.songId to it.sizeBytes }

	val albumsById = albums.associateBy { it.albumId }
	val albumItems = songItems
		.mapNotNull { item -> songsById[item.songId]?.belongsToAlbumId?.let { it to item.songId } }
		.groupBy({ it.first }, { it.second })
		.mapNotNull { (albumId, songIds) ->
			val album = albumsById[albumId] ?: return@mapNotNull null
			DownloadedAlbumItem(
				albumId = albumId,
				name = album.name,
				artistName = album.artistName,
				coverArtId = album.coverArtId,
				songIds = songIds,
				totalSongCount = maxOf(album.songCount, songIds.size),
				sizeBytes = songIds.sumOf { sizeBySongId[it] ?: 0L }
			)
		}.sortedBy { it.name.lowercase() }

	return DownloadOverview(
		albums = albumItems,
		songs = songItems,
		usedBytes = songItems.sumOf { it.sizeBytes }
	)
}

class SettingsDownloadManagerViewModel(
	private val downloadManager: DownloadManager,
	private val songDao: SongDao,
	private val albumDao: AlbumDao,
	private val storageManager: StorageManager
) : ViewModel() {

	/** `null` until the first load finishes */
	val overview: StateFlow<DownloadOverview?> = downloadManager.allDownloads
		.map { downloads -> load(downloads) }
		.flowOn(Dispatchers.IO)
		.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

	private suspend fun load(downloads: List<DownloadEntity>): DownloadOverview {
		val songIds = downloads
			.filter { it.status == DownloadStatus.DOWNLOADED && it.filePath != null }
			.map { it.songId }
		val songs = songIds.chunked(CHUNK_SIZE).flatMap { songDao.getSongsByIds(it) }
		val albumIds = songs.mapNotNull { it.belongsToAlbumId }.distinct()
		val albums = albumIds.chunked(CHUNK_SIZE)
			.flatMap { albumDao.getAlbumsByIds(it) }
			.map { it.album }

		return buildDownloadOverview(
			downloads = downloads,
			songs = songs,
			albums = albums,
			sizeOf = storageManager::getFileSize
		).copy(
			freeBytes = storageManager.getFreeSpace(),
			totalBytes = storageManager.getTotalSpace()
		)
	}

	fun deleteSong(songId: String) {
		downloadManager.deleteDownload(songId)
	}

	fun deleteAlbum(album: DownloadedAlbumItem) {
		album.songIds.forEach(downloadManager::deleteDownload)
	}

	private companion object {
		const val CHUNK_SIZE = 500
	}
}
