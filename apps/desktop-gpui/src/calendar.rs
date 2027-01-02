//! When saved titles and watched series come out, as in
//! `apps/web/src/components/calendar-view.tsx` and `lib/calendar.ts`.

mod upcoming;

use crate::{
    continuing,
    focus::Press as _,
    images::artwork,
    library::{Key, Library, key},
    meta::{Meta, today},
    page::{self, PADDING},
    posters::{OpenTitle, Posters, Start},
    preferences::{self, CalendarView},
    scrollbar::scrollbar,
    theme::{self, alpha, icon},
    zoom::{px, units},
};
use conduit_core::{
    CatalogItem,
    media::{release_date_key, unsaved_series},
};
use gpui::{
    Context, Div, Entity, IntoElement, ListAlignment, ListOffset, ListState, Render, ScrollHandle,
    SharedString, Stateful, UniformListScrollHandle, Window, div, linear_color_stop,
    linear_gradient, prelude::*, relative, uniform_list,
};
use jiff::{ToSpan as _, civil::Date};
use std::collections::HashMap;
use upcoming::{Group, group};

const WEEKDAYS: [&str; 7] = [
    "Monday",
    "Tuesday",
    "Wednesday",
    "Thursday",
    "Friday",
    "Saturday",
    "Sunday",
];
/// From this window width on the page fits the window and does not scroll.
const WIDE: f32 = 1280.;
/// The width of the list of releases.
const RAIL: f32 = 320.;
const GAP: f32 = 20.;
/// A day's height when the page scrolls.
const DAY: f32 = 128.;
/// The largest poster in a day.
const POSTER: (f32, f32) = (76., 114.);
/// How far back Upcoming reaches, for episodes that were missed.
const RECENT_DAYS: i64 = 7;
/// The height of a release in the list, with the space below it.
const RELEASE: f32 = 90.;

pub struct Calendar {
    library: Entity<Library>,
    posters: Entity<Posters>,
    view: CalendarView,
    /// The first day of the month on show.
    month: Date,
    /// The known releases of that month, in order.
    groups: Vec<Group>,
    /// How many releases they are together.
    count: usize,
    /// The last days and everything after them, by day.
    upcoming: Vec<Vec<Group>>,
    /// Some titles are still being looked up.
    looking: bool,
    scroll: ScrollHandle,
    rail_scroll: UniformListScrollHandle,
    upcoming_list: ListState,
}

#[derive(Clone, PartialEq)]
struct Release {
    date: Date,
    /// The saved title's id. An add-on can answer with another one.
    title: Key,
    item: CatalogItem,
    video_id: Option<String>,
    /// Season and episode, for the order.
    place: (i32, i32),
    image: Option<String>,
    subtitle: SharedString,
}

impl Calendar {
    pub fn scroll_to_top(&self, cx: &mut Context<Self>) {
        self.scroll.set_offset(Default::default());
        self.rail_scroll
            .scroll_to_item(0, gpui::ScrollStrategy::Top);
        self.upcoming_list.scroll_to(Default::default());
        cx.notify();
    }

    pub fn new(library: Entity<Library>, posters: Entity<Posters>, cx: &mut Context<Self>) -> Self {
        cx.observe(&library, |this, _, cx| this.update(cx)).detach();
        let mut calendar = Self {
            library,
            posters,
            view: preferences::get().calendar_view,
            month: this_month(),
            groups: Vec::new(),
            count: 0,
            upcoming: Vec::new(),
            looking: true,
            scroll: ScrollHandle::new(),
            rail_scroll: UniformListScrollHandle::new(),
            upcoming_list: ListState::new(0, ListAlignment::Top, px(400.)).measure_all(),
        };
        calendar.update(cx);
        calendar
    }

