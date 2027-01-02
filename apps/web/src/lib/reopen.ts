import { useEffect, useSyncExternalStore } from "react"
import { readPreferences } from "./preferences"

/**
 * Keeps which title is in the player. Leaving the player forgets it, so one that
 * is still there at the next start was playing when the page closed.
 */
export interface OpenTitle {
  profileId: string
  mediaType: string
  mediaId: string
}

const KEY = "conduit.open-title.v1"
/** Held by every tab that plays, so that a new tab leaves their title alone. */
const PLAYING_LOCK = "conduit-playing"

let offered: OpenTitle | undefined
const listeners = new Set<() => void>()

function setOffered(title: OpenTitle | undefined): void {
  if (offered === title) return
  offered = title
  for (const listener of listeners) listener()
}

/** Returns the title that was playing and forgets it, so that it is only offered once. */
export async function takeOpenTitle(
  storage: Storage = localStorage,
  // Only pages served over HTTPS or from this computer have locks.
  locks: Pick<LockManager, "query"> | undefined = navigator.locks,
): Promise<OpenTitle | undefined> {
  const saved = storage.getItem(KEY)
  if (!saved) return undefined
  const held = (await locks?.query().catch(() => undefined))?.held
  if (held?.some((lock) => lock.name === PLAYING_LOCK)) return undefined
  storage.removeItem(KEY)
  try {
    const title = JSON.parse(saved) as OpenTitle | null
    return title?.profileId && title.mediaType && title.mediaId ? title : undefined
  } catch {
    return undefined
  }
}

/** Runs once when the app starts. */
export async function offerOpenTitle(): Promise<void> {
  const title = await takeOpenTitle()
  if (readPreferences().resumeOnReopen) setOffered(title)
}

export const endReopenOffer = (): void => setOffered(undefined)

export function useReopenOffer(): OpenTitle | undefined {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
    () => offered,
  )
}

/** Closing the page runs no cleanup, which is what leaves the title behind. */
export function useOpenTitle(playing: boolean, { profileId, mediaType, mediaId }: OpenTitle): void {
  useEffect(() => {
    if (!playing) return
    localStorage.setItem(KEY, JSON.stringify({ profileId, mediaType, mediaId }))
    let release = () => {}
    const left = new Promise<void>((resolve) => (release = resolve))
    void navigator.locks?.request(PLAYING_LOCK, { mode: "shared" }, () => left).catch(() => {})
    return () => {
      localStorage.removeItem(KEY)
      release()
    }
  }, [playing, profileId, mediaType, mediaId])
}
