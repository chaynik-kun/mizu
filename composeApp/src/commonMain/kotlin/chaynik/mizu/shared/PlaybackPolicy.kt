package chaynik.mizu.shared

import chaynik.mizu.domain.models.PlaybackTarget

internal const val MAX_PLAYBACK_BITRATE_KBPS = Int.MAX_VALUE / 1_000
private val playbackFormatPattern = Regex("[a-z0-9]{1,12}")

internal fun normalizePlaybackFormat(value: String?): String? =
	value?.trim()?.lowercase()?.takeIf { it != "raw" && playbackFormatPattern.matches(it) }

internal fun queueMutationAllowed(target: PlaybackTarget): Boolean = target is PlaybackTarget.Local

internal fun queueSelectionShouldPlay(wasPaused: Boolean): Boolean = !wasPaused
