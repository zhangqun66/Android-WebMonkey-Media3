package com.github.warren_bank.webmonkey;

import android.webkit.WebView;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.WeakHashMap;

/**
 * Remembers the most recent media request seen by each browser tab's WebView.
 *
 * This is the native-side fallback for players the injected script cannot reach:
 * a <video> inside a cross-origin iframe, or a player that builds a blob: URL.
 * Manifest URLs (m3u8 / mpd) are preferred over progressive files.
 *
 * 多标签隔离：状态按 WebView 分键存（WeakHashMap，标签关掉 WebView 被回收
 * 后条目自动消失）。后台标签进新页 clear() 只清自己的列表，不会清掉当前
 * 标签的；“Play with Media3”/嗅探列表只读当前标签的，不会播错标签的视频。
 */
public final class Media3Sniffer {

  private static final long MAX_AGE_MS = 30000L;

  // 每标签一份状态：嗅探列表（去重、最新在前、上限 20 条）+
  // 最近的 manifest/文件地址（30 秒有效期）。
  private static final int MAX_LIST = 20;

  private static final class State {
    final ArrayList<String> list = new ArrayList<String>();
    // sniff-main-fix2: intro meta per url + pinned main candidate
    final HashMap<String, String[]> meta = new HashMap<String, String[]>();
    String candidateUrl;
    String lastManifestUrl;
    long lastManifestTs;
    String lastFileUrl;
    long lastFileTs;
  }

  // note() 从 shouldInterceptRequest（IO 线程）调，list()/clear()/recent()
  // 从 UI 线程调，全部 synchronized(states) 护着，避免遍历时被改。
  private static final WeakHashMap<WebView, State> states =
          new WeakHashMap<WebView, State>();

  private Media3Sniffer() {}

  private static State stateFor(WebView view, boolean create) {
    if (view == null) return null;
    State state = states.get(view);
    if ((state == null) && create) {
      state = new State();
      states.put(view, state);
    }
    return state;
  }

  /** 本标签本页嗅到的媒体地址（最新在前，返回副本，外面随便改）。 */
  public static ArrayList<String> list(WebView view) {
    synchronized (states) {
      State state = stateFor(view, false);
      return (state == null)
              ? new ArrayList<String>()
              : new ArrayList<String>(state.list);
    }
  }

  /** 进新页时清空本标签的记录（浏览器 onPageStarted 调），免得旧页的地址混进来。 */
  public static void clear(WebView view) {
    synchronized (states) {
      State state = stateFor(view, false);
      if (state == null) return;
      state.list.clear();
      state.meta.clear();
      state.candidateUrl = null;
      state.lastManifestUrl = null;
      state.lastFileUrl = null;
    }
  }

  // tg-dedup-fix1: TG hls_stream/stream variants of one video
  // differ only in size/quality fields inside the encoded JSON;
  // same docId = same video. List showed 4 copies of one episode.
  private static String tgDocId(String url) {
    if (url == null || !url.contains("stream/")) return null;
    try {
      String d = java.net.URLDecoder.decode(url, "UTF-8");
      java.util.regex.Matcher m = java.util.regex.Pattern
              .compile("(?i)\"docid\"\\s*:\\s*\"?([0-9]+)").matcher(d);
      return m.find() ? m.group(1) : null;
    } catch (Exception e) { return null; }
  }

  private static String sameDocUrl(State state, String url) {
    String doc = tgDocId(url);
    if (doc == null) return null;
    for (String u : state.list) {
      if (!u.equals(url) && doc.equals(tgDocId(u))) return u;
    }
    return null;
  }

  /** 记一条媒体地址进本标签列表（去重、最新在前、超 20 条丢最旧的）。 */
  private static void noteList(State state, String url) {
    if (sameDocUrl(state, url) != null) return;
    state.list.remove(url);
    // sniff-main-fix2: main candidate stays at head, network
    // variants queue behind it instead of pushing it down
    int at = (state.candidateUrl != null && !state.candidateUrl.equals(url)
            && state.list.contains(state.candidateUrl)) ? 1 : 0;
    state.list.add(at, url);
    while (state.list.size() > MAX_LIST) state.list.remove(state.list.size() - 1);
  }

