package chaynik.mizu.domain.manager

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DiscordActivityPayloadTest {
	@Test
	fun frameRoundTripsQuotesBackslashesUnicodeAndControlCharacters() {
		val title = "A \"song\" \\ ♫\nsecond\tline\u0001"
		val artist = "An \"artist\" \\"
		val album = "Альбом 🎧\nDisc 2"
		val nonce = "frame-\"1\""
		val activity = buildDiscordActivity(title, artist, album, true, 0L, null, 1_700_000_000_000L)
		val frame = Json.parseToJsonElement(discordSetActivityFrame(activity, 100, nonce)).jsonObject
		val args = frame.getValue("args").jsonObject
		val body = args.getValue("activity").jsonObject

		assertEquals("SET_ACTIVITY", frame.getValue("cmd").jsonPrimitive.content)
		assertEquals(nonce, frame.getValue("nonce").jsonPrimitive.content)
		assertEquals(100, args.getValue("pid").jsonPrimitive.int)
		assertEquals("Mizu", body.getValue("name").jsonPrimitive.content)
		assertEquals(2, body.getValue("type").jsonPrimitive.int)
		assertEquals(title, body.getValue("details").jsonPrimitive.content)
		assertEquals("$artist · $album", body.getValue("state").jsonPrimitive.content)
	}

	@Test
	fun playingUsesEpochMillisecondsWithPositionAndRemainingDuration() {
		val activity = buildDiscordActivity("Song", null, null, true, 42_500L, 180_000L, NOW_MS)
		val timestamps = assertNotNull(activity?.timestamps)

		assertEquals(1_699_999_957_500L, timestamps.start)
		assertEquals(1_700_000_137_500L, timestamps.end)
	}

	@Test
	fun pauseDropsAdvancingTimestampsAndResumeUsesLatestPosition() {
		val paused = assertNotNull(buildDiscordActivity("Song", "Artist", "Album", false, 12_000L, 100_000L, NOW_MS))
		assertEquals("Paused · Artist · Album", paused.state)
		assertNull(paused.timestamps)

		val resumed = assertNotNull(buildDiscordActivity("Song", "Artist", "Album", true, 12_000L, 100_000L, NOW_MS + 20_000L))
		assertEquals("Artist · Album", resumed.state)
		assertEquals(NOW_MS + 8_000L, resumed.timestamps?.start)
	}

	@Test
	fun clearFrameUsesExplicitNullActivity() {
		val frame = Json.parseToJsonElement(discordSetActivityFrame(null, 100, "clear")).jsonObject
		assertEquals(JsonNull, frame.getValue("args").jsonObject["activity"])
	}

	@Test
	fun absentTitleClearsInsteadOfPublishingArtistOrAlbumAlone() {
		assertNull(buildDiscordActivity(" 	", "Artist", "Album", true, 0L, null, NOW_MS))
	}

	@Test
	fun unknownDurationOmitsEndAndNegativePositionStartsAtNow() {
		val activity = assertNotNull(buildDiscordActivity("Live", " ", null, true, -1L, -1L, NOW_MS))
		val timestamps = assertNotNull(activity.timestamps)
		assertEquals(NOW_MS, timestamps.start)
		assertNull(timestamps.end)
		assertNull(activity.state)
	}

	@Test
	fun outOfRangePositionIsClampedToDuration() {
		val activity = assertNotNull(buildDiscordActivity("Song", null, null, true, 90_000L, 60_000L, NOW_MS))
		val timestamps = assertNotNull(activity.timestamps)
		assertEquals(NOW_MS - 60_000L, timestamps.start)
		assertEquals(NOW_MS, timestamps.end)
	}

	@Test
	fun longMetadataDoesNotSplitSurrogatePairsAtFieldLimit() {
		val prefix = "a".repeat(127)
		val activity = assertNotNull(buildDiscordActivity("$prefix🎧", "x".repeat(200), "Album", true, 0L, null, NOW_MS))
		assertEquals(prefix, activity.details)
		assertEquals("x".repeat(128), activity.state)
	}

	companion object {
		private const val NOW_MS = 1_700_000_000_000L
	}
}
