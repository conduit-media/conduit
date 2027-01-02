//! Requests to the Conduit server and to add-ons.
//!
//! `conduit-core` only fetches inside WebAssembly, so this client has its own
//! HTTP layer. Requests run on a small Tokio runtime and can be awaited from
//! GPUI tasks.

use crate::{
    cinemeta,
    collections::Collection,
    library::{self, Key},
    meta::{Meta, normalize_meta},
    party::{Joined, Media, Summary, Ticket},
    pin::Proof,
    queue::QueueItem,
    server,
    skip::{self, Segment},
    socket::{self, Socket},
    store, updates,
};
use anyhow::{Context as _, Result, anyhow, bail};
use conduit_core::{
    AddonManifest, CatalogItem, CatalogResponse, ExtraArg, PlaybackSource, ResourceRequest, Stream,
    home::HomeRowSetting,
    media::{self, Progress},
    parse_manifest_json, playlist,
};
use reqwest::{Client, Method, RequestBuilder, StatusCode};
use serde::{Deserialize, Deserializer, Serialize, de::DeserializeOwned};
use serde_json::{Map, Value, json};
use std::{
    fmt,
    future::Future,
    sync::{Arc, LazyLock},
    time::Duration,
};
use tokio::{runtime::Runtime, sync::Semaphore, task::JoinHandle};
use url::Url;

const SESSION: &str = "session.json";
const REQUEST_TIMEOUT: Duration = Duration::from_secs(20);
/// For requests that make the server read a whole account elsewhere.
const LONG_TIMEOUT: Duration = Duration::from_secs(180);
/// A hosted server may have to start first.
const WAKE_TIMEOUT: Duration = Duration::from_secs(60);

const UNREACHABLE: &str = "Could not reach the server.";

static RUNTIME: LazyLock<Runtime> = LazyLock::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .thread_name("network")
        .enable_all()
        .build()
        .expect("network runtime")
});

pub static HTTP: LazyLock<Client> = LazyLock::new(|| {
    Client::builder()
        .timeout(REQUEST_TIMEOUT)
        .build()
        .expect("HTTP client")
});

/// Keeps fast scrolling from opening hundreds of image requests at once.
static IMAGE_REQUESTS: Semaphore = Semaphore::const_new(16);

pub async fn on_runtime<T: Send + 'static>(
    request: impl Future<Output = Result<T>> + Send + 'static,
) -> Result<T> {
    spawn(request).await?
}

/// For requests that can be aborted.
pub fn spawn<T: Send + 'static>(
    request: impl Future<Output = Result<T>> + Send + 'static,
) -> JoinHandle<Result<T>> {
    RUNTIME.spawn(request)
}

/// Where the user is signed in. Kept in this app's own config directory.
#[derive(Clone, Serialize, Deserialize)]
pub struct Session {
    pub server: String,
    token: String,
}

impl Session {
    pub fn new(server: String, token: String) -> Self {
        Self { server, token }
    }

    pub fn load() -> Option<Self> {
        store::read(SESSION)
    }

    pub fn save(&self) -> Result<()> {
        store::write(SESSION, self)
    }

    pub fn forget() {
        store::remove(SESSION);
    }
}

/// How a server lets people in.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AuthConfig {
    /// Nobody has an account yet.
    pub needs_owner: bool,
    pub local_registration: bool,
    /// How the first account is made: `setup-token`, `first-user` or `manual`.
    pub bootstrap_mode: String,
    pub oidc: Provider,
}

/// A service to sign in with through the browser.
#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Provider {
    pub enabled: bool,
    /// `google` or `oidc`.
    pub provider: String,
    pub display_name: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Profile {
    pub id: String,
    /// Filled in from the household around it.
    #[serde(skip)]
    pub household: String,
    pub name: String,
    #[serde(default)]
    pub is_kids: bool,
    /// Whose add-ons it uses. The outer one is empty on servers that only know
    /// `uses_primary_addons`.
    #[serde(default, deserialize_with = "present")]
    pub addon_source_profile_id: Option<Option<String>>,
    #[serde(default)]
    pub uses_primary_addons: bool,
    pub avatar_color: Option<String>,
    pub avatar_url: Option<String>,
    #[serde(default)]
    pub home_rows: Vec<HomeRowSetting>,
    pub live_tv: Option<bool>,
    #[serde(default)]
    pub live_favorites: Vec<LiveFavorite>,
    /// `None` on servers without collections.
    pub collections: Option<Vec<Collection>>,
    /// The oldest age it may see titles for. The outer one is empty when the server cannot limit
    /// profiles, because it is too old or has no TMDB.
    #[serde(default, deserialize_with = "present")]
    pub rating_limit: Option<Option<u8>>,
    #[serde(default)]
    pub has_pin: bool,
    /// Set when opening the profile takes a PIN.
    pub lock: Option<String>,
    /// Whether the household has a parental PIN. Filled in from there, and `None` on servers
    /// without PINs.
    #[serde(skip)]
    pub parental_pin: Option<bool>,
}

/// A channel or event to find again under Favorites. It never holds a stream or artwork URL.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LiveFavorite {
    pub addon_id: String,
    #[serde(rename = "type")]
    pub media_type: String,
    pub id: String,
    pub name: String,
}

impl LiveFavorite {
    /// Whether both are the same channel, whatever its name is now.
    pub fn is(&self, other: &Self) -> bool {
        let key = |pin: &Self| (pin.addon_id.clone(), pin.media_type.clone(), pin.id.clone());
        key(self) == key(other)
    }
}

/// Tells `null` from a missing value.
fn present<'de, D: Deserializer<'de>, T: Deserialize<'de>>(
    value: D,
) -> Result<Option<Option<T>>, D::Error> {
    Option::deserialize(value).map(Some)
}

/// Who is signed in, and every profile they can open.
pub struct Accounts {
    pub email: String,
    pub profiles: Vec<Profile>,
    /// Whether the server can look things up on TMDB. Everything about TMDB stays hidden when not.
    pub tmdb: bool,
    /// Whether collections can have lists from TMDB.
    pub tmdb_lists: bool,
}

impl Accounts {
    /// The profiles that can share add-ons with each other.
    pub fn household(&self, id: &str) -> Vec<Profile> {
        let profiles = self.profiles.iter();
        let profiles = profiles.filter(|profile| profile.household == id);
        profiles.cloned().collect()
    }
}

/// A franchise, person, or network on TMDB.
#[derive(Debug, Clone, Deserialize)]
pub struct TmdbList {
    pub id: String,
    pub name: String,
    /// Tells lists with the same name apart.
    pub detail: Option<String>,
    pub image: Option<String>,
}

/// How the account can be signed in to.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SignInMethods {
    pub password_enabled: bool,
    pub linked_providers: Vec<String>,
}

