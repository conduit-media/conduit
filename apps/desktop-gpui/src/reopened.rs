//! Offers to go on with the title that was playing when the app closed, as in
//! `apps/web/src/components/reopen-prompt.tsx`.

use crate::{
    continuing::{self, ContinueCard},
    focus::Press as _,
    home::progress_edge,
    library::Library,
    posters::{OpenTitle, Posters, Start},
    store,
    theme::{self, alpha, icon},
    zoom::px,
};
use gpui::{Context, Entity, IntoElement, Render, Task, Window, div, prelude::*, relative};
use serde::{Deserialize, Serialize};
use std::time::Duration;

/// Leaving the player removes it, so one that is there at the start was left
/// by an app that closed during playback.
const FILE: &str = "open-title.json";
const SHOWN_FOR: Duration = Duration::from_secs(15);
const PICTURE: (f32, f32) = (112., 63.);

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Playing {
    pub profile_id: String,
    pub media_type: String,
    pub media_id: String,
}

impl Playing {
    pub fn remember(&self) {
        if let Err(error) = store::write(FILE, self) {
            eprintln!("could not save the open title: {error:#}");
        }
    }

    pub fn forget() {
        store::remove(FILE);
    }

    /// Forgets it too, so that it is only offered once.
    pub fn take() -> Option<Self> {
        let playing = store::read(FILE);
        Self::forget();
        playing
    }

    fn is(&self, open: &OpenTitle) -> bool {
        self.media_type == open.item.media_type && self.media_id == open.item.id
    }
}

pub struct ReopenCard {
    playing: Option<Playing>,
    library: Entity<Library>,
    posters: Entity<Posters>,
    card: Option<ContinueCard>,
    closing: Option<Task<()>>,
}

impl ReopenCard {
    pub fn new(
        playing: Playing,
        library: Entity<Library>,
        posters: Entity<Posters>,
        cx: &mut Context<Self>,
    ) -> Self {
        cx.observe(&library, |this, _, cx| this.find(cx)).detach();
        let mut card = Self {
            playing: Some(playing),
            library,
            posters,
            card: None,
            closing: None,
        };
        card.find(cx);
        card
    }

    /// The title's card in Continue Watching, which also knows the next episode.
    fn find(&mut self, cx: &mut Context<Self>) {
        let Some(playing) = &self.playing else {
            return;
        };
        let mut cards = continuing::cards(&self.library, cx).into_iter();
        self.card = cards.find(|card| playing.is(&card.open) && card.open.start == Start::Saved);
        if self.card.is_some() && self.closing.is_none() {
            self.closing = Some(cx.spawn(async move |this, cx| {
                cx.background_executor().timer(SHOWN_FOR).await;
                let _ = this.update(cx, |this, cx| this.close(cx));
            }));
        }
        cx.notify();
    }

    fn close(&mut self, cx: &mut Context<Self>) {
        self.playing = None;
        self.card = None;
        cx.notify();
    }
}

impl Render for ReopenCard {
    fn render(&mut self, _: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let Some(card) = &self.card else {
            return div();
        };
        let line = |text: String| {
            div()
                .truncate()
                .text_size(px(12.))
                .line_height(relative(1.4))
                .text_color(theme::zinc_400())
                .child(text)
        };
        let episode = card.episode.as_ref().map(|episode| {
            let title = card.title.iter().map(|title| format!(" · {title}"));
            line(std::iter::once(episode.clone()).chain(title).collect())
        });
        let picture = div()
            .flex_none()
            .w(px(PICTURE.0))
            .h(px(PICTURE.1))
            .rounded(px(8.))
            .overflow_hidden()
            .bg(theme::zinc_800())
            .children(
                continuing::picture(card, PICTURE, cx).map(|it| it.size_full().rounded(px(8.))),
            );
        let text = div()
            .flex_1()
            .min_w_0()
            .child(
                div()
                    .truncate()
                    .text_size(px(14.))
                    .line_height(relative(1.4))
                    .font_weight(theme::SEMIBOLD)
                    .text_color(theme::white())
                    .child(card.open.item.name.clone()),
            )
            .children(episode)
            .child(line(card.badge.clone()));
        let open = OpenTitle {
            start: Start::Reopened,
            ..card.open.clone()
        };
        let play = div()
            .id("reopen-play")
            .flex()
            .items_center()
            .gap(px(12.))
            .p(px(8.))
            .pr(px(48.))
            .rounded(px(12.))
            .cursor_pointer()
            .hover(|row| row.bg(alpha(theme::white(), 0.05)))
            .child(picture)
            .child(text)
            .child(icon("play-filled", px(20.)).text_color(theme::amber_400()))
            .on_press(cx.listener(move |this, _, _, cx| {
                this.close(cx);
                this.posters.update(cx, |_, cx| cx.emit(open.clone()));
            }));
        let cross = icon("x", px(16.)).text_color(theme::zinc_400());
        let dismiss = theme::icon_button("reopen-dismiss", cross, true)
            .absolute()
            .right(px(6.))
            .top(px(21.))
            .on_press(cx.listener(|this, _, _, cx| {
                cx.stop_propagation();
                this.close(cx);
            }));
        div()
            .absolute()
            .right(px(24.))
            .bottom(px(24.))
            .w(px(400.))
            .rounded(px(12.))
            .overflow_hidden()
            .border_1()
            .border_color(alpha(theme::white(), 0.15))
            .bg(theme::zinc_900())
            .shadow_xl()
            .occlude()
            .child(play)
            .when(card.fraction > 0., |view| {
                view.child(progress_edge(card.fraction, 3., 11.))
            })
            .child(dismiss)
    }
}
