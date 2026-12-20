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
import kotlin.time.Clock
import kotlin.time.Instant

enum class ServerType {
	SUBSONIC,
	JELLYFIN;

	val supportsRadio: Boolean get() = this == SUBSONIC
	val supportsSharing: Boolean get() = this == SUBSONIC
	val supportsRatings: Boolean get() = this == SUBSONIC
}

class UnsupportedServerFeatureException(server: ServerType, feature: String) :
	UnsupportedOperationException("${server.name.lowercase().replaceFirstChar(Char::uppercaseChar)} does not support $feature")

class PlaylistDeletionDeniedException : IllegalStateException("The server does not allow deletion of this playlist")

interface MusicServerApi : AutoCloseable {
	suspend fun getAlbums(type: AlbumListType, size: Int = 10, offset: Int = 0): List<Album>
	suspend fun getAlbum(id: String): Album
	suspend fun getAudioCatalog(): List<Song>? = null
	suspend fun getAlbumInfo(id: String): AlbumInfo
	suspend fun getArtists(): Artists
	suspend fun getArtistInfo(id: String): ArtistInfo
	suspend fun getGenres(): List<Genre>
	suspend fun searchID3(query: String): SearchResult
	suspend fun getPlaylists(): List<Playlist>
	suspend fun getPlaylist(id: String): Playlist
	suspend fun createPlaylist(name: String, songIds: List<String>): Playlist
	suspend fun updatePlaylist(
		id: String,
		name: String? = null,
		comment: String? = null,
		public: Boolean? = null,
		songIdsToAdd: List<String> = emptyList(),
		songIndicesToRemove: List<Int> = emptyList(),
	)
	suspend fun removePlaylistSong(playlistId: String, songId: String, position: Int) {
		val playlist = getPlaylist(playlistId)
		check(playlist.id == playlistId && playlist.songs.getOrNull(position)?.id == songId) {
			"The playlist changed; refresh it before removing a track"
		}
		updatePlaylist(playlistId, songIndicesToRemove = listOf(position))
	}
	suspend fun deletePlaylist(id: String)
	fun getCoverArtUrl(id: String, size: String? = null, auth: Boolean = true): String
	fun getStreamUrl(id: String, maxBitRate: Int = 0, format: String? = null): String
	suspend fun getLyrics(id: String): List<StructuredLyrics>
	suspend fun star(vararg ids: String)
	suspend fun unstar(vararg ids: String)
	suspend fun setRating(id: String, rating: Int)
	suspend fun scrobble(id: String, time: Instant = Clock.System.now(), submission: Boolean = true)
	suspend fun getShares(): List<Share>
	suspend fun createShare(entries: List<String>, description: String? = null, expiresAt: Instant? = null): Share
	suspend fun deleteShare(id: String)
	suspend fun getInternetRadioStations(): List<InternetRadioStation>
	suspend fun createInternetRadioStation(streamUrl: String, name: String, homepageUrl: String? = null)
}
