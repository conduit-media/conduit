import { useCallback, useEffect, useEffectEvent, useMemo, useRef, useState } from "react"
import {
  Captions,
  Languages,
  Pause,
  PictureInPicture,
  Play,
  Settings2,
  SkipForward,
  UsersRound,
  Volume2,
  VolumeX,
  X,
} from "lucide-react"
import type Hls from "hls.js"
import type { InstalledAddon, PlaybackSource, PlayerArtwork, ProgressMetadata } from "../lib/api"
import { addonsForResource } from "../lib/addons"
import { loadSubtitles, type Subtitle, type Video } from "../lib/core"
import { isDesktop } from "../lib/desktop"
import { readPreferences, writePreferences } from "../lib/preferences"
import { playbackBufferState } from "../lib/playback-buffer"
import { browserPlaybackError } from "../lib/playback-compatibility"
import { playerHeading, type PlayerHeading } from "../lib/player-title"
import { SOURCE_STALL_TIMEOUT_MS, SOURCE_START_TIMEOUT_MS } from "../lib/source-fallback"
import { AUTO_SELECTION_STARTUP_TIMEOUT_MS } from "../lib/stream-selection"
import { subtitlePositionForVideoScale, videoObjectFit, type VideoScale } from "../lib/video-scale"
import { isLiveType } from "../lib/live-tv"
import { usePlaybackProgress } from "../lib/progress"
import { Button } from "./ui/button"
import { usePlayerMediaSession } from "../lib/media-session"
import {
  playerShortcut,
  steppedSpeed,
  steppedVolume,
  type PlayerShortcut,
} from "../lib/player-shortcuts"
import { PlayerFlash, usePlayerFlash } from "./player-flash"
import type { WebMediaEngine, WebSource } from "../lib/web-engine/engine"
import { IMAGE_TRACK_ID, MatroskaSubtitles, attachMatroskaSubtitles } from "../lib/web-engine/matroska-subtitles"
import {
  PLAYBACK_MEDIA_EVENTS,
  type PlaybackMedia,
  type PlaybackMediaEvent,
} from "../lib/web-engine/media"
import {
  choosePlaybackRoute,
  engineCanPlay,
  webEngineSupported,
  webGpuAvailable,
  type PlaybackRoute,
} from "../lib/web-engine/route"
import { DesktopPlayer } from "./desktop-player"
import { DesktopPlayerChromeTop } from "./desktop-player-chrome"
import {
  DesktopPlayerBufferingOverlay,
  DesktopPlayerOpeningOverlay,
} from "./desktop-player-overlays"
import {
  NextEpisodePrompt,
  PlayerEpisodeDrawer,
  nextControlLabel,
  type PlayerDrawerOpen,
  type PlayerQueue,
  type PlayerSeriesContext,
} from "./player-series"
import type { PlayerUpNext } from "../lib/queue"
import { QueueIcon, QueueNotice } from "./queue"
import { VideoScaleControl } from "./video-scale-control"
import { preferredSubtitle, subtitleLookup } from "../lib/subtitle-selection"
import { configuredTrackLanguage, matchesTrackLanguage } from "../lib/track-preference"
import { noteAutoplayedEpisode, shouldAskStillWatching } from "../lib/still-watching"
import {
  audioChoice,
  readTitlePlayback,
  rememberTitlePlayback,
  subtitleChoice,
  titleLanguagePreferences,
} from "../lib/title-playback"
import { SubtitlePicker } from "./subtitle-picker"
import { SubtitleSyncByEar } from "./subtitle-sync-by-ear"
import { autoSyncSubtitle, fetchVideoRange } from "../lib/subtitle-auto-sync"
import { AudioTrackRow } from "./audio-track-row"
import { audioTrackDisplay, type AudioTrackDisplay } from "../lib/audio-track-display"
import { partyPositionAt, type WatchPartySession, type WatchPartyMedia } from "../lib/watch-party"

interface PlayerSubtitle extends Subtitle {
  key: string
  display: string
  addonName?: string
  /** Found in the video by the browser. */
  embedded?: boolean
  /** Closed captions, which can be empty. */
  captions?: boolean
  /** PGS that this player draws itself. */
  image?: boolean
  /** A media server's copy of what is inside the video. */
  copy?: boolean
}

function separateSubtitle(
  { embedded: copy, ...subtitle }: Subtitle,
  index: number,
  provider: string,
  addonName = "",
): PlayerSubtitle {
  // Any add-on can send these, so odd values must not break the player.
  const text = (value: unknown) => (typeof value === "string" ? value : undefined)
  const label = text(subtitle.label)
  const lang =
    text(subtitle.lang) ??
    text(subtitle.language) ??
    text(subtitle.languageCode) ??
    text(subtitle.locale)
  const language = lang ?? label
  return {
    ...subtitle,
    lang,
    language: undefined,
    label,
    key: `${provider}:${subtitle.id || index}`,
    display: [languageName(language) || language || "Unknown", label !== language && label, addonName]
      .filter(Boolean)
      .join(" · "),
    addonName,
    copy,
  }
}

export interface SourceFailure {
  /** Seconds, once the video had started or sought there. */
  position?: number
  /** The viewer pressed "Try next source". */
  asked: boolean
}

interface AudioChoice {
  id: number
  display: AudioTrackDisplay
  /** The track's language and authored title, which per-title audio preferences match on. */
  language?: string
  label?: string
  kind: "hls" | "native" | "engine"
  disabled?: boolean
}

type TrackMenu = "audio" | "subtitles" | "quality"

const TRACK_MENU_TITLES: Record<TrackMenu, string> = {
  audio: "Audio",
  subtitles: "Subtitles",
  quality: "Quality",
}

/** The same video in another quality. */
export interface PlayerQuality {
  key: string
  label: string
  detail: string
  selected: boolean
  /** Goes on from that position, in seconds. */
  onSelect: (position?: number) => void
}

/** The version with image subtitles in the picture, or the return from it. */
interface BurnIn {
  /** Undefined after going back. */
  subtitle?: PlayerSubtitle
  /** What to show after going back, or what showed before. */
  pick?: string
  /** Goes on from here, in seconds. */
  position?: number
  /** Which of the original's audio tracks was playing. */
  audio?: number
  paused?: boolean
  rate?: number
}

const withAudio = (url: string, audio?: number) => (audio === undefined ? url : `${url}&audio=${audio}`)

/** Why the media server does not convert, or undefined when it does. */
async function burnInProblem(url: string): Promise<string | undefined> {
  const failed = "The media server could not show these subtitles."
  try {
    const response = await fetch(url)
    if (response.ok) return undefined
    const body = (await response.json()) as { message?: string }
    return body.message ?? failed
  } catch {
    return failed
  }
}

/** How long the engine may spend reading a source's headers before `<video>` takes over. */
const PROBE_TIMEOUT_MS = 10_000

