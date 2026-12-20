package chaynik.mizu.domain.manager

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DiscordPresenceControllerTest {
	@Test
	fun missingTransportDoesNotReportSuccess() {
		val manager = DiscordPresenceController({ NOW_MS }, openTransport = null)
		assertEquals(DiscordPresenceStatus.DISABLED, manager.status.value)

		manager.configure(true, TEST_ID)
		assertEquals(DiscordPresenceStatus.UNAVAILABLE, manager.status.value)
		manager.update("Song", "Artist", null, true, 100L, 2_000L)
		assertEquals(DiscordPresenceStatus.UNAVAILABLE, manager.status.value)
	}

	@Test
	fun noTransportIsCreatedUntilOptedInWithAValidIdAndTrack() {
		var opened = 0
		val manager = DiscordPresenceController({ NOW_MS }) { RecordingTransport().also { opened++ } }

		manager.configure(false, TEST_ID)
		manager.update("Song", null, null, true, 0L, null)
		assertEquals(DiscordPresenceStatus.DISABLED, manager.status.value)
		manager.configure(true, "")
		manager.update("Song", null, null, true, 0L, null)
		assertEquals(DiscordPresenceStatus.DISABLED, manager.status.value)
		for (invalid in listOf(" 123", "+123", "0", "001", "18446744073709551616")) {
			manager.configure(true, invalid)
			manager.update("Song", null, null, true, 0L, null)
			assertEquals(DiscordPresenceStatus.INVALID_CONFIGURATION, manager.status.value)
		}
		manager.configure(true, TEST_ID)
		manager.update(" ", null, null, true, 0L, null)
		assertEquals(0, opened)
		assertEquals(DiscordPresenceStatus.IDLE, manager.status.value)

		manager.update("Song", null, null, true, 0L, null)
		assertEquals(1, opened)
	}

	@Test
	fun onlyTransportAcceptanceCanReportActive() {
		val transport = RecordingTransport()
		val manager = DiscordPresenceController({ NOW_MS }) { transport }
		manager.configure(true, TEST_ID)
		manager.update("Song", "Artist", "Album", true, 100L, 2_000L)

		assertEquals(DiscordPresenceStatus.UPDATING, manager.status.value)
		assertEquals(TEST_ID.toULong(), transport.applicationId)
		assertEquals("Song", transport.activity?.details)
		assertEquals("Artist · Album", transport.activity?.state)
		assertEquals(NOW_MS - 100L, transport.activity?.timestamps?.start)
		transport.reply(DiscordPresencePublishResult.UNAVAILABLE)
		assertEquals(DiscordPresenceStatus.UNAVAILABLE, manager.status.value)

		manager.update("Next", null, null, false, 100L, 2_000L)
		assertNull(transport.activity?.timestamps)
		transport.reply(DiscordPresencePublishResult.ACCEPTED)
		assertEquals(DiscordPresenceStatus.ACTIVE, manager.status.value)
	}

	@Test
	fun clearDisableAndCloseEndTheSessionAndIgnoreLateAcknowledgements() {
		val transports = mutableListOf<RecordingTransport>()
		val manager = DiscordPresenceController({ NOW_MS }) { RecordingTransport().also(transports::add) }
		manager.configure(true, TEST_ID)
		manager.update("First", null, null, true, 0L, null)
		manager.clear()
		transports[0].reply(DiscordPresencePublishResult.ACCEPTED)
		assertEquals(DiscordPresenceStatus.IDLE, manager.status.value)

		manager.update("Second", null, null, true, 0L, null)
		manager.configure(false, TEST_ID)
		transports[1].reply(DiscordPresencePublishResult.ACCEPTED)
		assertEquals(DiscordPresenceStatus.DISABLED, manager.status.value)

		manager.configure(true, TEST_ID)
		manager.update("Third", null, null, true, 0L, null)
		manager.close()
		transports[2].reply(DiscordPresencePublishResult.ACCEPTED)
		manager.configure(true, TEST_ID)
		manager.update("Fourth", null, null, true, 0L, null)
		assertEquals(DiscordPresenceStatus.CLOSED, manager.status.value)
		assertEquals(List(3) { listOf("clear", "close") }, transports.map { it.cleanup })
	}

	private class RecordingTransport : DiscordPresenceTransport {
		var applicationId: ULong? = null
		var activity: DiscordPresenceActivity? = null
		val cleanup = mutableListOf<String>()
		lateinit var reply: (DiscordPresencePublishResult) -> Unit

		override fun publish(applicationId: ULong, activity: DiscordPresenceActivity, completed: (DiscordPresencePublishResult) -> Unit) {
			this.applicationId = applicationId
			this.activity = activity
			this.reply = completed
		}

		override fun clear() { cleanup += "clear" }
		override fun close() { cleanup += "close" }
	}

	companion object {
		private const val TEST_ID = "18446744073709551615"
		private const val NOW_MS = 1_700_000_000_000L
	}
}
