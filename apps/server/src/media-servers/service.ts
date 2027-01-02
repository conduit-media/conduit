import { timingSafeEqual } from "node:crypto"
import { and, eq } from "drizzle-orm"
import type { FastifyBaseLogger } from "fastify"
import type { Config } from "../config.js"
import { decryptSecret, encryptSecret, stableSecretHash } from "../crypto.js"
import type { Database } from "../db/index.js"
import { mediaServerConnections, type MediaServerKind } from "../db/schema.js"
import type { ProgressChange } from "../integrations/service.js"
import {
  addonResource,
  itemsFor,
  manifestFor,
  mediaIdOf,
  ownIdPrefix,
  parseResourcePath,
  posterFor,
} from "./addon.js"
import { LibraryCache, type Library } from "./library.js"
import { createMediaBrowser, signInMediaBrowser, type MediaBrowserKind } from "./mediabrowser.js"
import { createPlex, PlexAccount, plexAnswers, type PlexPin, type PlexUser } from "./plex.js"
import { applyServerChanges, dropUnfinished, type ServerChange } from "./progress.js"
import {
  MediaServerError,
  SERVER_NAMES,
  type Fetch,
  type MediaServer,
  type PlaylistOptions,
  type ServerCredentials,
  type ServerState,
  type StateChange,
} from "./server.js"

type Connection = typeof mediaServerConnections.$inferSelect

const SYNC_INTERVAL_MS = 2 * 60_000
/** Every this many syncs compare everything, which also finds what was marked unwatched. */
const FULL_SYNC_EVERY = 15
/** How long an unreachable server is left alone, so it does not hold up add-ons each time. */
const OFFLINE_MS = 30_000
const SIGN_IN_MS = 30 * 60_000
const MAX_PENDING = 1_000
/** Servers round positions. */
const POSITION_TOLERANCE_MS = 2_000
const LOOKUP_SIZE = 50

/** What is kept in memory for a connection. All of it can be lost. */
interface Live {
  client: MediaServer
  cache: LibraryCache
  offlineUntil: number
  /** Progress the server does not have yet, by video. Waits here while the server is offline. */
  pending: Map<string, { current: ProgressChange["current"]; change: StateChange }>
  /** What conduit itself last changed, by item, so a sync does not take it for news. */
  sent: Map<string, StateChange>
  /** The last of this connection's syncs and uploads. They run one after the other. */
  queue: Promise<unknown>
}

interface PlexSignIn {
  profileId: string
  expiresAt: number
  step: "pin" | "users" | "servers"
  deviceId: string
  pin?: PlexPin
  token?: string
  accountName?: string
}

/** Connects profiles to media servers, serves those as add-ons, and keeps progress in step. */
export class MediaServers {
  private readonly key: Buffer
  private readonly baseUrl: string
  private readonly plex: PlexAccount
  private readonly live = new Map<string, Live>()
  private timer?: NodeJS.Timeout
  private syncs = 0

  constructor(
    private readonly db: Database,
    config: Pick<Config, "addonEncryptionKey" | "authUrl">,
    private readonly log: Pick<FastifyBaseLogger, "warn">,
    private readonly fetchImpl: Fetch = fetch,
  ) {
    this.key = config.addonEncryptionKey
    this.baseUrl = config.authUrl.replace(/\/+$/, "")
    this.plex = new PlexAccount(fetchImpl)
  }

  start() {
    this.timer ??= setInterval(() => void this.syncAll(), SYNC_INTERVAL_MS)
    this.timer.unref()
  }

  stop() {
    clearInterval(this.timer)
    this.timer = undefined
  }

  async list(profileId: string) {
    return (await this.connections(profileId)).map((connection) => ({
      id: connection.id,
      kind: connection.kind,
      name: connection.name,
      accountName: connection.accountName,
      listedFirst: connection.listedFirst,
      syncProgress: connection.syncProgress,
      lastSyncedAt: connection.lastSyncedAt?.toISOString() ?? null,
      lastError: connection.lastError,
    }))
  }

