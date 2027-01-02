//! How much torrents may store and how hard to try to get them. Only in this
//! app: the web app plays no torrents.

use super::{Setting, SettingsPage, labeled, row, titled};
use crate::{
    focus::Press as _,
    preferences::{Preferences, TORRENT_CACHE, TorrentConnections},
    theme::{self, alpha, icon},
    torrent::{self, Cache},
    zoom::px,
};
use gpui::{
    Context, Div, Entity, IntoElement, Render, SharedString, Stateful, Task, Window, div,
    prelude::*,
};
use std::time::Duration;

const CONNECTIONS: [(TorrentConnections, &str, &str); 3] = [
    (
        TorrentConnections::Soft,
        "Soft",
        "Fewer peers and up to 4 MB/s. Easier on your router.",
    ),
    (
        TorrentConnections::Balanced,
        "Balanced",
        "Up to 8 MB/s. Works well for most torrents.",
    ),
    (
        TorrentConnections::Fast,
        "Fast",
        "More peers and up to 16 MB/s. Helps with slow torrents and very high quality video.",
    ),
];

impl SettingsPage {
    pub(super) fn torrents(
        &self,
        now: &Preferences,
        cache: &Entity<TorrentCache>,
        cx: &mut Context<Self>,
    ) -> Div {
        let sizes = TORRENT_CACHE.map(|mib| match mib {
            ..1024 => format!("{mib} MB").into(),
            _ => format!("{} GB", mib / 1024).into(),
        });
        let chosen = TORRENT_CACHE
            .iter()
            .position(|mib| *mib == now.torrent_cache_mib);
        let size = self.choice(
            (
                Setting::TorrentCacheSize,
                "A video that fits is downloaded whole. Applies to the next torrent.",
            ),
            sizes.to_vec(),
            chosen.unwrap_or_default(),
            |preferences, index| preferences.torrent_cache_mib = TORRENT_CACHE[index],
            cx,
        );
        let connections = CONNECTIONS.map(|(connections, name, description)| {
            connection(name, description, connections == now.torrent_connections).on_press(
                cx.listener(move |this, _, _, cx| {
                    this.change(|p| p.torrent_connections = connections, cx);
                }),
            )
        });
        let connections = div()
            .px(px(20.))
            .pt(px(20.))
            .pb(px(12.))
            .child(labeled(
                Setting::TorrentConnections.title(),
                "How hard to try to get a torrent. Applies to the next one.",
                4.,
            ))
            .child(div().mt(px(8.)).mx(px(-12.)).children(connections))
            .child(Setting::TorrentConnections.mark());
        titled(
            "Torrents",
            [
                size.into_any_element(),
                connections.into_any_element(),
                cache.clone().into_any_element(),
            ],
        )
    }
}

/// One of the connection profiles, with a mark on the chosen one.
fn connection(name: &'static str, description: &'static str, chosen: bool) -> Stateful<Div> {
    div()
        .id(name)
        .px(px(12.))
        .py(px(8.))
        .rounded(px(12.))
        .when(chosen, |row| row.bg(alpha(theme::amber_400(), 0.08)))
        .when(!chosen, |row| {
            row.hover(|row| row.bg(alpha(theme::white(), 0.035)))
        })
        .flex()
        .items_center()
        .justify_between()
        .gap(px(24.))
        .cursor_pointer()
        .child(labeled(name, description, 0.))
        .child(
            div()
                .size(px(18.))
                .flex_none()
                .children(chosen.then(|| icon("check", px(18.)).text_color(theme::amber_400()))),
        )
}

/// What the cache holds, and the button that clears it.
pub struct TorrentCache {
    cache: Option<Cache>,
    failed: bool,
    /// Measures or clears the cache.
    task: Option<Task<()>>,
    clearing: bool,
}

impl TorrentCache {
    pub fn new(cx: &mut Context<Self>) -> Self {
        let mut this = Self {
            cache: None,
            failed: false,
            task: None,
            clearing: false,
        };
        this.run(false, cx);
        this
    }

    fn run(&mut self, clear: bool, cx: &mut Context<Self>) {
        self.clearing = clear;
        self.task = Some(cx.spawn(async move |this, cx| {
            let mut clear = clear;
            loop {
                let work = cx
                    .background_executor()
                    .spawn(async move { torrent::cache(clear) });
                let result = work.await;
                let in_use = matches!(&result, Ok(cache) if cache.in_use);
                let _ = this.update(cx, |this, cx| {
                    this.failed = result.is_err();
                    this.cache = result.ok().or(this.cache);
                    this.clearing = false;
                    cx.notify();
                });
                // A video that was just closed is deleted in a moment.
                if !in_use {
                    break;
                }
                clear = false;
                cx.background_executor().timer(Duration::from_secs(1)).await;
            }
        }));
        cx.notify();
    }

    fn description(&self) -> SharedString {
        match self.cache {
            _ if self.failed => "Could not read or clear the cache. Try again.".into(),
            None => "Checking...".into(),
            Some(cache) if cache.in_use => {
                let used = size(cache.bytes);
                format!("{used} used by the open video. Deleted when you close it.").into()
            }
            Some(Cache { bytes: 0, .. }) => "Empty".into(),
            Some(cache) => format!("{} used", size(cache.bytes)).into(),
        }
    }
}

impl Render for TorrentCache {
    fn render(&mut self, _: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let holds = self
            .cache
            .is_some_and(|cache| cache.bytes > 0 && !cache.in_use);
        let enabled = !self.clearing && (holds || self.failed);
        let button = theme::small(theme::secondary_button(
            "clear-torrent-cache",
            "Clear cache",
        ));
        row(Setting::CachedTorrents, self.description()).child(
            button
                .flex_none()
                .when(!enabled, |button| button.opacity(0.5).cursor_default())
                .when(enabled, |button| {
                    button.on_press(cx.listener(|this, _, _, cx| this.run(true, cx)))
                }),
        )
    }
}

fn size(bytes: u64) -> String {
    let mb = bytes as f64 / 1e6;
    if mb < 999.5 {
        // Never "0 MB" when there is something to clear.
        format!("{:.0} MB", mb.max(1.))
    } else {
        format!("{:.1} GB", mb / 1000.)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sizes_are_short() {
        assert_eq!(size(4096), "1 MB");
        assert_eq!(size(512_000_000), "512 MB");
        assert_eq!(size(999_900_000), "1.0 GB");
        assert_eq!(size(2_147_483_648), "2.1 GB");
    }
}
