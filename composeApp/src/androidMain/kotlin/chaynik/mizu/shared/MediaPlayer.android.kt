package chaynik.mizu.shared

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import chaynik.mizu.data.database.dao.AlbumDao
import chaynik.mizu.data.database.dao.ArtistDao
import chaynik.mizu.data.database.dao.PlaylistDao
import chaynik.mizu.data.database.dao.SongDao
import chaynik.mizu.data.database.entities.DownloadStatus
import chaynik.mizu.data.database.entities.SongEntity
import chaynik.mizu.data.database.mappers.toDomainModel
import chaynik.mizu.domain.manager.AndroidScrobbleManager
import chaynik.mizu.domain.manager.ConnectivityManager
import chaynik.mizu.domain.manager.DownloadManager
import chaynik.mizu.domain.manager.DiscordPresenceManager
import chaynik.mizu.domain.manager.PreferenceManager
import chaynik.mizu.domain.manager.AndroidPlaybackCacheManager
import chaynik.mizu.domain.manager.AndroidPrebufferManager
import chaynik.mizu.domain.manager.PrebufferCandidate
import chaynik.mizu.domain.manager.PrebufferContext
import chaynik.mizu.domain.manager.PrebufferManager
import chaynik.mizu.domain.manager.SessionIdentity
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.domain.manager.SnackBarManager
import chaynik.mizu.domain.manager.SyncManager
import chaynik.mizu.domain.models.DomainAlbum
import chaynik.mizu.domain.models.DomainExplicitStatus
import chaynik.mizu.domain.models.DomainRadio
import chaynik.mizu.domain.models.DomainSong
import chaynik.mizu.domain.models.DomainSongCollection
import chaynik.mizu.domain.models.settings.ReplayGainMode
import chaynik.mizu.domain.repositories.PlayerStateRepository
import chaynik.mizu.ui.core.PlayerUiState
import chaynik.mizu.ui.screens.lyrics.viewmodels.LyricsPlaybackDiagnostics
import chaynik.mizu.domain.models.settings.miniPlayerProgressFraction
import chaynik.mizu.util.core.Logger
import chaynik.mizu.util.core.ResourceProvider
import chaynik.mizu.util.core.effectiveGain
import java.io.File
import java.io.IOException
import okhttp3.OkHttpClient
import chaynik.mizu.domain.manager.headersForDestination
import chaynik.mizu.domain.manager.playbackCachePolicy
import chaynik.mizu.domain.manager.ExternalPlaybackManager
import chaynik.mizu.domain.manager.DefaultExternalPlaybackManager
import chaynik.mizu.domain.manager.LocalPlaybackBridge
import chaynik.mizu.domain.manager.LocalPlaybackSnapshot
import chaynik.mizu.domain.manager.normalized
import chaynik.mizu.domain.manager.EqualizerController
import chaynik.mizu.domain.models.PlaybackTarget
import chaynik.mizu.domain.models.TargetConnectionState
import chaynik.mizu.domain.models.settings.AndroidAutoSettings
import chaynik.mizu.domain.models.settings.AndroidAutoSection
import chaynik.mizu.domain.models.settings.enabledSections
import chaynik.mizu.domain.models.settings.validAndroidAutoLimit
import chaynik.mizu.domain.models.RemoteTrack
import chaynik.mizu.domain.server.MusicServerApi
import chaynik.mizu.domain.server.ServerType
import chaynik.mizu.domain.manager.accountNamespace
import mizu.composeapp.generated.resources.Res
import mizu.composeapp.generated.resources.notice_cast_queue_locked
import mizu.composeapp.generated.resources.notice_playback_command_failed
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import coil3.PlatformContext as CoilPlatformContext

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService(), KoinComponent {
	private var mediaSession: MediaLibrarySession? = null
	private val serviceScope = MainScope()
	private var scrobbleManager: AndroidScrobbleManager? = null
	private val resourceProvider: ResourceProvider by inject()

	private val connectivityManager: ConnectivityManager by inject()

	private val syncManager: SyncManager by inject()
	private val sessionManager: SessionManager by inject()
	private val preferenceManager: PreferenceManager by inject()
	private val downloadManager: DownloadManager by inject()
	private val discordPresence: DiscordPresenceManager by inject()
	private val playbackCacheManager: AndroidPlaybackCacheManager by inject()
	private val albumDao: AlbumDao by inject()
	private val artistDao: ArtistDao by inject()
	private val playlistDao: PlaylistDao by inject()
	private val songDao: SongDao by inject()
	private val equalizerController: EqualizerController by inject()
	private val externalPlaybackManager: ExternalPlaybackManager by inject()
	private var prebufferManager: PrebufferManager? = null
	private var prebufferHealthCheckJob: Job? = null
	private var removeSessionHook: (() -> Unit)? = null

	override fun onCreate() {
		super.onCreate()
		playbackCacheManager.useNamespace(sessionManager.sessionNamespace)
		val loadControl = DefaultLoadControl.Builder()
			.setBufferDurationsMs(
				/* minBufferMs = */ 32_000,
				/* maxBufferMs = */ 64_000,
				/* bufferForPlaybackMs = */ 2_500,
				/* bufferForPlaybackAfterRebufferMs = */ 5_000
			)
			.setBackBuffer(10_000, true)
			.build()

		val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
			.build().apply {
				setSmallIcon(resourceProvider.icMizu)
			}

		val playbackHttpClient = OkHttpClient.Builder().addNetworkInterceptor { chain ->
			val request = chain.request()
			val identity = sessionManager.sessionIdentity.value
			val connection = sessionManager.connectionFor(identity) ?: throw IOException("Playback session ended")
			val safeHeaders = headersForDestination(connection.profile.baseUrl, request.url.toString(), connection.profile.customHeaders)
			if (sessionManager.sessionIdentity.value != identity) throw IOException("Playback session changed")
			val builder = request.newBuilder()
			connection.profile.customHeaders.keys.forEach(builder::removeHeader)
			safeHeaders.forEach { (name, value) -> builder.header(name, value) }
			chain.proceed(builder.build())
		}.build()
		val httpDataSourceFactory = OkHttpDataSource.Factory(playbackHttpClient)
		val upstreamDataSourceFactory = ResolvingDataSource.Factory(DefaultDataSource.Factory(this, httpDataSourceFactory)) { spec ->
			checkPlaybackNamespace(spec.key)
			spec
		}
		prebufferManager = AndroidPrebufferManager(serviceScope, playbackCacheManager.cache, upstreamDataSourceFactory)
		val cacheDataSourceFactory = CacheDataSource.Factory()
			.setCache(playbackCacheManager.cache)
			.setUpstreamDataSourceFactory(upstreamDataSourceFactory)
			.setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
		val readOnlyCacheDataSourceFactory = CacheDataSource.Factory()
			.setCache(playbackCacheManager.cache)
			.setUpstreamDataSourceFactory(upstreamDataSourceFactory)
			.setCacheWriteDataSinkFactory(null)
			.setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
		val dataSourceFactory = androidx.media3.datasource.DataSource.Factory {
			if (playbackCachePolicy(preferenceManager.automaticPlaybackCache).writeEnabled) {
				cacheDataSourceFactory.createDataSource()
			} else {
				readOnlyCacheDataSourceFactory.createDataSource()
			}
		}
		val mediaSourceFactory = DefaultMediaSourceFactory(ResolvingDataSource.Factory(dataSourceFactory) { spec ->
			checkPlaybackNamespace(spec.key)
			spec
		})

		val player = ExoPlayer.Builder(this)
			.setLoadControl(loadControl)
			.setMediaSourceFactory(mediaSourceFactory)
			.setHandleAudioBecomingNoisy(true)
			.setWakeMode(C.WAKE_MODE_NETWORK)
			.build()
			.apply {
				setAudioAttributes(
					AudioAttributes.Builder()
						.setUsage(C.USAGE_MEDIA)
						.setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
						.build(),
					true
				)
				setMediaNotificationProvider(notificationProvider)
				trackSelectionParameters =
					trackSelectionParameters.buildUpon().setAudioOffloadPreferences(
						TrackSelectionParameters.AudioOffloadPreferences
							.Builder()
							.setIsGaplessSupportRequired(preferenceManager.gaplessPlayback)
							.setAudioOffloadMode(
								if (preferenceManager.audioOffload) {
									TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
								} else {
									TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
								}
							)
							.build()
					).build()
			}

		scrobbleManager =
			AndroidScrobbleManager(
				player,
				serviceScope,
				connectivityManager,
				syncManager,
				sessionManager,
				preferenceManager
			)

		val sessionIntent = applicationContext.packageManager
			.getLaunchIntentForPackage(applicationContext.packageName)
			?.apply {
				flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
					Intent.FLAG_ACTIVITY_CLEAR_TOP
			}

		val sessionPendingIntent = PendingIntent.getActivity(
			this,
			0,
			sessionIntent,
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
		)

		mediaSession = MediaLibrarySession.Builder(this, player, MediaSessionCallback(player))
			.setSessionActivity(sessionPendingIntent)
			.setCustomLayout(makeButtons(player))
			.build()

		removeSessionHook = sessionManager.addBeforeSessionChange {
			withContext(Dispatchers.Main.immediate) {
				prebufferHealthCheckJob?.cancel()
				prebufferHealthCheckJob = null
				prebufferManager?.cancel()
				playbackHttpClient.dispatcher.cancelAll()
				discordPresence.clear()
				playbackCacheManager.useNamespace("")
				mediaSession?.player?.stopAndClear()
			}
		}
		serviceScope.launch { sessionManager.sessionIdentity.collect { playbackCacheManager.useNamespace(it.namespace) } }
		player.addListener(object : Player.Listener {
			override fun onEvents(player: Player, events: Player.Events) {
				if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED,
						Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY)) {
					refreshDiscordPresence(player)
				}
			}

			override fun onAudioSessionIdChanged(audioSessionId: Int) {
				if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) equalizerController.detach()
				else equalizerController.attachToAudioSession(audioSessionId)
			}

			override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = updatePrebuffer(player)

			override fun onTimelineChanged(timeline: Timeline, reason: Int) = updatePrebuffer(player)
			override fun onIsPlayingChanged(isPlaying: Boolean) = updatePrebuffer(player)

			override fun onPlaybackStateChanged(playbackState: Int) = updatePrebuffer(player)

			override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
				mediaSession?.setCustomLayout(makeButtons(player))
			}

			override fun onRepeatModeChanged(repeatMode: Int) {
				mediaSession?.setCustomLayout(makeButtons(player))
			}
		})
		serviceScope.launch {
			combine(
				connectivityManager.isOnline,
				preferenceManager.preloadNextTrackFlow,
				externalPlaybackManager.state
			) { _, _, _ -> Unit }.collect { updatePrebuffer(player) }
		}
		serviceScope.launch {
			combine(preferenceManager.discordPresenceEnabledFlow, preferenceManager.discordApplicationIdFlow) { enabled, id ->
				enabled to id.ifEmpty { discordPresence.applicationId }
			}.collect { (enabled, id) ->
				discordPresence.configure(enabled, id)
				refreshDiscordPresence(player)
			}
		}
		serviceScope.launch {
			combine(externalPlaybackManager.state, sessionManager.sessionIdentity) { state, identity -> state to identity }
			.distinctUntilChanged { previous, next ->
				previous.first.activeTarget == next.first.activeTarget && previous.first.connectionState == next.first.connectionState &&
					previous.first.currentItemId == next.first.currentItemId && previous.first.queueIndex == next.first.queueIndex &&
					previous.first.isPlaying == next.first.isPlaying && previous.second == next.second
			}.collect { refreshDiscordPresence(player) }
		}
	}

	private fun refreshDiscordPresence(player: Player) {
		if (!discordPresence.isSupported || !preferenceManager.discordPresenceEnabled) return
		if (sessionManager.sessionNamespace.isEmpty()) return discordPresence.clear()
		val remote = externalPlaybackManager.state.value
		val playingLocally = remote.activeTarget is PlaybackTarget.Local
		val metadata = if (playingLocally) {
			if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) return discordPresence.clear()
			player.mediaMetadata
		} else {
			if (remote.connectionState != TargetConnectionState.CONNECTED) return discordPresence.clear()
			val index = remote.queueIndex ?: return discordPresence.clear()
			if (index !in 0 until player.mediaItemCount) return discordPresence.clear()
			val item = player.getMediaItemAt(index)
			if (item.mediaId != remote.currentItemId) return discordPresence.clear()
			item.mediaMetadata
		}
		val duration = if (playingLocally) player.duration.takeIf { it > 0L } else metadata.durationMs
		discordPresence.update(
			title = metadata.title?.toString().orEmpty(),
			artist = metadata.artist?.toString(),
			album = metadata.albumTitle?.toString(),
			playing = if (playingLocally) player.isPlaying else remote.isPlaying,
			positionMs = if (playingLocally) player.currentPosition else remote.remotePositionMs,
			durationMs = duration
		)
	}

	private fun updatePrebuffer(player: Player, scheduleHealthCheck: Boolean = true) {
		val namespace = sessionManager.sessionNamespace
		if (namespace.isEmpty()) return
		val nextIndex = player.nextMediaItemIndex
		val next = nextIndex.takeIf { it != C.INDEX_UNSET && it != player.currentMediaItemIndex }
			?.let(player::getMediaItemAt)
		val local = next?.localConfiguration
		val key = local?.customCacheKey?.takeIf { it.startsWith("v2:$namespace:") }
		val candidate = if (next != null && local != null && key != null) {
			PrebufferCandidate(next.mediaId, local.uri.toString(), key, namespace)
		} else null
		val bufferedAheadMs = player.bufferedPosition - player.currentPosition
		if (scheduleHealthCheck && player.isPlaying && bufferedAheadMs < PREBUFFER_MIN_CURRENT_BUFFER_MS && prebufferHealthCheckJob?.isActive != true) {
			prebufferHealthCheckJob = serviceScope.launch {
				delay(PREBUFFER_RECHECK_MS)
				prebufferHealthCheckJob = null
				updatePrebuffer(player, scheduleHealthCheck = false)
			}
		} else if (!player.isPlaying) {
			prebufferHealthCheckJob?.cancel()
			prebufferHealthCheckJob = null
		}
		prebufferManager?.updatePlaybackContext(
			PrebufferContext(
				candidate = candidate,
				enabled = preferenceManager.preloadNextTrack,
				online = connectivityManager.isOnline.value,
				localPlayback = externalPlaybackManager.state.value.activeTarget is PlaybackTarget.Local,
				currentPlaybackHealthy = player.isPlaying && bufferedAheadMs >= PREBUFFER_MIN_CURRENT_BUFFER_MS
			)
		)
	}

	override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
		return mediaSession
	}

	override fun onTaskRemoved(rootIntent: Intent?) {
		// Stop playback and let the system tear the service down. Calling
		// onDestroy() directly here double-dispatches the LifecycleService
		// state and crashes with "State is 'DESTROYED' and cannot be moved
		// to CREATED" when the framework then calls onDestroy() again.
		mediaSession?.player?.run {
			pause()
			stop()
		}
		stopSelf()
	}

	override fun onDestroy() {
		removeSessionHook?.invoke()
		removeSessionHook = null
		prebufferManager?.cancel()
		equalizerController.detach()
		scrobbleManager?.release()
		serviceScope.cancel()
		discordPresence.clear()
		stopForeground(STOP_FOREGROUND_REMOVE)
		mediaSession?.run {
			player.stop()
			player.release()
			release()
		}
		super.onDestroy()
		mediaSession = null
	}

	private fun checkPlaybackNamespace(cacheKey: String?) {
		val namespace = sessionManager.sessionNamespace
		if (namespace.isEmpty() || (cacheKey?.startsWith("v2:") == true && !cacheKey.startsWith("v2:$namespace:"))) {
			throw IOException("Playback session changed")
		}
	}

	inner class MediaSessionCallback(private val player: ExoPlayer) : MediaLibrarySession.Callback {
		private fun androidAutoSettings() = AndroidAutoSettings(
			showAlbums = preferenceManager.androidAutoShowAlbums,
			showArtists = preferenceManager.androidAutoShowArtists,
			showPlaylists = preferenceManager.androidAutoShowPlaylists,
			showSongs = preferenceManager.androidAutoShowSongs,
			showRecentlyAdded = preferenceManager.androidAutoShowRecentlyAdded,
			showRandomTracks = preferenceManager.androidAutoShowRandomTracks,
			itemsPerSection = preferenceManager.androidAutoItemsPerSection.validAndroidAutoLimit()
		)
		override fun onConnect(
			session: MediaSession,
			controller: MediaSession.ControllerInfo
		): MediaSession.ConnectionResult {
			val allowed = controller.isTrusted ||
				controller.packageName == packageName ||
				controller.packageName == MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME
			if (!allowed) return MediaSession.ConnectionResult.reject()
			val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
				.buildUpon()
				.add(SessionCommand(COMMAND_SHUFFLE, Bundle.EMPTY))
				.add(SessionCommand(COMMAND_REPEAT, Bundle.EMPTY))
				.build()

			return MediaSession.ConnectionResult.accept(
				sessionCommands,
				MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
			)
		}

		@Suppress("DEPRECATION")
		override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo, playerCommand: Int): Int {
			if (!queueMutationAllowed(externalPlaybackManager.state.value.activeTarget) && playerCommand in localOnlyPlayerCommands) {
				return SessionResult.RESULT_ERROR_INVALID_STATE
			}
			return SessionResult.RESULT_SUCCESS
		}

		override fun onCustomCommand(
			session: MediaSession,
			controller: MediaSession.ControllerInfo,
			customCommand: SessionCommand,
			args: Bundle
		): ListenableFuture<SessionResult> {
			if (!queueMutationAllowed(externalPlaybackManager.state.value.activeTarget)) {
				return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
			}
			when (customCommand.customAction) {
				COMMAND_SHUFFLE -> {
					player.shuffleModeEnabled = !player.shuffleModeEnabled
				}

				COMMAND_REPEAT -> {
					player.repeatMode = when (player.repeatMode) {
						Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
						Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
						else -> Player.REPEAT_MODE_OFF
					}
				}
			}

			return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
		}

		override fun onGetLibraryRoot(
			session: MediaLibrarySession,
			browser: MediaSession.ControllerInfo,
			params: LibraryParams?
		): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
			LibraryResult.ofItem(browsableItem(ROOT_ID, "Mizu"), params)
		)

		override fun onGetChildren(
			session: MediaLibrarySession,
			browser: MediaSession.ControllerInfo,
			parentId: String,
			page: Int,
			pageSize: Int,
			params: LibraryParams?
		): ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> {
			return libraryRequest(params) { identity, api ->
				val safePage = page.coerceAtLeast(0)
				val settings = androidAutoSettings()
				val safePageSize = pageSize.coerceIn(1, settings.itemsPerSection)
				val offset = (safePage.toLong() * safePageSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
				val items = when {
					parentId == ROOT_ID -> settings.enabledSections().map { section -> when (section) {
						AndroidAutoSection.ALBUMS -> browsableItem(ALBUMS_ID, resourceProvider.autoAlbums)
						AndroidAutoSection.ARTISTS -> browsableItem(ARTISTS_ID, "Artists")
						AndroidAutoSection.PLAYLISTS -> browsableItem(PLAYLISTS_ID, resourceProvider.autoPlaylists)
						AndroidAutoSection.SONGS -> browsableItem(SONGS_ID, resourceProvider.autoSongs)
						AndroidAutoSection.RECENTLY_ADDED -> browsableItem(RECENT_ID, "Recently added")
						AndroidAutoSection.RANDOM_TRACKS -> browsableItem(RANDOM_ID, "Random tracks")
					} }
					parentId == ALBUMS_ID -> albumDao.getAlbumsPage(safePageSize, offset).map {
						browsableItem("album:${it.album.albumId}", it.album.name, it.album.artistName)
					}
					parentId == PLAYLISTS_ID -> playlistDao.getPlaylistsPage(safePageSize, offset).map {
						browsableItem("playlist:${it.playlist.playlistId}", it.playlist.name)
					}
					parentId == ARTISTS_ID -> artistDao.getArtistsPage(safePageSize, offset).map {
						browsableItem("artist:${it.artistId}", it.name)
					}
					parentId == SONGS_ID -> songDao.getSongsPage(safePageSize, offset).map { playableItem(it, identity, api) }
					parentId == RECENT_ID -> songDao.getRecentlyAddedPage(safePageSize, offset).map { playableItem(it, identity, api) }
					parentId == RANDOM_ID -> if (safePage == 0) songDao.getRandomSongs(safePageSize).map { playableItem(it, identity, api) } else emptyList()
					parentId.startsWith("artist:") -> songDao.getSongsByArtistPage(parentId.removePrefix("artist:"), safePageSize, offset).map { playableItem(it, identity, api) }
					parentId.startsWith("album:") -> albumDao.getAlbumById(parentId.removePrefix("album:"))
						?.songs.orEmpty().map { playableItem(it, identity, api) }
					parentId.startsWith("playlist:") -> playlistDao.getPlaylistById(parentId.removePrefix("playlist:"))
						?.songs.orEmpty().map { playableItem(it.song, identity, api) }
					else -> return@libraryRequest LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE, params)
				}
				val pagedItems = if (parentId == ROOT_ID || parentId.startsWith("album:") || parentId.startsWith("playlist:")) {
					val from = offset.coerceAtMost(items.size)
					val to = from + minOf(safePageSize, items.size - from)
					items.subList(from, to)
				} else items
				LibraryResult.ofItemList(pagedItems, params)
			}
		}

		override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
			if (query.isBlank()) return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE, params))
			return libraryRequest(params) { _, _ ->
				val count = songDao.searchSongs(query.trim(), androidAutoSettings().itemsPerSection).size
				session.notifySearchResultChanged(browser, query, count, params)
				LibraryResult.ofVoid(params)
			}
		}

		override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> =
			libraryRequest(params) { identity, api ->
				val limit = pageSize.coerceIn(1, androidAutoSettings().itemsPerSection)
				val all = songDao.searchSongs(query.trim(), androidAutoSettings().itemsPerSection)
				val from = (page.coerceAtLeast(0).toLong() * limit).coerceAtMost(all.size.toLong()).toInt()
				val to = from + minOf(limit, all.size - from)
				LibraryResult.ofItemList(all.subList(from, to).map { playableItem(it, identity, api) }, params)
			}

		private fun <T : Any> libraryRequest(
			params: LibraryParams?,
			block: suspend (SessionIdentity, MusicServerApi) -> LibraryResult<T>
		): ListenableFuture<LibraryResult<T>> {
			val identity = sessionManager.sessionIdentity.value
			if (identity.namespace.isEmpty()) return Futures.immediateFuture(LibraryResult.ofError<T>(LibraryResult.RESULT_ERROR_IO, params))
			val future = SettableFuture.create<LibraryResult<T>>()
			val job = serviceScope.launch {
				try {
					val result = sessionManager.withSession(identity) { block(identity, it) }
					if (sessionManager.sessionIdentity.value == identity) future.set(result)
					else future.cancel(false)
				} catch (error: CancellationException) {
					future.cancel(false)
					throw error
				} catch (error: Exception) {
					Logger.e("PlaybackService", "Failed to browse media library", error)
					future.set(LibraryResult.ofError<T>(LibraryResult.RESULT_ERROR_IO, params))
				}
			}
			job.invokeOnCompletion { if (!future.isDone) future.cancel(false) }
			future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
			return future
		}

		override fun onSetMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
			if (!queueMutationAllowed(externalPlaybackManager.state.value.activeTarget)) {
				return Futures.immediateFailedFuture(IOException("Local queue is unavailable while casting"))
			}
			val identity = sessionManager.sessionIdentity.value
			val namespace = identity.namespace
			if (namespace.isEmpty()) return Futures.immediateFailedFuture(IOException("Playback session ended"))
			val query = mediaItems.firstOrNull()?.requestMetadata?.searchQuery
			if (query.isNullOrBlank()) return try {
				mediaItems.forEach { checkPlaybackNamespace(it.localConfiguration?.customCacheKey) }
				Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs))
			} catch (error: IOException) {
				Futures.immediateFailedFuture(error)
			}
			val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
			serviceScope.launch {
				try {
					val items = sessionManager.withSession(identity) { api ->
						val result = songDao.searchSongs(query, 1).firstOrNull()?.let { playableItem(it, identity, api) }
						MediaSession.MediaItemsWithStartPosition(result?.let(::listOf).orEmpty(), 0, 0)
					}
					if (sessionManager.sessionIdentity.value != identity || !queueMutationAllowed(externalPlaybackManager.state.value.activeTarget)) {
						future.cancel(false)
					} else future.set(items)
				} catch (error: CancellationException) {
					future.cancel(false)
					throw error
				} catch (error: Exception) {
					future.setException(error)
				}
			}
			return future
		}

		override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> =
			try {
				if (!queueMutationAllowed(externalPlaybackManager.state.value.activeTarget)) throw IOException("Local queue is unavailable while casting")
				mediaItems.forEach { checkPlaybackNamespace(it.localConfiguration?.customCacheKey) }
				super.onAddMediaItems(session, controller, mediaItems)
			} catch (error: IOException) {
				Futures.immediateFailedFuture(error)
			}

		private fun browsableItem(id: String, title: String, subtitle: String? = null) =
			MediaItem.Builder().setMediaId(id).setMediaMetadata(
				MediaMetadata.Builder().setTitle(title).setArtist(subtitle)
					.setIsBrowsable(true).setIsPlayable(false).build()
			).build()

		private fun playableItem(song: SongEntity, identity: SessionIdentity, api: MusicServerApi): MediaItem {
			val namespace = identity.namespace
			val id = song.songId
			val local = downloadManager.getDownloadedFilePath(id)?.let { PlaybackMediaSource(File(it).toUri().toString(), null) }
			val preferred = playbackMediaSource(namespace, id, api.getStreamUrl(id), null, null)
			val source = local ?: if (connectivityManager.isOnline.value) preferred else {
				selectOfflineSource(preferred, playbackCacheManager.completeCacheKey(namespace, id, preferred.cacheKey.orEmpty())) { variant ->
					val uri = api.getStreamUrl(id, variant.maxBitRate ?: 0, variant.format)
					playbackMediaSource(namespace, id, uri, variant.maxBitRate, variant.format)
				}
			}
			return MediaItem.Builder()
				.setMediaId(id)
				.setPlaybackSource(source)
				.setMediaMetadata(
					MediaMetadata.Builder().setTitle(song.title).setArtist(song.artistName)
						.setAlbumTitle(song.albumTitle)
						.setArtworkUri(song.coverArtId?.let { api.getCoverArtUrl(it, size = "${preferenceManager.coverArtQuality.value}").toUri() })
						.setIsBrowsable(false).setIsPlayable(true).build()
				).build()
		}
	}

	companion object {
		const val COMMAND_SHUFFLE = "COMMAND_SHUFFLE"
		const val COMMAND_REPEAT = "COMMAND_REPEAT"
		const val ROOT_ID = "mizu:root"
		const val ALBUMS_ID = "mizu:albums"
		const val PLAYLISTS_ID = "mizu:playlists"
		const val SONGS_ID = "mizu:songs"
		const val ARTISTS_ID = "mizu:artists"
		const val RECENT_ID = "mizu:recent"
		const val RANDOM_ID = "mizu:random"
		const val PREBUFFER_MIN_CURRENT_BUFFER_MS = 15_000L
		const val PREBUFFER_RECHECK_MS = 3_000L
		private val localOnlyPlayerCommands = setOf(
			Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
			Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
			Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_SET_SPEED_AND_PITCH,
			Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
			Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
			Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
			Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
		)

		fun makeShuffleButton(enabled: Boolean): CommandButton {
			val icon = if (enabled) {
				CommandButton.ICON_SHUFFLE_ON
			} else {
				CommandButton.ICON_SHUFFLE_OFF
			}
			return CommandButton.Builder(icon)
				.setDisplayName("Shuffle")
				.setSessionCommand(SessionCommand(COMMAND_SHUFFLE, Bundle.EMPTY))
				.build()
		}

		fun makeRepeatButton(mode: Int): CommandButton {
			val icon = when (mode) {
				Player.REPEAT_MODE_OFF -> CommandButton.ICON_REPEAT_OFF
				Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL
				else -> CommandButton.ICON_REPEAT_ONE
			}
			return CommandButton.Builder(icon)
				.setDisplayName("Repeat")
				.setSessionCommand(SessionCommand(COMMAND_REPEAT, Bundle.EMPTY))
				.build()
		}

		fun makeButtons(player: Player) = listOf(
			makeShuffleButton(player.shuffleModeEnabled),
			makeRepeatButton(player.repeatMode)
		)

		fun newSessionToken(context: Context): SessionToken {
			return SessionToken(context, ComponentName(context, PlaybackService::class.java))
		}
	}
}

