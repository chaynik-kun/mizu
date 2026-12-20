package chaynik.mizu.shared

internal data class PlaybackMediaSource(val uri: String, val cacheKey: String?) {
	fun replacementFor(existing: PlaybackMediaSource?): PlaybackMediaSource? = takeUnless { it == existing }
}

internal fun offlineRecoverySource(
	existing: PlaybackMediaSource,
	preferred: PlaybackMediaSource,
	completeKey: String?,
	build: (PlaybackCacheVariant) -> PlaybackMediaSource
): PlaybackMediaSource? {
	if (completeKey == null) return null
	if (completeKey == existing.cacheKey) return null
	val candidate = if (preferred.cacheKey == completeKey) {
		preferred
	} else {
		parsePlaybackCacheVariant(completeKey)?.let { build(it) }
	}
	return candidate?.takeIf { it.cacheKey == completeKey }?.replacementFor(existing)
}

internal fun selectOfflineSource(
	preferred: PlaybackMediaSource,
	completeKey: String?,
	build: (PlaybackCacheVariant) -> PlaybackMediaSource
): PlaybackMediaSource {
	if (completeKey == null || preferred.cacheKey == completeKey) return preferred
	val variant = parsePlaybackCacheVariant(completeKey) ?: return preferred
	return build(variant).takeIf { it.cacheKey == completeKey } ?: preferred
}

internal fun playbackMediaSource(
	namespace: String,
	id: String,
	uri: String,
	maxBitRate: Int?,
	format: String?
): PlaybackMediaSource {
	val cacheKey = if (namespace.isNotEmpty() && !id.startsWith("radio_") &&
		(uri.startsWith("https://", ignoreCase = true) || uri.startsWith("http://", ignoreCase = true))) {
		playbackCacheKey(namespace, id, maxBitRate?.takeIf { it > 0 }?.toString(), format?.takeIf { it.isNotBlank() })
	} else null
	return PlaybackMediaSource(uri, cacheKey)
}

internal fun playbackCacheKey(namespace: String, id: String, maxBitRate: String?, format: String?): String =
	"v2:$namespace:$id:${maxBitRate ?: "original"}:${format ?: "original"}"
