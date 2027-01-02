//! Home: Continue Watching and one row per add-on catalog.

use crate::{
    answers,
    api::{Addon, Profile},
    collections::{self, Catalogs, Cursor},
    continuing::{self, CARD_WIDTH, ContinueCard},
    discover::BrowseTarget,
    focus::{self, Press as _},
    hero::{self, Hero},
    library::{self, Library},
    meta::catalog_title,
    page::{self, PADDING},
    posters::{GAP, OpenTitle, Place, Posters, Start, library_button, menu_button, poster_columns},
    preferences,
    ratings::{self, Shown},
    scrollbar::{gutter, scrollbar},
    theme::{self, alpha, icon},
    zoom::{px, units},
};
use conduit_core::{
    CatalogDescriptor, CatalogItem,
    home::{HomeCatalog, HomeRow, HomeRowSetting, arrange_home_rows},
};
use gpui::{
    AnyElement, App, Bounds, ClickEvent, ContentMask, Context, Div, ElementId, Entity,
    EventEmitter, IntoElement, ListAlignment, ListState, PathBuilder, Pixels, Render, ScrollHandle,
    SharedString, Stateful, Task, Window, canvas, div, list, point, prelude::*, relative, size,
};
use std::{collections::HashMap, ops::Range, rc::Rc, time::Duration};

const SAVE_PAUSE: Duration = Duration::from_secs(2);

pub struct Home {
    catalogs: Catalogs,
    library: Entity<Library>,
    posters: Entity<Posters>,
    rows: Vec<Row>,
    /// Stays the same until the page opens on another day than `hero_day`.
    hero: Hero,
    hero_day: usize,
    hero_hovered: bool,
    /// Moves on to the next title. Started by showing one, so it ends with the page.
    hero_turn: Option<Task<()>>,
    continue_cards: Vec<ContinueCard>,
    continue_scroll: ScrollHandle,
    /// The last of `continue_cards`, when they have a row of their own.
    upcoming: usize,
    upcoming_scroll: ScrollHandle,
    /// One entry for the banner and Continue Watching, then one per row. Rows without titles
    /// are empty, so rows that load late never move the scroll position.
    list: ListState,
    /// What the settings were when `list` measured its rows.
    measured: Measured,
    error: Option<SharedString>,
    /// Keeps what is shown for the next start, once it stops changing.
    saving: Task<()>,
}

/// The settings that change the height of a row.
#[derive(Clone, Copy, PartialEq)]
struct Measured {
    poster_titles: bool,
    hero: bool,
    continue_posters: bool,
    upcoming_row: bool,
}

impl Measured {
    fn now() -> Self {
        Self {
            poster_titles: preferences::poster_titles(),
            hero: preferences::home_hero(),
            continue_posters: preferences::continue_posters(),
            upcoming_row: preferences::upcoming_row(),
        }
    }
}

struct Row {
    title: SharedString,
    addon: usize,
    media_type: String,
    catalog_id: String,
    /// What the catalog had last time until it answers, or `None`.
    items: Option<Rc<[CatalogItem]>>,
    scroll: ScrollHandle,
}

impl Row {
    fn is(&self, addon: usize, media_type: &str, id: &str) -> bool {
        self.addon == addon && self.media_type == media_type && self.catalog_id == id
    }

    fn same(&self, other: &Self) -> bool {
        self.is(other.addon, &other.media_type, &other.catalog_id)
    }
}

impl EventEmitter<BrowseTarget> for Home {}

impl Home {
    pub fn scroll_to_top(&self, cx: &mut Context<Self>) {
        self.list.scroll_to(Default::default());
        cx.notify();
    }

