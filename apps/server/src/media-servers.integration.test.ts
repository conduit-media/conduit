import { createServer } from "node:http"
import sensible from "@fastify/sensible"
import { and, eq } from "drizzle-orm"
import { migrate } from "drizzle-orm/node-postgres/migrator"
import Fastify, { type FastifyInstance } from "fastify"
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest"
import { loggedRequest } from "./app.js"
import type { Auth } from "./auth.js"
import { createDatabase } from "./db/index.js"
import { addonInstallations, households, libraryItems, mediaServerConnections, profiles, watchProgress } from "./db/schema.js"
import { qualitiesOf } from "./media-servers/mediabrowser.js"
import { MediaServers } from "./media-servers/service.js"
import { registerAddonRoutes } from "./route-modules/addon-routes.js"
import type { RouteContext } from "./route-modules/context.js"
import { registerMediaServerRoutes } from "./route-modules/media-server-routes.js"
import { registerProgressRoutes } from "./route-modules/progress-routes.js"
import { createTestDatabase } from "./test/database.js"
import { FAKE_MACHINE, startFakePlex } from "./test/fake-plex.js"

const householdId = "00000000-0000-4000-8000-000000000001"
const sam = "00000000-0000-4000-8000-000000000002"
const kim = "00000000-0000-4000-8000-000000000003"
const stranger = "00000000-0000-4000-8000-000000000004"

vi.mock("./route-modules/helpers.js", async (original) => ({
  ...(await original<typeof import("./route-modules/helpers.js")>()),
  canAccessProfile: async (_db: unknown, _user: string, profileId: string) => profileId !== stranger,
  requireUser: async () => ({ id: "owner", email: "owner@example.com" }),
}))

const key = Buffer.alloc(32, 7)
const own = `plex-${FAKE_MACHINE.slice(0, 12)}-`