  /** The profile's servers in the shape of installed add-ons. */
  async addons(profileId: string) {
    return (await this.connections(profileId)).map((connection) => {
      const manifest = manifestFor(connection)
      return {
        id: connection.id,
        manifestId: manifest.id,
        manifestUrl: `${this.baseUrl}/v1/media-addon/${this.accessKey(connection.id)}/manifest.json`,
        manifest,
        enabled: true,
        /** Tells apps that this is not an add-on to move, turn off, or uninstall. */
        mediaServer: connection.kind,
        listedFirst: connection.listedFirst,
      }
    })
  }

  async connect(
    profileId: string,
    kind: MediaBrowserKind,
    address: string,
    username: string,
    password: string,
  ) {
    const url = serverUrl(address)
    const signedIn = await signInMediaBrowser(this.fetchImpl, kind, url, username, password)
    await this.save(profileId, { kind, ...signedIn })
  }

  async startPlex(profileId: string) {
    const pin = await this.plex.startPin()
    return {
      code: pin.code,
      url: "https://plex.tv/link",
      handle: this.seal({ profileId, step: "pin", deviceId: pin.deviceId, pin }),
    }
  }

  /** The people to choose from once the code was entered. */
  async pollPlex(profileId: string, handle: string) {
    const { pin, deviceId } = this.open(profileId, "pin", handle)
    const token = await this.plex.pollPin(pin!)
    if (!token) return { status: "pending" as const }
    return {
      status: "authorized" as const,
      handle: this.seal({ profileId, step: "users", deviceId, token }),
      users: await this.plex.users(deviceId, token),
    }
  }

  async plexServers(profileId: string, handle: string, user: PlexUser["id"], pin?: string) {
    const { deviceId, token } = this.open(profileId, "users", handle)
    const person = (await this.plex.users(deviceId, token!)).find(({ id }) => id === user)
    if (!person) throw new MediaServerError(404, "That person is no longer in the Plex Home")
    const userToken = await this.plex.switchUser(deviceId, token!, user, pin)
    const servers = await this.plex.servers(deviceId, userToken)
    return {
      handle: this.seal({
        profileId,
        step: "servers",
        deviceId,
        token: userToken,
        accountName: person.name,
      }),
      servers: await Promise.all(
        servers.map(async ({ id, name, addresses }) => ({
          id,
          name,
          addresses: await Promise.all(
            addresses.map(async (address) => ({
              ...address,
              reachable: await plexAnswers(this.fetchImpl, address.url, id),
            })),
          ),
        })),
      ),
    }
  }

  async connectPlex(profileId: string, handle: string, serverId: string, address: string) {
    const { deviceId, token, accountName } = this.open(profileId, "servers", handle)
    const server = (await this.plex.servers(deviceId, token!)).find(({ id }) => id === serverId)
    // The server's token must not go anywhere that plex.tv does not list.
    if (!server?.addresses.some(({ url }) => url === address))
      throw new MediaServerError(404, "That Plex server is no longer available")
    if (!(await plexAnswers(this.fetchImpl, address, serverId)))
      throw new MediaServerError(0, "The conduit server cannot reach Plex at that address")
    await this.save(profileId, {
      kind: "plex",
      serverId,
      serverName: server.name,
      accountName: accountName!,
      credentials: {
        url: address,
        token: server.token,
        accountToken: token,
        userId: "",
        deviceId,
      },
    })
  }

  /** Forgets the server and its token. Nothing on the server changes. */
  async disconnect(profileId: string, id: string) {
    const [connection] = await this.db
      .delete(mediaServerConnections)
      .where(
        and(eq(mediaServerConnections.id, id), eq(mediaServerConnections.profileId, profileId)),
      )
      .returning()
    if (!connection) return false
    await dropUnfinished(this.db, profileId, ownIdPrefix(connection))
    const { client } = this.liveFor(connection)
    this.live.delete(id)
    void client.signOut().catch((error: unknown) => this.warn(connection, "sign-out", error))
    return true
  }

