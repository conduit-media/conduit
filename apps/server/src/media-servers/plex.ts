import { randomUUID } from "node:crypto"
import {
  channels,
  CLIENT_NAME,
  CLIENT_VERSION,
  fileName,
  MediaServerError,
  PAGE_SIZE,
  RECENT_SIZE,
  send,
  sendJson,
  subtitleLabel,
  withQuery,
  type Fetch,
  type MediaServer,
  type ServerCredentials,
  type ServerLibrary,
  type ServerSource,
  type ServerState,
  type ServerTitle,
} from "./server.js"

const PLEX = "Plex"
const PLEX_TV = "https://plex.tv/api/v2"
/** Names Plex's own library to the calls that change what was watched. */
const LIBRARY = "com.plexapp.plugins.library"
const MOVIE = 1
const SHOW = 2
const EPISODE = 4

interface Metadata {
  ratingKey: string
  thumb?: string
  type?: string
  title?: string
  year?: number
  summary?: string
  duration?: number
  guid?: string
  Guid?: Array<{ id: string }>
  Genre?: Array<{ tag: string }>
  grandparentRatingKey?: string
  parentIndex?: number
  index?: number
  originallyAvailableAt?: string
  viewCount?: number
  viewOffset?: number
  /** Epoch seconds. */
  lastViewedAt?: number
  Media?: Array<{
    width?: number
    height?: number
    videoCodec?: string
    audioCodec?: string
    audioChannels?: number
    Part?: Array<{
      id: number | string
      key: string
      file?: string
      size?: number
      Stream?: Array<{
        id: number | string
        streamType: number
        key?: string
        codec?: string
        languageCode?: string
        title?: string
        forced?: boolean
        hearingImpaired?: boolean
        colorTrc?: string
        DOVIPresent?: boolean
      }>
    }>
  }>
}

interface Container {
  MediaContainer?: {
    Directory?: Array<{ key: string; title: string; type: string }>
    Metadata?: Metadata[]
  }
}

function headers(deviceId: string, token?: string): Record<string, string> {
  return {
    accept: "application/json",
    "x-plex-client-identifier": deviceId,
    "x-plex-product": CLIENT_NAME,
    "x-plex-version": CLIENT_VERSION,
    "x-plex-device-name": "conduit server",
    ...(token ? { "x-plex-token": token } : {}),
  }
}

export interface PlexPin {
  id: number
  code: string
  deviceId: string
}

export interface PlexUser {
  id: string
  name: string
  hasPin: boolean
}

export interface PlexServer {
  id: string
  name: string
  /** What this user signs in to the server with, which differs from the account's own token. */
  token: string
  addresses: Array<{ url: string; where: "local" | "remote" | "relay" }>
}

/** Signing in at plex.tv, which says who somebody is and which servers they can use. */
export class PlexAccount {
  constructor(private readonly fetchImpl: Fetch) {}

  /** A code to type in at plex.tv/link. */
  async startPin(): Promise<PlexPin> {
    const deviceId = randomUUID()
    const pin = await this.request<{ id: number; code: string }>("/pins", deviceId, undefined, {
      method: "POST",
    })
    return { id: pin.id, code: pin.code, deviceId }
  }

  /** The account's token once the code was typed in, or null before that. */
  async pollPin(pin: PlexPin): Promise<string | null> {
    const answer = await this.request<{ authToken?: string | null }>(
      `/pins/${pin.id}?code=${encodeURIComponent(pin.code)}`,
      pin.deviceId,
    ).catch((error: unknown) => {
      if (error instanceof MediaServerError && error.status === 404)
        throw new MediaServerError(404, "The code expired. Connect again to get a new one.")
      throw error
    })
    return answer.authToken || null
  }

  /** Everyone in the account's Plex Home. An account without one has just itself. */
  async users(deviceId: string, token: string): Promise<PlexUser[]> {
    const home = await this.request<{
      users?: Array<{ uuid: string; title?: string; username?: string; protected?: boolean }>
    }>("/home/users", deviceId, token).catch((error: unknown) => {
      if (error instanceof MediaServerError && (error.status === 400 || error.status === 404))
        return { users: [] }
      throw error
    })
    if (!home.users?.length) return [{ ...(await this.account(deviceId, token)), hasPin: false }]
    return home.users.map((user) => ({
      id: user.uuid,
      name: user.title || user.username || PLEX,
      hasPin: Boolean(user.protected),
    }))
  }

  /** The token of a user in the Home. */
  async switchUser(deviceId: string, token: string, userId: string, pin?: string): Promise<string> {
    if (!pin && (await this.account(deviceId, token)).id === userId) return token
    const query = pin ? `?pin=${encodeURIComponent(pin)}` : ""
    const user = await this.request<{ authToken?: string }>(
      `/home/users/${encodeURIComponent(userId)}/switch${query}`,
      deviceId,
      token,
      { method: "POST" },
    ).catch((error: unknown) => {
      if (error instanceof MediaServerError && [401, 403, 422].includes(error.status))
        throw new MediaServerError(
          error.status,
          pin ? "Plex rejected that PIN" : "That user needs a PIN",
        )
      throw error
    })
    if (!user.authToken) throw new MediaServerError(502, "Plex did not finish the sign-in")
    return user.authToken
  }