export function Player({
  url,
  type,
  videoId,
  profileId,
  accountId = profileId,
  playbackSource,
  sourceSubtitles,
  sourceName,
  progressMetadata,
  artwork,
  addons,
  seriesContext,
  upNext,
  queue,
  onSelectEpisode,
  onNextEpisode,
  onEnded,
  autoRecoveryAttempt = false,
  onAutoRecoveryStarted,
  onAutoRecoveryFailed,
  onSourceFailed,
  qualities,
  startPosition,
  notice,
  onClose,
  partySession,
  onWatchParty,
  onRemoteMedia,
}: {
  accountId?: string
  url: string
  type: string
  videoId: string
  profileId: string
  playbackSource?: PlaybackSource
  /** Subtitles that belong to this source, and who offers it. */
  sourceSubtitles?: Subtitle[]
  sourceName?: string
  progressMetadata: ProgressMetadata
  artwork?: PlayerArtwork
  addons: InstalledAddon[]
  seriesContext?: PlayerSeriesContext
  upNext?: PlayerUpNext
  queue?: PlayerQueue
  onSelectEpisode?: (video: Video) => void | Promise<void>
  onNextEpisode?: () => void | Promise<void>
  onEnded?: (allowAutoplay?: boolean) => void | Promise<void>
  autoRecoveryAttempt?: boolean
  onAutoRecoveryStarted?: () => void
  onAutoRecoveryFailed?: (position?: number) => void
  onSourceFailed?: (failure: SourceFailure) => boolean
  qualities?: PlayerQuality[]
  startPosition?: number
  notice?: string
  onClose: () => void
  partySession?: WatchPartySession
  onWatchParty?: () => void
  onRemoteMedia?: (media?: WatchPartyMedia) => void
}) {
  const [burnIn, setBurnIn] = useState<BurnIn & { source: string }>()
  // Another source starts without, and so does this one when it is chosen again.
  if (burnIn && burnIn.source !== url) setBurnIn(undefined)
  const current = burnIn?.source === url ? burnIn : undefined
  if (isDesktop()) {
    return (
      <DesktopPlayer
        accountId={accountId}
        url={url}
        type={type}
        videoId={videoId}
        profileId={profileId}
        playbackSource={playbackSource}
        progressMetadata={progressMetadata}
        artwork={artwork}
        addons={addons}
        seriesContext={partySession?.role === "guest" ? undefined : seriesContext}
        upNext={partySession?.role === "guest" ? undefined : upNext}
        queue={partySession?.role === "guest" ? undefined : queue}
        onSelectEpisode={partySession?.role === "guest" ? undefined : onSelectEpisode}
        onNextEpisode={partySession?.role === "guest" ? undefined : onNextEpisode}
        onEnded={onEnded}
        autoRecoveryAttempt={autoRecoveryAttempt}
        onAutoRecoveryStarted={onAutoRecoveryStarted}
        onAutoRecoveryFailed={onAutoRecoveryFailed}
        onClose={onClose}
        partySession={partySession}
        onWatchParty={onWatchParty}
        onRemoteMedia={onRemoteMedia}
      />
    )
  }
  return (
    <WebPlayer
      accountId={accountId}
      url={current?.subtitle?.burnIn ? withAudio(current.subtitle.burnIn, current.audio) : url}
      burnIn={current}
      onBurnIn={(change) => setBurnIn({ ...change, source: url })}
      type={type}
      videoId={videoId}
      profileId={profileId}
      playbackSource={playbackSource}
      sourceSubtitles={sourceSubtitles}
      sourceName={sourceName}
      progressMetadata={progressMetadata}
      artwork={artwork}
      addons={addons}
      seriesContext={partySession?.role === "guest" ? undefined : seriesContext}
      upNext={partySession?.role === "guest" ? undefined : upNext}
      queue={partySession?.role === "guest" ? undefined : queue}
      onSelectEpisode={partySession?.role === "guest" ? undefined : onSelectEpisode}
      onNextEpisode={partySession?.role === "guest" ? undefined : onNextEpisode}
      onEnded={onEnded}
      autoRecoveryAttempt={autoRecoveryAttempt}
      onAutoRecoveryStarted={onAutoRecoveryStarted}
      onAutoRecoveryFailed={onAutoRecoveryFailed}
      onSourceFailed={onSourceFailed}
      qualities={qualities}
      startPosition={current ? current.position : startPosition}
      notice={notice}
      onClose={onClose}
      partySession={partySession}
      onWatchParty={onWatchParty}
      onRemoteMedia={onRemoteMedia}
    />
  )
}