  public static void note(WebView view, String url) {
    if ((view == null) || (url == null) || url.isEmpty()) return;

    String lower = url.toLowerCase();
    int cut = lower.indexOf('?');
    if (cut < 0) cut = lower.indexOf('#');
    String path = (cut < 0) ? lower : lower.substring(0, cut);

    // sniff-main-fix1: drop ad direct links from sniff list
    if (path.matches(".*(^|[./_-])(ad|ads|advert|banner|promo|preroll|vast|doubleclick|googlesyndication|adservice|preview|trailer|sample|teaser)([./_-]|$).*")) return;
    boolean manifest = path.endsWith(".m3u8") || path.endsWith(".mpd");
    boolean file = path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")
      || path.endsWith(".flv") || path.endsWith(".m4v") || path.endsWith(".mov");
    if (!manifest && !file) return;

    long now = System.currentTimeMillis();

    synchronized (states) {
      State state = stateFor(view, true);
      if (manifest) {
        state.lastManifestUrl = url;
        state.lastManifestTs = now;
      } else {
        state.lastFileUrl = url;
        state.lastFileTs = now;
      }
      // sniff-episodes-fix3: sniffed list is the CURRENT video
      // (and its same-meta episodes) only. Once a main candidate
      // exists, bare network-noted urls -- preloads, variants,
      // earlier videos -- must not pile back into the list.
      if (state.candidateUrl == null || url.equals(state.candidateUrl)) {
        noteList(state, url);
      }
    }
  }

  /** sniff-main-fix2: intro meta saved with candidate for list play. */
  public static String[] metaFor(WebView view, String url) {
    synchronized (states) {
      State state = stateFor(view, false);
      if (state == null || url == null) return null;
      String[] m = state.meta.get(url);
      return (m == null) ? null : m.clone();
    }
  }

  public static void noteCandidate(WebView view, String url, String title,
                                   String desc, String source, long durMs) {
    noteCandidate(view, url, title, desc, source, durMs, "");
  }

  // sniff-detail-ui-fix1: meta[4] = poster for detail-style header
  public static void noteCandidate(WebView view, String url, String title,
                                   String desc, String source, long durMs,
                                   String poster) {
    if (view == null || url == null || url.isEmpty()) return;
    synchronized (states) {
      State state = stateFor(view, true);
      // tg-takeover-fix2: a stream candidate replaces any earlier
      // blob candidate (blob relay fetch fails); a late blob must
      // never overwrite a stream candidate already pinned.
      boolean isStream = url.contains("stream/");
      if (url.startsWith("blob:") && state.candidateUrl != null
              && state.candidateUrl.contains("stream/")) return;
      if (isStream) {
        java.util.Iterator<String> it = state.list.iterator();
        while (it.hasNext()) {
          String u = it.next();
          if (u.startsWith("blob:")) { it.remove(); state.meta.remove(u); }
        }
      }
      String sameDoc = sameDocUrl(state, url);
      if (sameDoc != null) url = sameDoc;
      state.candidateUrl = url;
      String[] old = state.meta.get(url);
      String keepPoster = (poster != null && !poster.isEmpty()) ? poster
              : (old != null && old.length > 4 ? old[4] : "");
      String keepDesc = (desc != null && desc.length() >= 10) ? desc
              : (old != null && old.length > 1 ? old[1] : (desc == null ? "" : desc));
      state.meta.put(url, new String[]{title == null ? "" : title,
              keepDesc, source == null ? "" : source,
              String.valueOf(durMs), keepPoster});
      // sniff-episodes-fix3: a newly sniffed video replaces the
      // old ones -- prune list+meta to the current meta only, so
      // earlier sniffed videos neither stay in the sniff list
      // nor leak into 分集. Same-meta episodes are kept.
      String[] cur = new String[]{url, title == null ? "" : title,
              keepDesc, source == null ? "" : source,
              String.valueOf(durMs), keepPoster};
      int droppedOld = 0;
      java.util.Iterator<String> pit = state.list.iterator();
      while (pit.hasNext()) {
        String u = pit.next();
        if (u.equals(url)) continue;
        String[] m = state.meta.get(u);
        String[] row = new String[]{u,
            m != null && m.length > 0 ? m[0] : "",
            m != null && m.length > 1 ? m[1] : "",
            m != null && m.length > 2 ? m[2] : "",
            m != null && m.length > 3 ? m[3] : "0",
            m != null && m.length > 4 ? m[4] : ""};
        if (!sameEpisodeMeta(row, cur)) {
          pit.remove();
          state.meta.remove(u);
          droppedOld++;
        }
      }
      if (droppedOld > 0) {
        SpiderLog.log("sniff-episodes-fix3 prune old sniffed dropped="
                + droppedOld + " keep=" + (state.list.size()
                + (state.list.contains(url) ? 0 : 1)));
      }
    }
    noteCandidate(view, url);
  }

