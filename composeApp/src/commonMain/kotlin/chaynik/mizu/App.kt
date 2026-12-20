package chaynik.mizu

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.EaseOutQuart
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy.Companion.detailPane
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy.Companion.listPane
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigation3.ui.NavDisplay.popTransitionSpec
import androidx.navigation3.ui.NavDisplay.predictivePopTransitionSpec
import androidx.navigation3.ui.NavDisplay.transitionSpec
import androidx.savedstate.serialization.SavedStateConfiguration
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import org.jetbrains.compose.resources.getString
import org.koin.compose.koinInject
import chaynik.mizu.domain.manager.BottomBarScrollManager
import chaynik.mizu.domain.manager.LoginManager
import chaynik.mizu.domain.manager.PreferenceManager
import chaynik.mizu.domain.manager.SessionManager
import chaynik.mizu.domain.manager.SnackBarManager
import chaynik.mizu.domain.models.settings.ExplicitContentPlayback
import chaynik.mizu.shared.MediaPlayerViewModel
import chaynik.mizu.ui.components.snackbars.MizuSnackBar
import chaynik.mizu.ui.core.LoginUiState
import chaynik.mizu.ui.navigation.BottomSheetSceneStrategy
import chaynik.mizu.ui.navigation.NowPlayingSceneStrategy
import chaynik.mizu.ui.navigation.LocalPersistentViewModelStoreOwner
import chaynik.mizu.ui.navigation.PersistentViewModelStoreOwner
import chaynik.mizu.ui.navigation.Screen
import chaynik.mizu.ui.screens.album.AlbumListScreen
import chaynik.mizu.ui.screens.artist.ArtistDetailScreen
import chaynik.mizu.ui.screens.artist.ArtistListScreen
import chaynik.mizu.ui.screens.collection.CollectionDetailScreen
import chaynik.mizu.ui.screens.genre.GenreDetailScreen
import chaynik.mizu.ui.screens.genre.GenreListScreen
import chaynik.mizu.ui.screens.library.LibraryScreen
import chaynik.mizu.ui.screens.library.LibraryHubScreen
import chaynik.mizu.ui.screens.library.LibraryPeopleScreen
import chaynik.mizu.ui.screens.login.LoginScreen
import chaynik.mizu.ui.screens.lyrics.LyricsScreen
import chaynik.mizu.ui.screens.nowPlaying.NowPlayingScreen
import chaynik.mizu.ui.screens.nowPlaying.PlaybackSpeedScreen
import chaynik.mizu.ui.screens.playlist.PlaylistListScreen
import chaynik.mizu.ui.screens.queue.QueueScreen
import chaynik.mizu.ui.screens.radio.RadioListScreen
import chaynik.mizu.ui.screens.search.SearchScreen
import chaynik.mizu.ui.screens.settings.BottomBarScreen
import chaynik.mizu.ui.screens.settings.FontsScreen
import chaynik.mizu.ui.screens.settings.SettingsAboutScreen
import chaynik.mizu.ui.screens.settings.SettingsAcknowledgementsScreen
import chaynik.mizu.ui.screens.settings.SettingsAppIconScreen
import chaynik.mizu.ui.screens.settings.SettingsAppearanceScreen
import chaynik.mizu.ui.screens.settings.SettingsCustomHeadersScreen
import chaynik.mizu.ui.screens.settings.SettingsDataStorageScreen
import chaynik.mizu.ui.screens.settings.SettingsDeveloperScreen
import chaynik.mizu.ui.screens.settings.SettingsDownloadManagerScreen
import chaynik.mizu.ui.screens.settings.SettingsDownloadQualityScreen
import chaynik.mizu.ui.screens.settings.SettingsHomeScreen
import chaynik.mizu.ui.screens.settings.SettingsLogsScreen
import chaynik.mizu.ui.screens.settings.SettingsNowPlayingScreen
import chaynik.mizu.ui.screens.settings.SettingsPlaybackScreen
import chaynik.mizu.ui.screens.settings.SettingsAndroidAutoScreen
import chaynik.mizu.ui.screens.settings.SettingsScreen
import chaynik.mizu.ui.screens.settings.SettingsStreamingQualityScreen
import chaynik.mizu.ui.screens.settings.SettingsThemesScreen
import chaynik.mizu.ui.screens.share.ShareListScreen
import chaynik.mizu.ui.screens.song.SongDetailScreen
import chaynik.mizu.ui.screens.song.SongDetailSheet
import chaynik.mizu.ui.screens.song.SongListScreen
import chaynik.mizu.ui.screens.starred.StarredScreen
import chaynik.mizu.ui.theme.MizuTheme
import chaynik.mizu.util.core.PlatformContext
import chaynik.mizu.util.core.rememberPlatformContext
import chaynik.mizu.util.ui.Material3Transitions

