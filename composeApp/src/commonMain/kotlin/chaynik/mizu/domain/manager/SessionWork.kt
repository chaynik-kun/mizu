package chaynik.mizu.domain.manager

import chaynik.mizu.util.core.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext

data class SessionIdentity(val namespace: String = "", val generation: Long = 0L)

internal class SessionWork {
	private val lock = Any()
	private val activeJobs = mutableSetOf<Job>()
	private val activeIdentity = MutableStateFlow(SessionIdentity())
	val identity = activeIdentity.asStateFlow()

	fun open(account: String) {
		require(account.isNotBlank())
		synchronized(lock) {
			check(activeIdentity.value.namespace.isEmpty() && activeJobs.isEmpty())
			activeIdentity.value = SessionIdentity(account, activeIdentity.value.generation + 1)
		}
	}

	suspend fun <T> run(
		expectedIdentity: SessionIdentity? = null,
		block: suspend (String) -> T
	): T = coroutineScope {
		val job = synchronized(lock) {
			val session = activeIdentity.value
			val account = session.namespace
			if (account.isEmpty() || (expectedIdentity != null && session != expectedIdentity)) {
				throw CancellationException("The server session ended")
			}
			async(start = CoroutineStart.LAZY) { block(account) }.also { activeJobs.add(it) }
		}
		try {
			job.await()
		} finally {
			withContext(NonCancellable) { job.join() }
			synchronized(lock) { activeJobs.remove(job) }
		}
	}

	suspend fun closeAndJoin() {
		val jobs = synchronized(lock) {
			activeIdentity.value = SessionIdentity("", activeIdentity.value.generation + 1)
			activeJobs.toList()
		}
		jobs.forEach { it.cancel() }
		jobs.joinAll()
		synchronized(lock) { activeJobs.removeAll(jobs.toSet()) }
	}
}