  private async account(deviceId: string, token: string) {
    const user = await this.request<{ uuid: string; title?: string; username?: string }>(
      "/user",
      deviceId,
      token,
    )
    return { id: user.uuid, name: user.title || user.username || PLEX }
  }

  async servers(deviceId: string, token: string): Promise<PlexServer[]> {
    const resources = await this.request<
      Array<{
        name: string
        clientIdentifier: string
        provides?: string
        accessToken?: string
        connections?: Array<{
          uri: string
          address?: string
          port?: number
          local?: boolean
          relay?: boolean
        }>
      }>
    >("/resources?includeHttps=1&includeRelay=1", deviceId, token)
    // An address that works everywhere comes first, because phones leave the house.
    const order = { remote: 0, local: 1, relay: 2 }
    return resources
      .filter((resource) => resource.provides?.split(",").includes("server"))
      .map((resource) => ({
        id: resource.clientIdentifier,
        name: resource.name,
        token: resource.accessToken ?? token,
        addresses: (resource.connections ?? [])
          .flatMap(({ uri, address, port, local, relay }) => {
            const where = relay ? "relay" : local ? "local" : "remote"
            // Many routers do not resolve the encrypted names of home addresses.
            const plain = where === "local" && address && port ? [`http://${address}:${port}`] : []
            return [uri.replace(/\/+$/, ""), ...plain].map((url) => ({ url, where }) as const)
          })
          .sort((a, b) => order[a.where] - order[b.where]),
      }))
  }

  async signOut(deviceId: string, token: string) {
    const url = `${PLEX_TV}/users/signout`
    const init = { method: "DELETE", headers: headers(deviceId, token) }
    await (await send(this.fetchImpl, PLEX, url, init)).body?.cancel()
  }

  private request<T>(path: string, deviceId: string, token?: string, init: RequestInit = {}) {
    return sendJson<T>(this.fetchImpl, "plex.tv", `${PLEX_TV}${path}`, {
      ...init,
      headers: headers(deviceId, token),
    })
  }
}

/** Whether this is the wanted server, answering at this address. */
export async function plexAnswers(fetchImpl: Fetch, url: string, serverId: string) {
  const identity = await sendJson<{ MediaContainer?: { machineIdentifier?: string } }>(
    fetchImpl,
    PLEX,
    `${url}/identity`,
    { headers: { accept: "application/json" } },
    5_000,
  ).catch(() => undefined)
  return identity?.MediaContainer?.machineIdentifier === serverId
}

