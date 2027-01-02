//! Finds settings inside the pages, as in `apps/web/src/lib/settings-search.ts`.

use super::{ENTRIES, Page};
use crate::{
    api::Profile,
    focus::reveal,
    theme::{self, alpha},
    zoom::px,
};
use gpui::{
    App, Bounds, Global, IntoElement, Pixels, RenderOnce, ScrollHandle, SharedString, Task, Window,
    canvas, div, prelude::*,
};
use std::time::Duration;

/// Each line has the page, the heading it is under when that is not its own title, the title and
/// more words to find it by.
macro_rules! settings {
    ($($name:ident: $page:ident, $section:literal, $title:literal, $words:literal;)*) => {
        #[derive(Clone, Copy, Debug, PartialEq)]
        pub enum Setting { $($name),* }

        const SETTINGS: &[(Setting, Page, &str, &str, &str)] =
            &[$((Setting::$name, Page::$page, $section, $title, $words)),*];
    };
}

// Every setting inside the pages. Rows take their title from here, so a new one needs a line.
// Left out are rows for what a profile added and rows that need an account's details to be loaded.
settings! {
    AddProfile: Profile, "Profiles", "Add profile", "profiles new create";
    EditProfile: Profile, "", "Edit profile", "profiles change rename";
    ProfileName: Profile, "Edit profile", "Profile name", "rename";
    KidsProfile: Profile, "Edit profile", "Kids profile", "children";
    AgeLimit: Profile, "Edit profile", "Age limit", "parental rating";
    ProfileAddons: Profile, "Edit profile", "Add-ons", "addons share";
    Avatar: Profile, "Edit profile", "Avatar", "picture image color";
    ProfilePin: Profile, "PINs", "PIN for {profile}", "pins lock code";
    ParentalPin: Profile, "PINs", "Parental PIN", "pins lock code kids";
    RecoveryCodes: Account, "Security", "Recovery codes", "generate backup";
    SignOut: Account, "Session", "Sign out", "logout log";
    AmoledBlack: Appearance, "Theme", "AMOLED black", "oled dark theme";
    AccentColor: Appearance, "Theme", "Accent color", "colour theme";
    PosterTitles: Appearance, "Display", "Poster titles", "labels names";
    PosterRatings: Appearance, "Display", "Ratings on posters", "imdb score";
    HomeBanner: Appearance, "Display", "Home banner", "hero";
    PosterCards: Appearance, "Continue Watching", "Poster cards", "continue watching";
    UpcomingRow: Appearance, "Continue Watching", "Upcoming row", "continue watching episodes";
    BlurEpisodes: Appearance, "Continue Watching", "Blur unwatched episodes", "continue watching spoilers";
    LiveTv: Content, "Sources", "Show Live TV", "iptv channels";
    Addons: Content, "Sources", "Add-ons", "addons stremio install";
    Collections: Content, "", "Collections", "lists";
    NewCollection: Content, "Collections", "New collection", "add create";
    HomeRows: Content, "", "Home rows", "catalogs order rename hide";
    ShowAll: Content, "Home rows", "Show all", "catalogs";
    HideAll: Content, "Home rows", "Hide all", "catalogs";
    ResetRows: Content, "Home rows", "Reset", "catalogs default";
    Resume: Playback, "Player", "Resume behavior", "continue";
    ResumeOnReopen: Playback, "Player", "Offer to resume on reopen", "";
    SavedStreams: Playback, "Player", "Auto-select saved streams", "reuse source";
    OtherSources: Playback, "Player", "Try other sources when one fails", "streams fallback";
    SkipIntro: Playback, "Player", "Skip intro and outro", "credits recap";
    SkipButton: Playback, "Player", "Skip button placement", "intro position";
    Volume: Playback, "Player", "Default volume", "sound audio";
    Autoplay: Playback, "Autoplay", "Automatically continue playback", "autoplay next episode";
    StillWatching: Playback, "Autoplay", "Ask if I'm still watching", "autoplay";
    TorrentCacheSize: Playback, "Torrents", "Cache size", "torrent p2p storage";
    TorrentConnections: Playback, "Torrents", "Connections", "torrent p2p peers speed";
    CachedTorrents: Playback, "Torrents", "Cached torrents", "p2p clear cache";
    AudioLanguage: Playback, "Audio & subtitles", "Preferred audio language", "dub sound";
    PrimarySubtitles: Playback, "Audio & subtitles", "Primary subtitle language", "captions subtitles cc";
    SecondarySubtitles: Playback, "Audio & subtitles", "Secondary subtitle language", "captions subtitles cc";
    ForcedSubtitles: Playback, "Audio & subtitles", "Forced subtitles only", "captions cc";
    SubtitleOutline: Playback, "Audio & subtitles", "Subtitle outline", "captions subtitles cc";
    SubtitleSize: Playback, "Audio & subtitles", "Subtitle size", "captions subtitles cc";
    SubtitlePosition: Playback, "Audio & subtitles", "Subtitle position", "captions subtitles cc";
    ConnectServer: Integrations, "Media servers", "Connect a server", "media jellyfin plex emby silo";
    Trakt: Integrations, "Tracking", "Trakt", "scrobble sync";
    Simkl: Integrations, "Tracking", "Simkl", "scrobble sync";
    MdbList: Integrations, "Tracking", "MDBList", "scrobble sync";
    StremioAddons: Integrations, "Add-ons", "Stremio add-ons", "addons";
    Migrate: Data, "", "Migrate", "import stremio account";
    IncludeUrls: Data, "Export", "Include add-on URLs", "addons";
    ExportProfile: Data, "Export", "Export profile", "backup download json";
    Import: Data, "", "Import", "profile restore backup upload json";
    Supporters: About, "About", "Supporters & contributors", "github";
    Privacy: About, "About", "Privacy policy", "";
    Licenses: About, "About", "Licenses & attribution", "open source";
    RememberProfile: Advanced, "Startup", "Remember last profile", "";
    HardwareAcceleration: Advanced, "Performance", "Desktop hardware acceleration", "gpu decoding";
    ReadAhead: Advanced, "Performance", "Network read-ahead", "buffer cache";
}

