//! Live TV, as in `apps/web/src/components/live-tv.tsx`. The field in the header searches it.

use crate::{
    api::{Addon, Api, LiveFavorite, Profile},
    discover::{genres, is_browsable, is_live, readable},
    focus::Press as _,
    images,
    input::TextField,
    library::{self, Library},
    page::{self, PADDING},
    posters::{OpenTitle, Start},
    ratings,
    scrollbar::scrollbar,
    select::{self, select},
    theme::{self, icon},
    zoom::px,
};
use anyhow::Result;
use conduit_core::{CatalogDescriptor, CatalogItem};
use futures::future::join_all;
use gpui::{
    Context, Div, Entity, EventEmitter, IntoElement, Render, ScrollHandle, SharedString, Task,
    Window, div, prelude::*,
};
use std::{ops::Range, sync::Arc, time::Duration};

/// How long typing has to rest before a search starts.
const REST: Duration = Duration::from_millis(350);
/// More channels are fetched this far before the end.
const AHEAD: f32 = 600.;
const GAP: f32 = 14.;
/// Between the title's row and the cards.
const BELOW_TITLE: f32 = 20.;

pub enum LiveEvent {
    Open(Box<OpenTitle>),
    Favorites(Vec<LiveFavorite>),
}

/// A channel or event, with the id of the add-on that has it.
#[derive(Clone)]
struct Channel {
    addon: String,
    item: CatalogItem,
}

