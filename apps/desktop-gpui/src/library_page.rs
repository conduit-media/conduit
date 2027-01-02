//! The titles a profile saved, as in `apps/web/src/components/library-view.tsx`.

use crate::{
    api::LibraryItem,
    focus::Press as _,
    home::see_all,
    library::{self, Library, Status, series_videos},
    library_filters as filters,
    page::{self, PADDING},
    posters::{Place, Posters, poster_columns},
    preferences,
    scrollbar::scrollbar,
    select::{self, select},
    theme::{self, icon},
    zoom::{px, units},
};
use conduit_core::{
    CatalogItem,
    library_filter::{FilteredLibrary, LibraryFacts, LibraryFilter, filter_library},
    media::{LibrarySort, order_library},
};
use gpui::{
    Bounds, Context, Div, Entity, EventEmitter, IntoElement, Pixels, Render, ScrollHandle, Window,
    div, point, prelude::*,
};
use std::{cell::Cell, collections::HashMap, rc::Rc};

/// Posters in a row by status, at most.
const ROW: usize = 10;
/// The height of a row's title, with the space below it.
const ROW_TITLE: f32 = 28. + 16.;
/// Titles on one page.
const PAGE: usize = 48;
const SORTS: [(LibrarySort, &str); 5] = [
    (LibrarySort::LastWatched, "By last watched"),
    (LibrarySort::Name, "By name"),
    (LibrarySort::NameDesc, "By name descending"),
    (LibrarySort::Watched, "By watched"),
    (LibrarySort::NotWatched, "By not watched"),
];

pub struct LibraryPage {
    library: Entity<Library>,
    posters: Entity<Posters>,
    filter: LibraryFilter,
    filters_open: bool,
    /// What the filters can be set to.
    choices: FilteredLibrary,
    loading_genres: bool,
    /// Where the open filters were drawn last.
    panel: Rc<Cell<Bounds<Pixels>>>,
    /// A place in `SORTS`.
    sort: usize,
    page: usize,
    /// All titles that match, in order. `None` while something is missing.
    items: Option<Vec<CatalogItem>>,
    /// The same by status, without empty ones, if that is how they show.
    rows: Vec<(Status, Vec<CatalogItem>)>,
    /// The one whose titles fill the page.
    status: Option<Status>,
    scroll: ScrollHandle,
}

/// What the empty library offers.
pub enum LibraryEvent {
    Browse,
    Import,
}

impl EventEmitter<LibraryEvent> for LibraryPage {}

impl LibraryPage {
    pub fn scroll_to_top(&self, cx: &mut Context<Self>) {
        self.scroll.set_offset(Default::default());
        cx.notify();
    }

    pub fn new(library: Entity<Library>, posters: Entity<Posters>, cx: &mut Context<Self>) -> Self {
        cx.observe(&library, |this, _, cx| this.arrange(cx))
            .detach();
        cx.observe(&posters, |_, _, cx| cx.notify()).detach();
        let mut page = Self {
            library,
            posters,
            filter: LibraryFilter::default(),
            filters_open: false,
            choices: FilteredLibrary::default(),
            loading_genres: false,
            panel: Rc::default(),
            sort: 0,
            page: 0,
            items: None,
            rows: Vec::new(),
            status: None,
            scroll: ScrollHandle::new(),
        };
        page.arrange(cx);
        page
    }