/// A service that tracks what a profile watches.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Integration {
    pub id: String,
    pub name: String,
    pub auth: IntegrationAuth,
    /// Whether the server is set up for it.
    pub available: bool,
    pub connection: Option<Connection>,
}

#[derive(Debug, Clone, Copy, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum IntegrationAuth {
    Device,
    ApiKey,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Connection {
    pub account_name: String,
    pub last_synced_at: Option<String>,
    pub last_error: Option<String>,
}

impl Integration {
    pub fn synced_at(&self) -> Option<&str> {
        self.connection.as_ref()?.last_synced_at.as_deref()
    }

    /// Whether the first sync is still running.
    pub fn syncing(&self) -> bool {
        let connection = self.connection.as_ref();
        connection.is_some_and(|c| c.last_synced_at.is_none() && c.last_error.is_none())
    }
}

/// A code to enter on a service's page.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceSignIn {
    pub user_code: String,
    pub verification_url: String,
    /// Seconds.
    pub interval: u64,
    /// Seconds.
    pub expires_in: u64,
    /// Names this sign-in to the server.
    pub handle: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SignInStatus {
    Pending,
    SlowDown,
    Expired,
    Denied,
    Authorized,
}

#[derive(Deserialize)]
struct IntegrationList {
    integrations: Vec<Integration>,
}

/// The user's own rating of a title, the same on every connected service.
#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
pub struct SavedRating {
    /// From 1 to 10. MDBList can have half points.
    pub rating: Option<f64>,
    /// The names of the connected services.
    pub services: Vec<String>,
    /// What a service did not load or save.
    pub error: Option<String>,
}

/// A Jellyfin, Plex, Emby or Silo account of a profile.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaServer {
    pub id: String,
    pub kind: MediaServerKind,
    pub name: String,
    pub account_name: String,
    pub listed_first: bool,
    pub sync_progress: bool,
    pub last_synced_at: Option<String>,
    pub last_error: Option<String>,
}

impl MediaServer {
    /// Whether the first sync is still running.
    pub fn syncing(&self) -> bool {
        self.sync_progress && self.last_synced_at.is_none() && self.last_error.is_none()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum MediaServerKind {
    Jellyfin,
    Plex,
    Emby,
    Silo,
}

impl MediaServerKind {
    pub fn name(self) -> &'static str {
        match self {
            Self::Jellyfin => "Jellyfin",
            Self::Plex => "Plex",
            Self::Emby => "Emby",
            Self::Silo => "Silo",
        }
    }
}

#[derive(Deserialize)]
struct MediaServerList {
    servers: Vec<MediaServer>,
}

/// A code to enter on Plex's page.
#[derive(Deserialize)]
pub struct PlexCode {
    pub code: String,
    pub url: String,
    pub handle: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", tag = "status")]
pub enum PlexUsers {
    Pending,
    Authorized {
        handle: String,
        users: Vec<PlexUser>,
    },
}

/// Someone in a Plex Home.
#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlexUser {
    pub id: String,
    pub name: String,
    pub has_pin: bool,
}

#[derive(Deserialize)]
pub struct PlexServer {
    pub id: String,
    pub name: String,
    pub addresses: Vec<PlexAddress>,
}

#[derive(Deserialize)]
pub struct PlexAddress {
    pub url: String,
    #[serde(rename = "where")]
    pub place: PlexWhere,
    /// Whether the conduit server can reach it.
    pub reachable: bool,
}

#[derive(Clone, Copy, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum PlexWhere {
    Local,
    Remote,
    Relay,
}