  async configure(
    profileId: string,
    id: string,
    options: Partial<Pick<Connection, "listedFirst" | "syncProgress">>,
  ) {
    const connection = (await this.connections(profileId)).find((candidate) => candidate.id === id)
    if (!connection) return false
    const live = this.liveFor(connection)
    if (options.syncProgress === false) live.pending.clear()
    await this.enqueue(live, () =>
      this.update(id, {
        ...options,
        // Syncing again later starts over, because what changed meanwhile is not known.
        ...(options.syncProgress === false ? { syncedStates: null, lastSyncedAt: null } : {}),
      }),
    )
    if (options.syncProgress && !connection.syncProgress) void this.syncConnection(connection, true)
    return true
  }

  /** Syncs one connection in full. The result is stored on it. */
  async sync(profileId: string, id: string) {
    const connection = (await this.connections(profileId)).find((candidate) => candidate.id === id)
    if (!connection) return false
    this.liveFor(connection).offlineUntil = 0
    await this.syncConnection(connection, true)
    return true
  }

  /** Answers an add-on request. The key in the address is all that grants access. */
  async resource(accessKey: string, path: string, browser = false) {
    const connection = await this.byAccessKey(accessKey)
    if (!connection) return undefined
    if (path === "manifest.json") return manifestFor(connection)
    const request = parseResourcePath(path)
    if (!request) return undefined
    const { client, cache } = this.liveFor(connection)
    return addonResource(
      {
        server: connection,
        client,
        cache,
        artwork: (item) => this.artworkUrl(connection.id, item),
        playlist: (item, source) => this.playlistUrl(connection.id, item, source),
        browser,
      },
      request,
    )
  }

  /** The playlist behind a converted stream. The signature is all that grants access. */
  async playlist(id: string, item: string, source: string, token: string, options: PlaylistOptions) {
    if (!sameText(token, this.signature("media-auto", id, item, source))) return undefined
    const [connection] = await this.db
      .select()
      .from(mediaServerConnections)
      .where(eq(mediaServerConnections.id, id))
    return connection && this.liveFor(connection).client.playlist?.(item, source, options)
  }

  /** Artwork for titles other add-ons do not know. Its address is saved with progress, so it cannot hold a token. */
  async artwork(id: string, itemId: string, signature: string) {
    if (!sameText(signature, this.signature("media-art", id, itemId))) return undefined
    const [connection] = await this.db
      .select()
      .from(mediaServerConnections)
      .where(eq(mediaServerConnections.id, id))
    return connection && this.liveFor(connection).client.image(itemId)
  }

  /** Reports a playback checkpoint or a watched toggle from the apps. */
  onProgress(profileId: string, { previous, current }: ProgressChange) {
    if (current.watched) {
      if (!previous?.watched) this.push(profileId, current, { watched: true })
      return
    }
    // Apps unmark by sending zero or the stored position. Other positions are a rewatch.
    if (
      previous?.watched &&
      (current.positionMs === 0 || current.positionMs === previous.positionMs)
    ) {
      this.push(profileId, current, { watched: false })
    } else if (current.durationMs > 0 && current.positionMs > 0) {
      const { positionMs, durationMs } = current
      this.push(profileId, current, { positionMs, durationMs, at: new Date() })
    }
  }

  onWatched(profileId: string, current: ProgressChange["current"], watched: boolean) {
    this.push(profileId, current, { watched })
  }