    fn update(&mut self, cx: &mut Context<Self>) {
        let all;
        let open = self.looking || self.upcoming.is_empty();
        (all, self.looking) = self.library.update(cx, |library, cx| {
            let Some(items) = library.items() else {
                return (Vec::new(), true);
            };
            let saved: Vec<Key> = items.iter().map(|item| item.key()).collect();
            // Nobody waits for what is on hold or dropped.
            let followed = items.iter().filter(|item| item.status.is_none());
            let mut items: Vec<_> = followed.map(|item| item.catalog_item()).collect();
            let watched = library.candidates_and_dismissed();
            let progress: Vec<_> = watched.iter().map(|row| row.core.clone()).collect();
            let now = jiff::Timestamp::now().as_millisecond();
            let unsaved = unsaved_series(&progress, &saved, now).into_iter();
            items.extend(unsaved.map(|index| continuing::catalog_item(watched[index])));
            let items = library.shown(items, key, cx).items;
            for item in &items {
                library.want(item, cx);
            }
            let looking = !items.iter().all(|item| library.looked_up(&key(item)));
            let known = items
                .iter()
                .filter_map(|item| Some((item, library.meta(&key(item))?)));
            (releases(known), looking)
        });
        let today = jiff::Zoned::now().date();
        let start = today.saturating_sub(RECENT_DAYS.days());
        let coming = all.iter().filter(|release| release.date >= start).cloned();
        let upcoming = upcoming::days(coming.collect());
        if upcoming != self.upcoming {
            let top = if open {
                ListOffset {
                    item_ix: upcoming::open_on(&upcoming, today),
                    offset_in_item: px(0.),
                }
            } else {
                self.upcoming_list.logical_scroll_top()
            };
            self.upcoming_list.reset(upcoming.len());
            self.upcoming_list.scroll_to(top);
            self.upcoming = upcoming;
        }
        let month = self.month;
        let in_month = |release: &Release| release.date.first_of_month() == month;
        let releases: Vec<_> = all.into_iter().filter(in_month).collect();
        self.count = releases.len();
        self.groups = group(releases);
        cx.notify();
    }

    fn show(&mut self, month: Date, cx: &mut Context<Self>) {
        self.month = month;
        self.rail_scroll
            .scroll_to_item(0, gpui::ScrollStrategy::Top);
        self.update(cx);
    }

    fn open(&self, release: &Release, cx: &mut Context<Self>) {
        let open = OpenTitle {
            item: release.item.clone(),
            video_id: release.video_id.clone(),
            start: Start::Browse,
            addon: None,
        };
        self.posters.update(cx, |_, cx| cx.emit(open));
    }

    fn month_control(&self, cx: &mut Context<Self>) -> Div {
        let turn = |id, name, months: i64| {
            div()
                .id(id)
                .size(px(32.))
                .flex()
                .items_center()
                .justify_center()
                .rounded(px(6.))
                .cursor_pointer()
                .hover(|button| button.bg(theme::zinc_800()))
                .on_press(cx.listener(move |this, _, _, cx| {
                    this.show(shift_month(this.month, months), cx);
                }))
                .child(icon(name, px(18.)).text_color(theme::zinc_400()))
        };
        let current = this_month();
        div()
            .h(px(40.))
            .flex()
            .items_center()
            .rounded(px(8.))
            .border_1()
            .border_color(theme::zinc_800())
            .bg(theme::zinc_900())
            .p(px(3.))
            .child(turn("previous-month", "chevron-left", -1))
            .child(
                div()
                    .min_w(px(160.))
                    .px(px(12.))
                    .text_center()
                    .text_size(px(14.))
                    .font_weight(theme::SEMIBOLD)
                    .child(self.month.strftime("%B %Y").to_string()),
            )
            .child(turn("next-month", "chevron-right", 1))
            .children((self.month != current).then(|| {
                div()
                    .id("this-month")
                    .ml(px(4.))
                    .h(px(32.))
                    .px(px(12.))
                    .flex()
                    .items_center()
                    .gap(px(8.))
                    .rounded(px(6.))
                    .cursor_pointer()
                    .hover(|button| button.bg(theme::zinc_800()))
                    .on_press(cx.listener(move |this, _, _, cx| this.show(current, cx)))
                    .text_size(px(12.))
                    .font_weight(theme::SEMIBOLD)
                    .text_color(theme::zinc_400())
                    .child(icon("rotate-ccw", px(14.)).text_color(theme::zinc_400()))
                    .child("Today")
            }))
    }

