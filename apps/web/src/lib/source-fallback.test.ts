// @vitest-environment jsdom

import { describe, expect, it } from "vitest"
import { SourceFallback, sourceLabel } from "./source-fallback"

const stream = (name: string, bingeGroup?: string) => ({
  key: name,
  addonId: "addon",
  addonName: "Add-on",
  url: `https://example.test/${name}.mp4`,
  name,
  behaviorHints: { bingeGroup },
})

describe("SourceFallback", () => {
  it("tries similar sources first and none twice", () => {
    const [a, b, c] = [stream("a", "hd"), stream("b", "sd"), stream("c", "hd")]
    const fallback = new SourceFallback()
    fallback.follow("video")
    fallback.markFailed(a)
    expect(fallback.next([a, b, c], a, 5)).toBe(c)
    fallback.markFailed(c)
    expect(fallback.next([a, b, c], c, 5)).toBe(b)
    fallback.markFailed(b)
    expect(fallback.next([a, b, c], b, 5)).toBeUndefined()
    expect(fallback.exhaustedMessage()).toBe("Tried 2 other sources. There are no more to try.")
    expect(fallback.failedFor("video")).toBe(true)
    fallback.follow("other video")
    expect(fallback.next([a, b, c], a, 5)).toBe(a)
  })

  it("stops at the limit until the viewer asks for more", () => {
    const [a, b, c] = [stream("a"), stream("b"), stream("c")]
    const fallback = new SourceFallback()
    fallback.markFailed(a)
    expect(fallback.next([a, b, c], a, 0)).toBeUndefined()
    expect(fallback.next([a, b, c], a, 1)).toBe(b)
    fallback.markFailed(b)
    expect(fallback.next([a, b, c], b, 1)).toBeUndefined()
    expect(fallback.exhaustedMessage()).toBe(
      "Stopped after trying 1 other source. Choose one below.",
    )
    fallback.restart()
    expect(fallback.next([a, b, c], b, 1)).toBe(c)
  })

  it("names a source on one line", () => {
    expect(sourceLabel({ ...stream("x"), name: "Example\n1080p" })).toBe("Example 1080p")
    expect(sourceLabel({ ...stream("x"), name: undefined })).toBe("Add-on")
  })
})
