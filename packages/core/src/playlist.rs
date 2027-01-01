//! M3U playlists, answered as if they were add-ons. An installed playlist is an add-on whose URL is
//! the playlist itself. Apps download it, and everything after that goes through the same manifest,
//! catalog and stream requests as any other add-on.
use crate::playback::is_playable_stream_url;
use crate::{CoreError, ExtraArg};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashMap};
use std::sync::{Arc, Mutex};
use url::Url;

const MEDIA_TYPE: &str = "tv";
const ID_PREFIX: &str = "m3u:";
const PAGE: usize = 100;
/// The manifest is stored on the server, so a huge list must not fill it with groups.
const MAX_GROUPS: usize = 1000;
/// How long a downloaded playlist answers requests. Providers change stream URLs over time.
const FRESH_MS: u64 = 60 * 60 * 1000;

/// Downloaded playlists by URL, each with the time it stops being fresh.
static PLAYLISTS: Mutex<BTreeMap<String, (u64, Arc<Playlist>)>> = Mutex::new(BTreeMap::new());

#[derive(Debug, Default)]
struct Playlist {
    name: Option<String>,
    channels: Vec<Channel>,
}

#[derive(Debug, Default)]
struct Channel {
    id: String,
    name: String,
    logo: Option<String>,
    groups: Vec<String>,
    /// More than one when the playlist lists the channel again with another URL.
    streams: Vec<Value>,
}

/// Whether an installed URL is a playlist. Every other add-on URL ends in `manifest.json`.
pub fn is_playlist_url(url: &str) -> bool {
    Url::parse(url).is_ok_and(|url| !url.path().trim_end_matches('/').ends_with("manifest.json"))
}

/// Whether a download is a playlist and not a manifest.
pub fn is_playlist(text: &str) -> bool {
    let text = text.trim_start_matches('\u{feff}').trim_start();
    text.starts_with("#EXTM3U") || text.starts_with("#EXTINF")
}

/// Keeps a downloaded playlist for [`resource`] and returns the manifest to install it with.
pub fn load(url: &str, text: &str) -> Result<Value, CoreError> {
    let parsed = Url::parse(url)?;
    let playlist = parse(text)?;
    let manifest = manifest(&parsed, &playlist);
    let now = now_ms();
    let mut playlists = PLAYLISTS.lock().unwrap_or_else(|lock| lock.into_inner());
    playlists.retain(|_, (until, _)| *until > now);
    playlists.insert(url.to_owned(), (now + FRESH_MS, Arc::new(playlist)));
    Ok(manifest)
}

/// Answers an add-on request. `None` means that the playlist has to be downloaded and given to
/// [`load`] first.
pub fn resource(url: &str, resource: &str, id: &str, extras: &[ExtraArg]) -> Option<Value> {
    let playlist = {
        let playlists = PLAYLISTS.lock().unwrap_or_else(|lock| lock.into_inner());
        let (until, playlist) = playlists.get(url)?;
        (*until > now_ms()).then(|| playlist.clone())?
    };
    let channel = || playlist.channels.iter().find(|channel| channel.id == id);
    Some(match resource {
        "catalog" => json!({ "metas": page(&playlist, extras) }),
        "meta" => json!({ "meta": channel().map(meta) }),
        "stream" => {
            json!({ "streams": channel().map(|channel| &channel.streams[..]).unwrap_or_default() })
        }
        _ => json!({}),
    })
}

fn page(playlist: &Playlist, extras: &[ExtraArg]) -> Vec<Value> {
    let extra = |name: &str| {
        let extra = extras.iter().find(|extra| extra.name == name);
        extra.map(|extra| extra.value.trim())
    };
    let search = extra("search").unwrap_or_default().to_lowercase();
    let group = extra("genre").filter(|group| !group.is_empty());
    let skip = extra("skip").and_then(|skip| skip.parse().ok());
    let channels = playlist.channels.iter().filter(|channel| {
        group.is_none_or(|group| channel.groups.iter().any(|own| own == group))
            && channel.name.to_lowercase().contains(&search)
    });
    channels
        .skip(skip.unwrap_or(0))
        .take(PAGE)
        .map(meta)
        .collect()
}

