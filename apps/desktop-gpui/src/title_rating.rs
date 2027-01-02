//! The user's own rating of a title on the connected services, as in
//! `apps/web/src/components/title-rating.tsx`.

use crate::{
    api::{Api, Refused, SavedRating},
    focus::{self, Press as _},
    menu::Dismiss,
    scrollbar::scrollbar,
    theme::{self, alpha, icon},
    zoom::px,
};
use conduit_core::CatalogItem;
use gpui::{
    App, Context, Div, Entity, FocusHandle, IntoElement, KeyDownEvent, MouseButton, Render,
    ScrollHandle, SharedString, Stateful, Window, div, prelude::*, relative,
};

/// Of one of the five stars, each worth two points.
const STAR: f32 = 48.;

/// The user's rating of one title. Drawn, it is the dialog that changes it.
pub struct TitleRating {
    api: Api,
    profile: String,
    item: CatalogItem,
    /// Without services on older servers, and when none is connected.
    saved: SavedRating,
    /// What the dialog's stars show.
    score: Option<f64>,
    /// The points under the pointer.
    hovered: Option<u8>,
    saving: bool,
    error: Option<SharedString>,
    open: bool,
    focus: FocusHandle,
    /// Gets the keyboard back.
    previous: Option<FocusHandle>,
    scroll: ScrollHandle,
}

impl TitleRating {
    pub fn new(api: Api, profile: String, item: CatalogItem, cx: &mut Context<Self>) -> Self {
        let rating = Self {
            api,
            profile,
            item,
            saved: SavedRating::default(),
            score: None,
            hovered: None,
            saving: false,
            error: None,
            open: false,
            focus: cx.focus_handle(),
            previous: None,
            scroll: ScrollHandle::new(),
        };
        if can_rate(&rating.item) {
            rating.load(cx);
        }
        rating
    }

    fn load(&self, cx: &mut Context<Self>) {
        let (api, profile, item) = (self.api.clone(), self.profile.clone(), self.item.clone());
        cx.spawn(async move |this, cx| {
            // Without an answer there is nothing to offer.
            let saved = api.rating(&profile, &item.media_type, &item.id).await;
            let _ = this.update(cx, |this, cx| {
                this.saved = saved.unwrap_or_default();
                cx.notify();
            });
        })
        .detach();
    }

    pub fn is_open(&self) -> bool {
        self.open
    }

    fn open(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.open = true;
        self.hovered = None;
        self.score = self.saved.rating;
        self.error = self.saved.error.clone().map(Into::into);
        self.previous = window.focused(cx);
        window.focus(&self.focus, cx);
        cx.notify();
    }

    fn close(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        // It still has to say when the rating is not saved.
        if self.saving {
            return;
        }
        self.open = false;
        if let Some(previous) = self.previous.take() {
            window.focus(&previous, cx);
        }
        cx.notify();
    }

