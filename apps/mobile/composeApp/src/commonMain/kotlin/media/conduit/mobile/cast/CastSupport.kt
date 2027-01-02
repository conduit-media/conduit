package media.conduit.mobile.cast

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import media.conduit.mobile.PlaybackRequest
import media.conduit.mobile.PlaybackSessionState
import media.conduit.mobile.account.isLiveType
import media.conduit.mobile.downloads.isDownload

private val contentTypes = mapOf(
    "mp4" to "video/mp4",
    "m4v" to "video/mp4",
    "mov" to "video/quicktime",
    "mkv" to "video/x-matroska",
    "webm" to "video/webm",
    "ts" to "video/mp2t",
    "m2ts" to "video/mp2t",
    "m3u8" to "application/x-mpegURL",
    "mpd" to "application/dash+xml",
)

/** Formats that no receiver of this kind plays. Anything else is up to the receiver. */
private val unsupported = setOf("avi", "wmv", "flv", "mpg", "mpeg", "vob", "rmvb", "iso", "divx", "ism", "isml").let { common ->
    mapOf(
        CastKind.GoogleCast to common,
        CastKind.AirPlay to common + setOf("mkv", "webm", "mpd", "ogv"),
    )
}

/** Why a receiver can't play the source, or null when it may. */
internal fun castProblem(request: PlaybackRequest, kind: CastKind): String? {
    val format = mediaFormat(request)
    return when {
        request.isDownload -> "Downloads can't be cast. Play this title from an online source instead."
        request.p2pRequestId != null -> "Torrents can't be cast. Choose a direct source instead."
        request.requestHeaders.isNotEmpty() -> "This source only works inside Conduit. Choose another source to cast."
        !reachableByReceiver(request.playbackUrl) -> "Only this device can reach this source. Choose another source to cast."
        format in unsupported.getValue(kind) ->
            "${if (kind == CastKind.AirPlay) "AirPlay" else "Google Cast"} can't play ${format?.uppercase()} video. Choose another source."
        else -> null
    }
}

/** Devices on the home network are fine, because the receiver is on it too. */
private fun reachableByReceiver(url: String): Boolean {
    val parsed = runCatching { Url(url) }.getOrNull() ?: return false
    if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return false
    val host = parsed.host.trim('[', ']').lowercase()
    return host.isNotEmpty() && host != "localhost" && !host.endsWith(".localhost") &&
        !host.startsWith("127.") && host != "::1" && host != "0.0.0.0"
}

/** The file format by name: from the link, or from the file name that its add-on gave. */
private fun mediaFormat(request: PlaybackRequest): String? {
    val link = request.playbackUrl.substringBefore('#').lowercase()
    if (".m3u8" in link || "format=m3u8" in link) return "m3u8"
    if (".mpd" in link || "format=mpd" in link) return "mpd"
    return listOfNotNull(link.substringBefore('?'), request.source?.filename?.lowercase())
        .map { it.substringAfterLast('/').substringAfterLast('.', "") }
        .firstOrNull { it in contentTypes || it in unsupported.getValue(CastKind.AirPlay) }
}

/** Receivers choose how to play a source by its type, which [probe] asks the server for if no name tells. */
internal suspend fun castContentType(request: PlaybackRequest, probe: suspend (String) -> String?): String =
    contentTypes[mediaFormat(request)]
        ?: probe(request.playbackUrl)?.substringBefore(';')?.trim()?.takeIf { it.startsWith("video/") || "mpegurl" in it.lowercase() || "dash" in it }
        ?: "video/mp4"

/** The type a server gives for a link, without downloading the video. */
internal suspend fun HttpClient.contentTypeOf(url: String): String? = withTimeoutOrNull(5_000) {
    try {
        prepareGet(url) { header(HttpHeaders.Range, "bytes=0-0") }.execute { it.headers[HttpHeaders.ContentType] }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

/** Live channels have types of their own. Other live streams show by having no end. */
internal fun isLiveStream(session: PlaybackSessionState): Boolean =
    session.request?.identity?.mediaType?.let(::isLiveType) == true ||
        (session.started && !session.playback.loading && session.playback.durationMs <= 0)
