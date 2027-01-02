// @vitest-environment jsdom

import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { act } from "react"
import { createRoot, type Root } from "react-dom/client"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import type { Profile } from "../lib/api"
import { availableSettings, searchSettings, type SettingsSupport } from "../lib/settings-search"
import { SettingsView } from "./settings-view"

;(globalThis as typeof globalThis & { IS_REACT_ACT_ENVIRONMENT: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true

vi.mock("../lib/api", async (original) => ({
  ...(await original<object>()),
  api: async (path: string) =>
    path.endsWith("/media-servers")
      ? { servers: [] }
      : {
          passwordEnabled: true,
          linkedProviders: [],
          integrations: ["Trakt", "Simkl", "MDBList"].map((name) => ({
            id: name.toLowerCase(),
            name,
            auth: "device",
            available: true,
            connection: null,
          })),
        },
}))

const support = (on: boolean): SettingsSupport => ({
  liveTv: on,
  homeRows: on,
  collections: on,
  ageLimit: on,
  pins: on,
  webPlayer: on,
})
const everything = availableSettings(support(true))
const titles = (query: string, from = everything) =>
  searchSettings(query, from).map(({ title }) => title)

describe("searching settings", () => {
  it("finds every setting by its own title", () => {
    for (const setting of everything) {
      expect(searchSettings(setting.title, everything)).toContain(setting)
    }
  })

  it("takes the start of any word, in any order", () => {
    expect(titles("live tv")).toEqual(["Show Live TV"])
    expect(titles("TV liv")).toEqual(["Show Live TV"])
    expect(titles("im watching")).toEqual(["Ask if I'm still watching"])
    expect(titles("ive")).toEqual([])
    expect(titles(" & ")).toEqual([])
  })

  it("uses extra words, after titles", () => {
    expect(titles("captions")).toHaveLength(6)
    expect(titles("autoplay")).toContain("Automatically continue playback")
    expect(titles("addons")).toContain("Add-ons")
    expect(titles("theme")[0]).toBe("Theme")
  })

  it("leaves out what is not available", () => {
    const without = availableSettings(support(false))
    for (const query of ["live tv", "collection", "home rows", "pin", "age limit", "web player"]) {
      expect(titles(query)).not.toEqual([])
      expect(titles(query, without)).toEqual([])
    }
  })
})

describe("settings results", () => {
  let root: Root
  let host: HTMLDivElement
  const scrolledTo = vi.fn()

  beforeEach(() => {
    host = document.createElement("div")
    document.body.append(host)
    root = createRoot(host)
    Element.prototype.scrollIntoView = function () {
      scrolledTo((this as HTMLElement).dataset.setting)
    }
  })

  afterEach(() => {
    act(() => root.unmount())
    host.remove()
    scrolledTo.mockReset()
  })

  const render = (profile: Profile, full: boolean, others: Profile[] = []) =>
    act(() =>
      root.render(
        <QueryClientProvider client={new QueryClient()}>
          <SettingsView
            profile={profile}
            profiles={[profile, ...others]}
            addons={full ? [] : undefined}
            householdId="home"
            hasParentalPin={full ? false : undefined}
            tmdbEnabled={full}
            onSelectProfile={() => {}}
            onNavigate={() => {}}
            onSignedOut={() => {}}
          />
        </QueryClientProvider>,
      ),
    )
  const main: Profile = { id: "main", name: "Main", isKids: false }
  const field = () => host.querySelector<HTMLInputElement>("[aria-label='Search settings']")!
  const search = (query: string) =>
    act(() => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!.call(
        field(),
        query,
      )
      field().dispatchEvent(new Event("input", { bubbles: true }))
    })
  const results = () => [...host.querySelectorAll<HTMLButtonElement>("nav button")]
  const result = (path: string, title: string) =>
    results().find((button) => button.textContent === title + path)

  it("opens every setting's page, and shows and marks its row", async () => {
    render({ ...main, liveTv: false, collections: [], ratingLimit: null }, true)
    for (const setting of everything) {
      const name = setting.title.replace("{profile}", "Main")
      search(name)
      const button = results().find(
        ({ textContent }) =>
          textContent!.startsWith(name) &&
          (!setting.section || textContent!.endsWith(` › ${setting.section}`)),
      )
      expect(button, name).toBeDefined()
      await act(async () => button!.click())
      await act(async () => new Promise((resolve) => setTimeout(resolve)))
      const view = host.querySelector("[data-page-scroll]")!
      expect(view.textContent).toContain(name)
      const marked = view.querySelector<HTMLElement>("[data-found]")
      if ([setting.section, setting.title].includes("Edit profile")) {
        expect(marked).toBeNull()
        continue
      }
      expect(marked?.dataset.setting, name).toBe(setting.title)
      expect(marked!.textContent).toContain(name)
      expect(scrolledTo).toHaveBeenLastCalledWith(setting.title)
      const headings = [...view.querySelectorAll("section")].filter((part) => part.contains(marked))
      expect(headings.at(-1)!.querySelector("h3")!.textContent).toBe(setting.section ?? name)
    }
    expect(field().value).toBe("Debug logging")
  })

  it("opens the open profile's PIN while another one is being edited", async () => {
    render(main, true, [{ id: "kid", name: "Kid", isKids: true }])
    const edit = (label: string) =>
      act(async () =>
        [...host.querySelectorAll<HTMLButtonElement>("[data-page-scroll] button")]
          .find((button) => button.textContent!.includes(label))!
          .click(),
      )
    for (const other of ["KidKids profile", "Add profile"]) {
      await edit(other)
      search("pin main")
      await act(async () => results()[0]!.click())
      await act(async () => new Promise((resolve) => setTimeout(resolve)))
      expect(host.querySelector("[data-found]")!.textContent).toContain("PIN for Main")
      expect(host.querySelectorAll("[data-found]")).toHaveLength(1)
    }
  })

  it("matches what the pages leave out", () => {
    render(main, false)
    for (const query of ["live tv", "collection", "reset", "pin", "age limit"]) {
      search(query)
      expect(results().map((button) => button.textContent)).toEqual([])
    }
    search("")
    expect(results()).toHaveLength(10)
    expect(result("", "Playback")).toBeDefined()
  })
})
