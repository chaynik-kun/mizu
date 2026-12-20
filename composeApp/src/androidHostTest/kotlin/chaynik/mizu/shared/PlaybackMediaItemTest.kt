package chaynik.mizu.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PlaybackMediaItemTest {
	@Test
	fun switchingQualityChangesCacheKeyForTheSameQueuedSong() {
		val original = playbackMediaSource("account", "song", "https://host/stream?id=song", null, null)
		val transcoded = playbackMediaSource("account", "song", "https://host/stream?id=song&format=mp3", 192, "mp3")
		val replaced = assertNotNull(transcoded.replacementFor(original))
		assertEquals(transcoded.uri, replaced.uri)
		assertNotEquals(original.cacheKey, replaced.cacheKey)
		assertEquals("v2:account:song:192:mp3", replaced.cacheKey)
	}

	@Test
	fun switchingToDownloadClearsTheRemoteKey() {
		val remote = playbackMediaSource("account", "song", "https://host/stream?id=song", 192, "mp3")
		val local = playbackMediaSource("account", "song", "file:///downloads/song.mp3", null, null)
		assertNull(assertNotNull(local.replacementFor(remote)).cacheKey)
		assertEquals(remote.cacheKey, assertNotNull(remote.replacementFor(local)).cacheKey)
	}

	@Test
	fun offlineSourceRebuildsBothUrlAndKeyForTheCachedRepresentation() {
		val preferred = playbackMediaSource("account", "song", "https://host/stream?id=song&format=opus", 80, "opus")
		val original = playbackMediaSource("account", "song", "https://host/stream?id=song", null, null)
		val chosen = selectOfflineSource(preferred, original.cacheKey) { variant ->
			assertEquals(PlaybackCacheVariant(null, null), variant)
			original
		}
		assertEquals(original, chosen)
		assertEquals(preferred, selectOfflineSource(preferred, original.cacheKey) { preferred })
	}

	@Test
	fun offlineRecoveryDoesNotRetryAnUncachedStream() {
		val failed = playbackMediaSource("account", "song", "https://host/stream?salt=old", 192, "mp3")
		val refreshed = failed.copy(uri = "https://host/stream?salt=new")
		assertNull(offlineRecoverySource(failed, refreshed, null) { refreshed })
	}

	@Test
	fun offlineRecoveryDoesNotRetryTheSameFailedRepresentationWithFreshCredentials() {
		val failed = playbackMediaSource("account", "song", "https://host/stream?salt=old", 192, "mp3")
		val refreshed = failed.copy(uri = "https://host/stream?salt=new")
		assertNull(offlineRecoverySource(failed, refreshed, refreshed.cacheKey) { refreshed })
	}

	@Test
	fun offlineRecoverySwitchesOnlyToADifferentCompleteRepresentation() {
		val failed = playbackMediaSource("account", "song", "https://host/stream?format=opus", 80, "opus")
		val cached = playbackMediaSource("account", "song", "https://host/stream?format=mp3", 192, "mp3")
		assertEquals(cached, offlineRecoverySource(failed, cached, cached.cacheKey) { cached })
		assertNull(offlineRecoverySource(failed, cached, null) { cached })
		val download = PlaybackMediaSource("file:///downloads/song.mp3", null)
		assertNull(offlineRecoverySource(failed, download, null) { download })
		assertNull(offlineRecoverySource(download, download, download.cacheKey) { download })
	}

	@Test
	fun offlinePlaybackNeedsACompleteKeyForRemoteSources() {
		val failed = playbackMediaSource("account", "song", "https://host/stream", 192, "mp3")
		val complete = playbackMediaSource("account", "song", "https://host/stream?format=mp3", 192, "mp3")
		assertNull(offlineRecoverySource(failed, complete, null) { complete })
		assertNull(offlineRecoverySource(failed, complete, failed.cacheKey) { failed })
	}

	@Test
	fun unchangedUriWithStaleKeyStillNeedsReplacement() {
		val uri = "https://host/stream?id=song"
		val source = playbackMediaSource("account", "song", uri, null, null)
		assertNotNull(source.replacementFor(source.copy(cacheKey = "stale")))
		assertNull(source.replacementFor(source))
	}
}