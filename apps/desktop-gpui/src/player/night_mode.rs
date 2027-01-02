//! Night mode, below the tracks in the audio menu.

use super::PlayerView;
use crate::{
    preferences,
    theme::{self, alpha},
    video::audio_filter,
    zoom::px,
};
use gpui::{Context, IntoElement, div, prelude::*};

impl PlayerView {
    /// Takes effect right away and stays on for the next videos.
    fn set_night_mode(&mut self, on: bool, cx: &mut Context<Self>) {
        preferences::update(|preferences| preferences.night_mode = on);
        cx.background_executor()
            .spawn(async { preferences::save() })
            .detach();
        self.set("af", audio_filter(on));
        cx.notify();
    }

    pub(super) fn night_mode(&self, cx: &mut Context<Self>) -> impl IntoElement + use<> {
        let passthrough = self.snapshot.audio_passthrough;
        let on = preferences::get().night_mode;
        let detail = if passthrough {
            "Not available while your receiver decodes the audio"
        } else {
            "Makes quiet voices louder and loud sounds quieter"
        };
        let text = div()
            .min_w_0()
            .child(
                div()
                    .text_size(px(14.))
                    .line_height(px(20.))
                    .font_weight(theme::MEDIUM)
                    .child("Night mode"),
            )
            .child(
                div()
                    .text_size(px(12.))
                    .line_height(px(16.))
                    .text_color(theme::zinc_400())
                    .child(detail),
            );
        let row = div()
            .id("night-mode")
            .px(px(12.))
            .py(px(8.))
            .flex()
            .items_center()
            .justify_between()
            .gap(px(24.))
            .rounded(px(8.))
            .child(text)
            .child(
                theme::switch(on && !passthrough).when(passthrough, |switch| switch.opacity(0.5)),
            )
            .when(!passthrough, |row| {
                row.cursor_pointer()
                    .hover(|row| row.bg(theme::zinc_800()))
                    .on_click(cx.listener(move |this, _, _, cx| this.set_night_mode(!on, cx)))
            });
        div()
            .flex_none()
            .mt(px(4.))
            .pt(px(8.))
            .border_t_1()
            .border_color(alpha(theme::white(), 0.1))
            .child(row)
    }
}
