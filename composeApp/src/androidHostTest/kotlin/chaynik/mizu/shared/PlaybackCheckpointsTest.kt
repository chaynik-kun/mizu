package chaynik.mizu.shared

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackCheckpointsTest {
	private data class Snapshot(val track: String, val position: Long, val paused: Boolean = false)

	@Test
	fun continuousPositionTicksStillSaveLatestPositionPeriodically() = runTest {
		val state = MutableStateFlow(Snapshot("song", 0))
		val saved = mutableListOf<Snapshot>()
		backgroundScope.launch { checkpointPlaybackState(state, { it.track to it.paused }, saved::add) }
		runCurrent()
		repeat(11) { tick ->
			advanceTimeBy(180)
			state.value = state.value.copy(position = (tick + 1) * 180L)
			runCurrent()
		}
		assertEquals(1, saved.size)
		advanceTimeBy(21)
		assertEquals(listOf(0L, 1_980L), saved.map { it.position })
	}

	@Test
	fun pauseAndTrackChangesSaveWithoutWaitingForTheTimer() = runTest {
		val state = MutableStateFlow(Snapshot("first", 0))
		val saved = mutableListOf<Snapshot>()
		backgroundScope.launch { checkpointPlaybackState(state, { it.track to it.paused }, saved::add) }
		runCurrent()
		val paused = Snapshot("first", 432, paused = true)
		state.value = paused
		runCurrent()
		val next = Snapshot("next", 0, paused = true)
		state.value = next
		runCurrent()
		assertEquals(listOf(Snapshot("first", 0), paused, next), saved)
	}

	@Test
	fun slowCheckpointCannotFinishAfterMoreRecentPauseSave() = runTest {
		val state = MutableStateFlow(Snapshot("song", 0))
		val saved = mutableListOf<Snapshot>()
		backgroundScope.launch {
			checkpointPlaybackState(state, { it.track to it.paused }) {
				if (it.position == 1_800L) delay(600)
				saved += it
			}
		}
		runCurrent()
		advanceTimeBy(1_800)
		state.value = state.value.copy(position = 1_800L)
		advanceTimeBy(300)
		val paused = Snapshot("song", 2_100L, paused = true)
		state.value = paused
		runCurrent()
		assertEquals(listOf(Snapshot("song", 0)), saved)
		advanceTimeBy(501)
		assertEquals(listOf(Snapshot("song", 0), Snapshot("song", 1_800L), paused), saved)
	}
}
