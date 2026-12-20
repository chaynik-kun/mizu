package chaynik.mizu.domain.server

import dev.zt64.subsonic.api.model.Album
import dev.zt64.subsonic.api.model.Artist
import dev.zt64.subsonic.api.model.Genre
import dev.zt64.subsonic.api.model.Playlist
import dev.zt64.subsonic.api.model.Song
import dev.zt64.subsonic.api.model.StructuredLyrics
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.time.Instant

internal const val TICKS_PER_MILLISECOND = 10_000L
private const val TICKS_PER_SECOND = 10_000_000L
private val UNKNOWN_DATE = Instant.fromEpochSeconds(0)

internal fun JsonObject.int(name: String): Int? = (field(name) as? JsonPrimitive)?.intOrNull
internal fun JsonObject.long(name: String): Long? = (field(name) as? JsonPrimitive)?.longOrNull
internal fun JsonObject.flag(name: String): Boolean? = (field(name) as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.objects(name: String): List<JsonObject> =
	(field(name) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

private fun JsonObject.strings(name: String): List<String> =
	(field(name) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

internal fun JsonObject.requiredText(name: String): String = text(name)?.takeIf(String::isNotBlank)
	?: throw SerializationException("Jellyfin response is missing $name")

internal fun JsonObject.id(): String = requiredText("Id")
private fun JsonObject.name(): String = requiredText("Name")
internal fun JsonObject.musicBrainz(key: String): String? = obj("ProviderIds")?.entries
	?.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
	?.let { (it as? JsonPrimitive)?.contentOrNull }

private fun JsonObject.date(name: String): Instant? = text(name)?.let {
	runCatching { Instant.parse(it) }.getOrNull()
}

internal fun JsonObject.runtime(): Long? = long("RunTimeTicks") ?: long("CumulativeRunTimeTicks")

private fun Long.seconds(): Int = (this / TICKS_PER_SECOND).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

private fun JsonObject.primaryImageId(): String? = when {
	!obj("ImageTags")?.text("Primary").isNullOrBlank() -> id()
	!text("AlbumPrimaryImageTag").isNullOrBlank() -> text("AlbumId")
	!text("ParentPrimaryImageTag").isNullOrBlank() -> text("ParentPrimaryImageItemId")
	else -> null
}

internal inline fun <reified T> JsonObject.toSubsonic(): T = Json.decodeFromJsonElement(this)

private fun JsonObjectBuilder.putIfPresent(name: String, value: String?) {
	value?.let { put(name, it) }
}

private fun JsonObjectBuilder.putIfPresent(name: String, value: Number?) {
	value?.let { put(name, it) }
}

private fun JsonObjectBuilder.putFavorite(item: JsonObject) {
	val data = item.obj("UserData") ?: return
	if (data.flag("IsFavorite") == true) {
		// 服务端只返回收藏状态，没有收藏时间
		put("starred", UNKNOWN_DATE.toString())
	}
}

private fun JsonObjectBuilder.putGenres(item: JsonObject) {
	val genres = item.strings("Genres")
	putIfPresent("genre", genres.firstOrNull())
	// 兼容旧模型的曲风序列化格式
	put("genres", JsonArray(genres.map { buildJsonObject { put("name", it) } }))
}

internal fun JsonObject.albumPayload(tracks: List<JsonObject>? = null) = buildJsonObject {
	val item = this@albumPayload
	val artist = item.objects("AlbumArtists").firstOrNull() ?: item.objects("ArtistItems").firstOrNull()
	put("id", item.id())
	put("name", item.name())
	put("artist", item.text("AlbumArtist") ?: artist?.text("Name") ?: item.strings("Artists").firstOrNull().orEmpty())
	putIfPresent("artistId", artist?.text("Id"))
	put("coverArt", item.id())
	putIfPresent("year", item.int("ProductionYear"))
	put("created", (item.date("DateCreated") ?: UNKNOWN_DATE).toString())
	put("songCount", tracks?.size ?: item.int("SongCount") ?: item.int("ChildCount") ?: 0)
	putIfPresent("duration", (item.runtime() ?: tracks?.sumOf { it.runtime() ?: 0 })?.seconds())
	putIfPresent("musicBrainzId", item.musicBrainz("MusicBrainzAlbum"))
	putGenres(item)
	putFavorite(item)
	putIfPresent("played", item.obj("UserData")?.date("LastPlayedDate")?.toString())
	putIfPresent("playCount", item.obj("UserData")?.int("PlayCount"))
	tracks?.let { put("song", JsonArray(it.map(JsonObject::songPayload))) }
}

internal fun JsonObject.toAlbum(tracks: List<JsonObject>? = null): Album = albumPayload(tracks).toSubsonic()

internal fun JsonObject.songPayload() = buildJsonObject {
	val item = this@songPayload
	val artist = item.objects("ArtistItems").firstOrNull()
	val media = item.objects("MediaSources").firstOrNull()
	val stream = (media?.objects("MediaStreams").orEmpty() + item.objects("MediaStreams"))
		.firstOrNull { it.text("Type") == "Audio" }
	val path = item.text("Path") ?: media?.text("Path")
	val extension = (item.text("Container") ?: media?.text("Container"))?.substringBefore(',')
		?.takeIf(String::isNotBlank) ?: path?.substringAfterLast('.', "")?.substringBefore('?').orEmpty()
	put("id", item.id())
	put("title", item.name())
	put("artist", item.strings("Artists").takeIf { it.isNotEmpty() }?.joinToString(", ")
		?: artist?.text("Name") ?: item.text("AlbumArtist").orEmpty())
	putIfPresent("artistId", artist?.text("Id"))
	putIfPresent("album", item.text("Album"))
	putIfPresent("albumId", item.text("AlbumId"))
	putIfPresent("parent", item.text("ParentId"))
	putIfPresent("coverArt", item.primaryImageId() ?: item.text("AlbumId"))
	putIfPresent("duration", (item.runtime() ?: media?.runtime())?.seconds())
	putIfPresent("track", item.int("IndexNumber"))
	putIfPresent("discNumber", item.int("ParentIndexNumber"))
	putIfPresent("year", item.int("ProductionYear"))
	putIfPresent("bitRate", (stream?.int("BitRate") ?: media?.int("Bitrate"))?.div(1_000))
	putIfPresent("bitDepth", stream?.int("BitDepth"))
	putIfPresent("samplingRate", stream?.int("SampleRate"))
	putIfPresent("channelCount", stream?.int("Channels"))
	putIfPresent("size", media?.long("Size"))
	put("suffix", extension)
	put("contentType", audioMimeType(extension))
	putIfPresent("path", path)
	putIfPresent("comment", item.text("Overview") ?: stream?.text("Comment"))
	putIfPresent("musicBrainzId", item.musicBrainz("MusicBrainzTrack"))
	putGenres(item)
	putFavorite(item)
	putIfPresent("playCount", item.obj("UserData")?.int("PlayCount"))
}

internal fun JsonObject.toSong(): Song = songPayload().toSubsonic()

internal fun JsonObject.artistPayload() = buildJsonObject {
	val item = this@artistPayload
	put("id", item.id())
	put("name", item.name())
	putIfPresent("coverArt", item.primaryImageId())
	putIfPresent("albumCount", item.int("AlbumCount"))
	putIfPresent("sortName", item.text("SortName"))
	putIfPresent("musicBrainzId", item.musicBrainz("MusicBrainzArtist"))
	putFavorite(item)
}

internal fun JsonObject.toArtist(): Artist = artistPayload().toSubsonic()

internal fun JsonObject.toGenre(): Genre = buildJsonObject {
	val genre = this@toGenre
	put("value", genre.name())
	putIfPresent("albumCount", genre.int("AlbumCount"))
	putIfPresent("songCount", genre.int("SongCount"))
}.toSubsonic()

internal fun JsonObject.toPlaylist(tracks: List<JsonObject>? = null, access: JsonObject? = null): Playlist = buildJsonObject {
	val item = this@toPlaylist
	val created = item.date("DateCreated") ?: UNKNOWN_DATE
	put("id", item.id())
	put("name", item.name())
	put("owner", "")
	put("created", created.toString())
	put("changed", (item.date("DateLastMediaAdded") ?: created).toString())
	put("duration", (item.runtime() ?: tracks?.sumOf { it.runtime() ?: 0 } ?: 0).seconds())
	put("songCount", tracks?.size ?: item.int("SongCount") ?: item.int("ChildCount") ?: 0)
	putIfPresent("comment", item.text("Overview"))
	put("coverArt", item.id())
	access?.flag("OpenAccess")?.let { put("public", it) }
	tracks?.let { put("entry", JsonArray(it.map(JsonObject::songPayload))) }
}.toSubsonic()

internal fun JsonObject.items(): List<JsonObject> = when (val items = field("Items")) {
	is JsonArray -> items.map { it as? JsonObject ?: throw SerializationException("Invalid Jellyfin item") }
	JsonNull -> emptyList()
	else -> throw SerializationException("Jellyfin response is missing Items")
}

internal fun JsonObject.toLyrics(): List<StructuredLyrics> {
	val lines = objects("Lyrics").filter { it.text("Text") != null }
	if (lines.isEmpty()) return emptyList()
	val metadata = obj("Metadata")
	val synced = metadata?.flag("IsSynced") != false && lines.any { it.long("Start") != null }
	val offsetMs = (metadata?.long("Offset") ?: 0L) / TICKS_PER_MILLISECOND
	return listOf(buildJsonObject {
		put("lang", "und")
		put("synced", synced)
		put("displayArtist", metadata?.text("Artist").orEmpty())
		put("displayTitle", metadata?.text("Title").orEmpty())
		put("line", JsonArray(lines.map { line ->
			buildJsonObject {
				put("value", line.text("Text").orEmpty())
				if (synced) line.long("Start")?.let { start ->
					put("start", (start / TICKS_PER_MILLISECOND + offsetMs).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
				}
			}
		}))
	}.toSubsonic())
}

private fun audioMimeType(extension: String): String = when (extension.lowercase()) {
	"mp3", "mp2", "mpeg" -> "audio/mpeg"
	"m4a", "m4b", "mp4", "alac" -> "audio/mp4"
	"ogg", "oga", "opus", "vorbis" -> "audio/ogg"
	"flac" -> "audio/flac"
	"aac" -> "audio/aac"
	"wav" -> "audio/wav"
	"aif", "aiff" -> "audio/aiff"
	"wma", "asf" -> "audio/x-ms-wma"
	"webm" -> "audio/webm"
	else -> "application/octet-stream"
}
