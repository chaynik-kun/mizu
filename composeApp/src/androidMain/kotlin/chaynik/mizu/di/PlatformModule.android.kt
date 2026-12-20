package chaynik.mizu.di

import androidx.room3.Room
import androidx.room3.migration.Migration
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module
import chaynik.mizu.data.database.CacheDatabase
import chaynik.mizu.data.database.DownloadDatabase
import chaynik.mizu.data.database.scopeLegacyDownloads
import chaynik.mizu.domain.manager.AppIconManager
import chaynik.mizu.domain.manager.ConnectivityManager
import chaynik.mizu.domain.manager.LogManager
import chaynik.mizu.domain.manager.AndroidCredentialStore
import chaynik.mizu.domain.manager.AndroidDiscordPresenceManager
import chaynik.mizu.domain.manager.DiscordPresenceManager
import chaynik.mizu.domain.manager.CredentialStore
import chaynik.mizu.domain.manager.PermissionManager
import chaynik.mizu.domain.manager.AndroidPlaybackCacheManager
import chaynik.mizu.domain.manager.PlaybackCacheManager
import chaynik.mizu.domain.manager.ShareManager
import chaynik.mizu.domain.manager.StorageManager
import chaynik.mizu.domain.repositories.PlayerStateRepository
import chaynik.mizu.shared.AndroidMediaPlayerViewModel
import chaynik.mizu.shared.MediaPlayerViewModel
import chaynik.mizu.util.core.PlatformType

actual val platformModule = module {
	single { PlatformType.Android }
	single<CredentialStore> { AndroidCredentialStore(androidApplication()) }
	single<DiscordPresenceManager> { AndroidDiscordPresenceManager(androidApplication(), getOrNull()) }
	single { AndroidPlaybackCacheManager(androidApplication()) }
	single<PlaybackCacheManager> { get<AndroidPlaybackCacheManager>() }
	single<CacheDatabase> {
		val dbPath = androidApplication()
			.getDatabasePath("cache.db")
			.absolutePath
		Room
			.databaseBuilder<CacheDatabase>(get(), dbPath)
			.setDriver(BundledSQLiteDriver())
			.addMigrations(Migration(16, 17) { it.execSQL("DROP TABLE IF EXISTS `DownloadEntity`") })
			.fallbackToDestructiveMigration(true)
			.build()
	}

	single<DownloadDatabase> {
		val dbPath = androidApplication()
			.getDatabasePath("downloads.db")
			.absolutePath
		Room
			.databaseBuilder<DownloadDatabase>(get(), dbPath)
			.setDriver(BundledSQLiteDriver())
			.addMigrations(scopeLegacyDownloads(1), scopeLegacyDownloads(3))
			.build()
	}

	single<PlayerStateRepository> {
		val context = androidApplication()
		val producePath = {
			context.filesDir.resolve(PlayerStateRepository.DATASTORE_FILE_NAME).absolutePath
		}
		PlayerStateRepository(PlayerStateRepository.getInstance(producePath))
	}

	single<MediaPlayerViewModel> {
		AndroidMediaPlayerViewModel(
			application = androidApplication(),
			stateRepository = get(),
			albumDao = get(),
			downloadManager = get(),
			connectivityManager = get(),
			sessionManager = get(),
			platformContext = get(),
			preferenceManager = get(),
			snackBarManager = get(),
			playbackCacheManager = get(),
			externalPlaybackManager = get()
		)
	}

	singleOf(::ShareManager)
	singleOf(::StorageManager)
	singleOf(::ConnectivityManager)
	singleOf(::LogManager)
	singleOf(::AppIconManager)
	singleOf(::PermissionManager)
}