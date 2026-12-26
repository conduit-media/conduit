package media.conduit.mobile

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import media.conduit.mobile.account.VideoItem

/** Calls a synchronous, stateless conduit-core operation through the platform bridge. */
internal fun coreValue(action: JsonObject): JsonElement {
    val response = ProtocolJson.parseToJsonElement(evaluateCore(action.toString())).jsonObject
    if (response["ok"]?.jsonPrimitive?.boolean != true) {
        val error = response["error"]?.jsonObject
        val code = error?.get("code")?.jsonPrimitive?.content ?: "core_error"
        val message = error?.get("message")?.jsonPrimitive?.content ?: "Rust core operation failed"
        error("$code: $message")
    }
    return checkNotNull(response["value"]) { "Rust core returned no value" }
}

/**
 * Episodes as conduit-core reads them. Rust refuses messages over 1 MiB, which the descriptions and pictures
 * of a show with thousands of episodes pass, so it gets only the fields it uses.
 */
internal fun coreVideos(videos: List<VideoItem>): JsonArray = buildJsonArray {
    videos.forEach { video ->
        addJsonObject {
            put("id", video.id)
            put("season", video.season)
            put("episode", video.episode)
            put("released", video.released)
            put("available", video.available)
        }
    }
}
