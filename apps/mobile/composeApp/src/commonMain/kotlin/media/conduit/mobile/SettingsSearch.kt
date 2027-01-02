package media.conduit.mobile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import media.conduit.mobile.account.BootstrapResponse
import media.conduit.mobile.account.ProfileSummary
import media.conduit.mobile.account.addonProfiles
import media.conduit.mobile.account.addonSource
import media.conduit.mobile.account.canLimitRatings
import media.conduit.mobile.account.pinTargets
import media.conduit.mobile.foundation.DevicePreferences
import media.conduit.mobile.foundation.LocalReducedMotion
import media.conduit.mobile.foundation.PlatformInfo
import media.conduit.mobile.foundation.isIosPlatformName
import media.conduit.mobile.foundation.isIpad

/**
 * Every setting of the phone app, which is what settings search looks through. Rows take their label from here.
 * A page is an entry too, and comes before what is on it. [words] are extra ones to find it by.
 */
internal enum class Setting(val title: String, val page: Setting? = null, words: String = "") {
    // The menu. The words include the section each page is in.
    Profile("Profile", words = "account profiles and viewing stats"),
    Account("Sign-in & security", words = "account password and recovery codes signin login"),
    History("Watch history", words = "general recently watched"),
    Appearance("Appearance & layout", words = "general theme and navigation"),
    Content("Content & discovery", words = "general add-ons addons home rows and notifications"),
    Playback("Playback", words = "general player and subtitles"),
    ProfileData("Profile data", words = "general import and export backup"),
    Integrations("Integrations", words = "general jellyfin plex emby and silo media servers connected sync progress list before add-ons addons"),
    Supporters("Supporters & contributors", words = "about community and open source"),
    Privacy("Privacy policy", words = "about data and privacy details"),
    Licenses("Licenses & attribution", words = "about open-source software"),
    Advanced("Advanced settings", words = "server and diagnostics"),

    SwitchProfile("Switch profile", Profile, "change user"),
    EditProfile("Edit profile", Profile),
    AddProfile("Add profile", SwitchProfile, "new create"),
    ManageProfiles("Manage profiles", SwitchProfile),
    ProfileName("Profile name", EditProfile, "rename"),
    KidsProfile("Kids profile", EditProfile, "children parental"),
    AgeLimit("Age limit", EditProfile, "rating parental"),
    Avatar("Avatar", EditProfile, "picture image color"),
    ProfilePin("Profile PIN", EditProfile, "pin for lock code"),
    ParentalPin("Parental PIN", EditProfile, "lock code"),

    // The page calls it "Enable password" without one, and then also offers "Disable password". Only the server knows.
    ChangePassword("Change password", Account, "enable disable"),
    RecoveryCodes("Generate new recovery codes", Account, "reset"),
    SignOut("Sign out", Account, "signout logout log out"),

    Theme("Theme", Appearance, "dark mode"),
    AmoledBlack("AMOLED black", Appearance, "oled dark"),
    AccentColor("Accent color", Appearance, "colour theme"),
    ReduceAnimations("Reduce animations", Appearance, "motion transitions"),
    AppLanguage("App language", Appearance),
    PosterTitles("Poster titles", Appearance),
    PosterRatings("Ratings on posters", Appearance, "imdb"),
    HomeBanner("Home banner", Appearance, "hero"),
    NavigationStyle("Navigation style", Appearance, "tab bar"),
    NavigationPlacement("Navigation placement", Appearance, "tab bottom bar left rail"),
    PosterCards("Poster cards", Appearance, "continue watching"),
    UpcomingRow("Upcoming row", Appearance, "continue watching episodes"),
    BlurEpisodes("Blur unwatched episodes", Appearance, "continue watching spoilers"),

    Addons("Add-ons", Content, "addons stremio sources install installed manage order remove"),
    ProfileAddons("Add-ons", EditProfile, "addons share link copy"),
    Collections("Collections", Content, "catalogs"),
    HomeRows("Home rows", Content, "catalogs order rename"),
    NewEpisodes("New episodes", Content, "notifications alerts"),
    AddonUrl("Add-on or M3U playlist URL", Addons, "addons install iptv live tv"),
    NewCollection("New collection", Collections, "add create"),
    ShowLiveTv("Show Live TV", HomeRows, "iptv channels m3u"),
    ShowAllRows("Show all", HomeRows, "home rows"),
    HideAllRows("Hide all", HomeRows, "home rows"),
    ResetRows("Reset", HomeRows, "home rows"),

