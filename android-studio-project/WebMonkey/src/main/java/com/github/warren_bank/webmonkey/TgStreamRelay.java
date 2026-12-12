package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import android.util.Base64;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * tg-stream-fix1: Telegram web video to native Media3.
 *
 * The page video src is a blob:/service-worker stream URL that only
 * the page itself can read (login state + service worker). Like the
 * TG media-downloader userscript, fetch it in page context with a
 * Range header, bridge the bytes back base64, and serve them from
 * the local proxy as 206 partial content so Media3 can play/seek.
 * The page stays alive while a session is active (onPause checks).
 */
public final class TgStreamRelay {

  // tg-early-fix1: 1MB chunks = first bytes sooner through the
  // base64 page bridge; cache keeps the same 64MB budget.
  private static final int CHUNK = 1024 * 1024;
  private static final int CACHE_CHUNKS = 64; // 64MB LRU per session
  private static final java.util.concurrent.ExecutorService PREFETCH =
          java.util.concurrent.Executors.newFixedThreadPool(3);
  private static final long SESSION_TTL_MS = 30L * 60L * 1000L;

  private static final class Session {
    WeakReference<WebView> pageRef;
    String id;
    String url;
    final java.util.Set<Long> inFlight = new java.util.HashSet<Long>();
    long at;
    long total = -1;
    String mime = "";
    int lastStatus;
    String lastError = "";
    // tg-stream-fix2: chunk cache. The MP4 extractor re-requests the
    // head and the tail (moov at end of a 1.7GB file) several times
    // before first frame; without cache every repeat re-fetched 1MB
    // through the page bridge and playback never started.
    boolean prefetchRunning;
    long prefetchTarget;
    boolean keepaliveRunning;
    volatile boolean stopped;
    final LinkedHashMap<Long, byte[]> cache =
            new LinkedHashMap<Long, byte[]>(16, 0.75f, true);
  }

  private static final class Pending {
    final CountDownLatch latch = new CountDownLatch(1);
    int status;
    String contentRange = "";
    String mime = "";
    byte[] body;
    String error = "";
  }

  private static final ConcurrentHashMap<String, Session> SESSIONS =
          new ConcurrentHashMap<String, Session>();
  private static final ConcurrentHashMap<Integer, Pending> PENDING =
          new ConcurrentHashMap<Integer, Pending>();
  private static final AtomicInteger SEQ = new AtomicInteger(1);
  // sniff-direct-fix4: cap concurrent page-bridge fetches.
  // Warm + prefetch + extractor head/tail in parallel (and
  // several sessions after rapid taps) overloaded the TG
  // service worker: fetches timed out with empty error and
  // retries piled more on. Two in flight keeps head+tail
  // parallel without flooding the page.
  private static final java.util.concurrent.Semaphore FETCH_GATE =
          new java.util.concurrent.Semaphore(2, true);
  // sniff-fetch-fix1: newest registered session wins. Log
  // 2026-12-12 15:10-15:14: abandoned sessions kept prefetching
  // and retrying far chunks (start=22020096 abort/retry loops)
  // through the 2-wide gate and the TG service worker, so the
  // newly tapped video starved at start=0 and never started,
  // while cached/large videos played. Background work and
  // retries of superseded sessions now stop; cache hits and a
  // first foreground try still work for a stacked old player.
  private static volatile String ACTIVE_ID = "";

  private TgStreamRelay() {}

  public static boolean isTelegramPage(String page) {
    if (page == null) return false;
    String p = page.toLowerCase(java.util.Locale.US);
    return p.contains("://web.telegram.org/") || p.contains("://webk.telegram.org/")
            || p.contains("://webz.telegram.org/");
  }

