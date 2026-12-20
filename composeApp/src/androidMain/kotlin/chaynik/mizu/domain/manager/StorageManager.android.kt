package chaynik.mizu.domain.manager

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

actual class StorageManager(private val context: Context) {
	private val files by lazy { DownloadFileStore(File(context.filesDir, "downloads-v2")) }

	actual fun getDownloadPath(namespace: String, songId: String, extension: String): String =
		files.path(namespace, songId, extension)

	actual fun deleteFile(namespace: String, path: String): Boolean = files.delete(namespace, File(path))

	actual fun getFileSize(path: String): Long = runCatching { File(path).length() }.getOrDefault(0L)

	actual suspend fun saveFile(path: String, channel: ByteReadChannel, onCommitted: () -> Unit) =
		files.save(File(path), channel, onCommitted)

	actual fun getFreeSpace(): Long = runCatching { context.filesDir.usableSpace }.getOrDefault(0L)

	actual fun getTotalSpace(): Long = runCatching { context.filesDir.totalSpace }.getOrDefault(0L)

	actual fun recoverDownloads(namespace: String, retainedPaths: Set<String>) = files.recover(namespace, retainedPaths)

	actual fun clearDownloads(namespace: String) = files.clear(namespace)

	actual fun clearLegacyDownloads() = LegacyDownloadFiles(context.filesDir).clear()
}

internal class DownloadFileStore(private val root: File) {
	private val extensionPattern = Regex("[a-z0-9]{1,12}")

	private fun accountDirectory(namespace: String): File {
		require(namespace.isNotEmpty())
		return File(root, namespace.encodeUtf8().sha256().hex())
	}

	fun path(namespace: String, songId: String, extension: String): String {
		val suffix = extension.lowercase().takeIf(extensionPattern::matches) ?: "bin"
		return File(accountDirectory(namespace), "${songId.encodeUtf8().sha256().hex()}.$suffix").absolutePath
	}

	fun delete(namespace: String, file: File): Boolean =
		file.canonicalFile.parentFile == accountDirectory(namespace).canonicalFile && (!file.exists() || file.delete())

	suspend fun save(file: File, channel: ByteReadChannel, onCommitted: () -> Unit = {}): Unit = withContext(Dispatchers.IO) {
		val directory = requireNotNull(file.parentFile)
		if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create download directory")
		val temporary = File.createTempFile("download-", ".part", directory)
		try {
			FileOutputStream(temporary).use { output ->
				val size = channel.copyTo(output)
				channel.closedCause?.let { throw it }
				currentCoroutineContext().ensureActive()
				if (size == 0L) throw IOException("Empty audio download")
				output.fd.sync()
			}
			currentCoroutineContext().ensureActive()
			if (!temporary.renameTo(file)) throw IOException("Cannot commit audio download")
			onCommitted()
		} finally {
			temporary.delete()
		}
	}

	fun recover(namespace: String, retainedPaths: Set<String>) {
		accountDirectory(namespace).listFiles()?.forEach { file ->
			if (file.absolutePath !in retainedPaths) file.delete()
		}
	}

	fun clear(namespace: String) {
		val directory = accountDirectory(namespace)
		if (directory.exists() && !directory.deleteRecursively()) throw IOException("Cannot clear audio downloads")
	}
}

internal class LegacyDownloadFiles(
	private val filesDir: File,
	private val isDirectoryNoFollow: (File) -> Boolean? = ::isLegacyDirectory
) {
	fun clear() {
		val directory = File(filesDir.canonicalFile, "downloads")
		when (isDirectoryNoFollow(directory)) {
			true -> deleteDirectory(directory)
			false -> throw IOException("Unexpected legacy downloads directory type")
			null -> return
		}
	}

	private fun deleteDirectory(directory: File) {
		val children = directory.listFiles() ?: throw IOException("Cannot list legacy downloads")
		for (child in children) {
			when (isDirectoryNoFollow(child)) {
				true -> deleteDirectory(child)
				false -> deleteEntry(child)
				null -> Unit
			}
		}
		deleteEntry(directory)
	}

	private fun deleteEntry(file: File) {
		if (!file.delete()) throw IOException("Cannot delete legacy downloads")
	}
}

private fun isLegacyDirectory(file: File): Boolean? = try {
	OsConstants.S_ISDIR(Os.lstat(file.path).st_mode)
} catch (error: ErrnoException) {
	if (error.errno == OsConstants.ENOENT) null else throw IOException("Cannot inspect legacy downloads", error)
}