impl Channel {
    fn pin(&self) -> LiveFavorite {
        LiveFavorite {
            addon_id: self.addon.clone(),
            media_type: self.item.media_type.clone(),
            id: self.item.id.clone(),
            name: self.item.name.clone(),
        }
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Shown {
    /// The place of a catalog.
    Catalog(usize),
    Favorites,
}

pub struct Live {
    api: Api,
    profile: String,
    library: Entity<Library>,
    field: Entity<TextField>,
    /// The catalogs to choose from, each with the place of its add-on.
    catalogs: Arc<[(usize, CatalogDescriptor)]>,
    addons: Arc<[Addon]>,
    shown: Shown,
    genre: Option<String>,
    /// Empty when nothing is searched for.
    query: String,
    channels: Vec<Channel>,
    /// How many titles the add-on sent, which is where the next page starts.
    received: usize,
    /// The catalog may have more.
    more: bool,
    /// Replacing it cancels the previous request.
    loading: Option<Task<()>>,
    /// Waits for a rest in the typing.
    typing: Task<()>,
    favorites: Vec<LiveFavorite>,
    saving: bool,
    error: Option<SharedString>,
    scroll: ScrollHandle,
}

impl EventEmitter<LiveEvent> for Live {}

impl Live {
    pub fn new(
        api: Api,
        profile: &Profile,
        library: Entity<Library>,
        field: Entity<TextField>,
        cx: &mut Context<Self>,
    ) -> Self {
        cx.observe(&library, |_, _, cx| cx.notify()).detach();
        cx.observe(&field, |this, _, cx| this.typed(cx)).detach();
        let addons = library.read(cx).addons();
        let catalogs = addons.iter().enumerate().flat_map(|(place, addon)| {
            let catalogs = addon.manifest.catalogs.iter();
            let live =
                catalogs.filter(|catalog| is_live(&catalog.media_type) && is_browsable(catalog));
            live.map(move |catalog| (place, catalog.clone()))
        });
        let mut live = Self {
            api,
            profile: profile.id.clone(),
            catalogs: catalogs.collect(),
            addons,
            library,
            field,
            shown: Shown::Catalog(0),
            genre: None,
            query: String::new(),
            channels: Vec::new(),
            received: 0,
            more: false,
            loading: None,
            typing: Task::ready(()),
            favorites: profile.live_favorites.clone(),
            saving: false,
            error: None,
            scroll: ScrollHandle::new(),
        };
        live.show(Shown::Catalog(0), None, cx);
        live
    }

    pub fn scroll_to_top(&self, cx: &mut Context<Self>) {
        self.scroll.set_offset(Default::default());
        cx.notify();
    }

    fn addon_name(&self, id: &str) -> &str {
        let mut addons = self.addons.iter();
        let addon = addons.find(|addon| addon.id == id);
        addon.map_or("", |addon| &addon.manifest.name)
    }

    fn typed(&mut self, cx: &mut Context<Self>) {
        let query = self.field.read(cx).text().trim().to_owned();
        if query == self.query {
            self.typing = Task::ready(());
            return;
        }
        if query.is_empty() {
            self.query = query;
            self.typing = Task::ready(());
            self.show(self.shown, self.genre.clone(), cx);
            return;
        }
        self.typing = cx.spawn(async move |this, cx| {
            cx.background_executor().timer(REST).await;
            let _ = this.update(cx, |this, cx| {
                this.query = query;
                this.start(cx);
                this.search(cx);
            });
        });
    }

    /// Shows a catalog or the favorites from the beginning.
    fn show(&mut self, shown: Shown, genre: Option<String>, cx: &mut Context<Self>) {
        self.shown = shown;
        self.start(cx);
        let Shown::Catalog(place) = shown else {
            self.genre = None;
            return;
        };
        let Some((_, catalog)) = self.catalogs.get(place) else {
            return;
        };
        self.genre = genre.or_else(|| required_genre(catalog));
        self.load_more(cx);
    }

    fn start(&mut self, cx: &mut Context<Self>) {
        self.channels.clear();
        self.received = 0;
        self.more = false;
        self.loading = None;
        self.error = None;
        self.scroll_to_top(cx);
    }

    fn load_more(&mut self, cx: &mut Context<Self>) {
        let Shown::Catalog(place) = self.shown else {
            return;
        };
        let Some((addon, catalog)) = self.catalogs.get(place).cloned() else {
            return;
        };
        let addon = self.addons[addon].clone();
        let genre = self.genre.clone().map(|genre| ("genre", genre));
        let skip = (self.received > 0).then(|| ("skip", self.received.to_string()));
        let extras = genre.into_iter().chain(skip).collect();
        self.loading = Some(cx.spawn(async move |this, cx| {
            let answer = addon
                .catalog(&catalog.media_type, &catalog.id, extras)
                .await;
            let _ = this.update(cx, |this, cx| {
                this.loading = None;
                match answer {
                    Ok(items) => {
                        this.received += items.len();
                        // An add-on without pages would send the same channels again.
                        let new = this.add(&addon, &catalog, items);
                        this.more = new && has_extra(&catalog, "skip");
                    }
                    Err(error) => this.failed(&error),
                }
                cx.notify();
            });
        }));
    }

    /// Searches every live catalog. Those that cannot search are filtered here.
    fn search(&mut self, cx: &mut Context<Self>) {
        let (catalogs, addons) = (self.catalogs.clone(), self.addons.clone());
        let query = self.query.clone();
        self.loading = Some(cx.spawn(async move |this, cx| {
            let answers = catalogs.iter().map(|(addon, catalog)| {
                let genre = required_genre(catalog).map(|genre| ("genre", genre));
                let term = has_extra(catalog, "search").then(|| ("search", query.clone()));
                let extras = genre.into_iter().chain(term).collect();
                addons[*addon].catalog(&catalog.media_type, &catalog.id, extras)
            });
            let answers: Vec<Result<_>> = join_all(answers).await;
            let _ = this.update(cx, |this, cx| {
                this.loading = None;
                let all_failed = answers.iter().all(Result::is_err);
                for ((addon, catalog), answer) in catalogs.iter().zip(answers) {
                    match answer {
                        Ok(mut items) => {
                            if !has_extra(catalog, "search") {
                                items.retain(|item| matches(item, &query));
                            }
                            this.add(&addons[*addon], catalog, items);
                        }
                        Err(error) if all_failed => this.failed(&error),
                        Err(error) => {
                            let name = &addons[*addon].manifest.name;
                            eprintln!("{name} did not answer a search: {error:#}");
                        }
                    }
                }
                cx.notify();
            });
        }));
    }

    /// Adds what a catalog sent. `false` when there was nothing new.
    fn add(&mut self, addon: &Addon, catalog: &CatalogDescriptor, items: Vec<CatalogItem>) -> bool {
        let before = self.channels.len();
        let mut seen: std::collections::HashSet<_> = (self.channels.iter())
            .map(|own| (own.addon.clone(), library::key(&own.item)))
            .collect();
        self.channels.extend(
            items
                .into_iter()
                .filter(|item| item.media_type == catalog.media_type)
                .filter(|item| seen.insert((addon.id.clone(), library::key(item))))
                .map(|item| Channel {
                    addon: addon.id.clone(),
                    item,
                }),
        );
        self.channels.len() > before
    }

    fn failed(&mut self, error: &anyhow::Error) {
        self.error = Some(format!("{error:#}").into());
    }

    /// The favorites whose add-on is still there.
    fn pinned(&self) -> Vec<Channel> {
        let favorites = self.favorites.iter();
        let there = favorites.filter(|pin| {
            self.catalogs.iter().any(|(addon, catalog)| {
                self.addons[*addon].id == pin.addon_id && catalog.media_type == pin.media_type
            })
        });
        there
            .map(|pin| Channel {
                addon: pin.addon_id.clone(),
                item: CatalogItem {
                    id: pin.id.clone(),
                    media_type: pin.media_type.clone(),
                    name: pin.name.clone(),
                    ..Default::default()
                },
            })
            .collect()
    }

    fn toggle(&mut self, pin: LiveFavorite, cx: &mut Context<Self>) {
        if std::mem::replace(&mut self.saving, true) {
            return;
        }
        let mut favorites = self.favorites.clone();
        favorites.retain(|own| !own.is(&pin));
        if favorites.len() == self.favorites.len() {
            favorites.push(pin);
        }
        let (api, profile) = (self.api.clone(), self.profile.clone());
        cx.spawn(async move |this, cx| {
            let values = serde_json::json!({ "liveFavorites": favorites });
            let saved = api.update_profile(&profile, values).await;
            let _ = this.update(cx, |this, cx| {
                this.saving = false;
                this.error = None;
                match saved {
                    Ok(()) => {
                        this.favorites = favorites.clone();
                        cx.emit(LiveEvent::Favorites(favorites));
                    }
                    Err(_) => this.error = Some("Could not save favorites. Try again.".into()),
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn selects(&self, cx: &mut Context<Self>) -> Div {
        let names = self.catalogs.iter().map(|(addon, catalog)| {
            let name = catalog.name.clone();
            let name = name.unwrap_or_else(|| readable(&catalog.id));
            format!("{name} · {}", self.addons[*addon].manifest.name).into()
        });
        let names = names.chain([SharedString::from("★ Favorites")]).collect();
        let count = self.catalogs.len();
        let chosen = match self.shown {
            Shown::Catalog(place) => place,
            Shown::Favorites => count,
        };
        let this = cx.weak_entity();
        let catalog_select = select("live-catalog", names, chosen, false, move |place, _, cx| {
            let shown = if place < count {
                Shown::Catalog(place)
            } else {
                Shown::Favorites
            };
            let _ = this.update(cx, |this, cx| this.show(shown, None, cx));
        });
        let catalog = self.catalogs.get(chosen).map(|(_, catalog)| catalog);
        let groups = catalog.filter(|catalog| has_extra(catalog, "genre"));
        let group_select = groups.map(|catalog| {
            let groups = genres(Some(catalog));
            let labels = groups.iter().map(|(group, label)| match group {
                Some(_) => label.clone().into(),
                None => "All groups".into(),
            });
            let labels = labels.collect();
            let place = groups.iter().position(|(group, _)| *group == self.genre);
            let (this, shown) = (cx.weak_entity(), self.shown);
            select(
                "live-group",
                labels,
                place.unwrap_or(0),
                false,
                move |place, _, cx| {
                    let group = groups[place].0.clone();
                    let _ = this.update(cx, |this, cx| this.show(shown, group, cx));
                },
            )
        });
        div()
            .flex()
            .gap(px(12.))
            .child(catalog_select)
            .children(group_select)
    }

    /// Only the cards near `view` are laid out.
    fn grid(
        &self,
        items: &[&Channel],
        width: f32,
        view: Range<f32>,
        cx: &mut Context<Self>,
    ) -> (Div, f32) {
        let columns = ((width + GAP) / 260.).floor().max(1.) as usize;
        let card_width = ((width + GAP) / columns as f32 - GAP).max(1.);
        let image_height = card_width * 9. / 16.;
        let row_height = image_height + 68. + GAP;
        let height = items.len().div_ceil(columns) as f32 * row_height;
        let first = (view.start / row_height) as usize * columns;
        let last = ((view.end / row_height) as usize + 2) * columns;
        let cards =
            (first..last.min(items.len())).map(|index| {
                let channel = items[index];
                let item = &channel.item;
                let open = OpenTitle {
                    item: item.clone(),
                    video_id: None,
                    start: Start::Automatic,
                    addon: Some(channel.addon.clone()),
                };
                let description = item.description.as_deref().unwrap_or_default();
                let now = description.lines().find(|line| line.contains("Now:"));
                let genre = item.genres.first().map(String::as_str).unwrap_or_default();
                let category =
                    match genre.trim_start_matches(|letter: char| !letter.is_alphanumeric()) {
                        "" => self.addon_name(&channel.addon),
                        genre => genre,
                    };
                let title = item
                    .name
                    .trim_start_matches("🔴 LIVE: ")
                    .trim_start_matches("⏱️ ")
                    .trim_start_matches("📺 ");
                let info = now.or(item.release_info.as_deref()).unwrap_or_default();
                // A playlist only has channel logos. They need room around them, and a background that both
                // black and white ones show on.
                let only_logo = item.poster.is_some() && item.poster == item.logo;
                let inset = if only_logo { 0.76 } else { 1. };
                let size = (card_width * inset, image_height * inset);
                let picture = div()
                    .relative()
                    .w_full()
                    .h(px(image_height))
                    .rounded(px(12.))
                    .overflow_hidden()
                    .bg(if only_logo {
                        theme::zinc_600()
                    } else {
                        theme::zinc_900()
                    })
                    .flex()
                    .items_center()
                    .justify_center()
                    .child(match &item.poster {
                        Some(url) => images::whole(url.clone(), size)
                            .w(px(size.0))
                            .h(px(size.1))
                            .when(!only_logo, |art| art.rounded(px(12.)))
                            .into_any_element(),
                        None => icon("monitor-play", px(24.))
                            .text_color(theme::zinc_600())
                            .into_any_element(),
                    })
                    .child(
                        div()
                            .absolute()
                            .inset_0()
                            .rounded(px(12.))
                            .border_1()
                            .border_color(theme::alpha(theme::white(), 0.06))
                            .group_hover("live-card", |ring| {
                                ring.border_color(theme::alpha(theme::white(), 0.3))
                            }),
                    );
                let caption = div()
                    .pt(px(8.))
                    .child(
                        div()
                            .text_size(px(14.))
                            .line_height(px(20.))
                            .line_clamp(2)
                            .font_weight(theme::MEDIUM)
                            .text_color(theme::white())
                            .child(title.to_owned()),
                    )
                    .child(
                        div()
                            .mt(px(2.))
                            .flex()
                            .justify_between()
                            .gap(px(6.))
                            .text_size(px(12.))
                            .text_color(theme::zinc_400())
                            .when(!category.is_empty(), |row| {
                                row.child(div().truncate().child(category.to_owned()))
                            })
                            .child(div().truncate().child(info.to_owned())),
                    );
                let pin = channel.pin();
                let pinned = self.favorites.iter().any(|own| own.is(&pin));
                let star = div()
                    .id(("live-star", index))
                    .absolute()
                    .top(px(6.))
                    .right(px(6.))
                    .size(px(32.))
                    .flex()
                    .items_center()
                    .justify_center()
                    .rounded_full()
                    .bg(theme::alpha(theme::background(), 0.65))
                    .when(!pinned, |star| {
                        star.opacity(0.)
                            .group_hover("live-card", |star| star.opacity(1.))
                    })
                    .tooltip(theme::tip(if pinned {
                        "Remove from favorites"
                    } else {
                        "Add to favorites"
                    }))
                    .on_press(cx.listener(move |this, _, _, cx| {
                        cx.stop_propagation();
                        this.toggle(pin.clone(), cx);
                    }))
                    .child(icon("star", px(17.)).text_color(if pinned {
                        theme::amber_400()
                    } else {
                        theme::white()
                    }));
                div()
                    .id(("live-card", index))
                    .group("live-card")
                    .absolute()
                    .left(px((index % columns) as f32 * (card_width + GAP)))
                    .top(px((index / columns) as f32 * row_height))
                    .w(px(card_width))
                    .h(px(row_height - GAP))
                    .cursor_pointer()
                    .on_press(cx.listener(move |_, _, _, cx| {
                        cx.emit(LiveEvent::Open(Box::new(open.clone())))
                    }))
                    .child(picture)
                    .child(caption)
                    .child(star)
            });
        (div().relative().h(px(height)).children(cards), height)
    }
}

impl Render for Live {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let searching = !self.query.is_empty();
        let local = !searching && self.shown == Shown::Favorites;
        let channels = if local {
            self.pinned()
        } else {
            self.channels.clone()
        };
        let allowed = self.library.update(cx, |library, cx| {
            library.shown(&channels, |channel| library::key(&channel.item), cx)
        });
        let width = page::width(&self.scroll, window, cx);
        let top = page::TOP + select::HEIGHT + BELOW_TITLE;
        let view = page::view(&self.scroll, top, window);
        let end = view.end;
        let (grid, height) = self.grid(&allowed.items, width, view, cx);
        let waiting = self.loading.is_some();
        if self.more && !waiting && !local && !searching && end + AHEAD >= height {
            self.load_more(cx);
        }
        let content = if self.catalogs.is_empty() {
            page::message(
                "monitor-play",
                "No channels yet",
                "Install an add-on with live TV, or an M3U playlist, to get started.",
            )
        } else if !channels.is_empty() {
            let hidden = allowed.items.is_empty();
            div()
                .children(hidden.then(|| ratings::notice(allowed.checking)))
                .child(grid)
        } else if waiting && !local {
            page::loading("Loading live TV…")
        } else if searching && self.error.is_none() {
            page::message(
                "search",
                format!("No results for “{}”", self.query),
                "No channel or event has that name.",
            )
        } else if local {
            page::message(
                "star",
                "No favorites yet",
                "Star a channel or event to find it here.",
            )
        } else if self.error.is_none() {
            page::message(
                "monitor-play",
                "Nothing here right now",
                "Try another list.",
            )
        } else {
            div()
        };
        let title = div()
            .h(px(select::HEIGHT))
            .mb(px(BELOW_TITLE))
            .flex()
            .items_center()
            .justify_between()
            .gap(px(24.))
            .child(
                div()
                    .text_size(px(30.))
                    .line_height(px(38.))
                    .font_weight(theme::SEMIBOLD)
                    .child("Live TV"),
            )
            .when(!searching && !self.catalogs.is_empty(), |row| {
                row.child(self.selects(cx))
            });
        let error = self.error.clone().map(page::error);
        let page = div()
            .id("live")
            .size_full()
            .overflow_y_scroll()
            .track_scroll(&self.scroll)
            .px(px(PADDING))
            .py(px(page::TOP))
            .child(title)
            .children(error.map(|error| error.mb(px(BELOW_TITLE))))
            .child(content);
        scrollbar("live-scrollbar", &self.scroll, page, window, cx).size_full()
    }
}

fn has_extra(catalog: &CatalogDescriptor, name: &str) -> bool {
    catalog.extra.iter().any(|extra| extra.name == name)
}

/// The first genre of a catalog that cannot be listed without one.
fn required_genre(catalog: &CatalogDescriptor) -> Option<String> {
    let mut extras = catalog.extra.iter();
    let genres = extras.find(|extra| extra.name == "genre" && extra.is_required)?;
    genres.options.first().cloned()
}

fn matches(item: &CatalogItem, query: &str) -> bool {
    let description = item.description.as_deref().unwrap_or_default();
    let text = format!("{} {description}", item.name);
    text.to_lowercase().contains(&query.to_lowercase())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn catalogs_that_cannot_search_are_filtered_by_name_and_description() {
        let item = CatalogItem {
            name: "World News".into(),
            description: Some("Now: Evening Report".into()),
            ..Default::default()
        };
        assert!(matches(&item, "news"));
        assert!(matches(&item, "evening"));
        assert!(!matches(&item, "sports"));
    }

    #[test]
    fn a_favorite_is_known_by_its_add_on_type_and_id() {
        let pin = LiveFavorite {
            addon_id: "a".into(),
            media_type: "tv".into(),
            id: "1".into(),
            name: "One".into(),
        };
        let renamed = LiveFavorite {
            name: "One HD".into(),
            ..pin.clone()
        };
        let elsewhere = LiveFavorite {
            addon_id: "b".into(),
            ..pin.clone()
        };
        assert!(pin.is(&renamed));
        assert!(!pin.is(&elsewhere));
    }
}
