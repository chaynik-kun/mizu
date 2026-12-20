package chaynik.mizu.domain.manager

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DownloadJobsTest {
	@Test fun duplicateSchedulesJoinTheSameTransfer() = runTest {
		val jobs = DownloadJobs(backgroundScope, MutableStateFlow(SessionIdentity("account", 1)))
		val ticket = checkNotNull(jobs.ticket())
		val finish = CompletableDeferred<Unit>()
		var starts = 0
		val first = jobs.start(ticket, "song") { starts++; finish.await() }
		val second = jobs.start(ticket, "song") { starts++; finish.await() }
		runCurrent()
		assertSame(first, second)
		assertEquals(1, starts)
		finish.complete(Unit)
		first.join()
	}

	@Test fun deleteWaitsForTransferCleanupBeforeUnblockingSong() = runTest {
		val jobs = DownloadJobs(backgroundScope, MutableStateFlow(SessionIdentity("account", 1)))
		val ticket = checkNotNull(jobs.ticket())
		val finish = CompletableDeferred<Unit>()
		val events = mutableListOf<String>()
		jobs.start(ticket, "song") {
			try {
				awaitCancellation()
			} finally {
				withContext(NonCancellable) { finish.await(); events += "cleanup" }
			}
		}
		runCurrent()
		val deletion = launch { jobs.stop(ticket, setOf("song")) { events += "delete" } }
		runCurrent()
		assertFalse(deletion.isCompleted)
		jobs.start(ticket, "song") { events += "late download" }.join()
		assertTrue(events.isEmpty())
		finish.complete(Unit)
		deletion.join()
		assertEquals(listOf("cleanup", "delete"), events)
	}

	@Test fun clearJoinsLibraryWorkerAndTransferBeforeMutation() = runTest {
		val jobs = DownloadJobs(backgroundScope, MutableStateFlow(SessionIdentity("account", 1)))
		val ticket = checkNotNull(jobs.ticket())
		val events = mutableListOf<String>()
		val release = CompletableDeferred<Unit>()
		jobs.start(ticket, null) {
			try { awaitCancellation() } finally { events += "library stopped" }
		}
		jobs.start(ticket, "song") {
			try { awaitCancellation() } finally {
				withContext(NonCancellable) { release.await(); events += "song stopped" }
			}
		}
		runCurrent()
		val clearing = launch { jobs.stop(ticket) { events += "clear" } }
		runCurrent()
		assertEquals(listOf("library stopped"), events)
		release.complete(Unit)
		clearing.join()
		assertEquals(listOf("library stopped", "song stopped", "clear"), events)
	}

	@Test fun sessionChangeInvalidatesOldTicketsEvenWhenAccountReturns() = runTest {
		val identity = MutableStateFlow(SessionIdentity("account", 1))
		val jobs = DownloadJobs(backgroundScope, identity)
		val previous = checkNotNull(jobs.ticket())
		var visible = true
		val job = jobs.start(previous, "song") { awaitCancellation() }
		runCurrent()
		identity.value = SessionIdentity("", 2)
		jobs.close { visible = false }
		assertTrue(job.isCompleted)
		assertFalse(visible)
		identity.value = SessionIdentity("account", 3)
		jobs.start(previous, "song") { visible = true }.join()
		assertFalse(visible)
		jobs.start(checkNotNull(jobs.ticket()), "song") { visible = true }.join()
		assertTrue(visible)
	}

	@Test fun sameAccountReopensObservationEvenIfLogoutWasConflated() = runTest {
		val identity = MutableStateFlow(SessionIdentity("account", 1))
		val jobs = DownloadJobs(backgroundScope, identity)
		val observed = mutableListOf<SessionIdentity>()
		backgroundScope.launch { jobs.tickets.collect { if (it != null) observed.add(it) } }
		runCurrent()
		identity.value = SessionIdentity("", 2)
		jobs.close { }
		identity.value = SessionIdentity("account", 3)
		runCurrent()
		assertEquals(listOf("account", "account"), observed.map { it.namespace })
		assertFalse(jobs.isCurrent(observed.first()))
		assertTrue(jobs.isCurrent(observed.last()))
	}
}
