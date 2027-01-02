import { randomUUID } from "node:crypto"
import type { MediaServerKind } from "../db/schema.js"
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
  SERVER_NAMES,
  subtitleLabel,
  withQuery,
  type Fetch,
  type MediaServer,
  type ServerCredentials,
  type ServerEpisode,
  type ServerLibrary,
  type ServerSource,
  type ServerState,
  type ServerTitle,
} from "./server.js"

/** The servers that share Jellyfin's API. Emby is its origin, and Silo offers a compatible one. */
export type MediaBrowserKind = Exclude<MediaServerKind, "plex">

const TICKS_PER_MS = 10_000
/** What people watch. Jellyfin calls a home video just "Video". */
const TITLE_TYPES = "Movie,Series,Video,MusicVideo"
const PLAYED_TYPES = "Movie,Episode,Video,MusicVideo"
const SKIPPED_LIBRARIES = ["music", "books", "photos", "livetv", "playlists", "boxsets"]

const AUDIO_BITRATE = 128_000
const QUALITIES = [
  { height: 1080, width: 1920, bitrate: 8_000_000 },
  { height: 720, width: 1280, bitrate: 3_500_000 },
  { height: 480, width: 854, bitrate: 1_500_000 },
  { height: 360, width: 640, bitrate: 700_000 },
  { height: 240, width: 426, bitrate: 300_000 },
]
/** Suits most connections. */
const MPV_HEIGHT = 720

interface Item {
  ImageTags?: { Primary?: string }
  Id: string
  Name?: string
  Type?: string
  CollectionType?: string
  ProviderIds?: Record<string, string>
  Overview?: string
  Genres?: string[]
  ProductionYear?: number
  PremiereDate?: string
  RunTimeTicks?: number
  SeriesId?: string
  ParentIndexNumber?: number
  IndexNumber?: number
  IndexNumberEnd?: number
  UserData?: { PlaybackPositionTicks?: number; Played?: boolean; LastPlayedDate?: string }
  MediaSources?: Array<{
    Id: string
    Path?: string
    Name?: string
    Size?: number
    Container?: string
    SupportsTranscoding?: boolean
    MediaStreams?: Array<{
      Type: string
      Index: number
      Codec?: string
      Width?: number
      Height?: number
      BitRate?: number
      VideoRange?: string
      VideoRangeType?: string
      Channels?: number
      IsDefault?: boolean
      IsExternal?: boolean
      IsTextSubtitleStream?: boolean
      Language?: string
      DisplayTitle?: string
      Title?: string
      IsForced?: boolean
      IsHearingImpaired?: boolean
    }>
  }>
}

interface ItemPage {
  Items?: Item[]
}

function headers(kind: MediaBrowserKind, deviceId: string, token?: string): Record<string, string> {
  const client = [
    `Client="${CLIENT_NAME}"`,
    `Device="conduit server"`,
    `DeviceId="${deviceId}"`,
    `Version="${CLIENT_VERSION}"`,
    ...(token ? [`Token="${token}"`] : []),
  ].join(", ")
  return {
    accept: "application/json",
    "content-type": "application/json",
    ...(kind === "emby"
      ? { "x-emby-authorization": `Emby ${client}`, ...(token ? { "x-emby-token": token } : {}) }
      : { authorization: `MediaBrowser ${client}` }),
  }
}

/** Signs in with a user name and password. Only the token is kept. */
export async function signInMediaBrowser(
  fetchImpl: Fetch,
  kind: MediaBrowserKind,
  url: string,
  username: string,
  password: string,
) {
  const name = SERVER_NAMES[kind]
  const info = await sendJson<{ Id?: string; ServerName?: string }>(
    fetchImpl,
    name,
    `${url}/System/Info/Public`,
  )
  if (!info.Id) throw new MediaServerError(502, `There is no ${name} server at that address`)
  const deviceId = randomUUID()
  const session = await sendJson<{ AccessToken?: string; User?: { Id?: string; Name?: string } }>(
    fetchImpl,
    name,
    `${url}/Users/AuthenticateByName`,
    {
      method: "POST",
      headers: headers(kind, deviceId),
      body: JSON.stringify({ Username: username, Pw: password }),
    },
  ).catch((error: unknown) => {
    if (error instanceof MediaServerError && (error.status === 401 || error.status === 403))
      throw new MediaServerError(error.status, `${name} rejected that user name or password`)
    throw error
  })
  if (!session.AccessToken || !session.User?.Id)
    throw new MediaServerError(502, `${name} did not finish the sign-in`)
  const credentials: ServerCredentials = {
    url,
    token: session.AccessToken,
    userId: session.User.Id,
    deviceId,
  }
  return {
    serverId: info.Id,
    serverName: info.ServerName || name,
    accountName: session.User.Name || username,
    credentials,
  }
}

