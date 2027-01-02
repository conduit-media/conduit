import { coreValue } from "./core"

export interface LibraryFilter {
  type?: string
  genre?: string
  /** 1990 for 1990 to 1999. */
  decade?: number
  /** A year of `decade`. */
  year?: number
}

/** What the filters read from a saved title. */
export interface LibraryFacts {
  type: string
  releaseInfo?: string
  genres?: string[]
}

export interface FilteredLibrary {
  /** Places in the library. */
  matches: number[]
  /** The values each filter can take with the other filters as they are. */
  types: string[]
  genres: string[]
  decades: number[]
  years: number[]
}

export function filterLibrary(items: LibraryFacts[], filter: LibraryFilter): FilteredLibrary {
  return coreValue<FilteredLibrary>({
    type: "filterLibrary",
    items: items.map(({ type, releaseInfo, genres }) => ({ type, releaseInfo, genres: genres ?? [] })),
    filter,
  })
}

export function typeLabel(type: string): string {
  return type === "movie" ? "Movies" : "Series"
}

/** The filters that are on, in the order the panel lists them. */
export function filterLabels({ type, genre, decade, year }: LibraryFilter): string[] {
  return [type && typeLabel(type), genre, year ? String(year) : decade && `${decade}s`].filter(
    (label): label is string => Boolean(label),
  )
}
