package chaynik.mizu.data.database.entities

import androidx.room3.Entity
import androidx.room3.PrimaryKey

enum class SyncActionType {
	STAR, UNSTAR, DELETE_PLAYLIST, SCROBBLE,

	// this is dumb but it works so whatever
	STAR_0, STAR_1, STAR_2, STAR_3, STAR_4, STAR_5
}

internal val SyncActionType.ratingValue: Int?
	get() = when (this) {
		SyncActionType.STAR_0 -> 0
		SyncActionType.STAR_1 -> 1
		SyncActionType.STAR_2 -> 2
		SyncActionType.STAR_3 -> 3
		SyncActionType.STAR_4 -> 4
		SyncActionType.STAR_5 -> 5
		else -> null
	}

@Entity
data class SyncActionEntity(
	@PrimaryKey(autoGenerate = true) val id: Int = 0,
	val actionType: SyncActionType,
	val itemId: String
)