/// What an exported profile holds.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportPreview {
    pub profile: ImportName,
    pub counts: ImportCounts,
    /// The add-ons whose address is in the file.
    pub importable_addons: u64,
    pub warnings: Vec<String>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct ImportName {
    pub name: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct ImportCounts {
    pub library: u64,
    pub progress: u64,
    pub addons: u64,
    /// Missing when the file or the server does not know collections.
    #[serde(default)]
    pub collections: Option<u64>,
}

/// A Stremio or Nuvio account that the server signed in to.
#[derive(Debug, Clone, Deserialize)]
pub struct MigrationAccount {
    /// Goes back to the server as it is.
    pub session: Value,
    pub email: Option<String>,
    pub profiles: Vec<MigrationProfile>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct MigrationProfile {
    pub id: String,
    pub name: String,
}

/// What such an account holds, ready to be imported.
#[derive(Debug, Clone, Deserialize)]
pub struct MigrationSnapshot {
    pub data: Value,
    pub counts: Value,
    pub warnings: Vec<String>,
}

/// The age rating of a title.
#[derive(Debug, Clone, Deserialize)]
pub struct Certification {
    #[serde(rename = "type")]
    pub media_type: String,
    pub id: String,
    /// Such as "PG-13". `None` when TMDB has none.
    pub rating: Option<String>,
}

/// What a profile is created with.
#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileValues {
    pub name: String,
    pub is_kids: bool,
    /// The outer one is empty when there is nothing to change.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub rating_limit: Option<Option<u8>>,
    /// The parental PIN, once there is one.
    pub current_pin: Option<String>,
    pub avatar_color: Option<String>,
    pub avatar_url: Option<String>,
    /// From `addon_source::new_profile_fields`.
    #[serde(flatten)]
    pub addons: Map<String, Value>,
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Addon {
    pub id: String,
    pub manifest_id: String,
    pub manifest_url: String,
    pub manifest: AddonManifest,
    pub enabled: bool,
    /// Set for a media server, which is connected in Settings instead.
    #[serde(default)]
    pub media_server: Option<MediaServerKind>,
}

/// A progress row. The core type holds the fields its decisions need.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WatchProgress {
    #[serde(flatten)]
    pub core: Progress,
    pub name: String,
    pub poster: Option<String>,
    pub video_title: Option<String>,
    pub playback_source: Option<PlaybackSource>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProgressPage {
    items: Vec<WatchProgress>,
    #[serde(default)]
    next_offset: Option<u32>,
}

impl WatchProgress {
    pub fn watching(&self) -> Watching {
        Watching {
            canonical_title_id: self.core.canonical_title_id.clone(),
            media_type: self.core.media_type.clone(),
            media_id: self.core.media_id.clone(),
            video_id: self.core.video_id.clone(),
            name: self.name.clone(),
            poster: self.poster.clone(),
            video_title: self.video_title.clone(),
            season: self.core.season,
            episode: self.core.episode,
            source: self.playback_source.clone(),
        }
    }
}

/// A title in the library. The core type holds the fields sorting needs.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LibraryItem {
    #[serde(flatten)]
    pub core: media::LibraryItem,
    #[serde(default)]
    pub release_info: Option<String>,
    pub poster: Option<String>,
    pub background: Option<String>,
    pub description: Option<String>,
    /// Only what the history cannot tell. See `library::Status`.
    pub status: Option<String>,
}

impl LibraryItem {
    /// An item the server has not confirmed yet.
    pub fn new(item: &CatalogItem) -> Self {
        Self {
            core: media::LibraryItem {
                id: item.id.clone(),
                media_type: item.media_type.clone(),
                name: item.name.clone(),
                created_at: None,
                updated_at: String::new(),
            },
            release_info: item.release_info.clone(),
            poster: item.poster.clone(),
            background: item.background.clone(),
            description: item.description.clone(),
            status: None,
        }
    }

    pub fn key(&self) -> library::Key {
        (self.core.media_type.clone(), self.core.id.clone())
    }

    pub fn catalog_item(&self) -> CatalogItem {
        CatalogItem {
            id: self.core.id.clone(),
            media_type: self.core.media_type.clone(),
            name: self.core.name.clone(),
            poster: self.poster.clone(),
            background: self.background.clone(),
            description: self.description.clone(),
            ..Default::default()
        }
    }
}

/// A position to save. The server keeps the one with the highest sequence of a
/// session.
pub struct Checkpoint {
    pub position_ms: i64,
    pub duration_ms: i64,
    pub watched: bool,
    pub session: Arc<str>,
    pub sequence: u32,
}

/// What is being watched, as progress rows record it.
#[derive(Debug, Clone)]
pub struct Watching {
    /// How the server knows the title across add-ons, once it does.
    pub canonical_title_id: Option<String>,
    pub media_type: String,
    pub media_id: String,
    pub video_id: String,
    pub name: String,
    pub poster: Option<String>,
    pub video_title: Option<String>,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub source: Option<PlaybackSource>,
}

impl Watching {
    fn identity(&self) -> Value {
        json!({
            "canonicalTitleId": self.canonical_title_id,
            "mediaType": self.media_type,
            "mediaId": self.media_id,
            "videoId": self.video_id,
            "season": self.season,
            "episode": self.episode,
        })
    }
}

#[derive(Debug, Clone, Deserialize)]
pub struct Subtitle {
    pub url: String,
    #[serde(default)]
    pub lang: String,
    /// What sets it apart from others in its language.
    #[serde(default)]
    pub label: Option<String>,
    /// The place of the add-on that found it. 0 is for the source itself.
    #[serde(skip)]
    pub provider: usize,
    /// Made of images. The address is a playlist of the video with them in the picture.
    #[serde(skip)]
    pub image: bool,
}

/// The ones that a source brings itself.
pub fn source_subtitles(stream: &Stream) -> Vec<Subtitle> {
    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct BurnIn {
        burn_in: String,
        #[serde(default)]
        lang: String,
        label: Option<String>,
    }
    let list = json!({ "subtitles": stream.subtitles });
    let images = entries(list.clone(), "subtitles").into_iter();
    let images = images.map(|image: BurnIn| Subtitle {
        url: image.burn_in,
        lang: image.lang,
        label: image.label,
        provider: 0,
        image: true,
    });
    entries(list, "subtitles")
        .into_iter()
        .chain(images)
        .collect()
}

/// Asks for a converted video with subtitles in it, which a media server can refuse.
pub async fn check_burn_in(playlist: String) -> Result<()> {
    on_runtime(async move {
        let response = HTTP.get(playlist).send().await;
        // Its own error would name the address, which plays the video.
        let response = response.map_err(|_| anyhow!("The media server could not be reached."))?;
        check(response).await.map(drop)
    })
    .await
}

#[derive(Clone)]
pub struct Api {
    session: Arc<Session>,
}

/// Makes sure that this is a server, and returns its address without extras.
pub async fn check_server(server: String) -> Result<String> {
    on_runtime(async move {
        let server = normalize_server_url(&server)?;
        let request = HTTP.get(format!("{server}/health"));
        let response = request
            .timeout(Duration::from_secs(8))
            .send()
            .await
            .context("Could not reach that server. Check the address and HTTPS.")?;
        let health: Value = check(response).await?.json().await.unwrap_or_default();
        if health["status"] != "ok" {
            bail!("This does not appear to be a conduit server.");
        }
        Ok(server)
    })
    .await
}

pub async fn auth_config(server: String) -> Result<AuthConfig> {
    on_runtime(async move {
        let response = HTTP
            .get(format!("{server}/v1/auth/config"))
            .timeout(WAKE_TIMEOUT)
            .send()
            .await
            .context(UNREACHABLE)?;
        let config = check(response).await?.json().await;
        config.context("This does not appear to be a conduit server.")
    })
    .await
}

pub async fn sign_in(server: String, email: String, password: String) -> Result<Session> {
    let request = HTTP.post(format!("{server}/api/auth/sign-in/email"));
    let body = json!({ "email": email, "password": password });
    open_session(server, request.json(&body)).await
}

/// Creates an account. The first one of a server may need its setup token.
pub async fn register(
    server: String,
    email: String,
    password: String,
    setup_token: Option<String>,
) -> Result<Session> {
    let mut request = HTTP.post(format!("{server}/api/auth/sign-up/email"));
    if let Some(token) = setup_token {
        request = request.header("x-conduit-bootstrap-token", token);
    }
    // People only name their profiles, but Better Auth wants a name.
    let body = json!({ "email": email, "password": password, "name": "conduit account" });
    open_session(server, request.json(&body)).await
}

async fn open_session(server: String, request: RequestBuilder) -> Result<Session> {
    on_runtime(async move {
        let response = request.send().await.context(UNREACHABLE)?;
        let token = response
            .headers()
            .get("set-auth-token")
            .and_then(|token| token.to_str().ok())
            .map(str::to_owned);
        check(response).await?;
        Ok(Session::new(
            server,
            token.context("The server sent no session.")?,
        ))
    })
    .await
}

/// Sets a new password with one of the account's recovery codes.
pub async fn recover(server: String, email: String, code: String, password: String) -> Result<()> {
    on_runtime(async move {
        let response = HTTP
            .post(format!("{server}/v1/auth/recover"))
            .json(&json!({ "email": email, "code": code, "password": password }))
            .send()
            .await
            .context(UNREACHABLE)?;
        check(response).await.map(drop)
    })
    .await
}

impl Api {
    pub fn new(session: Session) -> Self {
        Self {
            session: Arc::new(session),
        }
    }

    pub fn server(&self) -> &str {
        &self.session.server
    }

    /// The server's address without the parts that are always the same.
    pub fn server_name(&self) -> &str {
        server::display_name(&self.session.server)
    }

    pub async fn sign_out(self) -> Result<()> {
        on_runtime(async move {
            check(
                self.request(Method::POST, "/api/auth/sign-out")
                    .json(&json!({}))
                    .send()
                    .await?,
            )
            .await
            .map(drop)
        })
        .await
    }

    pub async fn accounts(&self) -> Result<Accounts> {
        #[derive(Deserialize)]
        struct User {
            email: String,
        }
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct Household {
            id: String,
            has_parental_pin: Option<bool>,
            profiles: Vec<Profile>,
        }
        #[derive(Deserialize)]
        struct Bootstrap {
            user: User,
            households: Vec<Household>,
            #[serde(default, rename = "tmdbEnabled")]
            tmdb: bool,
            #[serde(default, rename = "tmdbListsEnabled")]
            tmdb_lists: bool,
        }
        let bootstrap: Bootstrap = self.get("/v1/bootstrap".into()).await?;
        let profiles = bootstrap.households.into_iter().flat_map(|household| {
            let (id, parental_pin) = (household.id, household.has_parental_pin);
            household.profiles.into_iter().map(move |profile| Profile {
                household: id.clone(),
                parental_pin,
                rating_limit: profile.rating_limit.filter(|_| bootstrap.tmdb),
                ..profile
            })
        });
        Ok(Accounts {
            email: bootstrap.user.email,
            tmdb: bootstrap.tmdb,
            tmdb_lists: bootstrap.tmdb_lists,
            profiles: profiles.collect(),
        })
    }

    /// The age ratings of titles. Leaves out those that the server could not check.
    pub async fn certifications(&self, titles: &[Key]) -> Result<Vec<Certification>> {
        #[derive(Deserialize)]
        struct Answer {
            certifications: Vec<Certification>,
        }
        let items = titles.iter();
        let items = items.map(|(media_type, id)| json!({ "type": media_type, "id": id }));
        let items: Vec<_> = items.collect();
        let request = self.request(Method::POST, "/v1/metadata/certifications");
        let answer: Answer = self
            .receive(request.json(&json!({ "items": items })))
            .await?;
        Ok(answer.certifications)
    }

    /// The server's version. Only its owner may ask in a way that says so.
    pub async fn server_status(&self) -> Result<updates::ServerStatus> {
        match self.get("/v1/admin/updates".into()).await {
            Ok(status) => Ok(status),
            Err(_) => self.get("/v1/system/info".into()).await,
        }
    }

    /// Has the server look for a new release.
    pub async fn check_for_server_update(&self) -> Result<updates::ServerStatus> {
        self.receive(self.request(Method::POST, "/v1/admin/updates/check"))
            .await
    }

    /// Creates the household of a new account, with one profile.
    pub async fn create_household(&self, name: &str, profile: &str) -> Result<()> {
        let request = self.request(Method::POST, "/v1/households");
        self.send(request.json(&json!({ "name": name, "profileName": profile })))
            .await
    }

    /// Adds a profile and returns its ID.
    pub async fn create_profile(&self, household: &str, values: &ProfileValues) -> Result<String> {
        #[derive(Deserialize)]
        struct Created {
            profile: Profile,
        }
        let path = format!("/v1/households/{household}/profiles");
        let body = without_nulls(serde_json::to_value(values)?);
        let request = self.request(Method::POST, &path).json(&body);
        Ok(self.receive::<Created>(request).await?.profile.id)
    }

    /// Changes a profile's own values or its `homeRows`.
    pub async fn update_profile(&self, profile: &str, values: Value) -> Result<()> {
        let path = format!("/v1/profiles/{profile}");
        self.send(self.request(Method::PATCH, &path).json(&values))
            .await
    }

    /// Adds a collection, or replaces the one with its id. Returns all of them.
    pub async fn save_collection(
        &self,
        profile: &str,
        collection: &Collection,
    ) -> Result<Vec<Collection>> {
        let request = self
            .request(Method::PUT, &collection_path(profile, &collection.id))
            .json(&json!({ "name": collection.name, "sources": collection.sources }));
        self.change_collections(request).await
    }

    /// Finds lists on TMDB by name. `kind` is one of `collections::TMDB_LISTS`.
    pub async fn find_tmdb_lists(&self, kind: &str, query: &str) -> Result<Vec<TmdbList>> {
        #[derive(Deserialize)]
        struct Answer {
            lists: Vec<TmdbList>,
        }
        let asked = [("type", kind), ("query", query)];
        let url = Url::parse_with_params("http://server", asked)?;
        let path = format!("/v1/metadata/lists?{}", url.query().unwrap_or_default());
        Ok(self.get::<Answer>(path).await?.lists)
    }

    /// The titles of a list on TMDB after the first `skip`.
    pub async fn tmdb_titles(&self, kind: &str, id: &str, skip: usize) -> Result<Vec<CatalogItem>> {
        let (kind, id) = (path_segment(kind), path_segment(id));
        let path = format!("/v1/metadata/lists/{kind}/{id}?skip={skip}");
        Ok(self.get::<CatalogResponse>(path).await?.metas)
    }

    /// Returns the ones that are left.
    pub async fn delete_collection(&self, profile: &str, id: &str) -> Result<Vec<Collection>> {
        let request = self.request(Method::DELETE, &collection_path(profile, id));
        self.change_collections(request).await
    }

    async fn change_collections(&self, request: RequestBuilder) -> Result<Vec<Collection>> {
        #[derive(Deserialize)]
        struct Changed {
            profile: Profile,
        }
        let changed: Changed = self.receive(request).await?;
        Ok(changed.profile.collections.unwrap_or_default())
    }

    pub async fn unlock_profile(&self, profile: &str, proof: &Proof) -> Result<()> {
        let mut body = json!({});
        proof.add_to(&mut body);
        let path = format!("/v1/profiles/{profile}/unlock");
        self.send(self.request(Method::POST, &path).json(&body))
            .await
    }

    /// Sets the PIN at `path`, or with `None` removes it.
    pub async fn save_pin(&self, path: String, pin: Option<String>, proof: &Proof) -> Result<()> {
        let mut body = json!({ "pin": pin });
        proof.add_to(&mut body);
        self.send(self.request(Method::PUT, &path).json(&body))
            .await
    }

    pub async fn sign_in_methods(&self) -> Result<SignInMethods> {
        self.get("/v1/auth/methods".into()).await
    }

    /// Sets a password, or with `None` turns signing in with one off.
    pub async fn set_password(&self, password: Option<String>) -> Result<()> {
        let body = without_nulls(json!({
            "enabled": password.is_some(),
            "password": password,
        }));
        self.send(
            self.request(Method::PUT, "/v1/auth/password-mode")
                .json(&body),
        )
        .await
    }

    pub async fn integrations(&self, profile: &str) -> Result<Vec<Integration>> {
        let path = format!("/v1/profiles/{profile}/integrations");
        Ok(self.get::<IntegrationList>(path).await?.integrations)
    }

    pub async fn start_device_sign_in(
        &self,
        profile: &str,
        provider: &str,
    ) -> Result<DeviceSignIn> {
        let path = format!("/v1/profiles/{profile}/integrations/{provider}/device");
        self.receive(self.request(Method::POST, &path)).await
    }

    pub async fn poll_device_sign_in(
        &self,
        profile: &str,
        provider: &str,
        handle: &str,
    ) -> Result<SignInStatus> {
        #[derive(Deserialize)]
        struct Answer {
            status: SignInStatus,
        }
        let path = format!("/v1/profiles/{profile}/integrations/{provider}/device/poll");
        let request = self
            .request(Method::POST, &path)
            .json(&json!({ "handle": handle }));
        Ok(self.receive::<Answer>(request).await?.status)
    }

    pub async fn connect_api_key(&self, profile: &str, provider: &str, key: &str) -> Result<()> {
        let path = format!("/v1/profiles/{profile}/integrations/{provider}");
        let request = self
            .request(Method::PUT, &path)
            .json(&json!({ "apiKey": key }));
        self.send(request).await
    }

    /// Syncs now and returns how every service is doing.
    pub async fn sync_integration(
        &self,
        profile: &str,
        provider: &str,
    ) -> Result<Vec<Integration>> {
        let path = format!("/v1/profiles/{profile}/integrations/{provider}/sync");
        let request = self.request(Method::POST, &path).timeout(LONG_TIMEOUT);
        Ok(self.receive::<IntegrationList>(request).await?.integrations)
    }

    pub async fn disconnect_integration(&self, profile: &str, provider: &str) -> Result<()> {
        let path = format!("/v1/profiles/{profile}/integrations/{provider}");
        self.send(self.request(Method::DELETE, &path)).await
    }

    /// The user's own rating of a title.
    pub async fn rating(
        &self,
        profile: &str,
        media_type: &str,
        media_id: &str,
    ) -> Result<SavedRating> {
        let path = format!(
            "/v1/profiles/{profile}/integrations/rating?mediaType={media_type}&mediaId={media_id}"
        );
        self.receive(self.request(Method::GET, &path)).await
    }

    /// Rates a title on every connected service, or with `None` removes the
    /// rating. The answer's `error` names the services that did not save it.
    pub async fn rate(
        &self,
        profile: &str,
        media_type: &str,
        media_id: &str,
        rating: Option<u8>,
    ) -> Result<SavedRating> {
        let path = format!("/v1/profiles/{profile}/integrations/rating");
        let request = self
            .request(Method::PUT, &path)
            // The server waits for the services.
            .timeout(WAKE_TIMEOUT)
            .json(&json!({ "mediaType": media_type, "mediaId": media_id, "rating": rating }));
        self.receive(request).await
    }

    pub async fn media_servers(&self, profile: &str) -> Result<Vec<MediaServer>> {
        let path = format!("/v1/profiles/{profile}/media-servers");
        Ok(self.get::<MediaServerList>(path).await?.servers)
    }

    pub async fn connect_media_server(
        &self,
        profile: &str,
        kind: MediaServerKind,
        address: &str,
        name: &str,
        password: &str,
    ) -> Result<Vec<MediaServer>> {
        let body =
            json!({ "kind": kind, "address": address, "username": name, "password": password });
        let list: MediaServerList = self.media_server_post(profile, "", &body).await?;
        Ok(list.servers)
    }

    pub async fn sync_media_server(&self, profile: &str, id: &str) -> Result<Vec<MediaServer>> {
        let path = format!("/{id}/sync");
        let list: MediaServerList = self.media_server_post(profile, &path, &json!({})).await?;
        Ok(list.servers)
    }

    /// Changes `listedFirst` or `syncProgress`.
    pub async fn configure_media_server(
        &self,
        profile: &str,
        id: &str,
        options: &Value,
    ) -> Result<Vec<MediaServer>> {
        let path = format!("/v1/profiles/{profile}/media-servers/{id}");
        let request = self.request(Method::PATCH, &path).json(options);
        Ok(self.receive::<MediaServerList>(request).await?.servers)
    }

    pub async fn disconnect_media_server(&self, profile: &str, id: &str) -> Result<()> {
        let path = format!("/v1/profiles/{profile}/media-servers/{id}");
        self.send(self.request(Method::DELETE, &path)).await
    }

    pub async fn start_plex_sign_in(&self, profile: &str) -> Result<PlexCode> {
        self.media_server_post(profile, "/plex/code", &json!({}))
            .await
    }

    pub async fn plex_users(&self, profile: &str, handle: &str) -> Result<PlexUsers> {
        self.media_server_post(profile, "/plex/users", &json!({ "handle": handle }))
            .await
    }

    /// The servers of someone in the Plex Home, and the handle for connecting.
    pub async fn plex_servers(
        &self,
        profile: &str,
        handle: &str,
        user: &str,
        pin: Option<&str>,
    ) -> Result<(String, Vec<PlexServer>)> {
        #[derive(Deserialize)]
        struct Answer {
            handle: String,
            servers: Vec<PlexServer>,
        }
        let mut body = json!({ "handle": handle, "userId": user });
        if let Some(pin) = pin {
            body["pin"] = pin.into();
        }
        let answer: Answer = self
            .media_server_post(profile, "/plex/servers", &body)
            .await?;
        Ok((answer.handle, answer.servers))
    }

    pub async fn connect_plex(
        &self,
        profile: &str,
        handle: &str,
        server: &str,
        address: &str,
    ) -> Result<Vec<MediaServer>> {
        let body = json!({ "handle": handle, "serverId": server, "address": address });
        let list: MediaServerList = self.media_server_post(profile, "/plex", &body).await?;
        Ok(list.servers)
    }

    async fn media_server_post<T: DeserializeOwned + Send + 'static>(
        &self,
        profile: &str,
        path: &str,
        body: &Value,
    ) -> Result<T> {
        let path = format!("/v1/profiles/{profile}/media-servers{path}");
        let request = self.request(Method::POST, &path).timeout(LONG_TIMEOUT);
        self.receive(request.json(body)).await
    }

    /// The whole profile, in the web app's format for exports.
    pub async fn export(&self, profile: &str, include_secrets: bool) -> Result<Value> {
        let path = format!("/v1/profiles/{profile}/export?includeSecrets={include_secrets}");
        self.receive(self.request(Method::GET, &path).timeout(LONG_TIMEOUT))
            .await
    }

    pub async fn preview_import(&self, profile: &str, data: &Value) -> Result<ImportPreview> {
        let path = format!("/v1/profiles/{profile}/import/preview");
        self.receive(self.long_post(&path, data)).await
    }

    /// Returns how many things were added. `mode` is `merge`, `replace` or
    /// `additive`, which overwrites nothing.
    pub async fn import(&self, profile: &str, mode: &str, data: &Value) -> Result<Value> {
        let path = format!("/v1/profiles/{profile}/import");
        let request = self.long_post(&path, &json!({ "mode": mode, "data": data }));
        Ok(self.receive::<Value>(request).await?["added"].take())
    }

    pub async fn connect_migration(&self, login: &Value) -> Result<MigrationAccount> {
        self.receive(self.long_post("/v1/migrations/connect", login))
            .await
    }

    pub async fn read_migration(&self, wanted: &Value) -> Result<MigrationSnapshot> {
        self.receive(self.long_post("/v1/migrations/read", wanted))
            .await
    }

    fn long_post(&self, path: &str, body: &Value) -> RequestBuilder {
        let request = self.request(Method::POST, path).timeout(LONG_TIMEOUT);
        request.json(body)
    }

    /// Replaces the account's recovery codes.
    pub async fn new_recovery_codes(&self) -> Result<Vec<String>> {
        #[derive(Deserialize)]
        struct Codes {
            codes: Vec<String>,
        }
        let request = self.request(Method::POST, "/v1/auth/recovery-codes");
        Ok(self.receive::<Codes>(request).await?.codes)
    }

    /// All of a profile's add-ons, also those that are turned off.
    pub async fn addons(&self, profile: &str) -> Result<Vec<Addon>> {
        #[derive(Deserialize)]
        struct Addons {
            addons: Vec<Addon>,
        }
        let addons: Addons = self.get(format!("/v1/profiles/{profile}/addons")).await?;
        Ok(addons.addons)
    }

    /// Gives a profile the add-ons that another one uses. `mode` is `merge` or `replace`.
    pub async fn copy_addons(&self, profile: &str, source: &str, mode: &str) -> Result<()> {
        let path = format!("/v1/profiles/{profile}/addons/copy");
        let body = json!({ "sourceProfileId": source, "mode": mode });
        self.send(self.request(Method::POST, &path).json(&body))
            .await
    }

    /// Reads the add-on's manifest and installs it for a profile.
    pub async fn install_addon(&self, profile: &str, url: String) -> Result<()> {
        if Url::parse(&url).is_err() {
            bail!("Enter a complete URL, such as https://addon.example/manifest.json.");
        }
        let (request, address) = (HTTP.get(&url), url.clone());
        let manifest = on_runtime(async move {
            let response = request.send().await.context("Could not reach the add-on")?;
            if !response.status().is_success() {
                bail!(
                    "The add-on responded with status {}.",
                    response.status().as_u16()
                );
            }
            let text = response.text().await?;
            if playlist::is_playlist(&text) {
                return Ok(playlist::load(&address, &text)?);
            }
            Ok(serde_json::to_value(parse_manifest_json(&text)?)?)
        })
        .await?;
        let manifest = without_nulls(manifest);
        let path = format!("/v1/profiles/{profile}/addons");
        let request = self.request(Method::POST, &path);
        self.send(request.json(&json!({ "manifestUrl": url, "manifest": manifest })))
            .await
    }

    /// Changes `enabled` or `position`.
    pub async fn update_addon(&self, profile: &str, addon: &str, values: Value) -> Result<()> {
        let path = format!("/v1/profiles/{profile}/addons/{addon}");
        self.send(self.request(Method::PATCH, &path).json(&values))
            .await
    }

    pub async fn uninstall_addon(&self, profile: &str, addon: &str) -> Result<()> {
        let path = format!("/v1/profiles/{profile}/addons/{addon}");
        self.send(self.request(Method::DELETE, &path)).await
    }

    /// Everything that Continue Watching picks from.
    pub async fn unfinished(&self, profile: &str) -> Result<Vec<WatchProgress>> {
        let (mut items, mut offset) = (Vec::new(), 0);
        loop {
            let page = self.progress_page(profile, "continue", offset).await?;
            items.extend(page.items);
            match page.next_offset {
                Some(next) if next > offset => offset = next,
                _ => return Ok(items),
            }
        }
    }

    /// The latest progress of every kind.
    pub async fn progress(&self, profile: &str) -> Result<Vec<WatchProgress>> {
        Ok(self.progress_page(profile, "status", 0).await?.items)
    }

    async fn progress_page(&self, profile: &str, view: &str, offset: u32) -> Result<ProgressPage> {
        let path =
            format!("/v1/profiles/{profile}/progress?view={view}&limit=1000&offset={offset}");
        self.get(path).await
    }

    pub async fn save_progress(
        &self,
        profile: &str,
        watching: Watching,
        checkpoint: Checkpoint,
    ) -> Result<()> {
        self.send_progress(profile, watching, checkpoint, false)
            .await
    }

    /// Like `save_progress`, but takes the saved source away.
    pub async fn forget_source(
        &self,
        profile: &str,
        watching: Watching,
        checkpoint: Checkpoint,
    ) -> Result<()> {
        self.send_progress(profile, watching, checkpoint, true)
            .await
    }

    async fn send_progress(
        &self,
        profile: &str,
        watching: Watching,
        checkpoint: Checkpoint,
        forget_source: bool,
    ) -> Result<()> {
        let mut operation = without_nulls(json!({
            "type": "upsert",
            "identity": watching.identity(),
            "name": watching.name,
            "poster": watching.poster,
            "videoTitle": watching.video_title,
            "positionMs": checkpoint.position_ms,
            "durationMs": checkpoint.duration_ms,
            "watched": checkpoint.watched,
            "playbackSource": watching.source,
            "checkpointSessionId": &*checkpoint.session,
            "checkpointSequence": checkpoint.sequence,
        }));
        if forget_source {
            // Leaving it out would keep the old one.
            operation["playbackSource"] = Value::Null;
        }
        self.change_progress(profile, operation).await
    }

    /// Takes a title out of Continue Watching. Its progress stays, and playing
    /// it brings it back.
    pub async fn dismiss(&self, profile: &str, watching: &Watching) -> Result<()> {
        let operation = json!({ "type": "dismissTitle", "identity": watching.identity() });
        self.change_progress(profile, without_nulls(operation))
            .await
    }

    async fn change_progress(&self, profile: &str, operation: Value) -> Result<()> {
        let body = json!({ "operationId": uuid::Uuid::new_v4(), "operation": operation });
        let path = format!("/v1/profiles/{profile}/progress/operations");
        self.send(self.request(Method::POST, &path).json(&body))
            .await
    }

    pub async fn library(&self, profile: &str) -> Result<Vec<LibraryItem>> {
        let library: Value = self.get(format!("/v1/profiles/{profile}/library")).await?;
        Ok(entries(library, "items"))
    }

    pub async fn add_to_library(
        &self,
        profile: &str,
        item: &CatalogItem,
        meta: Option<&Meta>,
    ) -> Result<()> {
        let body = without_nulls(json!({
            "name": item.name,
            "poster": item.poster,
            "background": item.background,
            "description": item.description,
            "releaseInfo": meta.and_then(|meta| meta.release_info.as_ref()),
            "runtime": meta.and_then(|meta| meta.runtime.as_ref()),
        }));
        let path = library_path(profile, item);
        self.send(self.request(Method::PUT, &path).json(&body))
            .await
    }

    pub async fn remove_from_library(&self, profile: &str, item: &CatalogItem) -> Result<()> {
        let path = library_path(profile, item);
        self.send(self.request(Method::DELETE, &path)).await
    }

    pub async fn set_library_status(
        &self,
        profile: &str,
        item: &CatalogItem,
        status: Option<&str>,
    ) -> Result<()> {
        let path = format!("{}/status", library_path(profile, item));
        let request = self.request(Method::PUT, &path);
        self.send(request.json(&json!({ "status": status }))).await
    }

    pub async fn queue(&self, profile: &str) -> Result<Vec<QueueItem>> {
        let queue: Value = self.get(format!("/v1/profiles/{profile}/queue")).await?;
        Ok(entries(queue, "items"))
    }

    pub async fn save_queue(&self, profile: &str, items: &[QueueItem]) -> Result<()> {
        let path = format!("/v1/profiles/{profile}/queue");
        let request = self.request(Method::PUT, &path);
        self.send(request.json(&json!({ "items": items }))).await
    }

    /// Where an episode's intro, recap and outro are.
    pub async fn skip_segments(&self, query: &str) -> Result<Vec<Segment>> {
        let path = format!("/v1/playback/skip-segments?{query}");
        Ok(skip::parse(&self.get(path).await?))
    }

    /// The parties this profile can join.
    pub async fn parties(&self, profile: &str) -> Result<Vec<Summary>> {
        let path = format!("/v1/watch-parties?profileId={profile}");
        let response = self.get(path).await?;
        Ok(entries(response, "parties"))
    }

    /// `shared` parties take guests from other households.
    pub async fn start_party(
        &self,
        profile: &str,
        shared: bool,
        media: Option<&Media>,
    ) -> Result<Joined> {
        let mode = if shared { "shared" } else { "private" };
        let body = json!({ "profileId": profile, "mode": mode, "media": media });
        let request = self.request(Method::POST, "/v1/watch-parties");
        self.receive(request.json(&without_nulls(body))).await
    }

    pub async fn join_party(&self, party: &str, profile: &str) -> Result<Joined> {
        self.receive(self.for_party(party, "join", profile)).await
    }

    pub async fn accept_party_invite(&self, token: &str, profile: &str) -> Result<Joined> {
        let invite = format!("invites/{}", path_segment(token));
        self.receive(self.for_party(&invite, "accept", profile))
            .await
    }

    /// A link that lets one more account in. It replaces the previous one.
    pub async fn invite_to_party(&self, party: &str, profile: &str) -> Result<String> {
        #[derive(Deserialize)]
        struct Response {
            invite: crate::party::Invite,
        }
        let request = self.for_party(party, "invites", profile);
        Ok(self.receive::<Response>(request).await?.invite.url)
    }

    /// Lets this device connect to the party once more.
    pub async fn party_ticket(&self, party: &str, profile: &str) -> Result<Ticket> {
        self.receive(self.for_party(party, "ticket", profile)).await
    }

    pub async fn leave_party(&self, party: &str, profile: &str) -> Result<()> {
        self.send(self.for_party(party, "leave", profile)).await
    }

    pub async fn end_party(&self, party: &str, profile: &str) -> Result<()> {
        self.send(self.for_party(party, "end", profile)).await
    }

    /// Tells the party what its host is playing.
    pub async fn share_media(
        &self,
        party: &str,
        profile: &str,
        media: Option<&Media>,
    ) -> Result<()> {
        let path = format!("/v1/watch-parties/{party}/media");
        let body = json!({ "profileId": profile, "media": media });
        self.send(self.request(Method::PATCH, &path).json(&body))
            .await
    }

    pub async fn party_socket(&self, ticket: &Ticket) -> Result<Socket> {
        let address = format!("{}{}", self.session.server, ticket.socket_path);
        let url = Url::parse_with_params(&address, [("ticket", &ticket.ticket)])?;
        socket::open(url.into()).await
    }

    fn for_party(&self, party: &str, action: &str, profile: &str) -> RequestBuilder {
        let path = format!("/v1/watch-parties/{party}/{action}");
        self.request(Method::POST, &path)
            .json(&json!({ "profileId": profile }))
    }

    fn request(&self, method: Method, path: &str) -> RequestBuilder {
        HTTP.request(method, format!("{}{path}", self.session.server))
            .bearer_auth(&self.session.token)
    }

    async fn send(&self, request: RequestBuilder) -> Result<()> {
        on_runtime(async move { check(request.send().await?).await.map(drop) }).await
    }

    async fn get<T: DeserializeOwned + Send + 'static>(&self, path: String) -> Result<T> {
        self.receive(self.request(Method::GET, &path)).await
    }

    async fn receive<T: DeserializeOwned + Send + 'static>(
        &self,
        request: RequestBuilder,
    ) -> Result<T> {
        on_runtime(async move { Ok(check(request.send().await?).await?.json().await?) }).await
    }
}

