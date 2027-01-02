//! The titles a profile saved, as in `apps/web/src/components/library-view.tsx`.

use crate::{
    api::LibraryItem,
    focus::Press as _,
    library::{self, Library, series_videos},
    library_filters as filters,
    page::{self, PADDING},
    posters::{Place, Posters},
    scrollbar::scrollbar,
    select::{self, select},
    theme,
    zoom::{px, units},
};
use conduit_core::{
    CatalogItem,
    library_filter::{FilteredLibrary, LibraryFacts, LibraryFilter, filter_library},
    media::{LibrarySort, order_library},
};
use gpui::{
    Bounds, Context, Entity, EventEmitter, IntoElement, Pixels, Render, ScrollHandle, Window, div,
    point, prelude::*,
};
use std::{cell::Cell, collections::HashMap, rc::Rc};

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
            scroll: ScrollHandle::new(),
        };
        page.arrange(cx);
        page
    }

    fn arrange(&mut self, cx: &mut Context<Self>) {
        let (sort, page) = (SORTS[self.sort].0, self.page);
        // Saved titles have no genres, so they are looked up once the filters are opened.
        let genres = self.filters_open || self.filter.genre.is_some();
        let arranged = self.library.update(cx, |library, cx| {
            arrange(library, &self.filter, genres, sort, page, cx)
        });
        self.choices = arranged.choices;
        self.loading_genres = arranged.loading_genres;
        self.items = arranged.items;
        let count = self.items.as_ref().map_or(0, Vec::len);
        if self.items.is_some() {
            self.page = self.page.min(count.saturating_sub(1) / PAGE);
        }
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
    items: Option<Vec<CatalogItem>>,
}

fn arrange(
    library: &mut Library,
    filter: &LibraryFilter,
    genres: bool,
    sort: LibrarySort,
    page: usize,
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
    let items = order(library, items.collect(), sort, page, cx);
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
    page: usize,
    cx: &mut Context<Library>,
) -> Option<Vec<CatalogItem>> {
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
    let mut items: Vec<_> = order
        .into_iter()
        .map(|index| items[index].catalog_item())
        .collect();
    // Add-ons may have a newer name or poster than the saved ones.
    for item in items.iter_mut().skip(page * PAGE).take(PAGE) {
        library.want(item, cx);
        if let Some(meta) = library.meta(&library::key(item)) {
            item.name = meta.name.clone();
            item.poster = meta.poster.clone().or(item.poster.take());
            item.background = meta.background.clone().or(item.background.take());
        }
    }
    Some(items)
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
        let panel_height = match panel {
            Some(_) => units(self.panel.get().size.height) + 12.,
            None => 0.,
        };
        let top = page::TOP + page::HEADER + select::HEIGHT + panel_height + 36.;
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
                div(),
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