  /** Register a TG stream; returns local proxy URL or null. */
  public static String register(WebView page, String url) {
    if (page == null || url == null || url.isEmpty()) return null;
    com.github.warren_bank.webmonkey.spider.SpiderProxyServer.start(null);
    int port = com.github.warren_bank.webmonkey.spider.SpiderProxyServer.getPort();
    if (port <= 0) {
      SpiderLog.log("tg-stream-fix1 register fail no proxy port");
      return null;
    }
    // sniff-yunshui-fix1: re-entering the same video created a
    // fresh session and threw away the head/tail chunk cache, so
    // a 1.8GB file paid the cold bridge fetch again every entry
    // (first frame ~30s). Reuse the session for the same URL.
    for (Session old : SESSIONS.values()) {
      if (url.equals(old.url) && old.pageRef.get() != null) {
        old.pageRef = new WeakReference<WebView>(page);
        old.at = System.currentTimeMillis();
        old.stopped = false;
        ACTIVE_ID = old.id;
        startKeepalive(old);
        SpiderLog.log("sniff-yunshui-fix1 reuse session cached="
                + old.cache.size() + " total=" + old.total);
        return "http://127.0.0.1:" + port + "/proxy?do=tgstream&id="
                + old.id + "&type=mp4";
      }
    }
    Session s = new Session();
    s.pageRef = new WeakReference<WebView>(page);
    s.url = url;
    s.at = System.currentTimeMillis();
    String id = Integer.toHexString((url + System.nanoTime()).hashCode());
    s.id = id;
    if (SESSIONS.size() > 8) SESSIONS.clear();
    SESSIONS.put(id, s);
    ACTIVE_ID = id;
    startKeepalive(s);
    // tg-early-fix1: warm head (ftyp) and tail (moov) chunks now,
    // while the player activity opens, instead of making the
    // extractor wait on two cold bridge fetches (spinning start).
    final Session warm = s;
    PREFETCH.execute(new Runnable() {
      @Override public void run() {
        // sniff-fetch-fix2: head chunk is foreground-class.
        // As background it got the 12s abort, and serve()
        // single-flight-waited on that same in-flight chunk,
        // so start=0 aborted at 12s (log 15:23:00 register ->
        // 15:23:12 abort) and the retry hit a quiet SW.
        if (fetchChunk(warm, 0L, false) == null) return;
        // sniff-viewer-switch-fix1: do NOT close the web media
        // viewer while this episode plays. Device test proved
        // closing it cuts the relay stream (SW stops serving
        // ranges once its viewer is gone), even after the head
        // chunk arrived. The viewer stays open for the whole
        // playback; wakePage below only keeps its video
        // muted-playing (no double audio, SW keeps serving).
        // The viewer is closed only at switch time, inside
        // clickAlbumMid, right before sim-clicking the next
        // tile.
        if (warm.total > CHUNK) {
          long tail = ((warm.total - 1L) / CHUNK) * CHUNK;
          if (tail > 0L) fetchChunk(warm, tail, true);
        }
        SpiderLog.log("tg-early-fix1 warm done total=" + warm.total
                + " cached=" + warm.cache.size());
      }
    });
    // sniff-fetch-fix2: keep the page video muted-playing so
    // the SW keeps serving ranges while the player opens.
    wakePage(s);
    SpiderLog.log("sniff-fetch-fix2 registered id=" + id
            + " blob=" + url.startsWith("blob:"));
    return "http://127.0.0.1:" + port + "/proxy?do=tgstream&id=" + id + "&type=mp4";
  }

  // sniff-eps-display-fix1: player tapping a 分集 row has no
  // WebView; reuse the page a live session already holds to
  // register that row through the existing register() path.
  // Additive only: existing register/serve/fetch paths unchanged.
  public static String registerFromActive(String url) {
    for (Session s : SESSIONS.values()) {
      WebView page = s.pageRef == null ? null : s.pageRef.get();
      if (page != null) {
        SpiderLog.log("sniff-eps-display-fix1 register episode via active page");
        return register(page, url);
      }
    }
    SpiderLog.log("sniff-eps-display-fix1 register fail no active page");
    return null;
  }

  // sniff-album-fix6: placeholder 分集 row tap. The sibling tile
  // has no stream address until TG loads it, so click that tile
  // in the page (same WebView the relay already holds); the
  // existing intent/sniff/direct path then opens that episode.
  // Mid is digits-only, checked before it enters the JS string.
  public static boolean clickAlbumMid(final String mid) {
    return clickAlbumMid(mid, "");
  }