    ExternalPlayer("Use external player", Playback, "vlc mpv"),
    PlayerEngine("Player engine", Playback, "media3 exoplayer mpv"),
    ResumeBehavior("Resume behavior", Playback, "start over"),
    ResumeOnReopen("Offer to resume on reopen", Playback),
    MixAudio("Play audio alongside other apps", Playback, "mix music lock screen"),
    SourceFallback("Try other sources when one fails", Playback, "streams fallback"),
    ReuseStream("Reuse last stream", Playback, "source"),
    AutoPickNext("Auto-pick streams for Next", Playback, "autopick sources"),
    TranslucentPanels("Translucent player panels", Playback, "transparent"),
    CompactControls("Compact player controls", Playback),
    SkipSegments("Skip intro and credits", Playback, "outro"),
    SkipButtonPosition("Skip button position", Playback, "intro"),
    MiniplayerOnBack("Miniplayer on back", Playback, "mini player minimize"),
    TouchGestures("Touch gestures", Playback, "double-tap seek"),
    BrightnessVolumeSwipes("Swipe for brightness and volume", Playback, "gestures"),
    HoldToSpeed("Hold to speed", Playback, "gestures faster"),
    AudioLanguage("Preferred audio language", Playback, "dub"),
    SubtitleLanguage("Primary subtitle language", Playback, "subtitles captions cc"),
    SecondarySubtitleLanguage("Secondary subtitle language", Playback, "subtitles captions cc"),
    ForcedSubtitles("Forced subtitles only", Playback, "captions cc"),
    SubtitleSize("Subtitle size", Playback, "subtitles captions cc font text"),
    SubtitlePosition("Subtitle position", Playback, "subtitles captions cc"),
    SubtitleOutline("Subtitle outline", Playback, "subtitles captions cc"),
    ContinuePlayback("Automatically continue playback", Playback, "autoplay auto-play next episode"),
    StillWatching("Ask if I'm still watching", Playback, "autoplay"),
    AllowP2p("Allow P2P sources", Playback, "torrents peer-to-peer"),
    TorrentCacheSize("Torrent cache size", Playback, "p2p torrents storage"),
    TorrentConnections("Torrent connections", Playback, "p2p torrents peers speed"),
    TorrentCache("Torrent cache", Playback, "p2p torrents clear storage"),

    ExportProfile("Export profile", ProfileData, "backup"),
    IncludeAddonUrls("Include add-on URLs", ExportProfile, "addons backup"),
    ImportProfile("Import profile", ProfileData, "backup restore"),

    Jellyfin("Jellyfin", Integrations, "media server"),
    Plex("Plex", Integrations, "media server"),
    Emby("Emby", Integrations, "media server"),
    Silo("Silo", Integrations, "media server"),

    ReadAhead("Network read-ahead", Advanced, "readahead buffer"),
    HardwareDecoding("Hardware decoding", Advanced, "decoder"),
    RememberProfile("Remember last profile", Advanced, "startup"),
    ContinueWatchingCache("Continue Watching cache", Advanced),
    DebugLogging("Debug logging", Advanced, "diagnostics"),
    DebugLogs("View debug logs", Advanced, "diagnostics copy share clear reproduction"),
    ;

    private val titleWords = title.searchWords()
    private val allWords = titleWords + words.searchWords()

    /** This, and then the pages it is on, from the inside out. */
    val withPages: Sequence<Setting> get() = generateSequence(this) { it.page }
    val path: String get() = withPages.drop(1).toList().asReversed().joinToString(" › ") { it.title }

    /** Whether each of the [typed] words starts one of this setting's. */
    fun matches(typed: List<String>, titleOnly: Boolean = false): Boolean =
        typed.all { word -> (if (titleOnly) titleWords else allWords).any { it.startsWith(word) } }
}

private val WordBreak = Regex("[^\\p{L}\\p{N}]+")

internal fun String.searchWords(): List<String> =
    lowercase().replace("'", "").replace("’", "").split(WordBreak).filter { it.isNotEmpty() }

