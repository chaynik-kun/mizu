package chaynik.mizu.domain.manager

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import java.io.File
import java.lang.reflect.Proxy
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackCacheManagerTest {
	private val key = "v2:account:song:original:original"

	@Test
	fun cachedTailWithoutTheStartOfTheTrackIsPartial() {
		val store = CacheFixture()
		store.setLength(key, 100)
		store.addSpan(key, 75, 25)
		val manager = AndroidPlaybackCacheManager(store.cache)
		manager.useNamespace("account")
		assertEquals(setOf("song"), manager.cachedSongIds.value)
		assertTrue(manager.fullyCachedSongIds.value.isEmpty())
	}

	@Test
	fun evictionRevokesCompletenessEvenWithLegacyCompletionMetadata() {
		val store = CacheFixture()
		store.setLength(key, 100)
		store.metadata[key] = store.metadata.getValue(key).copyWithMutationsApplied(ContentMetadataMutations().set("mizu.complete", 1L))
		val span = store.addSpan(key, 0, 100)
		val manager = AndroidPlaybackCacheManager(store.cache)
		manager.useNamespace("account")
		assertEquals(setOf("song"), manager.fullyCachedSongIds.value)
		store.removeSpan(span)
		store.addSpan(key, 80, 20)
		assertTrue(manager.fullyCachedSongIds.value.isEmpty())
	}

	@Test
	fun newCacheKeyReportsCoverageAfterRepeatedRegistrations() {
		val store = CacheFixture()
		val manager = AndroidPlaybackCacheManager(store.cache)
		manager.useNamespace("account")
		manager.cache.startReadWriteNonBlocking(key, 0, 100)
		manager.cache.startReadWriteNonBlocking(key, 40, 60)
		store.addSpan(key, 0, 40)
		assertEquals(setOf("song"), manager.cachedSongIds.value)
		assertTrue(manager.fullyCachedSongIds.value.isEmpty())
		store.addSpan(key, 40, 60)
		assertTrue(manager.fullyCachedSongIds.value.isEmpty())
		manager.cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(ContentMetadata.KEY_CONTENT_LENGTH, 100L))
		assertEquals(setOf("song"), manager.fullyCachedSongIds.value)
		assertEquals(1, store.listeners.getValue(key).size)
	}

	@Test
	fun offlineSelectionPrefersCompleteCurrentQualityAndFallsBackWithinTheAccount() {
		val store = CacheFixture()
		val opus = "v2:account:song:80:opus"
		val otherAccount = "v2:other:song:original:original"
		for (cacheKey in listOf(key, opus, otherAccount)) store.setLength(cacheKey, 100)
		val originalSpan = store.addSpan(key, 0, 100)
		store.addSpan(otherAccount, 0, 100)
		val manager = AndroidPlaybackCacheManager(store.cache)
		manager.useNamespace("account")

		assertEquals(key, manager.completeCacheKey("account", "song", opus))
		val opusSpan = store.addSpan(opus, 0, 100)
		assertEquals(opus, manager.completeCacheKey("account", "song", opus))
		store.removeSpan(opusSpan)
		assertEquals(key, manager.completeCacheKey("account", "song", opus))
		assertNull(manager.completeCacheKey("account", "song", otherAccount))
		assertNull(manager.completeCacheKey("other", "song", opus))
		store.removeSpan(originalSpan)
		assertNull(manager.completeCacheKey("account", "song", opus))
	}

	@Test
	fun namespaceChangesNeverWaitForManagerMonitorWhileCacheCallsBack() {
		val store = CacheFixture()
		store.addSpan(key, 0, 10)
		val manager = AndroidPlaybackCacheManager(store.cache)
		val cacheLocked = CountDownLatch(1)
		val update = AtomicReference<Thread>()
		val updateStarted = CountDownLatch(1)
		val callbackDone = CountDownLatch(1)
		val updateDone = CountDownLatch(1)
		val callback = thread(isDaemon = true) {
			synchronized(store.cache) {
				cacheLocked.countDown()
				assertTrue(updateStarted.await(2, TimeUnit.SECONDS))
				val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
				while (update.get().state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.yield()
				assertEquals(Thread.State.BLOCKED, update.get().state)
				manager.onSpanRemoved(store.cache, store.spans.getValue(key).first())
				callbackDone.countDown()
			}
		}
		assertTrue(cacheLocked.await(2, TimeUnit.SECONDS))
		thread(isDaemon = true) {
			update.set(Thread.currentThread())
			updateStarted.countDown()
			manager.useNamespace("other")
			updateDone.countDown()
		}
		assertTrue(callbackDone.await(2, TimeUnit.SECONDS), "Cache callbacks must not acquire a separate manager lock")
		assertTrue(updateDone.await(2, TimeUnit.SECONDS), "Namespace update must finish after the cache callback")
		callback.join(1000)
	}

	private class CacheFixture {
		val spans = mutableMapOf<String, TreeSet<CacheSpan>>()
		val metadata = mutableMapOf<String, DefaultContentMetadata>()
		val listeners = mutableMapOf<String, MutableList<Cache.Listener>>()
		val cache: Cache = Proxy.newProxyInstance(Cache::class.java.classLoader, arrayOf(Cache::class.java)) { proxy, method, args ->
			synchronized(proxy) {
				val key = args?.firstOrNull() as? String
				when (method.name) {
					"getKeys" -> (spans.keys + metadata.keys).toSet()
					"getCachedSpans" -> TreeSet(spans[key].orEmpty())
					"getContentMetadata" -> metadata[key] ?: DefaultContentMetadata.EMPTY
					"getCacheSpace" -> spans.values.sumOf { entries -> entries.sumOf { it.length } }
					"startReadWriteNonBlocking" -> null
					"addListener" -> {
						listeners.getOrPut(key!!) { mutableListOf() }.add(args[1] as Cache.Listener)
						TreeSet(spans[key].orEmpty())
					}
					"applyContentMetadataMutations" -> {
						metadata[key!!] = (metadata[key] ?: DefaultContentMetadata.EMPTY).copyWithMutationsApplied(args[1] as ContentMetadataMutations)
						Unit
					}
					"isCached" -> {
						var covered = args!![1] as Long
						val end = covered + args[2] as Long
						for (span in spans[key].orEmpty()) {
							if (span.position > covered) break
							covered = maxOf(covered, span.position + span.length)
						}
						covered >= end
					}
					"removeResource" -> {
						spans[key]?.toList()?.forEach(::removeSpan)
						metadata.remove(key)
						Unit
					}
					"hashCode" -> System.identityHashCode(proxy)
					"equals" -> proxy === args!![0]
					"toString" -> "CacheFixture"
					else -> error("Unexpected cache call: ${method.name}")
				}
			}
		} as Cache

		fun setLength(key: String, length: Long) {
			metadata[key] = DefaultContentMetadata(mapOf(ContentMetadata.KEY_CONTENT_LENGTH to java.nio.ByteBuffer.allocate(8).putLong(length).array()))
		}

		fun addSpan(key: String, position: Long, length: Long): CacheSpan = synchronized(cache) {
			val span = CacheSpan(key, position, length, 0L, File("cache-span"))
			spans.getOrPut(key) { TreeSet() }.add(span)
			listeners[key]?.toList()?.forEach { it.onSpanAdded(cache, span) }
			span
		}

		fun removeSpan(span: CacheSpan) = synchronized(cache) {
			spans[span.key]?.remove(span)
			listeners[span.key]?.toList()?.forEach { it.onSpanRemoved(cache, span) }
		}
	}
}