function WebPlayer({
  url,
  burnIn,
  onBurnIn,
  type,
  videoId,
  profileId,
  accountId = profileId,
  playbackSource,
  sourceSubtitles,
  sourceName,
  progressMetadata,
  artwork,
  addons,
  seriesContext,
  upNext,
  queue,
  onSelectEpisode,
  onNextEpisode,
  onEnded,
  autoRecoveryAttempt = false,
  onAutoRecoveryStarted,
  onAutoRecoveryFailed,
  onSourceFailed,
  qualities,
  startPosition,
  notice,
  onClose,
  partySession,
  onWatchParty,
  onRemoteMedia,
}: {
  accountId?: string
  url: string
  burnIn?: BurnIn
  onBurnIn: (change: BurnIn) => void
  type: string
  videoId: string
  profileId: string
  playbackSource?: PlaybackSource
  /** Subtitles that belong to this source, and who offers it. */
  sourceSubtitles?: Subtitle[]
  sourceName?: string
  progressMetadata: ProgressMetadata
  artwork?: PlayerArtwork
  addons: InstalledAddon[]
  seriesContext?: PlayerSeriesContext
  upNext?: PlayerUpNext
  queue?: PlayerQueue
  onSelectEpisode?: (video: Video) => void | Promise<void>
  onNextEpisode?: () => void | Promise<void>
  onEnded?: (allowAutoplay?: boolean) => void | Promise<void>
  autoRecoveryAttempt?: boolean
  onAutoRecoveryStarted?: () => void
  onAutoRecoveryFailed?: (position?: number) => void
  onSourceFailed?: (failure: SourceFailure) => boolean
  qualities?: PlayerQuality[]
  startPosition?: number
  notice?: string
  onClose: () => void
  partySession?: WatchPartySession
  onWatchParty?: () => void
  onRemoteMedia?: (media?: WatchPartyMedia) => void
}) {
  const preferences = readPreferences()
  // Read once per stream so a pick during playback does not re-run automatic selection.
  const titleChoices = useMemo(
    () => readTitlePlayback(profileId, progressMetadata.mediaId),
    [profileId, progressMetadata.mediaId, url],
  )
  const languages = titleLanguagePreferences(preferences, titleChoices)
  const [subtitleDelayMs, setSubtitleDelayMs] = useState(titleChoices.subtitleDelayMs ?? 0)
  const subtitleDelaySeconds = useRef(subtitleDelayMs / 1000)
  subtitleDelaySeconds.current = subtitleDelayMs / 1000
  const [syncByEarOpen, setSyncByEarOpen] = useState(false)
  const changeSubtitleDelay = (value: number) => {
    setSubtitleDelayMs(value)
    rememberTitlePlayback(profileId, progressMetadata.mediaId, { subtitleDelayMs: value })
  }
  const live = isLiveType(type)
  const heading = playerHeading(progressMetadata)
  const shellRef = useRef<HTMLDivElement>(null)
  const videoRef = useRef<HTMLVideoElement>(null)
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const imageSubtitlesRef = useRef<HTMLCanvasElement>(null)
  // The element or engine currently playing. Playback controls go through it, while
  // text tracks and hls.js stay on the `<video>` element.
  const mediaRef = useRef<PlaybackMedia | null>(null)
  const engineRef = useRef<WebMediaEngine | null>(null)
  const [media, setMedia] = useState<PlaybackMedia>()
  const [route, setRoute] = useState<PlaybackRoute>("native")
  // Starts the other route once if the first one fails before playback begins.
  const fallbackRef = useRef<(() => void) | undefined>(undefined)
  const hlsRef = useRef<Hls | null>(null)
  const subtitleObjectUrl = useRef<string | null>(null)
  const [playing, setPlaying] = useState(false)
  const [waiting, setWaiting] = useState(true)
  const [playbackError, setPlaybackError] = useState<string>()
  const [currentTime, setCurrentTime] = useState(0)
  const [duration, setDuration] = useState(0)
  const [bufferedEnd, setBufferedEnd] = useState(0)
  const [volume, setVolume] = useState(preferences.volume / 100)
  const [muted, setMuted] = useState(false)
  const [trackMenu, setTrackMenu] = useState<TrackMenu>()
  const [foundSubtitles, setSubtitles] = useState<PlayerSubtitle[]>([])
  const [selectedSubtitle, setSelectedSubtitle] = useState("off")
  const subtitles = useMemo(() => {
    const inVideo = foundSubtitles.some((subtitle) => subtitle.embedded && !subtitle.captions)
    const own = (Array.isArray(sourceSubtitles) ? sourceSubtitles : [])
      // Any add-on can send these, so odd ones must not break the player.
      .filter((subtitle) => typeof (subtitle?.url || subtitle?.burnIn) === "string")
      .map((subtitle, index) => separateSubtitle(subtitle, index, "source", sourceName))
      // The one that is showing stays.
      .filter((subtitle) => !(inVideo && subtitle.copy) || subtitle.key === selectedSubtitle)
    const urls = new Set(own.map((subtitle) => subtitle.url))
    return [...own, ...foundSubtitles.filter((subtitle) => !urls.has(subtitle.url))]
  }, [foundSubtitles, selectedSubtitle, sourceName, sourceSubtitles])
  const [subtitleError, setSubtitleError] = useState<string>()
  const [subtitleLoading, setSubtitleLoading] = useState(true)
  const [subtitleMetadataReady, setSubtitleMetadataReady] = useState(false)
  const subtitleSelectionGeneration = useRef(0)
  /** Counts what makes the media server's answer about image subtitles too late. */
  const burnInCheck = useRef(0)
  const manualSubtitleSelection = useRef(false)
  /** Waits for the version without subtitles in the picture to list it. */
  const pendingPick = useRef<string | undefined>(undefined)
  const lastAutomaticSubtitle = useRef<string | null | undefined>(undefined)
  const embeddedDiscoveryReady = useRef(false)
  const addonLookupReady = useRef(false)
  const externalSubtitleTrack = useRef<HTMLTrackElement | null>(null)
  const addonTextTracks = useRef(new WeakSet<TextTrack>())
  const [subtitlePosition, setSubtitlePosition] = useState(preferences.subtitlePosition)
  const [audioChoices, setAudioChoices] = useState<AudioChoice[]>([])
  const [selectedAudio, setSelectedAudio] = useState<number>()
  const preferredAudioApplied = useRef(false)
  const preferredAudioLanguage = useRef<string | undefined>(undefined)
  preferredAudioLanguage.current = configuredTrackLanguage(languages.audioLanguage)
  const [videoScale, setVideoScale] = useState<VideoScale>("fit")
  const [episodeDrawerOpen, setEpisodeDrawerOpen] = useState<PlayerDrawerOpen>(false)
  const nextTransitionSuppressed = useRef(false)
  const nextTransitionRequested = useRef(false)
  const [playbackStarted, setPlaybackStarted] = useState(false)
  const applyingPartyUpdate = useRef(false)
  const lastSubtitle = useRef<string | undefined>(undefined)
  const [flashMessage, flash] = usePlayerFlash()
  const { progress, save: saveProgress } = usePlaybackProgress(
    profileId,
    videoId,
    progressMetadata,
    playbackStarted ? playbackSource : undefined,
    accountId,
  )
  const resumed = useRef(false)
  const autoRecoveryStarted = useRef(false)
  const autoRecoveryFailureReported = useRef(false)
  const autoRecoveryAttemptRef = useRef(autoRecoveryAttempt)
  const onAutoRecoveryStartedRef = useRef(onAutoRecoveryStarted)
  const onAutoRecoveryFailedRef = useRef(onAutoRecoveryFailed)
  autoRecoveryAttemptRef.current = autoRecoveryAttempt
  onAutoRecoveryStartedRef.current = onAutoRecoveryStarted
  onAutoRecoveryFailedRef.current = onAutoRecoveryFailed

  const sourceFailed = useRef(false)
  // Before the saved position is known, the current one says nothing.
  const reachedPosition = () =>
    resumed.current || progress.isError ? mediaRef.current?.currentTime : undefined
  const waitForNextSource = () => {
    setPlaybackError(undefined)
    setPlaybackStarted(false)
    setWaiting(true)
    mediaRef.current?.pause()
  }
  /** Goes on from here with subtitles in the picture, or without them. */
  const restartWith = useEffectEvent((change: BurnIn) =>
    onBurnIn({
      position: reachedPosition() ?? startPosition,
      // A version that never played goes by the one before it.
      paused: playbackStarted ? mediaRef.current?.paused : burnIn?.paused,
      rate: playbackStarted ? mediaRef.current?.playbackRate : burnIn?.rate,
      audio: burnIn?.subtitle || !audioChoices.length ? burnIn?.audio : audioChoices.length > 1 ? selectedAudio : undefined,
      pick: burnIn?.subtitle ? burnIn.pick : selectedSubtitle,
      ...change,
    }),
  )
  /** Gives way to another source, or shows [message]. */
  const failSource = useEffectEvent((message: string) => {
    if (sourceFailed.current) return
    if (burnIn?.subtitle) {
      // The version without them still works.
      flash("The media server could not show these subtitles.", 4_000)
      restartWith({})
    } else if (autoRecoveryAttempt && !autoRecoveryStarted.current) {
      sourceFailed.current = true
      reportAutoRecoveryFailure()
      waitForNextSource()
    } else if (onSourceFailed?.({ position: reachedPosition(), asked: false })) {
      sourceFailed.current = true
      waitForNextSource()
    } else {
      setWaiting(false)
      setPlaybackError(message)
    }
  })

  const reportAutoRecoveryFailure = useCallback(() => {
    if (
      !autoRecoveryAttemptRef.current ||
      autoRecoveryStarted.current ||
      autoRecoveryFailureReported.current
    )
      return
    autoRecoveryFailureReported.current = true
    onAutoRecoveryFailedRef.current?.(resumed.current ? mediaRef.current?.currentTime : undefined)
  }, [])

  useEffect(() => {
    autoRecoveryStarted.current = false
    autoRecoveryFailureReported.current = false
    sourceFailed.current = false
    setPlaybackStarted(false)
  }, [url])

  const continueOnNextSource = useEffectEvent(() => {
    if (notice) flash(notice, 4_000)
    if (startPosition === undefined) return
    // The new source reports its own duration, and only then can it seek.
    resumed.current = false
    setDuration(0)
  })
  useEffect(() => continueOnNextSource(), [url])

  // Anything that still arrives restarts the limit. An automatic start has its own, shorter one.
  // Converting takes longer, and has the version before it to go back to.
  const converted = Boolean(burnIn?.subtitle)
  const stalled =
    (preferences.sourceFallbackTries > 0 || converted) &&
    waiting &&
    !playbackError &&
    (playbackStarted ? playing : !autoRecoveryAttempt || converted)
  useEffect(() => {
    if (!stalled) return
    const timeout = window.setTimeout(
      () => {
        // With enough to play, the browser is only waiting for the viewer to press play.
        if ((mediaRef.current?.readyState ?? 0) < HTMLMediaElement.HAVE_FUTURE_DATA)
          failSource("The source stopped sending the video.")
      },
      playbackStarted ? SOURCE_STALL_TIMEOUT_MS : SOURCE_START_TIMEOUT_MS,
    )
    return () => window.clearTimeout(timeout)
  }, [stalled, playbackStarted, currentTime, bufferedEnd, url])

  useEffect(() => {
    if (!autoRecoveryAttempt || converted) return
    const timeout = window.setTimeout(reportAutoRecoveryFailure, AUTO_SELECTION_STARTUP_TIMEOUT_MS)
    return () => window.clearTimeout(timeout)
  }, [autoRecoveryAttempt, converted, reportAutoRecoveryFailure, url])

  const markAutoRecoveryStarted = useCallback(() => {
    if (!autoRecoveryAttemptRef.current || autoRecoveryStarted.current) return
    autoRecoveryStarted.current = true
    onAutoRecoveryStartedRef.current?.()
  }, [])

  const currentSubtitlePosition = useCallback(
    (position: number) => {
      const video = mediaRef.current
      const shell = shellRef.current
      if (!video || !shell) return position
      const bounds = shell.getBoundingClientRect()
      return subtitlePositionForVideoScale(
        position,
        videoScale,
        { width: video.videoWidth, height: video.videoHeight },
        { width: bounds.width, height: bounds.height },
      )
    },
    [videoScale],
  )

  const repositionVisibleSubtitles = useCallback(() => {
    const video = videoRef.current
    if (!video) return
    const position = currentSubtitlePosition(subtitlePosition)
    Array.from(video.textTracks)
      .filter((track) => track.mode === "showing")
      .forEach((track) => applyTextTrackPosition(track, position))
  }, [currentSubtitlePosition, subtitlePosition])

  useEffect(() => {
    setSubtitleDelayMs(titleChoices.subtitleDelayMs ?? 0)
  }, [titleChoices])

  /** Re-applied on every time update because streamed tracks keep adding cues. */
  const syncSubtitleDelay = useCallback(() => {
    const video = videoRef.current
    if (!video) return
    Array.from(video.textTracks)
      .filter((track) => track.mode === "showing")
      .forEach((track) => applyCueDelay(track, subtitleDelaySeconds.current))
  }, [])

  useEffect(syncSubtitleDelay, [subtitleDelayMs, selectedSubtitle, syncSubtitleDelay])

  useEffect(() => {
    repositionVisibleSubtitles()
    window.addEventListener("resize", repositionVisibleSubtitles)
    return () => window.removeEventListener("resize", repositionVisibleSubtitles)
  }, [repositionVisibleSubtitles])

  const close = () => {
    const video = mediaRef.current
    if (video && resumed.current) {
      void saveProgress(video.currentTime, video.duration, true).catch(() => undefined)
    }
    onClose()
  }

  useEffect(() => {
    if (!partySession) return
    const video = media
    const applyRemoteState = (state: Parameters<typeof partyPositionAt>[0]) => {
      if (!video || partySession.role !== "guest") return
      if (video.readyState < 1) return
      applyingPartyUpdate.current = true
      const nextPosition = partySession.positionAt(state)
      if (Math.abs(video.currentTime - nextPosition) > 0.75) video.currentTime = nextPosition
      video.playbackRate = state.rate
      if (state.playing && video.paused) void video.play().catch(() => undefined)
      if (!state.playing && !video.paused) video.pause()
      window.setTimeout(() => {
        applyingPartyUpdate.current = false
      }, 0)
    }
    const unsubscribe = partySession.subscribe((event) => {
      if (event.type === "joined" && event.state) applyRemoteState(event.state)
      if (event.type === "state") applyRemoteState(event.state)
      if (
        (event.type === "disconnected" || event.type === "host-disconnected") &&
        partySession.role === "guest"
      )
        video?.pause()
      if (event.type === "media") onRemoteMedia?.(event.media ?? undefined)
    })
    const applyLatest = () => {
      partySession.sendReady(Boolean(video && video.readyState >= 3))
      if (partySession.state) applyRemoteState(partySession.state)
    }
    video?.addEventListener("loadedmetadata", applyLatest)
    video?.addEventListener("canplay", applyLatest)
    partySession.connect()
    return () => {
      unsubscribe()
      video?.removeEventListener("loadedmetadata", applyLatest)
      video?.removeEventListener("canplay", applyLatest)
    }
  }, [media, onRemoteMedia, partySession])

  useEffect(() => {
    if (!partySession || partySession.role !== "host") return
    const publish = () => {
      const video = mediaRef.current
      if (!video || !Number.isFinite(video.duration)) return
      partySession.publishState({
        position: video.currentTime,
        duration: video.duration,
        playing: !video.paused && video.readyState >= 3,
        rate: video.playbackRate,
      })
    }
    const timer = window.setInterval(publish, 1000)
    return () => window.clearInterval(timer)
  }, [partySession])

  useEffect(() => {
    const video = mediaRef.current
    if (resumed.current || !video || !duration) return
    if (startPosition === undefined && !progress.isSuccess) return
    resumed.current = true
    if (partySession?.role === "guest") return
    const saved =
      startPosition ??
      (progress.data && !progress.data.watched ? progress.data.positionMs / 1000 : 0)
    if (saved > 0 && saved < duration - 5) {
      video.currentTime = saved
      setCurrentTime(saved)
    }
  }, [duration, progress.data, progress.isSuccess, startPosition])

  // While subtitles are in the picture, the menu stays that of the version without them.
  const burnInRef = useRef(burnIn)
  burnInRef.current = burnIn
  /** Picks the preferred audio track once per stream, as soon as a matching track is listed. */
  const preferredAudioChoice = useCallback((choices: AudioChoice[]) => {
    const language = preferredAudioLanguage.current
    if (preferredAudioApplied.current) return undefined
    const before = burnInRef.current
    const same = before && !before.subtitle && choices.find((choice) => choice.id === before.audio)
    if (same) {
      preferredAudioApplied.current = true
      return same
    }
    if (!language) return undefined
    const match = choices.find((choice) =>
      matchesTrackLanguage(language, choice.language, choice.label),
    )
    if (match) preferredAudioApplied.current = true
    return match
  }, [])

  const refreshNativeTracks = useCallback(() => {
    const video = videoRef.current
    if (!video || burnInRef.current?.subtitle) return
    const embedded = Array.from(video.textTracks).flatMap((track, index) =>
      addonTextTracks.current.has(track)
        ? []
        : [
            {
              id: `embedded-${index}`,
              key: `embedded-${index}`,
              url: "",
              lang: track.language,
              display: track.label || languageName(track.language) || `Embedded ${index + 1}`,
              embedded: true,
              captions: track.kind === "captions",
              image: track.id.startsWith(IMAGE_TRACK_ID),
            },
          ],
    )
    if (video.readyState >= 1) {
      embeddedDiscoveryReady.current = true
      setSubtitleMetadataReady(true)
    }
    setSubtitles((current) => [...current.filter((subtitle) => !subtitle.embedded), ...embedded])

    const tracks = getNativeAudioTracks(video)
    if (tracks.length) {
      const choices = tracks.map((track, index) => ({
        id: index,
        display: audioTrackDisplay(
          { title: track.label, lang: track.language || undefined },
          `Audio ${index + 1}`,
        ),
        language: track.language,
        label: track.label,
        kind: "native" as const,
      }))
      setAudioChoices(choices)
      const preferred = preferredAudioChoice(choices)
      if (preferred) {
        tracks.forEach((track, index) => {
          track.enabled = index === preferred.id
        })
      }
      setSelectedAudio(
        Math.max(
          0,
          tracks.findIndex((track) => track.enabled),
        ),
      )
    }
  }, [preferredAudioChoice])

  useEffect(() => {
    const tracks = videoRef.current?.textTracks
    tracks?.addEventListener("addtrack", refreshNativeTracks)
    return () => tracks?.removeEventListener("addtrack", refreshNativeTracks)
  }, [refreshNativeTracks])

  useEffect(() => {
    let cancelled = false
    addonLookupReady.current = false
    setSubtitleLoading(true)
    setSubtitleError(undefined)
    const candidates = addonsForResource(addons, "subtitles", type, videoId)
    // In the order of the add-ons, whichever answers first.
    const answers = candidates.map((): PlayerSubtitle[] => [])
    let failed = 0
    const lookups = candidates.map(async (addon, position) => {
      try {
        const found = await subtitleLookup(loadSubtitles(addon.manifestUrl, type, videoId))
        answers[position] = found
          .filter((subtitle) => subtitle?.url && typeof subtitle.url === "string")
          .map((subtitle, index) =>
            separateSubtitle(subtitle, index, addon.id, addon.manifest.name),
          )
      } catch {
        failed += 1
      }
      if (cancelled || !answers[position]!.length) return
      const found = answers.flat()
      const keys = new Set(found.map((subtitle) => subtitle.key))
      setSubtitles((current) => [
        ...found,
        // What an earlier lookup found stays until this one is complete.
        ...current.filter((subtitle) => subtitle.embedded || !keys.has(subtitle.key)),
      ])
    })
    void Promise.all(lookups).then(() => {
      if (cancelled) return
      const found = answers.flat()
      setSubtitles((current) => [...found, ...current.filter((subtitle) => subtitle.embedded)])
      if (failed) {
        setSubtitleError(
          found.length
            ? `${failed} subtitle provider${failed === 1 ? "" : "s"} could not be loaded. Other results are still available.`
            : "Subtitle providers could not be loaded.",
        )
      } else if (!found.length && candidates.length) {
        setSubtitleError("No add-on subtitles were returned.")
      }
      addonLookupReady.current = true
      setSubtitleLoading(false)
    })
    return () => {
      cancelled = true
    }
  }, [addons, type, videoId])

  const subtitleLine = useEffectEvent(() => currentSubtitlePosition(subtitlePosition))

  const handleMediaEvent = useEffectEvent((type: PlaybackMediaEvent, target: PlaybackMedia) => {
    switch (type) {
      case "play":
        setPlaying(true)
        setPlaybackStarted(true)
        markAutoRecoveryStarted()
        if (partySession?.role === "host" && !applyingPartyUpdate.current)
          partySession.publishCommand("play")
        break
      case "pause":
        setPlaying(false)
        if (partySession?.role === "host" && !applyingPartyUpdate.current)
          partySession.publishCommand("pause")
        if (resumed.current) void saveProgress(target.currentTime, target.duration, true)
        break
      case "playing":
        fallbackRef.current = undefined
        setWaiting(false)
        setPlaybackError(undefined)
        setPlaybackStarted(true)
        markAutoRecoveryStarted()
        break
      case "error": {
        const fallback = fallbackRef.current
        fallbackRef.current = undefined
        if (fallback) {
          fallback()
          break
        }
        failSource(browserPlaybackError(target.error?.code))
        break
      }
      case "waiting":
        setWaiting(true)
        break
      case "timeupdate":
        setCurrentTime(target.currentTime)
        setBufferedEnd(playbackBufferState(target.buffered, target.currentTime).end)
        syncSubtitleDelay()
        if (resumed.current) void saveProgress(target.currentTime, target.duration)
        break
      case "progress":
        setBufferedEnd(playbackBufferState(target.buffered, target.currentTime).end)
        break
      case "ended":
        setPlaying(false)
        if (!nextTransitionRequested.current) {
          nextTransitionRequested.current = true
          const allowAutoplay =
            partySession?.role !== "guest" &&
            !nextTransitionSuppressed.current &&
            !shouldAskStillWatching(preferences.askStillWatching)
          if (allowAutoplay) noteAutoplayedEpisode()
          void Promise.resolve(onEnded?.(allowAutoplay)).catch(() => undefined)
        }
        void saveProgress(target.duration, target.duration, true).catch(() => undefined)
        break
      case "durationchange":
        setDuration(target.duration || 0)
        break
      case "loadedmetadata":
        if (burnIn?.rate !== undefined) target.playbackRate = burnIn.rate
        if (target === videoRef.current) refreshNativeTracks()
        repositionVisibleSubtitles()
        break
      case "volumechange":
        setVolume(target.volume)
        setMuted(target.muted)
        break
      case "canplay":
        if (burnIn?.subtitle) rememberSubtitle(burnIn.subtitle)
        break
    }
  })

  useEffect(() => {
    const video = videoRef.current
    const canvas = canvasRef.current
    if (!video || !canvas) return
    video.volume = preferences.volume / 100
    const restart = burnInRef.current
    const autoplay = restart?.paused === undefined ? preferences.autoplay : !restart.paused
    video.autoplay = autoplay
    let cancelled = false
    let hls: Hls | undefined
    let source: WebSource | undefined
    let engine: WebMediaEngine | undefined
    let detach = () => {}
    let detachSubtitles = () => {}
    // Embedded Matroska subtitles found after probing, which engine playback waits on briefly.
    let embeddedSubtitles: Promise<unknown> = Promise.resolve()
    setWaiting(true)
    setPlaybackError(undefined)
    setAudioChoices([])
    manualSubtitleSelection.current = restart !== undefined
    pendingPick.current = restart?.subtitle ? undefined : restart?.pick
    preferredAudioApplied.current = false
    nextTransitionSuppressed.current = false
    nextTransitionRequested.current = false
    lastAutomaticSubtitle.current = undefined
    embeddedDiscoveryReady.current = false
    subtitleSelectionGeneration.current += 1
    burnInCheck.current += 1
    setSubtitleMetadataReady(false)
    setSelectedSubtitle(restart?.subtitle?.key ?? "off")
    if (!restart?.subtitle)
      setSubtitles((current) => current.filter((subtitle) => !subtitle.embedded))

    const attach = (target: PlaybackMedia) => {
      detach()
      const listeners = PLAYBACK_MEDIA_EVENTS.map((type) => {
        const listener = () => handleMediaEvent(type, target)
        target.addEventListener(type, listener)
        return () => target.removeEventListener(type, listener)
      })
      detach = () => listeners.forEach((remove) => remove())
      mediaRef.current = target
      setMedia(target)
    }

    const playNative = () => {
      setRoute("native")
      attach(video)
      if (!isHls(url)) {
        video.src = url
        return
      }
      void import("hls.js").then(({ default: HlsPlayer }) => {
        if (cancelled) return
        if (HlsPlayer.isSupported()) {
          hls = new HlsPlayer({
            maxBufferLength: preferences.readAheadSeconds,
            maxMaxBufferLength: Math.max(60, preferences.readAheadSeconds * 2),
            backBufferLength: Math.max(30, preferences.readAheadSeconds),
            maxBufferSize: 60 * 1024 * 1024,
          })
          hlsRef.current = hls
          hls.on(HlsPlayer.Events.AUDIO_TRACKS_UPDATED, (_, data) => {
            const choices = data.audioTracks.map((track, index) => ({
              id: index,
              display: audioTrackDisplay(
                { title: track.name, lang: track.lang, codec: track.audioCodec },
                `Audio ${index + 1}`,
              ),
              language: track.lang,
              label: track.name,
              kind: "hls" as const,
            }))
            setAudioChoices(choices)
            const preferred = preferredAudioChoice(choices)
            if (preferred && hls) hls.audioTrack = preferred.id
            setSelectedAudio(hls?.audioTrack ?? 0)
          })
          hls.on(HlsPlayer.Events.AUDIO_TRACK_SWITCHED, (_, data) => setSelectedAudio(data.id))
          hls.on(HlsPlayer.Events.ERROR, (_, data) => {
            if (data.fatal) failSource(browserPlaybackError())
          })
          hls.loadSource(url)
          hls.attachMedia(video)
        } else {
          video.src = url
        }
      })
    }

    const playEngine = async (opened: WebSource) => {
      const { WebMediaEngine } = await import("../lib/web-engine/engine")
      if (cancelled) return
      engine = new WebMediaEngine(opened, canvas, { volume: preferences.volume / 100 })
      engineRef.current = engine
      setRoute("engine")
      attach(engine)
      await engine.load({ autoplay })
      if (cancelled || engine.error) return
      const choices = engine.audioTracks.map((track, index) => {
        const display = audioTrackDisplay(
          {
            title: track.name ?? undefined,
            lang: track.language === "und" ? undefined : track.language,
            // Mediabunny leaves TrueHD and MLP without a codec; the FFmpeg decoder names them.
            codec: track.codec ?? track.softwareCodec,
            channelCount: track.channels,
            sampleRate: track.sampleRate,
          },
          `Audio ${index + 1}`,
        )
        return {
          id: index,
          display: track.decodable
            ? display
            : { ...display, secondary: `${display.secondary} · Not supported in this browser` },
          language: track.language,
          label: track.name ?? undefined,
          kind: "engine" as const,
          disabled: !track.decodable,
        }
      })
      setAudioChoices(choices)
      const preferred = preferredAudioChoice(choices.filter((choice) => !choice.disabled))
      if (preferred) engine.selectAudioTrack(engine.audioTracks[preferred.id])
      const selected = engine.selectedAudioTrack
      setSelectedAudio(selected && engine.audioTracks.indexOf(selected))
      // Embedded tracks come only from the Matroska reader, so selection waits for it briefly.
      await Promise.race([
        embeddedSubtitles,
        new Promise((resolve) => window.setTimeout(resolve, 3000)),
      ])
      if (cancelled) return
      embeddedDiscoveryReady.current = true
      setSubtitleMetadataReady(true)
    }

    const startEngine = (opened: WebSource) => {
      void playEngine(opened).catch(() => {
        if (!cancelled) playNative()
      })
    }

    if (isHls(url) || !preferences.webEngine || !webEngineSupported()) {
      playNative()
    } else {
      void probeSource(url).then(async (opened) => {
        if (cancelled) {
          opened?.input.dispose()
          return
        }
        if (!opened) {
          playNative()
          return
        }
        source = opened
        if (/matroska|webm/.test(opened.probe.containerMimeType)) {
          embeddedSubtitles = MatroskaSubtitles.open(url)
            .then((subtitles) => {
              if (cancelled || !subtitles) return
              const imageCanvas = imageSubtitlesRef.current
              if (!imageCanvas) return
              detachSubtitles = attachMatroskaSubtitles(subtitles, video, {
                currentTime: () => mediaRef.current?.currentTime ?? 0,
                linePosition: subtitleLine,
                imageCanvas,
                surface: () => (canvas.hidden ? video : canvas),
              })
            })
            .catch(() => undefined)
        }
        const webgpu = await webGpuAvailable()
        if (cancelled) return
        const route = choosePlaybackRoute(opened.probe, {
          canPlayType: (mimeType) => video.canPlayType(mimeType) !== "",
          webgpu,
          hdrDisplay: window.matchMedia("(dynamic-range: high)").matches,
        })
        if (route === "engine") {
          fallbackRef.current = () => {
            engine?.destroy()
            engine = undefined
            engineRef.current = null
            playNative()
          }
          startEngine(opened)
          return
        }
        if (engineCanPlay(opened.probe)) {
          fallbackRef.current = () => {
            video.removeAttribute("src")
            video.load()
            startEngine(opened)
          }
        }
        playNative()
      })
    }

    return () => {
      cancelled = true
      detach()
      fallbackRef.current = undefined
      hls?.destroy()
      hlsRef.current = null
      if (engine) engine.destroy()
      else source?.input.dispose()
      detachSubtitles()
      engineRef.current = null
      mediaRef.current = null
      video.removeAttribute("src")
      video.load()
    }
  }, [
    preferences.autoplay,
    preferences.readAheadSeconds,
    preferences.volume,
    preferences.webEngine,
    markAutoRecoveryStarted,
    preferredAudioChoice,
    reportAutoRecoveryFailure,
    url,
  ])

  useEffect(() => {
    return () => {
      subtitleSelectionGeneration.current += 1
      burnInCheck.current += 1
      externalSubtitleTrack.current?.remove()
      externalSubtitleTrack.current = null
      if (subtitleObjectUrl.current) URL.revokeObjectURL(subtitleObjectUrl.current)
    }
  }, [])

  const chooseSubtitle = useCallback(
    async (key: string, cuePosition = subtitlePosition, automatic = false) => {
      if (!automatic) burnInCheck.current += 1
      const video = videoRef.current
      if (!video) return
      setSubtitleError(undefined)
      const subtitle = subtitles.find((candidate) => candidate.key === key)
      if (burnIn?.subtitle && subtitle?.key === burnIn.subtitle.key) return
      if (subtitle?.burnIn) {
        // Until the server agrees, nothing changes, and text may still be chosen automatically.
        const check = burnInCheck.current
        const problem = await burnInProblem(subtitle.burnIn)
        if (check !== burnInCheck.current) return
        if (problem) {
          setSubtitleError(problem)
          flash(problem, 4_000)
          return
        }
      } else if (burnIn?.subtitle) {
        restartWith({ pick: key })
        return
      }
      if (!automatic) {
        manualSubtitleSelection.current = true
        pendingPick.current = undefined
      }
      const generation = ++subtitleSelectionGeneration.current
      setSelectedSubtitle(key)
      externalSubtitleTrack.current?.remove()
      externalSubtitleTrack.current = null
      Array.from(video.textTracks).forEach((track) => {
        track.mode = "disabled"
      })
      if (subtitleObjectUrl.current) {
        URL.revokeObjectURL(subtitleObjectUrl.current)
        subtitleObjectUrl.current = null
      }
      if (!subtitle) return
      if (subtitle.burnIn) {
        restartWith({ subtitle })
        return
      }
      if (subtitle.embedded) {
        const index = Number(key.replace("embedded-", ""))
        const textTrack = video.textTracks[index]
        if (textTrack) {
          textTrack.mode = "showing"
          applyTextTrackPosition(textTrack, currentSubtitlePosition(cuePosition))
        }
        return
      }
      try {
        const response = await fetch(subtitle.url)
        if (!response.ok) throw new Error(`Subtitle request returned HTTP ${response.status}`)
        const body = await response.text()
        if (generation !== subtitleSelectionGeneration.current) return
        const effectivePosition = currentSubtitlePosition(cuePosition)
        const vtt = positionWebVtt(toWebVtt(body), effectivePosition)
        const objectUrl = URL.createObjectURL(new Blob([vtt], { type: "text/vtt" }))
        subtitleObjectUrl.current = objectUrl
        const track = document.createElement("track")
        track.kind = "subtitles"
        track.label = subtitle.display
        track.srclang = subtitle.lang ?? subtitle.language ?? "und"
        track.src = objectUrl
        track.default = false
        externalSubtitleTrack.current = track
        video.append(track)
        addonTextTracks.current.add(track.track)
        // Hidden starts cue loading without displaying a track before the request is current.
        track.track.mode = "hidden"
        track.addEventListener("load", () => {
          if (generation !== subtitleSelectionGeneration.current) return
          applyTextTrackPosition(track.track, effectivePosition)
          track.track.mode = "showing"
          syncSubtitleDelay()
        })
      } catch (error) {
        if (generation !== subtitleSelectionGeneration.current) return
        setSelectedSubtitle("off")
        setSubtitleError(
          error instanceof Error
            ? `${error.message}. The subtitle host may not allow browser access.`
            : "Could not load subtitles.",
        )
      }
    },
    [
      burnIn,
      currentSubtitlePosition,
      subtitlePosition,
      subtitles,
      syncSubtitleDelay,
    ],
  )

  useEffect(() => {
    const pick = subtitles.find((subtitle) => subtitle.key === pendingPick.current)
    if (!pick || (pick.embedded && !embeddedDiscoveryReady.current)) return
    pendingPick.current = undefined
    // Counts as picked already, and must not replace an image that was picked since.
    void chooseSubtitle(pick.key, undefined, true)
  }, [chooseSubtitle, subtitleMetadataReady, subtitles])

  useEffect(() => {
    if (manualSubtitleSelection.current) return
    const selected = preferredSubtitle({
      candidates: subtitles
        // Only a viewer decides that the media server has to convert the video.
        .filter((track) => !track.burnIn)
        .map((track) => ({
          track: track.key,
          language: track.lang ?? track.language,
          title: track.display,
          embedded: Boolean(track.embedded || track.copy),
        })),
      primary: languages.subtitleLanguage,
      secondary: languages.secondarySubtitleLanguage,
      embeddedReady: embeddedDiscoveryReady.current && subtitleMetadataReady,
      addonsReady: addonLookupReady.current && !subtitleLoading,
      forcedOnly: languages.forcedSubtitlesOnly,
    })
    if (selected === undefined || selected === lastAutomaticSubtitle.current) return
    lastAutomaticSubtitle.current = selected
    void chooseSubtitle(selected ?? "off", subtitlePosition, true)
  }, [
    chooseSubtitle,
    languages.subtitleLanguage,
    languages.secondarySubtitleLanguage,
    languages.forcedSubtitlesOnly,
    subtitleMetadataReady,
    subtitleLoading,
    subtitlePosition,
    subtitles,
  ])

  const selectedAudioChoice = audioChoices.find((choice) => choice.id === selectedAudio)

  const toggleTrackMenu = (menu: TrackMenu) =>
    setTrackMenu((open) => (open === menu ? undefined : menu))

  const chooseAudio = (choice: AudioChoice) => {
    const video = videoRef.current
    if (!video || choice.disabled) return
    preferredAudioApplied.current = true
    rememberTitlePlayback(
      profileId,
      progressMetadata.mediaId,
      audioChoice(choice.language, choice.label),
    )
    const engineTrack = engineRef.current?.audioTracks[choice.id]
    if (choice.kind === "engine" && engineTrack) {
      engineRef.current?.selectAudioTrack(engineTrack)
    } else if (choice.kind === "hls" && hlsRef.current) {
      hlsRef.current.audioTrack = choice.id
    } else {
      getNativeAudioTracks(video).forEach((track, index) => {
        track.enabled = index === choice.id
      })
    }
    setSelectedAudio(choice.id)
  }

  // Party guests follow the host, but may resume when the host is playing.
  const play = () => {
    if (partySession?.role === "guest" && !partySession.state?.playing) return
    void mediaRef.current?.play().catch(() => undefined)
  }

  const pause = () => {
    if (partySession?.role !== "guest") mediaRef.current?.pause()
  }

  const togglePlayback = () => {
    if (mediaRef.current?.paused) play()
    else pause()
  }

  const seekBy = (seconds: number) => {
    const video = mediaRef.current
    if (!video || partySession?.role === "guest") return
    const position = Math.max(0, Math.min(video.duration || Infinity, video.currentTime + seconds))
    video.currentTime = position
    if (partySession?.role === "host") partySession.publishCommand("seek", position)
  }

  const playNext = () => {
    if (!onNextEpisode || nextTransitionRequested.current) return
    nextTransitionRequested.current = true
    void onNextEpisode()
  }

  const [fullscreen, setFullscreen] = useState(false)
  useEffect(() => {
    const syncFullscreen = () => setFullscreen(document.fullscreenElement !== null)
    document.addEventListener("fullscreenchange", syncFullscreen)
    return () => document.removeEventListener("fullscreenchange", syncFullscreen)
  }, [])

  const toggleFullscreen = () => {
    if (!document.fullscreenElement) void shellRef.current?.requestFullscreen()
    else void document.exitFullscreen()
  }

  const selectedSubtitleLabel =
    subtitles.find((subtitle) => subtitle.key === selectedSubtitle)?.display ?? "Off"
  const subtitleItems = subtitles.map((subtitle) => ({
    key: subtitle.key,
    language: subtitle.lang ?? subtitle.language ?? subtitle.display,
    title: subtitle.embedded
      ? subtitle.display
      : subtitle.label || languageName(subtitle.lang ?? subtitle.language) || "Subtitle",
    detail: subtitle.embedded
      ? "Embedded"
      : [subtitle.burnIn && "Image", subtitle.addonName || "Add-on subtitle"].filter(Boolean).join(" · "),
    embedded: subtitle.embedded,
    image: Boolean(subtitle.burnIn || subtitle.image),
    active: selectedSubtitle === subtitle.key,
  }))

  const rememberSubtitle = (subtitle?: PlayerSubtitle) =>
    rememberTitlePlayback(
      profileId,
      progressMetadata.mediaId,
      subtitleChoice(
        subtitle
          ? { language: subtitle.lang ?? subtitle.language, label: subtitle.display }
          : "off",
      ),
    )

  /** A manual pick, from the picker or a shortcut, that this title should remember. "off" turns subtitles off. */
  const chooseSubtitleManually = (key: string) => {
    const subtitle = subtitles.find((candidate) => candidate.key === key)
    // One in the picture is only remembered once the video with it shows.
    if (!subtitle?.burnIn) rememberSubtitle(subtitle)
    void chooseSubtitle(key)
  }

  const changeSubtitlePosition = (value: number) => {
    setSubtitlePosition(value)
    writePreferences({ ...readPreferences(), subtitlePosition: value })
    if (selectedSubtitle !== "off") void chooseSubtitle(selectedSubtitle, value)
  }

  const runShortcut = (shortcut: PlayerShortcut) => {
    const video = mediaRef.current
    if (!video) return
    switch (shortcut.type) {
      case "toggle-playback":
        togglePlayback()
        return
      case "seek":
        if (partySession?.role === "guest") return
        seekBy(shortcut.seconds)
        flash(`${shortcut.seconds > 0 ? "+" : "-"}${Math.abs(shortcut.seconds)}s`)
        return
      case "volume": {
        const volume = steppedVolume(video.muted ? 0 : video.volume * 100, shortcut.delta)
        video.volume = volume / 100
        video.muted = false
        flash(`Volume ${volume}%`)
        return
      }
      case "mute":
        video.muted = !video.muted
        flash(video.muted ? "Muted" : "Unmuted")
        return
      case "fullscreen":
        toggleFullscreen()
        return
      case "toggle-subtitles": {
        if (selectedSubtitle !== "off") {
          lastSubtitle.current = selectedSubtitle
          chooseSubtitleManually("off")
          flash("Subtitles off")
          return
        }
        // Nothing to restore yet, so let the viewer pick.
        const subtitle = subtitles.find((candidate) => candidate.key === lastSubtitle.current)
        if (!subtitle) {
          setTrackMenu("subtitles")
          return
        }
        chooseSubtitleManually(subtitle.key)
        flash(subtitle.display)
        return
      }
      case "menu":
        toggleTrackMenu(shortcut.menu)
        return
      case "speed": {
        if (partySession?.role === "guest") return
        video.playbackRate = steppedSpeed(video.playbackRate, shortcut.delta)
        flash(`${video.playbackRate}×`)
        return
      }
      case "next":
        playNext()
        return
    }
  }
  const latestRunShortcut = useRef(runShortcut)
  latestRunShortcut.current = runShortcut

  useEffect(() => {
    const handleKeyboard = (event: KeyboardEvent) => {
      if (event.key === "Escape" && trackMenu) {
        event.preventDefault()
        setTrackMenu(undefined)
        return
      }
      const shortcut = playerShortcut(event)
      if (!shortcut) return
      event.preventDefault()
      latestRunShortcut.current(shortcut)
    }
    window.addEventListener("keydown", handleKeyboard)
    return () => window.removeEventListener("keydown", handleKeyboard)
  }, [trackMenu])

  usePlayerMediaSession({
    title: heading.primary,
    artist: heading.secondary,
    artwork: artwork?.poster,
    playing,
    controls: {
      play,
      pause,
      seekBy,
      next: onNextEpisode ? playNext : undefined,
    },
  })

  return (
    <div
      ref={shellRef}
      className="group fixed inset-0 z-50 overflow-hidden bg-black"
      onDoubleClick={toggleFullscreen}
    >
      <video
        ref={videoRef}
        className="h-full w-full"
        style={{ objectFit: videoObjectFit(videoScale) }}
        hidden={route === "engine"}
        autoPlay
        playsInline
        onClick={togglePlayback}
      />
      <canvas
        key={url}
        ref={canvasRef}
        className="h-full w-full"
        style={{ objectFit: videoObjectFit(videoScale) }}
        hidden={route !== "engine"}
        onClick={togglePlayback}
      />
      <canvas
        ref={imageSubtitlesRef}
        className="pointer-events-none absolute inset-0 h-full w-full"
      />
      {route === "engine" && media && (
        <EngineSubtitles
          media={media}
          videoRef={videoRef}
          position={() => currentSubtitlePosition(subtitlePosition)}
        />
      )}
      {playbackError ? (
        <div className="absolute inset-0 grid place-items-center p-5">
          <div className="w-full max-w-lg rounded-xl border border-red-950 bg-zinc-950/95 p-6">
            <p className="font-medium text-red-400">Could not play this stream</p>
            <p className="mt-2 text-sm leading-6 text-zinc-400">{playbackError}</p>
            {onSourceFailed && preferences.sourceFallbackTries > 0 && (
              <Button
                className="mt-4"
                onClick={() => {
                  sourceFailed.current = true
                  onSourceFailed({ position: reachedPosition(), asked: true })
                  waitForNextSource()
                }}
              >
                Try next source
              </Button>
            )}
          </div>
        </div>
      ) : (
        waiting &&
        (playbackStarted ? (
          <DesktopPlayerBufferingOverlay />
        ) : (
          <DesktopPlayerOpeningOverlay artwork={artwork} title={heading.primary} />
        ))
      )}
      {!episodeDrawerOpen && partySession?.role !== "guest" && (
        <NextEpisodePrompt
          upNext={upNext}
          position={currentTime}
          duration={duration}
          paused={!playing}
          autoplay={preferences.autoplay}
          askStillWatching={shouldAskStillWatching(preferences.askStillWatching)}
          onDismiss={() => {
            nextTransitionSuppressed.current = true
          }}
          onWatchNow={() => {
            if (nextTransitionRequested.current) return
            nextTransitionRequested.current = true
            void saveProgress(duration, duration, true)
            void onNextEpisode?.()
          }}
        />
      )}
      <PlayerEpisodeDrawer
        open={episodeDrawerOpen}
        context={seriesContext}
        queue={
          queue && {
            ...queue,
            onPlay: (item) => {
              if (nextTransitionRequested.current) return
              nextTransitionRequested.current = true
              queue.onPlay(item)
            },
          }
        }
        onOpenChange={setEpisodeDrawerOpen}
        onSelect={(video) => {
          if (nextTransitionRequested.current) return
          nextTransitionRequested.current = true
          void onSelectEpisode?.(video)
        }}
      />
      <QueueNotice className="absolute left-6 top-16" />
      <PlayerFlash message={flashMessage} />
      <div className="absolute inset-x-0 bottom-0 bg-gradient-to-t from-black/95 via-black/60 to-transparent px-4 pb-4 pt-16 opacity-0 transition group-hover:opacity-100 focus-within:opacity-100">
        {live ? (
          <button type="button" className="mb-3 flex items-center gap-2 text-sm font-semibold text-white"
            disabled={partySession?.role === "guest"}
            onClick={() => {
              const video = videoRef.current
              if (!video?.seekable.length) return
              const edge = hlsRef.current?.liveSyncPosition ?? video.seekable.end(video.seekable.length - 1)
              video.currentTime = edge
              play()
            }}>
            <span className="size-2 rounded-full bg-red-500" /> Go live
          </button>
        ) : <input
          className="web-player-seek mb-3 block w-full cursor-pointer"
          style={
            {
              "--player-progress": `${
                duration > 0 ? Math.min(100, (currentTime / duration) * 100) : 0
              }%`,
              "--player-buffered": `${
                duration > 0 ? Math.min(100, (bufferedEnd / duration) * 100) : 0
              }%`,
            } as React.CSSProperties
          }
          type="range"
          min={0}
          max={duration || 0}
          step={0.1}
          value={Math.min(currentTime, duration || 0)}
          aria-label="Seek"
          onChange={(event) => {
            if (partySession?.role === "guest") return
            const position = Number(event.target.value)
            if (mediaRef.current) mediaRef.current.currentTime = position
            if (partySession?.role === "host") partySession.publishCommand("seek", position)
          }}
        />}
        <div className="flex items-center gap-3">
          <Control label={playing ? "Pause" : "Play"} onClick={togglePlayback}>
            {playing ? <Pause size={21} /> : <Play size={21} />}
          </Control>
          {onNextEpisode && (
            <Control label={nextControlLabel(upNext)} onClick={playNext}>
              <SkipForward size={21} />
            </Control>
          )}
          <Control
            label={muted ? "Unmute" : "Mute"}
            onClick={() => {
              if (mediaRef.current) mediaRef.current.muted = !mediaRef.current.muted
            }}
          >
            {muted || volume === 0 ? <VolumeX size={21} /> : <Volume2 size={21} />}
          </Control>
          <input
            className="hidden h-1 w-24 accent-amber-400 sm:block"
            type="range"
            min={0}
            max={1}
            step={0.05}
            value={muted ? 0 : volume}
            aria-label="Volume"
            onChange={(event) => {
              if (mediaRef.current) {
                mediaRef.current.volume = Number(event.target.value)
                mediaRef.current.muted = false
              }
            }}
          />
          {!live && <span className="text-xs tabular-nums text-zinc-300">
            {duration > 0
              ? `${formatTime(currentTime)} / ${formatTime(duration)}`
              : "--:--:-- / --:--:--"}
          </span>}
          <div className="flex-1" />
          <span className="hidden max-w-40 truncate text-xs text-zinc-400 md:block">
            {selectedSubtitleLabel === "Off" ? "" : selectedSubtitleLabel}
          </span>
          <Control
            label={`Audio${selectedAudioChoice ? `: ${selectedAudioChoice.display.primary}` : ""}`}
            active={trackMenu === "audio"}
            onClick={() => toggleTrackMenu("audio")}
          >
            <Languages size={21} />
          </Control>
          <Control
            label={`Subtitles: ${selectedSubtitleLabel}`}
            active={trackMenu === "subtitles"}
            onClick={() => toggleTrackMenu("subtitles")}
          >
            <Captions size={22} />
          </Control>
          {qualities && partySession?.role !== "guest" && (
            <Control
              label="Quality"
              active={trackMenu === "quality"}
              onClick={() => toggleTrackMenu("quality")}
            >
              <Settings2 size={21} />
            </Control>
          )}
          {route === "native" && (
            <Control
              label="Picture in picture"
              onClick={() => void videoRef.current?.requestPictureInPicture?.()}
            >
              <PictureInPicture size={21} />
            </Control>
          )}
          <VideoScaleControl
            value={videoScale}
            indicatorPlacement="above"
            onChange={setVideoScale}
          />
        </div>
      </div>
      {/* Shows with the bottom controls; not positioned, so the bar places itself against the shell. */}
      <div className="opacity-0 transition group-hover:opacity-100 focus-within:opacity-100">
        <DesktopPlayerChromeTop
          expandedControls={false}
          visible
          fullscreen={fullscreen}
          heading={<PlayerHeadingText heading={heading} />}
          actions={
            <>
              {queue && (
                <button
                  className="grid size-10 place-items-center rounded-full text-zinc-200 transition-colors hover:bg-white/15"
                  type="button"
                  aria-label="Queue"
                  title="Queue"
                  data-player-drawer-toggle
                  onClick={() => setEpisodeDrawerOpen((open) => (open ? false : "queue"))}
                >
                  <QueueIcon count={queue.controls.items.length} />
                </button>
              )}
              {onWatchParty && (
                <PartyPlayerButton onClick={onWatchParty} active={partySession != null} />
              )}
            </>
          }
          onBack={close}
          onFullscreen={toggleFullscreen}
        />
      </div>

      {trackMenu && (
        <div
          className="absolute bottom-20 right-4 max-h-[70%] w-[46rem] max-w-[calc(100%-2rem)] overflow-y-auto overscroll-contain rounded-xl border border-white/10 bg-zinc-950 p-2 shadow-2xl"
          role="menu"
        >
          <div className="flex items-center justify-between px-2 pb-2 pt-1">
            <h3 className="font-display text-sm font-semibold">
              {TRACK_MENU_TITLES[trackMenu]}
            </h3>
            <button
              className="rounded-md p-1 text-zinc-400 hover:bg-zinc-800 hover:text-white"
              onClick={() => setTrackMenu(undefined)}
              aria-label={`Close ${trackMenu} menu`}
            >
              <X size={15} />
            </button>
          </div>
          {trackMenu === "quality" ? (
            qualities?.map((quality) => (
              <AudioTrackRow
                key={quality.key}
                display={{ primary: quality.label, secondary: quality.detail }}
                selected={quality.selected}
                onSelect={() => {
                  setTrackMenu(undefined)
                  if (!quality.selected) quality.onSelect(reachedPosition())
                }}
              />
            ))
          ) : trackMenu === "subtitles" ? (
            <SubtitlePicker
              items={subtitleItems}
              preferredLanguage={preferences.subtitleLanguage}
              off={selectedSubtitle === "off"}
              loading={subtitleLoading}
              error={subtitleError}
              position={subtitlePosition}
              onPositionChange={changeSubtitlePosition}
              delayMs={subtitleDelayMs}
              onDelayChange={changeSubtitleDelay}
              onSyncByEar={() => {
                setTrackMenu(undefined)
                setSyncByEarOpen(true)
              }}
              onAutoSync={() =>
                autoSyncSubtitle(
                  fetchVideoRange(url),
                  subtitles.find((subtitle) => subtitle.key === selectedSubtitle && !subtitle.embedded)
                    ?.url,
                )
              }
              onOff={() => chooseSubtitleManually("off")}
              onSelect={chooseSubtitleManually}
            />
          ) : audioChoices.length ? (
            audioChoices.map((choice) => (
              <AudioTrackRow
                key={`${choice.kind}-${choice.id}`}
                display={choice.display}
                selected={selectedAudio === choice.id}
                disabled={choice.disabled}
                onSelect={() => chooseAudio(choice)}
              />
            ))
          ) : (
            // The engine reads the container's track list, so an empty one means no audio.
            <p className="px-3 py-2 text-sm text-zinc-400">
              {route === "engine"
                ? "No audio track."
                : "The browser picks the audio track for this source and does not offer switching."}
            </p>
          )}
        </div>
      )}
      {syncByEarOpen && (
        <SubtitleSyncByEar
          delayMs={subtitleDelayMs}
          onDelayChange={changeSubtitleDelay}
          positionMs={() => (mediaRef.current?.currentTime ?? 0) * 1000}
          onClose={() => setSyncByEarOpen(false)}
        />
      )}
    </div>
  )
}