    pub fn new(
        profile: &Profile,
        library: Entity<Library>,
        posters: Entity<Posters>,
        cx: &mut Context<Self>,
    ) -> Self {
        cx.observe(&posters, |_, _, cx| cx.notify()).detach();
        cx.observe(&library, |this, _, cx| this.update_continue_cards(cx))
            .detach();
        let catalogs = library.read(cx).catalogs(profile);
        let rows = home_rows(profile, &catalogs.addons);
        let list = ListState::new(rows.len() + 1, ListAlignment::Top, px(400.)).measure_all();
        let mut home = Self {
            catalogs,
            library,
            posters,
            rows,
            hero: Hero::default(),
            hero_day: hero::today(),
            hero_hovered: false,
            hero_turn: None,
            continue_cards: Vec::new(),
            continue_scroll: ScrollHandle::new(),
            upcoming: 0,
            upcoming_scroll: ScrollHandle::new(),
            list,
            measured: Measured::now(),
            error: None,
            saving: Task::ready(()),
        };
        home.pick_hero(cx);
        for index in 0..home.rows.len() {
            home.load_row(index, cx);
        }
        home.update_continue_cards(cx);
        home
    }

    fn load_row(&self, index: usize, cx: &mut Context<Self>) {
        let catalogs = self.catalogs.clone();
        let row = &self.rows[index];
        let (addon, media_type, id) = (row.addon, row.media_type.clone(), row.catalog_id.clone());
        cx.spawn(async move |this, cx| {
            let result = match catalogs.collection(addon, &id) {
                Some(collection) => {
                    let page = catalogs.page(collection, &Cursor::new()).await;
                    page.map(|(items, _)| items)
                }
                None => answers::catalog(&catalogs.addons[addon], &media_type, &id).await,
            };
            let _ = this.update(cx, |this, cx| {
                let mut rows = this.rows.iter();
                let place = rows.position(|row| row.is(addon, &media_type, &id));
                // The collection may have changed since.
                let Some(index) = place.filter(|_| {
                    catalogs.collection(addon, &id) == this.catalogs.collection(addon, &id)
                }) else {
                    return;
                };
                if let (Ok(items), Some(_)) = (&result, catalogs.collection(addon, &id)) {
                    catalogs.remember(&id, items);
                }
                let last = this.rows[index].items.take();
                let items = result.map(Rc::from).unwrap_or_else(|error| {
                    this.error = Some(format!("A row could not load: {error:#}").into());
                    last.unwrap_or_default()
                });
                this.rows[index].items = Some(items);
                this.pick_hero(cx);
                this.save(cx);
                this.list.remeasure_items(index + 1..index + 2);
                cx.notify();
            });
        })
        .detach();
    }

    /// Takes over changed collections. The other rows stay as they are.
    pub fn set_collections(&mut self, profile: &Profile, cx: &mut Context<Self>) {
        let catalogs = self.library.read(cx).catalogs(profile);
        let old = std::mem::replace(&mut self.catalogs, catalogs);
        let before = std::mem::take(&mut self.rows);
        self.rows = home_rows(profile, &self.catalogs.addons);
        let mut top = self.list.logical_scroll_top();
        let first = top.item_ix.checked_sub(1).and_then(|row| before.get(row));
        let first = first.and_then(|first| self.rows.iter().position(|row| row.same(first)));
        self.list.reset(self.rows.len() + 1);
        top.item_ix = first.map_or(0, |row| row + 1);
        self.list.scroll_to(top);
        for index in 0..self.rows.len() {
            let row = &mut self.rows[index];
            let last = before.iter().find(|last| last.same(row));
            if let Some(last) = last {
                row.items = last.items.clone();
                row.scroll = last.scroll.clone();
            }
            let collection = self.catalogs.collection(row.addon, &row.catalog_id);
            if last.is_none() || collection != old.collection(row.addon, &row.catalog_id) {
                self.load_row(index, cx);
            }
        }
        // Its title may have come from a collection that is gone.
        self.hero = Hero::Waiting;
        self.pick_hero(cx);
        cx.notify();
    }

