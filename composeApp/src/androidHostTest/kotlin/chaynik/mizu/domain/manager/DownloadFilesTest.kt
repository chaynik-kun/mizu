package chaynik.mizu.domain.manager

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DownloadFilesTest {
	@Test fun identicalSongIdsUseDistinctAccountPaths() = withFiles { root, store ->
		val first = File(store.path("account-a", "../same-id", "../../mp3"))
		val second = File(store.path("account-b", "../same-id", "../../mp3"))
		assertNotEquals(first, second)
		assertEquals(root, first.parentFile.parentFile)
		assertEquals("bin", first.extension)
	}

	@Test fun clearingOneAccountLeavesItsPeersFiles() = withFiles { _, store ->
		val first = File(store.path("account-a", "song", "mp3"))
		val second = File(store.path("account-b", "song", "mp3"))
		for (file in listOf(first, second)) {
			file.parentFile.mkdirs()
			file.writeText("audio")
		}
		store.clear("account-a")
		assertFalse(first.exists())
		assertTrue(second.exists())
	}

	@Test fun atomicWriteDoesNotExposePartialFile() = runBlocking {
		withFiles { _, store ->
			val target = File(store.path("account", "song", "mp3"))
			val body = ByteChannel(autoFlush = true)
			val download = launch { store.save(target, body) }
			body.writeFully(byteArrayOf(1, 2))
			waitForPartial(target)
			assertFalse(target.exists())
			body.writeFully(byteArrayOf(3))
			body.close()
			download.join()
			assertContentEquals(byteArrayOf(1, 2, 3), target.readBytes())
			assertEquals(listOf(target), target.parentFile.listFiles()?.toList())
		}
	}

	@Test fun cancelledWriteRemovesPartialFile() = runBlocking {
		withFiles { _, store ->
			val target = File(store.path("account", "song", "mp3"))
			val body = ByteChannel(autoFlush = true)
			val download = launch { store.save(target, body) }
			body.writeFully(byteArrayOf(1))
			waitForPartial(target)
			download.cancelAndJoin()
			body.cancel(null)
			assertFalse(target.exists())
			assertTrue(target.parentFile.listFiles()?.isEmpty() == true)
		}
	}

	@Test fun failedWriteDoesNotLeaveFinalOrPartialFile() = runBlocking {
		withFiles { _, store ->
			val target = File(store.path("account", "song", "mp3"))
			val body = ByteChannel(autoFlush = true)
			body.cancel(IOException("connection closed"))
			assertFailsWith<IOException> { store.save(target, body) }
			assertFalse(target.exists())
			assertTrue(target.parentFile.listFiles()?.isEmpty() == true)
		}
	}

	@Test fun startupKeepsOnlyCommittedFilesInTheAccount() = withFiles { _, store ->
		val retained = File(store.path("account-a", "saved", "mp3"))
		val orphan = File(store.path("account-a", "orphan", "mp3"))
		val partial = File(retained.parentFile, "download-123.part")
		val peer = File(store.path("account-b", "saved", "mp3"))
		for (file in listOf(retained, orphan, partial, peer)) {
			file.parentFile.mkdirs()
			file.writeText("audio")
		}
		store.recover("account-a", setOf(retained.absolutePath))
		assertEquals(listOf(retained), retained.parentFile.listFiles()?.toList())
		assertTrue(peer.exists())
	}

	@Test fun emptyWriteDoesNotCommitAudio() = runBlocking {
		withFiles { _, store ->
			val target = File(store.path("account", "song", "mp3"))
			assertFailsWith<IOException> { store.save(target, ByteReadChannel(byteArrayOf())) }
			assertFalse(target.exists())
		}
	}

	@Test fun fileStoreRejectsAChannelThatEndsWithAnError() = runBlocking {
		withFiles { _, store ->
			val target = File(store.path("account", "song", "mp3"))
			target.parentFile.mkdirs()
			target.writeText("previous audio")
			val failure = IOException("audio transfer interrupted")
			val error = assertFailsWith<IOException> { store.save(target, AudioChannelWithTerminalFailure(failure)) }
			assertEquals(failure.message, error.message)
			assertEquals("previous audio", target.readText())
			assertEquals(listOf(target), target.parentFile.listFiles()?.toList())
		}
	}

	@Test fun responseReplayRejectsAnErrorAtTheEndOfAnUnknownLengthBody() = runBlocking {
		withFiles { _, store ->
			val target = File(store.path("account", "song", "mp3"))
			val failure = IOException("audio transfer interrupted")
			val error = assertFailsWith<IOException> {
				AudioChannelWithTerminalFailure(failure).validateAndReplayAudio(true, null) { store.save(target, it) }
			}
			assertEquals(failure.message, error.message)
			assertFalse(target.exists())
			assertTrue(target.parentFile.listFiles().orEmpty().isEmpty())
		}
	}

	@Test fun responseReplayPreservesSourceCancellation() = runBlocking {
		withFiles { _, store ->
			val target = File(store.path("account", "song", "mp3"))
			assertFailsWith<CancellationException> {
				AudioChannelWithTerminalFailure(CancellationException("cancelled transfer"))
					.validateAndReplayAudio(true, null) { store.save(target, it) }
			}
			assertFalse(target.exists())
			assertTrue(target.parentFile.listFiles().orEmpty().isEmpty())
		}
	}

	@Test fun responseReplayRejectsCleanEofBeforeTheDeclaredLength() = runBlocking {
		withFiles { _, store ->
			val target = File(store.path("account", "song", "mp3"))
			target.parentFile.mkdirs()
			target.writeText("previous audio")
			val body = ByteReadChannel(ByteArray(64) { 42 })
			assertFailsWith<DownloadResponseException> {
				body.validateAndReplayAudio(true, 100L) { store.save(target, it) }
			}
			assertEquals("previous audio", target.readText())
			assertEquals(listOf(target), target.parentFile.listFiles()?.toList())
		}
	}

	@Test fun legacyCleanupDeletesOnlyThePrivateLegacyTreeBeforeItsRows() = runBlocking {
		withFiles { root, _ ->
			val legacy = root.resolve("downloads")
			val oldFile = legacy.resolve("album/song.mp3")
			val currentFile = root.resolve("downloads-v2/account/song.mp3")
			val otherFile = root.resolve("other-file.mp3")
			listOf(oldFile, currentFile, otherFile).forEach { file ->
				file.parentFile?.mkdirs()
				file.writeText("audio")
			}
			val rows = mutableMapOf(
				"legacy-unassigned" to otherFile.path,
				"account-a" to currentFile.path,
				"account-b" to "peer track"
			)
			val cleanup = LegacyDownloadCleanup(LegacyDownloadFiles(root, ::isDirectoryNoFollow)::clear) { namespace ->
				assertFalse(legacy.exists())
				rows.remove(namespace)
			}

			assertTrue(oldFile.exists())
			cleanup.clear()
			cleanup.clear()
			assertEquals(setOf("account-a", "account-b"), rows.keys)
			assertTrue(otherFile.exists())
			assertTrue(currentFile.exists())
		}
	}

	@Test fun legacyCleanupRetainsRowsWhenTheLegacyRootCannotBeCleaned() = runBlocking {
		withFiles { root, _ ->
			val legacy = root.resolve("downloads")
			legacy.writeText("not a directory")
			var deletedRows = false
			val cleanup = LegacyDownloadCleanup(LegacyDownloadFiles(root, ::isDirectoryNoFollow)::clear) {
				deletedRows = true
			}
			assertFailsWith<IOException> { cleanup.clear() }
			assertFalse(deletedRows)
			assertTrue(legacy.exists())
		}
	}

	@Test fun legacyCleanupDoesNotFollowDirectoryLinks() = withFiles { root, _ ->
		val legacy = root.resolve("downloads").apply { mkdir() }
		val peer = root.resolve("downloads-v2/account").apply { mkdirs() }
		val peerTrack = peer.resolve("song.mp3").apply { writeText("peer audio") }
		val link = legacy.resolve("old-folder")
		try {
			Files.createSymbolicLink(link.toPath(), peer.toPath())
		} catch (error: IOException) {
			org.junit.Assume.assumeNoException("Symbolic links are unavailable on this host", error)
		}
		try {
			LegacyDownloadFiles(root, ::isDirectoryNoFollow).clear()
			assertFalse(legacy.exists())
			assertEquals("peer audio", peerTrack.readText())
		} finally {
			Files.deleteIfExists(link.toPath())
		}
	}

	private fun isDirectoryNoFollow(file: File): Boolean? = try {
		Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory
	} catch (_: NoSuchFileException) {
		null
	}

	private suspend fun waitForPartial(target: File) = withTimeout(5_000) {
		while (target.parentFile.listFiles()?.any { it.extension == "part" && it.length() > 0 } != true) delay(10)
	}

	private inline fun withFiles(test: (File, DownloadFileStore) -> Unit) {
		val root = Files.createTempDirectory("mizu-downloads").toFile().canonicalFile
		try {
			test(root, DownloadFileStore(root))
		} finally {
			root.deleteRecursively()
		}
	}
}

private class AudioChannelWithTerminalFailure(
	private val failure: Throwable,
	private val source: ByteReadChannel = ByteReadChannel(ByteArray(64) { 42 })
) : ByteReadChannel by source {
	override val closedCause: Throwable? get() = failure.takeIf { source.isClosedForRead }
}
