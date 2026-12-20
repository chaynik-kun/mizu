package chaynik.mizu.domain.repositories

import chaynik.mizu.data.database.entities.SyncActionEntity
import chaynik.mizu.data.database.entities.SyncActionType
import chaynik.mizu.data.database.entities.ratingValue
import kotlin.time.Instant

internal class PendingPullActions(actions: List<SyncActionEntity>) {
	private val favorites = mutableMapOf<String, Boolean>()
	private val ratings = mutableMapOf<String, Int>()
	private val deletedPlaylists = mutableSetOf<String>()

	operator fun contains(itemId: String): Boolean = itemId in favorites || itemId in ratings

	fun isPlaylistDeleted(playlistId: String): Boolean = playlistId in deletedPlaylists

	init {
		for (action in actions) {
			val type = action.actionType
			val id = action.itemId
			when (type) {
				SyncActionType.STAR -> favorites[id] = true
				SyncActionType.UNSTAR -> favorites[id] = false
				SyncActionType.DELETE_PLAYLIST -> deletedPlaylists += id
				else -> type.ratingValue?.let { ratings[id] = it }
			}
		}
	}

	suspend fun starredAt(
		itemId: String,
		remote: Instant?,
		local: suspend () -> Instant?
	): Instant? = when (favorites[itemId]) {
		true -> local() ?: remote ?: Instant.fromEpochSeconds(0)
		false -> null
		null -> remote
	}

	fun rating(itemId: String, remote: Int?): Int? = ratings[itemId] ?: remote
}