fn meta(channel: &Channel) -> Value {
    let mut meta = json!({
        "id": channel.id,
        "type": MEDIA_TYPE,
        "name": channel.name,
        "genres": channel.groups,
    });
    if let Some(logo) = &channel.logo {
        // The same picture twice tells apps that it is a logo and not artwork.
        meta["poster"] = json!(logo);
        meta["logo"] = json!(logo);
    }
    meta
}

fn manifest(url: &Url, playlist: &Playlist) -> Value {
    let mut groups: Vec<&str> = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for group in playlist.channels.iter().flat_map(|channel| &channel.groups) {
        if seen.insert(group) {
            groups.push(group);
        }
    }
    groups.sort_unstable_by_key(|group| group.to_lowercase());
    groups.truncate(MAX_GROUPS);
    let mut extra = vec![json!({ "name": "search" }), json!({ "name": "skip" })];
    if !groups.is_empty() {
        extra.push(json!({ "name": "genre", "options": groups }));
    }
    json!({
        // Copying add-ons between profiles compares these, so each playlist needs its own.
        "id": format!("conduit.m3u.{:016x}", hash(&[url.as_str()])),
        "version": "1.0.0",
        "name": playlist.name.clone().unwrap_or_else(|| file_name(url)),
        "description": format!("M3U playlist with {} channels", playlist.channels.len()),
        "resources": ["catalog", "meta", "stream"],
        "types": [MEDIA_TYPE],
        "idPrefixes": [ID_PREFIX],
        "catalogs": [{
            "type": MEDIA_TYPE, "id": "channels", "name": "Channels", "extra": extra,
        }],
    })
}

/// The query stays out, because that is where providers put the username and password.
fn file_name(url: &Url) -> String {
    let host = url.host_str().unwrap_or("Playlist");
    let file = url.path_segments().and_then(|mut path| path.next_back());
    match file.and_then(|file| file.rsplit_once('.')) {
        Some((stem, "m3u" | "m3u8")) if !stem.is_empty() => format!("{stem} ({host})"),
        _ => host.to_owned(),
    }
}

fn parse(text: &str) -> Result<Playlist, CoreError> {
    if text.contains("#EXT-X-") {
        return Err(CoreError::PlaylistIsStream);
    }
    let mut playlist = Playlist::default();
    let mut places: HashMap<String, usize> = HashMap::new();
    let mut next: Option<Channel> = None;
    let mut headers = serde_json::Map::new();
    for line in text.trim_start_matches('\u{feff}').lines().map(str::trim) {
        if let Some(info) = line.strip_prefix("#EXTINF:") {
            headers.clear();
            next = Some(channel(info));
        } else if let Some(name) = line.strip_prefix("#PLAYLIST:") {
            playlist.name = filled(name);
        } else if let Some(group) = line.strip_prefix("#EXTGRP:") {
            if let Some(channel) = next.as_mut().filter(|channel| channel.groups.is_empty()) {
                channel.groups = split_groups(group);
            }
        } else if let Some(option) = line.strip_prefix("#EXTVLCOPT:") {
            if let Some((name, value)) = option.split_once('=') {
                add_header(&mut headers, name.trim_start_matches("http-"), value);
            }
        } else if !line.is_empty() && !line.starts_with('#') {
            let Some(mut channel) = next.take() else {
                continue;
            };
            // Players such as Kodi take headers after a pipe.
            let (url, options) = line.split_once('|').unwrap_or((line, ""));
            for (name, value) in url::form_urlencoded::parse(options.as_bytes()) {
                add_header(&mut headers, &name, &value);
            }
            if !is_playable_stream_url(Some(url)) || is_file(url) {
                continue;
            }
            if channel.name.is_empty() {
                channel.name = "Channel".into();
            }
            let mut stream = json!({ "url": url, "name": channel.name });
            if !headers.is_empty() {
                stream["behaviorHints"] = json!({
                    "notWebReady": true, "proxyHeaders": { "request": headers },
                });
            }
            match places.get(&channel.id) {
                Some(place) => playlist.channels[*place].streams.push(stream),
                None => {
                    places.insert(channel.id.clone(), playlist.channels.len());
                    channel.streams.push(stream);
                    playlist.channels.push(channel);
                }
            }
        }
    }
    if playlist.channels.is_empty() {
        return Err(CoreError::EmptyPlaylist);
    }
    Ok(playlist)
}

