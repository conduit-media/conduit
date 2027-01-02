//! This device's settings, as in `apps/web/src/lib/preferences.ts`. The file has
//! the web app's names, so a profile export carries them over.

use crate::{languages::Languages, store};
use conduit_core::language::track_language_code;
use parking_lot::{Mutex, RwLock};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::{ops::RangeInclusive, sync::LazyLock};

const FILE: &str = "preferences.json";
/// Follows the system's language.
pub const SYSTEM: &str = "auto";

pub const SUBTITLE_SIZE: RangeInclusive<u32> = 75..=200;
pub const SUBTITLE_POSITION: RangeInclusive<u32> = 10..=100;
pub const READ_AHEAD: RangeInclusive<u32> = 10..=120;
pub const VOLUME: RangeInclusive<u32> = 0..=100;
/// In MiB. The engine's own default is 2048.
pub const TORRENT_CACHE: [u32; 5] = [512, 1024, 2048, 5120, 10240];
pub const FALLBACK_TRIES: RangeInclusive<u32> = 0..=10;
pub const ZOOM: RangeInclusive<u32> = 50..=200;

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Side {
    Left,
    Right,
}

/// What the calendar shows.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum CalendarView {
    Month,
    Upcoming,
}

/// What a click on a source does when the video was left partway.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ResumeBehavior {
    Ask,
    Always,
    Restart,
}

/// The color of buttons, progress and highlights. `theme` has the shades.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Accent {
    Amber,
    Blue,
    Purple,
    Pink,
    Green,
}

/// How hard to try to get a torrent. `conduit-p2p` has the limits.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TorrentConnections {
    Soft,
    Balanced,
    Fast,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Preferences {
    pub audio_language: String,
    pub subtitle_language: String,
    pub secondary_subtitle_language: Option<String>,
    pub forced_subtitles_only: bool,
    pub subtitle_outline: bool,
    pub subtitle_size: u32,
    pub subtitle_position: u32,
    pub resume_behavior: ResumeBehavior,
    pub auto_select_saved_streams: bool,
    /// How many other sources are tried when one fails. 0 turns it off.
    pub source_fallback_tries: u32,
    /// Offers the title that was playing when the app closed.
    pub resume_on_reopen: bool,
    pub skip_segments: bool,
    pub skip_button_placement: Side,
    pub autoplay: bool,
    pub ask_still_watching: bool,
    pub volume: u32,
    /// Evens out loud and quiet sounds. Not in the web app.
    pub night_mode: bool,
    pub hardware_acceleration: bool,
    pub read_ahead_seconds: u32,
    /// One of `TORRENT_CACHE`. Not in the web app, which plays no torrents.
    pub torrent_cache_mib: u32,
    pub torrent_connections: TorrentConnections,
    pub remember_last_profile: bool,
    pub amoled_black: bool,
    pub accent: Accent,
    /// Titles under posters. Continue Watching always has them, for the episode.
    pub poster_titles: bool,
    /// IMDb ratings on posters, where the catalog has them.
    pub poster_ratings: bool,
    /// One large title at the top of Home.
    pub home_hero: bool,
    /// Posters instead of wide pictures in Continue Watching on Home.
    pub continue_posters: bool,
    /// Episodes that are not out yet get a row of their own on Home.
    pub upcoming_row: bool,
    /// Hides what happens in an episode until it is started. Only in Continue
    /// Watching.
    pub blur_episodes: bool,
    /// What the calendar opens with: the view used last.
    pub calendar_view: CalendarView,
    /// The library in rows by status, and not as one grid.
    pub library_by_status: bool,
    /// The size of everything, in percent. Not in the web app: browsers have it.
    pub zoom: u32,
    /// Whose sources a title's page lists. `None` lists everyone's.
    pub last_stream_addon_id: Option<String>,
}

impl Default for Preferences {
    fn default() -> Self {
        Self {
            audio_language: "en".into(),
            subtitle_language: "en".into(),
            secondary_subtitle_language: None,
            forced_subtitles_only: false,
            subtitle_outline: true,
            subtitle_size: 100,
            subtitle_position: 90,
            resume_behavior: ResumeBehavior::Ask,
            auto_select_saved_streams: false,
            source_fallback_tries: 3,
            resume_on_reopen: false,
            skip_segments: true,
            skip_button_placement: Side::Left,
            autoplay: true,
            ask_still_watching: false,
            volume: 100,
            night_mode: false,
            hardware_acceleration: true,
            // The web app starts with 30. More helps with slow sources, and mpv
            // is limited to 150 MiB either way.
            read_ahead_seconds: 120,
            torrent_cache_mib: 2048,
            torrent_connections: TorrentConnections::Balanced,
            remember_last_profile: true,
            amoled_black: false,
            accent: Accent::Amber,
            poster_titles: true,
            poster_ratings: false,
            home_hero: false,
            continue_posters: false,
            upcoming_row: false,
            blur_episodes: false,
            calendar_view: CalendarView::Month,
            library_by_status: false,
            zoom: 100,
            last_stream_addon_id: None,
        }
    }
}