function Control({
  label,
  active,
  onClick,
  children,
}: {
  label: string
  active?: boolean
  onClick: () => void
  children: React.ReactNode
}) {
  return (
    <button
      className={`rounded-lg p-1.5 hover:bg-white/15 hover:text-white ${active ? "text-amber-300" : "text-zinc-200"}`}
      onClick={onClick}
      aria-label={label}
      title={label}
    >
      {children}
    </button>
  )
}

function PartyPlayerButton({ onClick, active }: { onClick: () => void; active: boolean }) {
  return (
    <button
      type="button"
      aria-label="Watch together"
      title="Watch together"
      className={`grid size-10 place-items-center rounded-full transition-colors hover:bg-white/15 ${active ? "text-amber-300" : "text-zinc-200"}`}
      onClick={onClick}
    >
      <UsersRound size={21} />
    </button>
  )
}

function PlayerHeadingText({ heading }: { heading: PlayerHeading }) {
  return (
    <div className="min-w-0">
      <p className="truncate font-display font-semibold">{heading.primary}</p>
      {heading.secondary && <p className="truncate text-xs text-zinc-400">{heading.secondary}</p>}
    </div>
  )
}

interface NativeAudioTrack {
  label: string
  language: string
  enabled: boolean
}

function getNativeAudioTracks(video: HTMLVideoElement): NativeAudioTrack[] {
  return Array.from(
    (
      video as HTMLVideoElement & {
        audioTracks?: ArrayLike<NativeAudioTrack>
      }
    ).audioTracks ?? [],
  )
}

