import { useEffect, useEffectEvent, useRef, useState } from "react"
import { ChevronLeft, ChevronRight, Star } from "lucide-react"
import type { CatalogItem } from "../lib/core"
import { ratingOf } from "../lib/home-hero"
import { useDarkLogo } from "../lib/logo-contrast"
import { normalizeMetaItem } from "../lib/metadata"
import { readPreferences } from "../lib/preferences"
import { cn } from "../lib/utils"
import { LibraryToggle } from "./library-toggle"
import { Button } from "./ui/button"

/** How long a title stays before the next one comes. */
const STAY_MS = 8_000
const SWIPE_PX = 40

/**
 * Large titles above the rows, in a circle. Without `items` it holds their place while they load.
 * `covered` says that something else is open on top.
 */
export function HomeHero({
  items,
  index,
  onIndexChange,
  covered,
  profileId,
  onSelect,
}: {
  items: CatalogItem[]
  index: number
  onIndexChange: (index: number) => void
  covered: boolean
  profileId: string
  onSelect: (item: CatalogItem) => void
}) {
  const [hovered, setHovered] = useState(false)
  const [focused, setFocused] = useState(false)
  const touch = useRef<{ x: number; y: number }>(undefined)
  const count = items.length
  const show = (next: number) => onIndexChange((next + count) % count)
  const waits = covered || hovered || focused || count < 2
  const advance = useEffectEvent(() => {
    if (!document.hidden) show(index + 1)
  })
  useEffect(() => {
    if (waits || reducesMotion()) return
    const timer = window.setInterval(advance, STAY_MS)
    return () => window.clearInterval(timer)
  }, [waits, index])

  const item = items[index]
  return (
    <section
      aria-label="Featured titles"
      className="relative -mx-4 -mt-8 h-[clamp(20rem,58vh,36rem)] touch-pan-y sm:-mx-6 2xl:-mx-8"
      onPointerEnter={() => setHovered(true)}
      onPointerLeave={() => setHovered(false)}
      // A click leaves the focus on a button. Only the keyboard's focus means that someone is here.
      onFocus={(event) => setFocused(event.target.matches(":focus-visible"))}
      onBlur={() => setFocused(false)}
      onTouchStart={({ touches }) => {
        touch.current = { x: touches[0]!.clientX, y: touches[0]!.clientY }
      }}
      onTouchEnd={({ changedTouches }) => {
        if (!touch.current || count < 2) return
        const x = changedTouches[0]!.clientX - touch.current.x
        const y = changedTouches[0]!.clientY - touch.current.y
        if (Math.abs(x) > SWIPE_PX && Math.abs(x) > Math.abs(y)) show(index + (x < 0 ? 1 : -1))
      }}
    >
      {items.map((each, at) => {
        // The ones next to it are there already, so that they are loaded when their turn comes.
        const away = Math.min((at - index + count) % count, (index - at + count) % count)
        return (
          away < 2 && (
            <HeroPicture item={each} shown={at === index} key={`${each.type}:${each.id}`} />
          )
        )
      })}
      {item && (
        <HeroTitle
          item={item}
          profileId={profileId}
          onSelect={onSelect}
          key={`${item.type}:${item.id}`}
        />
      )}
      {count > 1 && (
        <div className="absolute bottom-2 right-4 flex h-10 items-center gap-1 max-sm:hidden sm:right-6 2xl:right-8">
          <Button
            variant="ghost"
            size="icon"
            aria-label="Previous title"
            onClick={() => show(index - 1)}
          >
            <ChevronLeft size={18} />
          </Button>
          <HeroDots items={items} index={index} onShow={show} />
          <Button
            variant="ghost"
            size="icon"
            aria-label="Next title"
            onClick={() => show(index + 1)}
          >
            <ChevronRight size={18} />
          </Button>
        </div>
      )}
      {count > 1 && (
        <div className="absolute -bottom-5 left-[11px] sm:hidden">
          <HeroDots items={items} index={index} onShow={show} />
        </div>
      )}
    </section>
  )
}