export function createPlex(
  { url, token, deviceId, accountToken }: ServerCredentials,
  fetchImpl: Fetch,
): MediaServer {
  const auth = headers(deviceId, token)
  const get = async (path: string, query: Record<string, string | number | undefined> = {}) =>
    (await sendJson<Container>(fetchImpl, PLEX, withQuery(`${url}${path}`, query), {
      headers: auth,
    })).MediaContainer ?? {}
  const page = async (path: string, query: Record<string, string | number>, start: number, size: number) =>
    (
      await get(path, {
        ...query,
        "X-Plex-Container-Start": start,
        "X-Plex-Container-Size": size,
      })
    ).Metadata ?? []
  /** Players cannot send headers everywhere, so files carry the token in their address. */
  const fileUrl = (path: string) => withQuery(`${url}${path}`, { "X-Plex-Token": token })

  const sections = async () =>
    ((await get("/library/sections")).Directory ?? []).filter(({ type }) =>
      ["movie", "show"].includes(type),
    )

  return {
    async library() {
      const libraries: ServerLibrary[] = []
      const titles: ServerTitle[] = []
      for (const section of await sections()) {
        const type = section.type === "show" ? "series" : "movie"
        libraries.push({ id: section.key, name: section.title, types: [type] })
        for (let start = 0; ; start += PAGE_SIZE) {
          const items = await page(
            `/library/sections/${encodeURIComponent(section.key)}/all`,
            { type: type === "series" ? SHOW : MOVIE, includeGuids: 1, sort: "addedAt:desc" },
            start,
            PAGE_SIZE,
          )
          titles.push(...items.map((item) => title(item, type, section.key)))
          if (items.length < PAGE_SIZE) break
        }
      }
      return { libraries, titles }
    },

    async episodes(seriesId) {
      const { Metadata = [] } = await get(
        `/library/metadata/${encodeURIComponent(seriesId)}/allLeaves`,
      )
      return Metadata.map((item, index) => ({
        id: item.ratingKey,
        season: item.parentIndex ?? 1,
        episode: item.index ?? index + 1,
        name: item.title ?? "",
        overview: item.summary,
        released: item.originallyAvailableAt,
        hasImage: Boolean(item.thumb),
      }))
    },

    async sources(itemId) {
      const { Metadata = [] } = await get(`/library/metadata/${encodeURIComponent(itemId)}`)
      return (Metadata[0]?.Media ?? []).flatMap((media) =>
        (media.Part ?? []).map((part): ServerSource => {
          const streams = part.Stream ?? []
          const video = streams.find((stream) => stream.streamType === 1)
          return {
            url: fileUrl(part.key),
            filename: fileName(part.file),
            size: part.size,
            width: media.width,
            height: media.height,
            details: [
              media.videoCodec?.toUpperCase(),
              video?.DOVIPresent ? "Dolby Vision" : video?.colorTrc === "smpte2084" ? "HDR10" : undefined,
              [media.audioCodec?.toUpperCase(), channels(media.audioChannels)].filter(Boolean).join(" "),
            ].filter((detail): detail is string => Boolean(detail)),
            // Plex only hands out subtitles in files of their own, which have a key.
            subtitles: streams
              .filter((stream) => stream.streamType === 3 && stream.key)
              .map((stream) => ({
                id: `${part.id}-${stream.id}`,
                url: fileUrl(stream.key!),
                language: stream.languageCode,
                label: subtitleLabel(stream.title, stream.forced, stream.hearingImpaired),
                embedded: false,
              })),
          }
        }),
      )
    },

    async played(all) {
      const states: ServerState[] = []
      const size = all ? PAGE_SIZE : RECENT_SIZE
      for (const section of await sections()) {
        for (let start = 0; ; start += size) {
          const items = await page(
            `/library/sections/${encodeURIComponent(section.key)}/all`,
            { type: section.type === "show" ? EPISODE : MOVIE, sort: "lastViewedAt:desc" },
            start,
            size,
          )
          const viewed = items.filter((item) => item.lastViewedAt || item.viewCount || item.viewOffset)
          states.push(...viewed.map(state))
          if (!all || viewed.length < size) break
        }
      }
      return states
    },

    async states(itemIds) {
      const path = `/library/metadata/${itemIds.map(encodeURIComponent).join(",")}`
      const { Metadata = [] } = await get(path).catch((error: unknown) => {
        if (error instanceof MediaServerError && error.status === 404) return { Metadata: [] }
        throw error
      })
      return Metadata.map(state)
    },

    async change(itemId, change) {
      const path =
        "watched" in change
          ? withQuery(`${url}/:/${change.watched ? "scrobble" : "unscrobble"}`, {
              key: itemId,
              identifier: LIBRARY,
            })
          : withQuery(`${url}/:/timeline`, {
              ratingKey: itemId,
              key: `/library/metadata/${itemId}`,
              identifier: LIBRARY,
              state: "stopped",
              time: Math.round(change.positionMs),
              duration: Math.round(change.durationMs),
            })
      await (await send(fetchImpl, PLEX, path, { headers: auth })).body?.cancel()
    },

    image(itemId) {
      const source = `/library/metadata/${encodeURIComponent(itemId)}/thumb`
      const query = { width: 400, height: 600, minSize: 1, upscale: 1, url: source }
      return send(fetchImpl, PLEX, withQuery(`${url}/photo/:/transcode`, query), { headers: auth })
    },

    async signOut() {
      if (accountToken) await new PlexAccount(fetchImpl).signOut(deviceId, accountToken)
    },
  }
}

function title(item: Metadata, type: "movie" | "series", libraryId: string): ServerTitle {
  // Libraries on an old agent name the title in `guid`, like com.plexapp.agents.imdb://tt1254207?lang=en.
  const guids = [...(item.Guid ?? []).map(({ id }) => id), item.guid ?? ""]
  const find = (pattern: RegExp) =>
    guids.map((guid) => pattern.exec(guid)?.[1]).find((id) => id !== undefined)
  return {
    id: item.ratingKey,
    type,
    libraryId,
    name: item.title ?? "Untitled",
    imdb: find(/imdb:\/\/(tt\d+)/),
    tmdb: find(/(?:tmdb|themoviedb):\/\/(\d+)/),
    year: item.year,
    overview: item.summary,
    genres: item.Genre?.map(({ tag }) => tag),
    runtimeMinutes: item.duration ? Math.round(item.duration / 60_000) : undefined,
    hasImage: Boolean(item.thumb),
  }
}

function state(item: Metadata): ServerState {
  const episode = item.type === "episode"
  return {
    id: item.ratingKey,
    titleId: (episode && item.grandparentRatingKey) || item.ratingKey,
    season: episode ? (item.parentIndex ?? 1) : undefined,
    episode: episode ? item.index : undefined,
    name: item.title,
    positionMs: item.viewOffset ?? 0,
    durationMs: item.duration ?? 0,
    watched: Boolean(item.viewCount),
    at: item.lastViewedAt ? new Date(item.lastViewedAt * 1000) : undefined,
  }
}
