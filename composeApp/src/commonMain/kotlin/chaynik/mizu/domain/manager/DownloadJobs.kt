package chaynik.mizu.domain.manager

import chaynik.mizu.util.core.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class DownloadJobs(
	private val scope: CoroutineScope,
	private val sessionIdentity: StateFlow<SessionIdentity>
) {
	private val lock = Any()
	private val mutations = Mutex()
	private val active = mutableMapOf<String?, Job>()
	private val excludedFromLibrary = mutableSetOf<String>()
	private var stoppingAll = false
	private var stoppingSongs = emptySet<String>()

	// 同账号重新登录时仍需重建订阅
	val tickets = sessionIdentity.map { it.takeIf { session -> session.namespace.isNotEmpty() } }.distinctUntilChanged()

	fun ticket(): SessionIdentity? = sessionIdentity.value.takeIf { it.namespace.isNotEmpty() }

	private fun matches(ticket: SessionIdentity) = ticket.namespace.isNotEmpty() && sessionIdentity.value == ticket

	fun isCurrent(ticket: SessionIdentity): Boolean = synchronized(lock) { matches(ticket) }

	fun publish(ticket: SessionIdentity?, block: () -> Unit) = synchronized(lock) {
		if (ticket?.let(::matches) ?: sessionIdentity.value.namespace.isEmpty()) block()
	}

	fun start(
		ticket: SessionIdentity,
		songId: String?,
		fromLibrary: Boolean = false,
		block: suspend CoroutineScope.() -> Unit
	): Job {
		val job = synchronized(lock) {
			if (!matches(ticket) || stoppingAll || songId in stoppingSongs ||
				(fromLibrary && songId in excludedFromLibrary)
			) {
				return@synchronized Job().apply { complete() }
			}
			active[songId]?.takeUnless { it.isCompleted }?.let { return@synchronized it }
			if (songId == null) excludedFromLibrary.clear()
			scope.launch(start = CoroutineStart.LAZY, block = block).also { started ->
				active[songId] = started
				started.invokeOnCompletion {
					synchronized(lock) { if (active[songId] === started) active.remove(songId) }
				}
			}
		}
		job.start()
		return job
	}

	suspend fun stop(ticket: SessionIdentity, songIds: Set<String>? = null, after: suspend () -> Unit) {
		mutations.withLock {
			val jobs = synchronized(lock) {
				if (!matches(ticket)) return@synchronized null
				if (songIds == null) {
					stoppingAll = true
					active.values.toList()
				} else {
					stoppingSongs = songIds
					if (active[null]?.isCompleted == false) excludedFromLibrary.addAll(songIds)
					songIds.mapNotNull(active::get)
				}
			} ?: return
			try {
				withContext(NonCancellable) {
					jobs.cancelAndJoinAll()
					after()
				}
			} finally {
				synchronized(lock) {
					stoppingAll = false
					stoppingSongs = emptySet()
				}
			}
		}
	}

	suspend fun close(clearVisible: () -> Unit) {
		val jobs = synchronized(lock) {
			clearVisible()
			active.values.toList()
		}
		jobs.forEach { it.cancel() }
		mutations.withLock { jobs.joinAll() }
	}

	private suspend fun List<Job>.cancelAndJoinAll() {
		forEach { it.cancel() }
		joinAll()
	}
}
