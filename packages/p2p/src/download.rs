//! Saves a whole video to keep, instead of caching it for a player.

use crate::{Phase, Status};
use anyhow::{Context, Result};
use librqbit::{ManagedTorrent, Session};
use std::{
    path::Path,
    sync::{Arc, Mutex},
    time::Duration,
};
use tokio::sync::watch;
use tokio_util::sync::CancellationToken;

/// Where the unfinished download is, within its cache directory. It outlives the session.
pub(crate) const PARTIAL: &str = "partial";

/// Downloads the selected file of `torrent`, then leaves the swarm. False when cancelled
/// before the end. The host watches the free space.
pub(crate) async fn run(
    session: &Arc<Session>,
    torrent: &Arc<ManagedTorrent>,
    selected: usize,
    state: &Mutex<Status>,
    cancel: CancellationToken,
    mut pause: watch::Receiver<bool>,
) -> Result<bool> {
    let mut timer = tokio::time::interval(Duration::from_millis(500));
    let mut paused = false;
    loop {
        tokio::select! {
            _ = cancel.cancelled() => return Ok(false),
            change = pause.changed() => {
                if change.is_err() { return Ok(false); }
                let requested = *pause.borrow_and_update();
                if requested != paused {
                    if requested { session.pause(torrent).await? } else { session.unpause(torrent).await? }
                    paused = requested;
                }
            }
            _ = timer.tick() => {
                let stats = torrent.stats();
                anyhow::ensure!(stats.error.is_none(), "torrent failed");
                {
                    let mut state = state.lock().unwrap();
                    state.phase = if paused { Phase::Paused } else { Phase::Ready };
                    state.file_index = Some(selected);
                    state.verified_bytes = stats.file_progress.get(selected).copied().unwrap_or(0);
                    state.peers = stats.live.as_ref().map_or(0, |live| live.snapshot.peer_stats.live);
                    state.download_bytes_per_second = stats
                        .live
                        .map_or(0, |live| (live.download_speed.mbps * 1024.0 * 1024.0) as u64);
                }
                if stats.finished {
                    break;
                }
            }
        }
    }
    session.stop().await;
    Ok(true)
}

/// Moves the finished `video` out of `partial` to `target`.
pub(crate) fn keep(video: &Path, partial: &Path, target: &Path) -> Result<()> {
    // The name must not survive a power cut that the data didn't.
    std::fs::File::open(video)?.sync_all()?;
    std::fs::rename(video, target).context("video could not be moved")?;
    // The video is safe by now. What is left goes with the cache directory.
    let _ = std::fs::remove_dir_all(partial);
    Ok(())
}