    /// Called when the viewer comes back to the page.
    pub fn opened(&mut self, cx: &mut Context<Self>) {
        self.hero_hovered = false;
        if std::mem::replace(&mut self.hero_day, hero::today()) != self.hero_day {
            self.hero = Hero::Waiting;
            self.pick_hero(cx);
        }
        if self.measured.upcoming_row != preferences::upcoming_row() {
            self.update_continue_cards(cx);
        }
    }

    fn pick_hero(&mut self, cx: &mut Context<Self>) {
        // The age limit may have changed since.
        if let Hero::Titles(titles) = &self.hero
            && self.shown_items(&titles.items, cx).items.len() < titles.items.len()
        {
            self.hero = Hero::Waiting;
        }
        match &mut self.hero {
            Hero::Waiting | Hero::Nothing => {
                let rows = self.rows.iter().map(|row| {
                    let shown = self.shown_items(row.items.as_deref()?, cx);
                    (!shown.checking).then_some(shown.items)
                });
                self.hero = Hero::pick(rows, self.hero_day);
            }
            // The same titles as their rows know them now.
            Hero::Titles(titles) => {
                for shown in &mut titles.items {
                    let mut rows = self.rows.iter().map(|row| row.items.as_deref());
                    let same = |item: &&CatalogItem| {
                        item.background.is_some() && library::key(item) == library::key(shown)
                    };
                    if let Some(item) = rows.find_map(|row| row?.iter().find(same)) {
                        *shown = item.clone();
                    }
                }
            }
        }
        self.list.remeasure_items(0..1);
    }

    fn show_hero(&mut self, index: usize, cx: &mut Context<Self>) {
        if let Hero::Titles(titles) = &mut self.hero
            && index < titles.items.len()
        {
            titles.show(index);
        }
        self.hero_turn = None;
        cx.notify();
    }

    /// Waits for the next title, unless the pointer is on this one.
    fn turn_hero(&mut self, cx: &mut Context<Self>) {
        let several = matches!(&self.hero, Hero::Titles(titles) if titles.items.len() > 1);
        if !several || self.hero_hovered || cx.reduce_motion() {
            self.hero_turn = None;
        } else if self.hero_turn.is_none() {
            self.hero_turn = Some(cx.spawn(async move |this, cx| {
                cx.background_executor().timer(hero::STAY).await;
                let _ = this.update(cx, |this, cx| {
                    if let Hero::Titles(titles) = &this.hero {
                        this.show_hero(titles.next(), cx);
                    }
                });
            }));
        }
    }

