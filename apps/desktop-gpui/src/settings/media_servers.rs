//! Jellyfin, Plex, Emby and Silo. Follows `MediaServersSettings` in the web app.

use super::{Setting, SettingsEvent, SettingsPage, labeled, titled};
use crate::{
    api::{
        Api, MediaServer, MediaServerKind, PlexAddress, PlexCode, PlexServer, PlexUser, PlexUsers,
        PlexWhere,
    },
    focus::Press as _,
    input::{Kind, Submitted, TextField},
    page,
    profiles::is_web_address,
    theme,
    zoom::px,
};
use anyhow::Result;
use gpui::{
    App, AsyncApp, Context, Div, Entity, Focusable as _, IntoElement, Render, SharedString,
    Stateful, Task, WeakEntity, Window, div, prelude::*,
};
use serde_json::{Value, json};
use std::time::{Duration, Instant};

const KINDS: [MediaServerKind; 4] = [
    MediaServerKind::Jellyfin,
    MediaServerKind::Plex,
    MediaServerKind::Emby,
    MediaServerKind::Silo,
];
const POLL: Duration = Duration::from_secs(3);
/// How long Plex accepts a code.
const CODE_LIFE: Duration = Duration::from_secs(15 * 60);

pub struct MediaServers {
    api: Api,
    page: WeakEntity<SettingsPage>,
    profile: String,
    /// `None` until the server answers.
    servers: Option<Vec<MediaServer>>,
    adding: Option<Adding>,
    pending: bool,
    /// What went wrong, and with which server. `None` is the one being added.
    error: Option<(Option<String>, SharedString)>,
    /// Asks again while a first sync is running.
    refresh: Option<Task<()>>,
}

enum Adding {
    Password {
        kind: MediaServerKind,
        address: Entity<TextField>,
        name: Entity<TextField>,
        password: Entity<TextField>,
    },
    Plex(
        PlexStep,
        #[allow(dead_code, reason = "stops when dropped")] Task<()>,
    ),
}

/// Every step returns a handle for the next one.
enum PlexStep {
    Loading,
    Code(PlexCode),
    User {
        handle: String,
        users: Vec<PlexUser>,
        /// The one whose PIN is being typed.
        locked: Option<(PlexUser, Entity<TextField>)>,
    },
    Server {
        handle: String,
        servers: Vec<PlexServer>,
    },
}

impl Adding {
    fn kind(&self) -> MediaServerKind {
        match self {
            Self::Password { kind, .. } => *kind,
            Self::Plex(..) => MediaServerKind::Plex,
        }
    }
}

impl MediaServers {
    pub fn new(
        api: Api,
        page: WeakEntity<SettingsPage>,
        profile: String,
        cx: &mut Context<Self>,
    ) -> Self {
        let servers = Self {
            api,
            page,
            profile,
            servers: None,
            adding: None,
            pending: false,
            error: None,
            refresh: None,
        };
        servers.load(cx).detach();
        servers
    }

    fn load(&self, cx: &mut Context<Self>) -> Task<()> {
        let (api, profile) = (self.api.clone(), self.profile.clone());
        cx.spawn(async move |this, cx| {
            let result = api.media_servers(&profile).await;
            let _ = this.update(cx, |this, cx| match result {
                Ok(servers) => this.show(servers, cx),
                Err(error) => this.fail(None, &error, cx),
            });
        })
    }

    fn fail(&mut self, server: Option<String>, error: &anyhow::Error, cx: &mut Context<Self>) {
        self.error = Some((server, format!("{error:#}").into()));
        cx.notify();
    }

    fn show(&mut self, servers: Vec<MediaServer>, cx: &mut Context<Self>) {
        let state = |servers: &[MediaServer]| -> Vec<_> {
            let servers = servers.iter();
            servers
                .map(|s| (s.id.clone(), s.last_synced_at.clone(), s.listed_first))
                .collect()
        };
        let old = self.servers.as_deref().map(state);
        let changed = old.is_some_and(|old| old != state(&servers));
        let syncing = servers.iter().any(MediaServer::syncing);
        self.refresh = syncing.then(|| {
            cx.spawn(async move |this, cx| {
                cx.background_executor().timer(POLL).await;
                let Ok(load) = this.update(cx, |this, cx| this.load(cx)) else {
                    return;
                };
                load.await;
            })
        });
        self.servers = Some(servers);
        if changed {
            let _ = self
                .page
                .update(cx, |_, cx| cx.emit(SettingsEvent::MediaServers));
        }
        cx.notify();
    }

