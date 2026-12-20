package chaynik.mizu.domain.repositories

import chaynik.mizu.data.database.dao.PlaylistDao
import chaynik.mizu.data.database.entities.PlaylistEntity
import chaynik.mizu.data.database.entities.PlaylistSongCrossRef
import chaynik.mizu.data.database.entities.SongEntity

internal data class PlaylistSnapshot(val playlist: PlaylistEntity, val songs: List<SongEntity>)

internal suspend fun PlaylistDao.persistPlaylistSnapshots(
	snapshots: List<PlaylistSnapshot>,
	pending: PendingPullActions,
	writeSongs: suspend (List<SongEntity>) -> Unit,
) {
	val visibleIds = mutableSetOf<String>()
	for (snapshot in snapshots) {
		if (persistPlaylistSnapshot(snapshot, pending, writeSongs)) visibleIds += snapshot.playlist.playlistId
	}
	deleteObsoletePlaylists(visibleIds)
}

internal suspend fun PlaylistDao.persistPlaylistSnapshot(
	snapshot: PlaylistSnapshot,
	pending: PendingPullActions,
	writeSongs: suspend (List<SongEntity>) -> Unit,
): Boolean {
	val id = snapshot.playlist.playlistId
	if (pending.isPlaylistDeleted(id)) {
		deletePlaylist(id)
		return false
	}
	insertPlaylist(snapshot.playlist)
	writeSongs(snapshot.songs)
	replacePlaylistSongs(id, snapshot.songs.mapIndexed { position, song ->
		PlaylistSongCrossRef(playlistId = id, songId = song.songId, position = position)
	})
	return true
}