fn library_path(profile: &str, item: &CatalogItem) -> String {
    let (kind, id) = (path_segment(&item.media_type), path_segment(&item.id));
    format!("/v1/profiles/{profile}/library/{kind}/{id}")
}

fn collection_path(profile: &str, id: &str) -> String {
    format!("/v1/profiles/{profile}/collections/{}", path_segment(id))
}

fn path_segment(text: &str) -> String {
    let mut url = Url::parse("http://server").expect("a valid address");
    if let Ok(mut path) = url.path_segments_mut() {
        path.push(text);
    }
    url.path().trim_start_matches('/').to_owned()
}

impl Addon {
    async fn resource(&self, resource: &str, media_type: &str, id: &str) -> Result<Value> {
        self.request(resource, media_type, id, Vec::new(), REQUEST_TIMEOUT)
            .await
    }

    async fn request(
        &self,
        resource: &str,
        media_type: &str,
        id: &str,
        extras: Vec<ExtraArg>,
        timeout: Duration,
    ) -> Result<Value> {
        if playlist::is_playlist_url(&self.manifest_url) {
            return self.playlist(resource, id, extras).await;
        }
        let request = ResourceRequest {
            resource: resource.into(),
            media_type: media_type.into(),
            id: id.into(),
            extras,
        };
        let request = HTTP.get(request.url(&self.manifest_url)?).timeout(timeout);
        on_runtime(async move { Ok(check(request.send().await?).await?.json().await?) }).await
    }

