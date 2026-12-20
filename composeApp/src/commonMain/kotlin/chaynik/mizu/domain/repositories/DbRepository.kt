package chaynik.mizu.domain.repositories

import androidx.room3.withWriteTransaction
import chaynik.mizu.data.database.CacheDatabase
import chaynik.mizu.data.database.entities.AlbumEntity
import chaynik.mizu.data.database.entities.ArtistEntity
import chaynik.mizu.data.database.entities.SongEntity
import chaynik.mizu.data.database.entities.SyncActionEntity
import chaynik.mizu.data.database.mappers.toDomainModel
import chaynik.mizu.data.database.mappers.toEntity
import chaynik.mizu.domain.manager.SessionIdentity
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.domain.models.DomainArtist
import chaynik.mizu.domain.models.DomainPlaylist
import chaynik.mizu.domain.server.MusicServerApi
import dev.zt64.subsonic.api.model.Album
import dev.zt64.subsonic.api.model.AlbumListType
import dev.zt64.subsonic.api.model.Playlist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.info_syncing
import mizu.composeapp.generated.resources.info_syncing_albums
import mizu.composeapp.generated.resources.info_syncing_finished
import mizu.composeapp.generated.resources.info_syncing_playlists
import org.jetbrains.compose.resources.StringResource

class DbRepository(private val db: CacheDatabase, private val sessionManager: SessionManager) {
	private val albumDao = db.albumDao()
	private val playlistDao = db.playlistDao()
	private val songDao = db.songDao()
	private val genreDao = db.genreDao()
	private val artistDao = db.artistDao()
	private val radioDao = db.radioDao()
	private val refreshLock = Mutex()

	private suspend fun <T> result(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
		try {
			Result.success(block())
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			Result.failure(e)
		}
	}

	private suspend fun <T> refresh(
		identity: SessionIdentity = sessionManager.sessionIdentity.value,
		block: suspend (MusicServerApi) -> T,
	): Result<T> = result {
		sessionManager.withSession(identity) { api -> refreshLock.withLock { block(api) } }
	}

	internal suspend fun <T> withPullLock(block: suspend () -> T): T = refreshLock.withLock { block() }

	private suspend fun <T> writePull(write: suspend (PendingPullActions) -> T): T = db.withWriteTransaction {
		write(PendingPullActions(db.syncActionDao().getPendingActions()))
	}

	private suspend fun SongEntity.overlay(pending: PendingPullActions) = if (songId !in pending) this else copy(
		starredAt = pending.starredAt(songId, starredAt) { songDao.getStarredAt(songId) },
		userRating = pending.rating(songId, userRating),
	)

	private suspend fun AlbumEntity.overlay(pending: PendingPullActions) = if (albumId !in pending) this else copy(
		starredAt = pending.starredAt(albumId, starredAt) { albumDao.getStarredAt(albumId) },
		userRating = pending.rating(albumId, userRating),
	)

	private suspend fun ArtistEntity.overlay(pending: PendingPullActions) = if (artistId !in pending) this else copy(
		starredAt = pending.starredAt(artistId, starredAt) { artistDao.getStarredAt(artistId) },
		userRating = pending.rating(artistId, userRating),
	)

	internal suspend fun saveLocalAction(action: SyncActionEntity, change: suspend () -> Unit) = db.withWriteTransaction {
		change()
		db.syncActionDao().enqueue(action)
	}

	internal suspend fun acknowledgePlaylistDeletion(action: SyncActionEntity) = db.withWriteTransaction {
		playlistDao.deletePlaylist(action.itemId)
		db.syncActionDao().removeAction(action.id)
	}

	internal suspend fun createPlaylist(identity: SessionIdentity, name: String, songIds: List<String>): DomainPlaylist =
		sessionManager.withSession(identity) { api ->
			refreshLock.withLock {
				val playlist = api.createPlaylist(name, songIds)
				val snapshot = api.getPlaylist(playlist.id).snapshot()
				check(snapshot.playlist.playlistId == playlist.id)
				writePull { pending ->
					persistPlaylist(snapshot, pending)
					checkNotNull(playlistDao.getPlaylistById(playlist.id)).toDomainModel()
				}
			}
		}

	internal suspend fun removePlaylistSong(identity: SessionIdentity, playlistId: String, songId: String, position: Int) {
		sessionManager.withSession(identity) { api ->
			refreshLock.withLock {
				api.removePlaylistSong(playlistId, songId, position)
				val updated = api.getPlaylist(playlistId)
				check(updated.id == playlistId)
				writePull { pending -> persistPlaylist(updated.snapshot(), pending) }
			}
		}
	}