  /** tg-early-fix1: early candidate turned out short; drop it. */
  public static void removeCandidate(WebView view, String url) {
    synchronized (states) {
      State state = stateFor(view, false);
      if (state == null || url == null) return;
      state.list.remove(url);
      state.meta.remove(url);
      if (url.equals(state.candidateUrl)) state.candidateUrl = null;
    }
  }

  /** sniff-main-fix1: main-video candidate from page, list head. */
  public static void noteCandidate(WebView view, String url) {
    if (view == null || url == null || url.isEmpty()) return;
    if (url.startsWith("blob:") || url.contains("stream/")) {
      synchronized (states) {
        State state = stateFor(view, true);
        if (url.startsWith("blob:") && state.candidateUrl != null
                && state.candidateUrl.contains("stream/")) return;
        noteList(state, url);
      }
      return;
    }
    note(view, url);
    synchronized (states) {
      State state = stateFor(view, false);
      if (state != null && state.list.contains(url)) {
        state.list.remove(url); state.list.add(0, url);
      }
    }
  }

  // sniff-episodes-fix2: episodes are only the videos under the
  // CURRENT meta (page og meta / tapped TG message caption).
  // The sniff list itself keeps earlier entries for list play,
  // but previously sniffed videos from another meta, and bare
  // network-noted urls with no meta at all, must not leak into
  // 分集. Same meta = same desc, or (one desc missing) same
  // title, with no conflicting source; different desc = other
  // meta even when the title line happens to match.
  private static String normMeta(String s) {
    return (s == null) ? "" : s.trim().replaceAll("\\s+", " ");
  }

  private static int commonPrefix(String a, String b) {
    int n = Math.min(a.length(), b.length());
    int i = 0;
    while (i < n && a.charAt(i) == b.charAt(i)) i++;
    return i;
  }

  public static boolean sameEpisodeMeta(String[] a, String[] b) {
    if (a == null || b == null) return false;
    String aTitle = normMeta(a.length > 1 ? a[1] : "");
    String bTitle = normMeta(b.length > 1 ? b[1] : "");
    String aDesc = normMeta(a.length > 2 ? a[2] : "");
    String bDesc = normMeta(b.length > 2 ? b[2] : "");
    String aSource = normMeta(a.length > 3 ? a[3] : "");
    String bSource = normMeta(b.length > 3 ? b[3] : "");
    if (!aSource.isEmpty() && !bSource.isEmpty()
            && !aSource.equals(bSource)) return false;
    if (!aDesc.isEmpty() && !bDesc.isEmpty()) {
      if (aDesc.equals(bDesc)) return true;
      // Same show, caption captured with slightly different
      // fields/tags per episode: same title base (episode label
      // stripped) plus overlapping desc still counts as one meta.
      String aBase = aTitle.replaceAll("第[0-9]+[集话話]", "").trim();
      String bBase = bTitle.replaceAll("第[0-9]+[集话話]", "").trim();
      if (!aBase.isEmpty() && aBase.equals(bBase)
              && (aDesc.contains(bDesc) || bDesc.contains(aDesc)
                  || commonPrefix(aDesc, bDesc) >= 40)) return true;
      return false;
    }
    String aBase2 = aTitle.replaceAll("第[0-9]+[集话話]", "").trim();
    String bBase2 = bTitle.replaceAll("第[0-9]+[集话話]", "").trim();
    if (!aBase2.isEmpty() && aBase2.equals(bBase2)) return true;
    // sniff-episodes-fix4: page episodes noted together share
    // the current meta; when title/desc are both empty the
    // shared non-empty source is the meta link. Bare network
    // urls have no source, so they still cannot leak in.
    return aTitle.isEmpty() && bTitle.isEmpty()
            && !aSource.isEmpty() && aSource.equals(bSource);
  }

