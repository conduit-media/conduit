package media.conduit.mobile.account

import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.serialization.Serializable

/** Every media server conduit connects to. All but Plex take an address, a user name, and a password. */
val MediaServerNames = linkedMapOf("jellyfin" to "Jellyfin", "plex" to "Plex", "emby" to "Emby", "silo" to "Silo")

@Serializable
data class MediaServer(
    val id: String,
    val kind: String,
    val name: String,
    val accountName: String = "",
    val listedFirst: Boolean = false,
    val syncProgress: Boolean = true,
    val lastSyncedAt: String? = null,
    val lastError: String? = null,
) {
    val isFirstSync: Boolean get() = syncProgress && lastSyncedAt == null && lastError == null

    val label: String
        get() {
            val product = MediaServerNames[kind] ?: kind
            return if (name == product) product else "$product · $name"
        }

    fun status(now: Instant): String {
        val synced = lastSyncedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val sync = if (synced != null) "synced ${timeAgo(now - synced)}" else if (isFirstSync) "syncing" else null
        return listOfNotNull(accountName.ifBlank { null }, sync).joinToString(" · ")
    }
}

private fun timeAgo(elapsed: Duration): String = when {
    elapsed.inWholeMinutes < 1 -> "just now"
    elapsed.inWholeHours < 1 -> "${elapsed.inWholeMinutes} min ago"
    elapsed.inWholeDays < 1 -> "${elapsed.inWholeHours} h ago"
    elapsed.inWholeDays == 1L -> "yesterday"
    else -> "${elapsed.inWholeDays} days ago"
}

@Serializable
internal data class MediaServerList(val servers: List<MediaServer>)

/** Each step of a Plex sign-in returns a new [handle] for the next one. Only the server can read it. */
@Serializable
data class PlexCode(val code: String, val url: String, val handle: String)

/** Without a [handle] the code has not been entered yet. */
@Serializable
data class PlexUsers(val handle: String? = null, val users: List<PlexUser> = emptyList())

@Serializable
data class PlexUser(val id: String, val name: String, val hasPin: Boolean = false)

@Serializable
data class PlexServers(val handle: String, val servers: List<PlexServer>)

@Serializable
data class PlexServer(val id: String, val name: String, val addresses: List<PlexAddress>)

@Serializable
data class PlexAddress(val url: String, val where: String, val reachable: Boolean) {
    /** Tells a server's addresses apart without showing them, since they name its network. */
    val label: String
        get() = when {
            where == "remote" -> "Anywhere"
            where == "relay" -> "Plex Relay, limited quality"
            url.startsWith("https:") -> "Home network"
            else -> "Home network, without HTTPS"
        }
}
