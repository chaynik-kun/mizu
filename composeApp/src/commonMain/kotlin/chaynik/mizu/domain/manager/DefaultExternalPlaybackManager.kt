package chaynik.mizu.domain.manager

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import chaynik.mizu.domain.models.*

class DefaultExternalPlaybackManager(
	private val dlna: RemotePlaybackBackend,
	private val resolver: RemoteStreamResolver
) : ExternalPlaybackManager {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
	private val operations = Mutex()
	private val mutableState = MutableStateFlow(PlaybackTargetState())
	override val state: StateFlow<PlaybackTargetState> = mutableState
	private var backend: RemotePlaybackBackend? = null
	private var bridge: LocalPlaybackBridge? = null
	private var handoffSnapshot: LocalPlaybackSnapshot? = null
	private var operationError: String? = null

	init {
		scope.launch { dlna.targets.collect { targets -> mutableState.update { it.copy(availableTargets = targets) } } }
		scope.launch {
			dlna.status.collect { operations.withLock { if (dlna == backend) applyStatus(dlna.status.value) } }
		}
	}

	fun attachLocalBridge(bridge: LocalPlaybackBridge) { this.bridge = bridge }
	override fun setDiscoveryActive(active: Boolean) { dlna.setDiscoveryActive(active) }

	override suspend fun connect(target: PlaybackTarget) = operations.withLock {
		when (target) {
			PlaybackTarget.Local -> transferToLocal()
			is PlaybackTarget.Dlna -> connectLocked(target)
		}
	}

	private suspend fun connectLocked(target: PlaybackTarget.Dlna) {
		val previousBackend = backend
		val activeRenderer = mutableState.value.activeTarget as? PlaybackTarget.Dlna
		if (previousBackend != null && activeRenderer?.id == target.id) return

		val localBridge = bridge
		val baseSnapshot = try {
			(handoffSnapshot ?: localBridge?.snapshot())?.normalized() ?: return fail("Nothing is playing")
		} catch (error: CancellationException) {
			throw error
		} catch (error: Exception) {
			return fail(userMessage(error))
		}
		val resolvedQueue = try {
			val capabilities = dlna.capabilities(target)
			baseSnapshot.queue.map { resolver.resolve(it, target, capabilities) }
		} catch (error: CancellationException) {
			throw error
		} catch (error: Exception) {
			return fail(userMessage(error))
		}
		val snapshot = baseSnapshot.withRemoteStatus(previousBackend?.status?.value)
		if (previousBackend != null) {
			try {
				previousBackend.stop()
			} catch (error: CancellationException) {
				throw error
			} catch (_: Exception) {
				return fail("Cannot stop the current device")
			}
		}
		var connecting = false
		var restoreLocal = previousBackend != null
		try {
			if (previousBackend != null) {
				previousBackend.disconnect()
			} else if (localBridge != null) {
				restoreLocal = true
				localBridge.pauseLocal()
			}
			operationError = null
			mutableState.update { it.copy(activeTarget = target, connectionState = TargetConnectionState.CONNECTING, errorMessage = null) }
			connecting = true
			dlna.connect(target)
			dlna.load(resolvedQueue[snapshot.index], resolvedQueue, snapshot.index, snapshot.positionMs)
			if (snapshot.wasPlaying) dlna.play() else dlna.pause()
			backend = dlna
			handoffSnapshot = snapshot
			applyStatus(dlna.status.value)
		} catch (error: Exception) {
			val message = if (error is CancellationException) null else userMessage(error)
			withContext(NonCancellable) {
				try {
					if (connecting) stopAndDisconnect(dlna) else bestEffort { previousBackend?.disconnect() }
				} finally {
					resetToLocal(message)
					if (restoreLocal) bestEffort { localBridge?.restoreLocal(snapshot, snapshot.positionMs) }
				}
			}
			if (error is CancellationException) throw error
		}
	}

	override suspend fun disconnect() = operations.withLock { transferToLocal() }
	private suspend fun transferToLocal() {
		val selected = backend
		val snapshot = handoffSnapshot?.withRemoteStatus(selected?.status?.value)
		try {
			if (selected != null) stopAndDisconnect(selected)
		} finally {
			resetToLocal()
		}
		if (snapshot != null) bridge?.restoreLocal(snapshot, snapshot.positionMs)
	}

	private fun LocalPlaybackSnapshot.withRemoteStatus(status: BackendPlaybackStatus?) = if (status == null) this else copy(
		currentTrack = queue.getOrNull(status.queueIndex ?: -1)?.takeIf { it.id == status.currentItemId }
			?: queue.firstOrNull { it.id == status.currentItemId } ?: currentTrack,
		index = status.queueIndex ?: index,
		positionMs = status.positionMs,
		wasPlaying = status.playing
	).normalized()

	override suspend fun play() = command { play() }
	override suspend fun pause() = command { pause() }
	override suspend fun seekTo(positionMs: Long) = command { seekTo(positionMs) }
	override suspend fun next() = command { next() }
	override suspend fun previous() = command { previous() }
	override suspend fun playItem(item: RemotePlaybackItem, queue: List<RemotePlaybackItem>, startIndex: Int, positionMs: Long) =
		command { load(item, queue, startIndex, positionMs) }

	override suspend fun runLocalPlayback(action: suspend () -> Unit): Boolean = operations.withLock {
		if (backend != null || mutableState.value.activeTarget !is PlaybackTarget.Local) return@withLock false
		action()
		true
	}

	private suspend fun command(action: suspend RemotePlaybackBackend.() -> Unit) {
		operations.withLock {
			val selected = backend ?: return@withLock
			try {
				action(selected)
			} catch (error: CancellationException) {
				throw error
			} catch (error: Exception) {
				return@withLock fail(userMessage(error, fallback = "Cannot control the current device"))
			}
			operationError = null
			applyStatus(selected.status.value)
		}
	}

	override suspend fun stopForSessionChange() = operations.withLock {
		val selected = backend
		resetToLocal()
		if (selected != null) withContext(NonCancellable) { stopAndDisconnect(selected) }
	}

	private suspend fun stopAndDisconnect(selected: RemotePlaybackBackend) {
		// 渲染器离线不能阻止旧队列清理
		try {
			bestEffort { selected.stop() }
		} finally {
			withContext(NonCancellable) { bestEffort { selected.disconnect() } }
		}
	}

	private suspend fun bestEffort(action: suspend () -> Unit) {
		try {
			action()
		} catch (error: CancellationException) {
			throw error
		} catch (_: Exception) {
		}
	}

	private fun resetToLocal(message: String? = null) {
		backend = null
		handoffSnapshot = null
		operationError = null
		mutableState.update {
			PlaybackTargetState(
				availableTargets = it.availableTargets,
				connectionState = if (message == null) TargetConnectionState.DISCONNECTED else TargetConnectionState.ERROR,
				errorMessage = message
			)
		}
	}

	private fun fail(message: String) {
		val selected = backend
		if (selected != null) {
			operationError = message
			applyStatus(selected.status.value)
		} else {
			mutableState.update { it.copy(connectionState = TargetConnectionState.ERROR, errorMessage = message) }
		}
	}
	private fun applyStatus(status: BackendPlaybackStatus) {
		mutableState.update {
			it.copy(
				connectionState = when {
					status.error != null -> TargetConnectionState.ERROR
					status.connected -> TargetConnectionState.CONNECTED
					else -> TargetConnectionState.DISCONNECTED
				},
				errorMessage = operationError ?: status.error,
				remotePositionMs = status.positionMs,
				isPlaying = status.playing,
				currentItemId = status.currentItemId,
				queueIndex = status.queueIndex
			)
		}
	}

	private fun userMessage(error: Exception, fallback: String = "Cannot connect to device") = when {
		error.message?.contains("format", true) == true -> "Unsupported media format"
		error.message?.contains("reach", true) == true -> "Renderer cannot reach Navidrome"
		else -> fallback
	}
}
