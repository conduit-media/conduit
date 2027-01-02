import { useEffect, useState, type FormEvent, type ReactNode } from "react"
import { useQueryClient } from "@tanstack/react-query"
import { Lock } from "lucide-react"
import { apiErrorMessage } from "../lib/api"
import {
  MEDIA_SERVER_NAMES,
  configureMediaServer,
  connectMediaServer,
  connectPlex,
  disconnectMediaServer,
  isFirstSync,
  loadPlexServers,
  loadPlexUsers,
  mediaServersQueryKey,
  plexAddressLabel,
  startPlexSignIn,
  syncMediaServer,
  useMediaServers,
  type MediaServer,
  type MediaServerKind,
  type PlexServer,
  type PlexUser,
} from "../lib/media-servers"
import { Button } from "./ui/button"
import { Input } from "./ui/input"
import { Section } from "./ui/section"
import { settingRow } from "../lib/settings-search"
import { Select } from "./ui/select"
import { SwitchIndicator } from "./ui/switch"

const KINDS: MediaServerKind[] = ["jellyfin", "plex", "emby", "silo"]
const PLEX_POLL_MS = 3_000
const PLEX_CODE_MS = 15 * 60_000

const syncedAtFormat = new Intl.DateTimeFormat(undefined, {
  dateStyle: "medium",
  timeStyle: "short",
})

/** Runs one request at a time and keeps what went wrong. */
function useAction() {
  const [pending, setPending] = useState(false)
  const [error, setError] = useState("")
  const run = async (action: () => Promise<unknown>, fallback: string) => {
    setPending(true)
    setError("")
    try {
      await action()
    } catch (cause) {
      setError(apiErrorMessage(cause, fallback))
    } finally {
      setPending(false)
    }
  }
  return { pending, error, setError, run }
}

/** Connects the profile to Jellyfin, Plex, Emby, and Silo servers. */
export function MediaServersSettings({ profileId }: { profileId: string }) {
  const servers = useMediaServers(profileId)
  const queryClient = useQueryClient()
  const [adding, setAdding] = useState<MediaServerKind | null>(null)
  const show = (list: MediaServer[]) => {
    queryClient.setQueryData(mediaServersQueryKey(profileId), list)
    // Apps see the libraries as an add-on.
    void queryClient.invalidateQueries({ queryKey: ["addons"] })
  }
  const connected = (list: MediaServer[]) => {
    show(list)
    setAdding(null)
  }
  const syncedAt = servers.data?.map((server) => server.lastSyncedAt).join()
  useEffect(() => {
    if (syncedAt) void queryClient.invalidateQueries({ queryKey: ["progress", profileId] })
  }, [profileId, queryClient, syncedAt])

  return (
    <Section title="Media servers">
      <div className="divide-y divide-zinc-800">
        {servers.isError && (
          <p className="p-5 text-sm text-red-300">
            {apiErrorMessage(servers.error, "Unable to load media servers")}
          </p>
        )}
        {servers.data?.map((server) => (
          <ServerRow key={server.id} profileId={profileId} server={server} onChange={show} />
        ))}
        {servers.data && (
          <div {...settingRow("Connect a server")} className="p-5">
            <div className="flex flex-col gap-4 sm:flex-row sm:items-center">
              <div className="min-w-0 flex-1">
                <p className="text-sm font-medium text-zinc-200">
                  {adding ? `Connect ${MEDIA_SERVER_NAMES[adding]}` : "Connect a server"}
                </p>
                <p className="mt-1 text-xs leading-5 text-zinc-400">
                  Browse and play your own libraries. Progress syncs both ways.
                </p>
              </div>
              <div className="flex shrink-0 flex-wrap gap-2">
                {adding ? (
                  <Button size="sm" variant="ghost" onClick={() => setAdding(null)}>
                    Cancel
                  </Button>
                ) : (
                  KINDS.map((kind) => (
                    <Button
                      key={kind}
                      size="sm"
                      variant="secondary"
                      onClick={() => setAdding(kind)}
                    >
                      {MEDIA_SERVER_NAMES[kind]}
                    </Button>
                  ))
                )}
              </div>
            </div>
            {adding === "plex" ? (
              <PlexSignIn profileId={profileId} onConnected={connected} />
            ) : (
              adding && (
                <PasswordSignIn
                  key={adding}
                  profileId={profileId}
                  kind={adding}
                  onConnected={connected}
                />
              )
            )}
          </div>
        )}
      </div>
    </Section>
  )
}

