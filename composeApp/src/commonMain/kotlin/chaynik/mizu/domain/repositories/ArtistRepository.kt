package chaynik.mizu.domain.repositories

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import chaynik.mizu.data.database.dao.ArtistDao
import chaynik.mizu.data.database.entities.SyncActionType
import chaynik.mizu.data.database.mappers.toDomainModel
import chaynik.mizu.domain.manager.SyncManager
import chaynik.mizu.domain.models.DomainArtist
import chaynik.mizu.domain.models.DomainArtistListType
import chaynik.mizu.ui.core.UiState
import kotlin.time.Clock

class ArtistRepository(
	private val artistDao: ArtistDao,
	private val syncManager: SyncManager,
	private val dbRepository: DbRepository
) {
	private suspend fun getLocalData(
		listType: DomainArtistListType
	): ImmutableList<DomainArtist> {
		return when (listType) {
			DomainArtistListType.AlphabeticalByName -> artistDao.getArtistsAlphabeticalByName()
			DomainArtistListType.Random -> artistDao.getArtistsRandom()
			DomainArtistListType.Starred -> artistDao.getArtistsStarred()
		}.map { it.toDomainModel() }.toImmutableList()
	}

	private suspend fun refreshLocalData(
		listType: DomainArtistListType
	): ImmutableList<DomainArtist> {
		dbRepository.syncArtists().getOrThrow()
		return getLocalData(listType)
	}

	fun getArtistsFlow(
		fullRefresh: Boolean,
		listType: DomainArtistListType
	): Flow<UiState<ImmutableList<DomainArtist>>> = flow {
		val localData = getLocalData(listType)
		if (fullRefresh) {
			emit(UiState.Loading(data = localData))
			try {
				emit(UiState.Success(data = refreshLocalData(listType)))
			} catch (error: Exception) {
				if (error is CancellationException) throw error
				emit(UiState.Error(error = error, data = localData))
			}
		} else {
			emit(UiState.Success(data = localData))
		}
	}.flowOn(Dispatchers.IO)

	suspend fun isArtistStarred(artist: DomainArtist) = artistDao.isArtistStarred(artist.id)

	suspend fun starArtist(artist: DomainArtist) = syncManager.applyLocalAction(SyncActionType.STAR, artist.id) {
		artistDao.setStarredAt(artist.id, Clock.System.now())
	}

	suspend fun unstarArtist(artist: DomainArtist) = syncManager.applyLocalAction(SyncActionType.UNSTAR, artist.id) {
		artistDao.setStarredAt(artist.id, null)
	}
}
