import type { MediaServerKind } from "../db/schema.js"
import type { Library, LibraryCache } from "./library.js"
import {
  SERVER_NAMES,
  type MediaServer,
  type ServerLibrary,
  type ServerSource,
  type ServerTitle,
} from "./server.js"

/**
 * Presents a media server as a Stremio add-on, which every conduit app can already browse, search,
 * and play from. Streams point at the media server itself.
 */

const PAGE_SIZE = 100
/** The best converted quality, which stands in for the original file. */
const BURN_IN_HEIGHT = 1080

export interface AddonServer {
  kind: MediaServerKind
  serverId: string
  name: string
  libraries: ServerLibrary[]
}

/** Where a title that only the media server knows gets its id. Two servers never share one. */
export function ownIdPrefix({ kind, serverId }: Pick<AddonServer, "kind" | "serverId">) {
  return `${kind}-${serverId.replaceAll(/[^\w]/g, "").slice(0, 12)}-`
}

/** The id the apps know a title by: the IMDb id most add-ons use, or else the server's own. */
export function mediaIdOf(server: Pick<AddonServer, "kind" | "serverId">, title: ServerTitle) {
  return title.imdb ?? ownIdPrefix(server) + title.id
}

export function serverLabel({ kind, name }: Pick<AddonServer, "kind" | "name">) {
  const product = SERVER_NAMES[kind]
  return name.toLowerCase().includes(product.toLowerCase()) ? name : `${product} · ${name}`
}

export function manifestFor(server: AddonServer) {
  const own = ownIdPrefix(server)
  const types = ["movie", "series"]
  const playable = { types, idPrefixes: ["tt", "tmdb:", own] }
  return {
    id: `media-server.${own.slice(0, -1)}`,
    version: "1.0.0",
    name: serverLabel(server),
    description: `Your ${SERVER_NAMES[server.kind]} libraries`,
    resources: [
      "catalog",
      // Other add-ons describe titles with an IMDb id better, with every episode of a show.
      { name: "meta", types, idPrefixes: [own] },
      { name: "stream", ...playable },
      { name: "subtitles", ...playable },
    ],
    types,
    catalogs: server.libraries.flatMap((library) =>
      library.types.map((type) => ({
        id: library.id,
        type,
        name: library.name,
        extra: [{ name: "search" }, { name: "skip" }],
      })),
    ),
  }
}

/** Splits "catalog/movie/12/search=a%20b&skip=100.json" into its parts. */
export function parseResourcePath(path: string) {
  const [resource, type, id, extra] = path.replace(/\.json$/, "").split("/")
  if (!resource || !type || !id) return undefined
  try {
    return {
      resource,
      type: decodeURIComponent(type),
      id: decodeURIComponent(id),
      extra: new URLSearchParams(extra ?? ""),
    }
  } catch {
    return undefined
  }
}

export interface ResourceContext {
  server: AddonServer
  client: MediaServer
  cache: LibraryCache
  /** An address for artwork that gives nothing else away. */
  artwork: (itemId: string) => string
  /** The address of a playlist with lower qualities. */
  playlist: (itemId: string, sourceId: string) => string
  /** Browsers do not show the subtitles inside a video file. */
  browser: boolean
}