    /// Saves the rating on every service, or with `None` removes it.
    fn save(&mut self, rating: Option<u8>, window: &mut Window, cx: &mut Context<Self>) {
        if self.saving {
            return;
        }
        self.saving = true;
        self.error = None;
        // The button that was pressed may go away.
        window.focus(&self.focus, cx);
        cx.notify();
        let (api, profile, item) = (self.api.clone(), self.profile.clone(), self.item.clone());
        cx.spawn_in(window, async move |this, cx| {
            let result = api
                .rate(&profile, &item.media_type, &item.id, rating)
                .await
                .map_err(|error| match error.downcast::<Refused>() {
                    Ok(refused) => refused.to_string(),
                    Err(_) => "The rating was not saved. Try again.".to_owned(),
                });
            let _ = this.update_in(cx, |this, window, cx| {
                this.saving = false;
                let error = match result {
                    Ok(mut saved) => {
                        let error = saved.error.take();
                        this.saved = saved;
                        error
                    }
                    Err(error) => Some(error),
                };
                match error {
                    Some(error) => this.error = Some(error.into()),
                    None => this.close(window, cx),
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn key_down(&mut self, event: &KeyDownEvent, window: &mut Window, cx: &mut Context<Self>) {
        match event.keystroke.key.as_str() {
            _ if self.saving => {}
            "left" => self.score = Some(step(self.score, true)),
            "right" => self.score = Some(step(self.score, false)),
            "enter" if self.focus.is_focused(window) => {
                if let Some(rating) = self.score.and_then(points) {
                    self.save(Some(rating), window, cx);
                }
            }
            _ => {}
        }
        cx.notify();
    }

    fn stars(&self, score: f64, cx: &mut Context<Self>) -> Div {
        let stars = (0..5u8).map(|star| {
            div()
                .relative()
                .child(icon("star", px(STAR)).text_color(theme::zinc_600()))
                .child(
                    div()
                        .absolute()
                        .top_0()
                        .left_0()
                        .h_full()
                        .w(relative(filled(score, star)))
                        .overflow_hidden()
                        .child(icon("star-filled", px(STAR)).text_color(theme::amber_400())),
                )
        });
        // Each half star is a choice.
        let halves = (1..=10u8).map(|points| {
            div()
                .id(("points", usize::from(points)))
                .flex_1()
                .h_full()
                .cursor_pointer()
                .on_hover(cx.listener(move |this, hovered: &bool, _, cx| {
                    if *hovered {
                        this.hovered = Some(points);
                    } else if this.hovered == Some(points) {
                        this.hovered = None;
                    }
                    cx.notify();
                }))
                .on_click(cx.listener(move |this, _, _, cx| {
                    if !this.saving {
                        this.score = Some(points.into());
                        cx.notify();
                    }
                }))
        });
        div()
            .relative()
            .flex()
            .child(div().flex().gap(px(8.)).px(px(4.)).children(stars))
            .child(div().absolute().inset_0().flex().children(halves))
    }
}

/// The button that shows the rating and opens the dialog.
pub fn rating_button(rating: &Entity<TitleRating>, cx: &App) -> Option<Stateful<Div>> {
    let saved = &rating.read(cx).saved;
    if saved.services.is_empty() {
        return None;
    }
    let (name, color, label) = match saved.rating {
        Some(rating) => ("star-filled", theme::amber_300(), format!("{rating}/10")),
        None => ("star", theme::zinc_100(), "Rate".to_owned()),
    };
    let rating = rating.clone();
    Some(
        theme::secondary_button("rate", icon(name, px(16.)).text_color(color))
            .text_color(color)
            .child(label)
            .on_press(move |_, window, cx| {
                rating.update(cx, |rating, cx| rating.open(window, cx));
            }),
    )
}

/// The score after an arrow key. Without one, they start at either end.
fn step(score: Option<f64>, down: bool) -> f64 {
    match (score, down) {
        (None, true) => 10.,
        (None, false) => 1.,
        (Some(score), true) => (score.ceil() - 1.).max(1.),
        (Some(score), false) => (score.floor() + 1.).min(10.),
    }
}

/// How much of a star is filled, from 0 to 1.
fn filled(score: f64, star: u8) -> f32 {
    ((score - f64::from(star) * 2.) / 2.).clamp(0., 1.) as f32
}

/// What can be saved. Services only take whole points.
fn points(score: f64) -> Option<u8> {
    (1..=10).find(|points| f64::from(*points) == score)
}

/// Services know movies and shows by their IMDb id.
fn can_rate(item: &CatalogItem) -> bool {
    let digits = item.id.strip_prefix("tt").unwrap_or_default();
    matches!(&*item.media_type, "movie" | "series")
        && !digits.is_empty()
        && digits.bytes().all(|byte| byte.is_ascii_digit())
}

impl Render for TitleRating {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        focus::modal(&self.focus, cx);
        let heading = div()
            .flex()
            .items_center()
            .gap(px(16.))
            .child(
                div()
                    .flex_1()
                    .min_w_0()
                    .text_size(px(18.))
                    .line_height(px(28.))
                    .font_weight(theme::SEMIBOLD)
                    .child(format!("Rate {}", self.item.name)),
            )
            .child(
                theme::icon_button(
                    "close",
                    icon("x", px(18.)).text_color(theme::zinc_400()),
                    true,
                )
                .on_press(cx.listener(|this, _, window, cx| this.close(window, cx))),
            );
        let score = self.hovered.map(f64::from).or(self.score);
        let number = div()
            .flex()
            .items_end()
            .justify_center()
            .gap(px(4.))
            .text_size(px(60.))
            .line_height(px(60.))
            .font_weight(theme::SEMIBOLD)
            .child(score.map_or("–".to_owned(), |score| score.to_string()))
            .child(
                div()
                    .text_size(px(24.))
                    .line_height(px(40.))
                    .text_color(theme::zinc_400())
                    .child("/10"),
            );
        let text = |text: SharedString| {
            div()
                .text_center()
                .text_size(px(14.))
                .line_height(px(20.))
                .child(text)
        };
        let services = self.saved.services.join(", ");
        let points = self.score.and_then(points).filter(|_| !self.saving);
        let save = theme::button("save", "Save");
        let save = match points {
            Some(points) => save.on_press(cx.listener(move |this, _, window, cx| {
                this.save(Some(points), window, cx);
            })),
            None => save.opacity(0.5).cursor_default(),
        };
        let remove = self.saved.rating.map(|_| {
            let remove = theme::secondary_button("remove", "Remove");
            if self.saving {
                return remove.opacity(0.5).cursor_default();
            }
            remove.on_press(cx.listener(|this, _, window, cx| this.save(None, window, cx)))
        });
        let dialog = div()
            .key_context("Menu")
            .track_focus(&self.focus)
            .on_action(cx.listener(|this, _: &Dismiss, window, cx| this.close(window, cx)))
            .on_key_down(cx.listener(Self::key_down))
            .on_mouse_down(MouseButton::Left, |_, _, cx| cx.stop_propagation())
            .w(px(512.))
            .p(px(24.))
            .flex()
            .flex_col()
            .gap(px(20.))
            .rounded(px(16.))
            .border_1()
            .border_color(theme::zinc_800())
            .bg(theme::zinc_950())
            .shadow_2xl()
            .child(heading)
            .child(number)
            .child(
                div()
                    .flex()
                    .justify_center()
                    .child(self.stars(score.unwrap_or_default(), cx)),
            )
            .child(text(format!("Saves to {services}").into()).text_color(theme::zinc_300()))
            .children(
                self.error
                    .clone()
                    .map(|error| text(error).text_color(theme::red_400())),
            )
            .child(
                div()
                    .flex()
                    .justify_end()
                    .gap(px(8.))
                    .children(remove)
                    .child(save),
            );
        // Scrolls when the window is shorter than the dialog.
        let page = div()
            .id("title-rating")
            .size_full()
            .overflow_y_scroll()
            .track_scroll(&self.scroll)
            .child(
                div()
                    .min_h_full()
                    .p(px(16.))
                    .flex()
                    .items_center()
                    .justify_center()
                    .on_mouse_down(
                        MouseButton::Left,
                        cx.listener(|this, _, window, cx| this.close(window, cx)),
                    )
                    .child(dialog),
            );
        scrollbar("title-rating-scrollbar", &self.scroll, page, window, cx)
            .size_full()
            .bg(alpha(theme::black(), 0.75))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn arrow_keys_stay_on_the_scale() {
        assert_eq!(step(None, false), 1.);
        assert_eq!(step(None, true), 10.);
        assert_eq!(step(Some(10.), false), 10.);
        assert_eq!(step(Some(1.), true), 1.);
        assert_eq!(step(Some(8.5), false), 9.);
        assert_eq!(step(Some(8.5), true), 8.);
    }

    #[test]
    fn stars_fill_by_halves() {
        let stars = |score| [0, 1, 2, 3, 4].map(|star| filled(score, star));
        assert_eq!(stars(0.), [0.; 5]);
        assert_eq!(stars(7.), [1., 1., 1., 0.5, 0.]);
        assert_eq!(stars(10.), [1.; 5]);
    }

    #[test]
    fn only_whole_points_can_be_saved() {
        assert_eq!(points(9.), Some(9));
        assert_eq!(points(8.5), None);
    }
}
