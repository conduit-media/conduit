// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { act } from "react"
import { createRoot } from "react-dom/client"
import { afterEach, expect, it, vi } from "vitest"
import { api } from "../lib/api"
import type { SavedRating } from "../lib/title-rating"
import { TitleRating } from "./title-rating"

vi.mock("../lib/api", async (original) => ({ ...(await original<object>()), api: vi.fn() }))

;(
  globalThis as typeof globalThis & { IS_REACT_ACT_ENVIRONMENT: boolean }
).IS_REACT_ACT_ENVIRONMENT = true

const rated: SavedRating = { rating: 7, services: ["Trakt", "Simkl"], error: null }

let close = async () => undefined as void
afterEach(() => close())

async function show(
  saved: SavedRating | Error,
  save: (path: string, body: { rating: number | null }) => Promise<SavedRating> = async (
    _,
    body,
  ) => ({
    ...rated,
    rating: body.rating,
  }),
  id = "tt0113277",
) {
  vi.mocked(api).mockReset()
  vi.mocked(api).mockImplementation(async (path, init) => {
    if (init?.method === "PUT") return save(path, JSON.parse(String(init.body)))
    if (saved instanceof Error) throw saved
    return saved
  })
  const container = document.createElement("div")
  document.body.append(container)
  const root = createRoot(container)
  await act(async () =>
    root.render(
      <QueryClientProvider client={new QueryClient()}>
        <TitleRating profileId="profile" title={{ type: "movie", id, name: "Heat" }} />
      </QueryClientProvider>,
    ),
  )
  await settle()
  close = async () => {
    await act(async () => root.unmount())
    container.remove()
  }
  return container
}

const settle = () => act(async () => void (await new Promise((resolve) => setTimeout(resolve, 10))))

async function press(label: string) {
  const control = [...document.querySelectorAll<HTMLElement>("button, input")].find(
    (candidate) => (candidate.getAttribute("aria-label") ?? candidate.textContent) === label,
  )
  await act(async () => control!.click())
  await settle()
}

const dialog = () => document.querySelector('[role="dialog"]')

it("is absent without a tracker, on older servers, and for titles trackers do not know", async () => {
  expect((await show({ ...rated, rating: null, services: [] })).textContent).toBe("")
  await close()
  expect((await show(new Error("Not Found"))).textContent).toBe("")
  await close()
  expect((await show(rated, undefined, "kitsu:1")).textContent).toBe("")
  expect(api).not.toHaveBeenCalled()
})

it("changes and removes the rating", async () => {
  const save = vi.fn(async (_: string, { rating }: { rating: number | null }) => ({
    ...rated,
    rating,
  }))
  const container = await show(rated, save)
  expect(container.textContent).toBe("7/10")

  await press("Your rating: 7 of 10")
  expect(dialog()!.textContent).toContain("Saves to Trakt, Simkl")
  await press("9 of 10")
  expect(dialog()!.textContent).toContain("9/10")
  expect(save).not.toHaveBeenCalled()
  await press("Save")
  const path = "/v1/profiles/profile/integrations/rating"
  const body = { mediaType: "movie", mediaId: "tt0113277" }
  expect(save).toHaveBeenLastCalledWith(path, { ...body, rating: 9 })
  expect(dialog()).toBeNull()
  expect(container.textContent).toBe("9/10")

  await press("Your rating: 9 of 10")
  await press("Remove")
  expect(save).toHaveBeenLastCalledWith(path, { ...body, rating: null })
  expect(container.textContent).toBe("Rate")
  await press("Rate Heat")
  expect(dialog()!.textContent).not.toContain("Remove")
})

it("stays open and says what was not saved", async () => {
  const error = "Simkl did not save the change. Try again."
  const save = vi
    .fn<() => Promise<SavedRating>>()
    .mockRejectedValueOnce(new TypeError("Failed to fetch"))
    .mockResolvedValueOnce({ ...rated, error })
  const container = await show(rated, save)
  await press("Your rating: 7 of 10")
  await press("2 of 10")
  await press("Save")
  const alert = () => dialog()!.querySelector('[role="alert"]')!.textContent
  expect(alert()).toBe("The rating was not saved. Try again.")
  await press("Save")
  expect(alert()).toBe(error)
  expect(container.textContent).toBe("7/10")
})

it("closes on Escape without closing the page below", async () => {
  await show(rated)
  const below = vi.fn()
  window.addEventListener("keydown", below)
  await press("Your rating: 7 of 10")
  await act(
    async () =>
      void document.body.dispatchEvent(
        new KeyboardEvent("keydown", { key: "Escape", bubbles: true }),
      ),
  )
  window.removeEventListener("keydown", below)
  expect(dialog()).toBeNull()
  expect(below).not.toHaveBeenCalled()
})
