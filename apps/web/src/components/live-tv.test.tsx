// @vitest-environment jsdom
import { act } from "react"
import { createRoot } from "react-dom/client"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { expect, it, vi } from "vitest"
import { loadCatalog } from "../lib/core"
import { api, type InstalledAddon } from "../lib/api"
import { LiveTv } from "./live-tv"
import { AppSidebar } from "./app-sidebar"

vi.mock("../lib/core", () => ({ loadCatalog: vi.fn() }))
vi.mock("../lib/api", () => ({ api: vi.fn() }))

;(
  globalThis as typeof globalThis & { IS_REACT_ACT_ENVIRONMENT: boolean }
).IS_REACT_ACT_ENVIRONMENT = true

it("offers a separate tab only when enabled and saves channel identity without stream or artwork URLs", async () => {
  const host = document.createElement("div")
  const root = createRoot(host)
  const client = new QueryClient()
  const select = vi.fn()
  const channel = {
    id: "test:1",
    type: "tv",
    name: "Station",
    poster: "https://example.test/image",
    description: "▶ Now: Evening report",
  }
  const addon: InstalledAddon = {
    id: "provider",
    manifestId: "test",
    enabled: true,
    position: 0,
    manifestUrl: "https://example.test/manifest.json",
    manifest: {
      name: "Test",
      id: "test",
      version: "1",
      types: ["movie", "tv"],
      resources: [],
      catalogs: [
        { type: "movie", id: "films" },
        { type: "tv", id: "channels", name: "Channels - TV", extra: [{ name: "skip" }] },
      ],
    },
  }
  vi.mocked(loadCatalog).mockResolvedValue([channel])
  try {
    await act(async () => root.render(<AppSidebar onNavigate={vi.fn()} />))
    expect(host.querySelector('[data-section="live"]')).toBeNull()
    await act(async () =>
      root.render(
        <QueryClientProvider client={client}>
          <AppSidebar liveTv onNavigate={vi.fn()} />
          <LiveTv
            profile={{ id: "viewer", name: "Viewer", isKids: false, liveTv: true }}
            addons={[addon]}
            query=""
            onSelect={select}
            onManage={vi.fn()}
          />
        </QueryClientProvider>,
      ),
    )
    expect(host.querySelector('[data-section="live"]')).toBeTruthy()
    await vi.waitFor(async () => {
      await act(async () => {})
      expect(host.textContent).toContain("Evening report")
    })
    expect(loadCatalog).toHaveBeenCalledExactlyOnceWith(addon.manifestUrl, "tv", "channels", [])
    const button = (label: string) =>
      [...host.querySelectorAll("button")].find((b) => b.textContent?.includes(label))!
    await act(async () => button("Evening report").click())
    expect(select).toHaveBeenCalledWith(expect.objectContaining({ id: channel.id }), addon.id)
    await act(async () =>
      host.querySelector<HTMLButtonElement>('[aria-label="Favorite Station"]')!.click(),
    )
    expect(api).toHaveBeenCalledWith("/v1/profiles/viewer", {
      method: "PATCH",
      body: JSON.stringify({
        liveFavorites: [{ addonId: "provider", type: "tv", id: "test:1", name: "Station" }],
      }),
    })
    await act(async () => button("Load more").click())
    expect(loadCatalog).toHaveBeenLastCalledWith(addon.manifestUrl, "tv", "channels", [
      { name: "skip", value: "1" },
    ])
  } finally {
    await act(async () => root.unmount())
    client.clear()
  }
})
