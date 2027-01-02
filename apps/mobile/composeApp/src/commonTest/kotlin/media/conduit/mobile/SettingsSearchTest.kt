package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import media.conduit.mobile.account.BootstrapResponse
import media.conduit.mobile.account.HouseholdSummary
import media.conduit.mobile.account.MediaServerNames
import media.conduit.mobile.account.ProfileSummary
import media.conduit.mobile.foundation.DevicePreferences
import media.conduit.mobile.foundation.PlatformInfo

class SettingsSearchTest {
    private val preferences = DevicePreferences(p2pEnabled = true, androidPlaybackEngine = AndroidPlaybackEngine.Automatic)
    private val profile = ProfileSummary("a", "Ada", false, collections = emptyList(), addonSourceProfileId = null, ratingLimit = null, liveTv = false)
    private val android = support(PlatformInfo("Android", "16", "test"))
    private val ipad = support(PlatformInfo("iPadOS", "26", "test", isTablet = true))

    private fun support(platform: PlatformInfo, profile: ProfileSummary = this.profile, pins: Boolean? = false, tmdb: Boolean = true) = SettingsSupport(
        platform, preferences, profile, BootstrapResponse(listOf(HouseholdSummary("h", "Home", "owner", listOf(profile), pins)), tmdbEnabled = tmdb), p2p = true,
    )

    private fun find(query: String, support: SettingsSupport = android) = searchSettings(query, support)

    @Test
    fun everySettingIsFoundByItsOwnTitle() {
        Setting.entries.forEach { setting ->
            val found = listOf(android, ipad).filter { it.has(setting) }.map { find(setting.title, it) }
            assertTrue(found.isNotEmpty() && found.all { setting in it }, setting.title)
        }
    }

    @Test
    fun wordsMatchFromTheirStartInAnyOrder() {
        assertEquals(listOf(Setting.ShowLiveTv, Setting.AddonUrl), find("live tv"))
        assertEquals(find("live tv"), find("  TV li "))
        assertEquals(emptyList(), find("ive tv"))
        assertEquals(emptyList(), find("live radio"))
        assertEquals(listOf(Setting.StillWatching), find("i'm still"))
        assertEquals(find("im still"), find("I’m still"))
    }

    @Test
    fun aSearchWithoutWordsFindsNothing() {
        listOf("", "  ", "&").forEach { assertEquals(emptyList(), find(it)) }
    }

    @Test
    fun extraWordsMatchAfterTitles() {
        assertEquals(
            listOf(Setting.SubtitleLanguage, Setting.SecondarySubtitleLanguage, Setting.ForcedSubtitles, Setting.SubtitleSize, Setting.SubtitlePosition, Setting.SubtitleOutline),
            find("captions"),
        )
        assertTrue(Setting.ContinuePlayback in find("autoplay"))
        assertTrue(find("addons").containsAll(listOf(Setting.Addons, Setting.ProfileAddons, Setting.AddonUrl)))
        assertEquals(Setting.Playback, find("playback").first())
        val poster = find("theme")
        assertEquals(Setting.Theme, poster.first())
        assertTrue(Setting.Appearance in poster)
    }

    @Test
    fun whatTheMenuFoundBeforeIsStillFound() {
        mapOf(
            Setting.Profile to "Account Profile Profiles and viewing stats",
            Setting.Account to "Account Sign-in & security Password and recovery codes",
            Setting.History to "General Watch history Recently watched",
            Setting.Appearance to "General Appearance & layout Theme and navigation",
            Setting.Content to "General Content & discovery Add-ons, home rows, and notifications",
            Setting.Playback to "General Playback Player and subtitles",
            Setting.ProfileData to "General Profile data Import and export",
            Setting.Integrations to "General Integrations Jellyfin, Plex, Emby, and Silo",
            Setting.Supporters to "About Supporters & contributors Community and open source",
            Setting.Privacy to "About Privacy policy Data and privacy details",
            Setting.Licenses to "About Licenses & attribution Open-source software",
            Setting.Advanced to "Advanced Advanced settings Server and diagnostics",
        ).forEach { (page, text) -> assertTrue(page in find(text), text) }
    }

    @Test
    fun unavailableSettingsStayOut() {
        val old = support(android.platform, profile.copy(collections = null, liveTv = null), pins = null, tmdb = false)
        listOf(Setting.ShowLiveTv, Setting.Collections, Setting.NewCollection, Setting.ProfilePin, Setting.ParentalPin, Setting.AgeLimit).forEach {
            assertTrue(it in find(it.title), it.title)
            assertFalse(it in find(it.title, old), it.title)
        }
        listOf(Setting.ExternalPlayer, Setting.PlayerEngine).forEach { assertFalse(it in find(it.title, ipad), it.title) }
        listOf(Setting.MixAudio, Setting.SkipButtonPosition).forEach { assertFalse(it in find(it.title), it.title) }
        val media3 = android.copy(preferences = preferences.copy(androidPlaybackEngine = AndroidPlaybackEngine.Media3))
        assertEquals(emptyList(), find("hardware decoding", media3))
        assertEquals(emptyList(), find("torrent", android.copy(p2p = false)))
        assertEquals(listOf(Setting.TorrentCache, Setting.AllowP2p), find("torrent", android.copy(preferences = preferences.copy(p2pEnabled = false))))
        assertEquals(emptyList(), find("edit profile", android.copy(profile = null)))
    }

    @Test
    fun resultsSayWhereTheyAre() {
        assertEquals("Content & discovery › Home rows", Setting.ShowLiveTv.path)
        assertEquals("Profile data › Export profile", Setting.IncludeAddonUrls.path)
    }

    @Test
    fun everyMediaServerIsListed() {
        assertEquals(MediaServerNames.toList(), MediaServerSettings.map { (kind, setting) -> kind to setting.title })
    }
}
