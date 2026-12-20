package chaynik.mizu.domain.manager

import chaynik.mizu.domain.server.MusicServerApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.info_status_idle
import mizu.composeapp.generated.resources.notice_playlist_delete_denied
import org.jetbrains.compose.resources.StringResource
import chaynik.mizu.data.database.dao.SyncActionDao
import chaynik.mizu.data.database.entities.SyncActionEntity
import chaynik.mizu.data.database.entities.SyncActionType
import chaynik.mizu.domain.repositories.DbRepository
import chaynik.mizu.util.core.Logger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

data class SyncState(
	val isSyncing: Boolean = false,
	val progress: Float = 0f,
	val message: StringResource = Res.string.info_status_idle
)

class SyncManager(
	private val repository: DbRepository,
	private val syncDao: SyncActionDao,
	private val connectivityManager: ConnectivityManager,
	private val sessionManager: SessionManager,
	private val preferenceManager: PreferenceManager,
	private val snackBarManager: SnackBarManager,
) {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private var syncJob: Job? = null
	private val syncMutex = Mutex()

	private val fullSyncThreshold = 1.hours

	val syncState: StateFlow<SyncState>
		field = MutableStateFlow(SyncState())

	internal val hasSyncedLibrary: Boolean get() = preferenceManager.lastFullSyncTime > 0L

	fun startPeriodicSync() {
		if (syncJob?.isActive == true) return
		syncJob = scope.launch {
			combine(sessionManager.sessionIdentity, connectivityManager.isOnline) { session, online ->
				session.takeIf { online && it.namespace.isNotEmpty() }
			}.collectLatest { session ->
				if (session == null) return@collectLatest
				while (isActive) {
					try { runSyncCycle(session) } catch (e: CancellationException) {
						if (!isActive) throw e
					} catch (e: Exception) {
						Logger.e("SyncManager", "Periodic sync failed", e)
					}
					delay(15.minutes)
				}
			}
		}
	}

	fun triggerManualSync() {
		val session = sessionManager.sessionIdentity.value
		if (session.namespace.isEmpty()) return
		scope.launch { runSyncCycle(session, force = true) }
	}

	suspend fun rebuildLibrary(): Result<Unit> {
		val session = sessionManager.sessionIdentity.value
		return runSyncCycle(session, force = true)
	}

	internal fun enqueueAction(actionType: SyncActionType, itemId: String, session: SessionIdentity) {
		if (session.namespace.isEmpty()) return
		scope.launch { applyLocalAction(actionType, itemId, session) {} }
	}

	internal suspend fun applyLocalAction(
		actionType: SyncActionType,
		itemId: String,
		session: SessionIdentity = sessionManager.sessionIdentity.value,
		change: suspend () -> Unit
	) {
		sessionManager.withSession(session) {
			repository.saveLocalAction(SyncActionEntity(actionType = actionType, itemId = itemId), change)
		}
		if (connectivityManager.isOnline.value) scope.launch {
			try {
				sessionManager.withSession(session) { api -> syncMutex.withLock { processQueue(api) } }
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Logger.e("SyncManager", "Could not process the sync queue", e)
			}
		}
	}

	internal suspend fun syncAfterLogin(session: SessionIdentity, onProgress: (Float, StringResource) -> Unit): Result<Unit> =
		runSyncCycle(session, force = true, onProgress = onProgress)

	private suspend fun runSyncCycle(
		session: SessionIdentity,
		force: Boolean = false,
		onProgress: ((Float, StringResource) -> Unit)? = null
	): Result<Unit> =
		sessionManager.withSession(session) { api ->
			syncMutex.withLock {
				if (!force && onProgress == null && (!connectivityManager.isOnline.value || !hasSyncedLibrary)) {
					return@withLock Result.success(Unit)
				}
				processQueue(api)
				val now = Clock.System.now()
				if (!force && hasSyncedLibrary &&
					now - Instant.fromEpochMilliseconds(preferenceManager.lastFullSyncTime) <= fullSyncThreshold
				) {
					return@withLock Result.success(Unit)
				}
				syncState.value = SyncState(isSyncing = true)
				try {
					repository.syncEverything(session) { progress, message ->
						syncState.update { it.copy(progress = progress, message = message) }
						onProgress?.invoke(progress, message)
					}.onSuccess { preferenceManager.lastFullSyncTime = now.toEpochMilliseconds() }
						.onFailure { Logger.e("SyncManager", "Could not refresh library", it) }
				} finally {
					syncState.value = SyncState()
				}
			}
		}

	private suspend fun processQueue(api: MusicServerApi) = repository.withPullLock {
		val deferred = drainSyncQueue(syncDao, api, repository::acknowledgePlaylistDeletion) {
			snackBarManager.notify(Res.string.notice_playlist_delete_denied)
		}
		if (deferred != null) Logger.e("SyncManager", "Action left in queue", deferred)
	}
}
internal fun ratingAction(rating: Int): SyncActionType = when (rating) {
	0 -> SyncActionType.STAR_0
	1 -> SyncActionType.STAR_1
	2 -> SyncActionType.STAR_2
	3 -> SyncActionType.STAR_3
	4 -> SyncActionType.STAR_4
	5 -> SyncActionType.STAR_5
	else -> throw IllegalArgumentException("Rating must be between 0 and 5")
}
