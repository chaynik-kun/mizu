package chaynik.mizu.domain.network

import io.ktor.client.engine.HttpClientEngine

/**
 * HTTP engine used for the Subsonic client.
 *
 * The default engine passes responses straight to the deserializer. On Android this is wrapped by
 * [createSanitizingEngine] so that OpenSubsonic servers which emit incomplete objects for the
 * optional `releaseDate` / `originalReleaseDate` fields (Navidrome sends `{}` or `{year: 2000}`)
 * do not break deserialization of an entire album.
 */
expect fun createSubsonicHttpEngine(): HttpClientEngine
