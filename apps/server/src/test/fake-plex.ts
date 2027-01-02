import { createServer } from "node:http"
import type { AddressInfo } from "node:net"

/**
 * A stand-in for plex.tv and one Plex Media Server, for tests and local trials. It answers the calls
 * conduit makes the way Plex documents them. plex.tv is under /plextv, the server at the root.
 */

export interface FakePlexItem {
  ratingKey: string
  type: "movie" | "show" | "episode"
  title: string
  guids?: string[]
  year?: number
  summary?: string
  section: string
  show?: string
  season?: number
  episode?: number
  file?: string
  subtitles?: boolean
}

export interface FakePlexUser {
  uuid: string
  title: string
  pin?: string
}

interface State {
  viewCount?: number
  viewOffset?: number
  lastViewedAt?: number
}

const DURATION = 600_000
export const FAKE_MACHINE = "0123456789abcdef0123456789abcdef01234567"

export async function startFakePlex({
  sections,
  items,
  users,
  port = 0,
  serveFile,
}: {
  sections: Array<{ key: string; title: string; type: "movie" | "show" | "artist" }>
  items: FakePlexItem[]
  /** The first one is the account's owner. */
  users: FakePlexUser[]
  port?: number
  serveFile?: (file: string, request: import("node:http").IncomingMessage, response: import("node:http").ServerResponse) => void
}) {
  /** What each user watched, by user and item. */
  const states = new Map<string, State>()
  const requests: string[] = []
  const signedOut: string[] = []
  let linked = false
  let origin = ""

  const accountToken = (user: FakePlexUser) => `account-${user.uuid}`
  const serverToken = (user: FakePlexUser) => `server-${user.uuid}`
  const stateOf = (user: FakePlexUser, key: string) => states.get(`${user.uuid}:${key}`) ?? {}

  const server = createServer((request, response) => {
    const url = new URL(request.url!, "http://localhost")
    const path = url.pathname
    const token = String(request.headers["x-plex-token"] ?? url.searchParams.get("X-Plex-Token") ?? "")
    requests.push(`${request.method} ${path}`)
    const json = (body: unknown, status = 200) => {
      response.writeHead(status, { "content-type": "application/json", "access-control-allow-origin": "*" })
      response.end(JSON.stringify(body))
    }
    const refuse = (status: number) => json({ errors: [{ code: status }] }, status)

    if (path.startsWith("/plextv/api/v2")) {
      const call = `${request.method} ${path.slice("/plextv/api/v2".length)}`
      if (!request.headers["x-plex-client-identifier"]) return refuse(400)
      if (call === "POST /pins") return json({ id: 591, code: "H7KQ", authToken: null }, 201)
      if (call === "GET /pins/591") return json({ id: 591, authToken: linked ? accountToken(users[0]!) : null })
      const user = users.find((candidate) => accountToken(candidate) === token)
      if (!user) return refuse(401)
      if (call === "GET /user") return json({ uuid: user.uuid, title: user.title })
      if (call === "GET /home/users")
        return json({ users: users.map(({ uuid, title, pin }) => ({ uuid, title, protected: Boolean(pin) })) })
      const chosen = users.find(({ uuid }) => call === `POST /home/users/${uuid}/switch`)
      if (chosen)
        return chosen.pin && chosen.pin !== url.searchParams.get("pin")
          ? refuse(403)
          : json({ authToken: accountToken(chosen) })
      if (call === "GET /resources")
        return json([
          { name: "Player", clientIdentifier: "tv", provides: "client,player", connections: [] },
          {
            name: "Attic",
            clientIdentifier: FAKE_MACHINE,
            provides: "server",
            accessToken: serverToken(user),
            connections: [
              { uri: origin, local: true, relay: false },
              { uri: "http://127.0.0.1:9", local: false, relay: false },
            ],
          },
        ])
      if (call === "DELETE /users/signout") {
        signedOut.push(token)
        response.writeHead(204)
        return response.end()
      }
      return refuse(404)
    }

    if (path === "/identity") return json({ MediaContainer: { machineIdentifier: FAKE_MACHINE } })
    const user = users.find((candidate) => serverToken(candidate) === token)
    if (!user) return refuse(401)
    const describe = (item: FakePlexItem, full = false) => ({
      ratingKey: item.ratingKey,
      type: item.type,
      title: item.title,
      year: item.year,
      summary: item.summary,
      thumb: `/library/metadata/${item.ratingKey}/thumb/1`,
      duration: item.type === "show" ? undefined : DURATION,
      Guid: url.searchParams.has("includeGuids") ? item.guids?.map((id) => ({ id })) : undefined,
      grandparentRatingKey: item.show,
      parentIndex: item.season,
      index: item.episode,
      ...stateOf(user, item.ratingKey),
      Media: full && item.file
        ? [
            {
              width: 1280,
              height: 720,
              container: item.file.split(".").at(-1),
              videoCodec: "h264",
              audioCodec: "aac",
              audioChannels: 2,
              Part: [
                {
                  id: Number(item.ratingKey),
                  key: `/library/parts/${item.ratingKey}/1/file.${item.file.split(".").at(-1)}`,
                  file: `/srv/media/${item.file}`,
                  size: 31_000_000,
                  Stream: [
                    { id: 1, streamType: 1, codec: "h264" },
                    { id: 2, streamType: 3, codec: "srt", displayTitle: "English (SRT)" },
                    ...(item.subtitles
                      ? [{ id: 3, streamType: 3, codec: "srt", key: "/library/streams/3", languageCode: "eng", displayTitle: "English (SRT External)", forced: true }]
                      : []),
                  ],
                },
              ],
            },
          ]
        : undefined,
    })
    const list = (found: FakePlexItem[], full = false) =>
      json({ MediaContainer: { size: found.length, Metadata: found.map((item) => describe(item, full)) } })

    if (path === "/library/sections") return json({ MediaContainer: { Directory: sections } })
    const section = /^\/library\/sections\/(\d+)\/all$/.exec(path)?.[1]
    if (section) {
      const type = { 1: "movie", 2: "show", 4: "episode" }[url.searchParams.get("type") ?? ""]
      const found = items.filter((item) => item.section === section && item.type === type)
      if (url.searchParams.get("sort") === "lastViewedAt:desc")
        found.sort(
          (a, b) =>
            (stateOf(user, b.ratingKey).lastViewedAt ?? 0) - (stateOf(user, a.ratingKey).lastViewedAt ?? 0),
        )
      const start = Number(url.searchParams.get("X-Plex-Container-Start") ?? 0)
      const size = Number(url.searchParams.get("X-Plex-Container-Size") ?? found.length)
      return list(found.slice(start, start + size))
    }
    const leaves = /^\/library\/metadata\/(\d+)\/allLeaves$/.exec(path)?.[1]
    if (leaves) return list(items.filter((item) => item.show === leaves))
    const keys = /^\/library\/metadata\/([\d,]+)$/.exec(path)?.[1]?.split(",")
    if (keys) {
      const found = items.filter((item) => keys.includes(item.ratingKey))
      return found.length ? list(found, true) : refuse(404)
    }
    const part = /^\/library\/parts\/(\d+)\//.exec(path)?.[1]
    const file = items.find((item) => item.ratingKey === part)?.file
    if (file && serveFile) return serveFile(file, request, response)
    if (path === "/library/streams/3") {
      response.writeHead(200, { "content-type": "text/plain", "access-control-allow-origin": "*" })
      return response.end("1\n00:00:01,000 --> 00:10:00,000\nPlex sidecar subtitle\n")
    }
    if (path === "/photo/:/transcode") {
      response.writeHead(200, { "content-type": "image/gif" })
      return response.end(Buffer.from("R0lGODlhAQABAIAAAD8/RgAAACwAAAAAAQABAAACAkQBADs=", "base64"))
    }

    if (url.searchParams.get("identifier") !== "com.plexapp.plugins.library") return refuse(404)
    const now = Math.floor(Date.now() / 1000)
    const key = url.searchParams.get("key")!
    if (path === "/:/scrobble") states.set(`${user.uuid}:${key}`, { viewCount: 1, lastViewedAt: now })
    else if (path === "/:/unscrobble") states.delete(`${user.uuid}:${key}`)
    else if (path === "/:/timeline") {
      const item = `${user.uuid}:${url.searchParams.get("ratingKey")}`
      const viewOffset = Number(url.searchParams.get("time"))
      states.set(item, { ...states.get(item), viewOffset, lastViewedAt: now })
    } else return refuse(404)
    response.writeHead(200)
    response.end()
  })
  await new Promise<void>((resolve) => server.listen(port, "127.0.0.1", resolve))
  origin = `http://127.0.0.1:${(server.address() as AddressInfo).port}`

  return {
    origin,
    states,
    requests,
    signedOut,
    /** As if somebody entered the code at plex.tv/link. */
    link: () => void (linked = true),
    /** Sends plex.tv requests here. */
    fetch: ((input, init) =>
      fetch(String(input).replace(/^https:\/\/plex\.tv/, `${origin}/plextv`), init)) as typeof fetch,
    close: () => new Promise<void>((resolve) => void server.close(() => resolve())),
  }
}