function ServerRow({
  profileId,
  server,
  onChange,
}: {
  profileId: string
  server: MediaServer
  onChange: (servers: MediaServer[]) => void
}) {
  const queryClient = useQueryClient()
  const { pending, error, run } = useAction()
  const product = MEDIA_SERVER_NAMES[server.kind]
  const problem = error || server.lastError
  const status = server.lastSyncedAt
    ? `synced ${syncedAtFormat.format(new Date(server.lastSyncedAt))}`
    : isFirstSync(server) && "syncing"
  const configure = (options: Parameters<typeof configureMediaServer>[2]) =>
    void run(
      async () => onChange((await configureMediaServer(profileId, server.id, options)).servers),
      "Unable to save",
    )

  return (
    <div className="p-5">
      <div className="flex flex-col gap-4 sm:flex-row sm:items-center">
        <div className="min-w-0 flex-1">
          <p className="truncate text-sm font-medium text-zinc-200">
            {server.name === product ? product : `${product} · ${server.name}`}
          </p>
          <p className="mt-1 text-xs leading-5 text-zinc-400">
            {[server.accountName, status].filter(Boolean).join(" · ")}
          </p>
          {problem && <p className="mt-1 text-xs leading-5 text-red-300">{problem}</p>}
        </div>
        <div className="flex shrink-0 gap-2">
          <Button
            size="sm"
            variant="secondary"
            disabled={pending}
            onClick={() =>
              void run(
                async () => onChange((await syncMediaServer(profileId, server.id)).servers),
                "Sync failed",
              )
            }
          >
            {server.syncProgress ? "Sync now" : "Refresh"}
          </Button>
          <Button
            size="sm"
            variant="ghost"
            disabled={pending}
            onClick={() =>
              void run(async () => {
                await disconnectMediaServer(profileId, server.id)
                const current = queryClient.getQueryData<MediaServer[]>(
                  mediaServersQueryKey(profileId),
                )
                onChange((current ?? []).filter(({ id }) => id !== server.id))
              }, "Unable to disconnect")
            }
          >
            Disconnect
          </Button>
        </div>
      </div>
      <div className="mt-4 flex flex-wrap gap-x-8 gap-y-3">
        <Option
          label="Sync progress"
          checked={server.syncProgress}
          disabled={pending}
          onChange={(syncProgress) => configure({ syncProgress })}
        />
        <Option
          label="List before add-ons"
          checked={server.listedFirst}
          disabled={pending}
          onChange={(listedFirst) => configure({ listedFirst })}
        />
      </div>
    </div>
  )
}

function Option({
  label,
  checked,
  disabled,
  onChange,
}: {
  label: string
  checked: boolean
  disabled: boolean
  onChange: (checked: boolean) => void
}) {
  return (
    <label className="flex cursor-pointer items-center gap-3 text-xs text-zinc-300">
      <input
        type="checkbox"
        className="peer sr-only"
        checked={checked}
        disabled={disabled}
        onChange={(event) => onChange(event.target.checked)}
      />
      <SwitchIndicator checked={checked} />
      {label}
    </label>
  )
}

function PasswordSignIn({
  profileId,
  kind,
  onConnected,
}: {
  profileId: string
  kind: Exclude<MediaServerKind, "plex">
  onConnected: (servers: MediaServer[]) => void
}) {
  const { pending, error, run } = useAction()
  const [address, setAddress] = useState("")
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    void run(
      async () =>
        onConnected(
          (
            await connectMediaServer(profileId, {
              kind,
              address,
              username: String(form.get("username")),
              password: String(form.get("password")),
            })
          ).servers,
        ),
      "Unable to connect",
    )
  }
  const blocked =
    location.protocol === "https:" && address.trim() && !/^\s*https:\/\//i.test(address)

  return (
    <form className="mt-4 grid gap-2 sm:max-w-xl sm:grid-cols-2" onSubmit={submit}>
      <Input
        className="sm:col-span-2"
        aria-label="Server address"
        placeholder="http://192.168.1.20:8096"
        value={address}
        onChange={(event) => setAddress(event.target.value)}
        autoFocus
        required
      />
      <Input
        name="username"
        aria-label="User name"
        placeholder={kind === "silo" ? "user or user#profile" : "User name"}
        autoComplete="off"
        required
      />
      <Input
        name="password"
        type="password"
        aria-label="Password"
        placeholder="Password"
        autoComplete="off"
      />
      <p className="text-xs leading-5 text-zinc-400 sm:col-span-2">
        {blocked
          ? "Browsers only play from HTTPS servers on this site. The apps play from both."
          : "Use an address that both the conduit server and your devices can reach."}
      </p>
      <div className="flex items-center gap-3 sm:col-span-2">
        <Button type="submit" size="sm" className="h-10" disabled={pending}>
          {pending ? "Connecting…" : "Connect"}
        </Button>
        {error && (
          <p role="alert" className="text-xs leading-5 text-red-300">
            {error}
          </p>
        )}
      </div>
    </form>
  )
}

type PlexStep =
  | { name: "code"; code: string; url: string; handle: string }
  | { name: "user"; handle: string; users: PlexUser[] }
  | { name: "server"; handle: string; servers: PlexServer[] }