export function createMediaBrowser(
  kind: MediaBrowserKind,
  { url, token, userId, deviceId }: ServerCredentials,
  fetchImpl: Fetch,
): MediaServer {
  const name = SERVER_NAMES[kind]
  const user = `/Users/${encodeURIComponent(userId)}`
  const auth = headers(kind, deviceId, token)
  const get = <T>(path: string, query: Record<string, string | number | undefined> = {}) =>
    sendJson<T>(fetchImpl, name, withQuery(`${url}${path}`, query), { headers: auth })
  const post = async (path: string, body?: unknown, method = "POST") => {
    const response = await send(fetchImpl, name, `${url}${path}`, {
      method,
      headers: auth,
      body: body === undefined ? undefined : JSON.stringify(body),
    })
    await response.body?.cancel()
  }
  /** Emby leaves this date out of lists unless asked. */
  const stateFields = kind === "emby" ? "UserDataLastPlayedDate" : undefined
  /** Players cannot send headers everywhere, so files carry the token in their address. */
  const fileUrl = (path: string, query: Record<string, string> = {}) =>
    withQuery(`${url}${path}`, { ...query, [kind === "jellyfin" ? "ApiKey" : "api_key"]: token })

  async function pages(
    query: Record<string, string | number | undefined>,
    wanted: (items: Item[]) => boolean = () => true,
  ) {
    const items: Item[] = []
    for (;;) {
      const page = await get<ItemPage>(`${user}/Items`, {
        Recursive: "true",
        EnableImageTypes: "Primary",
        EnableTotalRecordCount: "false",
        ...query,
        StartIndex: items.length,
        Limit: PAGE_SIZE,
      })
      const received = page.Items ?? []
      items.push(...received)
      if (received.length < PAGE_SIZE || !wanted(received)) return items
    }
  }

  return {
    async library() {
      const views = (await get<ItemPage>(`${user}/Views`)).Items ?? []
      const libraries: ServerLibrary[] = []
      const titles: ServerTitle[] = []
      for (const view of views) {
        if (SKIPPED_LIBRARIES.includes(view.CollectionType ?? "")) continue
        const items = await pages({
          ParentId: view.Id,
          IncludeItemTypes: TITLE_TYPES,
          Fields: "ProviderIds,Overview,Genres,ProductionYear",
          EnableUserData: "false",
          SortBy: "DateCreated,SortName",
          SortOrder: "Descending",
        })
        const found = items.map((item) => title(item, view.Id))
        titles.push(...found)
        libraries.push({
          id: view.Id,
          name: view.Name ?? name,
          types: [...new Set(found.map((item) => item.type))].sort(),
        })
      }
      return { libraries, titles }
    },

    async episodes(seriesId) {
      const page = await get<ItemPage>(`/Shows/${encodeURIComponent(seriesId)}/Episodes`, {
        userId,
        Fields: "Overview",
        EnableImageTypes: "Primary",
        EnableUserData: "false",
      })
      return (page.Items ?? []).map(
        (item, index): ServerEpisode => ({
          id: item.Id,
          season: item.ParentIndexNumber ?? 1,
          episode: item.IndexNumber ?? index + 1,
          lastEpisode: item.IndexNumberEnd,
          name: item.Name ?? "",
          overview: item.Overview,
          released: item.PremiereDate,
          hasImage: Boolean(item.ImageTags?.Primary),
        }),
      )
    },

    async sources(itemId) {
      const item = await get<Item>(`${user}/Items/${encodeURIComponent(itemId)}`)
      return (item.MediaSources ?? []).map((source): ServerSource => {
        const streams = source.MediaStreams ?? []
        const video = streams.find((stream) => stream.Type === "Video")
        const audio = streams.filter((stream) => stream.Type === "Audio")
        const mainAudio = audio.find((stream) => stream.IsDefault) ?? audio[0]
        const range = video?.VideoRangeType ?? video?.VideoRange
        const path = `/Videos/${encodeURIComponent(itemId)}`
        return {
          // Not tried with Silo yet.
          converted:
            kind !== "silo" && source.SupportsTranscoding && video?.Width && video.Height
              ? {
                  id: source.Id,
                  qualities: QUALITIES.filter(({ width }) => width < video.Width!),
                }
              : undefined,
          url: fileUrl(`${path}/stream${source.Container && /^\w+$/.test(source.Container) ? `.${source.Container}` : ""}`, {
            static: "true",
            mediaSourceId: source.Id,
          }),
          filename: fileName(source.Path) ?? source.Name,
          size: source.Size,
          width: video?.Width,
          height: video?.Height,
          details: [
            video?.Codec?.toUpperCase(),
            range && !["SDR", "Unknown"].includes(range) ? range : undefined,
            [mainAudio?.Codec?.toUpperCase(), channels(mainAudio?.Channels)]
              .filter(Boolean)
              .join(" "),
          ].filter((detail): detail is string => Boolean(detail)),
          subtitles: streams
            .filter((stream) => stream.Type === "Subtitle")
            .map((stream) => {
              const format = ["ass", "ssa", "vtt"].includes(stream.Codec ?? "") ? stream.Codec : "srt"
              const image = stream.IsTextSubtitleStream === false
              return {
                id: `${source.Id}-${stream.Index}`,
                ...(image
                  ? { burnIn: stream.Index, unknownToBrowsers: !/pgs/i.test(stream.Codec ?? "") }
                  : {
                      url: fileUrl(
                        `${path}/${encodeURIComponent(source.Id)}/Subtitles/${stream.Index}/0/Stream.${format}`,
                      ),
                    }),
                language: stream.Language,
                label: subtitleLabel(stream.Title, stream.IsForced, stream.IsHearingImpaired),
                embedded: !stream.IsExternal,
              }
            }),
        }
      })
    },

    async playlist(itemId, sourceId, { mpv, height, subtitle, audio }) {
      const item = await get<Item>(`${user}/Items/${encodeURIComponent(itemId)}`)
      const source = item.MediaSources?.find(({ Id }) => Id === sourceId)
      const streams = source?.MediaStreams ?? []
      const video = streams.find((stream) => stream.Type === "Video")
      if (!source || !video?.Width || !video.Height) return undefined
      if (subtitle !== undefined) {
        if (!streams.some(({ Type, Index }) => Type === "Subtitle" && Index === subtitle)) return undefined
        // Without this right, the server plays the video without the subtitles and does not say so.
        const { Policy } = await get<{ Policy?: { EnableVideoPlaybackTranscoding?: boolean } }>(user)
        if (Policy?.EnableVideoPlaybackTranscoding === false)
          throw new MediaServerError(403, `${name} does not let this account convert video`)
      }
      if (!source.SupportsTranscoding) return undefined
      const audioTracks = streams.filter((stream) => stream.Type === "Audio")
      const hasAudio = audioTracks.length > 0
      const audioIndex = audio === undefined ? undefined : audioTracks[audio]?.Index
      const session = randomUUID()
      const path = `/Videos/${encodeURIComponent(itemId)}`
      // Apps get subtitle files on their own, but these are only inside the original. Emby has no
      // such playlists.
      const subtitles = streams
        .filter((stream) => kind === "jellyfin" && stream.Type === "Subtitle" && !stream.IsExternal)
        // With one in the picture, players would show a second.
        .filter(() => subtitle === undefined)
        .filter((stream) => stream.IsTextSubtitleStream)
        .map(({ Index, DisplayTitle = "", Language }) => {
          const label = DisplayTitle.replaceAll(/["\r\n]/g, "") || `Subtitles ${Index}`
          const language = /^[\w-]+$/.test(Language ?? "") ? `LANGUAGE="${Language}",` : ""
          const address = fileUrl(
            `${path}/${encodeURIComponent(sourceId)}/Subtitles/${Index}/subtitles.m3u8`,
            { SegmentLength: "30" },
          )
          return `#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="${label}",${language}DEFAULT=NO,AUTOSELECT=NO,URI="${address}"`
        })
      const only = height ?? (mpv ? MPV_HEIGHT : undefined)
      const variants = qualitiesOf(video.Width, video.BitRate, only).flatMap(
        ({ width, bitrate }) => [
          `#EXT-X-STREAM-INF:BANDWIDTH=${bitrate + AUDIO_BITRATE},` +
            `RESOLUTION=${width}x${Math.round((width * video.Height!) / video.Width! / 2) * 2},` +
            `CODECS="avc1.640028${hasAudio ? ",mp4a.40.2" : ""}"` +
            (subtitles.length ? `,SUBTITLES="subs"` : ""),
          fileUrl(`${path}/main.m3u8`, {
            MediaSourceId: sourceId,
            DeviceId: session,
            // With a shared one, the server keeps sending the quality it started with.
            PlaySessionId: `${session}-${width}`,
            VideoCodec: "h264",
            AudioCodec: "aac",
            VideoBitrate: String(bitrate),
            AudioBitrate: String(AUDIO_BITRATE),
            MaxAudioChannels: "2",
            MaxWidth: String(width),
            // The timestamps of Jellyfin's "ts" start at 10 seconds. mpv corrects that for the video but
            // not for the subtitles, which would be early.
            SegmentContainer: mpv && kind === "jellyfin" ? "mp4" : "ts",
            SegmentLength: "6",
            // Copied video is cut elsewhere than converted video, which makes switching jump.
            AllowVideoStreamCopy: "false",
            AllowAudioStreamCopy: "false",
            ...(audioIndex !== undefined && { AudioStreamIndex: String(audioIndex) }),
            ...(subtitle !== undefined && {
              SubtitleStreamIndex: String(subtitle),
              SubtitleMethod: "Encode",
            }),
          }),
        ],
      )
      return ["#EXTM3U", "#EXT-X-INDEPENDENT-SEGMENTS", ...subtitles, ...variants, ""].join("\n")
    },

    async played(all) {
      const query = {
        IncludeItemTypes: PLAYED_TYPES,
        SortBy: "DatePlayed",
        SortOrder: "Descending",
        Fields: stateFields,
      }
      const items = all
        ? await pages(query, (page) => hasState(page.at(-1)!))
        : ((
            await get<ItemPage>(`${user}/Items`, {
              Recursive: "true",
              EnableImages: "false",
              ...query,
              Limit: RECENT_SIZE,
            })
          ).Items ?? [])
      return items.filter(hasState).map(state)
    },

    async states(itemIds) {
      const page = await get<ItemPage>(`${user}/Items`, {
        Ids: itemIds.join(","),
        Fields: stateFields,
      })
      return (page.Items ?? []).map(state)
    },

    async change(itemId, change) {
      const item = encodeURIComponent(itemId)
      if ("watched" in change)
        return post(`${user}/PlayedItems/${item}`, undefined, change.watched ? "POST" : "DELETE")
      await post(`${user}/Items/${item}/UserData`, {
        PlaybackPositionTicks: Math.round(change.positionMs) * TICKS_PER_MS,
        LastPlayedDate: change.at.toISOString(),
      })
    },

    image(itemId) {
      const path = `${url}/Items/${encodeURIComponent(itemId)}/Images/Primary`
      return send(fetchImpl, name, withQuery(path, { maxHeight: 600 }), { headers: auth })
    },

    signOut: () => post("/Sessions/Logout"),
  }
}

/** The qualities worth converting to, best first, or the one of a height. None is larger than the source. */
export function qualitiesOf(sourceWidth: number, sourceBitrate = Infinity, height?: number) {
  const lowest = QUALITIES.at(-1)!.bitrate
  const sizes = QUALITIES.map(({ width, bitrate, height }) => ({
    height,
    width: Math.min(width, sourceWidth - (sourceWidth % 2)),
    bitrate: Math.min(bitrate, Math.max(sourceBitrate, lowest)),
  })).filter(({ width }, index, all) => width !== all[index + 1]?.width)
  if (height) return [sizes.find((size) => size.height <= height) ?? sizes.at(-1)!]
  return sizes.filter(({ bitrate }, index) => bitrate !== sizes[index - 1]?.bitrate)
}

function title(item: Item, libraryId: string): ServerTitle {
  const ids = Object.fromEntries(
    Object.entries(item.ProviderIds ?? {}).map(([key, value]) => [key.toLowerCase(), value]),
  )
  return {
    id: item.Id,
    type: item.Type === "Series" ? "series" : "movie",
    libraryId,
    name: item.Name ?? "Untitled",
    imdb: /^tt\d+$/.test(ids.imdb ?? "") ? ids.imdb : undefined,
    tmdb: /^\d+$/.test(ids.tmdb ?? "") ? ids.tmdb : undefined,
    year: item.ProductionYear,
    overview: item.Overview,
    genres: item.Genres,
    runtimeMinutes: item.RunTimeTicks
      ? Math.round(item.RunTimeTicks / TICKS_PER_MS / 60_000)
      : undefined,
    hasImage: Boolean(item.ImageTags?.Primary),
  }
}

function hasState({ UserData: data }: Item) {
  return Boolean(data?.Played || data?.PlaybackPositionTicks || data?.LastPlayedDate)
}

function state(item: Item): ServerState {
  const data = item.UserData
  return {
    id: item.Id,
    titleId: item.SeriesId ?? item.Id,
    season: item.Type === "Episode" ? (item.ParentIndexNumber ?? 1) : undefined,
    episode: item.Type === "Episode" ? item.IndexNumber : undefined,
    name: item.Name,
    positionMs: Math.round((data?.PlaybackPositionTicks ?? 0) / TICKS_PER_MS),
    durationMs: Math.round((item.RunTimeTicks ?? 0) / TICKS_PER_MS),
    watched: data?.Played ?? false,
    at: data?.LastPlayedDate ? new Date(data.LastPlayedDate) : undefined,
  }
}
