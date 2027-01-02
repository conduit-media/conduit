import { and, eq, inArray, isNotNull } from "drizzle-orm"
import type { Database } from "./db/index.js"
import { libraryItems } from "./db/schema.js"

interface Playback {
  positionMs: number
  watched: boolean
}

/** Whether a saved position means that someone watched, and not that they marked it as unwatched. */
export function isWatching(previous: Playback | undefined, current: Playback): boolean {
  return current.watched
    ? !previous?.watched
    : current.positionMs > 0 && current.positionMs !== previous?.positionMs
}

/** Watching a title again ends On Hold and Dropped. */
export async function clearLibraryStatus(
  db: Pick<Database, "update">,
  profileId: string,
  mediaType: string,
  mediaIds: string[],
) {
  await db
    .update(libraryItems)
    .set({ status: null })
    .where(
      and(
        eq(libraryItems.profileId, profileId),
        eq(libraryItems.mediaType, mediaType),
        inArray(libraryItems.mediaId, mediaIds),
        isNotNull(libraryItems.status),
      ),
    )
}
