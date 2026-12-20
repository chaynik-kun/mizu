package chaynik.mizu.domain.manager

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

public data class DiscordPresenceActivity(
	val details: String,
	val state: String?,
	val timestamps: DiscordPresenceTimestamps?
)

public data class DiscordPresenceTimestamps(val start: Long, val end: Long?)

internal fun buildDiscordActivity(
	title: String,
	artist: String?,
	album: String?,
	playing: Boolean,
	positionMs: Long,
	durationMs: Long?,
	nowMs: Long
): DiscordPresenceActivity? {
	if (title.isBlank()) return null
	val state = listOfNotNull("Paused".takeUnless { playing }, artist, album)
		.filter(String::isNotBlank)
		.joinToString(" · ")
		.limitDiscordText()
		.takeIf(String::isNotEmpty)
	val timestamps = if (playing) {
		val duration = durationMs?.takeIf { it > 0L }
		val position = positionMs.coerceIn(0L, duration ?: Long.MAX_VALUE)
		val start = nowMs.coerceAtLeast(position) - position
		DiscordPresenceTimestamps(start, duration?.let { start + it.coerceAtMost(Long.MAX_VALUE - start) })
	} else null
	return DiscordPresenceActivity(title.limitDiscordText(), state, timestamps)
}

private fun String.limitDiscordText(): String {
	if (length <= MAX_FIELD_LENGTH) return this
	val end = if (this[MAX_FIELD_LENGTH - 1].isHighSurrogate() && this[MAX_FIELD_LENGTH].isLowSurrogate()) {
		MAX_FIELD_LENGTH - 1
	} else MAX_FIELD_LENGTH
	return substring(0, end)
}

private const val MAX_FIELD_LENGTH = 128

internal fun discordActivityJson(activity: DiscordPresenceActivity): JsonObject = buildJsonObject {
	put("name", "Mizu")
	put("type", 2)
	put("details", activity.details)
	activity.state?.let { put("state", it) }
	activity.timestamps?.let { timestamps ->
		putJsonObject("timestamps") {
			put("start", timestamps.start)
			timestamps.end?.let { put("end", it) }
		}
	}
}

internal fun discordSetActivityFrame(activity: DiscordPresenceActivity?, processId: Int, nonce: String): String = buildJsonObject {
	put("cmd", "SET_ACTIVITY")
	put("nonce", nonce)
	putJsonObject("args") {
		put("pid", processId)
		put("activity", activity?.let(::discordActivityJson) ?: JsonNull)
	}
}.toString()
