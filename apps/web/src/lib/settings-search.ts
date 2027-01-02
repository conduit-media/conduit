import type { SettingsPage } from "../components/settings-view"

/** What decides whether a page shows some of its settings. */
export interface SettingsSupport {
  liveTv: boolean
  homeRows: boolean
  collections: boolean
  ageLimit: boolean
  pins: boolean
  webPlayer: boolean
}

export interface Setting {
  page: SettingsPage
  /** The heading it is under, when that is not its own title. */
  section?: string
  title: string
  /** More words to find it by. */
  words?: string
  needs?: keyof SettingsSupport
}

/**
 * Every setting inside the pages. Rows only take a title from here, so a new setting needs a line.
 * Left out are rows for what a profile added and rows that need an account's details to be loaded.
 */
const SETTINGS = [
  { page: "profile", section: "Profiles", title: "Add profile", words: "profiles new create" },
  { page: "profile", title: "Edit profile", words: "profiles change rename" },
  { page: "profile", section: "Edit profile", title: "Profile name", words: "rename" },
  { page: "profile", section: "Edit profile", title: "Kids profile", words: "children" },
  { page: "profile", section: "Edit profile", title: "Age limit", words: "parental rating", needs: "ageLimit" },
  { page: "profile", section: "Edit profile", title: "Add-ons", words: "addons share" },
  { page: "profile", section: "Edit profile", title: "Avatar", words: "picture image color" },
  { page: "profile", section: "PINs", title: "PIN for {profile}", words: "pins lock code", needs: "pins" },
  { page: "profile", section: "PINs", title: "Parental PIN", words: "pins lock code kids", needs: "pins" },
  { page: "account", section: "Security", title: "Recovery codes", words: "generate backup" },
  { page: "account", section: "Session", title: "Sign out", words: "logout log" },
  { page: "appearance", section: "Theme", title: "Theme", words: "dark mode" },
  { page: "appearance", section: "Theme", title: "AMOLED black", words: "oled dark theme" },
  { page: "appearance", section: "Theme", title: "Accent color", words: "colour theme" },
  { page: "appearance", section: "Display", title: "Poster titles", words: "labels names" },
  { page: "appearance", section: "Display", title: "Ratings on posters", words: "imdb score" },
  { page: "appearance", section: "Display", title: "Home banner", words: "hero" },
  { page: "appearance", section: "Display", title: "Trailers on hover", words: "preview" },
  { page: "appearance", section: "Display", title: "Reduce animations", words: "motion" },
  { page: "appearance", section: "Display", title: "App language", words: "locale" },
  { page: "appearance", section: "Continue Watching", title: "Poster cards", words: "continue watching" },
  { page: "appearance", section: "Continue Watching", title: "Upcoming row", words: "continue watching episodes" },
  { page: "appearance", section: "Continue Watching", title: "Blur unwatched episodes", words: "continue watching spoilers" },
  { page: "content", section: "Sources", title: "Show Live TV", words: "iptv channels", needs: "liveTv" },
  { page: "content", section: "Sources", title: "Add-ons", words: "addons stremio install" },
  { page: "content", title: "Collections", words: "lists", needs: "collections" },
  { page: "content", section: "Collections", title: "New collection", words: "add create", needs: "collections" },
  { page: "content", title: "Home rows", words: "catalogs order rename hide", needs: "homeRows" },
  { page: "content", section: "Home rows", title: "Show all", words: "catalogs", needs: "homeRows" },
  { page: "content", section: "Home rows", title: "Hide all", words: "catalogs", needs: "homeRows" },
  { page: "content", section: "Home rows", title: "Reset", words: "catalogs default", needs: "homeRows" },
  { page: "playback", section: "Player", title: "Resume behavior", words: "continue" },
  { page: "playback", section: "Player", title: "Offer to resume on reopen" },
  { page: "playback", section: "Player", title: "Auto-select saved streams", words: "reuse source" },
  { page: "playback", section: "Player", title: "Try other sources when one fails", words: "streams fallback" },
  { page: "playback", section: "Player", title: "Skip intro and outro", words: "credits recap" },
  { page: "playback", section: "Player", title: "Skip button placement", words: "intro position" },
  { page: "playback", section: "Player", title: "Default volume", words: "sound audio" },
  { page: "playback", section: "Autoplay", title: "Automatically continue playback", words: "autoplay next episode" },
  { page: "playback", section: "Autoplay", title: "Ask if I'm still watching", words: "autoplay" },
  { page: "playback", section: "Audio & subtitles", title: "Preferred audio language", words: "dub sound" },
  { page: "playback", section: "Audio & subtitles", title: "Primary subtitle language", words: "captions subtitles cc" },
  { page: "playback", section: "Audio & subtitles", title: "Secondary subtitle language", words: "captions subtitles cc" },
  { page: "playback", section: "Audio & subtitles", title: "Forced subtitles only", words: "captions cc" },
  { page: "playback", section: "Audio & subtitles", title: "Subtitle outline", words: "captions subtitles cc" },
  { page: "playback", section: "Audio & subtitles", title: "Subtitle size", words: "captions subtitles cc" },
  { page: "playback", section: "Audio & subtitles", title: "Subtitle position", words: "captions subtitles cc" },
  { page: "integrations", section: "Media servers", title: "Connect a server", words: "media jellyfin plex emby silo" },
  { page: "integrations", section: "Tracking", title: "Trakt", words: "scrobble sync" },
  { page: "integrations", section: "Tracking", title: "Simkl", words: "scrobble sync" },
  { page: "integrations", section: "Tracking", title: "MDBList", words: "scrobble sync" },
  { page: "integrations", section: "Add-ons", title: "Stremio add-ons", words: "addons" },
  { page: "data", title: "Migrate", words: "import stremio account" },
  { page: "data", section: "Export", title: "Include add-on URLs", words: "addons" },
  { page: "data", section: "Export", title: "Export profile", words: "backup download json" },
  { page: "data", title: "Import", words: "profile restore backup upload json" },
  { page: "about", section: "About", title: "Supporters & contributors", words: "github" },
  { page: "about", section: "About", title: "Privacy policy" },
  { page: "about", section: "About", title: "Licenses & attribution", words: "open source" },
  { page: "advanced", section: "Startup", title: "Remember last profile" },
  { page: "advanced", section: "Performance", title: "Desktop hardware acceleration", words: "gpu decoding" },
  { page: "advanced", section: "Performance", title: "Network read-ahead", words: "buffer cache" },
  { page: "advanced", section: "Experimental", title: "Advanced web player", words: "webgpu hdr dolby vision", needs: "webPlayer" },
  { page: "advanced", section: "Cache", title: "Continue Watching cache", words: "clear" },
  { page: "advanced", section: "Diagnostics", title: "Debug logging", words: "logs" },
] as const satisfies readonly Setting[]

export type SettingTitle = (typeof SETTINGS)[number]["title"]

/** Marks the row a search result scrolls to. */
export const settingRow = (title: SettingTitle) => ({ "data-setting": title })

export function availableSettings(support: SettingsSupport): Setting[] {
  return SETTINGS.filter((setting: Setting) => !setting.needs || support[setting.needs])
}

const wordsOf = (text: string) =>
  text
    .toLowerCase()
    .replace(/['’]/g, "")
    .split(/[^\p{L}\p{N}]+/u)
    .filter(Boolean)

/** Entries where every typed word starts one of their words. Those found by title come first. */
export function searchSettings<T extends { title: string; words?: string }>(
  query: string,
  entries: T[],
): T[] {
  const typed = wordsOf(query)
  if (!typed.length) return []
  const matches = (text: string) => {
    const words = wordsOf(text)
    return typed.every((part) => words.some((word) => word.startsWith(part)))
  }
  const byTitle = entries.filter(({ title }) => matches(title))
  return [
    ...byTitle,
    ...entries.filter(
      (entry) => !byTitle.includes(entry) && matches(`${entry.title} ${entry.words ?? ""}`),
    ),
  ]
}