const reducesMotion = () =>
  readPreferences().reducedMotion || window.matchMedia("(prefers-reduced-motion: reduce)").matches

function HeroDots({
  items,
  index,
  onShow,
}: {
  items: CatalogItem[]
  index: number
  onShow: (index: number) => void
}) {
  return (
    <div className="flex">
      {items.map((item, at) => (
        <button
          type="button"
          className="group grid h-6 w-4 cursor-pointer place-items-center rounded"
          aria-label={item.name}
          aria-current={at === index}
          onClick={() => onShow(at)}
          key={`${item.type}:${item.id}`}
        >
          <span
            className={cn(
              "size-1.5 rounded-full bg-white",
              at !== index && "opacity-35 group-hover:opacity-70",
            )}
          />
        </button>
      ))}
    </div>
  )
}

function HeroPicture({ item, shown }: { item: CatalogItem; shown: boolean }) {
  return (
    <img
      className={cn(
        "absolute inset-0 h-full w-full object-cover object-[center_20%] transition-opacity duration-700 motion-reduce:transition-none [mask-image:linear-gradient(to_bottom,black_45%,transparent)]",
        !shown && "opacity-0",
      )}
      src={normalizeMetaItem(item, item).background}
      alt=""
      referrerPolicy="no-referrer"
    />
  )
}

function HeroTitle({
  item,
  profileId,
  onSelect,
}: {
  item: CatalogItem
  profileId: string
  onSelect: (item: CatalogItem) => void
}) {
  const meta = normalizeMetaItem(item, item)
  const [logoFailed, setLogoFailed] = useState(false)
  const darkLogo = useDarkLogo(meta.logo)
  const rating = ratingOf(meta)
  const facts = [meta.releaseInfo, meta.runtime, meta.genres?.slice(0, 2).join(", ")].filter(
    Boolean,
  )
  return (
    <>
      <div className="absolute inset-0 bg-gradient-to-r from-black/75 via-black/30 to-transparent [mask-image:linear-gradient(to_bottom,black_60%,transparent)]" />
      <div className="absolute inset-x-4 bottom-2 max-w-xl sm:inset-x-6 2xl:inset-x-8">
        <h2
          className={cn(
            meta.logo && !logoFailed && "sr-only",
            "line-clamp-2 font-display text-4xl font-semibold leading-tight tracking-tight sm:text-5xl",
          )}
        >
          {meta.name}
        </h2>
        {meta.logo && !logoFailed && (
          <img
            className={cn(
              "h-20 max-w-[min(24rem,75vw)] object-contain object-left-bottom drop-shadow-[0_2px_18px_rgba(0,0,0,.7)] sm:h-28",
              darkLogo && "brightness-0 invert",
            )}
            src={meta.logo}
            alt=""
            referrerPolicy="no-referrer"
            onError={() => setLogoFailed(true)}
          />
        )}
        <div className="mt-4 flex flex-wrap items-center gap-x-4 gap-y-1 text-sm font-medium text-zinc-200">
          {facts.map((fact) => (
            <span key={fact}>{fact}</span>
          ))}
          {rating && (
            <span className="flex items-center gap-1.5 tabular-nums" title={`IMDb ${rating}`}>
              <Star className="fill-current text-zinc-300" size={13} aria-hidden="true" />
              <span className="sr-only">IMDb rating </span>
              {rating}
            </span>
          )}
        </div>
        {meta.description && (
          <p className="mt-2 line-clamp-2 text-[15px] leading-6 text-zinc-200">
            {meta.description}
          </p>
        )}
        <div className="mt-5 flex gap-2">
          <Button onClick={() => onSelect(item)}>Details</Button>
          <LibraryToggle profileId={profileId} item={item} />
        </div>
      </div>
    </>
  )
}
