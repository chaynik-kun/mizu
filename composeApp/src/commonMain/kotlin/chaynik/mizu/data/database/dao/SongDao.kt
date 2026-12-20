package chaynik.mizu.data.database.dao

import kotlin.time.Instant
import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import chaynik.mizu.data.database.entities.SongEntity
import chaynik.mizu.util.core.Logger

@Dao
interface SongDao {
	@Query("SELECT * FROM SongEntity WHERE songId = :songId LIMIT 1")
	suspend fun getSongById(songId: String): SongEntity?

	@Upsert
	suspend fun insertSong(song: SongEntity)

	@Upsert
	suspend fun insertSongs(songs: List<SongEntity>)

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	suspend fun insertSongsIgnoringConflicts(songs: List<SongEntity>)

	@Query("SELECT * FROM SongEntity")
	suspend fun getAllSongs(): List<SongEntity>

	@Query("SELECT * FROM SongEntity ORDER BY title COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
	suspend fun getSongsPage(limit: Int, offset: Int): List<SongEntity>

	@Query("SELECT SongEntity.* FROM SongEntity LEFT JOIN AlbumEntity ON SongEntity.belongsToAlbumId = AlbumEntity.albumId ORDER BY AlbumEntity.createdAt DESC, SongEntity.title COLLATE NOCASE LIMIT :limit OFFSET :offset")
	suspend fun getRecentlyAddedPage(limit: Int, offset: Int): List<SongEntity>

	@Query("SELECT * FROM SongEntity ORDER BY RANDOM() LIMIT :limit")
	suspend fun getRandomSongs(limit: Int): List<SongEntity>

	@Query("SELECT * FROM SongEntity WHERE artistId = :artistId ORDER BY title COLLATE NOCASE LIMIT :limit OFFSET :offset")
	suspend fun getSongsByArtistPage(artistId: String, limit: Int, offset: Int): List<SongEntity>

	@Query("SELECT * FROM SongEntity WHERE belongsToAlbumId = :albumId")
	suspend fun getSongsByAlbumId(albumId: String): List<SongEntity>

	@Query("DELETE FROM SongEntity WHERE songId = :songId")
	suspend fun deleteSong(songId: String)

	// TODO
	@Query("SELECT EXISTS(SELECT 1 FROM SongEntity WHERE songId = :songId AND starredAt IS NOT NULL)")
	suspend fun isSongStarred(songId: String): Boolean

	@Query("SELECT userRating FROM SongEntity WHERE songId = :songId")
	suspend fun getSongRating(songId: String): Int?

	@Query("SELECT starredAt FROM SongEntity WHERE songId = :id")
	suspend fun getStarredAt(id: String): Instant?

	@Query("DELETE FROM SongEntity")
	suspend fun clearAllSongs()

	@Query("SELECT songId FROM SongEntity")
	suspend fun getAllSongIds(): List<String>

	@Query("SELECT * FROM SongEntity WHERE songId IN (:ids)")
	suspend fun getSongsByIds(ids: List<String>): List<SongEntity>

	@Query("SELECT * FROM SongEntity WHERE title LIKE '%' || :query || '%' COLLATE NOCASE")
	suspend fun searchSongsList(query: String): List<SongEntity>

	@Query("SELECT * FROM SongEntity WHERE title LIKE '%' || :query || '%' COLLATE NOCASE ORDER BY title COLLATE NOCASE LIMIT :limit")
	suspend fun searchSongs(query: String, limit: Int): List<SongEntity>

	@Query("UPDATE SongEntity SET belongsToAlbumId = NULL WHERE songId = :songId AND belongsToAlbumId = :albumId")
	suspend fun detachSongFromAlbum(songId: String, albumId: String)

	@Transaction
	suspend fun updateSongsByAlbumId(albumId: String, remoteSongs: List<SongEntity>) {
		val remoteIds = remoteSongs.map { it.songId }.toSet()
		getSongsByAlbumId(albumId).forEach { localSong ->
			if (localSong.songId !in remoteIds) {
				Logger.w("SongDao", "song ${localSong.songId} no longer belongs to album $albumId")
				detachSongFromAlbum(localSong.songId, albumId)
			}
		}
		insertSongs(remoteSongs)
	}

	@Transaction
	suspend fun updateAllSongs(remoteSongs: List<SongEntity>) {
		val remoteIds = remoteSongs.map { it.songId }.toSet()
		getAllSongIds().forEach { localId ->
			if (localId !in remoteIds) {
				Logger.w("SongDao", "song $localId no longer exists remotely")
				deleteSong(localId)
			}
		}
		insertSongs(remoteSongs)
	}

	@Transaction
	suspend fun deleteObsoleteSongs(remoteIds: Set<String>) {
		getAllSongIds().forEach { localId ->
			if (localId !in remoteIds) {
				Logger.w("SongDao", "song $localId no longer exists remotely")
				deleteSong(localId)
			}
		}
	}

	@Query("UPDATE SongEntity SET starredAt = :starredAt WHERE songId = :id")
	suspend fun setStarredAt(id: String, starredAt: Instant?)

	@Query("UPDATE SongEntity SET userRating = :rating WHERE songId = :id")
	suspend fun setRating(id: String, rating: Int)
}