  // sniff-eps-flow-fix1: episode switch identity. Before the
  // sim-click, record epSwitch{mid,mids,oldDoc} in the page so
  // sniff waits for THIS tile's stream and the old episode can
  // never notify/direct-launch again in its place. midsCsv is
  // the current meta's tile mids in grid order (digits/commas).
  public static boolean clickAlbumMid(final String mid,
                                      final String midsCsv) {
    if (mid == null || !mid.matches("[0-9]+")) return false;
    for (Session s : SESSIONS.values()) {
      final WebView page = s.pageRef == null ? null : s.pageRef.get();
      if (page == null) continue;
      page.post(new Runnable() {
        @Override public void run() {
          try {
            String midsJs = (midsCsv != null
                    && midsCsv.matches("[0-9,]+")) ? midsCsv : "";
            page.evaluateJavascript(
              "(function(){try{var st=window.__wm3;if(st){"
              + "var mids='" + midsJs + "'.split(',')"
              + ".filter(function(x){return x;});"
              + "var old='';try{var mm=decodeURIComponent("
              + "st.tgUrl||'').match(/\"docid\"\\s*:\\s*\"?(\\d+)/i);"
              + "old=mm?mm[1]:'';}catch(e){}"
              + "st.epSwitch={mid:'" + mid + "',mids:mids,"
              + "oldDoc:old,at:Date.now()};"
              + "if(old)st.tgExcludeDoc=old;st.tgUrl='';"
              + "st.tgUrlAt=0;}"
              // sniff-viewer-switch-fix1: switch time is the
              // ONLY moment the old web player page is closed.
              // Order matters: close the viewer first (back to
              // the channel list, where the tile lives), then
              // sim-click the new tile, sniff it, wake media3.
              // Closing during playback cut the stream, so it
              // never happens before this point.
              + "var vw=document.querySelector("
              + "'[class*=\"media-viewer\"],[class*=\"MediaViewer\"]');"
              + "var delay=0;"
              + "if(vw){var vs=document.querySelectorAll('video');"
              + "for(var i=0;i<vs.length;i++){try{vs[i].muted=true;"
              + "vs[i].pause();}catch(e){}}"
              + "var btn=vw.querySelector("
              + "'[aria-label*=\"close\" i],[title*=\"close\" i],"
              + "[class*=\"close\" i]');"
              + "if(btn){try{btn.click();}catch(e){}}"
              + "['keydown','keyup'].forEach(function(n){try{"
              + "document.dispatchEvent(new KeyboardEvent(n,"
              + "{key:'Escape',code:'Escape',keyCode:27,"
              + "bubbles:true,cancelable:true}));}catch(e){}});"
              + "delay=450;}"
              + "setTimeout(function(){try{"
              + "var el=document.querySelector("
              + "'[data-mid=\"" + mid + "\"]');if(!el)return;"
              + "var t=el.querySelector('video,img,canvas')||el;"
              + "t.scrollIntoView({block:'center'});"
              + "['pointerdown','mousedown','mouseup','click']"
              + ".forEach(function(n){try{t.dispatchEvent("
              + "new MouseEvent(n,{bubbles:true,cancelable:true}));"
              + "}catch(e){}});"
              + "try{t.click();}catch(e){}}catch(e){}},delay);"
              + "}catch(e){}})();", null);
          } catch (Throwable ignored) {}
        }
      });
      SpiderLog.log("sniff-album-fix6 click album tile mid=" + mid
              + " sniff-viewer-switch-fix1 close viewer then sim click");
      return true;
    }
    SpiderLog.log("sniff-album-fix6 click fail no active page");
    return false;
  }


