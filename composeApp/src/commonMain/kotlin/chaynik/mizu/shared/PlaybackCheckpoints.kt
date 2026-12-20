package chaynik.mizu.shared

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal suspend fun <T, K> checkpointPlaybackState(
	state: StateFlow<T>,
	structureOf: (T) -> K,
	save: suspend (T) -> Unit
): Unit = coroutineScope {
	val requests = Channel<Unit>(Channel.CONFLATED)
	launch {
		state.distinctUntilChanged { old, new -> structureOf(old) == structureOf(new) }
			.collect { requests.trySend(Unit) }
	}
	launch {
		while (true) {
			delay(2_000)
			requests.trySend(Unit)
		}
	}
	var lastSaved: T = state.value
	var first = true
	for (request in requests) {
		val latest = state.value
		if (first || latest != lastSaved) {
			save(latest)
			lastSaved = latest
			first = false
		}
	}
}
