import { useLayoutEffect, useRef, useState, type ReactNode } from "react"
import { ChevronLeft, ChevronRight, LayoutGrid, Rows3 } from "lucide-react"
import { libraryStatuses, type LibraryStatus } from "../lib/library-status"
import { posterColumnsForWidth } from "../lib/poster-layout"

export interface LibraryShelf<T> {
  status: LibraryStatus
  items: T[]
}

/** Switches between the grid and the shelves. */
export function LibraryViewToggle({
  byStatus,
  onChange,
}: {
  byStatus: boolean
  onChange: (byStatus: boolean) => void
}) {
  const label = byStatus ? "Show as one grid" : "Group by status"
  const Icon = byStatus ? LayoutGrid : Rows3
  return (
    <button
      type="button"
      className="grid size-10 place-items-center rounded-lg text-zinc-400 transition hover:bg-zinc-800 hover:text-white focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-amber-400"
      aria-label={label}
      title={label}
      onClick={() => onChange(!byStatus)}
    >
      <Icon size={20} />
    </button>
  )
}

/** One row of posters for each status that has titles. */
export function LibraryShelves<T>({
  shelves,
  itemKey,
  renderItem,
  onOpen,
}: {
  shelves: LibraryShelf<T>[]
  itemKey: (item: T) => string
  renderItem: (item: T) => ReactNode
  onOpen: (status: LibraryStatus) => void
}) {
  const ref = useRef<HTMLDivElement>(null)
  const [columns, setColumns] = useState(() => posterColumnsForWidth(window.innerWidth))
  useLayoutEffect(() => {
    const element = ref.current
    if (!element) return
    const update = () => setColumns(posterColumnsForWidth(element.clientWidth))
    update()
    const observer = typeof ResizeObserver === "undefined" ? undefined : new ResizeObserver(update)
    observer?.observe(element)
    return () => observer?.disconnect()
  }, [])
  return (
    <div ref={ref} className="space-y-9">
      {shelves.map(({ status, items }) => (
        <section key={status} aria-label={libraryStatuses[status]}>
          <div className="mb-4 flex items-center justify-between gap-4">
            <h2 className="font-display text-xl font-semibold">
              {libraryStatuses[status]}
              <span className="ml-2 text-base font-medium text-zinc-400">{items.length}</span>
            </h2>
            {items.length > columns && (
              <button
                className="flex items-center gap-0.5 text-sm font-medium text-zinc-400 transition hover:text-white"
                onClick={() => onOpen(status)}
              >
                See all
                <ChevronRight size={15} />
              </button>
            )}
          </div>
          <div
            className="grid gap-x-3"
            style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
          >
            {items.slice(0, columns).map((item) => (
              <div className="group relative" key={itemKey(item)}>
                {renderItem(item)}
              </div>
            ))}
          </div>
        </section>
      ))}
    </div>
  )
}

/** Above the grid of one status. Goes back to all of them. */
export function LibraryStatusHeading({
  status,
  onBack,
}: {
  status: LibraryStatus
  onBack: () => void
}) {
  return (
    <button
      className="-ml-1 mt-9 flex items-center gap-1 font-display text-xl font-semibold transition hover:text-zinc-300"
      aria-label="Back to all statuses"
      onClick={onBack}
    >
      <ChevronLeft size={20} />
      {libraryStatuses[status]}
    </button>
  )
}
