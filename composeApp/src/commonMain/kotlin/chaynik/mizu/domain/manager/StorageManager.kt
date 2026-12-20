package chaynik.mizu.domain.manager

import io.ktor.utils.io.ByteReadChannel

expect class StorageManager {
	fun getDownloadPath(namespace: String, songId: String, extension: String): String
	fun deleteFile(namespace: String, path: String): Boolean
	fun getFileSize(path: String): Long
	suspend fun saveFile(path: String, channel: ByteReadChannel, onCommitted: () -> Unit = {})
	fun getFreeSpace(): Long
	fun getTotalSpace(): Long
	fun recoverDownloads(namespace: String, retainedPaths: Set<String>)
	fun clearDownloads(namespace: String)
	fun clearLegacyDownloads()
}