    /// The month as weeks from Monday to Sunday.
    fn grid(&self, groups: &[Group], wide: bool, cx: &mut Context<Self>) -> Div {
        let mut days: HashMap<i8, Vec<(usize, &Group)>> = HashMap::new();
        for (index, group) in groups.iter().enumerate() {
            let day = group.first.date.day();
            days.entry(day).or_default().push((index, group));
        }
        let today = today();
        let weeks = weeks(self.month);
        let last = weeks.len() - 1;
        let weeks = weeks.into_iter().enumerate().map(|(week, days_of_week)| {
            let cells = days_of_week
                .into_iter()
                .enumerate()
                .map(|(weekday, day)| {
                    let cell = div()
                        .flex_none()
                        .w(relative(1. / 7.))
                        .overflow_hidden()
                        .border_color(alpha(theme::zinc_800(), 0.8))
                        .when(weekday < 6, |cell| cell.border_r_1())
                        .when(week < last, |cell| cell.border_b_1());
                    let Some(day) = day else {
                        return cell.bg(alpha(theme::zinc_950(), 0.35));
                    };
                    let is_today = day.to_string() == today;
                    let releases = days.remove(&day.day()).unwrap_or_default();
                    let count = releases.len();
                    // More than fit in the widest cell are only in the list.
                    let releases = releases.into_iter().take(10);
                    cell.p(px(10.))
                        .flex()
                        .flex_col()
                        .gap(px(8.))
                        .child(
                            div()
                                .flex()
                                .items_center()
                                .justify_between()
                                .child(day_number(day.day(), is_today))
                                .children((count > 1).then(|| {
                                    div()
                                        .text_size(px(12.))
                                        .text_color(theme::zinc_400())
                                        .child(format!("{count} titles"))
                                })),
                        )
                        .child(
                            div()
                                .flex_1()
                                .min_h_0()
                                .flex()
                                .gap(px(6.))
                                .overflow_hidden()
                                .children(
                                    releases
                                        .map(|(index, group)| self.day_release(index, group, cx)),
                                ),
                        )
                })
                .collect::<Vec<_>>();
            let week = div().flex().children(cells);
            if wide {
                week.flex_1().min_h_0()
            } else {
                week.flex_none().h(px(DAY))
            }
        });
        let weeks: Vec<_> = weeks.collect();
        div()
            .flex()
            .flex_col()
            .overflow_hidden()
            .rounded(px(16.))
            .border_1()
            .border_color(theme::zinc_800())
            .bg(theme::zinc_900())
            .child(
                div()
                    .flex_none()
                    .flex()
                    .border_b_1()
                    .border_color(theme::zinc_800())
                    .children(WEEKDAYS.map(|day| {
                        div()
                            .flex_none()
                            .w(relative(1. / 7.))
                            .truncate()
                            .p(px(12.))
                            .text_size(px(12.))
                            .line_height(px(16.))
                            .font_weight(theme::SEMIBOLD)
                            .text_color(theme::zinc_400())
                            .child(day)
                    })),
            )
            .children(weeks)
    }

    /// A release in its day: a poster that shows a play button on hover.
    fn day_release(&self, index: usize, group: &Group, cx: &mut Context<Self>) -> Stateful<Div> {
        let release = &group.first;
        let open = release.clone();
        div()
            .id(("day-release", index))
            .group("day-release")
            .relative()
            .h_full()
            .max_h(px(POSTER.1))
            .aspect_ratio(POSTER.0 / POSTER.1)
            .flex_none()
            .overflow_hidden()
            .rounded(px(8.))
            .cursor_pointer()
            .on_press(cx.listener(move |this, _, _, cx| this.open(&open, cx)))
            .child(picture(release, POSTER).size_full().rounded(px(8.)))
            .child(
                div()
                    .absolute()
                    .bottom_0()
                    .left_0()
                    .right_0()
                    .px(px(6.))
                    .pb(px(6.))
                    .pt(px(20.))
                    .rounded_b(px(8.))
                    .bg(linear_gradient(
                        0.,
                        linear_color_stop(theme::black(), 0.),
                        linear_color_stop(alpha(theme::black(), 0.), 1.),
                    ))
                    .text_size(px(10.))
                    .line_height(relative(1.25))
                    .font_weight(theme::SEMIBOLD)
                    .line_clamp(3)
                    // Without the episode's title, which would cover a small poster.
                    .child(SharedString::from(
                        group
                            .subtitle
                            .split(" · ")
                            .next()
                            .unwrap_or_default()
                            .to_owned(),
                    )),
            )
            .child(
                div()
                    .absolute()
                    .inset_0()
                    .rounded(px(8.))
                    .border_1()
                    .border_color(theme::zinc_700())
                    .group_hover("day-release", |ring| {
                        ring.border_color(alpha(theme::amber_400(), 0.7))
                    }),
            )
            .child(
                div()
                    .absolute()
                    .inset_0()
                    .rounded(px(8.))
                    .flex()
                    .items_center()
                    .justify_center()
                    .bg(alpha(theme::zinc_950(), 0.65))
                    .opacity(0.)
                    .group_hover("day-release", |cover| cover.opacity(1.))
                    .child(
                        div()
                            .size(px(36.))
                            .flex()
                            .items_center()
                            .justify_center()
                            .rounded_full()
                            .bg(theme::amber_400())
                            .child(icon("play-filled", px(16.)).text_color(theme::zinc_950())),
                    ),
            )
    }

