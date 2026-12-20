package chaynik.mizu.domain.server

import com.sun.net.httpserver.HttpServer
import chaynik.mizu.domain.manager.PreferenceManager
import chaynik.mizu.domain.manager.ServerHttpClientFactory
import com.russhwolf.settings.MapSettings
import dev.zt64.subsonic.api.model.AlbumListType
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JellyfinServerApiTest {
	@Test
	fun loadsEveryAudioPageIncludingTracksWithoutAlbums() = runBlocking {
		TestServer { request ->
			val offset = request.query["startIndex"]?.toInt() ?: 0
			Response(200, """{"Items":[{"Id":"song-$offset","Name":"Loose track","Type":"Audio","Artists":["Performer"]}],"StartIndex":$offset,"TotalRecordCount":3}""")
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val songs = assertNotNull(api.getAudioCatalog())
				assertEquals(listOf("song-0", "song-1", "song-2"), songs.map { it.id })
				assertTrue(songs.all { it.albumId == null })
			}
			assertEquals(listOf("0", "1", "2"), server.requests.map { it.query["startIndex"] })
			assertTrue(server.requests.all {
				it.query["includeItemTypes"] == "Audio" && it.query["parentId"] == null &&
					it.query["recursive"] == "true" && it.query["enableUserData"] == "true"
			})
		}
	}

	@Test
	fun resolvesTheVerifiedDuplicateOccurrenceFromOnePlaylistItemsResponse() = runBlocking {
		TestServer { request ->
			if (request.method == "GET") Response(200, """
				{"Items":[{"Id":"song","Name":"Track","Type":"Audio","PlaylistItemId":"first"},
				{"Id":"song","Name":"Track","Type":"Audio","PlaylistItemId":"second"}],"TotalRecordCount":2}
			""") else Response(204)
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				api.removePlaylistSong("list", "song", 1)
			}
			assertEquals(listOf("GET", "DELETE"), server.requests.map { it.method })
			assertEquals("second", server.requests.last().query["entryIds"])
			assertTrue(server.requests.all { it.uri.path == "/jellyfin/Playlists/list/Items" })
		}
	}

	@Test
	fun doesNotRemoveAReorderedTrackOrAResponseWithoutEntryIds() = runBlocking {
		TestServer { Response(200, """{"Items":[{"Id":"other","Name":"Other","Type":"Audio","PlaylistItemId":"entry"}]}""") }.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				assertFailsWith<IllegalStateException> { api.removePlaylistSong("list", "expected", 0) }
			}
			assertEquals(listOf("GET"), server.requests.map { it.method })
		}
	}

	@Test
	fun deletingAnAlreadyGonePlaylistIsIdempotent() = runBlocking {
		TestServer { Response(200, """{"Items":[]}""") }.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api -> api.deletePlaylist("gone") }
			assertEquals(listOf("GET"), server.requests.map { it.method })
		}
	}

	@Test
	fun playlistDeleteDenialRequiresExplicitCapabilityNotAnAuthStatus() = runBlocking {
		TestServer { Response(200, """{"Items":[{"Id":"list","Type":"Playlist","CanDelete":false}]}""") }.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				assertFailsWith<PlaylistDeletionDeniedException> { api.deletePlaylist("list") }
			}
			assertEquals(listOf("GET"), server.requests.map { it.method })
		}
		for (status in listOf(401, 403, 429, 500)) {
			TestServer { request ->
				if (request.method == "GET") Response(200, """{"Items":[{"Id":"list","Type":"Playlist","CanDelete":true}]}""")
				else Response(status)
			}.use { server ->
				JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
					assertEquals(status, assertFailsWith<JellyfinHttpException> { api.deletePlaylist("list") }.statusCode)
				}
			}
		}
	}

	@Test
	fun authenticatesAtTheServerBasePathAndReturnsSessionCredentials() = runBlocking {
		TestServer { request ->
			when (request.uri.path) {
				"/jellyfin/Users/AuthenticateByName" -> Response(200, """
					{"User":{"Id":"user-id"},"AccessToken":"fixture-token","SessionInfo":{"Id":"session-id"}}
				""")
				"/jellyfin/System/Info/Public" -> Response(200, """{"Version":"10.11.0"}""")
				else -> Response(404)
			}
		}.use { server ->
			server.client().use { client ->
				val session = JellyfinServerApi.authenticate(server.baseUrl, "test-user", "fake \"pass\"", client)
				assertEquals("user-id", session.userId)
				assertEquals("fixture-token", session.accessToken)
				assertEquals("10.11.0", session.serverVersion)
			}
			val login = server.requests.first()
			assertEquals("POST", login.method)
			assertEquals("/jellyfin/Users/AuthenticateByName", login.uri.path)
			assertEquals("fixture-proxy", login.header("X-Test-Proxy"))
			assertTrue(assertNotNull(login.header("Authorization")).startsWith("MediaBrowser "))
			assertEquals(null, login.header("X-Emby-Token"))
			val body = Json.parseToJsonElement(login.body).jsonObject
			assertEquals("test-user", body.getValue("Username").jsonPrimitive.content)
			assertEquals("fake \"pass\"", body.getValue("Pw").jsonPrimitive.content)
			assertEquals(listOf("/jellyfin/Users/AuthenticateByName", "/jellyfin/System/Info/Public"), server.requests.map { it.uri.path })
		}
		Unit
	}

	@Test
	fun rejectsInvalidCredentialsWithoutIncludingServerResponseText() = runBlocking {
		TestServer { Response(401, "password=fixture-secret") }.use { server ->
			server.client().use { client ->
				val error = assertFailsWith<JellyfinHttpException> {
					JellyfinServerApi.authenticate(server.baseUrl, "test-user", "fixture-secret", client)
				}
				assertEquals(401, error.statusCode)
				assertFalse(error.message.orEmpty().contains("fixture-secret"))
			}
			assertEquals(1, server.requests.size)
		}
	}

	@Test
	fun rejectsRedirectsBeforeSendingCredentialsToAnotherOrigin() = runBlocking {
		TestServer { Response(200) }.use { destination ->
			TestServer { Response(307, location = destination.baseUrl) }.use { server ->
				server.client().use { client ->
					val error = assertFailsWith<JellyfinHttpException> {
						JellyfinServerApi.authenticate(server.baseUrl, "test-user", "fixture-secret", client)
					}
					assertEquals(307, error.statusCode)
				}
			}
			assertTrue(destination.requests.isEmpty())
		}
	}

	@Test
	fun retainsProxyAuthorizationWithoutDuplicatingTheJellyfinTokenHeader() = runBlocking {
		val proxyHeaders = createClientPlugin("TestProxyHeaders") {
			onRequest { request, _ ->
				request.headers.append(HttpHeaders.Authorization, "Basic fake-proxy-credential")
				request.headers.append("X-Emby-Token", "stale-token")
			}
		}
		TestServer { Response(200, """{"Items":[]}""") }.use { server ->
			val client = HttpClient(OkHttp) { install(proxyHeaders) }
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", client, deviceId = "device-fixture").use { api ->
				assertTrue(api.getAlbums(AlbumListType.AlphabeticalByName).isEmpty())
			}
			val request = server.requests.single()
			assertEquals("Basic fake-proxy-credential", request.header("Authorization"))
			assertTrue(assertNotNull(request.header("X-Emby-Authorization")).contains("DeviceId=\"device-fixture\""))
			assertEquals("fixture-token", request.header("X-Emby-Token"))
		}
	}

	@Test
	fun rejectsRedirectsOnAuthenticatedReads() = runBlocking {
		TestServer { Response(200, """{"Items":[]}""") }.use { destination ->
			TestServer { Response(302, location = destination.baseUrl) }.use { server ->
				JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
					assertEquals(302, assertFailsWith<JellyfinHttpException> { api.getPlaylists() }.statusCode)
				}
			}
			assertTrue(destination.requests.isEmpty())
		}
	}

	@Test
	fun actualScopedClientKeepsProxyAuthorizationSeparateFromJellyfinAuthentication() = runBlocking {
		TestServer { request ->
			if (request.uri.path.endsWith("/Users/AuthenticateByName")) {
				Response(200, """{"User":{"Id":"user-id"},"AccessToken":"fixture-token"}""")
			} else Response(200, """{"Items":[]}""")
		}.use { server ->
			val factory = ServerHttpClientFactory(PreferenceManager(MapSettings()))
			val profile = factory.profile(server.baseUrl, "fixture-user").copy(
				customHeaders = mapOf("Authorization" to "Basic fake-proxy-credential")
			)
			HttpClient(OkHttp) { factory.configure(this, profile) }.use { client ->
				val auth = JellyfinServerApi.authenticate(server.baseUrl, "fixture-user", "fixture-password", client, "device-fixture")
				assertEquals("fixture-token", auth.accessToken)
			}
			val activeHeaders = { mapOf("Authorization" to "Basic active-proxy-credential") }
			val client = HttpClient(OkHttp) { factory.configure(this, profile, activeHeaders) }
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", client, "device-fixture").use { api ->
				assertTrue(api.getPlaylists().isEmpty())
			}
			assertEquals(listOf("/jellyfin/Users/AuthenticateByName", "/jellyfin/System/Info/Public", "/jellyfin/Items"), server.requests.map { it.uri.path })
			server.requests.forEach { request ->
				val login = request.uri.path != "/jellyfin/Items"
				val proxy = if (login) "Basic fake-proxy-credential" else "Basic active-proxy-credential"
				assertEquals(proxy, request.header("Authorization"))
				assertTrue(assertNotNull(request.header("X-Emby-Authorization")).startsWith("MediaBrowser "))
				assertEquals(if (login) null else "fixture-token", request.header("X-Emby-Token"))
			}
		}
	}

	@Test
	fun fillsAnAlbumPageWhenTheServerReturnsShortBatches() = runBlocking {
		TestServer { request ->
			val offset = request.query["startIndex"]?.toInt() ?: -1
			if (request.uri.path != "/jellyfin/Items" || offset !in 1..2) Response(404)
			else Response(200, """
				{"Items":[{"Id":"album-$offset","Name":"Album $offset","DateCreated":"2023-03-01T00:00:00Z",
				  "AlbumArtist":"Performer","AlbumArtists":[{"Name":"Performer","Id":"artist-id"}],
				  "Genres":["Jazz"],"ChildCount":2,"RunTimeTicks":20000000,"UserData":{"IsFavorite":true}}],
				 "StartIndex":$offset,"TotalRecordCount":3}
			""")
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val albums = api.getAlbums(AlbumListType.AlphabeticalByName, 2, 1)
				assertEquals(listOf("album-1", "album-2"), albums.map { it.id })
				val album = albums.first()
				assertEquals("artist-id", album.artistId)
				assertEquals(listOf("Jazz"), album.genres)
				assertEquals(2L, album.duration?.inWholeSeconds)
				assertEquals(2, album.songCount)
				assertNotNull(album.starredAt)
			}
			assertEquals(listOf("1", "2"), server.requests.map { it.query["startIndex"] })
			val request = server.requests.first()
			assertEquals("user-id", request.query["userId"])
			assertEquals("MusicAlbum", request.query["includeItemTypes"])
			assertEquals("SortName", request.query["sortBy"])
			assertEquals("fixture-token", request.header("X-Emby-Token"))
			assertTrue(assertNotNull(request.header("Authorization")).contains("Token=\"fixture-token\""))
		}
	}

	@Test
	fun loadsAnAlbumAndItsAudioChildrenInDiscAndTrackOrder() = runBlocking {
		TestServer { request ->
			when (request.query["includeItemTypes"]) {
				"MusicAlbum" -> Response(200, """{"Items":[{"Id":"album-id","Name":"Album","AlbumArtist":"Album artist"}]}""")
				"Audio" -> Response(200, """
					{"items":[{"id":"song-id","name":"Song","album":"Album","albumId":"album-id",
					 "albumPrimaryImageTag":"cover-tag","artists":["Song artist"],"artistItems":[{"id":"performer-id","name":"Song artist"}],
					 "container":"flac","indexNumber":11,"parentIndexNumber":2,"runTimeTicks":100000000,
					 "userData":{"playCount":2,"lastPlayedDate":"2026-07-16T19:30:00Z","isFavorite":true},
					 "mediaSources":[{"size":50000,"bitrate":320000,"mediaStreams":[{"type":"Audio","sampleRate":48000}]}]}]}
				""")
				else -> Response(404)
			}
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val album = api.getAlbum("album-id")
				val song = album.songs.single()
				assertEquals(1, album.songCount)
				assertEquals(10L, album.duration?.inWholeSeconds)
				assertEquals("performer-id", song.artistId)
				assertEquals("Song artist", song.artistName)
				assertEquals("album-id", song.coverArtId)
				assertEquals(11, song.trackNumber)
				assertEquals(2, song.discNumber)
				assertEquals(320, song.bitRate)
				assertEquals(48_000, song.sampleRate)
				assertEquals(50_000L, song.fileSize)
				assertEquals("audio/flac", song.mimeType)
				assertEquals(2, song.playCount)
				assertNotNull(song.starredAt)
			}
			assertEquals("album-id", server.requests.first().query["ids"])
			assertEquals("album-id", server.requests.last().query["parentId"])
			assertEquals("ParentIndexNumber,IndexNumber,SortName", server.requests.last().query["sortBy"])
		}
	}

	@Test
	fun loadsAllArtistPagesWithoutChangingArtistIds() = runBlocking {
		TestServer { request ->
			val index = request.query["startIndex"]?.toInt() ?: -1
			if (request.uri.path != "/jellyfin/Artists" || index !in 0..1) Response(404)
			else Response(200, """
				{"Items":[{"Id":"artist-$index","Name":"Artist $index","AlbumCount":2,
				 "ImageTags":{"Primary":"tag"},"ProviderIds":{"MusicBrainzArtist":"mbid"}}],"TotalRecordCount":2}
			""")
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val artists = api.getArtists().flatMap { it.artists }
				assertEquals(listOf("artist-0", "artist-1"), artists.map { it.id })
				assertEquals("artist-0", artists.first().coverArtId)
				assertEquals("mbid", artists.first().musicBrainzId)
				assertEquals(2, artists.first().albumCount)
			}
			assertEquals(listOf("0", "1"), server.requests.map { it.query["startIndex"] })
		}
	}

	@Test
	fun preservesTheSearchTermAndReturnsEachMusicResultType() = runBlocking {
		TestServer { request ->
			val id = when {
				request.uri.path == "/jellyfin/Artists" -> "artist-id"
				request.query["includeItemTypes"] == "MusicAlbum" -> "album-id"
				request.query["includeItemTypes"] == "Audio" -> "song-id"
				else -> "unexpected"
			}
			Response(200, """{"Items":[{"Id":"$id","Name":"Match"}],"TotalRecordCount":1}""")
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val result = api.searchID3("Téo & friends + guests")
				assertEquals("artist-id", result.artists.single().id)
				assertEquals("album-id", result.albums.single().id)
				assertEquals("song-id", result.songs.single().id)
			}
			assertEquals(3, server.requests.size)
			assertTrue(server.requests.all { it.query["searchTerm"] == "Téo & friends + guests" })
		}
	}

	@Test
	fun loadsMusicGenresWithTheirSongAndAlbumCounts() = runBlocking {
		TestServer { request ->
			if (request.uri.path != "/jellyfin/MusicGenres") Response(404)
			else Response(200, """{"Items":[{"Id":"genre-id","Name":"Jazz","AlbumCount":4,"SongCount":10}]}""")
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val genre = api.getGenres().single()
				assertEquals("Jazz", genre.name)
				assertEquals(4, genre.albumCount)
				assertEquals(10, genre.songCount)
			}
			assertEquals("Audio,MusicAlbum", server.requests.single().query["includeItemTypes"])
		}
	}

	@Test
	fun leavesMetadataImageUrlsEmptyRatherThanPublishingCredentials() = runBlocking {
		TestServer { request ->
			when (request.query["ids"]) {
				"album-id" -> Response(200, """
					{"Items":[{"Id":"album-id","Name":"Album","Overview":"Album notes","ImageTags":{"Primary":"image"}}]}
				""")
				"artist-id" -> Response(200, """
					{"Items":[{"Id":"artist-id","Name":"Artist","Overview":"Bio","ImageTags":{"Primary":"image"}}]}
				""")
				else -> Response(200, """{"Items":[{"Id":"related","Name":"Related"}]}""")
			}
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val album = api.getAlbumInfo("album-id")
				assertEquals("Album notes", album.notes)
				assertEquals(null, album.largeImageUrl)
				val artist = api.getArtistInfo("artist-id")
				assertEquals("Bio", artist.biography)
				assertEquals("related", artist.similarArtists.single().id)
				assertEquals("", artist.largeImageUrl)
			}
		}
	}

	@Test
	fun usesPrivateMediaUrlsWithTheRequestedBitrateAndArtworkSize() = runBlocking {
		TestServer { Response(404) }.use { server ->
			val token = "fixture+key&value"
			JellyfinServerApi(server.baseUrl, "user-id", token, server.client()).use { api ->
				val direct = URI(api.getStreamUrl("song-id"))
				assertEquals("/jellyfin/Audio/song-id/stream", direct.path)
				assertEquals(mapOf("static" to "true", "ApiKey" to token), direct.queryParameters())
				val opus = URI(api.getStreamUrl("song-id", 192, "opus"))
				assertEquals("/jellyfin/Audio/song-id/stream.ogg", opus.path)
				assertEquals("opus", opus.queryParameters()["audioCodec"])
				assertEquals("192000", opus.queryParameters()["audioBitRate"])
				assertEquals("false", opus.queryParameters()["static"])
				val cover = URI(api.getCoverArtUrl("album-id", "512"))
				assertEquals("/jellyfin/Items/album-id/Images/Primary", cover.path)
				assertEquals(mapOf("maxWidth" to "512", "maxHeight" to "512", "ApiKey" to token), cover.queryParameters())
				assertTrue(URI(api.getCoverArtUrl("album-id", auth = false)).queryParameters().isEmpty())
			}
			assertTrue(server.requests.isEmpty())
		}
	}

	@Test
	fun revokesTheAuthenticatedSession() = runBlocking {
		TestServer { Response(204) }.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				api.revokeSession()
			}
			val request = server.requests.single()
			assertEquals("POST", request.method)
			assertEquals("/jellyfin/Sessions/Logout", request.uri.path)
			assertEquals("fixture-token", request.header("X-Emby-Token"))
			assertTrue(request.query.isEmpty())
		}
	}

	@Test
	fun sendsFavoriteTogglesToTheUserScopedEndpoint() = runBlocking {
		TestServer { Response(200, "{}") }.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				api.star("song-id", "album-id")
				api.unstar("song-id")
			}
			assertEquals(listOf("POST", "POST", "DELETE"), server.requests.map { it.method })
			assertEquals(listOf("song-id", "album-id", "song-id"), server.requests.map { it.uri.path.substringAfterLast('/') })
			assertTrue(server.requests.all { it.uri.path.startsWith("/jellyfin/UserFavoriteItems/") })
			assertTrue(server.requests.all { it.query["userId"] == "user-id" })
		}
	}

	@Test
	fun scrobblesTheSubmissionTimestampWithoutCountingNowPlayingAsAnotherPlay() = runBlocking {
		TestServer { Response(204) }.use { server ->
			val time = kotlin.time.Instant.parse("2026-01-02T13:45:00Z")
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				api.scrobble("song-id", submission = false)
				api.scrobble("song-id", time = time, submission = true)
			}
			val (nowPlaying, submission) = server.requests.toList()
			assertEquals("/jellyfin/Sessions/Playing/Progress", nowPlaying.uri.path)
			assertEquals("song-id", Json.parseToJsonElement(nowPlaying.body).jsonObject.getValue("ItemId").jsonPrimitive.content)
			assertEquals("POST", submission.method)
			assertEquals("/jellyfin/UserPlayedItems/song-id", submission.uri.path)
			assertEquals(time.toString(), submission.query["datePlayed"])
		}
	}

	@Test
	fun convertsLyricTicksToMillisecondsAndFallsBackOnNotFound() = runBlocking {
		TestServer { request ->
			when (request.uri.path) {
				"/jellyfin/Audio/song-id/Lyrics" -> Response(200, """
					{"Metadata":{"IsSynced":true,"Artist":"Performer","Title":"Track","Offset":1000000},
					 "Lyrics":[{"Text":"First line","Start":120050000},{"Text":"Second line","Start":500000000}]}
				""")
				"/jellyfin/Audio/missing/Lyrics" -> Response(404)
				else -> Response(403)
			}
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val lyric = api.getLyrics("song-id").single()
				assertTrue(lyric.synced)
				assertEquals("Track", lyric.displayTitle)
				assertEquals("Performer", lyric.displayArtist)
				assertEquals(listOf(12_105, 50_100), lyric.lines.map { it.start })
				assertTrue(api.getLyrics("missing").isEmpty())
				assertEquals(403, assertFailsWith<JellyfinHttpException> { api.getLyrics("forbidden") }.statusCode)
			}
		}
	}

	@Test
	fun rejectsUnsupportedFeaturesWithoutIssuingHttpRequests() = runBlocking {
		TestServer { Response(404) }.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				assertFailsWith<UnsupportedServerFeatureException> { api.getInternetRadioStations() }
				assertFailsWith<UnsupportedServerFeatureException> { api.createInternetRadioStation("https://example.com", "Radio") }
				assertFailsWith<UnsupportedServerFeatureException> { api.getShares() }
				assertFailsWith<UnsupportedServerFeatureException> { api.createShare(listOf("song-id")) }
				assertFailsWith<UnsupportedServerFeatureException> { api.deleteShare("share-id") }
				assertFailsWith<UnsupportedServerFeatureException> { api.setRating("song-id", 4) }
			}
			assertTrue(server.requests.isEmpty())
		}
	}

	@Test
	fun pagesMusicPlaylistsAndLoadsTheirSongsInPlaylistOrder() = runBlocking {
		TestServer { request ->
			val id = request.query["ids"]
			val offset = request.query["startIndex"]?.toInt() ?: 0
			when (request.uri.path) {
				"/jellyfin/Items" -> Response(200, """
					{"Items":[{"Id":"${id ?: "playlist-$offset"}","Name":"List","Type":"Playlist"}],"TotalRecordCount":2}
				""")
				"/jellyfin/Playlists/playlist-0" -> Response(200, """{"OpenAccess":false}""")
				"/jellyfin/Playlists/playlist-0/Items" -> Response(200, """
					{"Items":[{"Id":"song-$offset","Name":"Track","Type":"Audio","PlaylistItemId":"entry-$offset"}],"TotalRecordCount":2}
				""")
				else -> Response(404)
			}
		}.use { server ->
			val api: MusicServerApi = JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client())
			api.use {
				assertEquals(listOf("playlist-0", "playlist-1"), api.getPlaylists().map { it.id })
				val playlist = api.getPlaylist("playlist-0")
				assertEquals(listOf("song-0", "song-1"), playlist.songs.map { it.id })
				assertEquals(false, playlist.public)
			}
			val listed = server.requests.first()
			assertEquals("Playlist", listed.query["includeItemTypes"])
			assertEquals("Audio", listed.query["mediaTypes"])
		}
	}

	@Test
	fun createsRenamesAndDeletesAPlaylistUsingDocumentedRoutes() = runBlocking {
		TestServer { request ->
			when (request.method to request.uri.path) {
				"POST" to "/jellyfin/Playlists" -> Response(200, """{"Id":"playlist-id"}""")
				"GET" to "/jellyfin/Items" -> Response(200, """{"Items":[{"Id":"playlist-id","Name":"My mix","Type":"Playlist"}]}""")
				"GET" to "/jellyfin/Playlists/playlist-id" -> Response(200, """{"OpenAccess":false}""")
				"GET" to "/jellyfin/Playlists/playlist-id/Items" -> Response(200, """
					{"Items":[{"Id":"song-id","Name":"Track","Type":"Audio","PlaylistItemId":"entry-id"}]}
				""")
				"POST" to "/jellyfin/Playlists/playlist-id", "DELETE" to "/jellyfin/Items/playlist-id" -> Response(204)
				else -> Response(404)
			}
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				val playlist = api.createPlaylist("My mix", listOf("song-id"))
				assertEquals("playlist-id", playlist.id)
				assertEquals("song-id", playlist.songs.single().id)
				api.updatePlaylist(playlist.id, name = "New name", public = false)
				api.deletePlaylist(playlist.id)
			}
			val create = Json.parseToJsonElement(server.requests.first().body).jsonObject
			assertEquals("Audio", create.getValue("MediaType").jsonPrimitive.content)
			assertEquals("user-id", create.getValue("UserId").jsonPrimitive.content)
			assertEquals(Json.parseToJsonElement("""["song-id"]"""), create["Ids"])
			val update = server.requests.single { it.method == "POST" && it.uri.path.endsWith("playlist-id") }
			assertEquals(Json.parseToJsonElement("""{"Name":"New name","IsPublic":false}"""), Json.parseToJsonElement(update.body))
			assertEquals("DELETE", server.requests.last().method)
		}
	}

	@Test
	fun removesPlaylistEntriesByIndexWithoutRemovingTheMediaId() = runBlocking {
		TestServer { request ->
			when (request.method) {
				"GET" -> Response(200, """
					{"Items":[{"Id":"video","Name":"Video","Type":"MusicVideo","PlaylistItemId":"video-entry"},
					 {"Id":"song-id","Name":"Track","Type":"Audio","PlaylistItemId":"entry-id"}]}
				""")
				else -> Response(204)
			}
		}.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				api.updatePlaylist("playlist-id", songIdsToAdd = listOf("new-song"), songIndicesToRemove = listOf(0))
				assertFailsWith<IllegalArgumentException> {
					api.updatePlaylist("playlist-id", songIndicesToRemove = listOf(1))
				}
			}
			val methods = server.requests.map { it.method }
			assertEquals(listOf("GET", "DELETE", "POST", "GET"), methods)
			assertTrue(server.requests.all { it.uri.path == "/jellyfin/Playlists/playlist-id/Items" })
			assertEquals("entry-id", server.requests.single { it.method == "DELETE" }.query["entryIds"])
			assertEquals("new-song", server.requests.single { it.method == "POST" }.query["ids"])
		}
	}

	@Test
	fun doesNotDeleteAnItemThatIsNotAPlaylist() = runBlocking {
		TestServer { Response(200, """{"Items":[{"Id":"song-id","Name":"Song","Type":"Audio"}]}""") }.use { server ->
			JellyfinServerApi(server.baseUrl, "user-id", "fixture-token", server.client()).use { api ->
				assertFailsWith<SerializationException> { api.deletePlaylist("song-id") }
			}
			assertEquals(listOf("GET"), server.requests.map { it.method })
		}
	}

	private data class Request(
		val method: String,
		val uri: URI,
		val headers: Map<String, List<String>>,
		val body: String,
	) {
		fun header(name: String): String? = headers.entries
			.firstOrNull { it.key.equals(name, ignoreCase = true) }
			?.value?.singleOrNull()

		val query: Map<String, String> get() = uri.queryParameters()
	}

	private data class Response(val status: Int, val body: String = "", val location: String? = null)

	private class TestServer(respond: (Request) -> Response) : AutoCloseable {
		val requests = ConcurrentLinkedQueue<Request>()
		private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
		val baseUrl = "http://127.0.0.1:${server.address.port}/jellyfin/"

		init {
			server.createContext("/") { exchange ->
				exchange.use {
					val request = Request(
						exchange.requestMethod,
						exchange.requestURI,
						exchange.requestHeaders.toMap(),
						exchange.requestBody.bufferedReader().use { it.readText() },
					)
					requests.add(request)
					val response = respond(request)
					val bytes = response.body.trimIndent().toByteArray()
					response.location?.let { exchange.responseHeaders.set("Location", it) }
					exchange.responseHeaders.set("Content-Type", "application/json")
					exchange.sendResponseHeaders(response.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
					if (bytes.isNotEmpty()) exchange.responseBody.write(bytes)
				}
			}
			server.start()
		}

		fun client() = HttpClient(OkHttp) {
			defaultRequest { header("X-Test-Proxy", "fixture-proxy") }
		}

		override fun close() = server.stop(0)
	}
}

private fun URI.queryParameters(): Map<String, String> =
	rawQuery.orEmpty().split('&').filter(String::isNotEmpty).associate { parameter ->
		val (key, value) = parameter.split('=', limit = 2)
		URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
	}