/** What matches [query], titles first. Empty when it has no words. */
internal fun searchSettings(query: String, support: SettingsSupport): List<Setting> {
    val typed = query.searchWords().ifEmpty { return emptyList() }
    return Setting.entries.filter { it.matches(typed) && support.has(it) }
        .sortedByDescending { it.matches(typed, titleOnly = true) }
}

/** Decides which settings exist here, for the pages as well as for search. */
internal data class SettingsSupport(
    val platform: PlatformInfo,
    val preferences: DevicePreferences,
    val profile: ProfileSummary? = null,
    val bootstrap: BootstrapResponse? = null,
    val p2p: Boolean = p2pAvailable,
) {
    fun has(setting: Setting): Boolean = when (setting) {
        Setting.ExternalPlayer, Setting.PlayerEngine -> !ios
        Setting.MixAudio -> ios
        Setting.SkipButtonPosition -> platform.isIpad()
        Setting.HardwareDecoding -> ios || preferences.androidPlaybackEngine != AndroidPlaybackEngine.Media3
        Setting.AllowP2p, Setting.TorrentCache -> p2p
        Setting.TorrentCacheSize, Setting.TorrentConnections -> p2p && preferences.p2pEnabled
        Setting.ShowLiveTv -> profile?.liveTv != null
        Setting.Collections, Setting.NewCollection -> profile?.collections != null
        Setting.AddonUrl -> profile != null && addonSource(profile, bootstrap?.addonProfiles(profile).orEmpty()) == null
        Setting.AgeLimit -> profile != null && bootstrap?.canLimitRatings() == true
        Setting.ProfilePin, Setting.ParentalPin -> profile != null && bootstrap != null && pinTargets(bootstrap, profile).isNotEmpty()
        // These pages are empty without a profile.
        else -> profile != null || setting.page == null ||
            setting.withPages.none { it == Setting.EditProfile || it == Setting.ProfileData || it == Setting.Integrations }
    }

    private val ios get() = platform.name.isIosPlatformName()
}

/** What was typed, and the [target] row that the page opened from a result has to point out. */
@Stable
internal class SettingsSearch {
    var query by mutableStateOf("")
    var target: Setting? = null
}

/** The default is for TV and the player, which show some of the same rows without search. */
internal val LocalSettingsSearch = staticCompositionLocalOf { SettingsSearch() }

/** The scrolling part of the settings page around a row. */
internal class SettingsViewport(val scroll: ScrollState) {
    var coordinates: LayoutCoordinates? = null
}

internal val LocalSettingsViewport = staticCompositionLocalOf<SettingsViewport?> { null }

/** Scrolls to the row of [setting] and lights it up for a moment, if a search result opened the page for it. */
@Composable
internal fun Modifier.searchTarget(setting: Setting): Modifier {
    val search = LocalSettingsSearch.current
    if (!remember { search.target == setting }) return this
    val viewport = LocalSettingsViewport.current
    val reducedMotion = LocalReducedMotion.current
    val color = MaterialTheme.colorScheme.primary
    // Room for the heading above the row. The page's own bottom padding keeps the last rows clear of the navigation bar.
    val above = with(LocalDensity.current) { 96.dp.roundToPx() }
    val light = remember { Animatable(1f) }
    // Where the row is in the page, however far that is scrolled.
    var rowTop by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        search.target = null
        val following = viewport?.scroll?.let { scroll ->
            launch {
                var scrolledTo = scroll.value
                // Again when something loads above the row, but never against the user.
                snapshotFlow { rowTop }.filterNotNull().takeWhile { scroll.value == scrolledTo }.collect {
                    // At once, because the page itself is still sliding in.
                    scroll.scrollTo(it - above)
                    scrolledTo = scroll.value
                }
            }
        }
        delay(1_500)
        if (reducedMotion) light.snapTo(0f) else light.animateTo(0f, tween(600))
        following?.cancel()
    }
    return onGloballyPositioned { row ->
        rowTop = viewport?.coordinates?.let { viewport.scroll.value + it.localPositionOf(row, Offset.Zero).y.roundToInt() }
    }.drawBehind {
        val side = 8.dp.toPx()
        drawRoundRect(color, Offset(-side, 0f), Size(size.width + 2 * side, size.height), CornerRadius(12.dp.toPx()), alpha = .24f * light.value)
    }
}
