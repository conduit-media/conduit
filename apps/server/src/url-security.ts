const LOOPBACK_HOSTS = new Set(["localhost", "127.0.0.1", "[::1]"])

/**
 * An installed add-on or M3U playlist. Many IPTV providers only offer plain HTTP, so playlists may
 * use it. Clients tell the two apart the same way.
 */
export function parseAddonUrl(value: string, label: string): URL {
  return parseTrustedHttpUrl(
    value,
    label,
    (url) => !url.pathname.replace(/\/+$/, "").endsWith("manifest.json"),
  )
}

export function parseTrustedHttpUrl(
  value: string,
  label: string,
  allowsHttp: (url: URL) => boolean = () => false,
): URL {
  let url: URL
  try {
    url = new URL(value)
  } catch {
    throw new Error(`${label} must be a valid HTTP(S) URL`)
  }
  if (url.username || url.password) {
    throw new Error(`${label} must not contain URL credentials`)
  }
  if (url.protocol === "https:") return url
  if (url.protocol === "http:" && (LOOPBACK_HOSTS.has(url.hostname.toLowerCase()) || allowsHttp(url))) return url
  throw new Error(`${label} must use HTTP or HTTPS (non-loopback HTTP is disallowed; use HTTPS)`)
}