    /// Answers from an installed M3U playlist, downloading it when needed.
    async fn playlist(&self, resource: &str, id: &str, extras: Vec<ExtraArg>) -> Result<Value> {
        let (url, resource, id) = (
            self.manifest_url.clone(),
            resource.to_owned(),
            id.to_owned(),
        );
        on_runtime(async move {
            let answer = || playlist::resource(&url, &resource, &id, &extras);
            if let Some(answer) = answer() {
                return Ok(answer);
            }
            let request = HTTP.get(&url).timeout(REQUEST_TIMEOUT);
            playlist::load(&url, &check(request.send().await?).await?.text().await?)?;
            answer().context("The playlist could not be read")
        })
        .await
    }

    /// Searches one catalog. A slow add-on must not hold up the others.
    pub async fn search(&self, kind: &str, id: &str, query: &str) -> Result<Vec<CatalogItem>> {
        let extras = vec![("search", query.to_owned())];
        self.list(kind, id, extras, Duration::from_secs(8)).await
    }

    async fn list(
        &self,
        media_type: &str,
        id: &str,
        extras: Vec<(&str, String)>,
        timeout: Duration,
    ) -> Result<Vec<CatalogItem>> {
        let extras = extras.into_iter().map(|(name, value)| ExtraArg {
            name: name.into(),
            value,
        });
        let response = self.request("catalog", media_type, id, extras.collect(), timeout);
        Ok(entries(response.await?, "metas"))
    }

