package chaynik.mizu.domain.manager

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

public interface DiscordRpcClient {
	public fun send(activity: DiscordPresenceActivity)
	public fun poll(): DiscordPresencePublishResult?
	public fun clear()
	public fun close()
}

public class DiscordRpcTransport(
	scope: CoroutineScope,
	clientLock: Mutex,
	nowMs: () -> Long,
	openClient: suspend (ULong) -> DiscordRpcClient?
) : DiscordPresenceTransport {
	private data class Request(
		val applicationId: ULong,
		val activity: DiscordPresenceActivity,
		val completed: (DiscordPresencePublishResult) -> Unit
	)

	private val updates = Channel<Request>(Channel.CONFLATED)
	private val worker = scope.launch {
		var request = updates.receiveCatching().getOrNull() ?: return@launch
		clientLock.withLock {
			var client: DiscordRpcClient? = null
			var lastAttemptMs: Long? = null
			try {
				while (true) {
					lastAttemptMs?.let { delay((UPDATE_INTERVAL_MS - (nowMs() - it)).coerceAtLeast(0L)) }
					request = updates.tryReceive().getOrNull() ?: request
					val connection = client ?: rpcCall { openClient(request.applicationId) }?.also { client = it }
					ensureActive()
					lastAttemptMs = nowMs()
					val result = if (connection == null) DiscordPresencePublishResult.UNAVAILABLE else {
						val acknowledgement = rpcCall {
							connection.send(request.activity)
							awaitAcknowledgement(connection) ?: DiscordPresencePublishResult.UNAVAILABLE
						} ?: DiscordPresencePublishResult.ERROR
						if (acknowledgement != DiscordPresencePublishResult.ACCEPTED) {
							client = null
							finish(connection)
						}
						acknowledgement
					}
					ensureActive()
					request.completed(result)
					request = updates.receiveCatching().getOrNull() ?: break
				}
			} finally {
				client?.let { finish(it) }
			}
		}
	}

	override fun publish(applicationId: ULong, activity: DiscordPresenceActivity, completed: (DiscordPresencePublishResult) -> Unit) {
		if (updates.trySend(Request(applicationId, activity, completed)).isFailure) {
			completed(DiscordPresencePublishResult.UNAVAILABLE)
		}
	}

	override fun clear() = close()

	override fun close() {
		updates.cancel()
		worker.cancel()
	}
}

private suspend fun awaitAcknowledgement(client: DiscordRpcClient): DiscordPresencePublishResult? =
	withTimeoutOrNull(ACK_TIMEOUT_MS) {
		var result = client.poll()
		while (result == null) {
			delay(CALLBACK_INTERVAL_MS)
			result = client.poll()
		}
		result
	}

private suspend fun finish(client: DiscordRpcClient) = withContext(NonCancellable) {
	try {
		rpcCall { client.clear() }
		repeat(4) {
			delay(CALLBACK_INTERVAL_MS)
			rpcCall { client.poll() }
		}
	} finally {
		rpcCall { client.close() }
	}
}

private inline fun <T> rpcCall(block: () -> T): T? = try {
	block()
} catch (error: CancellationException) {
	throw error
} catch (_: Exception) {
	null
} catch (_: LinkageError) {
	null
}

private const val UPDATE_INTERVAL_MS = 4_000L
private const val CALLBACK_INTERVAL_MS = 50L
private const val ACK_TIMEOUT_MS = 6_000L
