import type { MediaServerKind } from "../db/schema.js"

/** What a connection stores, encrypted. The token is only ever sent to the media server itself. */
export interface ServerCredentials {
  url: string
  token: string
  userId: string
  /** Names this connection to the media server, so signing out ends only this one. */
  deviceId: string
  /** Plex only: the account token that `token` came from. */
  accountToken?: string
}

export interface ServerLibrary {
  id: string
  name: string
  types: Array<"movie" | "series">
}

/** A movie, a show, or a home video, which counts as a movie. */
export interface ServerTitle {
  id: string
  type: "movie" | "series"
  libraryId: string
  name: string
  imdb?: string
  tmdb?: string
  year?: number
  overview?: string
  genres?: string[]
  runtimeMinutes?: number
  hasImage: boolean
}

export interface ServerEpisode {
  id: string
  season: number
  episode: number
  /** The last episode in a file that holds several. */
  lastEpisode?: number
  name: string
  overview?: string
  released?: string
  hasImage: boolean
}

export interface ServerSource {
  url: string
  /** Its id for `MediaServer.playlist` and its smaller qualities. Missing when the server does not convert it. */
  converted?: { id: string; qualities: Array<{ height: number; bitrate: number }> }
  filename?: string
  size?: number
  width?: number
  height?: number
  /** Codecs and the like, ready to show. */
  details: string[]
  subtitles: ServerSubtitle[]
}

/** Subtitles, which the server takes out of the video when they are inside it. */
export interface ServerSubtitle {
  id: string
  /** Where they are as text. Missing for images, which the server can only draw into the video. */
  url?: string
  /** For `MediaServer.playlist`, which then has these images in the picture. */
  burnIn?: number
  language?: string
  /** What sets it apart from others in its language. */
  label?: string
  /** Inside the video file, where most players find it themselves. */
  embedded: boolean
  /** Inside the video file, but no browser can show it. */
  unknownToBrowsers?: boolean
}

/** What the server remembers about one movie or episode for the connected user. */
export interface ServerState {
  id: string
  /** The movie itself, or the show an episode belongs to. */
  titleId: string
  season?: number
  episode?: number
  name?: string
  positionMs: number
  durationMs: number
  watched: boolean
  /** When it was last played or marked. */
  at?: Date
}

export type StateChange =
  | { watched: boolean }
  | { positionMs: number; durationMs: number; at: Date }

export interface PlaylistOptions {
  mpv: boolean
  height?: number
  /** The image subtitles to draw into the picture, as `ServerSubtitle.burnIn`. */
  subtitle?: number
  /** Which of the file's audio tracks to take, counted from 0, instead of the main one. */
  audio?: number
}

/** Everything that differs between Jellyfin, Plex, and the others. */
export interface MediaServer {
  /** The libraries that hold video, with all of their movies and shows, newest first. */
  library(): Promise<{ libraries: ServerLibrary[]; titles: ServerTitle[] }>
  episodes(seriesId: string): Promise<ServerEpisode[]>
  sources(itemId: string): Promise<ServerSource[]>
  /**
   * An HLS playlist with lower qualities of a source, which the server converts while they play.
   * Players move between them as the connection changes. With `height`, there is only that one.
   * mpv cannot move, so it always gets one.
   */
  playlist?(itemId: string, sourceId: string, options: PlaylistOptions): Promise<string | undefined>
  /** Played items, last played first. Only the latest ones unless `all` is set. */
  played(all: boolean): Promise<ServerState[]>
  /** The state of these items. Items that are gone from the server are left out. */
  states(itemIds: string[]): Promise<ServerState[]>
  change(itemId: string, change: StateChange): Promise<void>
  image(itemId: string): Promise<Response>
  /** Ends the connection's session, so its token stops working. */
  signOut(): Promise<void>
}

export const SERVER_NAMES: Record<MediaServerKind, string> = {
  jellyfin: "Jellyfin",
  plex: "Plex",
  emby: "Emby",
  silo: "Silo",
}

export type Fetch = typeof fetch

/** A failed request. The message is shown to people, so it never has an address or token in it. */
export class MediaServerError extends Error {
  constructor(
    /** The HTTP status, or 0 when there was no answer. */
    readonly status: number,
    message: string,
  ) {
    super(message)
  }

  /** The server may answer the same request later. */
  get temporary() {
    return this.status === 0 || this.status === 429 || this.status >= 500
  }
}

export const CLIENT_NAME = "conduit"
export const CLIENT_VERSION = process.env.CONDUIT_RELEASE_VERSION ?? "development"
export const PAGE_SIZE = 500
export const RECENT_SIZE = 50

/** Redirects are refused, because they could carry a token to another address. */
export async function send(
  fetchImpl: Fetch,
  name: string,
  url: string,
  init: RequestInit = {},
  timeoutMs = 20_000,
): Promise<Response> {
  const response = await fetchImpl(url, {
    ...init,
    redirect: "manual",
    signal: AbortSignal.timeout(timeoutMs),
  }).catch(() => {
    throw new MediaServerError(0, `${name} could not be reached`)
  })
  if (response.ok) return response
  await response.body?.cancel()
  if (response.status >= 300 && response.status < 400)
    throw new MediaServerError(
      response.status,
      `${name} redirects to another address. Use that address instead.`,
    )
  throw new MediaServerError(
    response.status,
    response.status === 401 || response.status === 403
      ? `${name} refused access`
      : `${name} answered with an error (${response.status})`,
  )
}

export async function sendJson<T>(...request: Parameters<typeof send>): Promise<T> {
  const response = await send(...request)
  return (await response.json().catch(() => {
    throw new MediaServerError(502, `${request[1]} sent an answer conduit does not understand`)
  })) as T
}

export function withQuery(url: string, query: Record<string, string | number | undefined>) {
  const target = new URL(url)
  for (const [name, value] of Object.entries(query))
    if (value !== undefined) target.searchParams.set(name, String(value))
  return target.toString()
}

/** The file's name without its folders, which say how the server is set up. */
export function fileName(path: string | undefined) {
  return path?.split(/[\\/]/).at(-1) || undefined
}

export function subtitleLabel(title?: string, forced?: boolean, hearingImpaired?: boolean) {
  const facts = [
    title,
    forced && !/forced/i.test(title ?? "") && "Forced",
    hearingImpaired && !/sdh|hearing/i.test(title ?? "") && "SDH",
  ]
  return facts.filter(Boolean).join(" · ") || undefined
}

export function channels(count: number | undefined) {
  if (!count) return undefined
  return count === 6 ? "5.1" : count === 8 ? "7.1" : `${count}.0`
}
