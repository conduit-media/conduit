import { useLayoutEffect, useRef, useState } from "react"
import { posterColumnsForWidth } from "./poster-layout"

/** How many posters fit next to each other in a Home row. */
export function useShelfColumns() {
  const ref = useRef<HTMLElement>(null)
  const [columns, setColumns] = useState(6)
  // Before paint: a row that scrolls back in at the wrong height pushes the page down, so Home
  // cannot be scrolled up.
  useLayoutEffect(() => {
    const el = ref.current
    if (!el) return
    const update = () => {
      setColumns(posterColumnsForWidth(el.clientWidth))
    }
    update()
    const ro = typeof ResizeObserver === "undefined" ? undefined : new ResizeObserver(update)
    if (el) ro?.observe(el)
    window.addEventListener("resize", update)
    return () => {
      ro?.disconnect()
      window.removeEventListener("resize", update)
    }
  }, [])
  return { ref, columns }
}