    fn hero(
        &mut self,
        width: f32,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Option<AnyElement> {
        if !preferences::home_hero() {
            return None;
        }
        self.turn_hero(cx);
        let titles = match &self.hero {
            Hero::Nothing => return None,
            Hero::Waiting => {
                return Some(div().h(px(hero::height(window))).into_any_element());
            }
            Hero::Titles(titles) => titles,
        };
        let item = &titles.items[titles.shown];
        let open = OpenTitle {
            item: item.clone(),
            video_id: None,
            start: Start::Browse,
            addon: None,
        };
        let details = theme::button("hero-details", "Details").on_press(cx.listener(
            move |this, _, _, cx| {
                // The page closes under the pointer, which may be elsewhere on the way back.
                this.hero_hovered = false;
                this.posters.update(cx, |_, cx| cx.emit(open.clone()));
            },
        ));
        let library = library_button("hero-library", &self.library, item, cx);
        let buttons = [Some(details), library].into_iter().flatten();
        let home = cx.weak_entity();
        let show = Rc::new(move |index, cx: &mut App| {
            let _ = home.update(cx, |this, cx| this.show_hero(index, cx));
        });
        let view = hero::view(titles, buttons, show, width, window, cx)
            .id("hero")
            .on_hover(cx.listener(|this, hovered, _, cx| {
                this.hero_hovered = *hovered;
                cx.notify();
            }));
        Some(view.into_any_element())
    }

    fn update_continue_cards(&mut self, cx: &mut Context<Self>) {
        self.continue_cards = continuing::cards(&self.library, cx);
        self.upcoming = if preferences::upcoming_row() {
            let ready = continuing::split_upcoming(&mut self.continue_cards);
            self.continue_cards.len() - ready
        } else {
            0
        };
        self.pick_hero(cx);
        if self.library.read(cx).is_limited() {
            // Rows come and go with the ratings of their titles.
            self.list.remeasure();
        } else {
            self.list.remeasure_items(0..1);
        }
        self.save(cx);
        cx.notify();
    }

    fn save(&mut self, cx: &mut Context<Self>) {
        let library = self.library.read(cx);
        if !library.answered() || library.error().is_some() {
            return;
        }
        let rows = self.rows.iter();
        let catalogs = rows.map(|row| (row.addon, row.media_type.clone(), row.catalog_id.clone()));
        let catalogs: Vec<_> = catalogs.collect();
        let watched = library.candidates().iter();
        let titles =
            watched.map(|entry| (entry.core.media_type.clone(), entry.core.media_id.clone()));
        let titles: Vec<_> = titles.collect();
        let addons = self.catalogs.addons.clone();
        let pause = cx.background_executor().timer(SAVE_PAUSE);
        self.saving = cx.background_spawn(async move {
            pause.await;
            let catalogs = catalogs.iter();
            let catalogs = catalogs.map(|(addon, kind, id)| (&addons[*addon], &**kind, &**id));
            answers::save(&catalogs.collect::<Vec<_>>(), &titles);
        });
    }

    fn continue_rows(&self, width: f32, cx: &mut Context<Self>) -> [Option<AnyElement>; 2] {
        let count = self.continue_cards.len();
        let ready = count - self.upcoming;
        let all = see_all("see-all-continue")
            .on_press(cx.listener(|_, _, _, cx| cx.emit(BrowseTarget::ContinueWatching)));
        let watch = (ready > 0).then(|| {
            let cards = self.continue_row("continue", &self.continue_scroll, 0..ready, width, cx);
            section("Continue Watching".into(), Some(all), cards)
        });
        let upcoming = (self.upcoming > 0).then(|| {
            let cards =
                self.continue_row("upcoming", &self.upcoming_scroll, ready..count, width, cx);
            section("Upcoming".into(), None, cards)
        });
        [watch, upcoming]
    }

    /// The `range` of the cards to go on with.
    fn continue_row(
        &self,
        id: &'static str,
        scroll: &ScrollHandle,
        range: Range<usize>,
        width: f32,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let posters = preferences::continue_posters();
        let card_width = if posters {
            poster_width(width)
        } else {
            CARD_WIDTH
        };
        let step = card_width + GAP;
        let shown = shown(scroll, step, width, range.len());
        let cards = shown.clone().map(|index| {
            let index = range.start + index;
            let card = &self.continue_cards[index];
            let open = card.open.clone();
            let ahead = open.clone();
            let menu = cx.listener(move |this, event: &ClickEvent, window, cx| {
                cx.stop_propagation();
                if let Some(card) = this.continue_cards.get(index) {
                    let (posters, library) = (&this.posters, &this.library);
                    continuing::open_menu(card, posters, library, event.position(), window, cx);
                }
            });
            let hover = cx.listener(move |this, hovered: &bool, window, cx| {
                this.posters.update(cx, |posters, cx| {
                    posters.hover(&ahead, *hovered, window, cx);
                });
            });
            let press = cx.listener(move |this, _: &ClickEvent, _, cx| {
                this.posters.update(cx, |_, cx| cx.emit(open.clone()));
            });
            let card = if posters {
                let dots = menu_button(("continue-menu", index), "poster", menu);
                continuing::poster_view(index, card, card_width, dots)
                    .on_press_picture(card_width * 1.5, press)
            } else {
                let dots = menu_button(("continue-menu", index), "continue-card", menu)
                    .absolute()
                    .right(px(8.))
                    .bottom(px(12.));
                continuing::card_view(index, card, cx)
                    .group("continue-card")
                    .on_press(press)
                    .child(dots)
            };
            card.mr(px(GAP)).on_hover(hover)
        });
        let cards: Vec<_> = cards.collect();
        focus::scrolls_sideways(scroll, cx);
        strip(id, scroll, step, shown, range.len(), cards)
    }

    /// The titles of a row that the profile may see.
    fn shown_items<'a>(
        &self,
        items: &'a [CatalogItem],
        cx: &mut Context<Self>,
    ) -> Shown<&'a CatalogItem> {
        self.posters.update(cx, |posters, cx| {
            let count = if posters.is_limited(cx) {
                items.len().min(ratings::ROW)
            } else {
                items.len()
            };
            posters.shown(&items[..count], cx)
        })
    }

    /// Whether every title is hidden from the profile, or still being checked.
    fn hidden(&self, cx: &mut Context<Self>) -> Option<Div> {
        let limited = self.library.read(cx).is_limited();
        if !limited || !self.continue_cards.is_empty() {
            return None;
        }
        let mut checking = false;
        let mut any = false;
        for row in &self.rows {
            let items = row.items.as_ref()?;
            any |= !items.is_empty();
            let shown = self.shown_items(items, cx);
            if !shown.items.is_empty() {
                return None;
            }
            checking |= shown.checking;
        }
        any.then(|| ratings::notice(checking))
    }

    fn poster_row(&self, index: usize, width: f32, cx: &mut Context<Self>) -> AnyElement {
        let row = &self.rows[index];
        let columns = poster_columns(width);
        let poster_width = poster_width(width);
        let poster_height = poster_width * 1.5;
        let allowed = row.items.as_ref().map(|items| self.shown_items(items, cx));
        let Some(items) = allowed
            .filter(|allowed| !allowed.checking || !allowed.items.is_empty())
            .map(|allowed| allowed.items)
        else {
            // Holds the row's place while its catalog loads.
            let title = if self.measured.poster_titles { 28. } else { 0. };
            let placeholder = div().h(px(poster_height + title));
            return section(row.title.clone(), None, placeholder);
        };
        if items.is_empty() {
            return div().into_any_element();
        }
        let step = poster_width + GAP;
        let shown = shown(&row.scroll, step, width, items.len());
        let posters: Vec<_> = self.posters.update(cx, |posters, cx| {
            let cards = shown.clone().map(|index| {
                let card = posters.card(index, items[index], Place::Home, poster_width, cx);
                card.flex_none().mr(px(GAP))
            });
            cards.collect()
        });
        let id = ("row", index);
        focus::scrolls_sideways(&row.scroll, cx);
        let posters = strip(id, &row.scroll, step, shown, items.len(), posters);
        let all = (items.len() > columns).then(|| {
            see_all(("see-all", index)).on_press(cx.listener(move |this, _, _, cx| {
                let row = &this.rows[index];
                cx.emit(BrowseTarget::Catalog {
                    addon: row.addon,
                    media_type: row.media_type.clone(),
                    id: row.catalog_id.clone(),
                });
            }))
        });
        section(row.title.clone(), all, posters)
    }
}