    pub async fn catalog(
        &self,
        media_type: &str,
        id: &str,
        extras: Vec<(&str, String)>,
    ) -> Result<Vec<CatalogItem>> {
        self.list(media_type, id, extras, REQUEST_TIMEOUT).await
    }

    pub async fn streams(&self, media_type: &str, video_id: &str) -> Result<Vec<Stream>> {
        let limit = Duration::from_secs(8);
        let request = self.request("stream", media_type, video_id, Vec::new(), limit);
        Ok(entries(request.await?, "streams"))
    }

    pub async fn subtitles(&self, media_type: &str, video_id: &str) -> Result<Vec<Subtitle>> {
        // The automatic choice waits for every add-on, so none may stall it.
        let limit = Duration::from_secs(10);
        let request = self.request("subtitles", media_type, video_id, Vec::new(), limit);
        Ok(entries(request.await?, "subtitles"))
    }
}

/// The first add-on that knows a title supplies its details.
pub async fn load_meta(addons: &[Addon], item: &CatalogItem) -> Option<Meta> {
    for addon in addons {
        if !addon.manifest.supports("meta", &item.media_type, &item.id) {
            continue;
        }
        match addon.resource("meta", &item.media_type, &item.id).await {
            Ok(response) if response["meta"].is_object() => {
                return Some(Meta {
                    from_cinemeta: addon.manifest_url.starts_with(cinemeta::ORIGIN),
                    ..normalize_meta(&response["meta"], item)
                });
            }
            Ok(_) => {}
            Err(error) => eprintln!("{} has no details: {error:#}", addon.manifest.name),
        }
    }
    None
}