  // sniff-back-fix1: exit cleanup. Called only when the media3
  // player page itself is closing from the original window
  // (system back), never during playback: closing the viewer
  // cuts the relay stream, but playback has ended, so close the
  // original web player page and return the page to the channel
  // list. No live session (non-TG sniff) is a no-op. Other exits
  // deliberately do NOT call this: switch-to-mpv keeps playing
  // the same stream, episode sim-click closes the viewer inside
  // clickAlbumMid, cdrm back-to-page needs the web player alive.
  public static void closeViewerOnExit() {
    for (Session s : SESSIONS.values()) {
      s.stopped = true; // sniff-relay-keepalive-fix1: exit ends keepalive
      final WebView page = s.pageRef == null ? null : s.pageRef.get();
      if (page == null) continue;
      page.post(new Runnable() {
        @Override public void run() {
          try {
            page.evaluateJavascript(
              "(function(){try{"
              + "var vw=document.querySelector("
              + "'[class*=\"media-viewer\"],[class*=\"MediaViewer\"]');"
              + "var vs=document.querySelectorAll('video');"
              + "for(var i=0;i<vs.length;i++){try{vs[i].muted=true;"
              + "vs[i].pause();}catch(e){}}"
              + "if(vw){var btn=vw.querySelector("
              + "'[aria-label*=\"close\" i],[title*=\"close\" i],"
              + "[class*=\"close\" i]');"
              + "if(btn){try{btn.click();}catch(e){}}"
              + "['keydown','keyup'].forEach(function(n){try{"
              + "document.dispatchEvent(new KeyboardEvent(n,"
              + "{key:'Escape',code:'Escape',keyCode:27,"
              + "bubbles:true,cancelable:true}));}catch(e){}});}"
              + "}catch(e){}})();", null);
          } catch (Throwable ignored) {}
        }
      });
      SpiderLog.log("sniff-back-fix1 viewer closed on exit");
      return;
    }
    SpiderLog.log("sniff-back-fix1 exit no active page, viewer untouched");
  }

  public static boolean isActive() {
    long now = System.currentTimeMillis();
    for (Session s : SESSIONS.values()) {
      if (now - s.at < SESSION_TTL_MS && s.pageRef.get() != null) return true;
    }
    return false;
  }

  /** Bridge callback from page JS. */
  public static void onChunk(int reqId, int status, String contentRange,
                             String mime, String base64) {
    Pending p = PENDING.remove(Integer.valueOf(reqId));
    if (p == null) return;
    p.status = status;
    p.contentRange = contentRange == null ? "" : contentRange;
    p.mime = mime == null ? "" : mime;
    try {
      p.body = (base64 == null || base64.isEmpty())
              ? new byte[0] : Base64.decode(base64, Base64.DEFAULT);
    } catch (Throwable e) {
      p.error = "b64 " + e;
      p.body = new byte[0];
    }
    p.latch.countDown();
  }

  public static void onError(int reqId, String error) {
    Pending p = PENDING.remove(Integer.valueOf(reqId));
    if (p == null) return;
    p.error = error == null ? "fetch fail" : error;
    p.latch.countDown();
  }

