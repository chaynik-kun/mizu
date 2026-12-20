package chaynik.mizu.shared

internal data class PlaybackCacheVariant(val maxBitRate: Int?, val format: String?)

internal fun parsePlaybackCacheVariant(key: String): PlaybackCacheVariant? {
	if (!key.startsWith("v2:")) return null
	val variantStart = key.lastIndexOf(':')
	val identityEnd = key.lastIndexOf(':', variantStart - 1)
	if (identityEnd <= 3 || ':' !in key.substring(3, identityEnd)) return null
	val bitrateField = key.substring(identityEnd + 1, variantStart)
	val bitrate = if (bitrateField == "original") null else {
		bitrateField.toIntOrNull()?.takeIf { it in 1..MAX_PLAYBACK_BITRATE_KBPS } ?: return null
	}
	val formatField = key.substring(variantStart + 1)
	val format = if (formatField == "original") null else {
		normalizePlaybackFormat(formatField)?.takeIf { it == formatField } ?: return null
	}
	return PlaybackCacheVariant(bitrate, format)
}