/// Reads `-1 tvg-id="a" tvg-logo="b" group-title="c",Name`. Values may contain commas.
fn channel(info: &str) -> Channel {
    let mut attributes = HashMap::new();
    let mut rest = info;
    while let Some((before, after)) = rest.split_once("=\"") {
        // A comma ahead of the attribute starts the name, which may itself contain `="`.
        let Some((value, after)) = after.split_once('"').filter(|_| !before.contains(',')) else {
            break;
        };
        let name = before.rsplit(char::is_whitespace).next();
        attributes.insert(name.unwrap_or_default().to_lowercase(), value.trim());
        rest = after;
    }
    let attribute = |name: &str| attributes.get(name).copied().and_then(filled);
    let name = rest.split_once(',').and_then(|(_, name)| filled(name));
    let name = name.or_else(|| attribute("tvg-name")).unwrap_or_default();
    let tvg_id = attribute("tvg-id").unwrap_or_default();
    Channel {
        // Favorites keep this. It has no part of the stream URL, which may hold a password and
        // changes when the provider moves the channel.
        id: format!("{ID_PREFIX}{:016x}", hash(&[&tvg_id, &name])),
        logo: attribute("tvg-logo").filter(|logo| is_playable_stream_url(Some(logo))),
        groups: split_groups(&attribute("group-title").unwrap_or_default()),
        name,
        streams: vec![],
    }
}

fn split_groups(groups: &str) -> Vec<String> {
    groups.split(';').filter_map(filled).collect()
}

fn filled(text: &str) -> Option<String> {
    let text = text.trim();
    (!text.is_empty()).then(|| text.to_owned())
}

fn add_header(headers: &mut serde_json::Map<String, Value>, name: &str, value: &str) {
    let name = match name.to_lowercase().as_str() {
        "user-agent" => "User-Agent",
        "referrer" | "referer" => "Referer",
        "origin" => "Origin",
        _ => return,
    };
    headers.insert(name.into(), json!(value.trim()));
}

/// Providers put their movies and episodes in the same playlist. Those are not live.
fn is_file(url: &str) -> bool {
    let path = url.split(['?', '#']).next().unwrap_or_default();
    let extension = path.rsplit('.').next().unwrap_or_default().to_lowercase();
    ["mp4", "mkv", "avi", "mov", "m4v", "wmv"].contains(&extension.as_str())
}

/// FNV-1a. The result is stored, so it must not change between builds.
fn hash(parts: &[&str]) -> u64 {
    let bytes = parts.iter().flat_map(|part| part.bytes().chain([0]));
    bytes.fold(0xcbf2_9ce4_8422_2325, |hash, byte| {
        (hash ^ u64::from(byte)).wrapping_mul(0x0100_0000_01b3)
    })
}

#[cfg(target_arch = "wasm32")]
fn now_ms() -> u64 {
    js_sys::Date::now() as u64
}