/** Answers an add-on request, or undefined when there is no such resource. */
export async function addonResource(
  context: ResourceContext,
  request: NonNullable<ReturnType<typeof parseResourcePath>>,
) {
  const { type, id, extra } = request
  switch (request.resource) {
    case "catalog": {
      // An offline server must not put an error on Home.
      const library = await context.cache.get().catch(() => undefined)
      if (!library) return { metas: [] }
      const titles = library.titles.filter((title) => title.libraryId === id && title.type === type)
      const query = extra.get("search")
      const skip = Math.max(0, Number(extra.get("skip")) || 0)
      const found = query ? search(titles, query) : titles
      return { metas: found.slice(skip, skip + PAGE_SIZE).map((title) => preview(context, title)) }
    }
    case "meta": {
      const meta = await metaFor(context, type, id)
      return meta && { meta }
    }
    case "stream": {
      const sources = await sourcesFor(context, type, id)
      return {
        streams: sources.flatMap(({ item, ...source }) => {
          const playlist = source.converted && context.playlist(item, source.converted.id)
          return [
            stream(context.server, source, context.browser, playlist),
            ...(playlist
              ? convertedStreams(
                  context.server,
                  // Only a title with several files needs to say which one this is.
                  sources.length > 1 ? source : { ...source, filename: undefined },
                  playlist,
                )
              : []),
          ]
        }),
      }
    }
    case "subtitles": {
      const sources = await sourcesFor(context, type, id)
      return {
        subtitles: sources.flatMap((source) => subtitlesOf(source, false)),
      }
    }
  }
}

/** The server's items behind an id from any add-on. */
export async function itemsFor(
  server: Pick<AddonServer, "kind" | "serverId">,
  library: Library,
  cache: LibraryCache,
  type: string,
  videoId: string,
): Promise<string[]> {
  const own = ownIdPrefix(server)
  if (videoId.startsWith(own)) return [videoId.slice(own.length)]
  const match = /^(tt\d+|tmdb:\d+)(?::(\d+):(\d+))?$/.exec(videoId)
  const titles = match && library.byExternalId.get(`${type}:${match[1]}`)
  if (!titles) return []
  if (type !== "series") return titles.map((title) => title.id)
  if (match[2] === undefined) return []
  return cache.episodeItems(titles, Number(match[2]), Number(match[3]))
}

async function sourcesFor({ server, client, cache }: ResourceContext, type: string, id: string) {
  const items = await itemsFor(server, await cache.get(), cache, type, id)
  const sources = items.map(async (item) =>
    (await client.sources(item)).map((source) => ({ ...source, item })),
  )
  return (await Promise.all(sources)).flat()
}

async function metaFor(context: ResourceContext, type: string, id: string) {
  const { server, cache } = context
  const own = ownIdPrefix(server)
  const title = id.startsWith(own) && (await cache.get()).byId.get(id.slice(own.length))
  if (!title || title.type !== type) return undefined
  const meta = { ...preview(context, title), id }
  if (type === "movie") return meta
  const episodes = await cache.episodes(title.id)
  return {
    ...meta,
    videos: episodes.map((episode) => ({
      id: own + episode.id,
      title: episode.name || `Episode ${episode.episode}`,
      season: episode.season,
      episode: episode.episode,
      overview: episode.overview,
      released: episode.released,
      thumbnail: episode.hasImage ? context.artwork(episode.id) : undefined,
    })),
  }
}

export function posterFor(title: ServerTitle, artwork: (itemId: string) => string) {
  if (title.imdb) return `https://images.metahub.space/poster/medium/${title.imdb}/img`
  return title.hasImage ? artwork(title.id) : undefined
}

function preview({ server, artwork }: ResourceContext, title: ServerTitle) {
  return {
    id: mediaIdOf(server, title),
    type: title.type,
    name: title.name,
    poster: posterFor(title, artwork),
    description: title.overview,
    releaseInfo: title.year === undefined ? undefined : String(title.year),
    genres: title.genres,
    runtime: title.runtimeMinutes ? `${title.runtimeMinutes} min` : undefined,
  }
}

/** Titles with every word of the query, best matches first. */
function search(titles: ServerTitle[], query: string) {
  const wanted = plain(query)
  const words = wanted.split(" ").filter(Boolean)
  if (!words.length) return []
  return titles
    .map((title) => ({ title, name: plain(title.name) }))
    .filter(({ name }) => words.every((word) => name.includes(word)))
    .sort((a, b) => Number(b.name.startsWith(wanted)) - Number(a.name.startsWith(wanted)))
    .map(({ title }) => title)
}

function plain(text: string) {
  return text
    .normalize("NFKD")
    .replaceAll(/\p{Mark}/gu, "")
    .toLowerCase()
    .replaceAll(/[^\p{Letter}\p{Number}]+/gu, " ")
    .trim()
}

