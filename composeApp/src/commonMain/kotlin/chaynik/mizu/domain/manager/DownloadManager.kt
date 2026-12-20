package chaynik.mizu.domain.manager

import chaynik.mizu.data.database.dao.AlbumDao
import chaynik.mizu.data.database.dao.DownloadDao
import chaynik.mizu.data.database.dao.LEGACY_DOWNLOAD_NAMESPACE
import chaynik.mizu.data.database.dao.LyricDao
import chaynik.mizu.data.database.entities.DownloadEntity
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.data.database.entities.LyricEntity
import chaynik.mizu.domain.models.DomainSong
import chaynik.mizu.domain.models.DomainSongCollection
import chaynik.mizu.domain.models.ServerConnectionProfile
import chaynik.mizu.domain.repositories.LyricsRepository
import chaynik.mizu.domain.server.MusicServerApi
import chaynik.mizu.domain.server.ServerType
import chaynik.mizu.util.core.Logger
import chaynik.mizu.util.core.PlatformType
import chaynik.mizu.util.ui.artwork
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Size
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.utils.io.ByteReadChannel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import coil3.PlatformContext as CoilPlatformContext

class DownloadManager(
	private val coilPlatformContext: CoilPlatformContext,
	private val downloadDao: DownloadDao,
	private val albumDao: AlbumDao,
	private val storageManager: StorageManager,
	private val lyricsRepository: LyricsRepository,
	private val lyricDao: LyricDao,
	private val sessionManager: SessionManager,
	private val preferenceManager: PreferenceManager,
	private val connectivityManager: ConnectivityManager,
	private val platformType: PlatformType,
	private val httpClientFactory: ServerHttpClientFactory
) {
	private data class DownloadSession(
		val ticket: SessionIdentity,
		val api: MusicServerApi,
		val profile: ServerConnectionProfile,
		val type: ServerType,
		val coverSize: String
	) {
		val namespace get() = ticket.namespace
	}

	private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
	private val jobs = DownloadJobs(scope, sessionManager.sessionIdentity)
	private val legacyCleanup = LegacyDownloadCleanup(storageManager::clearLegacyDownloads, downloadDao::clearAllDownloads)
	private val downloadSemaphore = Semaphore(MAX_PARALLEL_DOWNLOADS)
	private val recoveryMutex = Mutex()
	private val recoveredNamespaces = mutableSetOf<String>()
	private val visibleDownloads = MutableStateFlow<ImmutableList<DownloadEntity>?>(null)

	val allDownloads: Flow<ImmutableList<DownloadEntity>> = visibleDownloads.filterNotNull()
	val downloadCount = allDownloads.map { list -> list.count { it.completedPath != null } }.distinctUntilChanged()
	val downloadSize = allDownloads.map { it.mapNotNull(DownloadEntity::completedPath) }
		.distinctUntilChanged()
		.map { it.sumOf(storageManager::getFileSize) }

	val downloadedSongs: StateFlow<Map<String, String>>
		field = MutableStateFlow(emptyMap())

	val isDownloadingLibrary: StateFlow<Boolean>
		field = MutableStateFlow(false)

	val libraryDownloadProgress: StateFlow<Float>
		field = MutableStateFlow(0f)

	init {
		sessionManager.addBeforeSessionChange {
			jobs.close(::clearVisibleDownloads)
			recoveryMutex.withLock { }
		}
		scope.launch {
			jobs.tickets.collectLatest { ticket ->
				if (ticket == null) {
					jobs.publish(null, ::clearVisibleDownloads)
					return@collectLatest
				}
				recoverDownloads(ticket)
				downloadDao.getAllDownloads(ticket.namespace).collect { downloads ->
					jobs.publish(ticket) {
						downloadedSongs.value = downloads.mapNotNull { row ->
							row.completedPath?.let { row.songId to it }
						}.toMap()
						visibleDownloads.value = downloads.toImmutableList()
					}
				}
			}
		}
	}

	private fun clearVisibleDownloads() {
		downloadedSongs.value = emptyMap()
		visibleDownloads.value = persistentListOf()
		isDownloadingLibrary.value = false
		libraryDownloadProgress.value = 0f
	}

	private suspend fun recoverDownloads(ticket: SessionIdentity) = withContext(Dispatchers.IO) {
		recoveryMutex.withLock {
			if (!jobs.isCurrent(ticket) || ticket.namespace in recoveredNamespaces) return@withLock
			val namespace = ticket.namespace
			downloadDao.markInterruptedDownloads(namespace)
			val completed = downloadDao.getAllDownloadsList(namespace).filter { it.status == DownloadStatus.DOWNLOADED }
			val retained = mutableSetOf<String>()
			for (row in completed) {
				val path = row.completedPath
				if (path != null && storageManager.getFileSize(path) > 0L) {
					retained.add(path)
				} else {
					downloadDao.insertDownload(row.copy(status = DownloadStatus.FAILED, progress = 0f, filePath = null))
				}
			}
			storageManager.recoverDownloads(namespace, retained)
			recoveredNamespaces.add(namespace)
		}
	}

	fun getDownloadedFilePath(songId: String): String? =
		if (sessionManager.sessionNamespace.isEmpty()) null else downloadedSongs.value[songId]

	suspend fun getCurrentDownloads(): List<DownloadEntity> {
		val ticket = jobs.ticket() ?: return emptyList()
		recoverDownloads(ticket)
		val rows = downloadDao.getAllDownloadsList(ticket.namespace)
		return if (jobs.isCurrent(ticket)) rows else emptyList()
	}

	private fun captureSession(): DownloadSession? {
		val ticket = jobs.ticket() ?: return null
		val connection = sessionManager.connectionFor(ticket) ?: return null
		val profile = connection.profile
		val session = DownloadSession(
			ticket, connection.api,
			profile.copy(timeoutPolicy = profile.timeoutPolicy.copy(
				requestMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS,
				socketMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
			)),
			connection.type, "${preferenceManager.coverArtQuality.value}"
		)
		return session.takeIf { jobs.isCurrent(ticket) }
	}

	fun downloadSong(song: DomainSong): Job =
		captureSession()?.let { scheduleDownload(it, song) } ?: completedJob()

	private fun scheduleDownload(session: DownloadSession, song: DomainSong, fromLibrary: Boolean = false): Job =
		jobs.start(session.ticket, song.id, fromLibrary) {
			downloadSemaphore.withPermit {
				recoverDownloads(session.ticket)
				if (jobs.isCurrent(session.ticket)) executeDownloadProcess(session, song)
			}
		}

	suspend fun downloadCollection(collection: DomainSongCollection) {
		val session = captureSession() ?: return
		collection.songs.distinctBy { it.id }.forEach { scheduleDownload(session, it) }
	}

	fun downloadEntireLibrary(songs: List<DomainSong>) {
		val session = captureSession() ?: return
		jobs.start(session.ticket, songId = null) {
			jobs.publish(session.ticket) {
				isDownloadingLibrary.value = true
				libraryDownloadProgress.value = 0f
			}
			try {
				recoverDownloads(session.ticket)
				val downloaded = downloadDao.getAllDownloadsList(session.namespace)
					.filter { it.completedPath != null }.mapTo(mutableSetOf()) { it.songId }
				val pending = songs.distinctBy { it.id }.filterNot { it.id in downloaded }
				if (pending.isEmpty()) {
					jobs.publish(session.ticket) { libraryDownloadProgress.value = 1f }
					return@start
				}
				val queue = Channel<DomainSong>(Channel.UNLIMITED)
				pending.forEach { queue.trySend(it) }
				queue.close()
				var processed = 0
				coroutineScope {
					repeat(minOf(MAX_PARALLEL_DOWNLOADS, pending.size)) {
						launch {
							for (song in queue) {
								scheduleDownload(session, song, fromLibrary = true).join()
								jobs.publish(session.ticket) {
									processed++
									libraryDownloadProgress.value = processed.toFloat() / pending.size
								}
							}
						}
					}
				}
			} catch (error: CancellationException) {
				jobs.publish(session.ticket) { libraryDownloadProgress.value = 0f }
				throw error
			} finally {
				jobs.publish(session.ticket) { isDownloadingLibrary.value = false }
			}
		}
	}

	fun cancelAllActiveDownloads(): Job = mutateDownloads {
		isDownloadingLibrary.value = false
		libraryDownloadProgress.value = 0f
	}

	fun cancelDownload(songId: String): Job = cancelDownloads(setOf(songId))

	fun cancelCollectionDownload(collection: DomainSongCollection) {
		cancelDownloads(collection.songs.mapTo(mutableSetOf()) { it.id })
	}

	private fun cancelDownloads(songIds: Set<String>): Job = mutateDownloads(songIds) { namespace ->
		songIds.forEach { downloadDao.deleteIncompleteDownload(namespace, it) }
	}

	fun deleteDownload(songId: String): Job = deleteDownloads(setOf(songId))

	fun deleteDownloadedCollection(collection: DomainSongCollection) {
		deleteDownloads(collection.songs.mapTo(mutableSetOf()) { it.id })
	}

	private fun deleteDownloads(songIds: Set<String>): Job = mutateDownloads(songIds) { namespace ->
		for (songId in songIds) {
			val path = downloadDao.getDownloadById(namespace, songId)?.filePath
			if (path == null || storageManager.deleteFile(namespace, path)) {
				downloadDao.deleteDownload(namespace, songId)
			} else {
				Logger.w("DownloadManager", "Could not delete downloaded audio")
			}
		}
	}

	suspend fun isDownloaded(songId: String): Boolean {
		val ticket = jobs.ticket() ?: return false
		recoverDownloads(ticket)
		val path = downloadDao.getDownloadById(ticket.namespace, songId)?.completedPath
		return path != null && jobs.isCurrent(ticket)
	}

	fun getCollectionDownloadStatus(songIds: List<String>): Flow<DownloadStatus> {
		val ids = songIds.toSet()
		return allDownloads.map { downloads ->
			val collection = downloads.filter { it.songId in ids }
			when {
				collection.isEmpty() -> DownloadStatus.NOT_DOWNLOADED
				collection.any { it.status == DownloadStatus.DOWNLOADING } -> DownloadStatus.DOWNLOADING
				collection.any { it.status == DownloadStatus.FAILED } -> DownloadStatus.FAILED
				collection.size == ids.size && collection.all { it.completedPath != null } -> DownloadStatus.DOWNLOADED
				else -> DownloadStatus.NOT_DOWNLOADED
			}
		}.distinctUntilChanged()
	}

	fun clearAllDownloads(): Job = mutateDownloads { namespace ->
		storageManager.clearDownloads(namespace)
		downloadDao.clearAllDownloads(namespace)
		clearVisibleDownloads()
	}

	internal suspend fun clearLegacyDownloads() = legacyCleanup.clear()

	private fun mutateDownloads(songIds: Set<String>? = null, mutation: suspend (String) -> Unit): Job {
		val ticket = jobs.ticket() ?: return completedJob()
		return scope.launch {
			try {
				jobs.stop(ticket, songIds) {
					recoverDownloads(ticket)
					mutation(ticket.namespace)
				}
			} catch (error: CancellationException) {
				throw error
			} catch (error: Exception) {
				Logger.w("DownloadManager", "Download cleanup failed (${error::class.simpleName})")
			}
		}
	}

	private suspend fun executeDownloadProcess(session: DownloadSession, song: DomainSong) {
		val namespace = session.namespace
		if (downloadDao.getDownloadById(namespace, song.id)?.completedPath != null) return
		val row = DownloadEntity(song.id, DownloadStatus.DOWNLOADING, namespace = namespace)
		var savedPath: String? = null
		var committed = false
		try {
			downloadDao.insertDownload(row)
			val (bitrate, format) = downloadQuality()
			val extension = format ?: song.fileExtension
			val target = storageManager.getDownloadPath(namespace, song.id, extension)
			val url = session.api.getStreamUrl(id = song.id, maxBitRate = bitrate, format = format)
			transferAudio(session, song.id, url) { body ->
				storageManager.saveFile(target, body) { savedPath = target }
			}
			currentCoroutineContext().ensureActive()
			withContext(NonCancellable) {
				downloadDao.insertDownload(row.copy(status = DownloadStatus.DOWNLOADED, progress = 1f, filePath = target))
				committed = true
			}
		} catch (error: Exception) {
			if (!committed) withContext(NonCancellable) {
				savedPath?.let { storageManager.deleteFile(namespace, it) }
				if (error is CancellationException) {
					downloadDao.deleteIncompleteDownload(namespace, song.id)
				} else {
					downloadDao.insertDownload(row.copy(status = DownloadStatus.FAILED))
				}
			}
			if (error is CancellationException) throw error
			Logger.w("DownloadManager", "Audio download failed (${error::class.simpleName})")
			return
		}

		cacheDownloadMetadata(session, song)
	}

	private suspend fun cacheDownloadMetadata(session: DownloadSession, song: DomainSong) {
		cacheSafely { cacheCoverArt(session, song.coverArtId) }
		cacheSafely {
			val coverId = song.albumId?.let { albumDao.getAlbumById(it)?.album?.coverArtId }
			if (coverId != song.coverArtId) cacheCoverArt(session, coverId)
		}
		cacheSafely {
			val result = lyricsRepository.fetchLyrics(song, session.api)
			if (result?.rawContent != null) {
				lyricDao.insertLyrics(LyricEntity(song.id, result.rawContent, result.providerName))
			}
		}
	}

	private suspend inline fun cacheSafely(block: () -> Unit) {
		try {
			currentCoroutineContext().ensureActive()
			block()
		} catch (error: CancellationException) {
			throw error
		} catch (error: Exception) {
			Logger.w("DownloadManager", "Could not cache download metadata (${error::class.simpleName})")
		}
	}

	private suspend fun cacheCoverArt(session: DownloadSession, coverId: String?) {
		if (coverId.isNullOrBlank()) return
		val url = session.api.getCoverArtUrl(coverId, size = session.coverSize, auth = true)
		val artwork = ServerArtwork(
			url, accountArtworkKey(session.namespace, coverId),
			headersForDestination(session.profile.baseUrl, url, session.profile.customHeaders)
		)
		val request = ImageRequest.Builder(coilPlatformContext)
			.artwork(artwork)
			.size(Size.ORIGINAL)
			.diskCachePolicy(CachePolicy.ENABLED)
			.memoryCachePolicy(CachePolicy.DISABLED)
			.build()
		SingletonImageLoader.get(coilPlatformContext).execute(request)
	}

	private fun downloadQuality(): Pair<Int, String?> {
		val cellular = connectivityManager.isCellular.value
		val (bitrate, format) = if (preferenceManager.isAdvancedDownloadTranscodingActive) {
			if (cellular) preferenceManager.customDownloadMaxBitrateCellular to preferenceManager.customDownloadFormatCellular
			else preferenceManager.customDownloadMaxBitrateWifi to preferenceManager.customDownloadFormatWifi
		} else {
			val quality = if (cellular) preferenceManager.downloadQualityCellular else preferenceManager.downloadQualityWifi
			if (platformType == PlatformType.Android) quality.bitrateAndroid to quality.containerAndroid
			else quality.bitrateIos to quality.containerIos
		}
		return bitrate to format?.takeIf { it.isNotBlank() }
	}

	private suspend fun transferAudio(
		session: DownloadSession,
		songId: String,
		url: String,
		write: suspend (ByteReadChannel) -> Unit
	) = coroutineScope {
		val progress = MutableStateFlow(0f)
		val persistProgress = launch {
			var last = 0f
			progress.collect { latest ->
				if (latest - last >= 0.01f) {
					downloadDao.updateProgress(session.namespace, songId, latest)
					last = latest
				}
			}
		}
		try {
			httpClientFactory.create(session.profile).use { client ->
				client.prepareAudioDownload(url) { received, total ->
					if (total != null && total > 0L) {
						progress.value = (received.toDouble() / total).toFloat().coerceIn(0f, 0.99f)
					}
				}.saveAudioTo(write)
			}
		} finally {
			withContext(NonCancellable) { persistProgress.cancelAndJoin() }
		}
	}

	private companion object {
		const val MAX_PARALLEL_DOWNLOADS = 10
		fun completedJob(): Job = Job().apply { complete() }
	}
}

private val DownloadEntity.completedPath: String?
	get() = filePath?.takeIf { status == DownloadStatus.DOWNLOADED }

internal class LegacyDownloadCleanup(
	private val clearFiles: () -> Unit,
	private val clearRows: suspend (String) -> Unit
) {
	private val mutex = Mutex()

	suspend fun clear() = withContext(Dispatchers.IO) {
		mutex.withLock {
			withContext(NonCancellable) {
				clearFiles()
				clearRows(LEGACY_DOWNLOAD_NAMESPACE)
			}
		}
	}
}