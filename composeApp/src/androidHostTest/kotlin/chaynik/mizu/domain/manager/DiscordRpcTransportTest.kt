package chaynik.mizu.domain.manager

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DiscordRpcTransportTest {
	@Test
	fun rapidUpdatesWaitForTheSdkAndSendOnlyTheNewestTrackAfterTheCooldown() = runTest {
		val client = RecordingRpcClient()
		val transport = DiscordRpcTransport(this, Mutex(), { testScheduler.currentTime }) { client }
		val results = mutableListOf<Pair<String, DiscordPresencePublishResult>>()
		fun publish(title: String) = transport.publish(123uL, activity(title)) { results += title to it }

		publish("First")
		runCurrent()
		publish("Intermediate")
		publish("Latest")
		assertEquals(listOf("First"), client.sent)
		assertTrue(results.isEmpty())
		client.result = DiscordPresencePublishResult.ACCEPTED
		advanceTimeBy(50)
		runCurrent()
		assertEquals(listOf("First" to DiscordPresencePublishResult.ACCEPTED), results)
		assertEquals(listOf("First"), client.sent)
		advanceTimeBy(3_949)
		runCurrent()
		assertEquals(listOf("First"), client.sent)
		advanceTimeBy(1)
		runCurrent()
		assertEquals(listOf("First", "Latest"), client.sent)
		client.result = DiscordPresencePublishResult.ACCEPTED
		advanceTimeBy(50)
		runCurrent()
		assertEquals(listOf("First", "Latest"), results.map { it.first })
		transport.close()
	}

	@Test
	fun lostAcknowledgementClearsAndRetiresTheSdkClientBeforeRetrying() = runTest {
		val first = RecordingRpcClient()
		val second = RecordingRpcClient()
		var opened = 0
		val transport = DiscordRpcTransport(this, Mutex(), { testScheduler.currentTime }) {
			if (opened++ == 0) first else second
		}
		val results = mutableListOf<DiscordPresencePublishResult>()
		transport.publish(123uL, activity("First"), results::add)
		runCurrent()
		transport.publish(123uL, activity("Next"), results::add)
		advanceTimeBy(7_000)
		runCurrent()
		assertEquals(listOf(DiscordPresencePublishResult.UNAVAILABLE), results)
		assertEquals(listOf("First"), first.sent)
		assertEquals(listOf("clear", "close"), first.cleanup)
		assertEquals(listOf("Next"), second.sent)
		transport.close()
	}

	@Test
	fun closingDropsPendingUpdatesAndClearsBeforeOpeningTheReplacement() = runTest {
		val sharedLock = Mutex()
		val first = RecordingRpcClient()
		val second = RecordingRpcClient()
		val firstTransport = DiscordRpcTransport(this, sharedLock, { testScheduler.currentTime }) { first }
		val secondTransport = DiscordRpcTransport(this, sharedLock, { testScheduler.currentTime }) {
			assertEquals(listOf("clear", "close"), first.cleanup)
			second
		}
		val results = mutableListOf<DiscordPresencePublishResult>()
		firstTransport.publish(123uL, activity("Before"), results::add)
		runCurrent()
		firstTransport.publish(123uL, activity("Discard"), results::add)
		firstTransport.clear()
		firstTransport.close()
		secondTransport.publish(456uL, activity("After"), results::add)
		advanceTimeBy(250)
		runCurrent()
		assertEquals(listOf("Before"), first.sent)
		assertEquals(listOf("After"), second.sent)
		assertTrue(results.isEmpty())
		secondTransport.close()
	}

	private fun activity(title: String) = DiscordPresenceActivity(title, null, null)

	private class RecordingRpcClient : DiscordRpcClient {
		val sent = mutableListOf<String>()
		val cleanup = mutableListOf<String>()
		var result: DiscordPresencePublishResult? = null

		override fun send(activity: DiscordPresenceActivity) {
			sent += activity.details
		}

		override fun poll(): DiscordPresencePublishResult? = result.also { result = null }
		override fun clear() { cleanup += "clear" }
		override fun close() { cleanup += "close" }
	}
}
