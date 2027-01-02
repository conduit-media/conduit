//! The library's filters, as in `apps/web/src/components/library-filters.tsx`.

use crate::{
    focus::Press as _,
    select,
    theme::{self, icon},
    zoom::px,
};
use conduit_core::library_filter::{FilteredLibrary, LibraryFilter};
use gpui::{App, Bounds, ClickEvent, Div, Pixels, Stateful, Window, canvas, div, prelude::*};
use std::{cell::Cell, rc::Rc};

fn type_label(media_type: &str) -> &'static str {
    match media_type {
        "movie" => "Movies",
        _ => "Series",
    }
}

/// The filters that are on, in the order the panel lists them.
pub fn labels(filter: &LibraryFilter) -> Vec<String> {
    let year = filter.year.map(|year| year.to_string());
    let decade = filter.decade.map(|decade| format!("{decade}s"));
    let kind = filter.media_type.as_deref().map(type_label);
    [kind.map(Into::into), filter.genre.clone(), year.or(decade)]
        .into_iter()
        .flatten()
        .collect()
}

/// Opens the panel. It is amber while a filter is on.
pub fn toggle(
    on: bool,
    open: bool,
    press: impl Fn(&ClickEvent, &mut Window, &mut App) + 'static,
) -> Stateful<Div> {
    let border = if open {
        theme::zinc_600()
    } else {
        theme::zinc_800()
    };
    let color = if on {
        theme::amber_400()
    } else {
        theme::zinc_100()
    };
    div()
        .id("library-filters")
        .flex_none()
        .size(px(select::HEIGHT))
        .flex()
        .items_center()
        .justify_center()
        .rounded(px(select::HEIGHT / 2.))
        .border_1()
        .border_color(border)
        .bg(theme::zinc_900())
        .cursor_pointer()
        .tooltip(theme::tip("Filters"))
        .when(!open, |button| {
            button.hover(|button| button.border_color(theme::zinc_700()))
        })
        .on_press(press)
        .child(icon("sliders-horizontal", px(18.)).text_color(color))
}

/// Names the filters that are on, and turns them all off.
pub fn summary(
    labels: &[String],
    clear: impl Fn(&ClickEvent, &mut Window, &mut App) + 'static,
) -> Option<Div> {
    (!labels.is_empty()).then(|| {
        div()
            .min_w_0()
            .flex()
            .items_center()
            .gap(px(4.))
            .text_size(px(14.))
            .text_color(theme::zinc_100())
            .child(div().min_w_0().truncate().child(labels.join(", ")))
            .child(
                theme::small(theme::ghost_button("clear-filters", "Clear"))
                    .flex_none()
                    .text_size(px(14.))
                    .on_press(clear),
            )
    })
}

type Change = Rc<dyn Fn(LibraryFilter, &mut Window, &mut App)>;

/// Every value there is to choose from. `height` gets the height of the panel.
pub fn panel(
    filter: &LibraryFilter,
    choices: &FilteredLibrary,
    loading_genres: bool,
    height: Rc<Cell<Bounds<Pixels>>>,
    change: impl Fn(LibraryFilter, &mut Window, &mut App) + 'static,
) -> Div {
    let change: Change = Rc::new(change);
    let types = choices.types.iter().enumerate().map(|(index, kind)| {
        let chosen = filter.media_type.as_ref() == Some(kind);
        let next = LibraryFilter {
            media_type: (!chosen).then(|| kind.clone()),
            ..filter.clone()
        };
        choice(("type", index), type_label(kind), chosen, next, &change)
    });
    let genres = choices.genres.iter().enumerate().map(|(index, genre)| {
        let chosen = filter.genre.as_ref() == Some(genre);
        let next = LibraryFilter {
            genre: (!chosen).then(|| genre.clone()),
            ..filter.clone()
        };
        choice(("genre", index), genre, chosen, next, &change)
    });
    let decades = choices.decades.iter().map(|&decade| {
        let chosen = filter.decade == Some(decade);
        let next = LibraryFilter {
            decade: (!chosen).then_some(decade),
            year: None,
            ..filter.clone()
        };
        let label = format!("{decade}s");
        choice(("decade", decade as usize), &label, chosen, next, &change)
    });
    let years = choices.years.iter().map(|&year| {
        let chosen = filter.year == Some(year);
        let next = LibraryFilter {
            year: (!chosen).then_some(year),
            ..filter.clone()
        };
        let label = year.to_string();
        choice(("year", year as usize), &label, chosen, next, &change)
    });
    let no_genres = if loading_genres {
        "Loading genres…"
    } else {
        "None found"
    };
    div()
        .relative()
        .mt(px(12.))
        .p(px(16.))
        .flex()
        .flex_col()
        .gap(px(16.))
        .rounded(px(8.))
        .border_1()
        .border_color(theme::zinc_800())
        .child(
            canvas(move |bounds, _, _| height.set(bounds), |_, _, _, _| {})
                .absolute()
                .inset_0(),
        )
        .when(choices.types.len() > 1, |panel| {
            panel.child(row("Type", choice_line().children(types)))
        })
        .child(row(
            "Genre",
            choice_line()
                .children(genres)
                .when(choices.genres.is_empty(), |line| {
                    line.child(
                        div()
                            .line_height(px(32.))
                            .text_color(theme::zinc_400())
                            .child(no_genres),
                    )
                }),
        ))
        .when(!choices.decades.is_empty(), |panel| {
            panel.child(row(
                "Year",
                div()
                    .flex()
                    .flex_col()
                    .gap(px(12.))
                    .child(choice_line().children(decades))
                    .when(!choices.years.is_empty(), |lines| {
                        lines.child(choice_line().children(years))
                    }),
            ))
        })
}

fn choice_line() -> Div {
    div().flex().flex_wrap().gap(px(6.))
}

fn row(label: &'static str, choices: Div) -> Div {
    div()
        .flex()
        .text_size(px(14.))
        .child(
            div()
                .flex_none()
                .w(px(70.))
                .line_height(px(32.))
                .text_color(theme::zinc_400())
                .child(label),
        )
        .child(choices.flex_1().min_w_0())
}

fn choice(
    id: (&'static str, usize),
    label: &str,
    chosen: bool,
    next: LibraryFilter,
    change: &Change,
) -> Stateful<Div> {
    let change = change.clone();
    let label = label.to_owned();
    let button = if chosen {
        theme::button(id, label)
    } else {
        theme::secondary_button(id, label)
    };
    theme::small(button)
        .flex_none()
        .text_size(px(14.))
        .on_press(move |_, window, cx| change(next.clone(), window, cx))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_the_filters_that_are_on() {
        assert!(labels(&LibraryFilter::default()).is_empty());
        let mut filter = LibraryFilter {
            media_type: Some("series".into()),
            genre: Some("Drama".into()),
            decade: Some(1990),
            year: None,
        };
        assert_eq!(labels(&filter), ["Series", "Drama", "1990s"]);
        filter.year = Some(1994);
        assert_eq!(labels(&filter), ["Series", "Drama", "1994"]);
    }
}
