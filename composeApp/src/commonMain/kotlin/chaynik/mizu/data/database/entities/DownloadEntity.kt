package chaynik.mizu.data.database.entities

import androidx.room3.Entity
import kotlinx.serialization.Serializable

@Serializable
@Entity(primaryKeys = ["namespace", "songId"])
data class DownloadEntity(
	val songId: String,
	val status: DownloadStatus,
	val progress: Float = 0f,
	val filePath: String? = null,
	val namespace: String = ""
)

@Serializable
enum class DownloadStatus {
	NOT_DOWNLOADED,
	DOWNLOADING,
	DOWNLOADED,
	FAILED
}