  private push(profileId: string, current: ProgressChange["current"], change: StateChange) {
    void this.connections(profileId)
      .then((connections) =>
        Promise.all(
          connections.filter(({ syncProgress }) => syncProgress).map((connection) => {
            const live = this.liveFor(connection)
            live.pending.delete(current.videoId)
            live.pending.set(current.videoId, { current, change })
            if (live.pending.size > MAX_PENDING)
              live.pending.delete(live.pending.keys().next().value!)
            return this.enqueue(live, () => this.upload(connection)).catch((error: unknown) =>
              this.warn(connection, "upload", error),
            )
          }),
        ),
      )
      .catch((error: unknown) => this.log.warn({ err: error }, "Media server upload failed"))
  }

  /** Sends waiting progress. What an offline server misses is sent at a later sync. */
  private async upload(connection: Connection) {
    const { client, cache, pending, sent } = this.liveFor(connection)
    if (!pending.size) return
    const library = await cache.get()
    for (const [videoId, waiting] of pending) {
      const { current, change } = waiting
      try {
        for (const item of await itemsOf(connection, library, cache, current)) {
          await client.change(item, change)
          sent.set(item, change)
        }
      } catch (error) {
        if (!(error instanceof MediaServerError) || error.temporary) throw error
        this.warn(connection, "upload", error)
      }
      // Playback may have moved on meanwhile.
      if (pending.get(videoId) === waiting) pending.delete(videoId)
    }
  }

  private async syncAll() {
    const all = this.syncs++ % FULL_SYNC_EVERY === 0
    const connections = await this.db
      .select()
      .from(mediaServerConnections)
      .catch((error: unknown) => {
        this.log.warn({ err: error }, "Media server sync failed")
        return []
      })
    // One slow server must not hold up the others.
    await Promise.all(connections.map((connection) => this.syncConnection(connection, all)))
  }

  private syncConnection(connection: Connection, all: boolean) {
    const live = this.liveFor(connection)
    return this.enqueue(live, async () => {
      // A sync that had to wait continues from what the one before it saved.
      const [fresh] = await this.db
        .select()
        .from(mediaServerConnections)
        .where(eq(mediaServerConnections.id, connection.id))
      if (!fresh) return
      try {
        if (all) await live.cache.load()
        if (fresh.syncProgress) {
          await this.upload(fresh)
          await this.download(fresh, all || !fresh.syncedStates)
        } else if (all) await this.update(fresh.id, { lastError: null })
      } catch (error) {
        this.warn(fresh, "sync", error)
        const message =
          error instanceof MediaServerError
            ? error.status === 401
              ? `${SERVER_NAMES[fresh.kind]} signed conduit out. Connect again.`
              : `${error.message}.`
            : "Sync failed."
        await this.update(fresh.id, { lastError: message })
      }
    }).catch((error: unknown) => this.warn(connection, "sync", error))
  }

  private async download(connection: Connection, all: boolean) {
    const { client, cache, sent } = this.liveFor(connection)
    const startedAt = new Date()
    const library = await cache.get()
    const previous = connection.syncedStates ?? {}
    const states = all ? {} : { ...previous }
    const changed: ServerState[] = []
    const look = (state: ServerState) => {
      const text = stateText(state)
      const before = previous[state.id]
      if (text === UNPLAYED) delete states[state.id]
      else states[state.id] = text
      if (text === (before ?? UNPLAYED)) return
      const own = isSame(state, sent.get(state.id))
      sent.delete(state.id)
      if (!own) changed.push(state)
    }
    const played = await client.played(all)
    for (const state of played) look(state)
    if (all) {
      const seen = new Set(played.map(({ id }) => id))
      const missing = Object.keys(previous).filter((id) => !seen.has(id))
      // Marked unwatched, or deleted. Deleting a file must not change what was watched.
      for (let start = 0; start < missing.length; start += LOOKUP_SIZE)
        for (const state of await client.states(missing.slice(start, start + LOOKUP_SIZE)))
          look(state)
    }

    const changes = changed.flatMap((state): ServerChange[] => {
      const title = library.byId.get(state.titleId)
      if (!title || (title.type === "series" && state.episode === undefined)) {
        // Added since the library was loaded. The next sync gets another try.
        delete states[state.id]
        return []
      }
      const mediaId = mediaIdOf(connection, title)
      return [
        {
          state,
          mediaType: title.type,
          mediaId,
          videoId: !title.imdb
            ? ownIdPrefix(connection) + state.id
            : title.type === "series"
              ? `${mediaId}:${state.season}:${state.episode}`
              : mediaId,
          name: title.name,
          poster: posterFor(title, (item) => this.artworkUrl(connection.id, item)),
        },
      ]
    })
    await applyServerChanges(this.db, connection.profileId, changes, connection.lastSyncedAt)
    await this.update(connection.id, {
      syncedStates: states,
      lastSyncedAt: startedAt,
      lastError: null,
    })
  }

