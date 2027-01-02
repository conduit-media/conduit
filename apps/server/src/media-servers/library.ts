import type { MediaServer, ServerEpisode, ServerLibrary, ServerTitle } from "./server.js"

const MAX_AGE_MS = 10 * 60_000
const EPISODES_MAX_AGE_MS = 5 * 60_000
const MAX_CACHED_SHOWS = 200

/** Everything on a media server, kept in memory so browsing, search, and matching ask it rarely. */
export interface Library {
  libraries: ServerLibrary[]
  titles: ServerTitle[]
  byId: Map<string, ServerTitle>
  /** Keyed like "movie:tt1254207" and "movie:tmdb:10378". Several copies of a title can exist. */
  byExternalId: Map<string, ServerTitle[]>
}

export class LibraryCache {
  private saved?: { library: Library; at: number }
  private loading?: Promise<Library>
  private readonly shows = new Map<string, { episodes: ServerEpisode[]; at: number }>()

  constructor(
    private readonly server: MediaServer,
    private readonly onLoad: (library: Library) => Promise<void>,
  ) {}

  /** The saved library at once, even when it is a little old and being loaded again. */
  async get(): Promise<Library> {
    if (!this.saved) return this.load()
    if (Date.now() - this.saved.at > MAX_AGE_MS) this.load().catch(() => undefined)
    return this.saved.library
  }

  load(): Promise<Library> {
    this.loading ??= this.fetch().finally(() => {
      this.loading = undefined
    })
    return this.loading
  }

  async episodes(seriesId: string): Promise<ServerEpisode[]> {
    const saved = this.shows.get(seriesId)
    if (saved && Date.now() - saved.at < EPISODES_MAX_AGE_MS) return saved.episodes
    const episodes = await this.server.episodes(seriesId)
    this.shows.delete(seriesId)
    this.shows.set(seriesId, { episodes, at: Date.now() })
    if (this.shows.size > MAX_CACHED_SHOWS) this.shows.delete(this.shows.keys().next().value!)
    return episodes
  }

  /** The items that hold an episode, one for each copy of the show. */
  async episodeItems(titles: ServerTitle[], season: number, episode: number): Promise<string[]> {
    const shows = await Promise.all(titles.map((title) => this.episodes(title.id)))
    return shows.flatMap((episodes) =>
      episodes
        .filter(
          (item) =>
            item.season === season &&
            item.episode <= episode &&
            episode <= (item.lastEpisode ?? item.episode),
        )
        .map((item) => item.id),
    )
  }

  private async fetch(): Promise<Library> {
    const { libraries, titles } = await this.server.library()
    const byExternalId = new Map<string, ServerTitle[]>()
    for (const title of titles) {
      for (const id of [title.imdb, title.tmdb && `tmdb:${title.tmdb}`]) {
        if (!id) continue
        const key = `${title.type}:${id}`
        byExternalId.set(key, [...(byExternalId.get(key) ?? []), title])
      }
    }
    const byId = new Map(titles.map((title) => [title.id, title]))
    const library = { libraries, titles, byId, byExternalId }
    await this.onLoad(library)
    this.saved = { library, at: Date.now() }
    return library
  }
}