/** The embedded ones only for a player that cannot find them in the video. */
function subtitlesOf({ subtitles }: ServerSource, withEmbedded: boolean) {
  return subtitles
    .filter(({ url }) => url)
    .filter(({ embedded }) => withEmbedded || !embedded)
    .map(({ id, url, language, label, embedded }) => ({
      id,
      url,
      lang: language ?? "und",
      label,
      // Lets a browser that does find them in the video skip these.
      ...(embedded && { embedded }),
    }))
}

/**
 * Subtitles made of images, which no player can load on their own. Instead of a file they have the
 * address of a playlist with them in the picture, so apps that do not know it leave them out.
 */
function burnInSubtitles({ subtitles }: ServerSource, playlist: string, original?: { browser: boolean }) {
  return subtitles
    .filter(({ burnIn }) => burnIn !== undefined)
    // Apps show the ones inside the original themselves. A browser may find some of them, too.
    .filter(({ embedded }) => !original || original.browser || !embedded)
    .map(({ id, burnIn, language, label, embedded, unknownToBrowsers }) => ({
      id,
      burnIn: `${playlist}&subtitle=${burnIn}`,
      lang: language ?? "und",
      label,
      ...(original && embedded && !unknownToBrowsers && { embedded }),
    }))
}

function stream(server: AddonServer, source: ServerSource, browser: boolean, playlist?: string) {
  const facts = ["Full quality", ...source.details, source.size && fileSize(source.size)].filter(Boolean)
  return {
    name: [SERVER_NAMES[server.kind], label(resolution(source))].filter(Boolean).join(" "),
    description: [facts.join(" · "), source.filename].filter(Boolean).join("\n"),
    url: source.url,
    subtitles: [
      ...subtitlesOf(source, browser),
      ...(playlist ? burnInSubtitles(source, `${playlist}&quality=${BURN_IN_HEIGHT}`, { browser }) : []),
    ],
    behaviorHints: {
      // Keeps the next episode on this server.
      bingeGroup: ownIdPrefix(server).slice(0, -1),
      filename: source.filename,
      videoSize: source.size,
    },
  }
}

/** The same video, converted by the server to what the connection can carry or to a fixed quality. */
function convertedStreams(server: AddonServer, source: ServerSource, url: string) {
  const converted = (quality: string, description: string, address: string) => ({
    name: `${SERVER_NAMES[server.kind]} ${quality}`,
    description: [description, source.filename].filter(Boolean).join("\n"),
    url: address,
    // Jellyfin's playlist has the embedded ones. Emby leaves them out.
    subtitles: [
      ...subtitlesOf(source, server.kind === "emby"),
      ...burnInSubtitles(source, address),
    ],
    // Of its own, so that the next episode keeps the choice.
    behaviorHints: { bingeGroup: ownIdPrefix(server) + quality.toLowerCase() },
  })
  const original = resolution(source) ?? 0
  return [
    converted("Auto", "Adjusts to your connection", url),
    ...source
      .converted!.qualities.filter(({ height }) => height < original)
      .map(({ height, bitrate }) =>
        converted(`${height}p`, `Converted · ${bitrate / 1e6} Mbps`, `${url}&quality=${height}`),
      ),
  ]
}

function label(height?: number) {
  return height ? `${height}p` : undefined
}

/** Wide films are less tall than their class, so the width counts too. */
function resolution({ width = 0, height = 0 }: ServerSource) {
  const classes = [
    [3200, 1800, 2160],
    [2200, 1300, 1440],
    [1700, 900, 1080],
    [1100, 650, 720],
    [1, 1, 480],
  ] as const
  return classes.find(([minWidth, minHeight]) => width >= minWidth || height >= minHeight)?.[2]
}

function fileSize(bytes: number) {
  return bytes >= 1e9 ? `${(bytes / 1e9).toFixed(1)} GB` : `${Math.max(1, Math.round(bytes / 1e6))} MB`
}
