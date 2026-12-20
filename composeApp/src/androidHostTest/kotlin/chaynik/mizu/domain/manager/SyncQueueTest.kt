package chaynik.mizu.domain.manager

import chaynik.mizu.data.database.dao.SyncActionDao
import chaynik.mizu.data.database.entities.SyncActionEntity
import chaynik.mizu.data.database.entities.SyncActionType
import chaynik.mizu.domain.server.JellyfinHttpException
import chaynik.mizu.domain.server.MusicServerApi
import chaynik.mizu.domain.server.PlaylistDeletionDeniedException
import chaynik.mizu.domain.server.ServerType
import chaynik.mizu.domain.server.UnsupportedServerFeatureException
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class SyncQueueTest {
	@Test fun permanentDeletionDenialDoesNotBlockFollowingMutations() = runTest {
		val dao = QueueDao(action(1, SyncActionType.DELETE_PLAYLIST), action(2, SyncActionType.STAR), action(3, SyncActionType.STAR_4))
		val calls = mutableListOf<String>()
		val acknowledged = mutableListOf<Int>()
		var notices = 0
		val api = api { name, args ->
			calls += name
			if (name == "deletePlaylist") throw PlaylistDeletionDeniedException()
			if (name == "setRating") assertEquals(4, args[1])
		}
		assertNull(drainSyncQueue(dao, api, { acknowledged += it.id }, { notices++ }))
		assertEquals(listOf("deletePlaylist", "star", "setRating"), calls)
		assertEquals(emptyList(), dao.pending)
		assertEquals(emptyList(), acknowledged)
		assertEquals(1, notices)
	}

	@Test fun transientFailureRetainsTheFailedActionAndFollowingFifo() = runTest {
		val dao = QueueDao(action(1, SyncActionType.DELETE_PLAYLIST), action(2, SyncActionType.STAR))
		val failure = JellyfinHttpException(503, "DELETE Items")
		val calls = mutableListOf<String>()
		val result = drainSyncQueue(dao, api { name, _ -> calls += name; throw failure }, { error("Not acknowledged") }, { error("Not a permanent denial") })
		assertSame(failure, result)
		assertEquals(listOf("deletePlaylist"), calls)
		assertEquals(listOf(1, 2), dao.pending.map { it.id })
	}

	@Test fun cancellationIsNotAcknowledgedOrConvertedToFailure() = runTest {
		val dao = QueueDao(action(1, SyncActionType.STAR))
		assertFailsWith<CancellationException> {
			drainSyncQueue(dao, api { _, _ -> throw CancellationException("session ended") }, { error("Not acknowledged") }, { error("Not denied") })
		}
		assertEquals(listOf(1), dao.pending.map { it.id })
	}

	@Test fun successfulDeletionUsesTheTransactionalAcknowledgement() = runTest {
		val dao = QueueDao(action(1, SyncActionType.DELETE_PLAYLIST), action(2, SyncActionType.UNSTAR))
		val acknowledged = mutableListOf<Int>()
		assertNull(drainSyncQueue(dao, api { _, _ -> }, {
			assertEquals(listOf(1, 2), dao.pending.map { row -> row.id })
			acknowledged += it.id
			dao.removeAction(it.id)
		}, { error("Not denied") }))
		assertEquals(listOf(1), acknowledged)
		assertEquals(emptyList(), dao.pending)
	}

	@Test fun unsupportedRatingDoesNotBlockFollowingFavorite() = runTest {
		val dao = QueueDao(action(1, SyncActionType.STAR_4), action(2, SyncActionType.STAR))
		val calls = mutableListOf<String>()
		assertNull(drainSyncQueue(dao, api { name, _ ->
			calls += name
			if (name == "setRating") throw UnsupportedServerFeatureException(ServerType.JELLYFIN, "ratings")
		}, { error("Not a deletion") }, { error("Not denied") }))
		assertEquals(listOf("setRating", "star"), calls)
		assertEquals(emptyList(), dao.pending)
	}

	private fun action(id: Int, type: SyncActionType) = SyncActionEntity(id, type, "item-$id")

	private fun api(call: (String, Array<out Any?>) -> Unit): MusicServerApi = Proxy.newProxyInstance(
		MusicServerApi::class.java.classLoader, arrayOf(MusicServerApi::class.java)
	) { _, method, args ->
		call(method.name, args ?: emptyArray())
		Unit
	} as MusicServerApi

	private class QueueDao(vararg actions: SyncActionEntity) : SyncActionDao {
		val pending = actions.toMutableList()
		override suspend fun enqueue(action: SyncActionEntity) { pending += action }
		override suspend fun getPendingActions(): List<SyncActionEntity> = pending.toList()
		override suspend fun removeAction(id: Int) { pending.removeAll { it.id == id } }
		override suspend fun clearAllActions() { pending.clear() }
	}
}