pub async fn image(url: String) -> Result<Vec<u8>> {
    on_runtime(async move {
        let _permit = IMAGE_REQUESTS.acquire().await?;
        let response = HTTP.get(url).send().await?.error_for_status()?;
        Ok(response.bytes().await?.to_vec())
    })
    .await
}

/// Reads a list and drops entries that do not parse, so one bad entry from an
/// add-on does not hide the rest.
fn entries<T: DeserializeOwned>(mut response: Value, name: &str) -> Vec<T> {
    let Value::Array(entries) = response[name].take() else {
        return Vec::new();
    };
    entries
        .into_iter()
        .filter_map(|entry| serde_json::from_value(entry).ok())
        .collect()
}

/// The server rejects null for optional fields, so unknown ones are left out.
fn without_nulls(value: Value) -> Value {
    match value {
        Value::Object(fields) => fields
            .into_iter()
            .filter(|(_, value)| !value.is_null())
            .map(|(name, value)| (name, without_nulls(value)))
            .collect(),
        value => value,
    }
}

/// The server answered, but not with what was asked for.
#[derive(Debug)]
pub struct Refused {
    pub status: StatusCode,
    message: String,
}

impl fmt::Display for Refused {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.message)
    }
}

impl std::error::Error for Refused {}

pub async fn check(response: reqwest::Response) -> Result<reqwest::Response> {
    let status = response.status();
    if status.is_success() {
        return Ok(response);
    }
    let body: Value = response.json().await.unwrap_or_default();
    let message = match body["message"].as_str() {
        Some(message) => message.to_owned(),
        None if status == StatusCode::UNAUTHORIZED => "Sign in again.".to_owned(),
        None => format!("The server responded with status {}.", status.as_u16()),
    };
    bail!(Refused { status, message })
}

