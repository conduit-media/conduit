//! The settings page, as in `apps/web/src/components/settings-view.tsx`.
//! Settings that would do nothing in this app are left out.

mod account;
mod collections;
mod data;
mod home_rows;
mod integrations;
mod media_servers;
mod migrate;
mod pins;
mod profile;
mod search;
mod torrents;

use crate::{
    api::{Accounts, Addon, Api, Profile},
    collections::Collection,
    focus::Press as _,
    input::{Kind, TextField},
    page::{PADDING, card, section},
    preferences::{
        self, Accent, Preferences, READ_AHEAD, ResumeBehavior, SUBTITLE_POSITION, SUBTITLE_SIZE,
        Side, VOLUME,
    },
    scrollbar::scrollbar,
    select::select,
    slider::{Look, slider},
    theme::{self, alpha, icon},
    torrent,
    zoom::px,
};
use account::AccountSettings;
use collections::Collections;
use conduit_core::{home::HomeRowSetting, language::playback_languages};
use data::DataSettings;
use gpui::{
    App, Context, Div, Entity, EventEmitter, IntoElement, Render, ScrollHandle, SharedString,
    Stateful, Task, Window, div, prelude::*,
};
use home_rows::HomeRows;
use integrations::Integrations;
use media_servers::MediaServers;
use profile::ProfileSettings;
use search::{Found, Setting};
use std::{ops::RangeInclusive, sync::Arc, time::Duration};
use torrents::TorrentCache;

const REPOSITORY: &str = "https://github.com/conduit-media/conduit";
/// The space between columns, between sections and beside the content.
const GAP: f32 = 28.;
/// The width of the sidebar.
const SIDEBAR: f32 = 240.;

const ACCENTS: [(Accent, &str); 5] = [
    (Accent::Amber, "Amber"),
    (Accent::Blue, "Blue"),
    (Accent::Purple, "Purple"),
    (Accent::Pink, "Pink"),
    (Accent::Green, "Green"),
];

const RESUME: [(ResumeBehavior, &str); 3] = [
    (ResumeBehavior::Ask, "Ask every time"),
    (ResumeBehavior::Always, "Always resume"),
    (ResumeBehavior::Restart, "Start over"),
];

/// How many other sources to try when one fails.
const FALLBACK: [(u32, &str); 6] = [
    (0, "Off"),
    (1, "1 source"),
    (2, "2 sources"),
    (3, "3 sources"),
    (5, "5 sources"),
    (10, "10 sources"),
];

pub enum SettingsEvent {
    /// Profiles changed on the server.
    Profiles(Arc<Accounts>),
    /// Opens a profile.
    Open(String),
    /// The open profile's rows on Home changed.
    HomeRows(Vec<HomeRowSetting>),
    LiveTv(bool),
    /// The open profile's collections changed.
    Collections(Vec<Collection>),
    /// Media servers changed, or what was watched on them.
    MediaServers,
    AddOns,
    Updates,
    /// Shows this page now. The next visit starts there.
    Turned(Page),
    /// A tracking service brought history and library changes.
    Synced,
    /// The profile got new add-ons, library entries and history.
    Imported,
    SignOut,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Page {
    Profile,
    Account,
    Appearance,
    Content,
    Playback,
    Integrations,
    Data,
    /// Has a place of its own in the sidebar.
    Updates,
    About,
    Advanced,
}

struct Entry {
    page: Page,
    group: &'static str,
    title: &'static str,
    /// More words to find it by.
    keywords: &'static str,
    icon: &'static str,
}

/// In order, with the entries of a group next to each other.
const ENTRIES: [Entry; 10] = [
    Entry {
        page: Page::Profile,
        group: "Account",
        title: "Profile",
        keywords: "identity and viewing profile name kids household",
        icon: "user-round",
    },
    Entry {
        page: Page::Account,
        group: "Account",
        title: "Account & security",
        keywords: "new local password and recovery login oauth codes sign out disable",
        icon: "shield-check",
    },
    Entry {
        page: Page::Appearance,
        group: "General",
        title: "Appearance & layout",
        keywords: "theme and display amoled black accent color poster titles labels",
        icon: "palette",
    },
    Entry {
        page: Page::Content,
        group: "General",
        title: "Content & discovery",
        keywords: "add-ons catalogs and search sources stremio home rows \
                   catalogs collections order rename hide",
        icon: "puzzle",
    },
    Entry {
        page: Page::Playback,
        group: "General",
        title: "Playback",
        keywords: "player subtitles and behavior audio language autoplay volume \
                   resume stream source auto select forced still watching skip intro outro \
                   torrent p2p cache peers connections",
        icon: "circle-play",
    },
    Entry {
        page: Page::Integrations,
        group: "General",
        title: "Integrations",
        keywords: "connected media services servers jellyfin plex emby silo trakt simkl \
                   mdblist scrobble sync watchlist history progress list before add-ons",
        icon: "link-horizontal",
    },
    Entry {
        page: Page::Data,
        group: "General",
        title: "Your data",
        keywords: "import export and portability backup transfer json \
                   library history migrate stremio nuvio",
        icon: "database",
    },
    Entry {
        page: Page::Updates,
        group: "About",
        title: "Updates",
        keywords: "client and server versions stable nightly release version update",
        icon: "download",
    },
    Entry {
        page: Page::About,
        group: "About",
        title: "About conduit",
        keywords: "project privacy and licenses contributors supporters attribution version",
        icon: "badge-info",
    },
    Entry {
        page: Page::Advanced,
        group: "Advanced",
        title: "Advanced settings",
        keywords: "performance and diagnostics cache hardware read ahead server remember profile",
        icon: "sliders-horizontal",
    },
];

/// The pages that keep something of their own.
enum Content {
    Profile(Entity<ProfileSettings>),
    Account(Entity<AccountSettings>),
    /// Servers without collections only have the rows on Home.
    Discovery(Option<Entity<Collections>>, Entity<HomeRows>),
    Integrations(Entity<MediaServers>, Entity<Integrations>),
    Data(Entity<DataSettings>),
    /// Builds without the torrent helper have no cache to show.
    Playback(Option<Entity<TorrentCache>>),
    Plain,
}

pub struct SettingsPage {
    api: Api,
    accounts: Arc<Accounts>,
    profile: Arc<Profile>,
    addons: Arc<[Addon]>,
    page: Page,
    content: Content,
    search: Entity<TextField>,
    /// What the sidebar shows results for. Each search starts at its first one.
    searching: String,
    /// The setting that a search opened.
    chosen: Option<Setting>,
    /// The slider being dragged.
    dragging: Option<&'static str>,
    /// Hides the note that a change was saved.
    saved: Option<Task<()>>,
    saving_live: bool,
    live_error: Option<SharedString>,
    scroll: ScrollHandle,
    /// That of the sidebar.
    entries: ScrollHandle,
}

impl EventEmitter<SettingsEvent> for SettingsPage {}

impl SettingsPage {
    pub fn scroll_to_top(&self, cx: &mut Context<Self>) {
        self.scroll.set_offset(Default::default());
        cx.notify();
    }

