package chaynik.mizu.domain.repositories

import chaynik.mizu.data.database.entities.SyncActionEntity
import chaynik.mizu.data.database.entities.SyncActionType
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class PendingPullActionsTest {
	@Test
	fun latestPendingFavoriteAndRatingOverlayOnlyTheirOwnFields() = runTest {
		val serverStar = Instant.fromEpochSeconds(100)
		val localStar = Instant.fromEpochSeconds(200)
		val overlay = PendingPullActions(listOf(
			SyncActionEntity(10, SyncActionType.STAR, "song"),
			SyncActionEntity(11, SyncActionType.STAR_4, "song"),
			SyncActionEntity(12, SyncActionType.UNSTAR, "song"),
			SyncActionEntity(13, SyncActionType.STAR_0, "song"),
			SyncActionEntity(14, SyncActionType.UNSTAR, "album"),
			SyncActionEntity(15, SyncActionType.STAR, "album"),
			SyncActionEntity(16, SyncActionType.SCROBBLE, "song"),
			SyncActionEntity(17, SyncActionType.DELETE_PLAYLIST, "other"),
		))

		assertNull(overlay.starredAt("song", serverStar) { error("An unstar does not need the old row") })
		assertEquals(0, overlay.rating("song", 5))
		assertEquals(localStar, overlay.starredAt("album", null) { localStar })
		assertEquals(2, overlay.rating("album", 2))
		assertEquals(serverStar, overlay.starredAt("other", serverStar) { error("Not a pending favorite") })
		assertEquals(5, overlay.rating("other", 5))
	}

	@Test
	fun aPendingStarAlsoCoversAnItemNewlyInsertedByThePull() = runTest {
		val overlay = PendingPullActions(listOf(SyncActionEntity(1, SyncActionType.STAR, "new")))
		assertEquals(Instant.fromEpochSeconds(0), overlay.starredAt("new", null) { null })
		assertNull(PendingPullActions(emptyList()).starredAt("new", null) { null })
	}

	@Test
	fun pendingPlaylistDeletionSuppressesRemotePlaylistSnapshots() = runTest {
		val overlay = PendingPullActions(listOf(SyncActionEntity(1, SyncActionType.DELETE_PLAYLIST, "playlist")))
		assertTrue(overlay.isPlaylistDeleted("playlist"))
		assertEquals(false, overlay.isPlaylistDeleted("other"))
	}
}
