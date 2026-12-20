package chaynik.mizu.domain.manager

import kotlinx.coroutines.flow.StateFlow

public interface DiscordPresenceManager {
	public val status: StateFlow<DiscordPresenceStatus>
	public val isSupported: Boolean
	public val applicationId: String

	public fun configure(enabled: Boolean, applicationId: String)

	public fun update(
		title: String,
		artist: String?,
		album: String?,
		playing: Boolean,
		positionMs: Long,
		durationMs: Long?
	)

	public fun clear()

	public fun close()
}

public enum class DiscordPresenceStatus {
	DISABLED,
	INVALID_CONFIGURATION,
	IDLE,
	UPDATING,
	ACTIVE,
	UNAVAILABLE,
	ERROR,
	CLOSED
}