impl Render for Home {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        // Continue Watching would push the rows down when it comes later.
        if !self.library.read(cx).answered() {
            return div().size_full();
        }
        let measured = Measured::now();
        if std::mem::replace(&mut self.measured, measured) != measured {
            self.list.remeasure();
        }
        let width = units(window.viewport_size().width - gutter(&self.list, cx))
            - theme::SIDEBAR
            - PADDING * 2.;
        let rows = list(
            self.list.clone(),
            cx.processor(
                move |this, index: usize, window, cx| match index.checked_sub(1) {
                    None => div()
                        .children(this.hero(width + PADDING * 2., window, cx))
                        .children(this.continue_rows(width, cx).into_iter().flatten())
                        .into_any_element(),
                    Some(row) => this.poster_row(row, width, cx),
                },
            ),
        );
        let error = self.library.read(cx).error().or(self.error.clone());
        let hidden = self.hidden(cx);
        div()
            .size_full()
            .flex()
            .flex_col()
            .children(error.map(|error| page::error(error).mx(px(PADDING)).mt(px(16.))))
            .map(|home| match hidden {
                Some(notice) => home.child(notice),
                None => {
                    home.child(scrollbar("home-scrollbar", &self.list, rows, window, cx).flex_1())
                }
            })
    }
}

