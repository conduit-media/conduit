import type { ReactNode } from "react"
import { SlidersHorizontal } from "lucide-react"
import { filterLabels, typeLabel, type FilteredLibrary, type LibraryFilter } from "../lib/library-filter"
import { cn } from "../lib/utils"
import { Button } from "./ui/button"

export const LIBRARY_FILTERS_ID = "library-filters"

export function LibraryFilterButton({
  filter,
  open,
  onToggle,
}: {
  filter: LibraryFilter
  open: boolean
  onToggle: () => void
}) {
  const count = filterLabels(filter).length
  return (
    <button
      type="button"
      aria-label={count ? `Filters, ${count} on` : "Filters"}
      title="Filters"
      aria-expanded={open}
      aria-controls={LIBRARY_FILTERS_ID}
      className={cn(
        "grid size-10 shrink-0 place-items-center rounded-lg border border-zinc-800 bg-zinc-900 outline-none transition hover:border-zinc-700 focus-visible:border-amber-400/70 focus-visible:ring-2 focus-visible:ring-amber-400/15",
        open && "border-zinc-600 hover:border-zinc-600",
      )}
      onClick={onToggle}
    >
      <SlidersHorizontal size={18} className={count ? "text-amber-400" : "text-zinc-100"} />
    </button>
  )
}

/** Names the filters that are on, and turns them all off. */
export function LibraryFilterSummary({
  filter,
  onClear,
}: {
  filter: LibraryFilter
  onClear: () => void
}) {
  const labels = filterLabels(filter)
  if (!labels.length) return null
  return (
    <div className="flex min-w-0 basis-full items-center gap-1 text-sm text-zinc-100 sm:basis-auto">
      <span className="truncate">{labels.join(", ")}</span>
      <Button variant="ghost" size="sm" className="shrink-0 text-sm" onClick={onClear}>
        Clear
      </Button>
    </div>
  )
}

export function LibraryFilterPanel({
  filter,
  choices,
  genres,
  onChange,
}: {
  filter: LibraryFilter
  choices: FilteredLibrary
  /** Genres come from the add-ons, so they can arrive later than the rest. */
  genres: "loading" | "ready"
  onChange: (filter: LibraryFilter) => void
}) {
  const toggled = <Value,>(chosen: Value | undefined, value: Value) => (chosen === value ? undefined : value)
  return (
    <section
      id={LIBRARY_FILTERS_ID}
      aria-label="Filters"
      className="mt-3 grid gap-4 rounded-lg border border-zinc-800 p-4"
    >
      {choices.types.length > 1 && (
        <ChoiceRow label="Type">
          {choices.types.map((type) => (
            <Choice
              key={type}
              chosen={filter.type === type}
              onClick={() => onChange({ ...filter, type: toggled(filter.type, type) })}
            >
              {typeLabel(type)}
            </Choice>
          ))}
        </ChoiceRow>
      )}
      <ChoiceRow label="Genre">
        {choices.genres.map((genre) => (
          <Choice
            key={genre}
            chosen={filter.genre === genre}
            onClick={() => onChange({ ...filter, genre: toggled(filter.genre, genre) })}
          >
            {genre}
          </Choice>
        ))}
        {!choices.genres.length && (
          <p className="text-sm leading-8 text-zinc-400">
            {genres === "loading" ? "Loading genres…" : "None found"}
          </p>
        )}
      </ChoiceRow>
      {choices.decades.length > 0 && (
        <ChoiceRow label="Year">
          {choices.decades.map((decade) => (
            <Choice
              key={decade}
              chosen={filter.decade === decade}
              onClick={() =>
                onChange({ ...filter, decade: toggled(filter.decade, decade), year: undefined })
              }
            >
              {decade}s
            </Choice>
          ))}
          {choices.years.length > 0 && (
            <div className="mt-1.5 flex basis-full flex-wrap gap-1.5">
              {choices.years.map((year) => (
                <Choice
                  key={year}
                  chosen={filter.year === year}
                  onClick={() => onChange({ ...filter, year: toggled(filter.year, year) })}
                >
                  {year}
                </Choice>
              ))}
            </div>
          )}
        </ChoiceRow>
      )}
    </section>
  )
}

function ChoiceRow({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div role="group" aria-label={label} className="grid gap-1.5 sm:grid-cols-[4rem_minmax(0,1fr)]">
      <span className="text-sm text-zinc-400 sm:leading-8">{label}</span>
      <div className="flex flex-wrap gap-1.5">{children}</div>
    </div>
  )
}

function Choice({
  chosen,
  onClick,
  children,
}: {
  chosen: boolean
  onClick: () => void
  children: ReactNode
}) {
  return (
    <Button
      size="sm"
      variant={chosen ? "default" : "secondary"}
      aria-pressed={chosen}
      className="text-sm"
      onClick={onClick}
    >
      {children}
    </Button>
  )
}