    fn arrange(&mut self, cx: &mut Context<Self>) {
        let sort = SORTS[self.sort].0;
        // Saved titles have no genres, so they are looked up once the filters are opened.
        let genres = self.filters_open || self.filter.genre.is_some();
        let by_status = preferences::library_by_status();
        // Later, a title that is marked counts as Watching until its details are known.
        let wait = self.rows.is_empty();
        let (arranged, rows) = self.library.update(cx, |library, cx| {
            let arranged = arrange(library, &self.filter, genres, sort, cx);
            let rows = match &arranged.items {
                Some(items) if by_status => by_status_rows(library, items, wait, cx),
                _ => Some(Vec::new()),
            };
            (arranged, rows)
        });
        self.choices = arranged.choices;
        self.loading_genres = arranged.loading_genres;
        let items = arranged.items.filter(|_| rows.is_some());
        self.items = items.map(|items| items.iter().map(|item| item.catalog_item()).collect());
        self.rows = rows.unwrap_or_default();
        let open = self.status.and_then(|open| {
            let mut rows = self.rows.iter();
            rows.find(|(status, _)| *status == open)
        });
        match open {
            Some((_, items)) => self.items = Some(items.clone()),
            None if self.items.is_some() => self.status = None,
            None => {}
        }
        let count = self.items.as_ref().map_or(0, Vec::len);
        if self.items.is_some() {
            self.page = self.page.min(count.saturating_sub(1) / PAGE);
        }
        self.library.update(cx, |library, cx| {
            if by_status && self.status.is_none() {
                for (_, items) in &mut self.rows {
                    freshen(library, items.iter_mut().take(ROW), cx);
                }
            } else {
                let items = self.items.iter_mut().flatten();
                freshen(library, items.skip(self.page * PAGE).take(PAGE), cx);
            }
        });
        cx.notify();
    }

    fn sort_by(&mut self, sort: usize, cx: &mut Context<Self>) {
        self.sort = sort;
        self.turn_to(0, cx);
    }

    fn narrow(&mut self, filter: LibraryFilter, cx: &mut Context<Self>) {
        self.filter = filter;
        self.turn_to(0, cx);
    }

    fn open_status(&mut self, status: Option<Status>, cx: &mut Context<Self>) {
        self.status = status;
        self.turn_to(0, cx);
    }

    fn toggle_rows(&mut self, cx: &mut Context<Self>) {
        preferences::update(|preferences| {
            preferences.library_by_status = !preferences.library_by_status;
        });
        cx.background_executor()
            .spawn(async { preferences::save() })
            .detach();
        self.open_status(None, cx);
    }

    /// One row of posters for each status.
    fn render_rows(&self, width: f32, cx: &mut Context<Self>) -> Div {
        let columns = poster_columns(width);
        let rows = self.rows.iter().map(|(status, items)| {
            let status = *status;
            let title = div()
                .flex()
                .items_baseline()
                .gap(px(8.))
                .text_size(px(20.))
                .line_height(px(28.))
                .font_weight(theme::SEMIBOLD)
                .child(status.label())
                .child(
                    div()
                        .text_size(px(16.))
                        .font_weight(theme::MEDIUM)
                        .text_color(theme::zinc_400())
                        .child(items.len().to_string()),
                );
            let all = (items.len() > columns).then(|| {
                see_all("see-all")
                    .on_press(cx.listener(move |this, _, _, cx| this.open_status(Some(status), cx)))
            });
            let shown = &items[..items.len().min(columns)];
            let (posters, _) = self.posters.update(cx, |posters, cx| {
                posters.grid(shown, Place::Library, width, 0.0..1., cx)
            });
            div()
                .id(status.label())
                .child(
                    div()
                        .mb(px(16.))
                        .flex()
                        .items_center()
                        .justify_between()
                        .child(title)
                        .children(all),
                )
                .child(posters)
        });
        let rows: Vec<_> = rows.collect();
        div().flex().flex_col().gap(px(36.)).children(rows)
    }

    fn turn_to(&mut self, page: usize, cx: &mut Context<Self>) {
        self.page = page;
        self.scroll.set_offset(point(px(0.), px(0.)));
        self.arrange(cx);
    }
}

#[derive(Default)]
struct Arranged {
    choices: FilteredLibrary,
    loading_genres: bool,
    /// The titles in order, or `None` while details that the order needs are
    /// being looked up.
    items: Option<Vec<LibraryItem>>,
}

