package chaynik.mizu.domain.server

import dev.zt64.subsonic.api.model.SubsonicResponse
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.statement.HttpResponseContainer
import io.ktor.client.statement.HttpResponsePipeline
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.util.pipeline.PipelinePhase
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val releaseDateFields = setOf("releaseDate", "originalReleaseDate")
private val dateComponents = setOf("year", "month", "day")

internal val SubsonicAlbumDates = createClientPlugin("MizuSubsonicAlbumDates") {
	val normalize = PipelinePhase("MizuSubsonicNormalizeAlbumDates")
	client.responsePipeline.insertPhaseBefore(HttpResponsePipeline.Transform, normalize)
	client.responsePipeline.intercept(normalize) { (type, body) ->
		if (type.type != SubsonicResponse::class || body !is ByteReadChannel ||
			context.response.contentType()?.match(ContentType.Application.Json) != true
		) {
			return@intercept
		}
		val bytes = body.readRemaining().readByteArray()
		val envelope = try {
			Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject
		} catch (_: SerializationException) {
			null
		}
		val payload = envelope?.get("subsonic-response")
		val normalized = payload?.normalizeAlbumDates()
		val result = if (normalized != null && normalized !== payload) {
			JsonObject(envelope + ("subsonic-response" to normalized)).toString().encodeToByteArray()
		} else bytes
		proceedWith(HttpResponseContainer(type, ByteReadChannel(result)))
	}
}

private fun JsonElement.normalizeAlbumDates(inAlbum: Boolean = false): JsonElement = when (this) {
	is JsonObject -> {
		var changed = false
		val fields = mapValues { (key, value) ->
			val normalized = if (inAlbum && key in releaseDateFields && value is JsonObject &&
				dateComponents.any { component -> value[component] == null || value[component] == JsonNull }
			) JsonNull else value.normalizeAlbumDates(inAlbum = key == "album")
			if (value !== normalized) changed = true
			normalized
		}
		if (changed) JsonObject(fields) else this
	}
	is JsonArray -> {
		val elements = map { it.normalizeAlbumDates(inAlbum) }
		if (indices.any { this[it] !== elements[it] }) JsonArray(elements) else this
	}
	is JsonPrimitive -> this
}
