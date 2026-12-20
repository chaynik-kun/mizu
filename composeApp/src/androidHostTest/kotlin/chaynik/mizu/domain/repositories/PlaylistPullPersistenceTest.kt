package chaynik.mizu.domain.repositories

import chaynik.mizu.data.database.dao.PlaylistDao
import chaynik.mizu.data.database.entities.PlaylistEntity
import chaynik.mizu.data.database.entities.SyncActionEntity
import chaynik.mizu.data.database.entities.SyncActionType
import java.lang.reflect.Proxy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Instant

class PlaylistPullPersistenceTest {
	@Test
	fun listPullCannotRestoreAPlaylistWithAQueuedDeletion() = runTest {
		val dao = RecordingDao()
		var songWrites = 0

		dao.playlists.persistPlaylistSnapshots(listOf(snapshot("deleted"), snapshot("keep")), pendingDeletion()) {
			songWrites++
		}

		assertEquals(listOf("deleted"), dao.deleted)
		assertEquals(listOf("keep"), dao.inserted)
		assertEquals(listOf("keep"), dao.replacedSongs)
		assertEquals(setOf("keep"), dao.retained)
		assertEquals(1, songWrites)
	}

	@Test
	fun detailPullSuppressesAQueuedDeletionButCanRestoreAfterDenial() = runTest {
		val dao = RecordingDao()
		val snapshot = snapshot("deleted")

		assertFalse(dao.playlists.persistPlaylistSnapshot(snapshot, pendingDeletion()) {
			error("A suppressed playlist must not write its songs")
		})
		assertEquals(listOf("deleted"), dao.deleted)
		assertTrue(dao.inserted.isEmpty())
		assertTrue(dao.replacedSongs.isEmpty())

		assertTrue(dao.playlists.persistPlaylistSnapshot(snapshot, PendingPullActions(emptyList())) {})
		assertEquals(listOf("deleted"), dao.inserted)
		assertEquals(listOf("deleted"), dao.replacedSongs)
	}

	private fun pendingDeletion() = PendingPullActions(listOf(SyncActionEntity(1, SyncActionType.DELETE_PLAYLIST, "deleted")))

	private fun snapshot(id: String) = PlaylistSnapshot(
		PlaylistEntity(
			playlistId = id, name = id, comment = null, owner = "fixture", coverArtId = null,
			songCount = 0, duration = Duration.ZERO, public = null, readOnly = null,
			createdAt = Instant.fromEpochSeconds(0), modifiedAt = Instant.fromEpochSeconds(0),
			validUntil = null, allowedUsers = emptyList(),
		),
		emptyList(),
	)

	private class RecordingDao {
		val deleted = mutableListOf<String>()
		val inserted = mutableListOf<String>()
		val replacedSongs = mutableListOf<String>()
		var retained: Set<*>? = null

		val playlists: PlaylistDao = Proxy.newProxyInstance(
			PlaylistDao::class.java.classLoader, arrayOf(PlaylistDao::class.java),
		) { _, method, args ->
			when (method.name) {
				"deletePlaylist" -> deleted += args[0] as String
				"insertPlaylist" -> inserted += (args[0] as PlaylistEntity).playlistId
				"replacePlaylistSongs" -> replacedSongs += args[0] as String
				"deleteObsoletePlaylists" -> retained = args[0] as Set<*>
				else -> error("Unexpected DAO call: ${method.name}")
			}
			Unit
		} as PlaylistDao
	}
}
