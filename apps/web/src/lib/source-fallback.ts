import {
  type AutoSelectableStream,
  playbackSourceForStream,
  rankAutomaticStreams,
} from "./stream-selection"

/** How many other sources may be tried after one fails. 0 turns it off. */
export const SOURCE_FALLBACK_CHOICES = [0, 1, 2, 3, 5, 10]
/** How long a playing video may wait with nothing arriving before its source counts as failed. */
export const SOURCE_STALL_TIMEOUT_MS = 20_000
/** The same for a source picked by hand that has not started yet. */
export const SOURCE_START_TIMEOUT_MS = 30_000

export function sourceFallbackLabel(tries: number): string {
  if (tries === 0) return "Off"
  return tries === 1 ? "1 source" : `${tries} sources`
}

/** What a source is called in a sentence. Add-ons spread the name over several lines. */
export function sourceLabel(stream: AutoSelectableStream): string {
  return (stream.name || stream.title || "").trim().split(/\s+/).join(" ") || stream.addonName
}

function sourceKey(stream: AutoSelectableStream): string {
  return playbackSourceForStream(stream)?.sourceKey ?? stream.key
}

/** Which sources failed for the current video, and how many others were tried in their place. */
export class SourceFallback {
  private videoId?: string
  private readonly failed = new Set<string>()
  private tries = 0
  private noneLeft = false

  failedFor(videoId: string): boolean {
    return this.videoId === videoId && this.failed.size > 0
  }

  /** Sources that failed for one video say nothing about another one. */
  follow(videoId: string): void {
    if (this.videoId !== videoId) this.clear()
    this.videoId = videoId
  }

  clear(): void {
    this.failed.clear()
    this.restart()
  }

  /** The viewer chose what happens next, so the count starts over. Failed sources stay excluded. */
  restart(): void {
    this.tries = 0
    this.noneLeft = false
  }

  markFailed(stream: AutoSelectableStream): void {
    this.failed.add(sourceKey(stream))
  }

  /**
   * The source most like [failed] that has not failed yet, counted as one try. A media server that
   * failed is probably down, so its other qualities come last.
   */
  next<T extends AutoSelectableStream>(streams: T[], failed: T, limit: number): T | undefined {
    if (this.tries >= limit) return undefined
    const hasFailed = (stream: T) => this.failed.has(sourceKey(stream))
    const servers = new Set(
      streams
        .filter((stream) => stream.mediaServer && hasFailed(stream))
        .map(({ addonId }) => addonId),
    )
    const left = rankAutomaticStreams(streams, playbackSourceForStream(failed)).filter(
      (stream) => !hasFailed(stream),
    )
    const next = left.find(({ addonId }) => !servers.has(addonId)) ?? left[0]
    if (next) this.tries += 1
    this.noneLeft = !next
    return next
  }

  /** Why [next] found nothing. */
  exhaustedMessage(): string {
    if (this.tries === 0)
      return this.noneLeft
        ? "The source failed, and there are no others to try."
        : "The source could not be started. Choose another source below."
    const sources = this.tries === 1 ? "1 other source" : `${this.tries} other sources`
    return this.noneLeft
      ? `Tried ${sources}. There are no more to try.`
      : `Stopped after trying ${sources}. Choose one below.`
  }
}
