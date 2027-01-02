import { and, eq, inArray, sql } from "drizzle-orm"
import type { Database } from "../db/index.js"
import { progressSyncState, watchProgress } from "../db/schema.js"
import { clearLibraryStatus, isWatching } from "../library-status.js"
import {
  AliasConflict,
  canonicalEpisodeKey,
  resolveCanonicalTitle,
} from "../route-modules/progress-sync-routes.js"
import type { ServerState } from "./server.js"

/** Shows watched on the server this recently show up as Next Up. */
const NEXT_UP_WINDOW_MS = 30 * 24 * 60 * 60_000
const CHUNK = 500

/** A change on a media server, with the ids the profile's progress uses. */
export interface ServerChange {
  state: ServerState
  mediaType: "movie" | "series"
  mediaId: string
  videoId: string
  name: string
  poster?: string
}

/**
 * Merges changes from a media server into a profile. Whichever side changed last wins. A server says
 * when something was played but not when it was marked unwatched, so that only counts for progress
 * that stayed the same here since `syncedAt`.
 */
export async function applyServerChanges(
  db: Database,
  profileId: string,
  changes: ServerChange[],
  syncedAt: Date | null,
) {
  if (!changes.length) return
  await db.transaction(async (tx) => {
    // The same lock and identity rules as for progress from the apps.
    await tx.insert(progressSyncState).values({ profileId }).onConflictDoNothing()
    const [sync] = await tx
      .select()
      .from(progressSyncState)
      .where(eq(progressSyncState.profileId, profileId))
      .for("update")
    const revision = sync!.revision + 1

    const titles = new Map<string, string | undefined>()
    for (const { mediaType, mediaId } of changes) {
      const key = `${mediaType}:${mediaId}`
      if (titles.has(key)) continue
      const canonical = await resolveCanonicalTitle(tx, profileId, { mediaType, mediaId }).catch(
        (error: unknown) => {
          if (error instanceof AliasConflict) return undefined
          throw error
        },
      )
      titles.set(key, canonical)
    }

    type Row = typeof watchProgress.$inferSelect
    const byVideo = new Map<string, Row>()
    const byEpisode = new Map<string, Row>()
    const remember = async (column: typeof watchProgress.videoId | typeof watchProgress.canonicalTitleId, ids: string[]) => {
      for (let start = 0; start < ids.length; start += CHUNK) {
        const rows = await tx
          .select()
          .from(watchProgress)
          .where(
            and(
              eq(watchProgress.profileId, profileId),
              inArray(column, ids.slice(start, start + CHUNK)),
            ),
          )
        for (const row of rows) {
          byVideo.set(row.videoId, row)
          if (row.canonicalTitleId)
            byEpisode.set(`${row.canonicalTitleId}:${row.canonicalEpisodeKey}`, row)
        }
      }
    }
    await remember(watchProgress.videoId, [...new Set(changes.map(({ videoId }) => videoId))])
    await remember(
      watchProgress.canonicalTitleId,
      [...new Set(titles.values())].filter((id) => id !== undefined),
    )

    const lastWatched = new Map<string, number>()
    for (const { state, mediaId, mediaType } of changes)
      if (mediaType === "series" && state.watched && state.at)
        lastWatched.set(mediaId, Math.max(lastWatched.get(mediaId) ?? 0, state.at.getTime()))

    /** Titles played on the server since the last sync. Older history says nothing about now. */
    const playing = { movie: new Set<string>(), series: new Set<string>() }
    const writes = new Map<string, typeof watchProgress.$inferInsert & { updatedAt: Date }>()
    for (const { state, ...media } of changes) {
      const canonicalTitleId = titles.get(`${media.mediaType}:${media.mediaId}`)
      const episodeKey = canonicalEpisodeKey(
        media.mediaType === "series" ? { season: state.season, episode: state.episode } : {},
      )
      const local =
        (canonicalTitleId && byEpisode.get(`${canonicalTitleId}:${episodeKey}`)) ||
        byVideo.get(media.videoId)
      const resuming = state.positionMs > 0
      const watched = state.watched && !resuming
      const videoId = local?.videoId ?? media.videoId
      let updatedAt = state.at
      if (!watched && !resuming) {
        // Marked unwatched there.
        if (!local || (!local.watched && !local.positionMs)) continue
        if (!syncedAt || local.updatedAt > syncedAt) continue
        updatedAt = new Date()
      } else if (!updatedAt) {
        if (local) continue
        updatedAt = new Date(0)
      }
      if (local && local.updatedAt >= updatedAt) continue
      // Another copy of the same title may have been played later.
      const planned = writes.get(videoId)
      if (planned && planned.updatedAt >= updatedAt) continue
      const durationMs = state.durationMs || local?.durationMs || 0
      const nextUp =
        lastWatched.get(media.mediaId) === state.at?.getTime() &&
        Date.now() - updatedAt.getTime() <= NEXT_UP_WINDOW_MS
      const positionMs = watched ? durationMs : state.positionMs
      writes.set(videoId, {
        profileId,
        videoId,
        revision,
        canonicalTitleId,
        canonicalEpisodeKey: canonicalTitleId && episodeKey,
        mediaType: media.mediaType,
        mediaId: media.mediaId,
        name: media.name,
        poster: media.poster,
        videoTitle: media.mediaType === "series" ? state.name : undefined,
        season: state.season,
        episode: state.episode,
        positionMs,
        durationMs,
        watched,
        dismissed: watched ? (local?.dismissed ?? false) : false,
        continueWatching: resuming || (watched && (local?.continueWatching || nextUp)),
        updatedAt,
      })
      if (syncedAt && updatedAt > syncedAt && isWatching(local, { positionMs, watched }))
        playing[media.mediaType].add(media.mediaId)
    }
    if (!writes.size) return

    // A new generation makes apps that follow changes load everything again.
    await tx
      .update(progressSyncState)
      .set({ revision, generation: sync!.generation + 1 })
      .where(eq(progressSyncState.profileId, profileId))
    const rows = [...writes.values()]
    for (let start = 0; start < rows.length; start += CHUNK) {
      await tx
        .insert(watchProgress)
        .values(rows.slice(start, start + CHUNK))
        .onConflictDoUpdate({
          target: [watchProgress.profileId, watchProgress.videoId],
          set: {
            canonicalTitleId: sql`coalesce(excluded.canonical_title_id, ${watchProgress.canonicalTitleId})`,
            canonicalEpisodeKey: sql`coalesce(excluded.canonical_episode_key, ${watchProgress.canonicalEpisodeKey})`,
            positionMs: sql`excluded.position_ms`,
            durationMs: sql`excluded.duration_ms`,
            watched: sql`excluded.watched`,
            dismissed: sql`excluded.dismissed`,
            continueWatching: sql`excluded.continue_watching`,
            revision: sql`excluded.revision`,
            updatedAt: sql`excluded.updated_at`,
          },
          // The older progress route does not take the lock above.
          setWhere: sql`${watchProgress.updatedAt} < excluded.updated_at`,
        })
    }
    for (const [mediaType, ids] of Object.entries(playing))
      if (ids.size) await clearLibraryStatus(tx, profileId, mediaType, [...ids])
  })
}

/**
 * Drops unfinished titles only this server knows. Without it they cannot play, and it keeps their
 * positions for the next time the profile connects.
 */
export async function dropUnfinished(db: Database, profileId: string, ownIdPrefix: string) {
  await db.transaction(async (tx) => {
    const dropped = await tx
      .delete(watchProgress)
      .where(
        and(
          eq(watchProgress.profileId, profileId),
          eq(watchProgress.watched, false),
          sql`starts_with(${watchProgress.videoId}, ${ownIdPrefix})`,
        ),
      )
      .returning({ videoId: watchProgress.videoId })
    if (!dropped.length) return
    await tx
      .update(progressSyncState)
      .set({
        revision: sql`${progressSyncState.revision} + 1`,
        generation: sql`${progressSyncState.generation} + 1`,
      })
      .where(eq(progressSyncState.profileId, profileId))
  })
}
