package chaynik.mizu.domain.manager

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

public enum class DiscordPresencePublishResult {
	ACCEPTED,
	UNAVAILABLE,
	ERROR
}

/** 主线程入口不得阻塞；传输层负责串行提交、限流和取消待发活动 */
public interface DiscordPresenceTransport {
	public fun publish(
		applicationId: ULong,
		activity: DiscordPresenceActivity,
		completed: (DiscordPresencePublishResult) -> Unit
	)

	public fun clear()

	public fun close()
}

internal class DiscordPresenceController(
	private val nowMs: () -> Long,
	private val dispatch: ((() -> Unit) -> Unit) = { it() },
	override val applicationId: String = "",
	private val openTransport: (() -> DiscordPresenceTransport?)?
) : DiscordPresenceManager {
	private val mutableStatus = MutableStateFlow(DiscordPresenceStatus.DISABLED)
	override val status: StateFlow<DiscordPresenceStatus> = mutableStatus.asStateFlow()
	override val isSupported: Boolean get() = openTransport != null
	private var activeApplicationId: ULong? = null
	private var transport: DiscordPresenceTransport? = null
	private var requested: DiscordPresenceActivity? = null
	private var generation = 0L
	private var closed = false

	override fun configure(enabled: Boolean, applicationId: String) = dispatch {
		if (closed) return@dispatch
		val nextId = if (enabled) parseDiscordApplicationId(applicationId) else null
		val nextStatus = when {
			!enabled || applicationId.isEmpty() -> DiscordPresenceStatus.DISABLED
			nextId == null -> DiscordPresenceStatus.INVALID_CONFIGURATION
			else -> idleStatus()
		}
		if (nextId == activeApplicationId && nextId != null) return@dispatch
		reset()
		activeApplicationId = nextId
		mutableStatus.value = nextStatus
	}

	override fun update(title: String, artist: String?, album: String?, playing: Boolean, positionMs: Long, durationMs: Long?) {
		val sampledAt = nowMs()
		dispatch {
			if (closed) return@dispatch
			val id = activeApplicationId ?: return@dispatch
			if (openTransport == null) return@dispatch
			val activity = buildDiscordActivity(title, artist, album, playing, positionMs, durationMs, sampledAt)
			if (activity == null) {
				clearActivity()
				return@dispatch
			}
			val currentStatus = mutableStatus.value
			if (activity == requested && (currentStatus == DiscordPresenceStatus.UPDATING || currentStatus == DiscordPresenceStatus.ACTIVE)) {
				return@dispatch
			}
			val link = transport ?: sdkCall(openTransport)?.also { transport = it }
			if (link == null) {
				mutableStatus.value = DiscordPresenceStatus.UNAVAILABLE
				return@dispatch
			}
			requested = activity
			val request = ++generation
			mutableStatus.value = DiscordPresenceStatus.UPDATING
			sdkCall {
				link.publish(id, activity) { result ->
					dispatch {
						if (request == generation) mutableStatus.value = when (result) {
							DiscordPresencePublishResult.ACCEPTED -> DiscordPresenceStatus.ACTIVE
							DiscordPresencePublishResult.UNAVAILABLE -> DiscordPresenceStatus.UNAVAILABLE
							DiscordPresencePublishResult.ERROR -> DiscordPresenceStatus.ERROR
						}
					}
				}
			} ?: run {
				reset()
				mutableStatus.value = DiscordPresenceStatus.ERROR
			}
		}
	}

	override fun clear() = dispatch {
		if (!closed && activeApplicationId != null) clearActivity()
	}

	override fun close() = dispatch {
		if (closed) return@dispatch
		closed = true
		activeApplicationId = null
		reset()
		mutableStatus.value = DiscordPresenceStatus.CLOSED
	}

	private fun clearActivity() {
		reset()
		mutableStatus.value = idleStatus()
	}

	private fun idleStatus(): DiscordPresenceStatus = if (openTransport == null) {
		DiscordPresenceStatus.UNAVAILABLE
	} else DiscordPresenceStatus.IDLE

	private fun reset() {
		generation++
		requested = null
		val link = transport ?: return
		transport = null
		sdkCall { link.clear() }
		sdkCall { link.close() }
	}
}

internal fun parseDiscordApplicationId(value: String): ULong? = value.toULongOrNull()?.takeIf {
	it != 0uL && it.toString() == value
}

private inline fun <T> sdkCall(block: () -> T): T? = try {
	block()
} catch (_: Exception) {
	null
}