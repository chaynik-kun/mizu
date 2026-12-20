package chaynik.mizu.domain.manager

import chaynik.mizu.data.database.dao.SyncActionDao
import chaynik.mizu.data.database.entities.SyncActionEntity
import chaynik.mizu.data.database.entities.SyncActionType
import chaynik.mizu.data.database.entities.ratingValue
import chaynik.mizu.domain.server.MusicServerApi
import chaynik.mizu.domain.server.PlaylistDeletionDeniedException
import chaynik.mizu.domain.server.UnsupportedServerFeatureException
import kotlinx.coroutines.CancellationException

internal suspend fun drainSyncQueue(
	dao: SyncActionDao,
	api: MusicServerApi,
	acknowledgePlaylistDeletion: suspend (SyncActionEntity) -> Unit,
	onPlaylistDeletionDenied: () -> Unit,
): Exception? {
	for (action in dao.getPendingActions()) {
		try {
			when (action.actionType) {
				SyncActionType.STAR -> api.star(action.itemId)
				SyncActionType.UNSTAR -> api.unstar(action.itemId)
				SyncActionType.DELETE_PLAYLIST -> api.deletePlaylist(action.itemId)
				SyncActionType.SCROBBLE -> api.scrobble(action.itemId, submission = true)
				else -> api.setRating(action.itemId, checkNotNull(action.actionType.ratingValue))
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: PlaylistDeletionDeniedException) {
			if (action.actionType != SyncActionType.DELETE_PLAYLIST) return e
			dao.removeAction(action.id)
			onPlaylistDeletionDenied()
			continue
		} catch (_: UnsupportedServerFeatureException) {
			dao.removeAction(action.id)
			continue
		} catch (e: Exception) {
			return e
		}
		if (action.actionType == SyncActionType.DELETE_PLAYLIST) acknowledgePlaylistDeletion(action)
		else dao.removeAction(action.id)
	}
	return null
}