function toWebVtt(source: string): string {
  const normalized = source.replace(/\r\n?/g, "\n").replace(/^\uFEFF/, "")
  if (/^\s*WEBVTT\b/.test(normalized)) return normalized
  return `WEBVTT\n\n${normalized
    .replace(/^\d+\s*$/gm, "")
    .replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, "$1.$2")}`
}

function positionWebVtt(source: string, position: number): string {
  return source.replace(
    /^(\d{2}:\d{2}(?::\d{2})?\.\d{3}\s+-->\s+\d{2}:\d{2}(?::\d{2})?\.\d{3})(.*)$/gm,
    (_, timing: string, settings: string) =>
      `${timing}${/\bline:/.test(settings) ? settings : `${settings} line:${position}%`}`,
  )
}

const originalCueTimes = new WeakMap<TextTrackCue, { start: number; end: number }>()

/** Shifts cues by the subtitle delay from their original timing, so repeated calls do not accumulate. */
function applyCueDelay(track: TextTrack, delaySeconds: number): void {
  for (const cue of Array.from(track.cues ?? [])) {
    let original = originalCueTimes.get(cue)
    if (!original) {
      if (delaySeconds === 0) continue
      original = { start: cue.startTime, end: cue.endTime }
      originalCueTimes.set(cue, original)
    }
    const start = Math.max(0, original.start + delaySeconds)
    if (cue.startTime === start) continue
    cue.startTime = start
    cue.endTime = Math.max(start, original.end + delaySeconds)
  }
}

