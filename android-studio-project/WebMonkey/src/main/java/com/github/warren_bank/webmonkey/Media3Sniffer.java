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

  // 浏览器嗅探列表：本页抓到的媒体地址（去重、最新在前、上限 20 条）。
  // note() 从 shouldInterceptRequest（IO 线程）调，list()/clear() 从 UI 线程调，
  // 用 synchronized 护着，避免遍历时被改。recent()/hasRecentManifest() 不动，
  // 菜单“Play with Media3”和全屏交接还走它们。
  private static final int MAX_LIST = 20;
  private static final java.util.ArrayList<String> recentList = new java.util.ArrayList<String>();

  private static volatile String lastManifestUrl;
  private static volatile long lastManifestTs;

  private static volatile String lastFileUrl;
  private static volatile long lastFileTs;

  private Media3Sniffer() {}

  /** 本页嗅到的媒体地址（最新在前，返回副本，外面随便改）。 */
  public static java.util.ArrayList<String> list() {
    synchronized (recentList) {
      return new java.util.ArrayList<String>(recentList);
    }
  }

  /** 进新页时清空（浏览器 onPageStarted 调），免得旧页的地址混进来。 */
  public static void clear() {
    synchronized (recentList) {
      recentList.clear();
    }
    lastManifestUrl = null;
    lastFileUrl = null;
  }

  /** 记一条媒体地址进列表（去重、最新在前、超 20 条丢最旧的）。 */
  private static void noteList(String url) {
    synchronized (recentList) {
      recentList.remove(url);
      recentList.add(0, url);
      while (recentList.size() > MAX_LIST) recentList.remove(recentList.size() - 1);
    }
  }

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
      noteList(url);
      return;
    }

    if (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")
      || path.endsWith(".flv") || path.endsWith(".m4v") || path.endsWith(".mov")) {
      lastFileUrl = url;
      lastFileTs = now;
      noteList(url);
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
