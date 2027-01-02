package media.conduit.mobile

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerPanelsTest {
    @Test
    fun embeddedSubtitlesComeFirstAndAreWhatALanguagePlays() {
        val languages = subtitleLanguages(
            listOf(
                track("de", "OpenSubtitles", external = true),
                track("en", "A add-on", external = true),
                track("en", "SDH"),
                track("en", "Forced", supported = false),
            ),
            preferredLanguage = "en",
        )
        assertEquals(listOf("en", "de"), languages.map { it.first })
        assertEquals(listOf("Forced", "SDH", "A add-on"), languages.first().second.map(PlayerTrack::name))
        assertEquals("SDH", languages.first().second.firstPlayable().name)
    }

    @Test
    fun whatAnOpenMenuListsStaysInPlace() {
        val places = mutableMapOf<String, Int>()
        val first = listOf(track("fr", "B add-on", external = true), track("fr", "C add-on", external = true))
        fun menu(tracks: List<PlayerTrack>) = subtitleLanguages(tracks, "en").keepPlaces(places).map { (language, rows) -> language to rows.map(PlayerTrack::name) }
        assertEquals(listOf("fr" to listOf("B add-on", "C add-on")), menu(first))
        val later = listOf(track("en", "A add-on", external = true), track("fr", "A add-on", external = true)) + first
        assertEquals(listOf("fr" to listOf("B add-on", "C add-on", "A add-on"), "en" to listOf("A add-on")), menu(later))
    }

    @Test
    fun imagesStayBehindTextThatArrivesLater() {
        val places = mutableMapOf<String, Int>()
        val image = track("de", "Image", external = true).copy(image = true)
        fun menu(tracks: List<PlayerTrack>) = subtitleLanguages(tracks, "en").keepPlaces(places).first().second
        assertEquals("Image", menu(listOf(image)).firstPlayable().name)
        val later = menu(listOf(image, track("de", "Z add-on", external = true)))
        assertEquals(listOf("Z add-on", "Image"), later.map(PlayerTrack::name))
        assertEquals("Z add-on", later.firstPlayable().name)
        assertEquals(
            listOf(true, true, true, true, false, false, false),
            listOf("hdmv_pgs_subtitle", "dvd_subtitle", "application/pgs", "application/vobsub", "subrip", "application/x-subrip", null).map(::isImageSubtitle),
        )
    }

    @Test
    fun audioRowsAlwaysShowTheLanguage() {
        assertEquals("Hungarian · 5.1, AC-3", audio("Dolby Digital", "Hungarian", "ac3", 6).detail)
        val commentary = audio("English (Commentary)", "English", "mp4a.40.2", 2)
        assertEquals("English (Commentary)", commentary.title)
        assertEquals("Stereo, AAC", commentary.detail)
    }

    @Test
    fun streamDetailsUseFamiliarNames() {
        assertEquals("H.264", videoCodecName("avc"))
        assertEquals("H.264", videoCodecName("H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10"))
        assertEquals("HEVC", videoCodecName("hevc"))
        assertEquals("12.3 Mbps", formatBitrate(12_345_678))
        assertEquals("640 kbps", formatBitrate(640_000))
    }

    private fun audio(title: String, language: String, codec: String, channels: Int) =
        audioTrackDisplay(AudioTrackDisplayInfo(title = title, languageName = language, codec = codec, channelCount = channels), "Audio 1")

    private fun track(language: String, name: String, external: Boolean = false, supported: Boolean = true) =
        PlayerTrack("$language-$name", language, language, name, selected = false, supported = supported, external = external, onSelect = {})
}