function applyTextTrackPosition(track: TextTrack, position: number): void {
  for (const cue of Array.from(track.cues ?? [])) {
    if (!("line" in cue) || !("snapToLines" in cue)) continue
    const positionedCue = cue as TextTrackCue & { line: number | "auto"; snapToLines: boolean }
    positionedCue.snapToLines = false
    positionedCue.line = position
  }
}

function languageName(code?: string): string | undefined {
  if (!code) return undefined
  try {
    return new Intl.DisplayNames([navigator.language], { type: "language" }).of(
      code.replace("_", "-"),
    )
  } catch {
    return code
  }
}

function formatTime(seconds: number): string {
  if (!Number.isFinite(seconds)) return "0:00"
  const rounded = Math.max(0, Math.floor(seconds))
  const hours = Math.floor(rounded / 3600)
  const minutes = Math.floor((rounded % 3600) / 60)
  const remaining = rounded % 60
  return hours
    ? `${hours}:${minutes.toString().padStart(2, "0")}:${remaining.toString().padStart(2, "0")}`
    : `${minutes}:${remaining.toString().padStart(2, "0")}`
}

/**
 * Opens a source for the WebCodecs engine. Resolves undefined when the host
 * blocks cross-origin reads or does not answer in time, so `<video>` plays it.
 */
