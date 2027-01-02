import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query"
import { api } from "./api"

/** The user's own rating of a title, the same on every connected tracker. */
export interface SavedRating {
  /** 1-10. MDBList can have half points. */
  rating: number | null
  /** The names of the connected trackers. Empty for titles that they do not know. */
  services: string[]
  /** What a tracker did not load or save. */
  error: string | null
}

export interface RatedTitle {
  type: string
  id: string
}

const queryKey = (profileId: string, title: RatedTitle) =>
  ["title-rating", profileId, title.type, title.id] as const

export function useTitleRating(profileId: string, title: RatedTitle) {
  return useQuery({
    queryKey: queryKey(profileId, title),
    enabled: /^tt\d+$/.test(title.id) && (title.type === "movie" || title.type === "series"),
    queryFn: () =>
      api<SavedRating>(
        `/v1/profiles/${profileId}/integrations/rating?${new URLSearchParams({
          mediaType: title.type,
          mediaId: title.id,
        })}`,
      ),
    // It may have changed on a tracker. Older servers answer with an error, which hides the control.
    staleTime: 0,
    retry: false,
  })
}

/**
 * Rates the title on every connected tracker, or removes the rating with `null`.
 * The answer's `error` names the trackers that did not save it.
 */
export function useRateTitle(profileId: string, title: RatedTitle) {
  const queryClient = useQueryClient()
  const key = queryKey(profileId, title)
  return useMutation({
    mutationFn: async (rating: number | null) => {
      // A lookup that started earlier would bring the old rating back.
      await queryClient.cancelQueries({ queryKey: key })
      return api<SavedRating>(`/v1/profiles/${profileId}/integrations/rating`, {
        method: "PUT",
        body: JSON.stringify({ mediaType: title.type, mediaId: title.id, rating }),
      })
    },
    onSuccess: (saved) => queryClient.setQueryData<SavedRating>(key, { ...saved, error: null }),
  })
}
