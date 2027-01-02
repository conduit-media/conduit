//! Which sources failed for the current video, and which one to try instead.

use conduit_core::{
    Stream, StreamCandidate,
    playback::{playback_source, rank_streams_with_p2p, stream_source_key},
};
use std::collections::HashSet;

#[derive(Default)]
pub struct Fallback {
    video_id: String,
    failed: HashSet<String>,
    tries: u32,
    none_left: bool,
}

impl Fallback {
    /// Sources that failed for one video say nothing about another one.
    pub fn follow(&mut self, video_id: &str) {
        if self.video_id != video_id {
            *self = Self {
                video_id: video_id.to_owned(),
                ..Self::default()
            };
        }
    }

    /// Someone chose what happens next, so the count starts over. Sources that
    /// failed stay out.
    pub fn restart(&mut self) {
        self.tries = 0;
        self.none_left = false;
    }

    pub fn fail(&mut self, stream: &Stream) {
        self.failed.insert(stream_source_key(stream));
    }

    pub fn has_failed(&self, stream: &Stream) -> bool {
        self.failed.contains(&stream_source_key(stream))
    }

    /// The source most like `failed` that has not failed yet, counted as a try.
    /// A media server that failed is probably down, so its other qualities
    /// come last.
    pub fn next(
        &mut self,
        streams: &[StreamCandidate],
        failed: &StreamCandidate,
        limit: u32,
        p2p: bool,
    ) -> Option<usize> {
        if self.tries >= limit {
            return None;
        }
        let like = playback_source(failed.addon_id.clone(), &failed.stream);
        let servers: HashSet<&str> = streams
            .iter()
            .filter(|it| it.media_server && self.has_failed(&it.stream))
            .map(|it| it.addon_id.as_str())
            .collect();
        let mut left = rank_streams_with_p2p(streams, Some(&like), None, p2p);
        left.retain(|index| !self.has_failed(&streams[*index].stream));
        let on_others = |index: &&usize| !servers.contains(streams[**index].addon_id.as_str());
        let next = left.iter().find(on_others).or(left.first()).copied();
        self.tries += u32::from(next.is_some());
        self.none_left = next.is_none();
        next
    }

    /// Why `next` has nothing, or `None` when nothing was tried because it is
    /// turned off.
    pub fn given_up(&self) -> Option<String> {
        let sources = match self.tries {
            1 => "1 other source".to_owned(),
            tries => format!("{tries} other sources"),
        };
        match (self.tries, self.none_left) {
            (0, true) => Some("The source failed, and there are no others to try.".into()),
            (0, false) => None,
            (_, true) => Some(format!("Tried {sources}. There are no more to try.")),
            (_, false) => Some(format!("Stopped after trying {sources}. Choose one below.")),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn source(name: &str, group: &str) -> StreamCandidate {
        let stream = json!({
            "url": format!("https://a.test/{name}"),
            "behaviorHints": { "bingeGroup": group },
        });
        StreamCandidate {
            addon_id: "addon".into(),
            addon_name: "Add-on".into(),
            media_server: false,
            stream: serde_json::from_value(stream).unwrap(),
        }
    }

    #[test]
    fn similar_sources_come_first_and_none_comes_twice() {
        let streams = [source("a", "hd"), source("b", "sd"), source("c", "hd")];
        let mut fallback = Fallback::default();
        fallback.follow("video");
        fallback.fail(&streams[0].stream);
        assert_eq!(fallback.next(&streams, &streams[0], 5, false), Some(2));
        fallback.fail(&streams[2].stream);
        assert_eq!(fallback.next(&streams, &streams[2], 5, false), Some(1));
        fallback.fail(&streams[1].stream);
        assert_eq!(fallback.next(&streams, &streams[1], 5, false), None);
        let text = "Tried 2 other sources. There are no more to try.";
        assert_eq!(fallback.given_up().as_deref(), Some(text));

        fallback.follow("video");
        assert!(fallback.has_failed(&streams[0].stream));
        fallback.follow("another video");
        assert!(!fallback.has_failed(&streams[0].stream));
    }

    #[test]
    fn a_media_server_that_failed_comes_last() {
        let on_server = |name: &str| StreamCandidate {
            addon_id: "jellyfin".into(),
            media_server: true,
            ..source(name, "jellyfin")
        };
        let streams = [on_server("1080p"), on_server("720p"), source("a", "")];
        let mut fallback = Fallback::default();
        fallback.fail(&streams[0].stream);
        assert_eq!(fallback.next(&streams, &streams[0], 5, false), Some(2));
        fallback.fail(&streams[2].stream);
        assert_eq!(fallback.next(&streams, &streams[2], 5, false), Some(1));
    }

    #[test]
    fn the_limit_holds_until_someone_asks_for_more() {
        let streams = ["a", "b", "c"].map(|name| source(name, ""));
        let mut fallback = Fallback::default();
        assert_eq!(fallback.next(&streams, &streams[0], 0, false), None);
        assert_eq!(fallback.given_up(), None);
        fallback.fail(&streams[0].stream);
        assert_eq!(fallback.next(&streams, &streams[0], 1, false), Some(1));
        fallback.fail(&streams[1].stream);
        assert_eq!(fallback.next(&streams, &streams[1], 1, false), None);
        let text = "Stopped after trying 1 other source. Choose one below.";
        assert_eq!(fallback.given_up().as_deref(), Some(text));
        fallback.restart();
        assert_eq!(fallback.next(&streams, &streams[1], 1, false), Some(2));
    }
}
