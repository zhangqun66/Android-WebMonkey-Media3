package com.github.warren_bank.webmonkey;

/**
 * Remembers the most recent media request seen by the WebView.
 *
 * This is the native-side fallback for players the injected script cannot reach:
 * a <video> inside a cross-origin iframe, or a player that builds a blob: URL.
 * Manifest URLs (m3u8 / mpd) are preferred over progressive files.
 */
public final class Media3Sniffer {

  private static final long MAX_AGE_MS = 30000L;

  private static volatile String lastManifestUrl;
  private static volatile long lastManifestTs;

  private static volatile String lastFileUrl;
  private static volatile long lastFileTs;

  private Media3Sniffer() {}

  public static void note(String url) {
    if (url == null || url.isEmpty()) return;

    String lower = url.toLowerCase();
    int cut = lower.indexOf('?');
    if (cut < 0) cut = lower.indexOf('#');
    String path = (cut < 0) ? lower : lower.substring(0, cut);

    long now = System.currentTimeMillis();

    if (path.endsWith(".m3u8") || path.endsWith(".mpd")) {
      lastManifestUrl = url;
      lastManifestTs = now;
      return;
    }

    if (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")
      || path.endsWith(".flv") || path.endsWith(".m4v") || path.endsWith(".mov")) {
      lastFileUrl = url;
      lastFileTs = now;
    }
  }

  /** newest usable media URL, manifests first */
  public static String recent() {
    long now = System.currentTimeMillis();

    if (lastManifestUrl != null && (now - lastManifestTs) <= MAX_AGE_MS) {
      return lastManifestUrl;
    }
    if (lastFileUrl != null && (now - lastFileTs) <= MAX_AGE_MS) {
      return lastFileUrl;
    }
    return null;
  }

  /** true when a stream manifest was seen recently (used to decide on full-screen hand-off) */
  public static boolean hasRecentManifest() {
    return lastManifestUrl != null && (System.currentTimeMillis() - lastManifestTs) <= MAX_AGE_MS;
  }
}