/// A catalog that Home can show.
pub struct HomeSource<'a> {
    pub row: HomeRow,
    /// The add-on it is from.
    pub addon: usize,
    catalog: &'a CatalogDescriptor,
}

/// Every catalog Home can show, in the saved order and with the saved titles.
pub fn home_sources<'a>(addons: &'a [Addon], saved: &[HomeRowSetting]) -> Vec<HomeSource<'a>> {
    let mut sources = HashMap::new();
    let mut catalogs = Vec::new();
    for (index, addon) in addons.iter().enumerate() {
        for catalog in &addon.manifest.catalogs {
            // Catalogs that need a search term or genre belong on other pages.
            if catalog.extra.iter().any(|extra| extra.is_required) {
                continue;
            }
            let key = format!(
                "{}:{}:{}",
                addon.manifest_id, catalog.media_type, catalog.id
            );
            if sources.contains_key(&key) {
                continue;
            }
            let name = catalog
                .name
                .clone()
                .unwrap_or_else(|| format!("{} · {}", addon.manifest.name, catalog.id));
            let is_collection = catalog.media_type == collections::MEDIA_TYPE;
            catalogs.push(HomeCatalog {
                key: key.clone(),
                title: if is_collection {
                    name
                } else {
                    catalog_title(&name, &catalog.media_type)
                },
                // New collections start at the top of Home.
                pinned: is_collection,
                extra: Default::default(),
            });
            sources.insert(key, (index, catalog));
        }
    }
    let rows = arrange_home_rows(catalogs, saved).into_iter();
    rows.map(|row| {
        let (addon, catalog) = sources[&row.key];
        HomeSource {
            row,
            addon,
            catalog,
        }
    })
    .collect()
}

fn home_rows(profile: &Profile, addons: &[Addon]) -> Vec<Row> {
    let sources = home_sources(addons, &profile.home_rows).into_iter();
    sources
        .filter(|source| {
            source.row.enabled
                && !(profile.live_tv == Some(true)
                    && crate::discover::is_live(&source.catalog.media_type))
        })
        .map(|source| Row {
            title: source.row.title.into(),
            addon: source.addon,
            media_type: source.catalog.media_type.clone(),
            catalog_id: source.catalog.id.clone(),
            items: answers::last_catalog(
                &addons[source.addon],
                &source.catalog.media_type,
                &source.catalog.id,
            )
            .map(Rc::from),
            scroll: ScrollHandle::new(),
        })
        .collect()
}