impl Setting {
    pub fn title(self) -> &'static str {
        SETTINGS[self as usize].3
    }

    /// Of a tracking service.
    pub fn named(title: &str) -> Option<Self> {
        let mut settings = SETTINGS.iter();
        settings.find(|entry| entry.3 == title).map(|entry| entry.0)
    }

    /// Whether its page shows it.
    fn is_available(self, profile: &Profile, torrents: bool) -> bool {
        match self {
            Self::LiveTv => profile.live_tv.is_some(),
            Self::Collections | Self::NewCollection => profile.collections.is_some(),
            Self::ProfilePin | Self::ParentalPin => profile.parental_pin.is_some(),
            Self::AgeLimit => profile.rating_limit.is_some(),
            Self::TorrentCacheSize | Self::TorrentConnections | Self::CachedTorrents => torrents,
            _ => true,
        }
    }

    /// Goes last into the row. It shows where the setting is after a search.
    pub fn mark(self) -> Mark {
        Mark(self, 0.)
    }

    /// The same for a whole section.
    pub fn mark_around(self) -> Mark {
        Mark(self, -6.)
    }
}

pub struct Found {
    pub page: Page,
    /// Empty for a page.
    pub setting: Option<Setting>,
    pub title: SharedString,
    pub path: SharedString,
    words: String,
}

/// The pages and settings where every typed word starts one of their words. Those found by title
/// come first.
pub fn search(query: &str, profile: &Profile, torrents: bool) -> Vec<Found> {
    let pages = ENTRIES.iter().map(|entry| Found {
        page: entry.page,
        setting: None,
        title: entry.title.into(),
        path: entry.group.into(),
        words: format!("{} {}", entry.group, entry.keywords),
    });
    let settings = SETTINGS
        .iter()
        .filter(|(setting, ..)| setting.is_available(profile, torrents))
        .map(|&(setting, page, section, title, words)| {
            let of = ENTRIES.iter().find(|entry| entry.page == page);
            let of = of.map_or("", |entry| entry.title);
            Found {
                page,
                setting: Some(setting),
                title: title.replace("{profile}", &profile.name).into(),
                path: match section {
                    "" => of.into(),
                    _ => format!("{of} › {section}").into(),
                },
                words: words.into(),
            }
        });
    let typed = words(query);
    if typed.is_empty() {
        return Vec::new();
    }
    let matches = |text: &str| {
        let words = words(text);
        let mut typed = typed.iter();
        typed.all(|typed| words.iter().any(|word| word.starts_with(typed)))
    };
    let (mut found, others): (Vec<_>, Vec<_>) = pages
        .chain(settings)
        .partition(|found| matches(&found.title));
    let others = others.into_iter();
    found.extend(others.filter(|found| matches(&format!("{} {}", found.title, found.words))));
    found
}

fn words(text: &str) -> Vec<String> {
    let text = text.to_lowercase().replace(['\'', '’'], "");
    let words = text.split(|c: char| !c.is_alphanumeric());
    let words = words.filter(|word| !word.is_empty());
    words.map(str::to_owned).collect()
}