@OptIn(ExperimentalSerializationApi::class)
private val config = SavedStateConfiguration {
	serializersModule = SerializersModule {
		polymorphic(NavKey::class) {
			subclassesOfSealed<Screen>()
		}
	}
}

val LocalPlatformContext =
	staticCompositionLocalOf<PlatformContext> { error("no platform context") }
val LocalNavStack = staticCompositionLocalOf<NavBackStack<NavKey>> { error("no backstack") }
val LocalSnackBarState = staticCompositionLocalOf<SnackbarHostState> { error("no snack bar state") }
val LocalDeveloperBuild = staticCompositionLocalOf { false }
val LocalSharedTransitionScope =
	staticCompositionLocalOf<SharedTransitionScope> { error("no shared transition scope") }

val LocalBottomBarScrollManager = staticCompositionLocalOf<BottomBarScrollManager> {
	error("No BottomBarScrollManager provided")
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun App(developerBuild: Boolean = false) {
	val platformContext = rememberPlatformContext()
	val sessionManager = koinInject<SessionManager>()
	val preferenceManager = koinInject<PreferenceManager>()
	val loginManager = koinInject<LoginManager>()
	val identity by sessionManager.sessionIdentity.collectAsStateWithLifecycle()
	val loginState by loginManager.loginState.collectAsStateWithLifecycle()
	val activeSession = identity.takeIf { it.namespace.isNotEmpty() && loginState is LoginUiState.Success }

	var appStarted by rememberSaveable { mutableStateOf(false) }
	LaunchedEffect(Unit) {
		if (!appStarted) {
			appStarted = true
			if (preferenceManager.explicitContentPlayback == ExplicitContentPlayback.SkipForThisSession) {
				preferenceManager.explicitContentPlayback = ExplicitContentPlayback.Allowed
			}
		}
	}

	key(activeSession) {
		SessionNavigation(platformContext, developerBuild, signedIn = activeSession != null)
	}
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SessionNavigation(platformContext: PlatformContext, developerBuild: Boolean, signedIn: Boolean) {
	val backStack = rememberNavBackStack(config, if (signedIn) Screen.Home() else Screen.Login)
	val viewModels = remember { PersistentViewModelStoreOwner() }
	DisposableEffect(viewModels) {
		onDispose { viewModels.viewModelStore.clear() }
	}
	val snackBarState = remember { SnackbarHostState() }
	val snackBarManager = koinInject<SnackBarManager>()

	LaunchedEffect(Unit) {
		snackBarManager.events.collectLatest { event ->
			snackBarState.showSnackbar(getString(event.resource, *event.args.toTypedArray()))
		}
	}

	val density = LocalDensity.current
	val layoutDirection = LocalLayoutDirection.current
	val scrollManager = remember {
		BottomBarScrollManager(with(density) { 50.dp.toPx() })
	}


	SharedTransitionLayout {
		CompositionLocalProvider(
			LocalPlatformContext provides platformContext,
			LocalNavStack provides backStack,
			LocalPersistentViewModelStoreOwner provides viewModels,
			LocalSnackBarState provides snackBarState,
			LocalDeveloperBuild provides developerBuild,
			LocalSharedTransitionScope provides this@SharedTransitionLayout,
			LocalBottomBarScrollManager provides scrollManager
		) {
			MizuTheme(colorScheme = platformContext.colorScheme) {
				Scaffold(
					modifier = Modifier.nestedScroll(scrollManager.connection),
					snackbarHost = {
						SnackbarHost(hostState = snackBarState) { snackBarData ->
							MizuSnackBar(snackBarData = snackBarData)
						}
					}
				) { contentPadding ->
					NavDisplay(
						modifier = Modifier
							.padding(
								start = contentPadding
									.calculateStartPadding(layoutDirection),
								end = contentPadding
									.calculateEndPadding(layoutDirection)
							)
							.fillMaxSize()
							.background(MaterialTheme.colorScheme.surface),
						backStack = backStack,
						sceneStrategies = listOf(
							remember { NowPlayingSceneStrategy() },
							remember { BottomSheetSceneStrategy() },
							rememberListDetailSceneStrategy()
						),
						entryDecorators = listOf(
							rememberSaveableStateHolderNavEntryDecorator(),

							// makes it so that ViewModels get destroyed if their
							// associated screen is removed from the back stack
							//
							// this might not always be desirable, so the
							// `PersistentViewModelStoreOwner` class is used for
							// certain ViewModels to work around this
							rememberViewModelStoreNavEntryDecorator()
						),
						onBack = {
							if (backStack.size >= 2) {
								backStack.removeLastOrNull()
							}
						},
						entryProvider = entryProvider(backStack),
						transitionSpec = {
							Material3Transitions.SharedXAxisEnterTransition(
								density
							) togetherWith Material3Transitions.SharedXAxisExitTransition(
								density
							)
						},
						popTransitionSpec = {
							Material3Transitions.SharedXAxisPopEnterTransition(
								density
							) togetherWith Material3Transitions.SharedXAxisPopExitTransition(
								density
							)
						},
						predictivePopTransitionSpec = {
							slideInHorizontally(
								animationSpec = tween(300, easing = EaseOutQuart),
								initialOffsetX = { -it }
							) togetherWith slideOutHorizontally(
								animationSpec = tween(300, easing = EaseOutQuart),
								targetOffsetX = { it }
							)
						}
					)
				}
			}
		}
	}
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class, ExperimentalMaterial3Api::class)
private fun entryProvider(
	backStack: NavBackStack<NavKey>
): (NavKey) -> (NavEntry<NavKey>) {
	val navtabMetadata = if (backStack.size == 1)
		listPane("root") + transitionSpec {
			ContentTransform(fadeIn(), fadeOut())
		} + popTransitionSpec {
			ContentTransform(fadeIn(), fadeOut())
		} + predictivePopTransitionSpec {
			ContentTransform(fadeIn(), fadeOut())
		}
	else listPane("root")
	return androidx.navigation3.runtime.entryProvider {
		// tabs
		entry<Screen.Home>(metadata = navtabMetadata) {
			LibraryScreen()
		}
		entry<Screen.Library>(metadata = navtabMetadata) {
			LibraryHubScreen()
		}
		entry<Screen.LibraryPeople> { key ->
			LibraryPeopleScreen(key.type)
		}
		entry<Screen.Starred>(metadata = navtabMetadata) {
			StarredScreen()
		}
		entry<Screen.AlbumList>(metadata = navtabMetadata) { key ->
			AlbumListScreen(key.nested, key.listType)
		}
		entry<Screen.PlaylistList>(metadata = navtabMetadata) { key ->
			PlaylistListScreen(key.nested)
		}
		entry<Screen.ArtistList>(metadata = navtabMetadata) { key ->
			ArtistListScreen(key.nested, key.listType)
		}
		entry<Screen.GenreList>(metadata = navtabMetadata) { key ->
			GenreListScreen(key.nested)
		}
		entry<Screen.GenreDetail> { key ->
			GenreDetailScreen(key.genreName)
		}
		entry<Screen.SongList>(metadata = navtabMetadata) { key ->
			SongListScreen(key.nested, key.listType)
		}

		entry<Screen.RadioList>(metadata = navtabMetadata) { key ->
			RadioListScreen(key.nested)
		}

		// misc
		entry<Screen.Login> {
			LoginScreen()
		}
		entry<Screen.NowPlaying>(
			metadata = NowPlayingSceneStrategy.bottomSheet(maxWidth = Dp.Unspecified)
		) {
			NowPlayingScreen()
		}
		entry<Screen.Lyrics>(metadata = NowPlayingSceneStrategy.bottomSheet(isTransparent = true)) {
			val player = koinInject<MediaPlayerViewModel>()
			val playerState by player.uiState.collectAsState()
			val song = playerState.currentSong
			LyricsScreen(song)
		}
		entry<Screen.Queue>(metadata = BottomSheetSceneStrategy.bottomSheet()) {
			QueueScreen()
		}
		entry<Screen.PlaybackSpeed>(metadata = BottomSheetSceneStrategy.bottomSheet()) {
			PlaybackSpeedScreen()
		}
		entry<Screen.CollectionDetail>(metadata = detailPane("root")) { key ->
			CollectionDetailScreen(key.collectionId, key.tab)
		}
		entry<Screen.SongDetailScreen> { key ->
			SongDetailScreen(
				songId = key.songId,
				initialCoverArtId = key.coverArtId
			)
		}
		entry<Screen.SongDetailSheet>(
			metadata = { key ->
				BottomSheetSceneStrategy.bottomSheet(coverArtId = key.coverArtId)
			}
		) { key ->
			SongDetailSheet(
				songId = key.songId,
				initialCoverArtId = key.coverArtId
			)
		}
		entry<Screen.Search>(metadata = navtabMetadata) { key ->
			SearchScreen(key.nested)
		}
		entry<Screen.ShareList> {
			ShareListScreen()
		}
		entry<Screen.ArtistDetail> { key ->
			ArtistDetailScreen(key.artist)
		}

		// settings
		entry<Screen.Settings.Root>(metadata = listPane("settings")) {
			SettingsScreen()
		}
		entry<Screen.Settings.Appearance>(metadata = detailPane("settings")) {
			SettingsAppearanceScreen()
		}
		entry<Screen.Settings.Home>(metadata = detailPane("settings")) {
			SettingsHomeScreen()
		}
		entry<Screen.Settings.BottomAppBar>(metadata = detailPane("settings")) {
			BottomBarScreen()
		}
		entry<Screen.Settings.NowPlaying>(metadata = detailPane("settings")) {
			SettingsNowPlayingScreen()
		}
		entry<Screen.Settings.Playback>(metadata = detailPane("settings")) {
			SettingsPlaybackScreen()
		}
		entry<Screen.Settings.AndroidAuto>(metadata = detailPane("settings")) {
			SettingsAndroidAutoScreen()
		}
		entry<Screen.Settings.Developer>(metadata = detailPane("settings")) {
			if (LocalDeveloperBuild.current) SettingsDeveloperScreen() else SettingsScreen()
		}
		entry<Screen.Settings.About>(metadata = detailPane("settings")) {
			SettingsAboutScreen()
		}
		entry<Screen.Settings.Acknowledgements> {
			SettingsAcknowledgementsScreen()
		}
		entry<Screen.Settings.DataStorage>(metadata = detailPane("settings")) {
			SettingsDataStorageScreen()
		}
		entry<Screen.Settings.Fonts> {
			FontsScreen()
		}
		entry<Screen.Settings.Themes> {
			SettingsThemesScreen()
		}
		entry<Screen.Settings.CustomHeaders> {
			SettingsCustomHeadersScreen()
		}
		entry<Screen.Settings.LoginCustomHeaders> { key ->
			SettingsCustomHeadersScreen(loginAccount = key.account)
		}
		entry<Screen.Settings.StreamingQuality> {
			SettingsStreamingQualityScreen()
		}
		entry<Screen.Settings.DownloadQuality> {
			SettingsDownloadQualityScreen()
		}
		entry<Screen.Settings.DownloadManager> {
			SettingsDownloadManagerScreen()
		}
		entry<Screen.Settings.Logs> {
			SettingsLogsScreen()
		}
		entry<Screen.Settings.AppIcon>(metadata = detailPane("settings")) {
			SettingsAppIconScreen()
		}
	}
}