#[cfg(not(target_arch = "wasm32"))]
fn now_ms() -> u64 {
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH);
    now.map_or(0, |now| now.as_millis() as u64)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::AddonManifest;

    const LIST: &str = "\u{feff}#EXTM3U x-tvg-url=\"https://guide.test/a.xml\"\r\n\
        #EXTINF:-1 tvg-id=\"one.us\" tvg-logo=\"https://img.test/1.png\" group-title=\"News;Local, East\",One, the News\r\n\
        https://tv.test/one.m3u8\r\n\
        #EXTINF:-1 tvg-id=\"one.us\" group-title=\"News\",One, the News\n\
        https://backup.test/one.m3u8\n\
        #EXTINF:-1,Plain\n\
        #EXTGRP:Sports\n\
        #EXTVLCOPT:http-user-agent=Player/1.0\n\
        http://tv.test/plain|Referer=https%3A%2F%2Fsite.test\n\
        #EXTINF:-1 group-title=\"Movies\",A film\n\
        https://tv.test/movie/user/pass/1.mkv\n\
        #EXTINF:-1,Multicast\n\
        udp://@239.0.0.1:1234\n";

    fn extra(name: &str, value: &str) -> ExtraArg {
        ExtraArg {
            name: name.into(),
            value: value.into(),
        }
    }

    #[test]
    fn a_playlist_answers_like_an_add_on() {
        let url = "https://tv.test/lists/us.m3u?username=me&password=secret";
        assert!(resource(url, "catalog", "channels", &[]).is_none());
        let value = load(url, LIST).unwrap();
        assert!(!value.to_string().contains("secret"));
        let manifest: AddonManifest = serde_json::from_value(value).unwrap();
        manifest.validate().unwrap();
        assert_eq!(manifest.name, "us (tv.test)");
        let genre = &manifest.catalogs[0].extra[2];
        assert_eq!(genre.options, ["Local, East", "News", "Sports"]);

        let list = |extras: &[ExtraArg]| {
            let answer = resource(url, "catalog", "channels", extras).unwrap();
            let metas = answer["metas"].as_array().unwrap().clone();
            metas
                .iter()
                .map(|meta| meta["name"].as_str().unwrap().to_owned())
                .collect::<Vec<_>>()
        };
        assert_eq!(list(&[]), ["One, the News", "Plain"]);
        assert_eq!(list(&[extra("genre", "Sports")]), ["Plain"]);
        assert_eq!(list(&[extra("search", "NEWS")]), ["One, the News"]);
        assert_eq!(list(&[extra("skip", "1")]), ["Plain"]);
        assert!(list(&[extra("skip", "2")]).is_empty());
    }

    #[test]
    fn a_repeated_channel_offers_each_of_its_streams() {
        let url = "https://tv.test/repeated.m3u";
        load(url, LIST).unwrap();
        let catalog = resource(url, "catalog", "channels", &[]).unwrap();
        let streams = |place: usize| {
            let id = catalog["metas"][place]["id"].as_str().unwrap();
            resource(url, "stream", id, &[]).unwrap()["streams"].clone()
        };
        assert_eq!(streams(0)[1]["url"], "https://backup.test/one.m3u8");
        assert_eq!(streams(1)[0]["url"], "http://tv.test/plain");
        assert_eq!(
            streams(1)[0]["behaviorHints"]["proxyHeaders"]["request"],
            json!({ "User-Agent": "Player/1.0", "Referer": "https://site.test" })
        );
        let unknown = resource(url, "stream", "m3u:0", &[]).unwrap();
        assert_eq!(unknown, json!({ "streams": [] }));
    }

    #[test]
    fn only_channel_lists_are_accepted() {
        assert!(is_playlist(LIST) && !is_playlist("{\"id\":\"a\"}"));
        assert!(is_playlist_url("http://tv.test/get.php?type=m3u_plus"));
        assert!(!is_playlist_url("https://a.test/x/manifest.json?y"));
        let stream = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:4,\nhttps://a.test/1.ts\n";
        let error = load("https://a.test/live.m3u8", stream).unwrap_err();
        assert!(matches!(error, CoreError::PlaylistIsStream));
        let error = load("https://a.test/b.m3u", "#EXTM3U\n").unwrap_err();
        assert!(matches!(error, CoreError::EmptyPlaylist));
    }
}