    /// A release in the list next to the month.
    fn rail_release(
        &self,
        index: usize,
        group: &Group,
        cx: &mut Context<Self>,
    ) -> impl IntoElement + use<> {
        let release = &group.first;
        let open = release.clone();
        let line = || div().truncate().line_height(px(16.)).text_size(px(12.));
        div().h(px(RELEASE)).pr(px(4.)).child(
            div()
                .id(("release", index))
                .group("release")
                .h(px(RELEASE - 8.))
                .px(px(12.))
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
                    picture(release, (40., 56.))
                        .flex_none()
                        .w(px(40.))
                        .h(px(56.))
                        .rounded(px(6.)),
                )
                .child(
                    div()
                        .flex_1()
                        .min_w_0()
                        .child(
                            line()
                                .font_weight(theme::SEMIBOLD)
                                .text_color(theme::amber_400())
                                .child(release.date.strftime("%b %-d").to_string()),
                        )
                        .child(
                            line()
                                .mt(px(4.))
                                .text_size(px(14.))
                                .line_height(px(20.))
                                .font_weight(theme::MEDIUM)
                                .child(SharedString::from(release.item.name.clone())),
                        )
                        .child(
                            line()
                                .mt(px(2.))
                                .text_color(theme::zinc_400())
                                .child(group.subtitle.clone()),
                        ),
                )
                .child(
                    icon("play-filled", px(16.))
                        .text_color(theme::zinc_500())
                        .group_hover("release", |icon| icon.text_color(theme::amber_300())),
                ),
        )
    }

    fn rail(&self, window: &mut Window, cx: &mut Context<Self>) -> Div {
        // Rows that come late would move the ones above and below.
        if self.looking {
            let failed = self.library.read(cx).error().is_some();
            return div().children((!failed).then(|| page::loading("Building your calendar…")));
        }
        let count = self.groups.len();
        if count == 0 {
            return div().child(
                page::message(
                    "calendar-days",
                    "No releases this month",
                    "Save a title, watch a series, or try another month.",
                )
                .rounded(px(16.))
                .border_1()
                .border_color(alpha(theme::zinc_800(), 0.8))
                .bg(theme::zinc_900()),
            );
        }
        let rows = uniform_list(
            "releases",
            count,
            cx.processor(|this, range: std::ops::Range<usize>, _, cx| {
                let groups = this.groups.get(range.clone());
                let groups = groups.into_iter().flatten().enumerate();
                groups
                    .map(|(index, group)| this.rail_release(range.start + index, group, cx))
                    .collect()
            }),
        )
        .track_scroll(&self.rail_scroll);
        let handle = self.rail_scroll.0.borrow().base_handle.clone();
        scrollbar("releases-scrollbar", &handle, rows, window, cx)
    }
}

impl Render for Calendar {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let size = window.viewport_size();
        let wide = units(size.width) >= WIDE;
        let title = page::header(
            "Calendar",
            "Releases from your library and the series you watch.",
            div(),
        )
        .h_auto()
        .pb_0()
        .flex_none();
        let switch = self.view_switch(cx).flex_none();
        let title_row = |title: Div, switch| {
            let title = title.flex_1().min_w_0();
            div()
                .flex()
                .items_end()
                .gap(px(GAP))
                .child(title)
                .child(switch)
        };
        let error = self.library.read(cx).error();
        if self.view == CalendarView::Upcoming {
            return self.upcoming_page(title_row(title, switch), error, window, cx);
        }
        let control = div().flex().child(self.month_control(cx));
        let page = div()
            .id("calendar")
            .size_full()
            .px(px(PADDING))
            .py(px(page::TOP));

