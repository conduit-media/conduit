import { Type } from "@sinclair/typebox"
import type { FastifyInstance, FastifyReply, FastifyRequest } from "fastify"
import type { MediaBrowserKind } from "../media-servers/mediabrowser.js"
import { MediaServerError } from "../media-servers/server.js"
import type { RouteContext } from "./context.js"
import { canAccessProfile, consumeRateLimit, requireUser } from "./helpers.js"

const profileParams = Type.Object({ profileId: Type.String({ format: "uuid" }) })
const serverParams = Type.Object({
  profileId: Type.String({ format: "uuid" }),
  serverId: Type.String({ format: "uuid" }),
})
const text = (maxLength: number, minLength = 1) => Type.String({ minLength, maxLength })
const handle = text(8_192)

const MAX_IMAGE_BYTES = 10 * 1024 * 1024

/** Connect, sync, and disconnect media servers per profile, and serve them to the apps as add-ons. */
export function registerMediaServerRoutes(app: FastifyInstance, context: RouteContext) {
  const { auth, db, mediaServers } = context
  if (!mediaServers) return

  /** The profile in the address, or undefined after answering that it is off limits. */
  async function allowedProfile(request: FastifyRequest, reply: FastifyReply) {
    const user = await requireUser(request, reply, auth)
    if (!user) return
    const { profileId } = request.params as { profileId: string }
    if (!(await canAccessProfile(db, user.id, profileId))) {
      reply.forbidden()
      return
    }
    // Signing in makes this server send requests to an address of the user's choice.
    if (request.method === "POST" && !(await consumeRateLimit(db, `media-server:${user.id}`, 300, 10 * 60_000))) {
      reply.tooManyRequests("Too many attempts. Try again in a few minutes.")
      return
    }
    return profileId
  }

  app.get(
    "/v1/profiles/:profileId/media-servers",
    { schema: { params: profileParams } },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      return { servers: await mediaServers.list(profileId) }
    },
  )

  app.post(
    "/v1/profiles/:profileId/media-servers",
    {
      schema: {
        params: profileParams,
        body: Type.Object({
          kind: Type.Union([Type.Literal("jellyfin"), Type.Literal("emby"), Type.Literal("silo")]),
          address: text(2_048),
          username: text(256),
          password: text(1_024, 0),
        }),
      },
    },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      const { kind, address, username, password } = request.body as {
        kind: MediaBrowserKind
        address: string
        username: string
        password: string
      }
      return answer(reply, async () => {
        await mediaServers.connect(profileId, kind, address, username, password)
        return { servers: await mediaServers.list(profileId) }
      })
    },
  )

  app.post(
    "/v1/profiles/:profileId/media-servers/plex/code",
    { schema: { params: profileParams } },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      return answer(reply, () => mediaServers.startPlex(profileId))
    },
  )

  app.post(
    "/v1/profiles/:profileId/media-servers/plex/users",
    { schema: { params: profileParams, body: Type.Object({ handle }) } },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      const body = request.body as { handle: string }
      return answer(reply, () => mediaServers.pollPlex(profileId, body.handle))
    },
  )

  app.post(
    "/v1/profiles/:profileId/media-servers/plex/servers",
    {
      schema: {
        params: profileParams,
        body: Type.Object({ handle, userId: text(128), pin: Type.Optional(text(16)) }),
      },
    },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      const body = request.body as { handle: string; userId: string; pin?: string }
      return answer(reply, () =>
        mediaServers.plexServers(profileId, body.handle, body.userId, body.pin),
      )
    },
  )

  app.post(
    "/v1/profiles/:profileId/media-servers/plex",
    {
      schema: {
        params: profileParams,
        body: Type.Object({ handle, serverId: text(256), address: text(2_048) }),
      },
    },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      const body = request.body as { handle: string; serverId: string; address: string }
      return answer(reply, async () => {
        await mediaServers.connectPlex(profileId, body.handle, body.serverId, body.address)
        return { servers: await mediaServers.list(profileId) }
      })
    },
  )

  app.post(
    "/v1/profiles/:profileId/media-servers/:serverId/sync",
    { schema: { params: serverParams } },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      const { serverId } = request.params as { serverId: string }
      if (!(await mediaServers.sync(profileId, serverId))) return reply.notFound()
      return { servers: await mediaServers.list(profileId) }
    },
  )

  app.patch(
    "/v1/profiles/:profileId/media-servers/:serverId",
    {
      schema: {
        params: serverParams,
        body: Type.Object(
          {
            listedFirst: Type.Optional(Type.Boolean()),
            syncProgress: Type.Optional(Type.Boolean()),
          },
          { minProperties: 1, additionalProperties: false },
        ),
      },
    },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      const { serverId } = request.params as { serverId: string }
      const options = request.body as { listedFirst?: boolean; syncProgress?: boolean }
      if (!(await mediaServers.configure(profileId, serverId, options))) return reply.notFound()
      return { servers: await mediaServers.list(profileId) }
    },
  )

  app.delete(
    "/v1/profiles/:profileId/media-servers/:serverId",
    { schema: { params: serverParams } },
    async (request, reply) => {
      const profileId = await allowedProfile(request, reply)
      if (!profileId) return
      const { serverId } = request.params as { serverId: string }
      await mediaServers.disconnect(profileId, serverId)
      return reply.code(204).send()
    },
  )

  // Apps send no session to add-ons, so the key in the address stands in for one.
  app.get("/v1/media-addon/:key/*", async (request, reply) => {
    const { key } = request.params as { key: string }
    // The router decodes the path, which would mix up "&" in a search with the one between extras.
    const path = request.url.split("?")[0]!.split("/").slice(4).join("/")
    const browser = request.headers["user-agent"]?.startsWith("Mozilla")
    return answer(
      reply,
      async () => (await mediaServers.resource(key, path, browser)) ?? reply.notFound(),
    )
  })

  app.get("/v1/media-auto/:connection/:item/:source", async (request, reply) => {
    const { connection, item, source } = request.params as Record<string, string>
    const { token, ...query } = request.query as Record<string, string | undefined>
    const number = (name: string) => (/^\d+$/.test(query[name] ?? "") ? Number(query[name]) : undefined)
    const mpv = /mpv/i.test(request.headers["user-agent"] ?? "")
    return answer(reply, async () => {
      const playlist = await mediaServers.playlist(
        connection!,
        item!,
        source!.replace(/\.m3u8$/, ""),
        String(token),
        {
          mpv,
          height: number("quality") || undefined,
          subtitle: number("subtitle"),
          audio: number("audio"),
        },
      )
      if (!playlist) return reply.notFound()
      return reply
        .header("cache-control", "no-store")
        .type("application/vnd.apple.mpegurl")
        .send(playlist)
    })
  })

  app.get("/v1/media-art/:connection/:item/:signature", async (request, reply) => {
    const { connection, item, signature } = request.params as Record<string, string>
    return answer(reply, async () => {
      const image = await mediaServers.artwork(connection!, item!, signature!)
      const type = image?.headers.get("content-type") ?? ""
      const tooLarge = Number(image?.headers.get("content-length")) > MAX_IMAGE_BYTES
      if (!image || !/^image\/(?!svg)/.test(type) || tooLarge) {
        await image?.body?.cancel()
        return reply.notFound()
      }
      return reply
        .header("cache-control", "private, max-age=86400")
        .type(type)
        .send(Buffer.from(await image.arrayBuffer()))
    })
  })
}

async function answer<T>(reply: FastifyReply, run: () => Promise<T>) {
  try {
    return await run()
  } catch (error) {
    if (!(error instanceof MediaServerError)) throw error
    // A 401 from a media server must not look like the end of the conduit session.
    if (error.status >= 400 && error.status < 500) return reply.badRequest(error.message)
    return reply.badGateway(error.message)
  }
}
