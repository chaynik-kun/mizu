package chaynik.mizu.data.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import chaynik.mizu.data.database.entities.DownloadEntity
import kotlinx.coroutines.flow.Flow

internal const val LEGACY_DOWNLOAD_NAMESPACE = "legacy-unassigned"

@Dao
interface DownloadDao {
	@Insert(onConflict = OnConflictStrategy.REPLACE)
	suspend fun insertDownload(download: DownloadEntity)

	@Query("SELECT * FROM DownloadEntity WHERE namespace = :namespace AND songId = :songId")
	suspend fun getDownloadById(namespace: String, songId: String): DownloadEntity?

	@Query("SELECT * FROM DownloadEntity WHERE namespace = :namespace")
	fun getAllDownloads(namespace: String): Flow<List<DownloadEntity>>

	@Query("SELECT * FROM DownloadEntity WHERE namespace = :namespace")
	suspend fun getAllDownloadsList(namespace: String): List<DownloadEntity>

	@Query("DELETE FROM DownloadEntity WHERE namespace = :namespace AND songId = :songId")
	suspend fun deleteDownload(namespace: String, songId: String)

	@Query("DELETE FROM DownloadEntity WHERE namespace = :namespace AND songId = :songId AND status != 'DOWNLOADED'")
	suspend fun deleteIncompleteDownload(namespace: String, songId: String)

	@Query("""
		UPDATE DownloadEntity SET progress = :progress
		WHERE namespace = :namespace AND songId = :songId AND status = 'DOWNLOADING' AND progress < :progress
	""")
	suspend fun updateProgress(namespace: String, songId: String, progress: Float)

	@Query("""
		UPDATE DownloadEntity SET status = 'FAILED', progress = 0.0, filePath = NULL
		WHERE namespace = :namespace AND status = 'DOWNLOADING'
	""")
	suspend fun markInterruptedDownloads(namespace: String)

	@Query("DELETE FROM DownloadEntity WHERE namespace = :namespace")
	suspend fun clearAllDownloads(namespace: String)
}
