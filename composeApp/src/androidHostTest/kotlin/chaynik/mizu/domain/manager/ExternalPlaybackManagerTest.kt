package chaynik.mizu.domain.manager

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.*
import chaynik.mizu.domain.models.*

class ExternalPlaybackManagerTest {
	private val track = RemoteTrack("1", "Song", "Artist", "Album", null, 100_000, "audio/flac")
	private val second = track.copy(id = "2", title = "Next")

	@Test fun localToDlnaUsesDlnaProfile() = runTest {
		val resolver = FakeResolver(); val dlna = FakeBackend(BackendKind.DLNA)
		val manager = manager(dlna, FakeBridge(7_000), resolver)
		manager.connect(PlaybackTarget.Dlna("d", "Receiver"))
		assertIs<PlaybackTarget.Dlna>(resolver.targets.single())
		assertEquals("audio/mpeg", dlna.loaded?.mimeType)
		assertEquals(7_000, dlna.loadedPosition)
	}

	@Test fun initialHandoffPausesLocalWhileItIsStillTheActiveTarget() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA)
		val bridge = FakeBridge(12_000)
		val manager = manager(dlna, bridge)
		val target = PlaybackTarget.Dlna("d", "Receiver")
		var targetAtPause: PlaybackTarget? = null
		bridge.onPause = {
			targetAtPause = manager.state.value.activeTarget
			assertTrue(dlna.calls.isEmpty())
		}
		manager.connect(target)
		assertIs<PlaybackTarget.Local>(targetAtPause)
		assertEquals(target, manager.state.value.activeTarget)
	}

	@Test fun snapshotExceptionLeavesLocalOutputAndPublishesRecoverableError() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA)
		val bridge = FakeBridge(0).apply { snapshotError = IllegalStateException("Unavailable snapshot") }
		val manager = manager(dlna, bridge)
		val target = PlaybackTarget.Dlna("d", "Receiver")
		manager.connect(target)
		assertIs<PlaybackTarget.Local>(manager.state.value.activeTarget)
		assertNotNull(manager.state.value.errorMessage)
		assertTrue(dlna.calls.isEmpty())
		bridge.snapshotError = null
		manager.connect(target)
		assertEquals(target, manager.state.value.activeTarget)
		assertNull(manager.state.value.errorMessage)
	}

	@Test fun reselectingSameRendererIdDoesNotRestartPlayback() = runTest {
		val target = PlaybackTarget.Dlna("d", "Receiver")
		val dlna = FakeBackend(BackendKind.DLNA)
		val manager = manager(dlna, FakeBridge(0))
		manager.connect(target)
		dlna.calls.clear()
		manager.connect(target.copy(name = "Updated name"))
		assertTrue(dlna.calls.isEmpty())
		assertEquals(target, manager.state.value.activeTarget)
		assertTrue(manager.state.value.isPlaying)
	}

	@Test fun unknownDlnaUsesMp3ButFlacCapabilityKeepsOriginal() {
		assertEquals("mp3", selectRemoteStreamProfile(BackendKind.DLNA, "audio/flac", RemotePlaybackCapabilities()).format)
		assertFalse(selectRemoteStreamProfile(BackendKind.DLNA, "audio/flac", RemotePlaybackCapabilities(setOf("audio/flac"))).transcoded)
	}

	@Test fun queueSnapshotRepairsWrongIndexAndMissingCurrentItem() {
		assertEquals(1, LocalPlaybackSnapshot(second, listOf(track, second), 0, 0, true).normalized().index)
		val missing = LocalPlaybackSnapshot(second, listOf(track), 9, 0, true).normalized()
		assertEquals(second.id, missing.queue[missing.index].id)
	}

	@Test fun dlnaToLocalRestoresRemotePositionAndPausedState() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA); val bridge = FakeBridge(12_000)
		val manager = manager(dlna, bridge)
		manager.connect(PlaybackTarget.Dlna("d", "Receiver"))
		dlna.mutableStatus.value = BackendPlaybackStatus(true, RemotePlaybackState.PAUSED, 55_000, currentItemId = "1", queueIndex = 0)
		manager.disconnect(); assertEquals(55_000, bridge.restored); assertFalse(bridge.restoredSnapshot!!.wasPlaying)
	}

	@Test fun rendererSwitchStopsOldTargetBeforeConnectingAndKeepsRemotePosition() = runTest {
		val old = PlaybackTarget.Dlna("old", "Old")
		val new = PlaybackTarget.Dlna("new", "New")
		val dlna = FakeBackend(BackendKind.DLNA)
		val bridge = FakeBridge(10_000, listOf(track, second))
		val manager = manager(dlna, bridge)
		manager.connect(old)
		dlna.mutableStatus.value = BackendPlaybackStatus(true, RemotePlaybackState.PAUSED, 55_000, currentItemId = second.id, queueIndex = 1)
		dlna.calls.clear()
		manager.connect(new)
		assertEquals(listOf("stop" to old, "disconnect" to old, "connect" to new, "load" to new), dlna.calls.toList())
		assertEquals(new, manager.state.value.activeTarget)
		assertEquals(second, dlna.loaded?.track)
		assertEquals(55_000, dlna.loadedPosition)
		assertFalse(manager.state.value.isPlaying)
		assertNull(bridge.restored)
	}

	@Test fun failedStopNeverStartsNewRendererAndCanBeRetried() = runTest {
		val old = PlaybackTarget.Dlna("old", "Old")
		val new = PlaybackTarget.Dlna("new", "New")
		val dlna = FakeBackend(BackendKind.DLNA)
		val manager = manager(dlna, FakeBridge(10_000))
		manager.connect(old)
		dlna.calls.clear()
		dlna.failStop = true
		manager.connect(new)
		assertEquals(listOf("stop" to old), dlna.calls.toList())
		assertEquals(old, manager.state.value.activeTarget)
		assertTrue(manager.state.value.isPlaying)
		assertNotNull(manager.state.value.errorMessage)
		dlna.mutableStatus.value = dlna.mutableStatus.value.copy(positionMs = 43_000)
		manager.awaitState { it.remotePositionMs == 43_000L }
		assertNotNull(manager.state.value.errorMessage)
		assertFalse(manager.runLocalPlayback { fail("still casting") })
		dlna.failStop = false
		manager.connect(new)
		assertEquals(new, manager.state.value.activeTarget)
		assertNull(manager.state.value.errorMessage)
	}

	@Test fun failedNewRendererAfterOldStoppedRestoresLocalSnapshot() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA)
		val bridge = FakeBridge(10_000, listOf(track, second))
		val manager = manager(dlna, bridge)
		manager.connect(PlaybackTarget.Dlna("old", "Old"))
		dlna.mutableStatus.value = BackendPlaybackStatus(true, RemotePlaybackState.PAUSED, 55_000, currentItemId = second.id, queueIndex = 1)
		dlna.failConnect = true
		manager.connect(PlaybackTarget.Dlna("new", "New"))
		assertIs<PlaybackTarget.Local>(manager.state.value.activeTarget)
		assertEquals(TargetConnectionState.ERROR, manager.state.value.connectionState)
		assertNull(manager.state.value.currentItemId)
		assertEquals(55_000, bridge.restored)
		val restored = assertNotNull(bridge.restoredSnapshot)
		assertEquals(second, restored.currentTrack)
		assertEquals(1, restored.index)
		assertFalse(restored.wasPlaying)
	}

	@Test fun sessionChangeForgetsRemoteQueueEvenWhenStopFails() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA)
		val bridge = FakeBridge(12_000)
		val manager = manager(dlna, bridge)
		manager.connect(PlaybackTarget.Dlna("d", "Receiver"))
		dlna.failStop = true
		manager.stopForSessionChange()
		assertEquals(1, dlna.stops)
		assertFalse(dlna.status.value.connected)
		assertIs<PlaybackTarget.Local>(manager.state.value.activeTarget)
		assertNull(manager.state.value.currentItemId)
		assertNull(bridge.restored)
		manager.disconnect()
		assertNull(bridge.restored)
	}

	@Test fun sessionChangeStopsRendererAfterAnInFlightHandoff() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA)
		val resolver = FakeResolver().apply { proceed = CompletableDeferred() }
		val manager = manager(dlna, FakeBridge(12_000), resolver)
		val connect = launch(start = CoroutineStart.UNDISPATCHED) {
			manager.connect(PlaybackTarget.Dlna("d", "Receiver"))
		}
		val stop = launch(start = CoroutineStart.UNDISPATCHED) { manager.stopForSessionChange() }
		resolver.proceed?.complete(Unit)
		connect.join()
		stop.join()
		assertEquals(1, dlna.stops)
		assertFalse(dlna.status.value.connected)
		assertIs<PlaybackTarget.Local>(manager.state.value.activeTarget)
	}

	@Test fun localPlaybackWaitsForInFlightHandoffAndDoesNotWriteDuringCast() = runTest {
		val resolver = FakeResolver().apply { proceed = CompletableDeferred() }
		val manager = manager(FakeBackend(BackendKind.DLNA), FakeBridge(0), resolver)
		var writes = 0
		assertTrue(manager.runLocalPlayback { writes++ })
		val connect = launch(start = CoroutineStart.UNDISPATCHED) {
			manager.connect(PlaybackTarget.Dlna("d", "Receiver"))
		}
		val write = async(start = CoroutineStart.UNDISPATCHED) { manager.runLocalPlayback { writes++ } }
		assertFalse(write.isCompleted)
		resolver.proceed?.complete(Unit)
		connect.join()
		assertFalse(write.await())
		assertEquals(1, writes)
		manager.disconnect()
		assertTrue(manager.runLocalPlayback { writes++ })
		assertEquals(2, writes)
	}

	@Test fun failedDlnaConnectionReturnsControlledErrorAndKeepsLocal() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA).apply { failConnect = true }
		val bridge = FakeBridge(12_000)
		val manager = manager(dlna, bridge)
		manager.connect(PlaybackTarget.Dlna("d", "Receiver"))
		assertIs<PlaybackTarget.Local>(manager.state.value.activeTarget)
		assertEquals(TargetConnectionState.ERROR, manager.state.value.connectionState)
		assertEquals(12_000, bridge.restored)
	}

	@Test fun externalDlnaStatusUpdatesManagerTrackAndPlayback() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA); val manager = manager(dlna, FakeBridge(0, listOf(track, second)))
		manager.connect(PlaybackTarget.Dlna("d", "Receiver")); dlna.mutableStatus.value = BackendPlaybackStatus(true, RemotePlaybackState.PAUSED, 20_000, currentItemId = "2", queueIndex = 1)
		manager.awaitState { it.currentItemId == "2" }; assertFalse(manager.state.value.isPlaying)
		dlna.mutableStatus.value = dlna.mutableStatus.value.copy(state = RemotePlaybackState.PLAYING); manager.awaitState { it.isPlaying }
		dlna.mutableStatus.value = BackendPlaybackStatus(); manager.awaitState { it.connectionState == TargetConnectionState.DISCONNECTED }
	}

	@Test fun dlnaCompletionGuardAdvancesExactlyOnceAndNeverAfterManualStop() {
		val guard = DlnaQueueAdvanceGuard(); guard.onLoadReady()
		assertTrue(guard.onState(DlnaTransportState.STOPPED, true)); assertFalse(guard.onState(DlnaTransportState.STOPPED, true))
		val stopped = DlnaQueueAdvanceGuard(); stopped.onLoadReady(); stopped.onManualStop(); assertFalse(stopped.onState(DlnaTransportState.STOPPED, true))
	}

	@Test fun failedPauseKeepsConfirmedPlaybackAndSuccessfulRetryClearsCommandError() = runTest {
		val target = PlaybackTarget.Dlna("d", "Receiver")
		val dlna = FakeBackend(BackendKind.DLNA)
		val manager = manager(dlna, FakeBridge(12_000))
		manager.connect(target)
		dlna.pauseError = IllegalStateException("Pause rejected")
		manager.pause()
		assertEquals(target, manager.state.value.activeTarget)
		assertEquals(TargetConnectionState.CONNECTED, manager.state.value.connectionState)
		assertTrue(manager.state.value.isPlaying)
		assertNotNull(manager.state.value.errorMessage)
		dlna.mutableStatus.value = dlna.status.value.copy(positionMs = 15_000)
		manager.awaitState { it.remotePositionMs == 15_000L }
		assertNotNull(manager.state.value.errorMessage)

		dlna.pauseError = null
		dlna.publishPauseStatus = false
		manager.pause()
		assertNull(manager.state.value.errorMessage)
		assertTrue(manager.state.value.isPlaying)
		dlna.mutableStatus.value = dlna.status.value.copy(state = RemotePlaybackState.PAUSED)
		manager.awaitState { !it.isPlaying }
	}

	@Test fun commandSuccessDoesNotHideBackendConnectionError() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA)
		val manager = manager(dlna, FakeBridge(12_000))
		manager.connect(PlaybackTarget.Dlna("d", "Receiver"))
		dlna.pauseError = IllegalStateException("Pause rejected")
		manager.pause()
		dlna.mutableStatus.value = dlna.status.value.copy(connected = false, state = RemotePlaybackState.ERROR, error = "Device disconnected")
		manager.seekTo(20_000)
		assertEquals(TargetConnectionState.ERROR, manager.state.value.connectionState)
		assertEquals("Device disconnected", manager.state.value.errorMessage)
	}

	@Test fun cancelledCommandPropagatesWithoutCreatingAnError() = runTest {
		val dlna = FakeBackend(BackendKind.DLNA)
		val manager = manager(dlna, FakeBridge(12_000))
		manager.connect(PlaybackTarget.Dlna("d", "Receiver"))
		val cancellation = CancellationException("cancelled pause")
		dlna.pauseError = cancellation
		assertSame(cancellation, assertFailsWith<CancellationException> { manager.pause() })
		assertTrue(manager.state.value.isPlaying)
		assertNull(manager.state.value.errorMessage)
	}

	@Test fun sensitiveStreamUrlIsRedactedAndLoopbackRejected() {
		val value = sanitizeRemoteUrlForLog("https://s/stream?p=pw&t=secret&s=salt&token=abc&apiKey=k&key=x")
		listOf("pw", "secret", "salt", "abc", "=k", "=x").forEach { assertFalse(it in value) }
		assertFails { validateRemoteUri("http://127.0.0.1:4533/stream") }
	}

	private fun manager(d: FakeBackend, bridge: FakeBridge, resolver: FakeResolver = FakeResolver()) =
		DefaultExternalPlaybackManager(d, resolver).apply { attachLocalBridge(bridge) }
	private suspend fun ExternalPlaybackManager.awaitState(predicate: (PlaybackTargetState) -> Boolean) =
		withContext(Dispatchers.Default) { withTimeout(2_000) { state.first(predicate) } }

	private inner class FakeBridge(private val position: Long, private val tracks: List<RemoteTrack> = listOf(track)) : LocalPlaybackBridge {
		var restored: Long? = null; var restoredSnapshot: LocalPlaybackSnapshot? = null
		var onPause: () -> Unit = {}
		var snapshotError: Exception? = null
		override fun snapshot(): LocalPlaybackSnapshot {
			snapshotError?.let { throw it }
			return LocalPlaybackSnapshot(tracks.first(), tracks, 0, position, true)
		}
		override suspend fun pauseLocal() = onPause()
		override suspend fun restoreLocal(snapshot: LocalPlaybackSnapshot, positionMs: Long) { restored = positionMs; restoredSnapshot = snapshot }
	}
	private class FakeResolver : RemoteStreamResolver {
		val targets = mutableListOf<PlaybackTarget>()
		var proceed: CompletableDeferred<Unit>? = null
		override suspend fun resolve(track: RemoteTrack, target: PlaybackTarget, capabilities: RemotePlaybackCapabilities): RemotePlaybackItem {
			proceed?.await()
			targets += target; val dlna = target is PlaybackTarget.Dlna
			return RemotePlaybackItem(track, "https://server/stream?id=${track.id}", if (dlna) "audio/mpeg" else track.sourceMimeType, dlna)
		}
	}
	private class FakeBackend(override val kind: BackendKind) : RemotePlaybackBackend {
		override val targets = MutableStateFlow<List<PlaybackTarget>>(emptyList()); val mutableStatus = MutableStateFlow(BackendPlaybackStatus()); override val status = mutableStatus
		var loaded: RemotePlaybackItem? = null; var loadedPosition = -1L; var failConnect = false; var stops = 0
		var failStop = false
		var pauseError: Exception? = null
		var publishPauseStatus = true
		val calls = mutableListOf<Pair<String, PlaybackTarget?>>()
		private var selected: PlaybackTarget? = null
		override fun setDiscoveryActive(active: Boolean) = Unit
		override suspend fun connect(target: PlaybackTarget) {
			calls += "connect" to target
			if (failConnect) error("connect")
			selected = target
			mutableStatus.value = BackendPlaybackStatus(true)
		}
		override suspend fun disconnect() {
			calls += "disconnect" to selected
			selected = null
			mutableStatus.value = BackendPlaybackStatus()
		}
		override suspend fun play() { mutableStatus.value = mutableStatus.value.copy(state = RemotePlaybackState.PLAYING) }
		override suspend fun pause() {
			pauseError?.let { throw it }
			if (publishPauseStatus) mutableStatus.value = mutableStatus.value.copy(state = RemotePlaybackState.PAUSED)
		}
		override suspend fun stop() { calls += "stop" to selected; stops++; check(!failStop) }
		override suspend fun seekTo(positionMs: Long) = Unit; override suspend fun next() = Unit; override suspend fun previous() = Unit
		override suspend fun load(item: RemotePlaybackItem, queue: List<RemotePlaybackItem>, startIndex: Int, positionMs: Long) {
			calls += "load" to selected
			loaded = item
			loadedPosition = positionMs
			mutableStatus.value = BackendPlaybackStatus(true, RemotePlaybackState.PLAYING, positionMs, currentItemId = item.track.id, queueIndex = startIndex)
		}
	}
}
