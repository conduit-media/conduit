import { useState } from "react"
import { Star } from "lucide-react"
import { apiErrorMessage } from "../lib/api"
import {
  useRateTitle,
  useTitleRating,
  type RatedTitle,
  type SavedRating,
} from "../lib/title-rating"
import { cn } from "../lib/utils"
import { Button } from "./ui/button"
import { Dialog } from "./ui/dialog"

const SCALE = Array.from({ length: 10 }, (_, index) => index + 1)

type NamedTitle = RatedTitle & { name: string }

/** Shows the user's rating and opens the window that changes it. Absent without a connected tracker. */
export function TitleRating({ profileId, title }: { profileId: string; title: NamedTitle }) {
  const [open, setOpen] = useState(false)
  const saved = useTitleRating(profileId, title).data
  if (!saved?.services.length) return null

  const rated = saved.rating !== null
  return (
    <>
      <Button
        type="button"
        variant="secondary"
        className={cn(rated && "text-amber-300")}
        aria-haspopup="dialog"
        aria-label={rated ? `Your rating: ${saved.rating} of 10` : `Rate ${title.name}`}
        onClick={() => setOpen(true)}
      >
        <Star className={cn(rated && "fill-current")} size={16} />
        {rated ? `${saved.rating}/10` : "Rate"}
      </Button>
      {open && (
        <RatingDialog
          profileId={profileId}
          title={title}
          saved={saved}
          onClose={() => setOpen(false)}
        />
      )}
    </>
  )
}

function RatingDialog({
  profileId,
  title,
  saved,
  onClose,
}: {
  profileId: string
  title: NamedTitle
  saved: SavedRating
  onClose: () => void
}) {
  const rate = useRateTitle(profileId, title)
  const [score, setScore] = useState(saved.rating)
  const [hovered, setHovered] = useState<number>()
  const save = (rating: number | null) =>
    rate.mutate(rating, { onSuccess: ({ error }) => !error && onClose() })
  const error = rate.isError
    ? // A TypeError is a request that did not reach the server.
      apiErrorMessage(
        rate.error instanceof TypeError ? undefined : rate.error,
        "The rating was not saved. Try again.",
      )
    : rate.isPending
      ? null
      : (rate.data ?? saved).error

  return (
    <Dialog title={`Rate ${title.name}`} busy={rate.isPending} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          if (score !== null) save(score)
        }}
      >
        <p className="text-center font-display text-6xl font-semibold tabular-nums">
          {hovered ?? score ?? "–"}
          <span className="ml-1 text-2xl text-zinc-400">/10</span>
        </p>
        <fieldset
          className="relative mx-auto mt-4 w-fit rounded-lg has-[:focus-visible]:ring-2 has-[:focus-visible]:ring-amber-400"
          disabled={rate.isPending}
          onPointerLeave={() => setHovered(undefined)}
        >
          <legend className="sr-only">Your rating</legend>
          <Stars score={hovered ?? score ?? 0} />
          {/* Each half star is a choice. */}
          <div className="absolute inset-0 grid grid-cols-10">
            {SCALE.map((value) => (
              <label
                key={value}
                className="cursor-pointer"
                onPointerEnter={(event) => event.pointerType === "mouse" && setHovered(value)}
              >
                <input
                  type="radio"
                  name="rating"
                  className="sr-only"
                  aria-label={`${value} of 10`}
                  autoFocus={value === Math.round(score ?? 1)}
                  checked={score === value}
                  onChange={() => setScore(value)}
                />
              </label>
            ))}
          </div>
        </fieldset>
        <p className="mt-4 text-center text-sm text-zinc-300">
          Saves to {saved.services.join(", ")}
        </p>
        {error && (
          <p role="alert" className="mt-2 text-center text-sm text-red-400">
            {error}
          </p>
        )}
        <div className="mt-5 flex justify-end gap-2">
          {saved.rating !== null && (
            <Button
              type="button"
              variant="secondary"
              disabled={rate.isPending}
              onClick={() => save(null)}
            >
              Remove
            </Button>
          )}
          {/* Trackers only take whole points. */}
          <Button type="submit" disabled={rate.isPending || !Number.isInteger(score)}>
            Save
          </Button>
        </div>
      </form>
    </Dialog>
  )
}

/** Five stars, each worth two points. */
function Stars({ score }: { score: number }) {
  return (
    <div className="flex" aria-hidden="true">
      {[0, 2, 4, 6, 8].map((below) => (
        <span key={below} className="relative block p-1">
          <Star className="text-zinc-600" size={48} strokeWidth={1.5} />
          <span
            className="absolute inset-y-1 left-1 overflow-hidden"
            style={{ width: Math.min(Math.max(score - below, 0), 2) * 24 }}
          >
            <Star className="fill-amber-400 text-amber-400" size={48} strokeWidth={1.5} />
          </span>
        </span>
      ))}
    </div>
  )
}
