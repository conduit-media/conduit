//! The chapters of a file: their marks on the seek bar, the name shown while
//! seeking, and the menu.

use super::{PlayerView, format_time, track_menu::row};
use crate::{
    scrollbar::scrollbar,
    theme::{self, alpha},
    video::Chapter,
    zoom::px,
};
use gpui::{App, Context, Div, Window, div, prelude::*};
use std::time::Duration;

/// How long the name stays after a seek with the keyboard.
const NAME_FOR: Duration = Duration::from_millis(1500);
/// A seek to the start of a chapter can land a little before it.
const TOLERANCE: f64 = 0.1;
/// What mpv calls a Matroska chapter without a name.
const UNNAMED: &str = "(unnamed)";

/// The chapter that plays at `position`. The first can start later than the video.
fn at(chapters: &[Chapter], position: f64) -> Option<usize> {
    chapters
        .iter()
        .rposition(|chapter| chapter.time <= position + TOLERANCE)
}

fn name(chapters: &[Chapter], index: usize) -> String {
    let title = chapters[index].title.as_deref().unwrap_or_default().trim();
    if title.is_empty() || title == UNNAMED {
        format!("Chapter {}", index + 1)
    } else {
        title.into()
    }
}

impl PlayerView {
    /// Where chapters start, as parts of the seek bar. The start of the video needs no mark.
    pub(super) fn chapter_marks(&self) -> Vec<f32> {
        let duration = self.snapshot.duration;
        let times = self.snapshot.chapters.iter().map(|chapter| chapter.time);
        times
            .filter(|time| *time > 0. && *time < duration)
            .map(|time| (time / duration) as f32)
            .collect()
    }

    /// The host picks the chapter for the guests of a party.
    pub(super) fn can_choose_chapter(&self, cx: &App) -> bool {
        !self.snapshot.chapters.is_empty() && !self.is_led(cx)
    }

    pub(super) fn current_chapter(&self) -> Option<usize> {
        at(&self.snapshot.chapters, self.reached())
    }

    /// Shows the name for a moment, for seeks without the seek bar.
    pub(super) fn show_chapter_name(&mut self, cx: &mut Context<Self>) {
        self.chapter_name = Some(cx.spawn(async move |this, cx| {
            cx.background_executor().timer(NAME_FOR).await;
            let _ = this.update(cx, |this, cx| {
                this.chapter_name = None;
                cx.notify();
            });
        }));
    }

    /// The name of the chapter at `position` while seeking. It goes above the
    /// seek bar, at the thumb, and never past the ends of the bar.
    pub(super) fn chapter_name(&self, position: f64, zoom: f32) -> Option<Div> {
        if self.seek_target.is_none() && self.chapter_name.is_none() {
            return None;
        }
        let chapters = &self.snapshot.chapters;
        let name = name(chapters, at(chapters, position)?);
        let played = (position / self.snapshot.duration).clamp(0., 1.) as f32;
        let space = |part: f32| {
            let mut space = div();
            space.style().flex_grow = Some(part);
            space
        };
        let bubble = div()
            .min_w_0()
            .max_w(px(360. * zoom))
            .truncate()
            .px(px(10. * zoom))
            .py(px(4. * zoom))
            .rounded(px(8. * zoom))
            .bg(alpha(theme::black(), 0.8))
            .text_size(px(14. * zoom))
            .line_height(px(20. * zoom))
            .font_weight(theme::MEDIUM)
            .text_color(theme::white())
            .child(name);
        Some(
            div()
                .absolute()
                .left_0()
                .right_0()
                .bottom(px(22. * zoom))
                .flex()
                .child(space(played))
                .child(bubble)
                .child(space(1. - played)),
        )
    }

    pub(super) fn chapter_list(&self, window: &mut Window, cx: &mut Context<Self>) -> Div {
        let chapters = &self.snapshot.chapters;
        let current = self.current_chapter();
        let rows = chapters.iter().enumerate().map(|(index, chapter)| {
            let start = chapter.time;
            let selected = current == Some(index);
            let muted = if selected {
                theme::zinc_800()
            } else {
                theme::zinc_400()
            };
            row(selected)
                .id(("chapter", index))
                .flex()
                .justify_between()
                .gap(px(12.))
                .text_size(px(14.))
                .line_height(px(20.))
                .font_weight(theme::MEDIUM)
                .child(div().min_w_0().truncate().child(name(chapters, index)))
                .child(
                    div()
                        .flex_none()
                        .text_color(muted)
                        .child(format_time(start)),
                )
                .on_click(cx.listener(move |this, _, _, cx| {
                    this.menus.close();
                    // A party may have started while the menu was open.
                    if !this.is_led(cx) {
                        this.snapshot.position = start;
                        this.seek_to(start, cx);
                    }
                    cx.notify();
                }))
        });
        let rows: Vec<_> = rows.collect();
        let scroll = self.menus.scroll();
        let list = div()
            .id("chapters")
            .overflow_y_scroll()
            .track_scroll(scroll)
            .children(rows);
        div().min_h_0().flex().flex_col().child(scrollbar(
            "chapters-scrollbar",
            scroll,
            list,
            window,
            cx,
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::video::parse_chapters;

    #[test]
    fn a_position_belongs_to_the_chapter_that_started_last() {
        let chapters = parse_chapters(
            r#"[{"title":"Intro","time":5.0},{"time":60.5},{"title":"(unnamed)","time":90}]"#,
        );
        assert_eq!(at(&chapters, 2.), None);
        assert_eq!(at(&chapters, 59.), Some(0));
        assert_eq!(at(&chapters, 60.45), Some(1));
        assert_eq!(at(&chapters, 500.), Some(2));
        let names: Vec<_> = (0..3).map(|index| name(&chapters, index)).collect();
        assert_eq!(names, ["Intro", "Chapter 2", "Chapter 3"]);
    }

    #[test]
    fn one_chapter_is_the_whole_video() {
        assert!(parse_chapters("[]").is_empty());
        assert!(parse_chapters(r#"[{"title":"Movie","time":0.0}]"#).is_empty());
    }
}