fn arrange(
    library: &mut Library,
    filter: &LibraryFilter,
    genres: bool,
    sort: LibrarySort,
    cx: &mut Context<Library>,
) -> Arranged {
    let Some(items) = library.items().map(<[_]>::to_vec) else {
        return Arranged::default();
    };
    let items = library.shown(items, |item| item.key(), cx).items;
    let mut loading_genres = false;
    let mut facts = Vec::with_capacity(items.len());
    for item in &items {
        let key = item.key();
        if genres {
            library.want(&item.catalog_item(), cx);
            loading_genres |= !library.looked_up(&key);
        }
        let meta = library.meta(&key);
        let saved = item.release_info.clone().filter(|info| !info.is_empty());
        facts.push(LibraryFacts {
            media_type: key.0.clone(),
            release_info: saved.or_else(|| meta?.release_info.clone()),
            genres: meta.map(|meta| meta.genres.clone()).unwrap_or_default(),
        });
    }
    let choices = filter_library(&facts, filter);
    let items = choices.matches.iter().map(|&index| items[index].clone());
    let items = order(library, items.collect(), sort, cx);
    Arranged {
        choices,
        loading_genres,
        items,
    }
}

fn order(
    library: &mut Library,
    items: Vec<LibraryItem>,
    sort: LibrarySort,
    cx: &mut Context<Library>,
) -> Option<Vec<LibraryItem>> {
    let mut episodes = HashMap::new();
    if matches!(sort, LibrarySort::Watched | LibrarySort::NotWatched) {
        let series = items.iter().filter(|item| item.core.media_type == "series");
        let mut missing = false;
        for item in series {
            library.want(&item.catalog_item(), cx);
            let key = item.key();
            missing |= !library.looked_up(&key);
            let videos = library.meta(&key).map(|meta| series_videos(&meta.videos));
            let ids = videos.into_iter().flatten().map(|video| video.core.id);
            episodes.insert(format!("{}:{}", key.0, key.1), ids.collect());
        }
        if missing {
            return None;
        }
    }
    let core: Vec<_> = items.iter().map(|item| item.core.clone()).collect();
    let order = order_library(&core, &library.all_progress(), sort, &episodes);
    Some(
        order
            .into_iter()
            .map(|index| items[index].clone())
            .collect(),
    )
}

/// The titles by status. `None` while a series still needs its details for
/// that, if `wait`.
fn by_status_rows(
    library: &mut Library,
    items: &[LibraryItem],
    wait: bool,
    cx: &mut Context<Library>,
) -> Option<Vec<(Status, Vec<CatalogItem>)>> {
    let mut rows = Status::ALL.map(|status| (status, Vec::new()));
    let mut missing = false;
    for item in items {
        let (status, guess) = library.status(item, cx);
        missing |= guess;
        let row = rows.iter_mut().find(|(other, _)| *other == status)?;
        row.1.push(item.catalog_item());
    }
    if wait && missing {
        return None;
    }
    let rows = rows.into_iter().filter(|(_, items)| !items.is_empty());
    Some(rows.collect())
}

/// Add-ons may have a newer name or poster than the saved ones.
fn freshen<'a>(
    library: &mut Library,
    items: impl Iterator<Item = &'a mut CatalogItem>,
    cx: &mut Context<Library>,
) {
    for item in items {
        library.want(item, cx);
        if let Some(meta) = library.meta(&library::key(item)) {
            item.name = meta.name.clone();
            item.poster = meta.poster.clone().or(item.poster.take());
            item.background = meta.background.clone().or(item.background.take());
        }
    }
}