  // sniff-episodes-fix1: same-page sniffed videos as episodes.
  // Snapshot rows are [url,title,desc,source,durMs,poster] in
  // sniff-list order; current video is guaranteed present (its
  // fresh meta wins) so the player can mark/switch episodes.
  // sniff-episodes-fix2: only rows sharing the current meta.
  public static ArrayList<String[]> episodeSnapshot(WebView view,
      String currentUrl, String title, String desc, String source,
      long durMs, String poster) {
    ArrayList<String[]> out = new ArrayList<String[]>();
    if (currentUrl == null || currentUrl.isEmpty()) return out;
    // Current meta: fresh payload wins, stored meta fills gaps.
    String[] stored = metaFor(view, currentUrl);
    String[] current = new String[]{currentUrl,
        (title != null && !title.isEmpty()) ? title
            : (stored != null && stored.length > 0 ? stored[0] : ""),
        (desc != null && !desc.isEmpty()) ? desc
            : (stored != null && stored.length > 1 ? stored[1] : ""),
        (source != null && !source.isEmpty()) ? source
            : (stored != null && stored.length > 2 ? stored[2] : ""),
        durMs > 0L ? String.valueOf(durMs)
            : (stored != null && stored.length > 3 ? stored[3] : "0"),
        (poster != null && !poster.isEmpty()) ? poster
            : (stored != null && stored.length > 4 ? stored[4] : "")};
    boolean seenCurrent = false;
    int dropped = 0;
    for (String u : list(view)) {
      if (u.equals(currentUrl)) {
        seenCurrent = true;
        out.add(current);
        continue;
      }
      String[] m = metaFor(view, u);
      String[] row = new String[]{u,
          m != null && m.length > 0 ? m[0] : "",
          m != null && m.length > 1 ? m[1] : "",
          m != null && m.length > 2 ? m[2] : "",
          m != null && m.length > 3 ? m[3] : "0",
          m != null && m.length > 4 ? m[4] : ""};
      if (sameEpisodeMeta(row, current)) out.add(row);
      else dropped++;
    }
    if (!seenCurrent) out.add(0, current);
    SpiderLog.log("sniff-episodes-fix2 current-meta episodes=" + out.size()
            + " dropped-other-meta=" + dropped);
    return out;
  }

  // sniff-episodes-fix4: other videos already seen on this
  // page/album (JS stream registry) join 分集 under the current
  // meta. They are not candidates: no toast, no direct launch,
  // no prune of the current video; dedupe by TG docId as usual.
  public static void noteEpisodes(WebView view, String currentUrl,
                                  ArrayList<String[]> rows) {
    if (view == null || rows == null || rows.isEmpty()) return;
    synchronized (states) {
      State state = stateFor(view, true);
      int added = 0;
      for (String[] row : rows) {
        if (row == null || row.length < 1) continue;
        String url = row[0];
        if (url == null || url.isEmpty() || url.startsWith("blob:")) continue;
        if (!url.equals(currentUrl) && sameDocUrl(state, url) != null) continue;
        if (!state.list.contains(url)) {
          state.list.add(url);
          added++;
        }
        String[] old = state.meta.get(url);
        String desc = row.length > 2 && row[2] != null ? row[2] : "";
        if (old == null || (old.length > 1 && desc.length() > old[1].length())) {
          state.meta.put(url, new String[]{
              row.length > 1 && row[1] != null ? row[1] : "",
              desc,
              row.length > 3 && row[3] != null ? row[3] : "",
              row.length > 4 && row[4] != null ? row[4] : "0",
              row.length > 5 && row[5] != null ? row[5] : ""});
        }
      }
      while (state.list.size() > MAX_LIST) {
        String tail = state.list.get(state.list.size() - 1);
        if (tail.equals(currentUrl) || tail.equals(state.candidateUrl)) break;
        state.list.remove(state.list.size() - 1);
        state.meta.remove(tail);
      }
      if (added > 0) {
        SpiderLog.log("sniff-episodes-fix4 page episodes added=" + added
                + " list=" + state.list.size());
      }
    }
  }

  public static int episodeIndex(ArrayList<String[]> eps, String url) {
    if (eps == null || url == null) return 0;
    for (int i = 0; i < eps.size(); i++) {
      if (url.equals(eps.get(i)[0])) return i;
    }
    return 0;
  }

  /** newest usable media URL for this tab, manifests first */
  public static String recent(WebView view) {
    synchronized (states) {
      State state = stateFor(view, false);
      if (state == null) return null;

      // tg-early-fix1: "Play with Media3" used recent() only, which
      // never returns the pinned blob:/stream candidate, so the
      // button did nothing on TG while list play worked. Candidate
      // is this page's main video; prefer it (clear() resets it).
      if (state.candidateUrl != null && !state.candidateUrl.isEmpty()) {
        return state.candidateUrl;
      }
      long now = System.currentTimeMillis();

      if (state.lastManifestUrl != null && (now - state.lastManifestTs) <= MAX_AGE_MS) {
        return state.lastManifestUrl;
      }
      if (state.lastFileUrl != null && (now - state.lastFileTs) <= MAX_AGE_MS) {
        return state.lastFileUrl;
      }
      return null;
    }
  }

  /** true when a stream manifest was seen recently in this tab (used to decide on full-screen hand-off) */
  public static boolean hasRecentManifest(WebView view) {
    synchronized (states) {
      State state = stateFor(view, false);
      return (state != null)
        && (state.lastManifestUrl != null)
        && ((System.currentTimeMillis() - state.lastManifestTs) <= MAX_AGE_MS);
    }
  }
}