    /// Runs one request at a time. `done` gets its answer.
    fn run<T: 'static>(
        &mut self,
        server: Option<String>,
        request: impl Future<Output = Result<T>> + 'static,
        done: impl FnOnce(&mut Self, T, &mut Context<Self>) + 'static,
        cx: &mut Context<Self>,
    ) {
        if std::mem::replace(&mut self.pending, true) {
            return;
        }
        self.error = None;
        cx.notify();
        cx.spawn(async move |this, cx| {
            let result = request.await;
            let _ = this.update(cx, |this, cx| {
                this.pending = false;
                match result {
                    Ok(answer) => done(this, answer, cx),
                    Err(error) => this.fail(server, &error, cx),
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn connected(&mut self, servers: Vec<MediaServer>, cx: &mut Context<Self>) {
        self.adding = None;
        self.show(servers, cx);
    }

    fn add(&mut self, kind: MediaServerKind, window: &mut Window, cx: &mut Context<Self>) {
        self.error = None;
        if kind == MediaServerKind::Plex {
            let sign_in = self.plex_sign_in(cx);
            self.adding = Some(Adding::Plex(PlexStep::Loading, sign_in));
            cx.notify();
            return;
        }
        let mut field = |placeholder: &'static str, kind| {
            let field = cx.new(|cx| TextField::new("", placeholder, kind, cx).compact());
            cx.subscribe(&field, |this, _, _: &Submitted, cx| this.connect(cx))
                .detach();
            cx.observe(&field, |_, _, cx| cx.notify()).detach();
            field
        };
        let address = field("http://192.168.1.20:8096", Kind::Text);
        let name = match kind {
            MediaServerKind::Silo => "user or user#profile",
            _ => "User name",
        };
        let name = field(name, Kind::Text);
        let password = field("Password", Kind::Password);
        window.focus(&address.focus_handle(cx), cx);
        self.adding = Some(Adding::Password {
            kind,
            address,
            name,
            password,
        });
        cx.notify();
    }

    fn connect(&mut self, cx: &mut Context<Self>) {
        let Some(Adding::Password {
            kind,
            address,
            name,
            password,
        }) = &self.adding
        else {
            return;
        };
        let text = |field: &Entity<TextField>| field.read(cx).text().to_owned();
        let (kind, address, name) = (*kind, text(address), text(name));
        let password = text(password);
        if address.trim().is_empty() || name.trim().is_empty() {
            return;
        }
        let (api, profile) = (self.api.clone(), self.profile.clone());
        let request = async move {
            api.connect_media_server(&profile, kind, address.trim(), name.trim(), &password)
                .await
        };
        self.run(None, request, Self::connected, cx);
    }

    fn sync(&mut self, id: &str, cx: &mut Context<Self>) {
        let (api, profile, server) = (self.api.clone(), self.profile.clone(), id.to_owned());
        let request = async move { api.sync_media_server(&profile, &server).await };
        self.run(Some(id.to_owned()), request, Self::show, cx);
    }

    fn configure(&mut self, id: &str, options: Value, cx: &mut Context<Self>) {
        let (api, profile, server) = (self.api.clone(), self.profile.clone(), id.to_owned());
        let request = async move {
            api.configure_media_server(&profile, &server, &options)
                .await
        };
        self.run(Some(id.to_owned()), request, Self::show, cx);
    }

    fn disconnect(&mut self, id: &str, cx: &mut Context<Self>) {
        let (api, profile, server) = (self.api.clone(), self.profile.clone(), id.to_owned());
        let request = async move {
            api.disconnect_media_server(&profile, &server).await?;
            api.media_servers(&profile).await
        };
        self.run(Some(id.to_owned()), request, Self::show, cx);
    }

    /// Gets a code and waits until it is entered.
    fn plex_sign_in(&self, cx: &mut Context<Self>) -> Task<()> {
        let (api, profile) = (self.api.clone(), self.profile.clone());
        cx.spawn(async move |this, cx| {
            let result = async {
                let code = api.start_plex_sign_in(&profile).await?;
                let handle = code.handle.clone();
                this.update(cx, |this, cx| this.turn(PlexStep::Code(code), cx))?;
                wait_for_users(&api, &profile, &handle, cx).await
            };
            let result = result.await;
            let _ = this.update(cx, |this, cx| match result {
                Ok((handle, users)) => {
                    // Without a Plex Home there is nobody to choose between.
                    let only = match users.as_slice() {
                        [user] if !user.has_pin => Some(user.id.clone()),
                        _ => None,
                    };
                    let step = PlexStep::User {
                        handle,
                        users,
                        locked: None,
                    };
                    this.turn(step, cx);
                    if let Some(user) = only {
                        this.choose_user(user, None, cx);
                    }
                }
                Err(error) => {
                    this.turn(PlexStep::Loading, cx);
                    this.fail(None, &error, cx);
                }
            });
        })
    }

    fn turn(&mut self, next: PlexStep, cx: &mut Context<Self>) {
        if let Some(Adding::Plex(step, _)) = &mut self.adding {
            *step = next;
            cx.notify();
        }
    }

    fn choose_user(&mut self, user: String, pin: Option<String>, cx: &mut Context<Self>) {
        let Some(Adding::Plex(PlexStep::User { handle, .. }, _)) = &self.adding else {
            return;
        };
        let (api, profile, handle) = (self.api.clone(), self.profile.clone(), handle.clone());
        let request = async move {
            api.plex_servers(&profile, &handle, &user, pin.as_deref())
                .await
        };
        let done = |this: &mut Self, (handle, servers), cx: &mut Context<Self>| {
            this.turn(PlexStep::Server { handle, servers }, cx);
        };
        self.run(None, request, done, cx);
    }

    fn press_user(&mut self, index: usize, window: &mut Window, cx: &mut Context<Self>) {
        let Some(Adding::Plex(PlexStep::User { users, locked, .. }, _)) = &mut self.adding else {
            return;
        };
        let Some(user) = users.get(index).cloned() else {
            return;
        };
        self.error = None;
        if !user.has_pin {
            *locked = None;
            self.choose_user(user.id, None, cx);
            return;
        }
        let pin = cx.new(|cx| TextField::new("", "PIN", Kind::Password, cx).compact());
        cx.subscribe(&pin, |this, _, _: &Submitted, cx| this.send_pin(cx))
            .detach();
        window.focus(&pin.focus_handle(cx), cx);
        *locked = Some((user, pin));
        cx.notify();
    }

    fn send_pin(&mut self, cx: &mut Context<Self>) {
        let Some(Adding::Plex(PlexStep::User { locked, .. }, _)) = &self.adding else {
            return;
        };
        let Some((user, pin)) = locked else {
            return;
        };
        let (user, pin) = (user.id.clone(), pin.read(cx).text().trim().to_owned());
        if !pin.is_empty() {
            self.choose_user(user, Some(pin), cx);
        }
    }

    fn connect_plex(&mut self, server: String, address: String, cx: &mut Context<Self>) {
        let Some(Adding::Plex(PlexStep::Server { handle, .. }, _)) = &self.adding else {
            return;
        };
        let (api, profile, handle) = (self.api.clone(), self.profile.clone(), handle.clone());
        let request = async move { api.connect_plex(&profile, &handle, &server, &address).await };
        self.run(None, request, Self::connected, cx);
    }

    fn row(&self, index: usize, server: &MediaServer, cx: &mut Context<Self>) -> Div {
        let (sync, disconnect) = (server.id.clone(), server.id.clone());
        let error = match &self.error {
            Some((Some(id), error)) if *id == server.id => Some(error.clone()),
            _ => server.last_error.clone().map(Into::into),
        };
        let refresh = match server.sync_progress {
            true => "Sync now",
            false => "Refresh",
        };
        let buttons = div()
            .flex()
            .flex_none()
            .gap(px(8.))
            .child(
                self.button(theme::secondary_button(("sync-server", index), refresh))
                    .on_click(cx.listener(move |this, _, _, cx| this.sync(&sync, cx))),
            )
            .child(
                self.button(theme::ghost_button(
                    ("disconnect-server", index),
                    "Disconnect",
                ))
                .on_click(cx.listener(move |this, _, _, cx| this.disconnect(&disconnect, cx))),
            );
        let sync = ("sync-progress", "Sync progress", "syncProgress");
        let first = ("listed-first", "List before add-ons", "listedFirst");
        let options = div()
            .mt(px(16.))
            .flex()
            .gap(px(32.))
            .child(self.option(index, server, sync, server.sync_progress, cx))
            .child(self.option(index, server, first, server.listed_first, cx));
        let about = div()
            .flex()
            .items_center()
            .gap(px(16.))
            .child(
                labeled(title(server), status(server), 4.)
                    .flex_1()
                    .children(error.map(|error| problem(error).mt(px(4.)))),
            )
            .child(buttons);
        div().p(px(20.)).child(about).child(options)
    }

    /// A switch for one of the server's options, by its name in the API.
    fn option(
        &self,
        index: usize,
        server: &MediaServer,
        (id, label, name): (&'static str, &'static str, &'static str),
        on: bool,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let server = server.id.clone();
        div()
            .id((id, index))
            .flex()
            .items_center()
            .gap(px(12.))
            .text_size(px(12.))
            .text_color(theme::zinc_300())
            .child(theme::switch(on))
            .child(label)
            .map(|option| match self.pending {
                true => option.opacity(0.5),
                false => option.cursor_pointer(),
            })
            .on_press(cx.listener(move |this, _, _, cx| {
                this.configure(&server, json!({ name: !on }), cx);
            }))
    }

    fn button(&self, button: Stateful<Div>) -> Stateful<Div> {
        theme::small(button).when(self.pending, |button| button.opacity(0.5).cursor_default())
    }

    fn adding(&self, cx: &mut Context<Self>) -> Div {
        let heading = match &self.adding {
            Some(adding) => format!("Connect {}", adding.kind().name()),
            None => Setting::ConnectServer.title().into(),
        };
        let about = "Browse and play your own libraries. Progress syncs both ways.";
        let buttons = div().flex().flex_none().gap(px(8.));
        let buttons = if self.adding.is_some() {
            buttons.child(
                theme::small(theme::ghost_button("cancel-server", "Cancel")).on_click(cx.listener(
                    |this, _, _, cx| {
                        this.adding = None;
                        this.error = None;
                        cx.notify();
                    },
                )),
            )
        } else {
            buttons.children(KINDS.into_iter().enumerate().map(|(index, kind)| {
                theme::small(theme::secondary_button(("add-server", index), kind.name()))
                    .on_click(cx.listener(move |this, _, window, cx| this.add(kind, window, cx)))
            }))
        };
        let form = match &self.adding {
            None => None,
            Some(Adding::Password {
                address,
                name,
                password,
                ..
            }) => Some(self.password_form(address, name, password, cx)),
            Some(Adding::Plex(step, _)) => self.plex_step(step, cx),
        };
        let error = match &self.error {
            Some((None, error)) => Some(problem(error.clone()).mt(px(12.))),
            _ => None,
        };
        div()
            .p(px(20.))
            .child(
                div()
                    .flex()
                    .items_center()
                    .gap(px(16.))
                    .child(labeled(heading, about, 4.).flex_1())
                    .child(buttons),
            )
            .children(form.map(|form| form.mt(px(16.))))
            .children(error)
            .child(Setting::ConnectServer.mark())
    }

    fn password_form(
        &self,
        address: &Entity<TextField>,
        name: &Entity<TextField>,
        password: &Entity<TextField>,
        cx: &mut Context<Self>,
    ) -> Div {
        let filled = |field: &Entity<TextField>, cx: &App| !field.read(cx).text().trim().is_empty();
        let ready = !self.pending && filled(address, cx) && filled(name, cx);
        let label = if self.pending {
            "Connecting…"
        } else {
            "Connect"
        };
        let half = |field: &Entity<TextField>| div().flex_1().min_w_0().child(field.clone());
        div()
            .max_w(px(576.))
            .flex()
            .flex_col()
            .gap(px(8.))
            .child(address.clone())
            .child(
                div()
                    .flex()
                    .gap(px(8.))
                    .child(half(name))
                    .child(half(password)),
            )
            .child(
                div()
                    .text_size(px(12.))
                    .line_height(px(20.))
                    .text_color(theme::zinc_400())
                    .child(
                        "Use an address that both the conduit server and your devices can reach.",
                    ),
            )
            .child(
                div().flex().child(
                    theme::button("connect-server", label)
                        .when(!ready, |button| button.opacity(0.5).cursor_default())
                        .on_click(cx.listener(|this, _, _, cx| this.connect(cx))),
                ),
            )
    }

    fn plex_step(&self, step: &PlexStep, cx: &mut Context<Self>) -> Option<Div> {
        Some(match step {
            PlexStep::Loading => return None,
            PlexStep::Code(code) => plex_code(code),
            PlexStep::User { users, locked, .. } => {
                let buttons = users.iter().enumerate().map(|(index, user)| {
                    let label = match user.has_pin {
                        true => format!("{} (PIN)", user.name),
                        false => user.name.clone(),
                    };
                    self.button(theme::secondary_button(("plex-user", index), label))
                        .on_click(cx.listener(move |this, _, window, cx| {
                            this.press_user(index, window, cx);
                        }))
                });
                let buttons: Vec<_> = buttons.collect();
                let pin = locked.as_ref().map(|(user, pin)| {
                    div()
                        .mt(px(12.))
                        .flex()
                        .items_center()
                        .gap(px(8.))
                        .child(said(format!("PIN for {}", user.name)))
                        .child(div().w(px(160.)).child(pin.clone()))
                        .child(
                            theme::button("send-pin", "Continue")
                                .when(self.pending, |button| button.opacity(0.5))
                                .on_click(cx.listener(|this, _, _, cx| this.send_pin(cx))),
                        )
                });
                div()
                    .child(said("Who is this profile for?"))
                    .child(
                        div()
                            .mt(px(12.))
                            .flex()
                            .flex_wrap()
                            .gap(px(8.))
                            .children(buttons),
                    )
                    .children(pin)
            }
            PlexStep::Server { servers, .. } if servers.is_empty() => {
                said("This Plex user has no media servers.")
            }
            PlexStep::Server { servers, .. } => {
                let rows = servers.iter().enumerate();
                let rows: Vec<_> = rows
                    .map(|(index, server)| self.plex_server(index, server, cx))
                    .collect();
                div().flex().flex_col().gap(px(12.)).children(rows)
            }
        })
    }

    /// A server with a button for each way to reach it.
    fn plex_server(&self, row: usize, server: &PlexServer, cx: &mut Context<Self>) -> Div {
        let reachable = server.addresses.iter().filter(|address| address.reachable);
        let reachable: Vec<_> = reachable.collect();
        let single = reachable.len() == 1;
        let buttons = reachable.iter().enumerate().map(|(index, address)| {
            let label = if single { "Connect" } else { place(address) };
            let id = SharedString::from(format!("plex-server-{row}-{index}"));
            let (server, url) = (server.id.clone(), address.url.clone());
            self.button(theme::secondary_button(id, label))
                .on_click(cx.listener(move |this, _, _, cx| {
                    this.connect_plex(server.clone(), url.clone(), cx);
                }))
        });
        let buttons: Vec<_> = buttons.collect();
        let missing = buttons
            .is_empty()
            .then(|| said("The conduit server cannot reach it."));
        div()
            .flex()
            .items_center()
            .gap(px(8.))
            .child(said(server.name.clone()).flex_1().min_w_0().truncate())
            .children(missing)
            .children(buttons)
    }
}

/// Asks until the code is entered.
async fn wait_for_users(
    api: &Api,
    profile: &str,
    handle: &str,
    cx: &AsyncApp,
) -> Result<(String, Vec<PlexUser>)> {
    let end = Instant::now() + CODE_LIFE;
    while Instant::now() < end {
        cx.background_executor().timer(POLL).await;
        if let PlexUsers::Authorized { handle, users } = api.plex_users(profile, handle).await? {
            return Ok((handle, users));
        }
    }
    anyhow::bail!("The code expired. Connect again to get a new one.")
}

/// Tells addresses apart without showing them, since they name the network.
fn place(address: &PlexAddress) -> &'static str {
    match address.place {
        PlexWhere::Remote => "Anywhere",
        PlexWhere::Relay => "Plex Relay, limited quality",
        PlexWhere::Local if address.url.starts_with("https:") => "Home network",
        PlexWhere::Local => "Home network, without HTTPS",
    }
}

fn title(server: &MediaServer) -> String {
    let product = server.kind.name();
    if server.name == product {
        return product.into();
    }
    format!("{product} · {}", server.name)
}

fn status(server: &MediaServer) -> String {
    let name = &server.account_name;
    match &server.last_synced_at {
        Some(at) => format!("{name} · synced {}", page::local_time(at)),
        None if server.syncing() => format!("{name} · syncing"),
        None => name.clone(),
    }
}

fn said(text: impl Into<SharedString>) -> Div {
    div()
        .text_size(px(14.))
        .line_height(px(20.))
        .text_color(theme::zinc_300())
        .child(text.into())
}

fn problem(error: SharedString) -> Div {
    div()
        .text_size(px(12.))
        .line_height(px(20.))
        .text_color(theme::red_300())
        .child(error)
}

fn plex_code(code: &PlexCode) -> Div {
    let url = code.url.clone();
    let shown = url.split_once("://").map_or(url.as_str(), |(_, rest)| rest);
    let link = div()
        .id("plex-link")
        .cursor_pointer()
        .text_color(theme::amber_300())
        .hover(|link| link.underline())
        .child(shown.to_owned())
        .on_click(move |_, _, cx| {
            if is_web_address(&url) {
                cx.open_url(&url);
            }
        });
    let code = div()
        .font_weight(theme::SEMIBOLD)
        .text_color(theme::white())
        .child(code.code.clone());
    said("Enter")
        .flex()
        .gap(px(4.))
        .child(code)
        .child("at")
        .child(link)
}

impl Render for MediaServers {
    fn render(&mut self, _: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let mut rows = Vec::new();
        for (index, server) in self.servers.iter().flatten().enumerate() {
            rows.push(self.row(index, server, cx));
        }
        if self.servers.is_some() {
            rows.push(self.adding(cx));
        } else if let Some((_, error)) = &self.error {
            rows.push(problem(error.clone()).p(px(20.)));
        }
        titled("Media servers", rows)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn server(name: &str, synced: Option<&str>, error: Option<&str>) -> MediaServer {
        serde_json::from_value(json!({
            "id": "one", "kind": "jellyfin", "name": name, "accountName": "sam",
            "listedFirst": false, "syncProgress": true, "lastSyncedAt": synced, "lastError": error,
        }))
        .unwrap()
    }

    #[test]
    fn a_row_names_the_server_and_says_what_is_going_on() {
        assert_eq!(title(&server("Jellyfin", None, None)), "Jellyfin");
        assert_eq!(title(&server("Den", None, None)), "Jellyfin · Den");
        assert_eq!(status(&server("Den", None, None)), "sam · syncing");
        assert_eq!(status(&server("Den", None, Some("Offline"))), "sam");
        let synced = status(&server("Den", Some("2026-12-20T10:00:00.000Z"), None));
        assert!(synced.starts_with("sam · synced Dec "));
    }

    #[test]
    fn the_answers_of_a_plex_sign_in_are_read() {
        let users = |value| serde_json::from_value::<PlexUsers>(value).unwrap();
        assert!(matches!(
            users(json!({ "status": "pending" })),
            PlexUsers::Pending
        ));
        let PlexUsers::Authorized { handle, users } = users(json!({
            "status": "authorized",
            "handle": "next",
            "users": [{ "id": "1", "name": "Sam", "hasPin": true }],
        })) else {
            panic!("expected users");
        };
        assert!(handle == "next" && users[0].has_pin);
        let address = |place, url| {
            let address = json!({ "url": url, "where": place, "reachable": true });
            super::place(&serde_json::from_value(address).unwrap())
        };
        assert_eq!(address("remote", "https://a.example"), "Anywhere");
        assert_eq!(
            address("local", "http://10.0.0.2:32400"),
            "Home network, without HTTPS"
        );
    }
}