async function probeSource(url: string): Promise<WebSource | undefined> {
  const { openWebSource } = await import("../lib/web-engine/engine")
  const opening = openWebSource(url)
  const timeout = new Promise<undefined>((resolve) => window.setTimeout(resolve, PROBE_TIMEOUT_MS))
  const source = await Promise.race([opening.catch(() => undefined), timeout])
  if (!source)
    void opening.then(
      (late) => late.input.dispose(),
      () => undefined,
    )
  return source
}

/**
 * Draws the showing text track's cues over the engine's canvas. The browser
 * only renders cues on a `<video>` that is playing, and the engine bypasses it.
 */
function EngineSubtitles({
  media,
  videoRef,
  position,
}: {
  media: PlaybackMedia
  videoRef: React.RefObject<HTMLVideoElement | null>
  /** The cue line in percent from the top, adjusted for the current video scale. */
  position: () => number
}) {
  const ref = useRef<HTMLDivElement>(null)
  const linePosition = useEffectEvent(position)
  useEffect(() => {
    let shown: TextTrackCue[] = []
    const timer = window.setInterval(() => {
      const element = ref.current
      const video = videoRef.current
      if (!element || !video) return
      const line = linePosition()
      // Anchors the box by the same fraction it sits at, so it never leaves the frame.
      element.style.top = `${line}%`
      element.style.transform = `translateY(-${line}%)`
      const track = Array.from(video.textTracks).find((candidate) => candidate.mode === "showing")
      const time = media.currentTime
      const active = Array.from(track?.cues ?? []).filter(
        (cue) => cue.startTime <= time && cue.endTime > time,
      )
      if (active.length === shown.length && active.every((cue, index) => cue === shown[index]))
        return
      shown = active
      element.replaceChildren(
        ...active.map((cue) => {
          const row = document.createElement("div")
          if (cue instanceof VTTCue) row.append(cue.getCueAsHTML())
          return row
        }),
      )
    }, 100)
    return () => window.clearInterval(timer)
  }, [media, videoRef])
  return (
    <div
      ref={ref}
      className="engine-subtitles pointer-events-none absolute inset-x-0 px-[5%] text-center leading-snug text-white"
    />
  )
}

function isHls(url: string): boolean {
  try {
    return new URL(url).pathname.toLowerCase().endsWith(".m3u8")
  } catch {
    return false
  }
}