impl Render for LibraryPage {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let labels = filters::labels(&self.filter);
        let toggle = filters::toggle(
            !labels.is_empty(),
            self.filters_open,
            cx.listener(|this, _, _, cx| {
                this.filters_open = !this.filters_open;
                this.arrange(cx);
            }),
        );
        let summary = filters::summary(
            &labels,
            cx.listener(|this, _, _, cx| this.narrow(LibraryFilter::default(), cx)),
        );
        let this = cx.weak_entity();
        let panel = self.filters_open.then(|| {
            filters::panel(
                &self.filter,
                &self.choices,
                self.loading_genres,
                self.panel.clone(),
                move |filter, _, cx| {
                    let _ = this.update(cx, |this, cx| this.narrow(filter, cx));
                },
            )
        });
        let this = cx.weak_entity();
        let sorts = select(
            "library-sort",
            SORTS.map(|(_, label)| label.into()).to_vec(),
            self.sort,
            false,
            move |chosen, _, cx| {
                let _ = this.update(cx, |this, cx| this.sort_by(chosen, cx));
            },
        );
        let by_status = preferences::library_by_status();
        let (name, label) = if by_status {
            ("layout-grid", "Show as one grid")
        } else {
            ("rows-3", "Group by status")
        };
        let view = icon(name, px(20.)).text_color(theme::zinc_400());
        let view_toggle = theme::icon_button("library-view", view, true)
            .tooltip(theme::tip(label))
            .on_press(cx.listener(|this, _, _, cx| this.toggle_rows(cx)));
        let back = self.status.map(|status| {
            div().mb(px(16.)).flex().child(
                div()
                    .id("all-statuses")
                    .ml(px(-4.))
                    .flex()
                    .items_center()
                    .gap(px(4.))
                    .cursor_pointer()
                    .text_size(px(20.))
                    .line_height(px(28.))
                    .font_weight(theme::SEMIBOLD)
                    .hover(|back| back.text_color(theme::zinc_300()))
                    .tooltip(theme::tip("Back to all statuses"))
                    .on_press(cx.listener(|this, _, _, cx| this.open_status(None, cx)))
                    .child(icon("chevron-left", px(20.)).text_color(theme::zinc_100()))
                    .child(status.label()),
            )
        });
        let panel_height = match panel {
            Some(_) => units(self.panel.get().size.height) + 12.,
            None => 0.,
        };
        let mut top = page::TOP + page::HEADER + select::HEIGHT + panel_height + 36.;
        if back.is_some() {
            top += ROW_TITLE;
        }
        let library = self.library.read(cx);
        let (error, empty) = (
            library.error(),
            library.items().is_some_and(<[_]>::is_empty),
        );
        let content = match &self.items {
            None if error.is_some() => div(),
            None => page::loading("Loading your library…"),
            Some(items) if items.is_empty() && !empty => {
                page::message("film", "No titles match these filters", "")
            }
            Some(items) if items.is_empty() => page::message(
                "film",
                "Nothing saved yet",
                "Titles you add to your library show up here.",
            )
            .child(
                div()
                    .mt(px(20.))
                    .flex()
                    .gap(px(8.))
                    .child(
                        theme::button("browse-titles", "Browse titles")
                            .on_press(cx.listener(|_, _, _, cx| cx.emit(LibraryEvent::Browse))),
                    )
                    .child(
                        theme::secondary_button("import-titles", "Import from Stremio or Nuvio")
                            .on_press(cx.listener(|_, _, _, cx| cx.emit(LibraryEvent::Import))),
                    ),
            ),
            Some(_) if by_status && self.status.is_none() => {
                let width = page::width(&self.scroll, window, cx);
                self.render_rows(width, cx)
            }
            Some(items) => {
                let width = page::width(&self.scroll, window, cx);
                let view = page::view(&self.scroll, top, window);
                let start = (self.page * PAGE).min(items.len());
                let shown = &items[start..(start + PAGE).min(items.len())];
                let (grid, _) = self.posters.update(cx, |posters, cx| {
                    posters.grid(shown, Place::Library, width, view, cx)
                });
                let pages = items.len().div_ceil(PAGE);
                let turn = cx.listener(|this, page: &usize, _, cx| this.turn_to(*page, cx));
                div()
                    .children(back)
                    .child(grid)
                    .children(page::turner(self.page, pages, turn))
            }
        };
        let page = div()
            .id("library")
            .size_full()
            .overflow_y_scroll()
            .track_scroll(&self.scroll)
            .px(px(PADDING))
            .py(px(page::TOP))
            .child(page::header(
                "Library",
                "Movies and series saved to this profile.",
                view_toggle,
            ))
            .child(
                div()
                    .flex()
                    .items_center()
                    .gap(px(12.))
                    .child(toggle)
                    .child(sorts.flex_none())
                    .children(summary),
            )
            .children(panel)
            .children(error.map(|error| page::error(error).mt(px(32.))))
            .child(content.mt(px(36.)));
        scrollbar("library-scrollbar", &self.scroll, page, window, cx).size_full()
    }
}
