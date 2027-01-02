//! The last days and everything after them as one list by day, and the switch to it, as in
//! `apps/web/src/components/calendar-upcoming.tsx`.

use super::{Calendar, GAP, Release, picture};
use crate::{
    focus::Press as _,
    page::{self, PADDING},
    preferences::{self, CalendarView},
    scrollbar::scrollbar,
    theme::{self, alpha, icon},
    zoom::{px, units},
};
use gpui::{
    AnyElement, Context, Div, IntoElement, SharedString, Stateful, Window, div, list, prelude::*,
    relative,
};
use jiff::{ToSpan as _, civil::Date};

/// From this window width on a day has two columns.
const TWO_COLUMNS: f32 = 1024.;

/// A title's releases on one day, such as a whole season, as one entry that
/// opens the first.
#[derive(Clone, PartialEq)]
pub struct Group {
    pub first: Release,
    pub subtitle: SharedString,
}

/// Groups releases that are in order of date, title and episode.
pub fn group(releases: Vec<Release>) -> Vec<Group> {
    let groups = releases.chunk_by(|a, b| a.date == b.date && a.title == b.title);
    groups
        .map(|group| {
            let (season, episode) = group[0].place;
            let mut episodes = (episode..).zip(group);
            let in_a_row =
                season > 0 && episodes.all(|(episode, release)| release.place == (season, episode));
            let subtitle = match group.len() {
                1 => group[0].subtitle.clone(),
                count if in_a_row => {
                    let last = episode + count as i32 - 1;
                    format!("S{season} E{episode}–E{last}").into()
                }
                count => format!("{count} episodes").into(),
            };
            Group {
                first: group[0].clone(),
                subtitle,
            }
        })
        .collect()
}

pub fn days(releases: Vec<Release>) -> Vec<Vec<Group>> {
    let groups = group(releases);
    let days = groups.chunk_by(|a, b| a.first.date == b.first.date);
    days.map(<[_]>::to_vec).collect()
}

/// The day the list opens on: today, the next one with a release, or else the last one.
pub fn open_on(days: &[Vec<Group>], today: Date) -> usize {
    let next = days.iter().position(|day| day[0].first.date >= today);
    next.unwrap_or(days.len().saturating_sub(1))
}

/// "Yesterday", "Today", "Tomorrow" or the date, with the year if it is a later one.
fn day_label(date: Date, today: Date) -> String {
    if date == today {
        "Today".into()
    } else if date == today.saturating_sub(1.day()) {
        "Yesterday".into()
    } else if date == today.saturating_add(1.day()) {
        "Tomorrow".into()
    } else if date.year() <= today.year() {
        date.strftime("%A, %B %-d").to_string()
    } else {
        date.strftime("%A, %B %-d, %Y").to_string()
    }
}

impl Calendar {
    /// Its icon is the view that it opens.
    pub(super) fn view_switch(&self, cx: &mut Context<Self>) -> Stateful<Div> {
        let (next, name, label) = match self.view {
            CalendarView::Month => (
                CalendarView::Upcoming,
                "stretch-horizontal",
                "Show upcoming",
            ),
            CalendarView::Upcoming => (CalendarView::Month, "calendar-days", "Show month"),
        };
        let icon = icon(name, px(18.)).text_color(theme::zinc_300());
        theme::icon_button("calendar-view", icon, true)
            .size(px(40.))
            .border_1()
            .border_color(theme::zinc_800())
            .bg(theme::zinc_900())
            .tooltip(theme::tip(label))
            .on_press(cx.listener(move |this, _, _, cx| {
                this.view = next;
                preferences::update(|preferences| preferences.calendar_view = next);
                cx.background_executor()
                    .spawn(async { preferences::save() })
                    .detach();
                cx.notify();
            }))
    }