	suspend fun removeEverything(): Result<Unit> = result {
		refreshLock.withLock {
			db.withWriteTransaction {
				playlistDao.clearAllPlaylists()
				songDao.clearAllSongs()
				albumDao.clearAllAlbums()
				genreDao.clearAllGenres()
				artistDao.clearAllArtists()
				radioDao.clearAllRadios()
				db.lyricDao().clearAllLyrics()
				db.syncActionDao().clearAllActions()
			}
		}
	}

	internal suspend fun syncEverything(
		identity: SessionIdentity, onProgress: (Float, StringResource) -> Unit,
	): Result<Unit> = refresh(identity) { api ->
		onProgress(0f, Res.string.info_syncing)
		val genres = api.getGenres().map { it.toEntity() }
		val artists = api.getArtists().flatMap { it.artists }.map { it.toEntity() }
		val radios = if (sessionManager.serverType.supportsRadio) api.getInternetRadioStations().map { it.toEntity() }
			else emptyList()
		val library = fetchLibrary(api) { progress ->
			onProgress(0.1f + progress * 0.65f, Res.string.info_syncing_albums)
		}
		onProgress(0.75f, Res.string.info_syncing_playlists)
		val playlists = fetchPlaylists(api) { progress ->
			onProgress(0.75f + progress * 0.2f, Res.string.info_syncing_playlists)
		}
		val albumIds = library.albums.mapTo(mutableSetOf()) { it.albumId }
		val librarySongIds = library.songs.mapTo(mutableSetOf()) { it.songId }
		writePull { pending ->
			val playlistOnlySongs = playlists.asSequence()
				.filterNot { pending.isPlaylistDeleted(it.playlist.playlistId) }
				.flatMap { it.songs.asSequence() }
				.filterNot { it.songId in librarySongIds }.distinctBy { it.songId }.toList()
			val validSongs = librarySongIds + playlistOnlySongs.map { it.songId }
			genreDao.insertGenres(genres)
			genreDao.deleteObsoleteGenres(genres.mapTo(mutableSetOf()) { it.genreName })
			artistDao.insertArtists(artists.map { it.overlay(pending) })
			artistDao.deleteObsoleteArtists(artists.mapTo(mutableSetOf()) { it.artistId })
			radioDao.insertRadios(radios)
			radioDao.deleteObsoleteRadios(radios.mapTo(mutableSetOf()) { it.radioId })
			persistLibrary(library, pending)
			persistSongs(playlistOnlySongs, pending)
			persistPlaylists(playlists, pending, writeNewSongs = false)
			albumDao.deleteObsoleteAlbums(albumIds)
			songDao.deleteObsoleteSongs(validSongs)
		}
		onProgress(1f, Res.string.info_syncing_finished)
	}

	suspend fun syncLibrarySongs(): Result<Unit> = refresh { api ->
		val library = fetchLibrary(api)
		writePull { pending -> persistLibrary(library, pending) }
	}

	suspend fun syncAlbum(albumId: String): Result<Unit> = refresh { api ->
		val album = api.getAlbum(albumId)
		check(album.id == albumId) { "The server returned a different album" }
		val entity = album.toEntity()
		val songs = album.songs.map { it.toEntity(entity.artistId, entity.artistName) }
		writePull { pending ->
			albumDao.insertAlbum(entity.overlay(pending))
			songDao.updateSongsByAlbumId(albumId, songs.map { it.overlay(pending) })
		}
	}

	suspend fun syncPlaylists(): Result<Unit> = refresh { api ->
		val snapshots = fetchPlaylists(api)
		writePull { pending -> persistPlaylists(snapshots, pending) }
	}

	suspend fun syncPlaylistSongs(playlistId: String): Result<Unit> = refresh { api ->
		val detail = api.getPlaylist(playlistId)
		check(detail.id == playlistId) { "The server returned a different playlist" }
		val snapshot = detail.snapshot()
		writePull { pending -> persistPlaylist(snapshot, pending) }
	}

	suspend fun syncGenres(): Result<Unit> = refresh { api ->
		val entities = api.getGenres().map { it.toEntity() }
		db.withWriteTransaction {
			genreDao.insertGenres(entities)
			genreDao.deleteObsoleteGenres(entities.mapTo(mutableSetOf()) { it.genreName })
		}
	}

	suspend fun syncArtists(): Result<Unit> = refresh { api ->
		val entities = api.getArtists().flatMap { it.artists }.map { it.toEntity() }
		writePull { pending ->
			artistDao.insertArtists(entities.map { it.overlay(pending) })
			artistDao.deleteObsoleteArtists(entities.mapTo(mutableSetOf()) { it.artistId })
		}
	}