  /** Proxy dispatch: params carry query + request headers (Range). */
  public static Object[] serve(Map<String, String> params) {
    String id = params.get("id");
    Session s = id == null ? null : SESSIONS.get(id);
    if (s == null) return fail(410, "tg session gone");
    WebView page = s.pageRef.get();
    if (page == null) return fail(410, "tg page gone");
    s.at = System.currentTimeMillis();

    long start = 0;
    long end = -1;
    long suffix = -1;
    boolean hasRange = false;
    String range = headerIgnoreCase(params, "range");
    if (range != null) {
      try {
        String r = range.trim().toLowerCase(java.util.Locale.US);
        if (r.startsWith("bytes=")) {
          hasRange = true;
          String spec = r.substring(6);
          int comma = spec.indexOf(',');
          if (comma >= 0) spec = spec.substring(0, comma);
          int dash = spec.indexOf('-');
          if (dash > 0) start = Long.parseLong(spec.substring(0, dash).trim());
          if (dash >= 0 && dash + 1 < spec.length()) {
            long tail = Long.parseLong(spec.substring(dash + 1).trim());
            if (dash == 0) suffix = tail; else end = tail;
          }
        }
      } catch (Throwable ignored) {}
    }
    // tg-stream-fix3: fetch the first chunk up front only to learn
    // total/mime, then stream continuously to the requested end.
    // fix1/fix2 returned a single <=2MB chunk as the whole 206 body:
    // legal HTTP, but Media3's MP4 extractor reads an open-ended
    // range as one continuous stream, hit EOF in the middle of the
    // tail moov box, and restarted sniffing head/tail forever
    // (device log 2026-12-12: repeated start=0 / tail serves, no
    // first frame). A short Content-Range does not make the
    // progressive loader reopen at the next offset.
    long probeStart = suffix > 0 && s.total > 0
            ? Math.max(0, s.total - suffix) : start;
    long chunkStart = (probeStart / CHUNK) * CHUNK;
    byte[] chunk = fetchChunkRetry(s, chunkStart, 5);
    if (chunk == null) return fail(503, "tg fetch fail");
    if (suffix > 0 && s.total > 0) {
      start = Math.max(0, s.total - suffix);
      end = s.total - 1;
      chunkStart = (start / CHUNK) * CHUNK;
      if (chunkStart != (probeStart / CHUNK) * CHUNK) {
        chunk = fetchChunkRetry(s, chunkStart, 5);
        if (chunk == null) return fail(503, "tg fetch fail");
      }
    }
    if (s.total > 0 && start >= s.total) return fail(416, "range not satisfiable");
    int off = (int) (start - chunkStart);
    if (off >= chunk.length && s.total <= 0) return fail(416, "range not satisfiable");
    long respEnd;
    if (end >= start) respEnd = end;
    else if (s.total > 0) respEnd = s.total - 1;
    else respEnd = -1;
    if (s.total > 0 && respEnd >= s.total) respEnd = s.total - 1;
    Map<String, String> extra = new LinkedHashMap<String, String>();
    extra.put("Accept-Ranges", "bytes");
    if (hasRange && s.total > 0) {
      extra.put("Content-Range", "bytes " + start + "-" + respEnd + "/" + s.total);
    }
    String mime = s.mime;
    if (mime == null || mime.isEmpty()
            || "application/octet-stream".equalsIgnoreCase(mime)) {
      mime = "video/mp4";
    }
    SpiderLog.log("tg-stream-fix3 serve start=" + start + " end=" + respEnd
            + " total=" + s.total + " mime=" + mime
            + " cached=" + s.cache.size());
    prefetch(s, chunkStart);
    int status = hasRange && s.total > 0 ? 206 : 200;
    InputStream body = new RelayInputStream(s, start, respEnd, chunkStart, chunk);
    return new Object[]{Integer.valueOf(status), mime, body, extra};
  }

  /**
   * Continuous range stream: serves chunk after chunk (cache-first,
   * page-bridge fetch on miss) until the requested end or EOF, so
   * the extractor sees one unbroken byte stream per Range request.
   * ProxyHttpServer writes InputStream bodies chunked; the
   * Content-Range header above carries start/end/total.
   */
  private static final class RelayInputStream extends InputStream {
    private final Session session;
    private final long end; // inclusive, -1 = to EOF
    private long pos;
    private long chunkStart;
    private byte[] chunk;
    private boolean closed;

    RelayInputStream(Session s, long start, long end,
                     long chunkStart, byte[] firstChunk) {
      this.session = s;
      this.pos = start;
      this.end = end;
      this.chunkStart = chunkStart;
      this.chunk = firstChunk;
    }

    @Override public int read() throws IOException {
      byte[] one = new byte[1];
      int n = read(one, 0, 1);
      return n < 0 ? -1 : (one[0] & 0xff);
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
      if (closed) throw new IOException("tg stream closed");
      if (len == 0) return 0;
      if (end >= 0 && pos > end) return -1;
      while (chunk == null || pos - chunkStart >= chunk.length) {
        long next = chunk == null ? (pos / CHUNK) * CHUNK
                : chunkStart + CHUNK;
        if (end >= 0 && next > end) return -1;
        if (session.total > 0 && next >= session.total) return -1;
        byte[] fetched = fetchChunkRetry(session, next, 3);
        if (fetched == null || fetched.length == 0) {
          if (pos == 0 || (end >= 0 && pos <= end
                  && session.total > 0 && pos < session.total)) {
            throw new IOException("tg fetch fail at " + next);
          }
          return -1;
        }
        chunkStart = next;
        chunk = fetched;
        session.at = System.currentTimeMillis();
        // Read-ahead: warm following chunks while this one plays.
        prefetch(session, chunkStart);
      }
      int avail = (int) (chunk.length - (pos - chunkStart));
      int n = Math.min(len, avail);
      if (end >= 0) n = (int) Math.min(n, end - pos + 1);
      if (n <= 0) return -1;
      System.arraycopy(chunk, (int) (pos - chunkStart), b, off, n);
      pos += n;
      return n;
    }

