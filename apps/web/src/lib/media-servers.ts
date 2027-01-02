import { useQuery } from "@tanstack/react-query"
import { api } from "./api"

export type MediaServerKind = "jellyfin" | "plex" | "emby" | "silo"

export const MEDIA_SERVER_NAMES: Record<MediaServerKind, string> = {
  jellyfin: "Jellyfin",
  plex: "Plex",
  emby: "Emby",
  silo: "Silo",
}

export interface MediaServer {
  id: string
  kind: MediaServerKind
  name: string
  accountName: string
  listedFirst: boolean
  syncProgress: boolean
  lastSyncedAt: string | null
  lastError: string | null
}

export interface PlexUser {
  id: string
  name: string
  hasPin: boolean
}

export interface PlexAddress {
  url: string
  where: "local" | "remote" | "relay"
  reachable: boolean
}

export interface PlexServer {
  id: string
  name: string
  addresses: PlexAddress[]
}

/** Each step of a Plex sign-in returns a new handle for the next one. Only the server can read it. */
export type PlexUsers =
  | { status: "pending" }
  | { status: "authorized"; handle: string; users: PlexUser[] }

interface ServerList {
  servers: MediaServer[]
}

/** Whether the first sync is still running. */
export function isFirstSync(server: MediaServer) {
  return server.syncProgress && !server.lastSyncedAt && !server.lastError
}

export function mediaServersQueryKey(profileId: string) {
  return ["media-servers", profileId] as const
}

const path = (profileId: string, rest = "") => `/v1/profiles/${profileId}/media-servers${rest}`

function post<T>(target: string, body?: object) {
  return api<T>(target, { method: "POST", body: body && JSON.stringify(body) })
}

/** The profile's servers. Polls while a first sync is still running. */
export function useMediaServers(profileId: string) {
  return useQuery({
    queryKey: mediaServersQueryKey(profileId),
    queryFn: () => api<ServerList>(path(profileId)).then((result) => result.servers),
    refetchInterval: (query) =>
      query.state.data?.some((server) => isFirstSync(server)) ? 3_000 : false,
  })
}

export function connectMediaServer(
  profileId: string,
  server: {
    kind: Exclude<MediaServerKind, "plex">
    address: string
    username: string
    password: string
  },
) {
  return post<ServerList>(path(profileId), server)
}

export function startPlexSignIn(profileId: string) {
  return post<{ code: string; url: string; handle: string }>(path(profileId, "/plex/code"))
}

export function loadPlexUsers(profileId: string, handle: string) {
  return post<PlexUsers>(path(profileId, "/plex/users"), { handle })
}

export function loadPlexServers(profileId: string, handle: string, userId: string, pin?: string) {
  return post<{ handle: string; servers: PlexServer[] }>(path(profileId, "/plex/servers"), {
    handle,
    userId,
    pin,
  })
}

export function connectPlex(profileId: string, handle: string, serverId: string, address: string) {
  return post<ServerList>(path(profileId, "/plex"), { handle, serverId, address })
}

export function syncMediaServer(profileId: string, id: string) {
  return post<ServerList>(path(profileId, `/${id}/sync`))
}

export function configureMediaServer(
  profileId: string,
  id: string,
  options: Partial<Pick<MediaServer, "listedFirst" | "syncProgress">>,
) {
  return api<ServerList>(path(profileId, `/${id}`), {
    method: "PATCH",
    body: JSON.stringify(options),
  })
}

export function disconnectMediaServer(profileId: string, id: string) {
  return api<void>(path(profileId, `/${id}`), { method: "DELETE" })
}

/** Tells a server's addresses apart without showing them, since they name its network. */
export function plexAddressLabel({ url, where }: PlexAddress) {
  if (where === "remote") return "Anywhere"
  if (where === "relay") return "Plex Relay, limited quality"
  return url.startsWith("https:") ? "Home network" : "Home network, without HTTPS"
}
