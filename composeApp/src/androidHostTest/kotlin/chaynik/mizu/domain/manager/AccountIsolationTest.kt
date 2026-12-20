package chaynik.mizu.domain.manager

import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import chaynik.mizu.domain.server.ServerType

class AccountIsolationTest {
	@Test
	fun sameTrackIdDoesNotShareArtworkAcrossAccountsOrBasePaths() {
		val a = accountNamespace("https://music.example/sub", ServerType.SUBSONIC, "alice")
		val b = accountNamespace("https://music.example/sub", ServerType.SUBSONIC, "bob")
		val c = accountNamespace("https://music.example/other", ServerType.SUBSONIC, "alice")
		val d = accountNamespace("https://music.example/sub", ServerType.JELLYFIN, "alice")
		assertEquals(4, setOf(a, b, c, d).map { accountArtworkKey(it, "cover") }.toSet().size)
		assertEquals(a, accountNamespace("https://MUSIC.example:443/sub/", ServerType.SUBSONIC, "alice"))
		assertNotEquals(a, accountNamespace("http://music.example/sub", ServerType.SUBSONIC, "alice"))
	}

	@Test
	fun restoringCredentialsNeverOpensSomeoneElsesLibrary() {
		val settings = MapSettings("instanceUrl" to "https://music.example", "username" to "alice", "libraryOwner" to "different-account")
		val preferences = PreferenceManager(settings)
		val credentials = object : CredentialStore {
			override fun getPassword() = "fixture-secret"
			override fun setPassword(password: String) = Unit
			override fun clear() = Unit
		}
		val sessions = SessionManager(settings, preferences, credentials, ServerHttpClientFactory(preferences))
		assertEquals("", sessions.sessionNamespace)
		assertEquals(false, sessions.isLoggedIn.value)
		assertEquals("different-account", settings.getString("libraryOwner", ""))
	}

	@Test
	fun headersAreNeverAttachedToUnqualifiedOrNonHttpUrls() {
		val headers = mapOf("X-Ingress" to "fixture")
		assertEquals(emptyMap(), headersForDestination("/server", "/media", headers))
		assertEquals(emptyMap(), headersForDestination("ftp://music.example", "ftp://music.example/audio", headers))
		assertEquals(emptyMap(), headersForDestination("https://music.example", "https://user@music.example/audio", headers))
	}

	@Test
	fun loginHeaderDraftCanOnlyBeReadForTheAccountBeingEdited() {
		val preferences = PreferenceManager(MapSettings())
		preferences.updateCustomHeaders("second-account", "X-Proxy: second")
		preferences.updateLoginHeaders("first-account", "X-Proxy: first")
		assertEquals("X-Proxy: first", preferences.headersForLogin("first-account"))
		assertEquals("X-Proxy: second", preferences.headersForLogin("second-account"))
		assertEquals("", preferences.headersForLogin("different-account"))
		assertEquals(emptyMap(), preferences.headersForAccount("first-account"))
	}

	@Test
	fun customHeadersAreValidatedAndDeduplicatedWithoutChangingValues() {
		assertEquals(
			mapOf("x-proxy-test" to "second", "X-Prefix" to "a:b"),
			parseCustomHeaders("X-Proxy-Test: first\nx-proxy-test: second\nInvalid Name: value\nHost: wrong\nX-Prefix: a:b\nX-Bad: x\u0000y")
		)
	}
}