    @Override public void close() {
      closed = true;
      chunk = null;
    }
  }

  private static void prefetch(final Session s, final long chunkStart) {
    // sniff-fetch-fix1: coalesce read-ahead. Every serve/chunk
    // read used to queue another prefetch task on an unbounded
    // queue; stale tasks fetched far-ahead chunks nobody needed
    // and held the gate. One read-ahead loop per session max.
    synchronized (s.cache) {
      // sniff-relay-keepalive-fix1: remember the newest
      // playback position even when a loop is already
      // running; the old loop was anchored to a stale
      // chunk and its 3MB read-ahead (~11s at this file's
      // bitrate) drained during one 45s supply stall.
      if (chunkStart > s.prefetchTarget) s.prefetchTarget = chunkStart;
      if (s.prefetchRunning) return;
      s.prefetchRunning = true;
    }
    PREFETCH.execute(new Runnable() {
      @Override public void run() {
        try {
          long next = chunkStart + CHUNK;
          while (!s.stopped && s.id.equals(ACTIVE_ID)) {
            long target;
            synchronized (s.cache) { target = s.prefetchTarget; }
            if (next > target + 10L * CHUNK) break;
            if (s.total > 0 && next >= s.total) return;
            boolean cached;
            synchronized (s.cache) {
              cached = s.cache.containsKey(Long.valueOf(next));
            }
            if (!cached && fetchChunk(s, next, true) == null) {
              // One stall must not kill read-ahead for good;
              // wake the page and retry the same chunk once
              // after a short pause, then give up this loop
              // (next chunk read re-triggers prefetch).
              wakePage(s);
              try { Thread.sleep(3000L); }
              catch (InterruptedException e) { return; }
              if (fetchChunk(s, next, true) == null) return;
            }
            next += CHUNK;
          }
        } finally {
          synchronized (s.cache) { s.prefetchRunning = false; }
        }
      }
    });
  }

  // tg-takeover-fix2: early takeover can register before the
  // service worker is ready to serve ranges (first fetch fails,
  // serve answered 503, media3 BAD_HTTP_STATUS). Retry the
  // foreground chunk with backoff and wake the page between
  // tries instead of failing the whole play on first miss.
  private static byte[] fetchChunkRetry(Session s, long chunkStart, int attempts) {
    for (int i = 1; i <= attempts; i++) {
      // sniff-fetch-fix1: do not keep retrying a superseded
      // session; its retries starve the current video.
      if (i > 1 && !s.id.equals(ACTIVE_ID)) break;
      byte[] chunk = fetchChunk(s, chunkStart);
      if (chunk != null) return chunk;
      if (i >= attempts) break;
      SpiderLog.log("tg-takeover-fix2 fetch retry start=" + chunkStart
              + " attempt=" + i + "/" + attempts
              + " status=" + s.lastStatus + " err=" + s.lastError
              + " blob=" + s.url.startsWith("blob:"));
      wakePage(s);
      try { Thread.sleep(Math.min(2500L, 800L * i)); }
      catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
    }
    return null;
  }

  // sniff-relay-keepalive-fix1: log 2026-12-13 06:17-06:19
  // fetch fail at the same chunk every ~45s with status=0
  // err= (empty): the foreground latch timed out and even
  // the page-side AbortController timer never fired, i.e.
  // the covered browser page's timers/SW supply had stalled
  // while the player activity was in front. wakePage only
  // ran at register and between retries, too late. Keep the
  // page alive for the whole playback: resumeTimers +
  // muted-play every 8s so the SW keeps serving ranges.
  // Viewer is NOT closed (closing cuts the stream).
  private static void startKeepalive(final Session s) {
    synchronized (s.cache) {
      if (s.keepaliveRunning) return;
      s.keepaliveRunning = true;
    }
    Thread t = new Thread(new Runnable() {
      @Override public void run() {
        SpiderLog.log("sniff-relay-keepalive-fix1 keepalive started");
        try {
          while (!s.stopped && s.id.equals(ACTIVE_ID)
                  && s.pageRef.get() != null
                  && System.currentTimeMillis() - s.at < SESSION_TTL_MS) {
            wakePage(s);
            Thread.sleep(8000L);
          }
        } catch (InterruptedException ignored) {
        } finally {
          synchronized (s.cache) { s.keepaliveRunning = false; }
        }
      }
    });
    t.setDaemon(true);
    t.start();
  }