/// The same rules as `normalizeServerUrl` in `apps/web/src/lib/server.ts`.
pub fn normalize_server_url(value: &str) -> Result<String> {
    if value.trim().is_empty() {
        bail!("Enter your conduit server address.");
    }
    let url = Url::parse(value.trim())
        .context("Enter a complete URL, such as https://conduit.example.com.")?;
    if !matches!(url.scheme(), "http" | "https") {
        bail!("The server address must start with http:// or https://.");
    }
    if !url.username().is_empty() || url.password().is_some() {
        bail!("The server address cannot contain a username or password.");
    }
    if url.query().is_some() || url.fragment().is_some() {
        bail!("The server address cannot contain a query or fragment.");
    }
    Ok(url.as_str().trim_end_matches('/').to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sources_bring_text_and_images() {
        let stream = json!({ "subtitles": [
            { "burnIn": "https://a.example/v.m3u8?subtitle=3", "lang": "eng" },
            { "url": "https://a.example/1.srt", "lang": "eng" },
            { "lang": "fra" },
        ] });
        let stream: Stream = serde_json::from_value(stream).unwrap();
        let found = source_subtitles(&stream).into_iter();
        let found: Vec<_> = found.map(|it| (it.url, it.image)).collect();
        let listed = [
            ("https://a.example/1.srt".into(), false),
            ("https://a.example/v.m3u8?subtitle=3".into(), true),
        ];
        assert_eq!(found, listed);
    }

    #[test]
    fn server_urls_are_normalized() {
        assert_eq!(
            normalize_server_url(" https://a.example/ ").unwrap(),
            "https://a.example"
        );
        assert_eq!(
            normalize_server_url("http://a.example/x/").unwrap(),
            "http://a.example/x"
        );
        for bad in [
            "a.example",
            "ftp://a.example",
            "https://u:p@a.example",
            "https://a.example?q",
        ] {
            assert!(normalize_server_url(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn ids_stay_one_part_of_an_address() {
        assert_eq!(path_segment("tt123:1"), "tt123:1");
        assert_eq!(path_segment("a/b?c d"), "a%2Fb%3Fc%20d");
    }

    #[test]
    fn a_bad_entry_does_not_hide_the_rest() {
        let response =
            json!({ "metas": [{ "id": "a", "type": "movie", "name": "A" }, { "id": 1 }] });
        let items: Vec<CatalogItem> = entries(response, "metas");
        assert_eq!(items.len(), 1);
    }
}