  private async save(
    profileId: string,
    signedIn: {
      kind: MediaServerKind
      serverId: string
      serverName: string
      accountName: string
      credentials: ServerCredentials
    },
  ) {
    const values = {
      profileId,
      kind: signedIn.kind,
      serverId: signedIn.serverId,
      name: signedIn.serverName,
      accountName: signedIn.accountName,
      credentialsEncrypted: encryptSecret(JSON.stringify(signedIn.credentials), this.key),
      // Somebody else may have signed in, with other libraries and another history.
      libraries: [],
      syncedStates: null,
      lastSyncedAt: null,
      lastError: null,
    }
    const [connection] = await this.db
      .insert(mediaServerConnections)
      .values(values)
      .onConflictDoUpdate({
        target: [
          mediaServerConnections.profileId,
          mediaServerConnections.kind,
          mediaServerConnections.serverId,
        ],
        set: values,
      })
      .returning()
    this.live.delete(connection!.id)
    try {
      // Apps load the libraries right after this.
      await this.liveFor(connection!).cache.load()
    } catch (error) {
      this.warn(connection!, "library", error)
    }
    void this.syncConnection(connection!, true)
  }

  private connections(profileId: string): Promise<Connection[]> {
    return this.db
      .select()
      .from(mediaServerConnections)
      .where(eq(mediaServerConnections.profileId, profileId))
      .orderBy(mediaServerConnections.createdAt)
  }

  private async update(id: string, values: Partial<typeof mediaServerConnections.$inferInsert>) {
    await this.db
      .update(mediaServerConnections)
      .set(values)
      .where(eq(mediaServerConnections.id, id))
  }

  private liveFor(connection: Connection): Live {
    const saved = this.live.get(connection.id)
    if (saved) return saved
    const credentials = JSON.parse(
      decryptSecret(connection.credentialsEncrypted, this.key),
    ) as ServerCredentials
    /** Fails at once while the server is known to be offline. What is in memory still works then. */
    const reach: Fetch = async (...request) => {
      if (live.offlineUntil > Date.now()) throw new TypeError("offline")
      try {
        return await this.fetchImpl(...request)
      } catch (error) {
        live.offlineUntil = Date.now() + OFFLINE_MS
        throw error
      }
    }
    const client =
      connection.kind === "plex"
        ? createPlex(credentials, reach)
        : createMediaBrowser(connection.kind, credentials, reach)
    const live: Live = {
      client,
      cache: new LibraryCache(client, ({ libraries }) => this.update(connection.id, { libraries })),
      offlineUntil: 0,
      pending: new Map(),
      sent: new Map(),
      queue: Promise.resolve(),
    }
    this.live.set(connection.id, live)
    return live
  }

  private enqueue<T>(live: Live, task: () => Promise<T>): Promise<T> {
    const next = live.queue.then(task)
    live.queue = next.catch(() => undefined)
    return next
  }

  private accessKey(id: string) {
    const signature = stableSecretHash(`media-addon:${id}`, this.key).slice(0, 32)
    return `${id}-${signature}`
  }

