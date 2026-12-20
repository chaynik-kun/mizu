package chaynik.mizu.util.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chaynik.mizu.domain.manager.PreferenceManager
import chaynik.mizu.domain.manager.ServerArtwork
import chaynik.mizu.domain.manager.SessionManager
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import org.koin.compose.koinInject

@Composable
internal fun SessionManager.rememberArtwork(coverArtId: String?): ServerArtwork? {
	val preferences = koinInject<PreferenceManager>()
	val session by sessionIdentity.collectAsStateWithLifecycle()
	val headers by preferences.customHeadersFlow.collectAsStateWithLifecycle()
	val quality = preferences.coverArtQuality
	return remember(this, session, headers, quality, coverArtId) {
		coverArtId?.takeIf { it.isNotBlank() && session.namespace.isNotEmpty() }?.let(::getArtwork)
	}
}

internal fun ImageRequest.Builder.artwork(artwork: ServerArtwork?, memorySuffix: String = "") = apply {
	data(artwork?.url)
	memoryCacheKey(artwork?.let { it.key + memorySuffix })
	diskCacheKey(artwork?.key)
	if (artwork != null && artwork.headers.isNotEmpty()) {
		httpHeaders(NetworkHeaders.Builder().apply {
			artwork.headers.forEach { (name, value) -> add(name, value) }
		}.build())
	}
}