/// A progress line along the bottom of a picture, inside its round corners. GPUI
/// clips children to a rectangle only, so the line is drawn in that shape.
pub fn progress_edge(fraction: f32, height: f32, radius: f32) -> impl IntoElement {
    let (height, radius) = (px(height), px(radius));
    canvas(
        |_, _, _| {},
        move |bounds, _, window, _| {
            let rise = f32::from(radius - height);
            let inset = radius - gpui::px((f32::from(radius).powi(2) - rise.powi(2)).sqrt());
            let (left, right) = (bounds.left(), bounds.right());
            let (top, bottom) = (bounds.top(), bounds.bottom());
            let mut edge = PathBuilder::fill();
            let arc = |edge: &mut PathBuilder, to| {
                edge.arc_to(point(radius, radius), Pixels::ZERO, false, false, to);
            };
            edge.move_to(point(left + inset, top));
            arc(&mut edge, point(left + radius, bottom));
            edge.line_to(point(right - radius, bottom));
            arc(&mut edge, point(right - inset, top));
            edge.close();
            let Ok(edge) = edge.build() else {
                return;
            };
            window.paint_path(edge.clone(), alpha(theme::white(), 0.2));
            let filled = size(bounds.size.width * fraction, bounds.size.height);
            let filled = ContentMask {
                bounds: Bounds::new(bounds.origin, filled),
            };
            window.with_content_mask(Some(filled), |window| {
                window.paint_path(edge, theme::amber_400());
            });
        },
    )
    .absolute()
    .bottom_0()
    .left_0()
    .right_0()
    .h(height)
}

/// An amber line filled to `fraction`.
pub fn progress_line(fraction: f32, height: f32) -> gpui::Div {
    div()
        .h(px(height))
        .bg(alpha(theme::white(), 0.2))
        .child(div().h_full().w(relative(fraction)).bg(theme::amber_400()))
}

fn section(
    title: SharedString,
    see_all: Option<Stateful<Div>>,
    content: impl IntoElement,
) -> AnyElement {
    let title = div()
        .min_w_0()
        .truncate()
        .text_size(px(20.))
        .line_height(px(28.))
        .font_weight(theme::SEMIBOLD)
        .child(title);
    let header = div().flex().items_center().justify_between().gap(px(16.));
    div()
        .w_full()
        .px(px(PADDING))
        .pt(px(32.))
        .child(header.mb(px(16.)).child(title).children(see_all))
        .child(content)
        .into_any_element()
}

/// A poster in a row that is `width` wide.
fn poster_width(width: f32) -> f32 {
    let columns = poster_columns(width);
    (width - GAP * (columns - 1) as f32) / columns as f32
}

pub fn see_all(id: impl Into<ElementId>) -> Stateful<Div> {
    div()
        .id(id)
        .group("see-all")
        .flex_none()
        .flex()
        .items_center()
        .gap(px(2.))
        .cursor_pointer()
        .text_size(px(14.))
        .line_height(px(20.))
        .font_weight(theme::MEDIUM)
        .text_color(theme::zinc_400())
        .hover(|link| link.text_color(theme::white()))
        .child("See all")
        .child(
            icon("chevron-right", px(15.))
                .text_color(theme::zinc_400())
                .group_hover("see-all", |icon| icon.text_color(theme::white())),
        )
}

/// The cards of a row that are in view, and a few more. `step` is the width of
/// one with the gap after it.
fn shown(scroll: &ScrollHandle, step: f32, width: f32, count: usize) -> Range<usize> {
    // A fast wheel puts the offset past either end until the next layout.
    let scrolled = (-scroll.offset().x).clamp(px(0.), scroll.max_offset().x);
    let first = (units(scrolled) / step).floor().max(0.) as usize;
    let first = first.saturating_sub(1).min(count);
    first..(first + (width / step).ceil() as usize + 3).min(count)
}

/// A row that scrolls sideways. Only the cards in view are built. Empty space
/// stands in for the rest.
fn strip(
    id: impl Into<ElementId>,
    scroll: &ScrollHandle,
    step: f32,
    shown: Range<usize>,
    count: usize,
    cards: Vec<Stateful<Div>>,
) -> Stateful<Div> {
    let space = |count: usize| div().flex_none().w(px(count as f32 * step));
    div()
        .id(id)
        .flex()
        .overflow_x_scroll()
        .restrict_scroll_to_axis()
        .track_scroll(scroll)
        // Room for the ring around the last line's dots.
        .pb(px(4.))
        .mb(px(-4.))
        .child(space(shown.start))
        .children(cards)
        .child(space(count - shown.end))
}
