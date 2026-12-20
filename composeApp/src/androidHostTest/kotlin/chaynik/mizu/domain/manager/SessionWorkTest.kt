package chaynik.mizu.domain.manager

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SessionWorkTest {
    @Test fun transitionWaitsForCancelledWorkAndRejectsNewWork() = runTest {
        val work = SessionWork()
        work.open("account-a")
        val cleanupStarted = CompletableDeferred<Unit>()
        val cleanupAllowed = CompletableDeferred<Unit>()
        var closed = false
        val task = launch {
            work.run {
                try { awaitCancellation() }
                finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        cleanupStarted.complete(Unit)
                        cleanupAllowed.await()
                        closed = true
                    }
                }
            }
        }
        runCurrent()
        val transition = async { work.closeAndJoin() }
        cleanupStarted.await()
        assertFalse(transition.isCompleted)
        assertTrue(runCatching { work.run { error("must not start") } }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        cleanupAllowed.complete(Unit)
        transition.await()
        task.join()
        assertTrue(closed)
        work.open("account-b")
        assertEquals("account-b", work.run { it })
    }

    @Test fun immediateReloginToSameAccountRestartsObservers() = runTest {
        val work = SessionWork()
        work.open("a")
        val activeSessions = mutableListOf<SessionIdentity>()
        backgroundScope.launch {
            work.identity.collect { if (it.namespace.isNotEmpty()) activeSessions.add(it) }
        }
        runCurrent()
        work.closeAndJoin()
        work.open("a")
        runCurrent()

        assertEquals(listOf("a", "a"), activeSessions.map { it.namespace })
        assertTrue(activeSessions[0].generation < activeSessions[1].generation)
    }

    @Test fun workQueuedBeforeLogoutCannotEnterANewLoginToTheSameAccount() = runTest {
        val work = SessionWork()
        work.open("a")
        val old = work.identity.value
        work.closeAndJoin()
        work.open("a")

        assertFailsWith<kotlinx.coroutines.CancellationException> {
            work.run(expectedIdentity = old) { error("Ran under a different login") }
        }
        assertEquals("a", work.run(expectedIdentity = work.identity.value) { it })
    }

    @Test fun nestedWorkDoesNotDeadlockTransitionCaller() = runTest {
        val work = SessionWork()
        work.open("a")
        work.run { assertEquals("a", work.run { it }) }
        work.closeAndJoin()
    }
}