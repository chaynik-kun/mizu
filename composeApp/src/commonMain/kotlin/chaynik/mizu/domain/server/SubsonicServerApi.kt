package chaynik.mizu.domain.server

import dev.zt64.subsonic.api.model.AlbumListType
import dev.zt64.subsonic.client.SubsonicClient
import kotlin.time.Instant

class SubsonicServerApi(private val client: SubsonicClient) : MusicServerApi {
	override suspend fun getAlbums(type: AlbumListType, size: Int, offset: Int) = client.getAlbums(type, size, offset)
	override suspend fun getAlbum(id: String) = client.getAlbum(id)
	override suspend fun getAlbumInfo(id: String) = client.getAlbumInfo(id)
	override suspend fun getArtists() = client.getArtists()
	override suspend fun getArtistInfo(id: String) = client.getArtistInfo(id)
	override suspend fun getGenres() = client.getGenres()
	override suspend fun searchID3(query: String) = client.searchID3(query)
	override suspend fun getPlaylists() = client.getPlaylists()
	override suspend fun getPlaylist(id: String) = client.getPlaylist(id)
	override suspend fun createPlaylist(name: String, songIds: List<String>) = client.createPlaylist(name, songIds)
	override suspend fun updatePlaylist(
		id: String,
		name: String?,
		comment: String?,
		public: Boolean?,
		songIdsToAdd: List<String>,
		songIndicesToRemove: List<Int>,
	) = client.updatePlaylist(id, name, comment, public, songIdsToAdd, songIndicesToRemove)

	override suspend fun deletePlaylist(id: String) = client.deletePlaylist(id)
	override fun getCoverArtUrl(id: String, size: String?, auth: Boolean) = client.getCoverArtUrl(id, size, auth)
	override fun getStreamUrl(id: String, maxBitRate: Int, format: String?) = client.getStreamUrl(id, maxBitRate, format)
	override suspend fun getLyrics(id: String) = client.getLyrics(id)
	override suspend fun star(vararg ids: String) = client.star(*ids)
	override suspend fun unstar(vararg ids: String) = client.unstar(*ids)
	override suspend fun setRating(id: String, rating: Int) = client.setRating(id, rating)
	override suspend fun scrobble(id: String, time: Instant, submission: Boolean) = client.scrobble(id, time, submission)
	override suspend fun getShares() = client.getShares()
	override suspend fun createShare(entries: List<String>, description: String?, expiresAt: Instant?) =
		client.createShare(entries, description, expiresAt)
	override suspend fun deleteShare(id: String) = client.deleteShare(id)
	override suspend fun getInternetRadioStations() = client.getInternetRadioStations()
	override suspend fun createInternetRadioStation(streamUrl: String, name: String, homepageUrl: String?) =
		client.createInternetRadioStation(streamUrl, name, homepageUrl)

	override fun close() = client.close()
}