describe("media servers", () => {
  let database: ReturnType<typeof createDatabase>
  let plex: Awaited<ReturnType<typeof startFakePlex>>
  let mediaServers: MediaServers
  let app: FastifyInstance
  const warn = vi.fn()

  beforeAll(async () => {
    database = createDatabase(await createTestDatabase())
    await migrate(database.db, { migrationsFolder: "./drizzle" })
    await database.db.insert(households).values({ id: householdId, name: "Test" })
    await database.db.insert(profiles).values({ id: sam, householdId, name: "Sam" })
    await database.db
      .insert(profiles)
      .values({ id: kim, householdId, name: "Kim", addonSourceProfileId: sam })
  })
  afterAll(() => database.pool.end())

  beforeEach(async () => {
    await database.db.delete(mediaServerConnections)
    await database.db.delete(watchProgress)
    warn.mockClear()
    plex = await startFakePlex({
      sections: [
        { key: "1", title: "Films", type: "movie" },
        { key: "2", title: "Shows", type: "show" },
        { key: "3", title: "Music", type: "artist" },
      ],
      items: [
        { ratingKey: "10", section: "1", type: "movie", title: "Sintel", year: 2010, guids: ["imdb://tt1727587", "tmdb://45745"], file: "Sintel.mkv", subtitles: true },
        { ratingKey: "11", section: "1", type: "movie", title: "Café Holiday", file: "holiday.mp4" },
        { ratingKey: "20", section: "2", type: "show", title: "Pioneer One", guids: ["imdb://tt1748166"] },
        { ratingKey: "21", section: "2", type: "episode", show: "20", season: 1, episode: 1, title: "Earthfall", file: "one.mkv" },
        { ratingKey: "22", section: "2", type: "episode", show: "20", season: 1, episode: 2, title: "The Man From Mars", file: "two.mkv" },
      ],
      users: [
        { uuid: "owner", title: "Alex" },
        { uuid: "kid", title: "Robin", pin: "2468" },
      ],
    })
    await start(plex.fetch)
  })
  afterEach(async () => {
    await app.close()
    await plex.close()
  })

  async function start(fetchImpl: typeof fetch) {
    mediaServers = new MediaServers(
      database.db,
      { addonEncryptionKey: key, authUrl: "http://conduit.test" },
      { warn },
      fetchImpl,
    )
    app = Fastify()
    await app.register(sensible)
    const context = {
      auth: {} as Auth,
      config: { addonEncryptionKey: key },
      db: database.db,
      mediaServers,
    } as unknown as RouteContext
    registerMediaServerRoutes(app, context)
    registerAddonRoutes(app, context)
    registerProgressRoutes(app, context)
  }

  async function post(url: string, payload: object = {}, profileId = sam) {
    return app.inject({ method: "POST", url: `/v1/profiles/${profileId}/media-servers${url}`, payload })
  }

  /** Signs in as a Plex Home user and returns the connection. */
  async function connectPlex(userId = "owner", pin?: string, profileId = sam) {
    plex.link()
    const code = (await post("/plex/code", {}, profileId)).json()
    const people = (await post("/plex/users", { handle: code.handle }, profileId)).json()
    const choice = (await post("/plex/servers", { handle: people.handle, userId, pin }, profileId)).json()
    const answer = await post(
      "/plex",
      { handle: choice.handle, serverId: FAKE_MACHINE, address: plex.origin },
      profileId,
    )
    expect(answer.statusCode).toBe(200)
    const [server] = answer.json().servers
    await mediaServers.sync(profileId, server.id)
    return server as { id: string }
  }

  const configure = (id: string, payload: object, profileId = sam) =>
    app.inject({ method: "PATCH", url: `/v1/profiles/${profileId}/media-servers/${id}`, payload })
  const addons = async (profileId = sam) =>
    (await app.inject(`/v1/profiles/${profileId}/addons`)).json().addons as Array<{
      id: string
      manifestUrl: string
      mediaServer?: string
    }>
  const resource = async (path: string) => {
    const [addon] = await addons()
    return app.inject(new URL(addon!.manifestUrl).pathname.replace("manifest.json", path))
  }
  const progress = async (videoId: string) =>
    (
      await database.db
        .select()
        .from(watchProgress)
        .where(and(eq(watchProgress.profileId, sam), eq(watchProgress.videoId, videoId)))
    )[0]
  const save = (videoId: string, payload: object) =>
    app.inject({
      method: "PUT",
      url: `/v1/profiles/${sam}/progress/${encodeURIComponent(videoId)}`,
      payload: { mediaType: "movie", mediaId: videoId, name: "Title", durationMs: 600_000, ...payload },
    })

  it("signs in to Plex as a Plex Home user with a PIN", async () => {
    const code = (await post("/plex/code")).json()
    expect(code).toMatchObject({ code: "H7KQ", url: "https://plex.tv/link" })
    expect((await post("/plex/users", { handle: code.handle })).json()).toEqual({ status: "pending" })
    plex.link()
    const people = (await post("/plex/users", { handle: code.handle })).json()
    expect(people.users).toEqual([
      { id: "owner", name: "Alex", hasPin: false },
      { id: "kid", name: "Robin", hasPin: true },
    ])

    const wrong = await post("/plex/servers", { handle: people.handle, userId: "kid", pin: "0000" })
    expect(wrong.statusCode).toBe(400)
    expect(wrong.json().message).toBe("Plex rejected that PIN")

    const choice = (await post("/plex/servers", { handle: people.handle, userId: "kid", pin: "2468" })).json()
    expect(choice.servers).toEqual([
      {
        id: FAKE_MACHINE,
        name: "Attic",
        addresses: [
          { url: "http://127.0.0.1:9", where: "remote", reachable: false },
          { url: plex.origin, where: "local", reachable: true },
        ],
      },
    ])
    // The server's token only goes to addresses that plex.tv lists.
    const elsewhere = { handle: choice.handle, serverId: FAKE_MACHINE, address: "http://127.0.0.1:1" }
    expect((await post("/plex", elsewhere)).statusCode).toBe(400)
    // A sign-in belongs to the profile and the step it was made for.
    const good = { ...elsewhere, address: plex.origin }
    expect((await post("/plex", good, kim)).statusCode).toBe(400)
    expect((await post("/plex", { ...good, handle: people.handle })).statusCode).toBe(400)

    const connected = await post("/plex", good)
    expect(connected.json().servers).toMatchObject([{ kind: "plex", name: "Attic", accountName: "Robin" }])
    expect(connected.body).not.toMatch(/account-|server-kid/)
    const [row] = await database.db.select().from(mediaServerConnections)
    expect(JSON.stringify(row)).not.toMatch(/account-kid|server-kid|127\.0\.0\.1/)
  })

  it("serves libraries, search, and sources as an add-on", async () => {
    await connectPlex()
    const [addon] = await addons()
    expect(addon).toMatchObject({
      mediaServer: "plex",
      enabled: true,
      position: 0,
      manifest: {
        name: "Plex · Attic",
        catalogs: [
          { id: "1", type: "movie", name: "Films" },
          { id: "2", type: "series", name: "Shows" },
        ],
      },
    })

    const films = (await resource("catalog/movie/1.json")).json().metas
    expect(films.map(({ id }: { id: string }) => id)).toEqual(["tt1727587", `${own}11`])
    expect(films[1].poster).toMatch(/^http:\/\/conduit\.test\/v1\/media-art\//)
    const found = await resource("catalog/movie/1/search=cafe%20HOLI.json")
    expect(found.json().metas).toMatchObject([{ name: "Café Holiday" }])
    expect((await resource("catalog/movie/1/skip=100.json")).json().metas).toEqual([])

    const { streams } = (await resource("stream/movie/tt1727587.json")).json()
    expect(streams).toHaveLength(1)
    expect(streams[0]).toMatchObject({
      name: "Plex 720p",
      description: "Full quality · H264 · AAC 2.0 · 31 MB\nSintel.mkv",
      url: `${plex.origin}/library/parts/10/1/file.mkv?X-Plex-Token=server-owner`,
    })
    expect((await resource("stream/movie/tmdb%3A45745.json")).json().streams).toHaveLength(1)
    expect((await resource("stream/series/tt1748166%3A1%3A2.json")).json().streams[0].url).toContain("/parts/22/")
    expect((await resource("stream/series/tt1748166:1:9.json")).json().streams).toEqual([])
    expect((await resource(`stream/movie/${own}11.json`)).json().streams).toHaveLength(1)
    expect((await resource("subtitles/movie/tt1727587.json")).json().subtitles).toMatchObject([
      { lang: "eng", label: "Forced" },
    ])
    expect((await resource("stream/movie/tt1727587.json")).json().streams[0].subtitles).toHaveLength(1)
    expect((await resource(`meta/movie/${own}11.json`)).json().meta.name).toBe("Café Holiday")
    expect((await resource(`meta/movie/${own}999.json`)).statusCode).toBe(404)

    const art = await app.inject(new URL(films[1].poster).pathname)
    expect(art.headers["content-type"]).toBe("image/gif")
    const forged = new URL(films[1].poster).pathname.replace("/11/", "/10/")
    expect((await app.inject(forged)).statusCode).toBe(404)
  })

  it("keeps a server to the profile that connected it", async () => {
    await connectPlex()
    // Kim uses Sam's add-ons, but that does not include what Sam watches on Plex.
    expect((await addons(kim)).some(({ mediaServer }) => mediaServer)).toBe(false)
    expect((await app.inject(`/v1/profiles/${stranger}/media-servers`)).statusCode).toBe(403)
    const [addon] = await addons()
    const path = new URL(addon!.manifestUrl).pathname
    const last = path.replace("/manifest.json", "").at(-1)
    const guess = path.replace(`${last}/manifest.json`, `${last === "0" ? 1 : 0}/manifest.json`)
    expect((await app.inject(guess)).statusCode).toBe(404)
    const copy = await app.inject({
      method: "POST",
      url: `/v1/profiles/${sam}/addons`,
      payload: { manifestUrl: addon!.manifestUrl.replace("http:", "https:"), manifest: { id: "x", name: "x" } },
    })
    expect(copy.statusCode).toBe(400)
  })

  it("keeps keys out of the request log", () => {
    const logged = (url: string) => loggedRequest({ method: "GET", url, socket: {} } as never).url
    expect(logged("/v1/media-addon/secret/stream/movie/tt1.json")).toBe("/v1/media-addon/[redacted]")
    expect(logged("/v1/media-auto/a/b/c.m3u8?token=secret")).toBe("/v1/media-auto/[redacted]")
  })

  it("lists a server after the add-ons, or before them if asked", async () => {
    const { id } = await connectPlex()
    const install = (name: string) =>
      app.inject({
        method: "POST",
        url: `/v1/profiles/${sam}/addons`,
        payload: { manifestUrl: `https://${name}.example/manifest.json`, manifest: { id: name, name } },
      })
    const names = async () =>
      (await addons()).map((addon) => addon.mediaServer ?? new URL(addon.manifestUrl).hostname[0])
    const move = async (index: number, position: number) => {
      const { id } = (await addons())[index]!
      const url = `/v1/profiles/${sam}/addons/${id}`
      expect((await app.inject({ method: "PATCH", url, payload: { position } })).statusCode).toBe(204)
    }
    try {
      await install("a")
      await install("b")
      expect(await names()).toEqual(["a", "b", "plex"])
      await move(1, 0)
      expect(await names()).toEqual(["b", "a", "plex"])

      const answer = await configure(id, { listedFirst: true })
      expect(answer.json().servers).toMatchObject([{ listedFirst: true }])
      expect(await names()).toEqual(["plex", "b", "a"])
      await move(2, 1)
      expect(await names()).toEqual(["plex", "a", "b"])
      expect((await configure(id, { listedFirst: false }, kim)).statusCode).toBe(404)
    } finally {
      await database.db.delete(addonInstallations)
    }
  })

  it("leaves progress alone when told not to sync", async () => {
    const at = Math.floor(Date.now() / 1000) - 3600
    plex.states.set("owner:21", { viewCount: 1, lastViewedAt: at })
    const { id } = await connectPlex()
    await configure(id, { syncProgress: false })
    plex.states.set("owner:10", { viewOffset: 120_000, lastViewedAt: at })
    plex.states.delete("owner:21")
    await save("tt1748166:1:2", { mediaType: "series", mediaId: "tt1748166", season: 1, episode: 2, positionMs: 300_000 })
    await mediaServers.sync(sam, id)
    expect(await progress("tt1727587")).toBeUndefined()
    expect(plex.states.has("owner:22")).toBe(false)
    expect((await resource("stream/movie/tt1727587.json")).json().streams).toHaveLength(1)

    // Starts over like a first sync, so what was watched here meanwhile stays.
    await configure(id, { syncProgress: true })
    await vi.waitFor(async () =>
      expect(await progress("tt1727587")).toMatchObject({ positionMs: 120_000 }),
    )
    expect(await progress("tt1748166:1:1")).toMatchObject({ watched: true })
  })

  it("offers the qualities that suit a source", () => {
    const sizes = (...source: Parameters<typeof qualitiesOf>) =>
      qualitiesOf(...source).map(({ width, bitrate }) => `${width}@${bitrate / 1000}`)
    const all = ["1920@8000", "1280@3500", "854@1500", "640@700", "426@300"]
    expect(sizes(3840, 60_000_000)).toEqual(all)
    expect(sizes(1920)).toEqual(all)
    expect(sizes(1280, 2_000_000)).toEqual(["1280@2000", "854@1500", "640@700", "426@300"])
    // Never more than the source has, and no smaller picture for the same bitrate.
    expect(sizes(1920, 1_000_000)).toEqual(["1920@1000", "640@700", "426@300"])
    expect(sizes(321, 100_000)).toEqual(["320@300"])
    expect(sizes(3840, 60_000_000, 720)).toEqual(["1280@3500"])
    expect(sizes(1920, 500_000, 720)).toEqual(["1280@500"])
    expect(sizes(640, 5_000_000, 720)).toEqual(["640@700"])
  })

  it("brings what was watched on the server into the profile", async () => {
    const at = Math.floor(Date.now() / 1000) - 3600
    plex.states.set("owner:10", { viewOffset: 120_000, lastViewedAt: at })
    plex.states.set("owner:21", { viewCount: 1, lastViewedAt: at })
    plex.states.set("kid:22", { viewCount: 1, lastViewedAt: at })
    await connectPlex()
    expect(await progress("tt1727587")).toMatchObject({
      positionMs: 120_000,
      durationMs: 600_000,
      watched: false,
      continueWatching: true,
      updatedAt: new Date(at * 1000),
    })
    expect(await progress("tt1748166:1:1")).toMatchObject({
      mediaId: "tt1748166",
      videoTitle: "Earthfall",
      watched: true,
      continueWatching: true,
    })
    // Another Plex user's history stays theirs.
    expect(await progress("tt1748166:1:2")).toBeUndefined()
  })

  it("sends progress to the server and does not take it for news", async () => {
    const { id } = await connectPlex()
    await save("tt1727587", { positionMs: 200_000 })
    await vi.waitFor(() => expect(plex.states.get("owner:10")?.viewOffset).toBe(200_000))
    await save("tt1727587", { positionMs: 230_000 })
    await vi.waitFor(() => expect(plex.states.get("owner:10")?.viewOffset).toBe(230_000))
    await mediaServers.sync(sam, id)
    expect(await progress("tt1727587")).toMatchObject({ positionMs: 230_000, name: "Title" })

    await save("tt1748166:1:2", { mediaType: "series", mediaId: "tt1748166", season: 1, episode: 2, positionMs: 590_000 })
    await vi.waitFor(() => expect(plex.states.get("owner:22")?.viewCount).toBe(1))
    await app.inject({
      method: "PATCH",
      url: `/v1/profiles/${sam}/progress/${encodeURIComponent("tt1748166:1:2")}`,
      payload: { watched: false },
    })
    await vi.waitFor(() => expect(plex.states.has("owner:22")).toBe(false))
  })

  it("lets the latest change win, and follows an item marked unwatched", async () => {
    const at = Math.floor(Date.now() / 1000) - 3600
    plex.states.set("owner:21", { viewCount: 1, lastViewedAt: at })
    const { id } = await connectPlex()
    await database.db.insert(watchProgress).values({
      profileId: sam, videoId: "tt1727587", mediaType: "movie", mediaId: "tt1727587", name: "Sintel",
      positionMs: 400_000, durationMs: 600_000,
    })
    plex.states.set("owner:10", { viewOffset: 60_000, lastViewedAt: at })
    plex.states.delete("owner:21")
    await mediaServers.sync(sam, id)
    expect(await progress("tt1727587")).toMatchObject({ positionMs: 400_000 })
    expect(await progress("tt1748166:1:1")).toMatchObject({ watched: false, positionMs: 0 })

    plex.states.set("owner:10", { viewOffset: 450_000, lastViewedAt: Math.floor(Date.now() / 1000) + 5 })
    await mediaServers.sync(sam, id)
    expect(await progress("tt1727587")).toMatchObject({ positionMs: 450_000 })
  })

  it("ends On Hold when a title is played on the server, but not for old history", async () => {
    const mark = (title: string, mediaType: "movie" | "series") =>
      database.db.insert(libraryItems).values({
        profileId: sam, mediaId: title, mediaType, name: title, status: "on-hold",
      })
    const status = async (mediaId: string) =>
      (await database.db.select().from(libraryItems).where(eq(libraryItems.mediaId, mediaId)))[0]?.status
    await mark("tt1727587", "movie")
    await mark("tt1748166", "series")
    try {
      const now = Math.floor(Date.now() / 1000)
      plex.states.set("owner:21", { viewCount: 1, lastViewedAt: now - 3600 })
      const { id } = await connectPlex()
      expect(await progress("tt1748166:1:1")).toMatchObject({ watched: true })
      expect(await status("tt1748166")).toBe("on-hold")

      plex.states.set("owner:10", { viewOffset: 60_000, lastViewedAt: now + 5 })
      await mediaServers.sync(sam, id)
      expect(await status("tt1727587")).toBeNull()
      expect(await status("tt1748166")).toBe("on-hold")
    } finally {
      await database.db.delete(libraryItems)
    }
  })

  it("fails fast while the server is offline and catches up afterwards", async () => {
    const { id } = await connectPlex()
    let online = false
    let calls = 0
    const waiting = plex.fetch
    await app.close()
    await start(((input, init) => {
      calls += 1
      return online ? waiting(input, init) : Promise.reject(new TypeError("fetch failed"))
    }) as typeof fetch)

    const failed = await resource("stream/movie/tt1727587.json")
    expect(failed.statusCode).toBe(502)
    expect(failed.json().message).toBe("Plex could not be reached")
    const before = calls
    expect((await resource("stream/movie/tt1727587.json")).statusCode).toBe(502)
    expect(calls).toBe(before)
    // The libraries are still listed, so Home does not change.
    const { catalogs } = (await resource("manifest.json")).json()
    expect(catalogs).toHaveLength(2)
    const films = `catalog/${catalogs[0].type}/${catalogs[0].id}.json`
    expect((await resource(films)).json()).toEqual({ metas: [] })

    await save("tt1727587", { positionMs: 300_000 })
    await mediaServers.sync(sam, id)
    expect((await mediaServers.list(sam))[0]).toMatchObject({ lastError: "Plex could not be reached." })
    online = true
    await mediaServers.sync(sam, id)
    expect(plex.states.get("owner:10")?.viewOffset).toBe(300_000)
    expect((await mediaServers.list(sam))[0]).toMatchObject({ lastError: null })

    // What was loaded before stays, and titles the server never had are no error.
    online = false
    expect((await resource("stream/movie/tt1727587.json")).statusCode).toBe(502)
    expect((await resource("stream/movie/tt0000001.json")).json()).toEqual({ streams: [] })
    expect((await resource(films)).json().metas).toHaveLength(2)
  })

  it("disconnects without touching the server's library", async () => {
    plex.states.set("owner:10", { viewOffset: 120_000, lastViewedAt: 1_700_000_000 })
    plex.states.set("owner:11", { viewOffset: 60_000, lastViewedAt: 1_700_000_000 })
    const { id } = await connectPlex()
    const own = "plex-0123456789ab-11"
    await vi.waitFor(async () => expect(await progress(own)).toMatchObject({ positionMs: 60_000 }))
    const [addon] = await addons()
    plex.requests.length = 0
    const answer = await app.inject({ method: "DELETE", url: `/v1/profiles/${kim}/media-servers/${id}` })
    expect(answer.statusCode).toBe(204)
    expect(await addons()).toHaveLength(1)

    await app.inject({ method: "DELETE", url: `/v1/profiles/${sam}/media-servers/${id}` })
    expect(await addons()).toHaveLength(0)
    // Other add-ons can still play the first one.
    expect(await progress("tt1727587")).toMatchObject({ positionMs: 120_000 })
    expect(await progress(own)).toBeUndefined()
    expect((await app.inject(new URL(addon!.manifestUrl).pathname)).statusCode).toBe(404)
    await vi.waitFor(() => expect(plex.signedOut).toEqual(["account-owner"]))
    expect(plex.requests).toEqual(["DELETE /plextv/api/v2/users/signout"])
    expect(plex.states.get("owner:10")).toEqual({ viewOffset: 120_000, lastViewedAt: 1_700_000_000 })
  })

  it("signs in to Jellyfin and Emby the way each expects", async () => {
    const film = {
      Id: "f1",
      Type: "Movie",
      Name: "Sintel",
      ProviderIds: { Imdb: "tt1727587" },
      MediaSources: [
        {
          Id: "s1",
          Container: "mkv",
          SupportsTranscoding: true,
          MediaStreams: [
            { Type: "Video", Index: 0, Codec: "hevc", Width: 1920, Height: 800, BitRate: 9_000_000 },
            { Type: "Audio", Index: 1, Codec: "eac3", Channels: 6 },
            { Type: "Audio", Index: 7, Codec: "aac", Channels: 2 },
            { Type: "Subtitle", Index: 2, IsTextSubtitleStream: true, Language: "eng", DisplayTitle: 'The "best"' },
            { Type: "Subtitle", Index: 3, IsTextSubtitleStream: false, Language: "eng", Codec: "PGSSUB" },
            { Type: "Subtitle", Index: 4, IsExternal: true, Language: "fre", IsHearingImpaired: true },
            { Type: "Subtitle", Index: 5, IsTextSubtitleStream: false, Language: "ger", Codec: "dvd_subtitle" },
          ],
        },
      ],
    }
    let mayConvert = true
    const seen: Array<{ url: string; fields: string | null; authorization?: string; emby?: unknown }> = []
    const server = createServer((request, response) => {
      seen.push({
        url: `${request.method} ${request.url!.split("?")[0]}`,
        fields: new URL(request.url!, "http://localhost").searchParams.get("Fields"),
        authorization: request.headers.authorization,
        emby: request.headers["x-emby-token"],
      })
      let body = ""
      request.on("data", (chunk) => (body += chunk))
      request.on("end", () => {
        const path = request.url!.split("?")[0]!
        const wrong = path === "/jf/Users/AuthenticateByName" && JSON.parse(body).Pw !== "right"
        const answer = path.endsWith("/System/Info/Public")
          ? { Id: "abc", ServerName: "Den" }
          : path.endsWith("/AuthenticateByName")
            ? { AccessToken: "secret-token", User: { Id: "u1", Name: "Sam" } }
            : path.endsWith("/Users/u1/Items")
              ? { Items: path.startsWith("/jf") && request.url!.includes("ParentId") ? [film] : [] }
              : path.endsWith("/Users/u1/Items/f1")
                ? film
                : path.endsWith("/Views")
                  ? { Items: [{ Id: "lib", Name: "Films", CollectionType: "movies" }] }
                  : path.endsWith("/Users/u1")
                    ? { Policy: { EnableVideoPlaybackTranscoding: mayConvert } }
                  : { Items: [] }
        response.writeHead(wrong ? 401 : 200, { "content-type": "application/json" })
        response.end(JSON.stringify(answer))
      })
    })
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve))
    try {
      const address = `127.0.0.1:${(server.address() as { port: number }).port}/jf/web/index.html`
      const login = { kind: "jellyfin", address, username: "sam", password: "wrong" }
      expect((await post("", login)).json().message).toBe("Jellyfin rejected that user name or password")
      expect((await post("", { ...login, password: "right" })).json().servers).toMatchObject([
        { kind: "jellyfin", name: "Den", accountName: "Sam" },
      ])
      expect(seen.find(({ url }) => url === "GET /jf/Users/u1/Views")?.authorization).toMatch(
        /^MediaBrowser .*Token="secret-token"$/,
      )

      const { streams } = (await resource("stream/movie/tt1727587.json")).json()
      expect(streams.map(({ name }: { name: string }) => name)).toEqual(
        ["1080p", "Auto", "720p", "480p", "360p", "240p"].map((quality) => `Jellyfin ${quality}`),
      )
      const languages = async (agent: string) => {
        const { pathname } = new URL((await addons()).at(-1)!.manifestUrl)
        const url = pathname.replace("manifest.json", "stream/movie/tt1727587.json")
        const { streams } = (await app.inject({ url, headers: { "user-agent": agent } })).json()
        return streams
          .slice(0, 2)
          .map(({ subtitles }: { subtitles: Array<{ lang: string; url?: string }> }) =>
            subtitles.map(({ lang, url }) => (url ? lang : `${lang} image`)),
          )
      }
      // Only browsers miss what is inside the file, and Jellyfin's playlist has it.
      expect(await languages("libmpv")).toEqual([["fre"], ["fre", "eng image", "ger image"]])
      expect(await languages("Mozilla/5.0")).toEqual([
        ["eng", "fre", "eng image", "ger image"],
        ["fre", "eng image", "ger image"],
      ])
      expect(streams[0].subtitles).toMatchObject([{ lang: "fre", label: "SDH" }])
      // Another group each, so that the next episode keeps the choice.
      const groups = JSON.stringify(streams).match(/"bingeGroup":"[^"]+"/g)
      expect(new Set(groups).size).toBe(6)
      expect(streams[1].url).not.toContain("secret-token")
      const { pathname, search } = new URL(streams[1].url)
      const playlist = async (agent: string) =>
        (await app.inject({ url: pathname + search, headers: { "user-agent": agent } })).body
      const auto = await playlist("Browser")
      expect(auto.match(/RESOLUTION=\w+/g)).toEqual(
        ["1920x800", "1280x534", "854x356", "640x266", "426x178"].map((size) => `RESOLUTION=${size}`),
      )
      const videos = auto.split("\n").filter((line) => line.startsWith("http"))
      // The video comes from the server itself, and each quality has a session of its own.
      expect(videos[0]).toContain("/jf/Videos/f1/main.m3u8?MediaSourceId=s1&")
      expect(new Set(videos.map((url) => new URL(url).searchParams.get("PlaySessionId"))).size).toBe(5)
      expect(auto.match(/TYPE=SUBTITLES.*/g)).toEqual([
        expect.stringContaining(`NAME="The best",LANGUAGE="eng"`),
      ])
      expect((await playlist("libmpv")).match(/RESOLUTION=\w+/g)).toEqual(["RESOLUTION=1280x534"])
      for (const agent of ["Browser", "libmpv"]) {
        const fixed = await app.inject({
          url: streams[3].url.replace("http://conduit.test", ""),
          headers: { "user-agent": agent },
        })
        expect(fixed.body.match(/RESOLUTION=\w+/g)).toEqual(["RESOLUTION=854x356"])
        expect(fixed.body).toContain(`SegmentContainer=${agent === "libmpv" ? "mp4" : "ts"}`)
      }
      expect((await app.inject(`${pathname}?token=wrong`)).statusCode).toBe(404)

      // Images are drawn into the quality that plays.
      const [english, german] = streams[3].subtitles.slice(1)
      expect([english.lang, german.lang]).toEqual(["eng", "ger"])
      expect(JSON.stringify(english)).not.toContain("secret-token")
      const burned = (address: string) => app.inject(address.replace("http://conduit.test", ""))
      const { body } = await burned(`${german.burnIn}&audio=1`)
      expect(body.match(/RESOLUTION=\w+/g)).toEqual(["RESOLUTION=854x356"])
      expect(body).toContain("SubtitleStreamIndex=5&SubtitleMethod=Encode")
      expect(body).toContain("AudioStreamIndex=7")
      // A player would show a second one on top.
      expect(body).not.toContain("TYPE=SUBTITLES")
      expect((await burned(german.burnIn.replace("subtitle=5", "subtitle=1"))).statusCode).toBe(404)
      mayConvert = false
      const refused = await burned(german.burnIn)
      expect(refused.statusCode).toBe(400)
      expect(refused.json().message).toBe("Jellyfin does not let this account convert video")

      film.MediaSources[0]!.SupportsTranscoding = false
      // Jellyfin itself says it like this, for which the reason is the same.
      expect((await burned(german.burnIn)).json().message).toBe(refused.json().message)
      expect((await resource("stream/movie/tt1727587.json")).json().streams).toHaveLength(1)
      expect((await app.inject(pathname + search)).statusCode).toBe(404)

      seen.length = 0
      await post("", { ...login, kind: "emby", password: "right" })
      const views = seen.filter(({ url }) => url === "GET /jf/Users/u1/Views")
      // Jellyfin's first sync may still be running.
      expect(views.map(({ emby }) => emby)).toContain("secret-token")
      // Without this, Emby does not say when something was played.
      await expect.poll(() => seen.map(({ fields }) => fields)).toContain("UserDataLastPlayedDate")
      // Emby's playlist leaves them out, so every player gets them.
      film.MediaSources[0]!.SupportsTranscoding = true
      expect(await languages("libmpv")).toEqual([["fre"], ["eng", "fre", "eng image", "ger image"]])
      expect(JSON.stringify(warn.mock.calls)).not.toContain("secret-token")
    } finally {
      await new Promise((resolve) => server.close(resolve))
    }
  })
})
