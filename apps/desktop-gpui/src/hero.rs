//! The large titles at the top of Home, for those who turn them on.

use crate::{
    focus::Press as _,
    images,
    page::PADDING,
    theme::{self, alpha, icon},
    zoom::{px, units},
};
use conduit_core::CatalogItem;
use gpui::{
    Animation, AnimationExt as _, AnyElement, App, Div, ElementId, SharedString, Stateful, Window,
    div, ease_in_out, linear_color_stop, linear_gradient, prelude::*, relative,
};
use std::{rc::Rc, time::Duration};

/// How many titles of the first row there are to move between.
const TITLES: usize = 10;
/// How long a title stays before the next one comes.
pub const STAY: Duration = Duration::from_secs(8);
const FADE: Duration = Duration::from_millis(700);
const LOGO: (f32, f32) = (384., 112.);

/// Moves to another title.
pub type Show = Rc<dyn Fn(usize, &mut App)>;

#[derive(Default)]
pub enum Hero {
    /// The first row is still loading.
    #[default]
    Waiting,
    Titles(Titles),
    /// No row has a title with a picture.
    Nothing,
}

/// At least one title, in a circle.
pub struct Titles {
    pub items: Vec<CatalogItem>,
    pub shown: usize,
    /// The one that fades out under it.
    last: Option<usize>,
}

impl Titles {
    pub fn show(&mut self, index: usize) {
        if index != self.shown {
            self.last = Some(std::mem::replace(&mut self.shown, index));
        }
    }

    pub fn next(&self) -> usize {
        (self.shown + 1) % self.items.len()
    }

    pub fn previous(&self) -> usize {
        (self.shown + self.items.len() - 1) % self.items.len()
    }
}

impl Hero {
    /// Takes the titles with a picture from the first row that has any. A row that
    /// is `None` is still loading. `day` picks which one comes first.
    pub fn pick<'a, Row>(rows: impl Iterator<Item = Option<Row>>, day: usize) -> Self
    where
        Row: IntoIterator<Item = &'a CatalogItem>,
    {
        for row in rows {
            let Some(items) = row else {
                return Self::Waiting;
            };
            let pictured = items.into_iter().filter(|item| item.background.is_some());
            let mut items: Vec<_> = pictured.take(TITLES).cloned().collect();
            if !items.is_empty() {
                let first = day % items.len();
                items.rotate_left(first);
                return Self::Titles(Titles {
                    items,
                    shown: 0,
                    last: None,
                });
            }
        }
        Self::Nothing
    }
}

/// Days since 1970, so that every app starts with the same title.
pub fn today() -> usize {
    let days = jiff::Zoned::now().date() - jiff::civil::date(1970, 1, 1);
    days.get_days() as usize
}

/// Some add-ons send 0 or "N/A" when there is no rating.
pub fn rating(text: Option<&str>) -> Option<String> {
    let rating: f32 = text?.trim().parse().ok()?;
    (rating > 0. && rating <= 10.).then(|| format!("{rating:.1}"))
}

pub fn height(window: &Window) -> f32 {
    (units(window.viewport_size().height) * 0.58).clamp(320., 576.)
}

/// The arrows and dots that move between titles.
fn controls(titles: &Titles, show: Show) -> Div {
    let arrow = |id: &'static str, name, tip, to| {
        let show = show.clone();
        theme::icon_button(id, icon(name, px(18.)).text_color(theme::zinc_300()), true)
            .tooltip(theme::tip(tip))
            .on_press(move |_, _, cx| show(to, cx))
    };
    let dots = titles.items.iter().enumerate().map(|(index, _)| {
        let strength = if index == titles.shown { 1. } else { 0.35 };
        let show = show.clone();
        div()
            .id(("hero-dot", index))
            .w(px(16.))
            .h(px(24.))
            .flex()
            .items_center()
            .justify_center()
            .cursor_pointer()
            .child(
                div()
                    .size(px(6.))
                    .rounded_full()
                    .bg(alpha(theme::white(), strength)),
            )
            .on_click(move |_, _, cx| show(index, cx))
    });
    let dots: Vec<_> = dots.collect();
    div()
        .flex()
        .items_center()
        .gap(px(4.))
        .child(arrow(
            "hero-previous",
            "chevron-left",
            "Previous title",
            titles.previous(),
        ))
        .child(div().flex().children(dots))
        .child(arrow(
            "hero-next",
            "chevron-right",
            "Next title",
            titles.next(),
        ))
}

