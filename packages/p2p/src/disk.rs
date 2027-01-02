//! The folder that torrents are downloaded into.

use anyhow::{Context, Result};
use std::{
    fs::{self, File},
    path::{Path, PathBuf},
};

/// What the downloads take up, without the holes in them.
pub fn cache_used(directory: &Path) -> u64 {
    sessions(directory)
        .unwrap_or_default()
        .iter()
        .map(|session| allocated(session))
        .sum()
}

/// Deletes what earlier torrents left behind. Fails while one is playing, and
/// then deletes nothing.
pub fn clear_cache(directory: &Path) -> Result<()> {
    if !directory.exists() {
        return Ok(());
    }
    let _ownership = own(directory)?;
    sweep(directory)
}

/// Keeps one handle from deleting another handle's active session.
pub(crate) fn own(directory: &Path) -> Result<File> {
    let ownership = File::options()
        .create(true)
        .truncate(false)
        .read(true)
        .write(true)
        .open(directory.join(".owner"))?;
    fs2::FileExt::try_lock_exclusive(&ownership).context("another P2P session is active")?;
    Ok(ownership)
}

pub(crate) fn sweep(directory: &Path) -> Result<()> {
    for session in sessions(directory)? {
        fs::remove_dir_all(session)?;
    }
    Ok(())
}

/// Only the folders that `Engine::start` made.
fn sessions(directory: &Path) -> Result<Vec<PathBuf>> {
    let mut sessions = Vec::new();
    for entry in fs::read_dir(directory)? {
        let entry = entry?;
        let name = entry.file_name();
        if name.to_string_lossy().starts_with("conduit-p2p-") && entry.file_type()?.is_dir() {
            sessions.push(entry.path());
        }
    }
    Ok(sessions)
}

/// Files can disappear meanwhile, because a playing torrent is counted too.
fn allocated(directory: &Path) -> u64 {
    let entries = fs::read_dir(directory).into_iter().flatten().flatten();
    entries
        .map(|entry| match entry.file_type() {
            Ok(kind) if kind.is_dir() => allocated(&entry.path()),
            Ok(kind) if kind.is_file() => File::open(entry.path())
                .and_then(|file| fs2::FileExt::allocated_size(&file))
                .unwrap_or(0),
            _ => 0,
        })
        .sum()
}
