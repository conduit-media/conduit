package media.conduit.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import media.conduit.mobile.account.ConduitApi
import media.conduit.mobile.account.MediaServer
import media.conduit.mobile.account.MediaServerNames
import media.conduit.mobile.account.PlexServer
import media.conduit.mobile.account.PlexUser
import media.conduit.mobile.account.PlexUsers
import media.conduit.mobile.account.ServerRequestException

private val PlexPollInterval = 3.seconds
private val PlexCodeLife = 15.minutes

/** Runs one request at a time and keeps what went wrong. */
private class RequestRunner(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    fun launch(request: suspend () -> Unit) {
        if (!busy) scope.launch { run(request) }
    }

    suspend fun run(request: suspend () -> Unit) {
        busy = true
        error = null
        try {
            request()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "Something went wrong"
        } finally {
            busy = false
        }
    }
}

@Composable
private fun rememberRequestRunner(): RequestRunner {
    val scope = rememberCoroutineScope()
    return remember { RequestRunner(scope) }
}

/** Keyed as [MediaServerNames]. */
internal val MediaServerSettings = linkedMapOf("jellyfin" to Setting.Jellyfin, "plex" to Setting.Plex, "emby" to Setting.Emby, "silo" to Setting.Silo)

/** Connects the profile to Jellyfin, Plex, Emby, and Silo servers. */
@Composable
internal fun IntegrationsScreen(
    profileId: String?,
    baseUrl: String,
    token: String,
    api: ConduitApi,
    onBack: () -> Unit,
    onChanged: () -> Unit,
    modifier: Modifier,
) {
    var servers by remember(profileId) { mutableStateOf<List<MediaServer>?>(null) }
    var loadError by remember(profileId) { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<MediaServer?>(null) }
    val runner = rememberRequestRunner()

    // Apps see the libraries as an add-on, so the profile loads again.
    fun show(list: List<MediaServer>) {
        servers = list
        onChanged()
    }
    val firstSync = servers?.any { it.isFirstSync } == true
    LaunchedEffect(profileId, firstSync) {
        if (profileId == null) return@LaunchedEffect
        do {
            if (firstSync) delay(3.seconds)
            try {
                val list = api.mediaServers(baseUrl, token, profileId)
                loadError = null
                // What was watched there has arrived.
                if (firstSync && list.none { it.isFirstSync }) show(list) else servers = list
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                loadError = failure.message ?: "Unable to load media servers"
            }
        } while (firstSync)
    }

    SettingsPage("Integrations", onBack, modifier) {
        if (profileId != null) {
            servers?.forEach { server ->
                SettingsGroup(server.label) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Note(server.status(Clock.System.now()))
                        server.lastError?.let { ErrorNote(it) }
                    }
                    UnlistedToggle("Sync progress", "Keep watched state and positions the same", server.syncProgress, enabled = !runner.busy) { on ->
                        runner.launch { show(api.configureMediaServer(baseUrl, token, profileId, server.id, syncProgress = on)) }
                    }
                    UnlistedToggle("List before add-ons", "Put its sources and libraries first", server.listedFirst, enabled = !runner.busy) { on ->
                        runner.launch { show(api.configureMediaServer(baseUrl, token, profileId, server.id, listedFirst = on)) }
                    }
                    DialogButtons(Modifier.padding(vertical = 12.dp)) { button ->
                        ConduitButton(
                            DialogAction(if (server.syncProgress) "Sync now" else "Refresh", enabled = !runner.busy) {
                                runner.launch { show(api.syncMediaServer(baseUrl, token, profileId, server.id)) }
                            },
                            button, small = true,
                        )
                        ConduitButton(
                            DialogAction("Disconnect", enabled = !runner.busy, destructive = true) { removing = server },
                            button, small = true, quiet = true,
                        )
                    }
                }
            }
            (runner.error ?: loadError)?.let { ErrorNote(it) }
            SettingsGroup("Connect a media server") {
                MediaServerSettings.forEach { (kind, setting) -> SettingsValueAction(setting, "") { adding = kind } }
            }
            Note("Browse and play your own libraries. Progress syncs both ways.")
        }
        SettingsGroup("Other services") {
            Note("Connect Trakt, Simkl, or MDBList under Settings > Integrations in the conduit web or desktop app.", Modifier.padding(vertical = 13.dp))
        }
    }

    if (profileId == null) return
    val connected = { list: List<MediaServer> -> adding = null; show(list) }
    adding?.let { kind ->
        if (kind == "plex") PlexDialog(profileId, baseUrl, token, api, { adding = null }, connected)
        else PasswordDialog(kind, { address, user, password ->
            connected(api.connectMediaServer(baseUrl, token, profileId, kind, address, user, password))
        }) { adding = null }
    }
    removing?.let { server ->
        ConduitDialog(
            "Disconnect ${server.label}?",
            onDismiss = { removing = null },
            message = "Its libraries leave this profile. Nothing on the server is deleted.",
            confirm = DialogAction("Disconnect", destructive = true) {
                removing = null
                runner.launch {
                    api.disconnectMediaServer(baseUrl, token, profileId, server.id)
                    show(servers.orEmpty().filter { it.id != server.id })
                }
            },
        )
    }
}