        let count = (!self.looking).then_some(self.count);
        let grid = self.grid(&self.groups, wide, cx);
        let rail = self.rail(window, cx);
        let error = error.map(|error| page::error(error).mt(px(GAP)).flex_none());
        if wide {
            return page
                .flex()
                .flex_col()
                .child(
                    div()
                        .flex_none()
                        .flex()
                        .items_end()
                        .gap(px(GAP))
                        .child(title)
                        .child(control.flex_1().justify_center())
                        .child(
                            div()
                                .flex_none()
                                .w(px(RAIL))
                                .flex()
                                .gap(px(12.))
                                .child(rail_header(count).flex_1())
                                .child(switch),
                        ),
                )
                .children(error)
                .child(
                    div()
                        .mt(px(GAP))
                        .flex_1()
                        .min_h_0()
                        .flex()
                        .gap(px(GAP))
                        .child(grid.flex_1().min_w_0())
                        .child(rail.flex_none().w(px(RAIL))),
                )
                .into_any_element();
        }
        // The list scrolls by itself once it is taller than this.
        let height = if self.looking {
            0.
        } else {
            self.groups.len() as f32 * RELEASE
        };
        let height = height.min(units(size.height) - 160.);
        let page = page
            .overflow_y_scroll()
            .track_scroll(&self.scroll)
            .child(title_row(title, switch))
            .child(control.mt(px(GAP)))
            .children(error)
            .child(grid.mt(px(GAP)))
            .child(rail_header(count).mt(px(GAP)).mb(px(12.)))
            .child(rail.when(height > 0., |rail| rail.h(px(height))));
        scrollbar("calendar-scrollbar", &self.scroll, page, window, cx)
            .size_full()
            .into_any_element()
    }
}

/// `count` is `None` until all releases are known.
fn rail_header(count: Option<usize>) -> Div {
    let count = count.map(|count| match count {
        1 => "1 release".to_owned(),
        count => format!("{count} releases"),
    });
    div()
        .flex_none()
        .h(px(40.))
        .px(px(4.))
        .flex()
        .items_center()
        .justify_between()
        .child(
            div()
                .text_size(px(14.))
                .font_weight(theme::SEMIBOLD)
                .child("This month"),
        )
        .child(
            div()
                .text_size(px(12.))
                .text_color(theme::zinc_400())
                .children(count),
        )
}

fn day_number(day: i8, today: bool) -> Div {
    div()
        .flex_none()
        .size(px(24.))
        .flex()
        .items_center()
        .justify_center()
        .rounded_full()
        .text_size(px(12.))
        .map(|number| {
            if today {
                number
                    .bg(theme::amber_400())
                    .font_weight(theme::SEMIBOLD)
                    .text_color(theme::zinc_950())
            } else {
                number
                    .font_weight(theme::MEDIUM)
                    .text_color(theme::zinc_400())
            }
        })
        .child(day.to_string())
}

fn picture(release: &Release, size: (f32, f32)) -> Div {
    let picture = div().overflow_hidden().bg(theme::zinc_800());
    match &release.image {
        Some(url) => picture.child(artwork(url.clone(), size).size_full().rounded(px(6.))),
        None => picture
            .flex()
            .items_center()
            .justify_center()
            .child(icon("film", px(18.)).text_color(theme::zinc_500())),
    }
}

fn this_month() -> Date {
    jiff::Zoned::now().date().first_of_month()
}

fn shift_month(month: Date, months: i64) -> Date {
    month.saturating_add(months.months())
}

/// The weeks of a month from Monday to Sunday, with `None` outside the month.
fn weeks(month: Date) -> Vec<[Option<Date>; 7]> {
    let offset = month.weekday().to_monday_zero_offset() as usize;
    let days = month.days_in_month() as usize;
    let mut weeks = vec![[None; 7]; (offset + days).div_ceil(7)];
    for (index, day) in month.series(1.day()).take(days).enumerate() {
        weeks[(offset + index) / 7][(offset + index) % 7] = Some(day);
    }
    weeks
}