    pub(super) fn upcoming_page(
        &mut self,
        title: Div,
        error: Option<SharedString>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> AnyElement {
        let failed = error.is_some();
        let header = div()
            .flex_none()
            .px(px(PADDING))
            .pt(px(page::TOP))
            .pb(px(GAP))
            .child(title)
            .children(error.map(|error| page::error(error).mt(px(GAP))));
        let page = div().size_full().flex().flex_col().child(header);
        // Rows that come late would move the ones above and below.
        if self.looking {
            let loading = (!failed).then(|| page::loading("Building your calendar…"));
            return page.children(loading).into_any_element();
        }
        if self.upcoming.is_empty() {
            return page
                .child(page::message(
                    "calendar-days",
                    "Nothing new or coming up",
                    "New dates for saved titles and the series you watch show up here.",
                ))
                .into_any_element();
        }
        let columns = if units(window.viewport_size().width) >= TWO_COLUMNS {
            2
        } else {
            1
        };
        let rows = list(
            self.upcoming_list.clone(),
            cx.processor(move |this, index: usize, _, cx| {
                this.day(index, columns, cx).into_any_element()
            }),
        );
        let list = scrollbar("upcoming-scrollbar", &self.upcoming_list, rows, window, cx);
        page.child(list.flex_1().min_h_0()).into_any_element()
    }

    fn day(&self, index: usize, columns: usize, cx: &mut Context<Self>) -> Div {
        let Some(day) = self.upcoming.get(index) else {
            return div();
        };
        let (date, today) = (day[0].first.date, jiff::Zoned::now().date());
        let rows = day.iter().enumerate();
        let rows = rows.map(|(row, group)| {
            div()
                .w(relative(1. / columns as f32))
                .pr(px(8.))
                .pb(px(8.))
                .child(self.upcoming_release((index, row), group, cx))
        });
        div().px(px(PADDING)).child(
            div()
                .max_w(px(1152.))
                .flex()
                .gap(px(24.))
                .pt(px(20.))
                .pb(px(12.))
                .border_t_1()
                .border_color(alpha(theme::zinc_800(), 0.8))
                .child(
                    div()
                        .flex_none()
                        .w(px(208.))
                        .pt(px(12.))
                        .font_weight(theme::SEMIBOLD)
                        .text_color(if date == today {
                            theme::amber_400()
                        } else if date < today {
                            theme::zinc_500()
                        } else {
                            theme::zinc_100()
                        })
                        .child(day_label(date, today)),
                )
                .child(div().flex_1().min_w_0().flex().flex_wrap().children(rows)),
        )
    }

    fn upcoming_release(
        &self,
        (day, row): (usize, usize),
        group: &Group,
        cx: &mut Context<Self>,
    ) -> impl IntoElement + use<> {
        let open = group.first.clone();
        let name = SharedString::from(format!("upcoming-{day}-{row}"));
        div()
            .id(name.clone())
            .group(name.clone())
            .p(px(12.))
            .flex()
            .items_center()
            .gap(px(12.))
            .rounded(px(12.))
            .border_1()
            .border_color(theme::zinc_800())
            .bg(alpha(theme::zinc_900(), 0.75))
            .cursor_pointer()
            .hover(|row| {
                row.bg(theme::zinc_800())
                    .border_color(alpha(theme::amber_400(), 0.4))
            })
            .on_press(cx.listener(move |this, _, _, cx| this.open(&open, cx)))
            .child(
                picture(&group.first, (48., 72.))
                    .flex_none()
                    .w(px(48.))
                    .h(px(72.))
                    .rounded(px(6.)),
            )
            .child(
                div()
                    .flex_1()
                    .min_w_0()
                    .child(
                        div()
                            .truncate()
                            .text_size(px(14.))
                            .line_height(px(20.))
                            .font_weight(theme::MEDIUM)
                            .child(SharedString::from(group.first.item.name.clone())),
                    )
                    .child(
                        div()
                            .mt(px(2.))
                            .truncate()
                            .text_size(px(12.))
                            .line_height(px(16.))
                            .text_color(theme::zinc_400())
                            .child(group.subtitle.clone()),
                    ),
            )
            .child(
                icon("play-filled", px(16.))
                    .text_color(theme::zinc_500())
                    .group_hover(name, |icon| icon.text_color(theme::amber_300())),
            )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use jiff::civil::date;

    #[test]
    fn days_have_names() {
        let today = date(2026, 12, 31);
        assert_eq!(day_label(date(2026, 12, 30), today), "Yesterday");
        assert_eq!(day_label(today, today), "Today");
        assert_eq!(day_label(date(2027, 1, 1), today), "Tomorrow");
        assert_eq!(
            day_label(date(2027, 1, 2), today),
            "Saturday, January 2, 2027"
        );
    }
}
