package chaynik.mizu.shared

import chaynik.mizu.domain.models.PlaybackTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaybackPolicyTest {
	@Test
	fun queueMutationsAreLocalOnlyWhileCasting() {
		assertEquals(true, queueMutationAllowed(PlaybackTarget.Local))
		assertEquals(false, queueMutationAllowed(PlaybackTarget.Dlna("renderer", "Kodi")))
	}

	@Test
	fun artworkSelectionPreservesPausedStateInsideTheQueueCommand() {
		assertEquals(false, queueSelectionShouldPlay(wasPaused = true))
		assertEquals(true, queueSelectionShouldPlay(wasPaused = false))
	}

	@Test
	fun invalidTranscodingFormatsFallBackToServerDefault() {
		assertEquals("opus", normalizePlaybackFormat(" OpUs "))
		assertNull(normalizePlaybackFormat("mp3?bad"))
		assertNull(normalizePlaybackFormat("raw"))
		assertNull(normalizePlaybackFormat("    "))
	}

	@Test
	fun cacheKeyRetainsTheExactRepresentation() {
		assertEquals(
			PlaybackCacheVariant(192, "mp3"),
			parsePlaybackCacheVariant("v2:account:song:192:mp3")
		)
		assertEquals(
			PlaybackCacheVariant(null, null),
			parsePlaybackCacheVariant("v2:account:song:original:original")
		)
	}
}