@Composable
private fun PasswordDialog(kind: String, connect: suspend (String, String, String) -> Unit, onDismiss: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val runner = rememberRequestRunner()
    ConduitDialog(
        "Connect ${MediaServerNames[kind]}",
        onDismiss = { if (!runner.busy) onDismiss() },
        confirm = DialogAction("Connect", enabled = address.isNotBlank() && username.isNotBlank(), busy = runner.busy) {
            runner.launch { connect(address.trim(), username.trim(), password) }
        },
    ) {
        DialogFields {
            ConduitField(
                address, { address = it }, "Server address", Modifier.fillMaxWidth(),
                placeholder = "http://192.168.1.20:8096",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            ConduitField(
                username, { username = it }, "User name", Modifier.fillMaxWidth(),
                placeholder = if (kind == "silo") "user or user#profile" else null,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
            )
            ConduitField(
                password, { password = it }, "Password", Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            )
            Note("Use an address that both the conduit server and your devices can reach.")
            runner.error?.let { ErrorNote(it) }
        }
    }
}

private sealed interface PlexStep {
    data class Code(val code: String, val url: String) : PlexStep
    data class Users(val handle: String, val users: List<PlexUser>) : PlexStep
    data class Servers(val handle: String, val servers: List<PlexServer>) : PlexStep
}

@Composable
private fun PlexDialog(
    profileId: String,
    baseUrl: String,
    token: String,
    api: ConduitApi,
    onDismiss: () -> Unit,
    onConnected: (List<MediaServer>) -> Unit,
) {
    var step by remember { mutableStateOf<PlexStep?>(null) }
    var locked by remember { mutableStateOf<PlexUser?>(null) }
    var pin by remember { mutableStateOf("") }
    val runner = rememberRequestRunner()
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current

    suspend fun choose(handle: String, user: PlexUser, pin: String? = null) {
        val next = api.plexServers(baseUrl, token, profileId, handle, user.id, pin)
        step = PlexStep.Servers(next.handle, next.servers)
    }
    LaunchedEffect(profileId) {
        runner.run {
            try {
                val code = api.startPlexSignIn(baseUrl, token, profileId)
                step = PlexStep.Code(code.code, code.url)
                val (handle, users) = awaitPlexUsers { api.plexUsers(baseUrl, token, profileId, code.handle) }
                val only = users.singleOrNull()?.takeIf { !it.hasPin }
                // Without a Plex Home there is nobody to choose between.
                if (only != null) choose(handle, only) else step = PlexStep.Users(handle, users)
            } catch (failure: Exception) {
                step = null
                throw failure
            }
        }
    }

    val current = step
    val user = locked
    ConduitDialog(
        "Connect Plex",
        onDismiss = onDismiss,
        confirm = when {
            current is PlexStep.Code -> DialogAction("Copy and open") {
                clipboard.setText(AnnotatedString(current.code))
                uriHandler.openUri(current.url)
            }
            current is PlexStep.Users && user != null -> DialogAction("Continue", enabled = pin.length == 4, busy = runner.busy) {
                runner.launch { choose(current.handle, user, pin) }
            }
            else -> null
        },
    ) {
        DialogFields {
            when (current) {
                null -> if (runner.busy) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                is PlexStep.Code -> {
                    Note("Enter this code at ${current.url.substringAfter("://")}, then come back.")
                    Text(
                        current.code,
                        Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp),
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                is PlexStep.Users -> {
                    Note("Who is this profile for?")
                    current.users.forEach { choice ->
                        DialogChoice(choice.name, choice == user, if (choice.hasPin) "Needs a PIN" else null) {
                            runner.error = null
                            pin = ""
                            locked = choice.takeIf { it.hasPin }
                            if (!choice.hasPin) runner.launch { choose(current.handle, choice) }
                        }
                    }
                    if (user != null) ConduitField(
                        pin, { pin = it.filter(Char::isDigit).take(4) }, "PIN for ${user.name}", Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    )
                }
                is PlexStep.Servers -> {
                    Note(if (current.servers.isEmpty()) "This Plex user has no media servers." else "Choose a server and how to reach it.")
                    current.servers.forEach { server ->
                        val addresses = server.addresses.filter { it.reachable }
                        if (addresses.isEmpty()) Note("The conduit server cannot reach ${server.name}.")
                        addresses.forEach { address ->
                            DialogChoice(server.name, selected = false, address.label) {
                                runner.launch { onConnected(api.connectPlex(baseUrl, token, profileId, current.handle, server.id, address.url)) }
                            }
                        }
                    }
                    if (runner.busy) LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                }
            }
            runner.error?.let { ErrorNote(it) }
        }
    }
}

/** Waits until the code was entered. Gives the handle for the next step and who can be chosen. */
internal suspend fun awaitPlexUsers(load: suspend () -> PlexUsers): Pair<String, List<PlexUser>> =
    withTimeoutOrNull(PlexCodeLife) {
        while (true) {
            delay(PlexPollInterval)
            val answer = try {
                load()
            } catch (final: ServerRequestException) {
                throw final
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The phone may cut the connection while the browser is in front.
                continue
            }
            answer.handle?.let { return@withTimeoutOrNull it to answer.users }
        }
        @Suppress("UNREACHABLE_CODE") null
    } ?: throw IllegalStateException("The code expired. Connect again to get a new one.")

/** The inside of a dialog, which scrolls when the keyboard leaves little room. */
@Composable
private fun DialogFields(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun ErrorNote(text: String) =
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
