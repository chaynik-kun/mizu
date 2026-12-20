package chaynik.mizu.domain.server

import dev.zt64.subsonic.api.model.Album
import dev.zt64.subsonic.api.model.AlbumInfo
import dev.zt64.subsonic.api.model.AlbumListType
import dev.zt64.subsonic.api.model.ArtistInfo
import dev.zt64.subsonic.api.model.Artists
import dev.zt64.subsonic.api.model.Genre
import dev.zt64.subsonic.api.model.InternetRadioStation
import dev.zt64.subsonic.api.model.Playlist
import dev.zt64.subsonic.api.model.SearchResult
import dev.zt64.subsonic.api.model.Share
import dev.zt64.subsonic.api.model.Song
import dev.zt64.subsonic.api.model.StructuredLyrics
import io.ktor.client.HttpClient
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.ParametersBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class JellyfinAuthentication(
	val userId: String,
	val accessToken: String,
	val serverVersion: String?,
)

class JellyfinServerApi(
	baseUrl: String,
	private val userId: String,
	private val accessToken: String,
	private val httpClient: HttpClient,
	deviceId: String? = null,
) : MusicServerApi {
	private val http = JellyfinHttp(baseUrl, httpClient, deviceId, accessToken)

	override suspend fun getAlbums(type: AlbumListType, size: Int, offset: Int): List<Album> =
		pages("Items", maxItems = size, offset = offset) {
			itemQuery("MusicAlbum", ALBUM_FIELDS)
			val order = when (type) {
				AlbumListType.Random -> "Random"
				AlbumListType.Newest -> "DateCreated"
				AlbumListType.Frequent -> "PlayCount"
				AlbumListType.Recent -> "DatePlayed"
				AlbumListType.AlphabeticalByArtist -> "AlbumArtist,SortName"
				AlbumListType.Highest -> unsupported("sorting albums by personal rating")
				AlbumListType.Starred -> {
					append("isFavorite", "true")
					"SortName"
				}
				is AlbumListType.ByGenre -> {
					append("genres", type.genre)
					"SortName"
				}
				is AlbumListType.ByYear -> {
					val first = minOf(type.fromYear, type.toYear)
					val last = maxOf(type.fromYear, type.toYear)
					require(first > 0 && last - first <= 500) { "Invalid Jellyfin album year range" }
					append("years", (first..last).joinToString(","))
					"ProductionYear,SortName"
				}
				AlbumListType.AlphabeticalByName -> "SortName"
			}
			append("sortBy", order)
			append("sortOrder", when (type) {
				AlbumListType.Newest, AlbumListType.Frequent, AlbumListType.Recent -> "Descending"
				is AlbumListType.ByYear -> if (type.fromYear > type.toYear) "Descending,Ascending" else "Ascending"
				else -> "Ascending"
			})
		}.map { it.toAlbum() }

	override suspend fun getAlbum(id: String): Album {
		val album = item(id, "MusicAlbum", ALBUM_FIELDS)
		val tracks = pages("Items") {
			itemQuery("Audio", TRACK_FIELDS)
			append("parentId", id)
			append("sortBy", "ParentIndexNumber,IndexNumber,SortName")
			append("sortOrder", "Ascending")
		}
		return album.toAlbum(tracks)
	}

	override suspend fun getAudioCatalog(): List<Song> = pages("Items", completeCatalog = true) {
		itemQuery("Audio", TRACK_FIELDS)
		append("sortBy", "SortName")
		append("sortOrder", "Ascending")
		append("enableTotalRecordCount", "true")
	}.map { track ->
		if (track.text("Type")?.let { it != "Audio" } == true) {
			throw SerializationException("Jellyfin Audio catalog returned a non-audio item")
		}
		track.toSong()
	}

	override suspend fun getAlbumInfo(id: String): AlbumInfo {
		val album = item(id, "MusicAlbum", ALBUM_FIELDS)
		return AlbumInfo(
			musicBrainzId = album.musicBrainz("MusicBrainzAlbum"),
			notes = album.text("Overview"),
		)
	}

	override suspend fun getArtists(): Artists = buildJsonObject {
		val groups = artists().groupBy { artist ->
			(artist.text("SortName") ?: artist.requiredText("Name")).firstOrNull()
				?.takeIf(Char::isLetter)?.uppercase().orEmpty().ifEmpty { "#" }
		}
		put("ignoredArticles", "")
		put("index", JsonArray(groups.map { (letter, group) ->
			buildJsonObject {
				put("name", letter)
				put("artist", JsonArray(group.map(JsonObject::artistPayload)))
			}
		}))
	}.toSubsonic()

	private suspend fun artists(searchTerm: String? = null): List<JsonObject> =
		pages("Artists", maxItems = if (searchTerm != null) SEARCH_LIMIT else Int.MAX_VALUE) {
			append("fields", ARTIST_FIELDS)
			append("enableUserData", "true")
			append("sortBy", "SortName")
			append("sortOrder", "Ascending")
			searchTerm?.let { append("searchTerm", it) }
		}

	override suspend fun getArtistInfo(id: String): ArtistInfo = coroutineScope {
		val artist = async { item(id, "MusicArtist", ARTIST_FIELDS) }
		val related = async {
			pages("Artists", id, "Similar", maxItems = SEARCH_LIMIT) {
				append("fields", ARTIST_FIELDS)
			}
		}
		val item = artist.await()
		buildJsonObject {
			put("musicBrainzId", item.musicBrainz("MusicBrainzArtist"))
			put("biography", item.text("Overview"))
			put("smallImageUrl", "")
			put("mediumImageUrl", "")
			put("largeImageUrl", "")
			put("similarArtist", JsonArray(related.await().map(JsonObject::artistPayload)))
		}.toSubsonic()
	}

	override suspend fun getGenres(): List<Genre> {
		suspend fun fetch(path: String) = pages(path) {
			append("includeItemTypes", "Audio,MusicAlbum")
			append("fields", "ItemCounts")
			append("sortBy", "SortName")
		}
		val genres = try {
			fetch("MusicGenres")
		} catch (e: JellyfinHttpException) {
			if (e.statusCode != 404) throw e
			fetch("Genres")
		}
		return genres.map(JsonObject::toGenre)
	}

	override suspend fun searchID3(query: String): SearchResult = coroutineScope {
		if (query.isBlank()) return@coroutineScope JsonObject(emptyMap()).toSubsonic()
		val artists = async { artists(query) }
		val albums = async { searchItems(query, "MusicAlbum", ALBUM_FIELDS) }
		val songs = async { searchItems(query, "Audio", TRACK_FIELDS) }
		buildJsonObject {
			put("artist", JsonArray(artists.await().map(JsonObject::artistPayload)))
			put("album", JsonArray(albums.await().map { it.albumPayload() }))
			put("song", JsonArray(songs.await().map(JsonObject::songPayload)))
		}.toSubsonic()
	}

	private suspend fun searchItems(query: String, kind: String, fields: String) =
		pages("Items", maxItems = SEARCH_LIMIT) {
			itemQuery(kind, fields)
			append("searchTerm", query)
		}

	override suspend fun getPlaylists(): List<Playlist> = pages("Items") {
		itemQuery("Playlist", PLAYLIST_FIELDS)
		append("mediaTypes", "Audio")
		append("sortBy", "SortName")
	}.map { it.toPlaylist() }

	override suspend fun getPlaylist(id: String): Playlist = coroutineScope {
		val playlist = async { item(id, "Playlist", PLAYLIST_FIELDS) }
		val tracks = async { playlistTracks(id) }
		val access = async { http.request(HttpMethod.Get, "Playlists", id).jellyfinObject() }
		playlist.await().toPlaylist(tracks.await(), access.await())
	}

	override suspend fun createPlaylist(name: String, songIds: List<String>): Playlist {
		require(name.isNotBlank()) { "Playlist name cannot be blank" }
		val result = http.request(HttpMethod.Post, "Playlists", body = buildJsonObject {
			put("Name", name)
			put("Ids", JsonArray(songIds.map(::JsonPrimitive)))
			put("UserId", userId)
			put("MediaType", "Audio")
			put("IsPublic", false)
		}).jellyfinObject()
		return getPlaylist(result.id())
	}

	override suspend fun updatePlaylist(
		id: String,
		name: String?,
		comment: String?,
		public: Boolean?,
		songIdsToAdd: List<String>,
		songIndicesToRemove: List<Int>,
	) {
		if (comment != null) unsupported("editing playlist descriptions")
		require(name == null || name.isNotBlank()) { "Playlist name cannot be blank" }
		require(songIdsToAdd.none { it.isBlank() || ',' in it }) { "Invalid Jellyfin song ID" }
		require(songIndicesToRemove.none { it < 0 }) { "Playlist song indices cannot be negative" }
		val entryIds = if (songIndicesToRemove.isEmpty()) emptyList() else {
			val tracks = playlistTracks(id)
			songIndicesToRemove.distinct().map { index ->
				val track = requireNotNull(tracks.getOrNull(index)) { "Playlist song index is out of range" }
				track.requiredText("PlaylistItemId")
			}
		}
		if (name != null || public != null) {
			http.request(HttpMethod.Post, "Playlists", id, body = buildJsonObject {
				name?.let { put("Name", it) }
				public?.let { put("IsPublic", it) }
			})
		}
		if (entryIds.isNotEmpty()) {
			deletePlaylistEntries(id, entryIds)
		}
		songIdsToAdd.chunked(100).forEach { ids ->
			http.request(HttpMethod.Post, "Playlists", id, "Items") {
				append("userId", userId)
				append("ids", ids.joinToString(","))
			}
		}
	}

	override suspend fun removePlaylistSong(playlistId: String, songId: String, position: Int) {
		require(position >= 0)
		val response = http.request(HttpMethod.Get, "Playlists", playlistId, "Items") {
			append("userId", userId)
		}.jellyfinObject()
		val items = response.items()
		check((response.int("StartIndex") ?: 0) == 0 && (response.int("TotalRecordCount") ?: items.size) == items.size) {
			"The server returned an incomplete playlist; refresh it before removing a track"
		}
		val track = items.asSequence().filter { it.text("Type") == "Audio" }.elementAtOrNull(position)
		check(track != null && track.id().equals(songId, ignoreCase = true)) {
			"The playlist changed; refresh it before removing a track"
		}
		val entryId = track.requiredText("PlaylistItemId")
		check(',' !in entryId && items.count { it.text("PlaylistItemId") == entryId } == 1) {
			"Jellyfin returned an ambiguous playlist entry ID"
		}
		deletePlaylistEntries(playlistId, listOf(entryId))
	}

	private suspend fun deletePlaylistEntries(id: String, entryIds: List<String>) {
		http.request(HttpMethod.Delete, "Playlists", id, "Items") { append("entryIds", entryIds.joinToString(",")) }
	}

	override suspend fun deletePlaylist(id: String) {
		val playlist = playlistForDeletion(id) ?: return
		if (playlist.flag("CanDelete") == false) throw PlaylistDeletionDeniedException()
		val response = http.request(HttpMethod.Delete, "Items", id, allowNotFound = true)
		if (response.status == HttpStatusCode.NotFound && playlistForDeletion(id) != null) {
			throw JellyfinHttpException(response.status.value, "DELETE Items")
		}
	}

	private suspend fun playlistForDeletion(id: String): JsonObject? {
		require(id.isNotBlank() && ',' !in id) { "Invalid Jellyfin item ID" }
		val items = http.request(HttpMethod.Get, "Items") {
			append("userId", userId)
			append("ids", id)
			append("fields", "CanDelete")
			append("limit", "2")
		}.jellyfinObject().items()
		if (items.isEmpty()) return null
		val item = items.singleOrNull()
		// 通用删除接口也会删除媒体文件，先校验类型
		if (item == null || !item.id().equals(id, ignoreCase = true) || item.text("Type") != "Playlist") {
			throw SerializationException("Jellyfin did not return the requested playlist")
		}
		return item
	}

	private suspend fun playlistTracks(id: String): List<JsonObject> = pages("Playlists", id, "Items") {
		append("fields", TRACK_FIELDS)
		append("enableUserData", "true")
	}.filter { it.text("Type") == "Audio" }

	override fun getCoverArtUrl(id: String, size: String?, auth: Boolean): String =
		http.url("Items", id, "Images", "Primary") {
			size?.toIntOrNull()?.takeIf { it > 0 }?.let {
				append("maxWidth", it.toString())
				append("maxHeight", it.toString())
			}
			if (auth) append("ApiKey", accessToken)
		}.toString()

	override fun getStreamUrl(id: String, maxBitRate: Int, format: String?): String {
		require(maxBitRate in 0..(Int.MAX_VALUE / 1_000)) { "Invalid Jellyfin audio bitrate" }
		val requestedFormat = format?.lowercase()?.takeIf { it.isNotBlank() && it != "raw" }
		require(requestedFormat == null || FORMAT_PATTERN.matches(requestedFormat)) { "Invalid Jellyfin audio format" }
		val direct = requestedFormat == null && maxBitRate == 0
		val container = when (requestedFormat) {
			"opus", "vorbis" -> "ogg"
			"alac" -> "m4a"
			else -> requestedFormat ?: "mp3"
		}
		return http.url("Audio", id, if (direct) "stream" else "stream.$container") {
			append("static", direct.toString())
			append("ApiKey", accessToken)
			when (requestedFormat) {
				"opus", "vorbis", "alac" -> append("audioCodec", requestedFormat)
			}
			if (maxBitRate > 0) append("audioBitRate", (maxBitRate * 1_000).toString())
		}.toString()
	}

	override suspend fun getLyrics(id: String): List<StructuredLyrics> {
		val response = http.request(HttpMethod.Get, "Audio", id, "Lyrics", allowNotFound = true)
		return if (response.status == HttpStatusCode.NotFound) emptyList() else response.jellyfinObject().toLyrics()
	}

	override suspend fun star(vararg ids: String) = setFavorite(ids.asList(), HttpMethod.Post)
	override suspend fun unstar(vararg ids: String) = setFavorite(ids.asList(), HttpMethod.Delete)

	private suspend fun setFavorite(ids: List<String>, method: HttpMethod) {
		ids.forEach { id ->
			http.request(method, "UserFavoriteItems", id) { append("userId", userId) }
		}
	}

	override suspend fun scrobble(id: String, time: Instant, submission: Boolean) {
		if (submission) {
			http.request(HttpMethod.Post, "UserPlayedItems", id) {
				append("userId", userId)
				append("datePlayed", time.toString())
			}
		} else {
			// 播放开始接口会增加次数，进度接口只更新当前曲目
			http.request(HttpMethod.Post, "Sessions", "Playing", "Progress", body = buildJsonObject {
				put("ItemId", id)
				put("CanSeek", true)
				put("IsPaused", false)
			})
		}
	}

	override suspend fun setRating(id: String, rating: Int): Unit = unsupported("personal star ratings")
	override suspend fun getShares(): List<Share> = unsupported("public sharing")
	override suspend fun createShare(entries: List<String>, description: String?, expiresAt: Instant?): Share =
		unsupported("public sharing")

	override suspend fun deleteShare(id: String): Unit = unsupported("public sharing")
	override suspend fun getInternetRadioStations(): List<InternetRadioStation> = unsupported("internet radio stations")
	override suspend fun createInternetRadioStation(streamUrl: String, name: String, homepageUrl: String?): Unit =
		unsupported("internet radio stations")

	private suspend fun item(id: String, kind: String, fields: String): JsonObject {
		require(id.isNotBlank() && ',' !in id) { "Invalid Jellyfin item ID" }
		val result = http.request(HttpMethod.Get, "Items") {
			append("userId", userId)
			itemQuery(kind, fields)
			append("ids", id)
			append("limit", "1")
		}.jellyfinObject().items()
		return result.singleOrNull()?.takeIf {
			it.id().equals(id, ignoreCase = true) && (it.text("Type") ?: kind) == kind
		}
			?: throw JellyfinHttpException(404, "item lookup")
	}

	private fun ParametersBuilder.itemQuery(kind: String, fields: String) {
		append("includeItemTypes", kind)
		append("fields", fields)
		append("recursive", "true")
		append("enableUserData", "true")
	}

	private suspend fun pages(
		vararg path: String,
		maxItems: Int = Int.MAX_VALUE,
		offset: Int = 0,
		completeCatalog: Boolean = false,
		query: ParametersBuilder.() -> Unit = {},
	): List<JsonObject> {
		require(maxItems >= 0 && offset >= 0) { "Invalid Jellyfin page bounds" }
		val items = mutableListOf<JsonObject>()
		val seen = if (completeCatalog) mutableSetOf<String>() else null
		var index = offset
		var expectedTotal = 0
		while (items.size < maxItems) {
			val limit = minOf(PAGE_SIZE, maxItems - items.size)
			val result = http.request(HttpMethod.Get, *path) {
				append("userId", userId)
				append("startIndex", index.toString())
				append("limit", limit.toString())
				query()
			}.jellyfinObject()
			val batch = result.items()
			val total = result.int("TotalRecordCount")?.takeIf { it > 0 }
			if (total != null) expectedTotal = maxOf(expectedTotal, total)
			if (batch.isEmpty()) {
				if (completeCatalog && index < expectedTotal) throw SerializationException("Jellyfin Audio catalog ended early")
				break
			}
			val receivedIndex = result.int("StartIndex")
			if (receivedIndex != null && receivedIndex != index) {
				throw SerializationException("Jellyfin returned an unexpected page offset")
			}
			if (seen != null && (batch.size > limit || batch.any { !seen.add(it.id().lowercase()) })) {
				throw SerializationException("Jellyfin Audio catalog returned an inconsistent page")
			}
			items.addAll(batch.take(limit))
			if (batch.size > Int.MAX_VALUE - index) break
			index += batch.size
			if (if (completeCatalog) expectedTotal > 0 && index >= expectedTotal
				else if (total != null) index >= total else batch.size < limit
			) break
		}
		return items
	}

	suspend fun revokeSession() {
		http.request(HttpMethod.Post, "Sessions", "Logout")
	}

	private fun unsupported(feature: String): Nothing = throw UnsupportedServerFeatureException(ServerType.JELLYFIN, feature)

	override fun close() {
		http.close()
		httpClient.close()
	}

	companion object {
		private const val PAGE_SIZE = 500
		private const val SEARCH_LIMIT = 20
		private const val ALBUM_FIELDS = "DateCreated,Genres,ChildCount,ProviderIds,CumulativeRunTimeTicks,Overview,ExternalUrls"
		private const val PLAYLIST_FIELDS = "DateCreated,DateLastMediaAdded,ChildCount,CumulativeRunTimeTicks,Overview"
		private const val TRACK_FIELDS = "Genres,MediaSources,MediaStreams,ParentId,Path,ProviderIds"
		private const val ARTIST_FIELDS = "ItemCounts,Overview,ProviderIds,SortName"
		private val FORMAT_PATTERN = Regex("[a-z0-9]{1,12}")

		@OptIn(ExperimentalUuidApi::class)
		suspend fun authenticate(
			baseUrl: String,
			username: String,
			password: String,
			httpClient: HttpClient,
			deviceId: String = Uuid.random().toString(),
		): JellyfinAuthentication = JellyfinHttp(baseUrl, httpClient, deviceId).use { http ->
			val result = http.request(HttpMethod.Post, "Users", "AuthenticateByName", body = buildJsonObject {
				put("Username", username)
				put("Pw", password)
			}).jellyfinObject()
			val userId = result.obj("User")?.text("Id")?.takeIf(String::isNotBlank)
			val accessToken = result.text("AccessToken")?.takeIf(String::isNotBlank)
			if (userId == null || accessToken == null) {
				throw SerializationException("Jellyfin authentication response is missing the user ID or access token")
			}
			val serverVersion = try {
				http.request(HttpMethod.Get, "System", "Info", "Public").jellyfinObject().text("Version")
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				null
			}
			JellyfinAuthentication(userId, accessToken, serverVersion)
		}
	}
}
