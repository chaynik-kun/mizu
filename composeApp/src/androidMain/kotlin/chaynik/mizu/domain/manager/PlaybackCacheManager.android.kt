package chaynik.mizu.domain.manager

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import chaynik.mizu.shared.parsePlaybackCacheVariant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

class AndroidPlaybackCacheManager internal constructor(private val store: Cache) : PlaybackCacheManager, Cache.Listener {
	companion object {
		const val MAX_CACHE_BYTES = 2L * 1024L * 1024L * 1024L
		private const val PREFIX = "v2:"
	}

	constructor(context: Context) : this(
		SimpleCache(
			File(context.cacheDir, "playback_cache"),
			LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
			StandaloneDatabaseProvider(context)
		)
	)

	val cache: Cache = object : Cache by store {
		override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan {
			registerKey(key)
			return store.startReadWrite(key, position, length)
		}

		override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? {
			if (!key.startsWith(PREFIX)) return null
			registerKey(key)
			return store.startReadWriteNonBlocking(key, position, length)
		}

		override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = synchronized(store) {
			registerKey(key)
			store.applyContentMetadataMutations(key, mutations)
			refreshKey(key)
		}
	}

	// 缓存回调与状态更新共用同一把锁
	private val registeredKeys = mutableSetOf<String>()
	private var namespace = ""
	private val mutableCachedSongIds = MutableStateFlow<Set<String>>(emptySet())
	private val mutableFullyCachedSongIds = MutableStateFlow<Set<String>>(emptySet())
	override val cachedSongIds: StateFlow<Set<String>> = mutableCachedSongIds
	override val fullyCachedSongIds: StateFlow<Set<String>> = mutableFullyCachedSongIds

	init {
		// Old keys have no server identity and cannot be migrated without risking cross-server audio.
		store.keys.filterNot { it.startsWith(PREFIX) }.forEach(store::removeResource)
		store.keys.forEach(::registerKey)
	}

	override val sizeBytes: Long get() = store.cacheSpace

	private fun registerKey(key: String) = synchronized(store) {
		if (key.startsWith(PREFIX) && key !in registeredKeys) {
			store.addListener(key, this)
			registeredKeys.add(key)
			refreshKey(key)
		}
	}

	override fun useNamespace(namespace: String) = synchronized(store) {
		this.namespace = namespace
		refresh()
	}

	override fun clear() = synchronized(store) {
		store.keys.forEach(store::removeResource)
		refresh()
	}

	override fun onSpanAdded(cache: Cache, span: CacheSpan) = synchronized(store) { refreshKey(span.key) }
	override fun onSpanRemoved(cache: Cache, span: CacheSpan) = synchronized(store) { refreshKey(span.key) }
	override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit

	private fun songId(key: String): String? {
		if (namespace.isEmpty()) return null
		val prefix = "$PREFIX$namespace:"
		if (!key.startsWith(prefix)) return null
		val fields = key.substring(prefix.length)
		return fields.substringBeforeLast(':', "").substringBeforeLast(':', "").takeIf { it.isNotEmpty() }
	}

	private fun isComplete(key: String): Boolean {
		val length = ContentMetadata.getContentLength(store.getContentMetadata(key))
		return length > 0 && store.isCached(key, 0, length)
	}

	internal fun completeCacheKey(accountNamespace: String, id: String, preferredKey: String): String? = synchronized(store) {
		val prefix = "$PREFIX$accountNamespace:$id:"
		if (accountNamespace.isEmpty() || !preferredKey.startsWith(prefix)) return@synchronized null
		if (parsePlaybackCacheVariant(preferredKey) != null && isComplete(preferredKey)) return@synchronized preferredKey
		store.keys.asSequence()
			.filter { it.substringBeforeLast(':').substringBeforeLast(':') == prefix.dropLast(1) }
			.mapNotNull { key -> parsePlaybackCacheVariant(key)?.let { key to it } }
			.filter { (key, _) -> isComplete(key) }
			.minWithOrNull(compareByDescending<Pair<String, chaynik.mizu.shared.PlaybackCacheVariant>> { (_, variant) ->
				variant.maxBitRate ?: Int.MAX_VALUE
			}.thenBy { it.first })?.first
	}

	private fun refreshKey(key: String) {
		val id = songId(key) ?: return
		updateSongCoverage(mutableCachedSongIds, key, id) { store.getCachedSpans(it).isNotEmpty() }
		updateSongCoverage(mutableFullyCachedSongIds, key, id, ::isPlayableCacheKey)
	}

	private fun isPlayableCacheKey(key: String): Boolean = parsePlaybackCacheVariant(key) != null && isComplete(key)

	private inline fun updateSongCoverage(
		songs: MutableStateFlow<Set<String>>,
		key: String,
		id: String,
		hasCoverage: (String) -> Boolean
	) {
		if (hasCoverage(key)) {
			if (id !in songs.value) songs.value += id
		} else if (id in songs.value && store.keys.none { it != key && songId(it) == id && hasCoverage(it) }) {
			songs.value -= id
		}
	}

	private fun refresh() {
		val cached = mutableSetOf<String>()
		val complete = mutableSetOf<String>()
		for (key in store.keys) {
			val id = songId(key) ?: continue
			if (store.getCachedSpans(key).isNotEmpty()) cached.add(id)
			if (isPlayableCacheKey(key)) complete.add(id)
		}
		mutableCachedSongIds.value = cached
		mutableFullyCachedSongIds.value = complete
	}
}
