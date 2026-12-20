package chaynik.mizu.domain.manager

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import chaynik.mizu.domain.models.NetworkState
import chaynik.mizu.domain.models.NetworkTransport
import chaynik.mizu.domain.models.ServerConnectionState

class NetworkAndHeaderPolicyTest {
	@Test fun sameOriginReceivesHeaders() {
		val headers = mapOf("X-Token" to "secret")
		assertEquals(headers, headersForDestination("https://music.example.com", "https://music.example.com/rest/stream", headers))
	}

	@Test fun reverseProxyScopeMatchesOnlyTheBasePathAndItsDescendants() {
		val headers = mapOf("X-Route-Test" to "fixture")
		val base = "https://music.example.com/library/"
		assertEquals(headers, headersForDestination(base, "https://MUSIC.example.com:443/library?view=all", headers))
		assertEquals(headers, headersForDestination(base, "https://music.example.com/library/rest/stream.view", headers))
		assertEquals(emptyMap(), headersForDestination(base, "https://music.example.com/library-preview/rest/stream.view", headers))
		assertEquals(emptyMap(), headersForDestination(base, "https://music.example.com/Library/rest/stream.view", headers))
	}

	@Test fun encodedSpaceInAPathSegmentKeepsItsScope() {
		val headers = mapOf("X-Route-Test" to "fixture")
		val base = "https://music.example.com/music%20library"
		assertEquals(headers, headersForDestination(base, "$base/rest/getCoverArt.view?id=album", headers))
	}

	@Test fun ambiguousPathsDoNotGetAScopeEvenOnRootServers() {
		val headers = mapOf("X-Route-Test" to "fixture")
		val origin = "https://music.example.com"
		for (path in listOf("/library//stream", "/library/./stream", "/library/%2e/stream", "/library/item;version=1", "/library/track%")) {
			assertEquals(emptyMap(), headersForDestination(origin, "$origin$path", headers), path)
			assertEquals(emptyMap(), headersForDestination("$origin$path", "$origin$path", headers), path)
		}
	}

	@Test fun sameHostDifferentPortDoesNotReceiveHeaders() {
		assertTrue(headersForDestination("https://music.example.com:443", "https://music.example.com:8443/stream", mapOf("X" to "y")).isEmpty())
	}

	@Test fun redirectToAnotherOriginDoesNotReceiveHeaders() {
		assertTrue(headersForDestination("https://music.example.com", "https://cdn.example.com/audio", mapOf("X" to "y")).isEmpty())
	}

	@Test fun backoffGrowsAndSuccessResetRestartsIt() {
		val backoff = ReachabilityBackoff(jitterFraction = 0.0)
		assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L), List(4) { backoff.nextDelayMillis() })
		backoff.reset()
		assertEquals(1_000L, backoff.nextDelayMillis())
	}

	@Test fun autoCacheOffStillReadsButDoesNotWrite() {
		val policy = playbackCachePolicy(false)
		assertTrue(policy.readEnabled)
		assertFalse(policy.writeEnabled)
	}

	@Test fun unsafeHeadersAreRejected() {
		assertEquals(
			mapOf("Good" to "yes"),
			parseCustomHeaders("Good: yes\nHost: evil\nX-Injection: hello\rworld\nContent-Length: 4")
		)
	}

	@Test fun headersSupportCrlfAndKeepOnlySafeDuplicates() {
		assertEquals(mapOf("x-name" to "new:value", "X-Other" to "yes"),
			parseCustomHeaders("X-Name: old\r\nx-name: new:value\nX-Other: yes\r\nX-Invalid: one\rtwo: three"))
	}

	@Test fun defaultNetworkChangeTriggersImmediateProbe() {
		assertTrue(shouldProbeImmediately(NetworkState(), NetworkState(true, false, NetworkTransport.WIFI, false)))
	}

	@Test fun authenticationFailureIsNotAggressivelyRetried() {
		assertEquals(60_000L, reachabilityRetryDelay(ServerConnectionState.AuthenticationFailed, ReachabilityBackoff(jitterFraction = 0.0)))
	}
}