class AndroidMediaPlayerViewModel(
	stateRepository: PlayerStateRepository,
	downloadManager: DownloadManager,
	connectivityManager: ConnectivityManager,
	preferenceManager: PreferenceManager,
	private val application: Application,
	private val albumDao: AlbumDao,
	private val platformContext: CoilPlatformContext,
	private val sessionManager: SessionManager,
	private val snackBarManager: SnackBarManager,
	private val playbackCacheManager: AndroidPlaybackCacheManager,
	val externalPlaybackManager: ExternalPlaybackManager
) : MediaPlayerViewModel(
	stateRepository = stateRepository,
	connectivityManager = connectivityManager,
	downloadManager = downloadManager,
	preferenceManager = preferenceManager
) {
	private var controller: MediaController? = null
	private var consecutivePlaybackErrors = 0
	private var controllerFuture: ListenableFuture<MediaController>? = null

	private var loadingCollectionId: String? = null

	private var progressJob: Job? = null
	private val controllerReady = CompletableDeferred<MediaController>()
	private val queueCommands = Mutex()
	private val removeSessionHook = sessionManager.addBeforeSessionChange {
		withContext(Dispatchers.Main.immediate) {
			progressJob?.cancel()
			loadingCollectionId = null
			consecutivePlaybackErrors = 0
			controller?.stopAndClear()
			_uiState.value = PlayerUiState(isPaused = true)
		}
		externalPlaybackManager.stopForSessionChange()
	}

	init {
		(externalPlaybackManager as? DefaultExternalPlaybackManager)?.attachLocalBridge(object : LocalPlaybackBridge {
			override fun snapshot(): LocalPlaybackSnapshot? {
				if (sessionManager.sessionNamespace.isEmpty()) return null
				val state = uiState.value
				val item = state.currentSong ?: return null
				val tracks = state.queue.map(::remoteTrack)
				return LocalPlaybackSnapshot(remoteTrack(item), tracks, state.currentIndex, controller?.currentPosition ?: 0, !state.isPaused).normalized()
			}
			override suspend fun pauseLocal() = withContext(Dispatchers.Main) { controller?.pause() ?: Unit }
			override suspend fun restoreLocal(snapshot: LocalPlaybackSnapshot, positionMs: Long) = withContext(Dispatchers.Main) {
				if (sessionManager.sessionNamespace.isEmpty()) return@withContext
				controller?.seekTo(snapshot.index, positionMs)
				if (snapshot.wasPlaying) controller?.play() else controller?.pause()
				Unit
			}
		})
		viewModelScope.launch {
			externalPlaybackManager.state.collect { remote ->
				if (sessionManager.sessionNamespace.isEmpty()) return@collect
				if (remote.activeTarget is PlaybackTarget.Local) {
					updatePlaybackState()
					if (controller?.isPlaying == true && progressJob?.isActive != true) startProgressLoop()
					return@collect
				}
				_uiState.update { state ->
					val current = remote.currentItemId
					val index = remote.queueIndex?.takeIf { it in state.queue.indices && (current == null || state.queue[it].id == current) }
						?: state.queue.indexOfFirst { it.id == current }.takeIf { it >= 0 }
						?: state.currentIndex
					val song = state.queue.getOrNull(index)
					val positionMs = remote.remotePositionMs.coerceAtLeast(0)
					state.copy(
						isPaused = !remote.isPlaying,
						isLoading = remote.connectionState == chaynik.mizu.domain.models.TargetConnectionState.CONNECTING,
						progress = miniPlayerProgressFraction(positionMs, song?.duration?.inWholeMilliseconds ?: 0L),
						currentPositionMs = positionMs,
						currentIndex = index,
						currentSong = song
					)
				}
			}
		}
		connectToService()
		startPlaybackPersistence(sessionManager.sessionIdentity)
	}

	private fun remoteTrack(song: DomainSong) = RemoteTrack(
		song.id, song.title, song.artistName, song.albumTitle,
		song.coverArtId?.let(sessionManager::getCoverArtUrl), song.duration.inWholeMilliseconds, song.mimeType
	)

	private fun connectToService() {
		val sessionToken = PlaybackService.newSessionToken(application)
		val future = MediaController.Builder(application, sessionToken).buildAsync()
		controllerFuture = future
		future.addListener({
			viewModelScope.launch {
				val player = try {
					future.get()
				} catch (error: Exception) {
					controllerReady.completeExceptionally(error)
					Logger.e("MediaPlayer", "Failed to connect to playback service", error)
					return@launch
				}
				controller = player
				setupController()
				controllerReady.complete(player)
			}
		}, MoreExecutors.directExecutor())
	}

	private fun streamSource(id: String, namespace: String, variant: PlaybackCacheVariant? = null): PlaybackMediaSource {
		val isCellular = connectivityManager.isCellular.value
		val bitrate = (if (variant != null) variant.maxBitRate ?: 0 else if (preferenceManager.isAdvancedTranscodingActive) {
			if (isCellular) preferenceManager.customMaxBitrateCellular else preferenceManager.customMaxBitrateWifi
		} else {
			if (isCellular) preferenceManager.streamingQualityCellular.bitrateAndroid else preferenceManager.streamingQualityWifi.bitrateAndroid
		}).coerceIn(0, MAX_PLAYBACK_BITRATE_KBPS)
		val container = if (variant != null) variant.format else if (preferenceManager.isAdvancedTranscodingActive) {
			if (isCellular) preferenceManager.customFormatCellular else preferenceManager.customFormatWifi
		} else {
			if (isCellular) preferenceManager.streamingQualityCellular.containerAndroid else preferenceManager.streamingQualityWifi.containerAndroid
		}
		val format = normalizePlaybackFormat(container)
		val uri = sessionManager.api.getStreamUrl(id, bitrate, format)
		val streamUri = if (sessionManager.serverType == ServerType.SUBSONIC) {
			uri.toUri().buildUpon().appendQueryParameter("estimateContentLength", "true").build().toString()
		} else uri
		return playbackMediaSource(namespace, id, streamUri, bitrate, format)
	}

	private fun setupController() {
		viewModelScope.launch {
			controller?.apply {
				addListener(object : Player.Listener {
					override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
						updatePlaybackState()
						logPlaybackTimelineSnapshot("transition(reason=$reason)")
						if (isLocalSessionActive()) skipUnavailableSong()
					}

					override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updatePlaybackState()

					override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) =
						updatePlaybackState()

					override fun onIsPlayingChanged(isPlaying: Boolean) {
						if (!isPlaying) progressJob?.cancel()
						if (isPlaying && isLocalSessionActive()) {
							consecutivePlaybackErrors = 0
							startProgressLoop()
						}
						val intent =
							Intent("${application.packageName}.NOW_PLAYING_UPDATED").apply {
								setPackage(application.packageName)
								putExtra("isPlaying", isPlaying)
								putExtra(
									"title",
									_uiState.value.currentSong?.title ?: "Unknown song"
								)
								putExtra(
									"artist",
									_uiState.value.currentSong?.artistName ?: "Unknown artist"
								)
								putExtra(
									"artUrl",
									_uiState.value.currentSong?.coverArtId?.let {
										sessionManager.getCoverArtUrl(it)
									})
							}

						application.sendBroadcast(intent)
						updatePlaybackState()
					}

					override fun onPlaybackStateChanged(playbackState: Int) {
						if (!isLocalSessionActive()) return
						_uiState.update { it.copy(isLoading = playbackState == Player.STATE_BUFFERING) }
						if (playbackState == Player.STATE_ENDED) {
							controller?.let { restartShuffleCycle(it, autoPlay = true) }
						}
						updatePlaybackState()
					}

					override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
						_uiState.update { it.copy(isShuffleEnabled = shuffleModeEnabled) }
					}

					override fun onRepeatModeChanged(repeatMode: Int) {
						_uiState.update { it.copy(repeatMode = repeatMode) }
					}

					override fun onPlayerError(error: PlaybackException) {
						if (!isLocalSessionActive()) return
						// a failed item leaves the player in STATE_IDLE and playback never
						// advances on its own, so log it and move on to the next item
						val player = controller ?: return
						if (!connectivityManager.isOnline.value) {
							val failedItem = player.currentMediaItem ?: return
							launchQueueCommand { current, _ ->
								if (current.currentMediaItem != failedItem) return@launchQueueCommand
								if (refreshCurrentSource(current, recoverOffline = true)) {
									current.prepare()
									current.play()
								} else {
									current.pause()
									snackBarManager.notify(Res.string.notice_playback_command_failed)
								}
							}
							return
						}
						consecutivePlaybackErrors++
						Logger.e("MediaPlayer", "playback error ${error.errorCodeName} (#$consecutivePlaybackErrors in a row)", error)
						// every item failing in a row (e.g. offline) -> stop instead of spinning
						if (consecutivePlaybackErrors > player.mediaItemCount.coerceAtLeast(1)) {
							consecutivePlaybackErrors = 0
							return
						}
						player.prepare()
						if (player.hasNextMediaItem()) {
							player.seekToNextMediaItem()
						} else {
							restartShuffleCycle(player, autoPlay = true)
						}
						player.play()
					}

					override fun onTracksChanged(tracks: Tracks) {
						if (isLocalSessionActive()) updatePlaybackProperties(tracks)
					}

					override fun onTimelineChanged(timeline: Timeline, reason: Int) {
						updatePlaybackState()
					}
				})
				updatePlaybackState()
				updatePlaybackProperties(currentTracks)

				combine(
					downloadManager.downloadedSongs,
					connectivityManager.isCellular,
					snapshotFlow { preferenceManager.streamingQualityWifi },
					snapshotFlow { preferenceManager.streamingQualityCellular },
					snapshotFlow { preferenceManager.isAdvancedTranscodingActive },
					snapshotFlow { preferenceManager.customMaxBitrateWifi },
					snapshotFlow { preferenceManager.customMaxBitrateCellular },
					snapshotFlow { preferenceManager.customFormatWifi },
					snapshotFlow { preferenceManager.customFormatCellular },
					connectivityManager.isOnline,
					playbackCacheManager.fullyCachedSongIds
				) { Unit }.collect {
					val namespace = sessionManager.sessionNamespace
					if (namespace.isEmpty()) return@collect
					val player = controller ?: return@collect
					try {
						externalPlaybackManager.runLocalPlayback {
							val replacements = (0 until player.mediaItemCount).mapNotNull { i ->
								if (i == player.currentMediaItemIndex) return@mapNotNull null
								val item = player.getMediaItemAt(i)
								if (item.mediaId.startsWith("radio_")) return@mapNotNull null
								val previous = item.localConfiguration?.let { PlaybackMediaSource(it.uri.toString(), it.customCacheKey) }
								songSource(item.mediaId, namespace).replacementFor(previous)?.let { source ->
									i to item.buildUpon().setPlaybackSource(source).build()
								}
							}
							replacements.forEach { (i, item) -> player.replaceMediaItem(i, item) }
						}
					} catch (error: CancellationException) {
						throw error
					} catch (error: Exception) {
						Logger.e("MediaPlayer", "Could not refresh queued sources", error)
						snackBarManager.notify(Res.string.notice_playback_command_failed)
					}
				}
			}
		}
	}

	/**
	 * strategically skip around in the queue until the
	 * current song is available while avoiding infinite
	 * loops
	 *
	 * this **INTENTIONALLY** does not check for if the song
	 * is not downloaded and if the device is offline
	 *
	 * this used to check for that but because there have
	 * been cases where the device is falsely identified
	 * as being offline that's no longer the case, so we
	 * just try to play the song anyway
	 */
	private fun skipUnavailableSong() {
		val currentSong = _uiState.value.currentSong ?: return
		if (!isExplicit(currentSong)) return
		Logger.i("MediaPlayer", "trying to skip unavailable song")
		val player = controller ?: return

		// nothing playable anywhere -> stop instead of looping forever
		if (_uiState.value.queue.none { !isExplicit(it) }) {
			Logger.i("MediaPlayer", "pausing because this song is unavailable and there isn't anything to skip to")
			player.pause()
			return
		}

		// follow the player's own order (respects shuffle); queue indices
		// are in original order and don't match the shuffled timeline.
		// each transition re-enters this function until a playable song is hit
		if (player.hasNextMediaItem()) {
			player.seekToNextMediaItem()
		} else if (!restartShuffleCycle(player, autoPlay = player.playWhenReady)) {
			Logger.i("MediaPlayer", "skipping and pausing because the last song in the queue was unavailable")
			val firstPlayable = (0 until player.mediaItemCount).firstOrNull { i ->
				_uiState.value.queue.getOrNull(i)?.let { !isExplicit(it) } == true
			}
			if (firstPlayable != null) player.seekTo(firstPlayable, 0L)
			player.pause()
		}
	}

	private fun refreshCurrentCollection(albumId: String) {
		if (loadingCollectionId == albumId) return
		val identity = sessionManager.sessionIdentity.value
		if (identity.namespace.isEmpty()) return
		loadingCollectionId = albumId
		viewModelScope.launch {
			try {
				val album = albumDao.getAlbumById(albumId)?.toDomainModel()
				if (sessionManager.sessionIdentity.value == identity && _uiState.value.currentSong?.albumId == albumId) {
					_uiState.update { it.copy(currentCollection = album) }
				}
			} catch (error: CancellationException) {
				throw error
			} catch (error: Exception) {
				Logger.e("MediaPlayer", "Failed to load current album", error)
			} finally {
				if (sessionManager.sessionIdentity.value == identity && loadingCollectionId == albumId) loadingCollectionId = null
			}
		}
	}

	private fun launchQueueCommand(action: suspend (MediaController, String) -> Unit) {
		val identity = sessionManager.sessionIdentity.value
		if (identity.namespace.isEmpty()) return
		if (!queueMutationAllowed(externalPlaybackManager.state.value.activeTarget)) {
			snackBarManager.notify(Res.string.notice_cast_queue_locked)
			return
		}
		viewModelScope.launch {
			try {
				queueCommands.withLock {
					val player = controllerReady.await()
					sessionManager.withSession(identity) {
						val applied = externalPlaybackManager.runLocalPlayback { action(player, identity.namespace) }
						if (!applied) snackBarManager.notify(Res.string.notice_cast_queue_locked)
					}
				}
			} catch (error: CancellationException) {
				throw error
			} catch (error: Exception) {
				Logger.e("MediaPlayer", "Queue command failed", error)
				snackBarManager.notify(Res.string.notice_playback_command_failed)
			}
		}
	}

	private fun launchPlaybackCommand(
		local: suspend (MediaController) -> Unit,
		remote: suspend () -> Unit
	) {
		val identity = sessionManager.sessionIdentity.value
		if (identity.namespace.isEmpty()) return
		viewModelScope.launch(Dispatchers.Main.immediate) {
			try {
				sessionManager.withSession(identity) {
					val applied = externalPlaybackManager.runLocalPlayback { controller?.let { local(it) } }
					if (!applied) remote()
				}
			} catch (error: CancellationException) {
				throw error
			} catch (error: Exception) {
				Logger.e("MediaPlayer", "Playback command failed", error)
				snackBarManager.notify(Res.string.notice_playback_command_failed)
			}
		}
	}

	private fun updatePlaybackState() {
		if (!isLocalSessionActive()) return
		val controller = controller ?: return
		val mediaId = controller.currentMediaItem?.mediaId ?: return
		val index = controller.currentMediaItemIndex
		val currentSong = timelineSongAt(index, mediaId, _uiState.value.queue) ?: return
		val positionMs = controller.currentPosition.coerceAtLeast(0)
		val durationMs = controller.duration.takeIf { it > 0 } ?: currentSong.duration.inWholeMilliseconds

		val albumId = currentSong.albumId
		val derivedCollection = _uiState.value.currentCollection?.takeIf { it.id == albumId }

		_uiState.update { state ->
			state.copy(
				currentIndex = index,
				currentSong = currentSong,
				currentCollection = derivedCollection,
				isPaused = !controller.playWhenReady,
				isShuffleEnabled = controller.shuffleModeEnabled,
				repeatMode = controller.repeatMode,
				progress = miniPlayerProgressFraction(positionMs, durationMs),
				currentPositionMs = positionMs
			)
		}
		if (derivedCollection == null && albumId != null) refreshCurrentCollection(albumId)
		applyReplayGain()
	}

	private fun logPlaybackTimelineSnapshot(event: String) {
		if (application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
		val player = controller ?: return
		val state = _uiState.value
		val mediaIndex = player.currentMediaItemIndex
		val previousIndex = player.previousMediaItemIndex
		val nextIndex = player.nextMediaItemIndex
		val lyrics = LyricsPlaybackDiagnostics.result
		Logger.i(
			"PlaybackTimeline",
			"$event Media3(index=$mediaIndex, mediaId=${player.currentMediaItem?.mediaId}, " +
				"count=${player.mediaItemCount}, hasPrevious=${player.hasPreviousMediaItem()}, " +
				"hasNext=${player.hasNextMediaItem()}, previousIndex=$previousIndex, nextIndex=$nextIndex, " +
				"shuffle=${player.shuffleModeEnabled}, repeat=${player.repeatMode}, playbackState=${player.playbackState}) " +
				"Mizu(currentSongId=${state.currentSong?.id}, currentIndex=${state.currentIndex}, " +
				"queueSize=${state.queue.size}, previousExpectedId=${state.queue.getOrNull(previousIndex)?.id}, " +
				"nextExpectedId=${state.queue.getOrNull(nextIndex)?.id}) " +
				"Lyrics(requestedSongId=${LyricsPlaybackDiagnostics.requestedSongId}, " +
				"loadedSongId=${LyricsPlaybackDiagnostics.loadedSongId}, source=${lyrics?.providerName}, " +
				"type=${lyrics?.type}, lines=${lyrics?.lines?.size ?: 0}, " +
				"timedLines=${lyrics?.lines?.count { it.time != null } ?: 0})"
		)
	}

	private fun applyReplayGain() {
		if (preferenceManager.replayGainMode != ReplayGainMode.Off) {
			(_uiState.value.currentSong)?.replayGain?.let { replayGain ->
				controller?.volume = replayGain.effectiveGain(preferenceManager.replayGainMode)
			}
		} else {
			controller?.volume = 1f
		}
	}

	override suspend fun syncPlayerWithState(identity: SessionIdentity, state: PlayerUiState) {
		if (state.queue.isEmpty()) return
		val player = controllerReady.await()
		queueCommands.withLock {
			if (player.mediaItemCount != 0 || _uiState.value.queue.isNotEmpty()) return@withLock
			sessionManager.withSession(identity) {
				val files = downloadManager.getCurrentDownloads().mapNotNull { row ->
					row.filePath?.takeIf { row.status == DownloadStatus.DOWNLOADED }?.let { row.songId to it }
				}.toMap()
				val mediaItems = withContext(Dispatchers.Default) {
					state.queue.map { it.toMediaItem(identity.namespace, files[it.id]) }
				}
				if (sessionManager.sessionIdentity.value != identity || player.mediaItemCount != 0) return@withSession
				val index = state.currentIndex.takeIf { it in mediaItems.indices } ?: 0
				val positionMs = if (index == state.currentIndex) state.currentPositionMs.coerceAtLeast(0L) else 0L
				_uiState.value = state.withQueue(state.queue, index).copy(currentPositionMs = positionMs)
				player.pause()
				player.shuffleModeEnabled = state.isShuffleEnabled
				player.repeatMode = state.repeatMode
				player.playbackParameters = PlaybackParameters(state.playbackSpeed)
				player.setMediaItems(mediaItems, index, positionMs)
				player.prepare()
			}
		}
	}

	private fun isLocalSessionActive(): Boolean = sessionManager.sessionNamespace.isNotEmpty() &&
		externalPlaybackManager.state.value.activeTarget is PlaybackTarget.Local

	private fun startProgressLoop() {
		progressJob?.cancel()
		progressJob = viewModelScope.launch {
			while (controller?.isPlaying == true && isLocalSessionActive()) {
				val player = controller ?: break
				val positionMs = player.currentPosition.coerceAtLeast(0)
				val state = _uiState.value
				if (player.currentMediaItem?.mediaId == state.currentSong?.id && player.currentMediaItemIndex == state.currentIndex) {
					val durationMs = player.duration.takeIf { it > 0 } ?: state.currentSong?.duration?.inWholeMilliseconds ?: 0L
					_uiState.value = state.copy(
						progress = miniPlayerProgressFraction(positionMs, durationMs),
						currentPositionMs = positionMs
					)
				}
				delay(200.milliseconds)
			}
		}
	}

	@OptIn(UnstableApi::class)
	private fun updatePlaybackProperties(tracks: Tracks) {
		val audioGroup =
			tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
		if (audioGroup != null) {
			for (i in 0 until audioGroup.length) {
				if (audioGroup.isTrackSelected(i)) {
					val format = audioGroup.getTrackFormat(i)
					Logger.i("MediaPlayer", "Active Track Format: $format")
					_uiState.update { state ->
						state.copy(
							playbackBitrate = format.bitrate.takeIf { it > 0 },
							playbackSampleRate = format.sampleRate.takeIf { it > 0 },
							playbackMimeType = format.sampleMimeType
						)
					}
					break
				}
			}
		}
	}

	override fun playNow(song: DomainSong) = playNow(listOf(song), 0)

	override fun playNow(collection: DomainSongCollection, startIndex: Int) = playNow(
		if (collection is DomainAlbum) collection.songs.sortedWith(compareBy({ it.discNumber }, { it.trackNumber })) else collection.songs,
		startIndex
	)

	override fun playNow(songs: List<DomainSong>, startIndex: Int) {
		if (songs.isEmpty()) return
		launchQueueCommand { player, namespace ->
			val items = withContext(Dispatchers.Default) { songs.map { it.toMediaItem(namespace) } }
			val index = startIndex.coerceIn(items.indices)
			player.setMediaItems(items, index, 0L)
			_uiState.update { it.withQueue(songs, index, resetPosition = true) }
			player.prepare()
			player.play()
		}
	}

	override fun addToQueueSingle(song: DomainSong, notify: Boolean) = addToQueue(listOf(song), notify)

	override fun addToQueue(collection: DomainSongCollection, notify: Boolean) {
		addToQueue(
			if (collection is DomainAlbum) collection.songs.sortedWith(
				compareBy(
					{ it.discNumber },
					{ it.trackNumber }
				)
			) else collection.songs,
			notify
		)
	}

	override fun addToQueue(songs: List<DomainSong>, notify: Boolean) {
		if (songs.isEmpty()) return
		launchQueueCommand { player, namespace ->
			val items = withContext(Dispatchers.Default) { songs.map { it.toMediaItem(namespace) } }
			_uiState.update { state -> state.withQueue(state.queue + songs, state.currentIndex.coerceAtLeast(0)) }
			player.addMediaItems(items)
			if (notify) snackBarManager.notifyAddedToQueue()
		}
	}

	override fun removeFromQueue(index: Int) {
		launchQueueCommand { player, _ ->
			val state = _uiState.value
			if (index !in state.queue.indices || index >= player.mediaItemCount) return@launchQueueCommand
			val newQueue = state.queue.toMutableList().apply { removeAt(index) }
			val newIndex = when {
				index < state.currentIndex -> state.currentIndex - 1
				index == state.currentIndex -> state.currentIndex.coerceAtMost(newQueue.lastIndex)
				else -> state.currentIndex
			}
			_uiState.value = state.withQueue(newQueue, newIndex, resetPosition = index == state.currentIndex)
			player.removeMediaItem(index)
		}
	}

	override fun moveQueueItem(fromIndex: Int, toIndex: Int) {
		launchQueueCommand { player, _ ->
			val state = _uiState.value
			if (fromIndex !in state.queue.indices || toIndex !in state.queue.indices ||
				maxOf(fromIndex, toIndex) >= player.mediaItemCount) return@launchQueueCommand
			val newQueue = state.queue.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
			val newIndex = when (state.currentIndex) {
				fromIndex -> toIndex
				in (fromIndex + 1)..toIndex -> state.currentIndex - 1
				in toIndex until fromIndex -> state.currentIndex + 1
				else -> state.currentIndex
			}
			_uiState.value = state.withQueue(newQueue, newIndex)
			player.moveMediaItem(fromIndex, toIndex)
		}
	}

	override fun clearQueue() {
		launchQueueCommand { player, _ ->
			_uiState.update { it.withQueue(emptyList(), -1, resetPosition = true) }
			player.clearMediaItems()
		}
	}

	override fun playAt(index: Int, autoPlay: Boolean) {
		launchQueueCommand { player, namespace ->
			if (index !in 0 until player.mediaItemCount) return@launchQueueCommand
			val item = player.getMediaItemAt(index)
			if (!item.mediaId.startsWith("radio_")) {
				val source = songSource(item.mediaId, namespace)
				player.replaceMediaItem(index, item.buildUpon().setPlaybackSource(source).build())
			}
			player.seekTo(index, 0L)
			if (player.playbackState == Player.STATE_IDLE) player.prepare()
			if (autoPlay) player.play() else player.pause()
		}
	}

	override fun playNextSingle(song: DomainSong) = insertNext(listOf(song))

	override fun playNext(collection: DomainSongCollection) {
		val songs = if (collection is DomainAlbum) {
			collection.songs.sortedWith(compareBy({ it.discNumber }, { it.trackNumber }))
		} else collection.songs
		insertNext(songs)
	}

	private fun insertNext(songs: List<DomainSong>) {
		if (songs.isEmpty()) return
		launchQueueCommand { player, namespace ->
			val items = withContext(Dispatchers.Default) { songs.map { it.toMediaItem(namespace) } }
			val state = _uiState.value
			val index = (state.currentIndex + 1).coerceIn(0, state.queue.size)
			val newQueue = state.queue.take(index) + songs + state.queue.drop(index)
			_uiState.value = state.withQueue(newQueue, state.currentIndex.coerceAtLeast(0))
			player.addMediaItems(index, items)
			snackBarManager.notifyPlayNext()
		}
	}

	private fun PlayerUiState.withQueue(songs: List<DomainSong>, index: Int, resetPosition: Boolean = false): PlayerUiState {
		val track = songs.getOrNull(index)
		return copy(
			queue = songs,
			currentIndex = index,
			currentSong = track,
			currentCollection = currentCollection?.takeIf { it.id == track?.albumId },
			currentPositionMs = if (resetPosition) 0L else currentPositionMs,
			progress = if (resetPosition) 0f else progress
		)
	}

	override fun playRadio(radio: DomainRadio) {
		launchQueueCommand { player, _ ->
			val radioId = "radio_${radio.name.hashCode()}"

			val dummyRadioSong = DomainSong(
				id = radioId,
				title = radio.name,
				artistName = "Live Radio",
				albumId = null,
				albumTitle = "Live Stream",
				duration = Duration.ZERO,
				trackNumber = 1,
				coverArtId = radio.id,
				artistId = "",
				parentId = "",
				comment = null,
				discNumber = null,
				isrc = emptyList(),
				year = null,
				genre = null,
				genres = emptyList(),
				moods = emptyList(),
				bpm = null,
				contributors = emptyList(),
				playCount = 0,
				userRating = 0,
				averageRating = null,
				bitRate = null,
				bitDepth = null,
				sampleRate = null,
				audioChannelCount = null,
				replayGain = null,
				fileSize = 0,
				fileExtension = "",
				mimeType = "",
				filePath = radio.streamUrl,
				starredAt = null,
				musicBrainzId = null,
				explicitStatus = DomainExplicitStatus.Unknown
			)

			val metadata = MediaMetadata.Builder()
				.setTitle(radio.name)
				.setArtist("Live Radio")
				.setArtworkUri(sessionManager.getCoverArtUrl(radio.id).toUri())
				.setIsPlayable(true)
				.build()

			val mediaItem = MediaItem.Builder()
				.setUri(radio.streamUrl)
				.setMediaId("radio_${radio.name.hashCode()}")
				.setMediaMetadata(metadata)
				.setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
				.build()

			_uiState.update { it.withQueue(listOf(dummyRadioSong), 0, resetPosition = true).copy(isLoading = true) }
			player.stop()
			player.setMediaItem(mediaItem)
			player.prepare()
			player.play()
		}
	}

	override fun shufflePlay(collection: DomainSongCollection) {
		if (collection.songs.isEmpty()) return
		launchQueueCommand { player, namespace ->
			val (shuffledSongs, mediaItems) = withContext(Dispatchers.Default) {
				val songs = collection.songs.shuffled()
				songs to songs.map { it.toMediaItem(namespace) }
			}
			_uiState.update { it.withQueue(shuffledSongs, 0, resetPosition = true) }
			player.shuffleModeEnabled = false
			player.setMediaItems(mediaItems, 0, 0L)
			player.prepare()
			player.play()
		}
	}

	override fun pause() = launchPlaybackCommand(
		local = { it.pause() }, remote = { externalPlaybackManager.pause() }
	)

	override fun resume() = launchPlaybackCommand(
		local = { player ->
			refreshCurrentSource(player)
			if (player.playbackState == Player.STATE_IDLE) player.prepare()
			player.play()
		},
		remote = { externalPlaybackManager.play() }
	)

	private fun refreshCurrentSource(player: MediaController, recoverOffline: Boolean = false): Boolean {
		val item = player.currentMediaItem ?: return false
		if (item.mediaId.startsWith("radio_")) return false
		val namespace = sessionManager.sessionNamespace.takeIf { it.isNotEmpty() } ?: return false
		val old = item.localConfiguration?.let { PlaybackMediaSource(it.uri.toString(), it.customCacheKey) } ?: return false
		val localFile = downloadManager.getDownloadedFilePath(item.mediaId)
		val source = if (!recoverOffline || localFile != null) {
			songSource(item.mediaId, namespace, localFile).replacementFor(old)
		} else {
			val preferred = streamSource(item.mediaId, namespace)
			val key = preferred.cacheKey ?: return false
			offlineRecoverySource(old, preferred, playbackCacheManager.completeCacheKey(namespace, item.mediaId, key)) { variant ->
				streamSource(item.mediaId, namespace, variant)
			}
		} ?: return false
		val position = player.currentPosition.coerceAtLeast(0L)
		val index = player.currentMediaItemIndex
		player.replaceMediaItem(index, item.buildUpon().setPlaybackSource(source).build())
		player.seekTo(index, position)
		return true
	}

	override fun next() = launchPlaybackCommand(
		local = { player ->
			if (player.hasNextMediaItem()) player.seekToNextMediaItem()
			else restartShuffleCycle(player, autoPlay = player.playWhenReady)
		},
		remote = { externalPlaybackManager.next() }
	)

	/**
	 * with shuffle on and repeat off, media3 stops once every track has been
	 * played once. toggling shuffle off and on builds a fresh shuffle order
	 * (current item first), so we can keep going indefinitely.
	 */
	private fun restartShuffleCycle(player: MediaController, autoPlay: Boolean): Boolean {
		if (!player.shuffleModeEnabled || player.mediaItemCount <= 1) return false
		player.shuffleModeEnabled = false
		player.shuffleModeEnabled = true
		if (!player.hasNextMediaItem()) return false
		player.seekToNextMediaItem()
		if (player.playbackState == Player.STATE_ENDED) player.prepare()
		if (autoPlay) player.play()
		return true
	}

	override fun previous() = launchPlaybackCommand(
		local = { player ->
			logPlaybackTimelineSnapshot("previous-command")
			when (previousPlaybackAction(player.hasPreviousMediaItem())) {
				PreviousPlaybackAction.PreviousItem -> player.seekToPreviousMediaItem()
				PreviousPlaybackAction.RestartCurrent -> player.seekTo(0)
			}
		},
		remote = { externalPlaybackManager.previous() }
	)

	override fun toggleShuffle() {
		launchQueueCommand { player, _ -> player.shuffleModeEnabled = !player.shuffleModeEnabled }
	}

	override fun toggleRepeat() {
		launchQueueCommand { player, _ ->
			player.repeatMode = when (player.repeatMode) {
				Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
				Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
				else -> Player.REPEAT_MODE_OFF
			}
		}
	}

	override fun seek(normalized: Float) {
		if (!normalized.isFinite()) return
		val fraction = normalized.coerceIn(0f, 1f)
		launchPlaybackCommand(
			local = { player ->
				val duration = uiState.value.currentSong?.duration?.inWholeMilliseconds?.takeIf { it > 0L }
					?: player.duration.takeIf { it > 0L } ?: return@launchPlaybackCommand
				val target = (duration * fraction).toLong()
				player.seekTo(target)
				_uiState.update { it.copy(progress = fraction, currentPositionMs = target) }
			},
			remote = {
				val duration = uiState.value.currentSong?.duration?.inWholeMilliseconds ?: 0L
				if (duration > 0L) externalPlaybackManager.seekTo((duration * fraction).toLong())
			}
		)
	}

	override fun seekTo(position: Duration) {
		val requestedMs = position.inWholeMilliseconds.coerceAtLeast(0L)
		launchPlaybackCommand(
			local = { player ->
				val actualDuration = player.duration
				val targetMs = if (actualDuration > 0L) requestedMs.coerceAtMost(actualDuration) else requestedMs
				if (application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
					Logger.i("LyricsSeek", "mediaId=${player.currentMediaItem?.mediaId}, requestedMs=$requestedMs, targetMs=$targetMs, beforeMs=${player.currentPosition}")
				}
				player.seekTo(targetMs)
			},
			remote = { externalPlaybackManager.seekTo(requestedMs) }
		)
	}

	override fun debugLyricsTap(songId: String, lineIndex: Int, text: String, timestamp: Duration?, metadataDuration: Duration) {
		if (application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
		val player = controller
		Logger.i(
			"LyricsTap",
			"handlerReached=true songId=$songId mediaId=${player?.currentMediaItem?.mediaId} lineIndex=$lineIndex " +
				"timestampMs=${timestamp?.inWholeMilliseconds} metadataDurationMs=${metadataDuration.inWholeMilliseconds} " +
				"text=${text.take(80)}"
		)
	}

	override fun onCleared() {
		removeSessionHook()
		controllerFuture?.let(MediaController::releaseFuture)
		super.onCleared()
	}

	override fun setPlaybackSpeed(value: Float) {
		if (!value.isFinite() || value <= 0f) return
		launchQueueCommand { player, _ ->
			player.setPlaybackSpeed(value)
			_uiState.update { it.copy(playbackSpeed = value) }
		}
	}

	private fun songSource(id: String, namespace: String, localFile: String? = downloadManager.getDownloadedFilePath(id)): PlaybackMediaSource {
		if (localFile != null) return PlaybackMediaSource(File(localFile).toUri().toString(), null)
		val preferred = streamSource(id, namespace)
		if (connectivityManager.isOnline.value) return preferred
		val key = preferred.cacheKey ?: return preferred
		return selectOfflineSource(preferred, playbackCacheManager.completeCacheKey(namespace, id, key)) { variant ->
			streamSource(id, namespace, variant)
		}
	}

	private fun DomainSong.toMediaItem(namespace: String, localFile: String? = downloadManager.getDownloadedFilePath(id)): MediaItem {
		val metadataBuilder = MediaMetadata.Builder()
			.setTitle(title)
			.setSubtitle(artistName)
			.setArtist(artistName)
			.setAlbumTitle(albumTitle)
			.setDurationMs(duration.inWholeMilliseconds)
			.setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)

		// Do not embed artwork bytes in queue items. Media3 serializes MediaItems across
		// the session boundary and clones every artwork byte array while doing so. A
		// large queue can therefore retain several copies of every cover and exhaust
		// the app heap. A URI keeps queue metadata small and lets Media3 load only the
		// artwork it currently needs.
		metadataBuilder.setArtworkUri(
			coverArtId?.let { sessionManager.getCoverArtUrl(it).toUri() }
		)

		val metadata = metadataBuilder.build()

		val source = if (id.startsWith("radio_") && !filePath.isNullOrEmpty()) {
			PlaybackMediaSource(filePath, null)
		} else songSource(id, namespace, localFile)
		val builder = MediaItem.Builder()
			.setMediaId(id)
			.setMediaMetadata(metadata)
			.setPlaybackSource(source)

		if (id.startsWith("radio_")) {
			builder.setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
		}

		return builder.build()
	}
}

private fun MediaItem.Builder.setPlaybackSource(source: PlaybackMediaSource): MediaItem.Builder =
	setUri(source.uri).setCustomCacheKey(source.cacheKey)

private fun Player.stopAndClear() {
	pause()
	stop()
	clearMediaItems()
}

internal fun serverNamespace(serverUrl: String, username: String): String =
	accountNamespace(serverUrl, ServerType.SUBSONIC, username)