    pub fn new(
        api: Api,
        accounts: Arc<Accounts>,
        profile: Arc<Profile>,
        addons: Arc<[Addon]>,
        first: Page,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Self {
        let search = cx.new(|cx| TextField::new("", "Search settings", Kind::Search, cx).compact());
        cx.observe(&search, |this: &mut Self, _, cx| {
            let searching = this.search.read(cx).text().to_owned();
            if this.searching != searching {
                this.searching = searching;
                this.entries.set_offset(Default::default());
            }
            cx.notify();
        })
        .detach();
        let mut page = Self {
            api,
            accounts,
            profile,
            addons,
            page: first,
            content: Content::Plain,
            search,
            searching: String::new(),
            chosen: None,
            dragging: None,
            saved: None,
            saving_live: false,
            live_error: None,
            scroll: ScrollHandle::new(),
            entries: ScrollHandle::new(),
        };
        page.open(first, window, cx);
        page
    }

    /// The profile's add-ons changed while the page was open.
    pub fn set_addons(&mut self, addons: Arc<[Addon]>, cx: &mut Context<Self>) {
        self.addons = addons;
        cx.notify();
    }

    fn profile_settings(&self, cx: &mut Context<Self>) -> Entity<ProfileSettings> {
        let (api, page) = (self.api.clone(), cx.weak_entity());
        let (accounts, profile) = (self.accounts.clone(), self.profile.clone());
        cx.new(|cx| ProfileSettings::new(api, page, accounts, &profile, cx))
    }

    /// Opens a page, at a setting when the search found one.
    fn choose(
        &mut self,
        page: Page,
        setting: Option<Setting>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if setting.is_none() || page != self.page {
            self.open(page, window, cx);
        } else if let Content::Profile(content) = &self.content
            && setting != Some(Setting::AddProfile)
        {
            // Another one may be open in the editor.
            content.update(cx, |content, cx| content.select(&self.profile, cx));
        }
        self.chosen = setting;
        // Rows of the long profile editor have no mark, so that opens at its top.
        self.scroll_to_top(cx);
        search::show(setting, &self.scroll, cx);
    }

    fn open(&mut self, page: Page, window: &mut Window, cx: &mut Context<Self>) {
        if page == Page::Updates {
            return cx.emit(SettingsEvent::Updates);
        }
        cx.emit(SettingsEvent::Turned(page));
        self.page = page;
        self.scroll = ScrollHandle::new();
        search::show(None, &self.scroll, cx);
        let (api, this) = (self.api.clone(), cx.weak_entity());
        self.content = match page {
            Page::Profile => Content::Profile(self.profile_settings(cx)),
            Page::Account => Content::Account(cx.new(|cx| AccountSettings::new(api, this, cx))),
            Page::Content => {
                let (profile, addons) = (self.profile.clone(), self.addons.clone());
                let collections = profile.collections.clone().map(|collections| {
                    let (api, page, profile) = (api.clone(), this.clone(), profile.id.clone());
                    let tmdb = self.accounts.tmdb_lists;
                    cx.new(|_| Collections::new(api, page, profile, collections, &addons, tmdb))
                });
                let rows = cx.new(|cx| HomeRows::new(api, this, profile, &addons, window, cx));
                Content::Discovery(collections, rows)
            }
            Page::Integrations => {
                let profile = self.profile.id.clone();
                let servers = {
                    let (api, page, profile) = (api.clone(), this.clone(), profile.clone());
                    cx.new(|cx| MediaServers::new(api, page, profile, cx))
                };
                let integrations = cx.new(|cx| Integrations::new(api, this, profile, cx));
                Content::Integrations(servers, integrations)
            }
            Page::Data => {
                let profile = self.profile.clone();
                Content::Data(cx.new(|cx| DataSettings::new(api, this, profile, cx)))
            }
            Page::Playback => {
                let cache = torrent::available().then(|| cx.new(TorrentCache::new));
                Content::Playback(cache)
            }
            _ => Content::Plain,
        };
        cx.notify();
    }

    fn profiles_changed(&mut self, accounts: Arc<Accounts>, cx: &mut Context<Self>) {
        let mut profiles = accounts.profiles.iter();
        if let Some(profile) = profiles.find(|profile| profile.id == self.profile.id) {
            self.profile = Arc::new(profile.clone());
        }
        self.accounts = accounts.clone();
        if let Content::Profile(profile) = &self.content {
            let profile = profile.clone();
            let accounts = accounts.clone();
            // The profile's settings may be what called this.
            cx.defer(move |cx| profile.update(cx, |page, cx| page.set_profiles(&accounts, cx)));
        }
        cx.emit(SettingsEvent::Profiles(accounts));
    }

    fn home_rows_changed(&mut self, rows: Vec<HomeRowSetting>, cx: &mut Context<Self>) {
        Arc::make_mut(&mut self.profile).home_rows = rows.clone();
        cx.emit(SettingsEvent::HomeRows(rows));
    }

    fn collections_changed(
        &mut self,
        collections: Vec<Collection>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        Arc::make_mut(&mut self.profile).collections = Some(collections.clone());
        if let Content::Discovery(_, rows) = &self.content {
            rows.update(cx, |rows, cx| {
                rows.set_collections(collections.clone(), window, cx);
            });
        }
        cx.emit(SettingsEvent::Collections(collections));
    }

    fn change(&mut self, change: impl FnOnce(&mut Preferences), cx: &mut Context<Self>) {
        preferences::update(change);
        cx.background_executor()
            .spawn(async { preferences::save() })
            .detach();
        self.saved = Some(cx.spawn(async move |this, cx| {
            cx.background_executor()
                .timer(Duration::from_millis(1200))
                .await;
            let _ = this.update(cx, |this, cx| {
                this.saved = None;
                cx.notify();
            });
        }));
        cx.notify();
    }

    fn toggle(
        &self,
        setting: Setting,
        description: &'static str,
        on: bool,
        change: fn(&mut Preferences, bool),
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        div()
            .id(setting.title())
            .p(px(20.))
            .flex()
            .items_center()
            .justify_between()
            .gap(px(24.))
            .cursor_pointer()
            .child(labeled(setting.title(), description, 4.))
            .child(theme::switch(on))
            .child(setting.mark())
            .on_press(cx.listener(move |this, _, _, cx| this.change(|p| change(p, !on), cx)))
    }

    /// A row with a dropdown. `change` gets the place of the new choice.
    fn choice(
        &self,
        (setting, description): (Setting, &'static str),
        options: Vec<SharedString>,
        chosen: usize,
        change: impl Fn(&mut Preferences, usize) + 'static,
        cx: &mut Context<Self>,
    ) -> Div {
        let this = cx.entity();
        let change = std::rc::Rc::new(change);
        let field = select(
            setting.title(),
            options,
            chosen,
            false,
            move |index, _, cx| {
                let change = change.clone();
                this.update(cx, |this, cx| this.change(|p| change(p, index), cx));
            },
        );
        row(setting, description).child(field.flex_none())
    }

    fn language(
        &self,
        text: (Setting, &'static str),
        chosen: Option<&str>,
        none: bool,
        change: fn(&mut Preferences, Option<String>),
        cx: &mut Context<Self>,
    ) -> Div {
        let system = [(Some(preferences::SYSTEM), "System default")];
        let languages = playback_languages();
        let languages = languages.iter().map(|known| (Some(known.code), known.name));
        let options: Vec<_> = none
            .then_some((None, "None"))
            .into_iter()
            .chain(system)
            .chain(languages)
            .collect();
        let place = options.iter().position(|(code, _)| *code == chosen);
        let labels = options.iter().map(|(_, label)| (*label).into()).collect();
        let change = move |preferences: &mut Preferences, index: usize| {
            change(preferences, options[index].0.map(str::to_owned));
        };
        self.choice(text, labels, place.unwrap_or_default(), change, cx)
    }

    fn range(
        &self,
        (setting, description, suffix): (Setting, &'static str, &'static str),
        value: u32,
        (range, step): (RangeInclusive<u32>, u32),
        change: fn(&mut Preferences, u32),
        cx: &mut Context<Self>,
    ) -> Div {
        let label = setting.title();
        let (from, to) = (*range.start(), *range.end());
        let fraction = (value - from) as f32 / (to - from) as f32;
        let this = cx.entity();
        let dragging = self.dragging == Some(label);
        let look = Look {
            track: 6.,
            thumb: 16.,
            color: theme::amber_400(),
            buffered: 0.,
            marks: Vec::new(),
            ring: true,
        };
        let slider = slider(dragging, fraction, look, move |fraction, done, cx| {
            let steps = (fraction * (to - from) as f32 / step as f32).round() as u32;
            this.update(cx, |this, cx| {
                this.dragging = (!done).then_some(label);
                let next = from + steps * step;
                if next == value {
                    cx.notify();
                } else {
                    this.change(|preferences| change(preferences, next), cx);
                }
            });
        });
        div()
            .p(px(20.))
            .child(
                div()
                    .flex()
                    .items_start()
                    .justify_between()
                    .gap(px(16.))
                    .child(labeled(label, description, 4.))
                    .child(
                        div()
                            .flex_none()
                            .px(px(10.))
                            .py(px(4.))
                            .rounded(px(8.))
                            .bg(theme::zinc_800())
                            .text_size(px(12.))
                            .line_height(px(16.))
                            .font_weight(theme::SEMIBOLD)
                            .text_color(theme::zinc_300())
                            .child(format!("{value}{suffix}")),
                    ),
            )
            .child(div().mt(px(16.)).child(slider))
            .child(setting.mark())
    }

    fn appearance(&self, preferences: &Preferences, cx: &mut Context<Self>) -> Div {
        let black = self.toggle(
            Setting::AmoledBlack,
            "Use pure black backgrounds throughout the app.",
            preferences.amoled_black,
            |preferences, on| preferences.amoled_black = on,
            cx,
        );
        let accent = row(Setting::AccentColor, "Buttons, progress, and highlights")
            .child(self.accents(preferences.accent, cx));
        let titles = self.toggle(
            Setting::PosterTitles,
            "Show titles under posters.",
            preferences.poster_titles,
            |preferences, on| preferences.poster_titles = on,
            cx,
        );
        let ratings = self.toggle(
            Setting::PosterRatings,
            "Show the IMDb rating when a catalog includes it.",
            preferences.poster_ratings,
            |preferences, on| preferences.poster_ratings = on,
            cx,
        );
        let hero = self.toggle(
            Setting::HomeBanner,
            "Show large titles at the top of Home.",
            preferences.home_hero,
            |preferences, on| preferences.home_hero = on,
            cx,
        );
        let posters = self.toggle(
            Setting::PosterCards,
            "Show posters instead of wide pictures on Home.",
            preferences.continue_posters,
            |preferences, on| preferences.continue_posters = on,
            cx,
        );
        let upcoming = self.toggle(
            Setting::UpcomingRow,
            "Move episodes that are not out yet to their own row on Home.",
            preferences.upcoming_row,
            |preferences, on| preferences.upcoming_row = on,
            cx,
        );
        let blur = self.toggle(
            Setting::BlurEpisodes,
            "Hide the picture of an episode until you start it. Posters stay clear.",
            preferences.blur_episodes,
            |preferences, on| preferences.blur_episodes = on,
            cx,
        );
        sections([
            titled(
                "Theme",
                [black.into_any_element(), accent.into_any_element()],
            ),
            titled("Display", [titles, ratings, hero]),
            titled("Continue Watching", [posters, upcoming, blur]),
        ])
    }

    fn accents(&self, chosen: Accent, cx: &mut Context<Self>) -> Div {
        let swatches = ACCENTS.map(|(accent, name)| {
            div()
                .id(name)
                .size(px(28.))
                .flex()
                .items_center()
                .justify_center()
                .rounded_full()
                .bg(theme::swatch(accent))
                .cursor_pointer()
                .tooltip(theme::tip(name))
                .children(
                    (accent == chosen)
                        .then(|| icon("check", px(16.)).text_color(theme::zinc_950())),
                )
                .on_press(cx.listener(move |this, _, _, cx| {
                    this.change(|preferences| preferences.accent = accent, cx);
                }))
        });
        div().flex().flex_none().gap(px(12.)).children(swatches)
    }

    fn discovery(
        &self,
        collections: &Option<Entity<Collections>>,
        rows: &Entity<HomeRows>,
        wide: bool,
        cx: &mut Context<Self>,
    ) -> Div {
        let addons = info_row(
            "puzzle",
            Setting::Addons,
            "Install, order, and manage Stremio add-ons.",
        )
        .id("open-add-ons")
        .cursor_pointer()
        .hover(|row| row.bg(alpha(theme::white(), 0.035)))
        .rounded(px(15.))
        .on_press(cx.listener(|_, _, _, cx| cx.emit(SettingsEvent::AddOns)))
        .child(icon("chevron-right", px(17.)).text_color(theme::zinc_500()));
        let live = self.profile.live_tv.map(|enabled| {
            div()
                .id("live-tv")
                .p(px(20.))
                .flex()
                .items_center()
                .justify_between()
                .gap(px(20.))
                .cursor_pointer()
                .child(labeled(
                    Setting::LiveTv.title(),
                    "Move live catalogs into a separate tab.",
                    4.,
                ))
                .child(theme::switch(enabled))
                .child(Setting::LiveTv.mark())
                .on_press(cx.listener(move |this, _, _, cx| {
                    if this.saving_live {
                        return;
                    }
                    this.saving_live = true;
                    let api = this.api.clone();
                    let id = this.profile.id.clone();
                    let page = cx.entity();
                    cx.spawn(async move |_, cx| {
                        let result = api
                            .update_profile(&id, serde_json::json!({"liveTv":!enabled}))
                            .await;
                        page.update(cx, |this, cx| {
                            this.saving_live = false;
                            this.live_error = result
                                .err()
                                .map(|_| "Could not save Live TV settings.".into());
                            if this.live_error.is_none() {
                                Arc::make_mut(&mut this.profile).live_tv = Some(!enabled);
                                cx.emit(SettingsEvent::LiveTv(!enabled));
                            }
                            cx.notify();
                        });
                    })
                    .detach();
                }))
        });
        let sources = titled("Sources", live.into_iter().chain([addons]))
            .children(self.live_error.as_ref().map(problem));
        let collections = collections.clone().map(|own| div().mb(px(GAP)).child(own));
        let rows = div().children(collections).child(rows.clone());
        columns(wide, sources, rows)
    }

    fn playback(
        &self,
        now: &Preferences,
        cache: Option<&Entity<TorrentCache>>,
        wide: bool,
        cx: &mut Context<Self>,
    ) -> Div {
        let player = titled(
            "Player",
            [
                self.choice(
                    (
                        Setting::Resume,
                        "What to do when opening something partially watched",
                    ),
                    RESUME.map(|(_, label)| label.into()).to_vec(),
                    RESUME
                        .iter()
                        .position(|(behavior, _)| *behavior == now.resume_behavior)
                        .unwrap_or_default(),
                    |preferences, index| preferences.resume_behavior = RESUME[index].0,
                    cx,
                )
                .into_any_element(),
                self.toggle(
                    Setting::ResumeOnReopen,
                    "After the app closes during playback.",
                    now.resume_on_reopen,
                    |preferences, on| preferences.resume_on_reopen = on,
                    cx,
                )
                .into_any_element(),
                self.toggle(
                    Setting::SavedStreams,
                    "Reuse the last selected stream when it is available.",
                    now.auto_select_saved_streams,
                    |preferences, on| preferences.auto_select_saved_streams = on,
                    cx,
                )
                .into_any_element(),
                self.choice(
                    (
                        Setting::OtherSources,
                        "Go on from the same place with the next matching source",
                    ),
                    FALLBACK.map(|(_, label)| label.into()).to_vec(),
                    FALLBACK
                        .iter()
                        .rposition(|(tries, _)| *tries <= now.source_fallback_tries)
                        .unwrap_or_default(),
                    |preferences, index| preferences.source_fallback_tries = FALLBACK[index].0,
                    cx,
                )
                .into_any_element(),
                self.toggle(
                    Setting::SkipIntro,
                    "Show community-sourced skip controls when timestamps are available.",
                    now.skip_segments,
                    |preferences, on| preferences.skip_segments = on,
                    cx,
                )
                .into_any_element(),
                self.choice(
                    (
                        Setting::SkipButton,
                        "Place skip controls at the bottom-left or bottom-right",
                    ),
                    vec!["Left".into(), "Right".into()],
                    usize::from(now.skip_button_placement == Side::Right),
                    |preferences, index| {
                        preferences.skip_button_placement = [Side::Left, Side::Right][index];
                    },
                    cx,
                )
                .into_any_element(),
                self.range(
                    (Setting::Volume, "Starting player volume", "%"),
                    now.volume,
                    (VOLUME, 1),
                    |preferences, value| preferences.volume = value,
                    cx,
                )
                .into_any_element(),
            ],
        );
        let autoplay = titled(
            "Autoplay",
            [
                self.toggle(
                    Setting::Autoplay,
                    "Start the next queued item or episode when playback ends.",
                    now.autoplay,
                    |preferences, on| preferences.autoplay = on,
                    cx,
                ),
                self.toggle(
                    Setting::StillWatching,
                    "Stop after three episodes in a row with no input.",
                    now.ask_still_watching,
                    |preferences, on| preferences.ask_still_watching = on,
                    cx,
                ),
            ],
        );
        let tracks = titled(
            "Audio & subtitles",
            [
                self.language(
                    (
                        Setting::AudioLanguage,
                        "Automatically select a matching audio track",
                    ),
                    Some(&now.audio_language),
                    false,
                    |preferences, code| preferences.audio_language = code.unwrap_or_default(),
                    cx,
                )
                .into_any_element(),
                self.language(
                    (
                        Setting::PrimarySubtitles,
                        "Automatically select this language first",
                    ),
                    Some(&now.subtitle_language),
                    false,
                    |preferences, code| preferences.subtitle_language = code.unwrap_or_default(),
                    cx,
                )
                .into_any_element(),
                self.language(
                    (
                        Setting::SecondarySubtitles,
                        "Used when the primary language is unavailable",
                    ),
                    now.secondary_subtitle_language.as_deref(),
                    true,
                    |preferences, code| preferences.secondary_subtitle_language = code,
                    cx,
                )
                .into_any_element(),
                self.toggle(
                    Setting::ForcedSubtitles,
                    "Only show subtitles for dialogue in another language.",
                    now.forced_subtitles_only,
                    |preferences, on| preferences.forced_subtitles_only = on,
                    cx,
                )
                .into_any_element(),
                self.toggle(
                    Setting::SubtitleOutline,
                    "Add a dark edge for readability on bright scenes.",
                    now.subtitle_outline,
                    |preferences, on| preferences.subtitle_outline = on,
                    cx,
                )
                .into_any_element(),
                self.range(
                    (
                        Setting::SubtitleSize,
                        "Scale subtitles relative to their authored size",
                        "%",
                    ),
                    now.subtitle_size,
                    (SUBTITLE_SIZE, 1),
                    |preferences, value| preferences.subtitle_size = value,
                    cx,
                )
                .into_any_element(),
                self.range(
                    (
                        Setting::SubtitlePosition,
                        "Vertical position within the player",
                        "%",
                    ),
                    now.subtitle_position,
                    (SUBTITLE_POSITION, 1),
                    |preferences, value| preferences.subtitle_position = value,
                    cx,
                )
                .into_any_element(),
            ],
        );
        let torrents = cache.map(|cache| self.torrents(now, cache, cx));
        columns(
            wide,
            sections([player, autoplay].into_iter().chain(torrents)),
            tracks,
        )
    }

    fn advanced(&self, now: &Preferences, cx: &mut Context<Self>) -> Div {
        let startup = self.toggle(
            Setting::RememberProfile,
            "Return to the profile last used on this device.",
            now.remember_last_profile,
            |preferences, on| preferences.remember_last_profile = on,
            cx,
        );
        let hardware = self.toggle(
            Setting::HardwareAcceleration,
            "Use the GPU decoder exposed by libmpv when available.",
            now.hardware_acceleration,
            |preferences, on| preferences.hardware_acceleration = on,
            cx,
        );
        let read_ahead = self.range(
            (
                Setting::ReadAhead,
                "Bounded temporary memory for smoother playback",
                "s",
            ),
            now.read_ahead_seconds,
            (READ_AHEAD, 10),
            |preferences, value| preferences.read_ahead_seconds = value,
            cx,
        );
        sections([
            titled("Startup", [startup]),
            titled(
                "Performance",
                [hardware.into_any_element(), read_ahead.into_any_element()],
            ),
            titled(
                "Diagnostics",
                [facts([
                    ("Profile", self.profile.name.clone()),
                    ("Server", self.api.server_name().to_owned()),
                ])],
            ),
        ])
    }

    fn sidebar(&self, window: &mut Window, cx: &mut Context<Self>) -> Div {
        let search = self.search.read(cx).text().to_owned();
        let mut list = div()
            .id("settings-entries")
            .size_full()
            .overflow_y_scroll()
            .track_scroll(&self.entries)
            .px(px(12.))
            .pb(px(12.));
        let searching = !search.trim().is_empty();
        let mut group = "";
        for entry in ENTRIES.iter().filter(|_| !searching) {
            if entry.group != group {
                list = list.child(
                    div()
                        .when(!group.is_empty(), |title| title.mt(px(14.)))
                        .mb(px(4.))
                        .px(px(12.))
                        .text_size(px(12.))
                        .line_height(px(16.))
                        .font_weight(theme::MEDIUM)
                        .text_color(theme::zinc_500())
                        .child(entry.group),
                );
                group = entry.group;
            }
            let page = entry.page;
            list = list.child(sidebar_entry(entry, self.page == page).on_press(
                cx.listener(move |this, _, window, cx| this.choose(page, None, window, cx)),
            ));
        }
        let found = search::search(&search, &self.profile, torrent::available());
        if searching && found.is_empty() {
            list = list.child(
                div()
                    .px(px(12.))
                    .py(px(32.))
                    .text_center()
                    .text_size(px(14.))
                    .text_color(theme::zinc_500())
                    .child(format!("No settings match “{search}”.")),
            );
        }
        let list = list.children(found.into_iter().map(|found| {
            let Found { page, setting, .. } = found;
            let active = self.page == page && self.chosen == setting;
            result(found, active).on_press(
                cx.listener(move |this, _, window, cx| this.choose(page, setting, window, cx)),
            )
        }));
        let saved = self.saved.as_ref().map(|_| {
            div()
                .flex_none()
                .flex()
                .items_center()
                .gap(px(8.))
                .px(px(PADDING))
                .py(px(12.))
                .text_size(px(12.))
                .line_height(px(16.))
                .text_color(theme::emerald_300())
                .child(icon("check", px(13.)).text_color(theme::emerald_300()))
                .child("Saved on this device")
        });
        let list = scrollbar(
            "settings-entries-scrollbar",
            &self.entries,
            list,
            window,
            cx,
        );
        div()
            .w(px(SIDEBAR))
            .flex_none()
            .flex()
            .flex_col()
            .border_r_1()
            .border_color(theme::zinc_800())
            .child(
                div()
                    .flex_none()
                    .pt(px(20.))
                    .px(px(PADDING))
                    .text_size(px(18.))
                    .line_height(px(28.))
                    .font_weight(theme::SEMIBOLD)
                    .child("Settings"),
            )
            .child(
                div()
                    .flex_none()
                    .px(px(12.))
                    .pt(px(10.))
                    .pb(px(14.))
                    .child(self.search.clone()),
            )
            .child(list.flex_1().min_h_0())
            .children(saved)
    }
}

fn sidebar_entry(entry: &Entry, active: bool) -> Stateful<Div> {
    let (glyph, text) = if active {
        (theme::amber_300(), theme::zinc_100())
    } else {
        (theme::zinc_500(), theme::zinc_400())
    };
    let (fill, hovered) = if active {
        let fill = alpha(theme::amber_400(), 0.12);
        (fill, fill)
    } else {
        (alpha(theme::white(), 0.), alpha(theme::white(), 0.045))
    };
    div()
        .id(entry.title)
        .group(entry.title)
        .h(px(34.))
        .flex()
        .items_center()
        .gap(px(10.))
        .px(px(12.))
        .rounded(px(10.))
        .cursor_pointer()
        .bg(fill)
        .text_color(text)
        // Also when active: without a hover style GPUI does not notice the
        // mouse leaving, and the row stays lit once it is not active anymore.
        .hover(move |row| row.bg(hovered).text_color(theme::zinc_100()))
        .child(
            icon(entry.icon, px(16.))
                .text_color(glyph)
                .when(!active, |icon| {
                    icon.group_hover(entry.title, |icon| icon.text_color(theme::zinc_400()))
                }),
        )
        .child(
            div()
                .flex_1()
                .min_w_0()
                .truncate()
                .text_size(px(14.))
                .line_height(px(20.))
                .font_weight(theme::MEDIUM)
                .child(entry.title),
        )
}

/// A page or setting that the search found.
fn result(found: Found, active: bool) -> Stateful<Div> {
    let fill = alpha(theme::amber_400(), if active { 0.12 } else { 0. });
    let hovered = if active {
        fill
    } else {
        alpha(theme::white(), 0.045)
    };
    div()
        .id(SharedString::from(format!(
            "{} {}",
            found.path, found.title
        )))
        .mb(px(2.))
        .px(px(12.))
        .py(px(8.))
        .rounded(px(10.))
        .cursor_pointer()
        .bg(fill)
        .hover(move |row| row.bg(hovered))
        .child(labeled(found.title, found.path, 2.))
}

/// A setting's name with a line about it.
pub fn labeled(
    label: impl Into<SharedString>,
    description: impl Into<SharedString>,
    space: f32,
) -> Div {
    div()
        .min_w_0()
        .child(
            div()
                .text_size(px(14.))
                .line_height(px(20.))
                .font_weight(theme::MEDIUM)
                .text_color(theme::zinc_200())
                .child(label.into()),
        )
        .child(
            div()
                .mt(px(space))
                .text_size(px(12.))
                .line_height(px(20.))
                .text_color(theme::zinc_400())
                .child(description.into()),
        )
}

/// A row with a label and a description.
fn row(setting: Setting, description: impl Into<SharedString>) -> Div {
    div()
        .p(px(20.))
        .flex()
        .items_center()
        .gap(px(16.))
        .child(labeled(setting.title(), description, 4.).flex_1())
        .child(setting.mark())
}

/// The same with an icon in front.
fn info_row(glyph: &'static str, setting: Setting, description: &'static str) -> Div {
    div()
        .p(px(20.))
        .flex()
        .items_center()
        .gap(px(16.))
        .child(
            div()
                .size(px(36.))
                .flex_none()
                .flex()
                .items_center()
                .justify_center()
                .rounded(px(8.))
                .bg(theme::zinc_800())
                .child(icon(glyph, px(17.)).text_color(theme::zinc_400())),
        )
        .child(labeled(setting.title(), description, 4.).flex_1())
        .child(setting.mark())
}

/// A row that opens a web page.
fn link(
    glyph: &'static str,
    setting: Setting,
    description: &'static str,
    path: &'static str,
) -> Stateful<Div> {
    info_row(glyph, setting, description)
        .id(setting.title())
        .cursor_pointer()
        .hover(|row| row.bg(alpha(theme::white(), 0.025)))
        .on_press(move |_, _, cx: &mut App| cx.open_url(&format!("{REPOSITORY}{path}")))
        .child(icon("external-link", px(16.)).text_color(theme::zinc_500()))
}

fn facts<const N: usize>(facts: [(&'static str, String); N]) -> Div {
    let facts = facts.map(|(label, value)| {
        div()
            .flex_1()
            .min_w_0()
            .child(
                div()
                    .text_size(px(12.))
                    .line_height(px(16.))
                    .text_color(theme::zinc_500())
                    .child(label),
            )
            .child(
                div()
                    .mt(px(4.))
                    .truncate()
                    .text_size(px(14.))
                    .line_height(px(20.))
                    .text_color(theme::zinc_300())
                    .child(value),
            )
    });
    div().p(px(20.)).flex().gap(px(16.)).children(facts)
}

/// The logo and notice TMDB's terms ask for.
fn tmdb_credit() -> Stateful<Div> {
    div()
        .id("tmdb")
        .p(px(20.))
        .flex()
        .flex_col()
        .gap(px(12.))
        .cursor_pointer()
        .hover(|row| row.bg(alpha(theme::white(), 0.025)))
        .on_press(|_, _, cx: &mut App| cx.open_url("https://www.themoviedb.org"))
        .child(theme::tmdb_logo())
        .child(
            div()
                .text_size(px(12.))
                .line_height(px(20.))
                .text_color(theme::zinc_400())
                .child(
                    "This product uses TMDB and the TMDB APIs but is not endorsed, certified, or \
                     otherwise approved by TMDB.",
                ),
        )
}

fn about(tmdb: bool) -> Div {
    sections([
        titled(
            "About",
            [
                link(
                    "heart",
                    Setting::Supporters,
                    "conduit is open source and built by its community.",
                    "",
                ),
                link(
                    "shield-check",
                    Setting::Privacy,
                    "Your account, profile, library, and viewing data stay on the server you \
                     choose.",
                    "#data-and-privacy-model",
                ),
                link(
                    "badge-info",
                    Setting::Licenses,
                    "conduit is MIT licensed and includes open-source software listed in \
                     THIRD_PARTY_NOTICES.md.",
                    "/blob/main/THIRD_PARTY_NOTICES.md",
                ),
            ],
        ),
        titled(
            "Application",
            [facts([
                ("Application", "conduit".to_owned()),
                ("Client", "Desktop (GPUI)".to_owned()),
            ])],
        ),
    ])
    .when(tmdb, |about| {
        about.child(titled("Movie and TV data", [tmdb_credit()]))
    })
}

fn divider() -> Div {
    div()
        .mx(px(20.))
        .h(px(1.))
        .bg(alpha(theme::zinc_800(), 0.8))
}

/// A section whose card has `rows` with lines between them.
fn titled(title: &'static str, rows: impl IntoIterator<Item = impl IntoElement>) -> Div {
    let rows = rows.into_iter().enumerate().map(|(index, row)| {
        div()
            .when(index > 0, |line| line.child(divider()))
            .child(row)
    });
    section(title, "", div(), card().children(rows))
}

fn sections(sections: impl IntoIterator<Item = Div>) -> Div {
    div().flex().flex_col().gap(px(GAP)).children(sections)
}

/// Side by side when there is room for it.
fn columns(wide: bool, left: Div, right: Div) -> Div {
    if !wide {
        return sections([left, right]);
    }
    div()
        .flex()
        .items_start()
        .gap(px(GAP))
        .child(left.flex_1().min_w_0())
        .child(right.flex_1().min_w_0())
}

/// Something that went wrong, in a line of its own.
fn problem(error: &SharedString) -> Div {
    div()
        .text_size(px(14.))
        .line_height(px(20.))
        .text_color(theme::red_400())
        .child(error.clone())
}

impl Render for SettingsPage {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        // The web app's `2xl`.
        let wide = window.viewport_size().width >= px(1536.);
        let preferences = preferences::get();
        let content = match (&self.content, self.page) {
            (Content::Profile(profile), _) => div().child(profile.clone()),
            (Content::Account(account), _) => div().child(account.clone()),
            (Content::Discovery(collections, rows), _) => {
                self.discovery(collections, rows, wide, cx)
            }
            (Content::Integrations(servers, integrations), _) => div()
                .flex()
                .flex_col()
                .gap(px(GAP))
                .child(servers.clone())
                .child(integrations.clone()),
            (Content::Data(data), _) => div().child(data.clone()),
            (Content::Playback(cache), _) => self.playback(&preferences, cache.as_ref(), wide, cx),
            (_, Page::Advanced) => self.advanced(&preferences, cx),
            (_, Page::About) => about(self.accounts.tmdb),
            _ => self.appearance(&preferences, cx),
        };
        let page = div()
            .id("settings-page")
            .size_full()
            .overflow_y_scroll()
            .track_scroll(&self.scroll)
            .px(px(GAP))
            .pt(px(24.))
            .pb(px(32.))
            .child(content);
        let page = scrollbar("settings-scrollbar", &self.scroll, page, window, cx);
        div()
            .size_full()
            .flex()
            .child(self.sidebar(window, cx))
            .child(page.flex_1().min_w_0().h_full())
    }
}