  private static void wakePage(final Session s) {
    try {
      WebView page = s.pageRef.get();
      if (page == null) return;
      page.post(new Runnable() {
        @Override public void run() {
          try {
            WebView p = s.pageRef.get();
            if (p == null) return;
            p.resumeTimers();
            p.evaluateJavascript("(function(){try{var vs=document.querySelectorAll('video');"
                + "for(var i=0;i<vs.length;i++){var v=vs[i];"
                + "if(v.getBoundingClientRect&&v.getBoundingClientRect().width>=300){"
                + "v.muted=true;var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});}}"
                + "}catch(e){}})();", null);
          } catch (Throwable ignored) {}
        }
      });
    } catch (Throwable ignored) {}
  }

  private static byte[] fetchChunk(Session s, long chunkStart) {
    return fetchChunk(s, chunkStart, false);
  }

  /** Cache-first chunk fetch; serialized per session (single-flight). */
  private static byte[] fetchChunk(Session s, long chunkStart,
                                   boolean background) {
    synchronized (s.cache) {
      byte[] hit = s.cache.get(Long.valueOf(chunkStart));
      if (hit != null) {
        SpiderLog.log("tg-stream-fix2 cache hit start=" + chunkStart);
        return hit;
      }
    }
    // sniff-yunshui-fix1: was synchronized(s) -- every chunk
    // serialized, so warm/prefetch chunks blocked the extractor's
    // head/tail requests behind them. Single-flight per chunk
    // only; different chunks fetch in parallel through the bridge.
    synchronized (s.cache) {
      // sniff-fetch-fix2: owner may legitimately take the
      // 45s foreground latch; waiter must not give up at 25s.
      long waitUntil = System.currentTimeMillis() + 50000L;
      while (s.inFlight.contains(Long.valueOf(chunkStart))) {
        byte[] hit = s.cache.get(Long.valueOf(chunkStart));
        if (hit != null) return hit;
        if (System.currentTimeMillis() > waitUntil) return null;
        try { s.cache.wait(500L); }
        catch (InterruptedException e) {
          Thread.currentThread().interrupt(); return null;
        }
      }
      byte[] hit = s.cache.get(Long.valueOf(chunkStart));
      if (hit != null) return hit;
      if (background && !s.id.equals(ACTIVE_ID)) return null;
      s.inFlight.add(Long.valueOf(chunkStart));
    }
    boolean gated = false;
    try {
      try {
        // sniff-fetch-fix1: background read-ahead must never
        // queue ahead of the foreground start chunk.
        gated = FETCH_GATE.tryAcquire(background ? 2 : 25,
                TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return null;
      }
      if (!gated) return null;
      WebView page = s.pageRef.get();
      if (page == null) return null;
      long fetchEnd = chunkStart + CHUNK - 1;
      final int reqId = SEQ.getAndIncrement();
      final Pending pending = new Pending();
      PENDING.put(Integer.valueOf(reqId), pending);
      final String js = buildFetchJs(s.url, chunkStart, fetchEnd, reqId,
              background ? 20000 : 30000);
      final Session fs = s;
      page.post(new Runnable() {
        @Override public void run() {
          try {
            WebView p = fs.pageRef.get();
            if (p != null) p.evaluateJavascript(js, null);
          } catch (Throwable e) {
            onError(reqId, "eval " + e);
          }
        }
      });
      boolean done;
      try {
        // sniff-fetch-fix1: foreground chunk may wait on the
        // service worker downloading that part from TG; 18s
        // abort killed fetches that would have completed and
        // each retry restarted the download. Background keeps
        // a short leash so read-ahead cannot hog the worker.
        done = pending.latch.await(background ? 25 : 35,
                TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        done = false;
      }
      PENDING.remove(Integer.valueOf(reqId));
      if (!done || !pending.error.isEmpty() || pending.body == null
              || (pending.status != 200 && pending.status != 206)) {
        s.lastStatus = pending.status;
        s.lastError = pending.error;
        SpiderLog.log("tg-stream-fix2 fetch fail start=" + chunkStart
                + " status=" + pending.status + " err=" + pending.error
                + " sniff-relay-keepalive-fix1 bg=" + background);
        return null;
      }
      byte[] body = pending.body;
      long total = parseTotal(pending.contentRange);
      if (total > 0) s.total = total;
      if (!pending.mime.isEmpty()) s.mime = pending.mime;
      if (pending.status == 200 && chunkStart > 0) {
        // Range ignored (blob:): whole file came back, slice chunk.
        s.total = body.length;
        if (chunkStart >= body.length) return null;
        int to = (int) Math.min(body.length, chunkStart + CHUNK);
        byte[] slice = new byte[to - (int) chunkStart];
        System.arraycopy(body, (int) chunkStart, slice, 0, slice.length);
        body = slice;
      } else if (body.length > CHUNK) {
        byte[] slice = new byte[CHUNK];
        System.arraycopy(body, 0, slice, 0, CHUNK);
        body = slice;
      }
      synchronized (s.cache) {
        s.cache.put(Long.valueOf(chunkStart), body);
        while (s.cache.size() > CACHE_CHUNKS) {
          Long eldest = s.cache.keySet().iterator().next();
          s.cache.remove(eldest);
        }
      }
      return body;
    } finally {
      if (gated) FETCH_GATE.release();
      synchronized (s.cache) {
        s.inFlight.remove(Long.valueOf(chunkStart));
        s.cache.notifyAll();
      }
    }
  }

  private static long parseTotal(String contentRange) {
    if (contentRange == null) return -1;
    int slash = contentRange.lastIndexOf('/');
    if (slash < 0) return -1;
    try {
      return Long.parseLong(contentRange.substring(slash + 1).trim());
    } catch (Throwable e) {
      return -1;
    }
  }

  private static String headerIgnoreCase(Map<String, String> params, String name) {
    for (Map.Entry<String, String> e : params.entrySet()) {
      if (e.getKey() != null && name.equalsIgnoreCase(e.getKey())) return e.getValue();
    }
    return null;
  }

  private static Object[] fail(int status, String msg) {
    return new Object[]{Integer.valueOf(status), "text/plain; charset=utf-8",
            new ByteArrayInputStream(msg.getBytes(StandardCharsets.UTF_8))};
  }

  private static String buildFetchJs(String url, long start, long end,
                                     int reqId, int abortMs) {
    String quoted;
    try {
      quoted = JSONObject.quote(url);
    } catch (Throwable e) {
      quoted = "\"\"";
    }
    // sniff-direct-fix4: abort a stuck page fetch at 18s.
    // Before, the Java latch timed out at 25s but the fetch
    // kept running in the page, so every retry stacked another
    // zombie fetch on the service worker.
    return "(function(){var api=window.WebMonkeyMedia3;if(!api||!api.tgChunk)return;"
            + "var ctl=(typeof AbortController!=='undefined')?new AbortController():null;"
            + "var tm=ctl?setTimeout(function(){try{ctl.abort();}catch(_){}}," + abortMs + "):0;"
            + "var opt={method:'GET',credentials:'include',"
            + "headers:{Range:'bytes=" + start + "-" + end + "'}};"
            + "if(ctl)opt.signal=ctl.signal;"
            + "fetch(" + quoted + ",opt)"
            + ".then(function(res){var cr=res.headers.get('Content-Range')||'';"
            + "var ct=(res.headers.get('Content-Type')||'').split(';')[0];"
            + "return res.arrayBuffer().then(function(buf){clearTimeout(tm);"
            + "var bytes=new Uint8Array(buf);var bin='';var CH=32768;"
            + "for(var i=0;i<bytes.length;i+=CH){"
            + "bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+CH));}"
            + "api.tgChunk(" + reqId + ",res.status,cr,ct,btoa(bin));});})"
            + ".catch(function(e){clearTimeout(tm);try{api.tgError(" + reqId
            + ",String(e&&e.message||e));}catch(_){}});})();";
  }
}
