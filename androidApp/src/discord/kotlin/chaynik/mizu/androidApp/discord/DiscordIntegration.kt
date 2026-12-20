package chaynik.mizu.androidApp.discord

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import chaynik.mizu.androidApp.BuildConfig
import chaynik.mizu.domain.manager.AndroidDiscordSdk
import chaynik.mizu.domain.manager.DiscordPresenceActivity
import chaynik.mizu.domain.manager.DiscordPresencePublishResult
import chaynik.mizu.domain.manager.DiscordPresenceTransport
import chaynik.mizu.domain.manager.DiscordRpcClient
import chaynik.mizu.domain.manager.DiscordRpcTransport
import com.discord.socialsdk.DiscordSocialSdkInit
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.koin.core.module.Module

internal object DiscordIntegration {
	private val engine = MutableStateFlow<WeakReference<Activity>?>(null)
	private var initializedWith: WeakReference<Activity>? = null

	fun register(module: Module) {
		module.single<AndroidDiscordSdk> { SocialSdk() }
	}

	fun attach(activity: Activity) {
		engine.value = WeakReference(activity)
		if (initializedWith != null) initialize(activity)
	}

	private fun initialize(activity: Activity): Boolean {
		if (initializedWith?.get() === activity) return true
		return try {
			DiscordSocialSdkInit.setEngineActivity(activity)
			initializedWith = WeakReference(activity)
			true
		} catch (_: LinkageError) {
			false
		} catch (_: RuntimeException) {
			false
		}
	}

	private class SocialSdk : AndroidDiscordSdk {
		override val applicationId = BuildConfig.DISCORD_APPLICATION_ID
		private val lock = Mutex()
		private val scope by lazy {
			val dispatcher = Executors.newSingleThreadExecutor { work -> Thread(work, "Mizu-Discord-RPC") }.asCoroutineDispatcher()
			CoroutineScope(SupervisorJob() + dispatcher)
		}

		override fun openTransport(context: Context): DiscordPresenceTransport =
			DiscordRpcTransport(scope, lock, SystemClock::elapsedRealtime) { applicationId ->
				val ready = withContext(Dispatchers.Main.immediate) {
					val activity = initializedWith?.get() ?: engine.first { it?.get()?.isDestroyed == false }?.get()
					activity != null && initialize(activity)
				}
				if (ready) DiscordRpcNative.open(applicationId.toLong()).takeIf { it != 0L }?.let(::NativeClient) else null
			}
	}

	private class NativeClient(private var handle: Long) : DiscordRpcClient {
		override fun send(activity: DiscordPresenceActivity) {
			check(DiscordRpcNative.send(
				handle, activity.details.encodeToByteArray(), activity.state?.encodeToByteArray(),
				activity.timestamps?.start ?: -1L, activity.timestamps?.end ?: -1L
			))
		}

		override fun poll(): DiscordPresencePublishResult? = when (DiscordRpcNative.poll(handle)) {
			1 -> DiscordPresencePublishResult.ACCEPTED
			2 -> DiscordPresencePublishResult.UNAVAILABLE
			3 -> DiscordPresencePublishResult.ERROR
			else -> null
		}

		override fun clear() = DiscordRpcNative.clear(handle)

		override fun close() {
			if (handle == 0L) return
			DiscordRpcNative.close(handle)
			handle = 0L
		}
	}
}

private object DiscordRpcNative {
	init { System.loadLibrary("mizu_discord_rpc") }

	external fun open(applicationId: Long): Long
	external fun send(handle: Long, details: ByteArray, state: ByteArray?, start: Long, end: Long): Boolean
	external fun poll(handle: Long): Int
	external fun clear(handle: Long)
	external fun close(handle: Long)
}