function PlexSignIn({
  profileId,
  onConnected,
}: {
  profileId: string
  onConnected: (servers: MediaServer[]) => void
}) {
  const [step, setStep] = useState<PlexStep | null>(null)
  const [locked, setLocked] = useState<PlexUser | null>(null)
  const { pending, error, setError, run } = useAction()

  const chooseUser = (handle: string, user: PlexUser, pin?: string) =>
    run(async () => {
      const next = await loadPlexServers(profileId, handle, user.id, pin)
      setStep({ name: "server", ...next })
    }, "Unable to load your servers")

  useEffect(() => {
    let cancelled = false
    let timer = 0
    const deadline = Date.now() + PLEX_CODE_MS
    const signIn = async () => {
      const code = await startPlexSignIn(profileId)
      if (cancelled) return
      setStep({ name: "code", ...code })
      const poll = async () => {
        if (Date.now() > deadline) throw new Error("The code expired. Connect again to get a new one.")
        const answer = await loadPlexUsers(profileId, code.handle)
        if (cancelled) return
        if (answer.status === "pending") {
          timer = window.setTimeout(() => void poll().catch(fail), PLEX_POLL_MS)
          return
        }
        const [first, ...others] = answer.users
        // Without a Plex Home there is nobody to choose between.
        if (first && !others.length && !first.hasPin) await chooseUser(answer.handle, first)
        else setStep({ name: "user", handle: answer.handle, users: answer.users })
      }
      timer = window.setTimeout(() => void poll().catch(fail), PLEX_POLL_MS)
    }
    const fail = (cause: unknown) => {
      if (cancelled) return
      setStep(null)
      setError(apiErrorMessage(cause, "Unable to sign in to Plex"))
    }
    void signIn().catch(fail)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
    // One sign-in for as long as this is open.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [profileId])

  let content: ReactNode = null
  if (step?.name === "code") {
    content = (
      <p className="text-sm text-zinc-300">
        Enter <span className="font-mono font-semibold text-white">{step.code}</span> at{" "}
        <a
          className="text-amber-300 underline-offset-4 hover:underline"
          href={step.url}
          target="_blank"
          rel="noreferrer"
        >
          {step.url.replace(/^https?:\/\//, "")}
        </a>
      </p>
    )
  } else if (step?.name === "user") {
    content = (
      <>
        <p className="text-sm text-zinc-300">Who is this profile for?</p>
        <div className="mt-3 flex flex-wrap gap-2">
          {step.users.map((user) => (
            <Button
              key={user.id}
              size="sm"
              variant="secondary"
              aria-pressed={locked?.id === user.id}
              disabled={pending}
              onClick={() => {
                setError("")
                setLocked(user.hasPin ? user : null)
                if (!user.hasPin) void chooseUser(step.handle, user)
              }}
            >
              {user.name}
              {user.hasPin && <Lock size={12} aria-label="Needs a PIN" />}
            </Button>
          ))}
        </div>
        {locked && (
          <form
            key={locked.id}
            className="mt-3 flex gap-2"
            onSubmit={(event) => {
              event.preventDefault()
              const pin = String(new FormData(event.currentTarget).get("pin"))
              void chooseUser(step.handle, locked, pin)
            }}
          >
            <Input
              name="pin"
              className="w-48"
              type="password"
              inputMode="numeric"
              autoComplete="off"
              maxLength={4}
              placeholder={`PIN for ${locked.name}`}
              aria-label={`Plex PIN for ${locked.name}`}
              autoFocus
              required
            />
            <Button type="submit" size="sm" className="h-10" disabled={pending}>
              Continue
            </Button>
          </form>
        )}
      </>
    )
  } else if (step?.name === "server") {
    content = (
      <div className="divide-y divide-zinc-800">
        {step.servers.map((server) => (
          <PlexServerRow
            key={server.id}
            server={server}
            pending={pending}
            onConnect={(address) =>
              void run(
                async () =>
                  onConnected((await connectPlex(profileId, step.handle, server.id, address)).servers),
                "Unable to connect",
              )
            }
          />
        ))}
        {!step.servers.length && (
          <p className="text-sm text-zinc-300">This Plex user has no media servers.</p>
        )}
      </div>
    )
  }
  return (
    <div className="mt-4">
      {content}
      {error && (
        <p role="alert" className="mt-3 text-xs leading-5 text-red-300">
          {error}
        </p>
      )}
    </div>
  )
}

function PlexServerRow({
  server,
  pending,
  onConnect,
}: {
  server: PlexServer
  pending: boolean
  onConnect: (address: string) => void
}) {
  const addresses = server.addresses.filter((address) => address.reachable)
  const [address, setAddress] = useState(addresses[0]?.url)
  return (
    <div className="flex flex-col gap-3 py-3 first:pt-0 last:pb-0 sm:flex-row sm:items-center">
      <p className="min-w-0 flex-1 truncate text-sm text-zinc-200">{server.name}</p>
      {address ? (
        <>
          {addresses.length > 1 && (
            <Select
              label={`Connection to ${server.name}`}
              value={address}
              options={addresses.map((option) => [option.url, plexAddressLabel(option)] as const)}
              onChange={setAddress}
            />
          )}
          <Button size="sm" disabled={pending} onClick={() => onConnect(address)}>
            Connect
          </Button>
        </>
      ) : (
        <p className="text-xs text-zinc-400">The conduit server cannot reach it.</p>
      )}
    </div>
  )
}