/// All releases with a date, in order.
fn releases<'a>(titles: impl Iterator<Item = (&'a CatalogItem, &'a Meta)>) -> Vec<Release> {
    let day = |released: Option<&str>| release_date_key(released)?.parse::<Date>().ok();
    let mut releases = Vec::new();
    for (saved, meta) in titles {
        let item = CatalogItem {
            name: meta.name.clone(),
            poster: meta.poster.clone(),
            background: meta.background.clone(),
            ..saved.clone()
        };
        if saved.media_type == "movie" {
            releases.extend(day(meta.released.as_deref()).map(|date| Release {
                date,
                title: key(saved),
                image: item.poster.clone(),
                item,
                video_id: None,
                place: (0, 0),
                subtitle: "Movie release".into(),
            }));
            continue;
        }
        releases.extend(meta.videos.iter().filter_map(|video| {
            Some(Release {
                date: day(video.core.released.as_deref())?,
                title: key(saved),
                image: item.poster.clone().or_else(|| video.thumbnail.clone()),
                item: item.clone(),
                video_id: Some(video.core.id.clone()),
                place: (
                    video.core.season.unwrap_or(0),
                    video.core.episode.unwrap_or(0),
                ),
                subtitle: format!("{} · {}", video.label(), video.title).into(),
            })
        }));
    }
    releases.sort_by(|a, b| {
        let order = |release: &Release| (release.date, release.item.name.to_lowercase());
        order(a).cmp(&order(b)).then(a.place.cmp(&b.place))
    });
    releases
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::meta::normalize_meta;
    use jiff::civil::date;
    use serde_json::json;

    #[test]
    fn months_turn_across_years() {
        assert_eq!(shift_month(date(2026, 1, 1), -1), date(2025, 12, 1));
        assert_eq!(shift_month(date(2026, 12, 1), 1), date(2027, 1, 1));
    }

    #[test]
    fn weeks_start_on_monday() {
        // June 2026 starts on a Monday and has 30 days.
        let june = weeks(date(2026, 6, 1));
        assert_eq!(june.len(), 5);
        assert_eq!(june[0][0], Some(date(2026, 6, 1)));
        assert_eq!(june[4][1], Some(date(2026, 6, 30)));
        assert_eq!(june[4][2], None);
        // February 2024 starts on a Thursday and has a leap day.
        let february = weeks(date(2024, 2, 1));
        assert_eq!(february[0][2], None);
        assert_eq!(february[0][3], Some(date(2024, 2, 1)));
        assert_eq!(february[4][3], Some(date(2024, 2, 29)));
    }

    #[test]
    fn releases_are_in_order_and_need_a_date() {
        let title = |value: serde_json::Value| -> (CatalogItem, Meta) {
            let item = serde_json::from_value(value.clone()).unwrap();
            let meta = normalize_meta(&value, &item);
            (item, meta)
        };
        let titles = [
            title(
                json!({ "id": "show", "type": "series", "name": "Show", "videos": [
                { "id": "b", "season": 1, "episode": 2, "title": "Two", "released": "2026-06-03T00:00:00.000Z" },
                { "id": "a", "season": 1, "episode": 1, "title": "One", "released": "2026-06-03" },
                { "id": "never", "season": 1, "episode": 3, "released": "sometime" },
                { "id": "impossible", "season": 1, "episode": 4, "released": "2026-02-30" },
                { "id": "july", "season": 1, "episode": 5, "released": "2026-07-01" }
            ] }),
            ),
            title(
                json!({ "id": "film", "type": "movie", "name": "a film", "released": "2026-06-03" }),
            ),
            title(json!({ "id": "undated", "type": "movie", "name": "Undated" })),
        ];
        let all = releases(titles.iter().map(|(item, meta)| (item, meta)));
        let labels = |releases: &[Release]| {
            let labels = releases.iter().map(|release| release.subtitle.to_string());
            labels.collect::<Vec<_>>()
        };
        assert_eq!(
            labels(&all[..3]),
            ["Movie release", "S1 E1 · One", "S1 E2 · Two"]
        );
        assert_eq!(all[1].video_id.as_deref(), Some("a"));
        assert_eq!(all[3].date, date(2026, 7, 1));
        assert_eq!(all.len(), 4);

        let days = upcoming::days(all);
        let days: Vec<Vec<_>> = days
            .iter()
            .map(|day| day.iter().map(|group| group.subtitle.as_ref()).collect())
            .collect();
        assert_eq!(days[0], ["Movie release", "S1 E1–E2"]);
        assert_eq!(days[1].len(), 1);
    }
}