impl Preferences {
    /// Takes over values from an exported profile. Ones that do not fit are
    /// skipped.
    pub fn import(&mut self, values: &Map<String, Value>) {
        let Ok(mut current) = serde_json::to_value(&*self) else {
            return;
        };
        for (name, value) in values {
            if current.get(name).is_none() {
                continue;
            }
            let previous = std::mem::replace(&mut current[name], value.clone());
            match serde_json::from_value::<Self>(current.clone()) {
                Ok(next) => *self = next.clamped(),
                Err(_) => current[name] = previous,
            }
        }
    }

    fn clamped(mut self) -> Self {
        let clamp = |value: &mut u32, range: RangeInclusive<u32>| {
            *value = (*value).clamp(*range.start(), *range.end());
        };
        clamp(&mut self.subtitle_size, SUBTITLE_SIZE);
        clamp(&mut self.subtitle_position, SUBTITLE_POSITION);
        clamp(&mut self.read_ahead_seconds, READ_AHEAD);
        clamp(&mut self.volume, VOLUME);
        clamp(&mut self.source_fallback_tries, FALLBACK_TRIES);
        clamp(&mut self.zoom, ZOOM);
        if !TORRENT_CACHE.contains(&self.torrent_cache_mib) {
            self.torrent_cache_mib = Self::default().torrent_cache_mib;
        }
        self
    }

    /// What to look for in a video that has no languages of its own yet.
    pub fn languages(&self) -> Languages {
        Languages {
            audio: resolve(&self.audio_language),
            subtitles: resolve(&self.subtitle_language),
            second_subtitles: self.secondary_subtitle_language.as_deref().map(resolve),
            forced_only: self.forced_subtitles_only,
        }
    }
}

fn resolve(language: &str) -> String {
    if language != SYSTEM {
        return language.to_owned();
    }
    let system = sys_locale::get_locale();
    track_language_code(system.as_deref(), None).unwrap_or_else(|| "en".into())
}

static CURRENT: LazyLock<RwLock<Preferences>> = LazyLock::new(|| {
    let saved: Preferences = store::read(FILE).unwrap_or_default();
    RwLock::new(saved.clamped())
});

pub fn get() -> Preferences {
    CURRENT.read().clone()
}

pub fn accent() -> Accent {
    CURRENT.read().accent
}

pub fn poster_titles() -> bool {
    CURRENT.read().poster_titles
}

pub fn poster_ratings() -> bool {
    CURRENT.read().poster_ratings
}

pub fn home_hero() -> bool {
    CURRENT.read().home_hero
}

pub fn continue_posters() -> bool {
    CURRENT.read().continue_posters
}

pub fn upcoming_row() -> bool {
    CURRENT.read().upcoming_row
}

pub fn blur_episodes() -> bool {
    CURRENT.read().blur_episodes
}

pub fn library_by_status() -> bool {
    CURRENT.read().library_by_status
}

pub fn update(change: impl FnOnce(&mut Preferences)) {
    change(&mut CURRENT.write());
}

/// Writes what `update` changed. Call this off the UI thread.
pub fn save() {
    static WRITING: Mutex<()> = Mutex::new(());
    // The last call to get here writes the newest state.
    let _writing = WRITING.lock();
    if let Err(error) = store::write(FILE, &get()) {
        eprintln!("could not save the settings: {error:#}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn missing_values_use_defaults_and_numbers_stay_in_range() {
        let saved = json!({
            "subtitleSize": 900, "volume": 40, "skipButtonPlacement": "right", "torrentCacheMib": 3,
        });
        let read: Preferences = serde_json::from_value(saved).unwrap();
        let expected = Preferences {
            subtitle_size: 200,
            volume: 40,
            skip_button_placement: Side::Right,
            ..Default::default()
        };
        assert_eq!(read.clamped(), expected);
    }

    #[test]
    fn imports_skip_values_that_do_not_fit() {
        let mut preferences = Preferences::default();
        let values = json!({
            "audioLanguage": "ja",
            "subtitleLanguage": 5,
            "secondarySubtitleLanguage": "de",
            "volume": 400,
            "autoplay": "yes",
            "accent": "blue",
            "nightMode": true,
            "posterTitles": false,
            "theme": "dark",
        });
        preferences.import(values.as_object().unwrap());
        let expected = Preferences {
            audio_language: "ja".into(),
            secondary_subtitle_language: Some("de".into()),
            accent: Accent::Blue,
            night_mode: true,
            poster_titles: false,
            ..Default::default()
        };
        assert_eq!(preferences, expected);
    }

    #[test]
    fn the_system_language_becomes_a_real_one() {
        assert_eq!(resolve("ja"), "ja");
        assert_ne!(resolve(SYSTEM), SYSTEM);
    }
}