  private async byAccessKey(accessKey: string) {
    const id = accessKey.slice(0, 36)
    if (!/^[\da-f-]{36}$/.test(id) || !sameText(accessKey, this.accessKey(id))) return undefined
    const [connection] = await this.db
      .select()
      .from(mediaServerConnections)
      .where(eq(mediaServerConnections.id, id))
    return connection
  }

  private signature(...parts: string[]) {
    return stableSecretHash(parts.join(":"), this.key).slice(0, 32)
  }

  private artworkUrl(id: string, itemId: string) {
    const signature = this.signature("media-art", id, itemId)
    return `${this.baseUrl}/v1/media-art/${id}/${encodeURIComponent(itemId)}/${signature}`
  }

  /** Apps save a source's address without its token. */
  private playlistUrl(id: string, item: string, source: string) {
    const token = this.signature("media-auto", id, item, source)
    const path = [id, item, source].map(encodeURIComponent).join("/")
    return `${this.baseUrl}/v1/media-auto/${path}.m3u8?token=${token}`
  }

  /** Keeps a sign-in's secrets with the app that started it, which cannot read them. */
  private seal(signIn: Omit<PlexSignIn, "expiresAt">) {
    return encryptSecret(
      JSON.stringify({ ...signIn, expiresAt: Date.now() + SIGN_IN_MS }),
      this.key,
    )
  }

  private open(profileId: string, step: PlexSignIn["step"], handle: string): PlexSignIn {
    let signIn: PlexSignIn | undefined
    try {
      signIn = JSON.parse(decryptSecret(handle, this.key)) as PlexSignIn
    } catch {
      // Handled below.
    }
    if (signIn?.profileId !== profileId || signIn.step !== step || signIn.expiresAt < Date.now())
      throw new MediaServerError(400, "The Plex sign-in expired. Connect again.")
    return signIn
  }

  private warn(connection: Connection, action: string, error: unknown) {
    const details = error instanceof MediaServerError ? { reason: error.message } : { err: error }
    this.log.warn({ mediaServer: connection.kind, ...details }, `Media server ${action} failed`)
  }
}

const UNPLAYED = "0:0"

function stateText({ watched, positionMs }: ServerState) {
  return `${Number(watched)}:${positionMs}`
}

function isSame(state: ServerState, change: StateChange | undefined) {
  if (!change) return false
  if ("watched" in change) return state.watched === change.watched && state.positionMs === 0
  return Math.abs(state.positionMs - change.positionMs) <= POSITION_TOLERANCE_MS
}

function itemsOf(
  connection: Connection,
  library: Library,
  cache: LibraryCache,
  { mediaType, mediaId, videoId, season, episode }: ProgressChange["current"],
) {
  // Apps can name an episode by another add-on's id, but always send its numbers.
  const numbered = mediaType === "series" && /^(tt|tmdb:)\d+$/.test(mediaId)
  if (numbered && (season == null || episode == null)) return Promise.resolve([])
  const id = numbered
    ? `${mediaId}:${season}:${episode}`
    : mediaType === "movie"
      ? mediaId
      : videoId
  return itemsFor(connection, library, cache, mediaType, id)
}

/** An address as somebody types it: the scheme may be missing, and a web page may be open. */
function serverUrl(address: string) {
  const text = address.trim()
  let url: URL | undefined
  try {
    url = new URL(/^https?:\/\//i.test(text) ? text : `http://${text}`)
  } catch {
    // Handled below.
  }
  if (!url || url.username || url.password)
    throw new MediaServerError(400, "Enter the address of the server, like http://192.168.1.20:8096")
  return `${url.origin}${url.pathname.replace(/\/web(\/.*)?$/, "").replace(/\/+$/, "")}`
}

function sameText(left: string, right: string) {
  const [a, b] = [Buffer.from(left), Buffer.from(right)]
  return a.length === b.length && timingSafeEqual(a, b)
}