/// `width` is that of the whole page. `show` moves to another title.
pub fn view(
    titles: &Titles,
    buttons: impl IntoIterator<Item = Stateful<Div>>,
    show: Show,
    width: f32,
    window: &mut Window,
    cx: &mut App,
) -> Div {
    let item = &titles.items[titles.shown];
    let height = height(window);
    // Faces are mostly in the upper part of a picture.
    let picture = (width, height.max(width * 9. / 16.));
    let above = (height - picture.1) * 0.2;
    let artwork = |index: usize| {
        let url = titles.items[index].background.clone().unwrap_or_default();
        images::artwork(url, picture)
            .absolute()
            .top(px(above))
            .left_0()
            .w(px(picture.0))
            .h(px(picture.1))
    };
    for index in [titles.next(), titles.previous()] {
        artwork(index).preload(window, cx);
    }
    let background: AnyElement = match titles.last {
        Some(last) if !cx.reduce_motion() => div()
            .absolute()
            .inset_0()
            .child(artwork(last))
            .child(
                div()
                    .absolute()
                    .inset_0()
                    .child(artwork(titles.shown))
                    .with_animation(
                        ElementId::from(("hero-picture", titles.shown)),
                        Animation::new(FADE).with_easing(ease_in_out),
                        |picture, at| picture.opacity(at),
                    ),
            )
            .into_any_element(),
        _ => artwork(titles.shown).into_any_element(),
    };
    let controls = (titles.items.len() > 1).then(|| {
        controls(titles, show)
            .absolute()
            .right(px(PADDING))
            .bottom(px(10.))
    });
    let shade = |angle, color, strength, end| {
        div().absolute().inset_0().bg(linear_gradient(
            angle,
            linear_color_stop(alpha(color, strength), 0.),
            linear_color_stop(alpha(color, 0.), end),
        ))
    };
    let logo = item.logo.clone().map(|url| images::title_logo(url, LOGO));
    let logo = logo.filter(|logo| !logo.failed(cx));
    let title = match logo {
        Some(logo) => logo.into_any_element(),
        None => div()
            .line_clamp(2)
            .text_size(px(48.))
            .line_height(relative(1.1))
            .font_weight(theme::SEMIBOLD)
            .child(SharedString::from(item.name.clone()))
            .into_any_element(),
    };
    let rating = rating(item.imdb_rating.as_deref()).map(|rating| {
        div()
            .flex()
            .items_center()
            .gap(px(6.))
            .child(icon("star", px(13.)).text_color(theme::zinc_300()))
            .child(rating)
    });
    let facts = div()
        .mt(px(16.))
        .flex()
        .items_center()
        .gap(px(16.))
        .text_size(px(14.))
        .line_height(px(20.))
        .font_weight(theme::MEDIUM)
        .text_color(theme::zinc_200())
        .children(item.release_info.clone())
        .children(rating);
    let description = item.description.clone().map(|text| {
        div()
            .mt(px(8.))
            .line_clamp(2)
            .text_ellipsis()
            .text_size(px(15.))
            .line_height(px(24.))
            .text_color(theme::zinc_200())
            .child(SharedString::from(text))
    });
    div()
        .relative()
        .h(px(height))
        .overflow_hidden()
        .child(background)
        .child(shade(90., theme::black(), 0.75, 0.8))
        .child(shade(0., theme::background(), 1., 0.55))
        .child(
            div()
                .absolute()
                .left(px(PADDING))
                .bottom(px(8.))
                .w(px(576_f32.min(width - PADDING * 2.)))
                .child(title)
                .child(facts)
                .children(description)
                .child(div().mt(px(20.)).flex().gap(px(8.)).children(buttons)),
        )
        .children(controls)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn title(id: &str, pictured: bool) -> CatalogItem {
        CatalogItem {
            id: id.into(),
            background: pictured.then(|| "picture".into()),
            ..Default::default()
        }
    }

    #[test]
    fn another_title_with_a_picture_comes_first_each_day() {
        let plain = [title("plain", false)];
        let mixed = [title("bare", false), title("a", true), title("b", true)];
        let on = |day| -> String {
            match Hero::pick([Some(&plain[..]), Some(&mixed[..])].into_iter(), day) {
                Hero::Titles(titles) => titles.items.iter().map(|item| item.id.clone()).collect(),
                _ => panic!("there are titles"),
            }
        };
        assert_eq!([on(0), on(1), on(2)], ["ab", "ba", "ab"]);
        let waits = Hero::pick([None, Some(&mixed[..])].into_iter(), 0);
        assert!(matches!(waits, Hero::Waiting));
        let nothing = Hero::pick([Some(&plain[..])].into_iter(), 0);
        assert!(matches!(nothing, Hero::Nothing));
    }

    #[test]
    fn titles_go_around_in_a_circle() {
        let row = ["a", "b", "c"].map(|id| title(id, true));
        let Hero::Titles(mut titles) = Hero::pick([Some(&row[..])].into_iter(), 0) else {
            panic!("there are titles");
        };
        assert_eq!((titles.previous(), titles.next()), (2, 1));
        titles.show(2);
        assert_eq!((titles.previous(), titles.next()), (1, 0));
    }

    #[test]
    fn only_real_ratings_show() {
        assert_eq!(rating(Some("8")), Some("8.0".into()));
        for text in [Some("0"), Some("N/A"), Some(""), None] {
            assert_eq!(rating(text), None);
        }
    }
}