/// The setting that a search opened.
struct Target {
    setting: Setting,
    /// What its row scrolls in.
    scroll: ScrollHandle,
    /// How far down its row is. Empty until the row is there.
    top: Option<Pixels>,
    /// Ends the search for the row, and later takes its mark away.
    _end: Task<()>,
}

#[derive(Default)]
struct Shown(Option<Target>);

impl Global for Shown {}

/// Scrolls to this setting and marks it for a moment. Its row may still have to load.
pub fn show(setting: Option<Setting>, scroll: &ScrollHandle, cx: &mut App) {
    let target = setting.map(|setting| Target {
        setting,
        scroll: scroll.clone(),
        top: None,
        _end: end(10_000, cx),
    });
    cx.set_global(Shown(target));
}

fn end(after: u64, cx: &mut App) -> Task<()> {
    cx.spawn(async move |cx| {
        let timer = cx.background_executor().timer(Duration::from_millis(after));
        timer.await;
        cx.update(|cx| {
            cx.set_global(Shown(None));
            cx.refresh_windows();
        });
    })
}

/// Scrolls to the row, and again when something that loads above moves it.
fn place(bounds: Bounds<Pixels>, window: &mut Window, cx: &mut App) {
    let Some(target) = &cx.default_global::<Shown>().0 else {
        return;
    };
    let top = Some(bounds.top() - target.scroll.offset().y);
    if target.top == top {
        return;
    }
    let first = target.top.is_none().then(|| end(2_500, cx));
    if let Some(target) = &mut cx.default_global::<Shown>().0 {
        target.top = top;
        if let Some(end) = first {
            target._end = end;
        }
    }
    let mask = window.content_mask().bounds;
    window.on_next_frame(move |window, cx| reveal(bounds, mask, window, cx));
}

#[derive(IntoElement)]
pub struct Mark(Setting, f32);

impl RenderOnce for Mark {
    fn render(self, _: &mut Window, cx: &mut App) -> impl IntoElement {
        let target = cx.default_global::<Shown>().0.as_ref();
        let shown = target.is_some_and(|target| target.setting == self.0);
        div().absolute().inset(px(self.1)).when(shown, |mark| {
            mark.rounded(px(12.))
                .border_2()
                .border_color(theme::amber_400())
                .bg(alpha(theme::amber_400(), 0.08))
                .child(
                    canvas(
                        |bounds, window, cx| place(bounds, window, cx),
                        |_, (), _, _| {},
                    )
                    .size_full(),
                )
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn profile() -> Profile {
        Profile {
            name: "Sam".into(),
            live_tv: Some(false),
            collections: Some(Vec::new()),
            parental_pin: Some(false),
            rating_limit: Some(None),
            ..Default::default()
        }
    }

    fn titles(query: &str) -> Vec<String> {
        let found = search(query, &profile(), true).into_iter();
        found.map(|found| found.title.to_string()).collect()
    }

    #[test]
    fn every_setting_is_found_by_its_title() {
        for (index, (setting, .., title, _)) in SETTINGS.iter().enumerate() {
            assert_eq!(*setting as usize, index);
            let found = search(&title.replace("{profile}", "Sam"), &profile(), true);
            let found = found.iter().find(|found| found.setting == Some(*setting));
            assert!(found.is_some(), "{title}");
        }
        for entry in &ENTRIES {
            assert!(titles(entry.title).contains(&entry.title.to_owned()));
        }
    }

    #[test]
    fn words_match_from_their_start_in_any_order() {
        let found = search("live tv", &profile(), true);
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].title, "Show Live TV");
        assert_eq!(found[0].path, "Content & discovery › Sources");
        assert_eq!(titles(" TV  liv "), ["Show Live TV"]);
        assert_eq!(titles("im watching"), ["Ask if I'm still watching"]);
        assert_eq!(titles("pin sam"), ["PIN for Sam"]);
        assert!(titles("ive").is_empty() && titles(" & ").is_empty());
    }

    #[test]
    fn extra_words_come_after_titles() {
        assert_eq!(titles("captions").len(), 6);
        assert!(titles("autoplay").contains(&"Automatically continue playback".into()));
        assert!(titles("addons").contains(&"Add-ons".into()));
        assert_eq!(
            titles("home rows")[..2],
            ["Home rows", "Content & discovery"]
        );
        assert_eq!(titles("recovery"), ["Recovery codes", "Account & security"]);
    }

    #[test]
    fn what_is_not_available_stays_out() {
        for query in [
            "live tv",
            "new collection",
            "pin",
            "age limit",
            "cached",
            "cache size",
        ] {
            assert!(!titles(query).is_empty(), "{query}");
            assert!(
                search(query, &Profile::default(), false).is_empty(),
                "{query}"
            );
        }
    }
}