	suspend fun syncRadios(): Result<Unit> = refresh { api ->
		val entities = if (sessionManager.serverType.supportsRadio) api.getInternetRadioStations().map { it.toEntity() }
			else emptyList()
		db.withWriteTransaction {
			radioDao.insertRadios(entities)
			radioDao.deleteObsoleteRadios(entities.mapTo(mutableSetOf()) { it.radioId })
		}
	}

	suspend fun fetchArtistMetadata(artistId: String): Result<DomainArtist> = refresh { api ->
		val info = api.getArtistInfo(artistId)
		val updated = db.withWriteTransaction {
			val current = artistDao.getArtistById(artistId) ?: error("Artist is not in the library")
			current.copy(
				biography = info.biography,
				similarArtistIds = info.similarArtists.map { it.id },
				lastFmUrl = info.lastFmUrl
			).also { artistDao.insertArtist(it) }
		}
		updated.toDomainModel()
	}

	private suspend fun fetchLibrary(api: MusicServerApi, progress: (Float) -> Unit = {}): LibrarySnapshot {
		val pageSize = 500
		val summaries = linkedMapOf<String, Album>()
		var offset = 0
		while (true) {
			val page = api.getAlbums(AlbumListType.AlphabeticalByName, pageSize, offset)
			if (page.isEmpty()) break
			val oldSize = summaries.size
			page.forEach { summaries[it.id] = it }
			check(oldSize < summaries.size) { "The server repeated the same album page" }
			offset += page.size
		}
		val catalog = api.getAudioCatalog()
		if (catalog != null) {
			val counts = catalog.groupingBy { it.albumId }.eachCount()
			val albums = summaries.values.map { it.toEntity().copy(songCount = counts[it.id] ?: 0) }
			progress(1f)
			return LibrarySnapshot(albums, catalog.map { it.toEntity() })
		}
		val albums = mapSnapshot(summaries.values.toList(), progress) { summary ->
			val album = api.getAlbum(summary.id)
			check(album.id == summary.id) { "The server returned a different album" }
			val entity = album.toEntity(summary.artistId, summary.artistName)
			entity to album.songs.map { it.toEntity(entity.artistId, entity.artistName) }
		}
		return LibrarySnapshot(albums.map { it.first }, albums.flatMap { it.second })
	}

	private suspend fun fetchPlaylists(api: MusicServerApi, progress: (Float) -> Unit = {}): List<PlaylistSnapshot> =
		mapSnapshot(api.getPlaylists().distinctBy { it.id }, progress) { summary ->
			val detail = api.getPlaylist(summary.id)
			check(detail.id == summary.id) { "The server returned a different playlist" }
			detail.snapshot()
		}

	private suspend fun persistLibrary(library: LibrarySnapshot, pending: PendingPullActions) {
		library.albums.chunked(500).forEach { albumDao.insertAlbums(it.map { album -> album.overlay(pending) }) }
		persistSongs(library.songs, pending)
	}

	private suspend fun persistSongs(songs: List<SongEntity>, pending: PendingPullActions) {
		songs.chunked(500).forEach { batch ->
			songDao.insertSongs(batch.map { it.overlay(pending) })
		}
	}

	private suspend fun persistPlaylists(
		snapshots: List<PlaylistSnapshot>, pending: PendingPullActions, writeNewSongs: Boolean = true,
	) = playlistDao.persistPlaylistSnapshots(snapshots, pending) { songs ->
		if (writeNewSongs) persistPlaylistSongs(songs, pending)
	}

	private suspend fun persistPlaylist(snapshot: PlaylistSnapshot, pending: PendingPullActions) {
		playlistDao.persistPlaylistSnapshot(snapshot, pending) { persistPlaylistSongs(it, pending) }
	}

	private suspend fun persistPlaylistSongs(songs: List<SongEntity>, pending: PendingPullActions) {
		songs.chunked(500).forEach { batch ->
			songDao.insertSongsIgnoringConflicts(batch.map { it.overlay(pending) })
		}
	}

	private fun Playlist.snapshot() = PlaylistSnapshot(toEntity(), songs.map { it.toEntity() })
	private data class LibrarySnapshot(val albums: List<AlbumEntity>, val songs: List<SongEntity>)
}

internal suspend fun <T, R> mapSnapshot(
	items: List<T>, progress: (Float) -> Unit = {}, fetch: suspend (T) -> R
): List<R> = buildList {
	for (batch in items.chunked(8)) {
		addAll(coroutineScope { batch.map { async { fetch(it) } }.awaitAll() })
		progress(size.toFloat() / items.size)
	}
}
