package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import android.util.Base64;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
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

  private static final int CHUNK = 2 * 1024 * 1024;
  private static final int CACHE_CHUNKS = 32; // 64MB LRU per session
  private static final java.util.concurrent.ExecutorService PREFETCH =
          java.util.concurrent.Executors.newSingleThreadExecutor();
  private static final long SESSION_TTL_MS = 30L * 60L * 1000L;

  private static final class Session {
    WeakReference<WebView> pageRef;
    String url;
    long at;
    long total = -1;
    String mime = "";
    // tg-stream-fix2: chunk cache. The MP4 extractor re-requests the
    // head and the tail (moov at end of a 1.7GB file) several times
    // before first frame; without cache every repeat re-fetched 1MB
    // through the page bridge and playback never started.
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
    Session s = new Session();
    s.pageRef = new WeakReference<WebView>(page);
    s.url = url;
    s.at = System.currentTimeMillis();
    String id = Integer.toHexString((url + System.nanoTime()).hashCode());
    if (SESSIONS.size() > 8) SESSIONS.clear();
    SESSIONS.put(id, s);
    SpiderLog.log("tg-stream-fix1 registered id=" + id
            + " blob=" + url.startsWith("blob:"));
    return "http://127.0.0.1:" + port + "/proxy?do=tgstream&id=" + id + "&type=mp4";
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
    String range = headerIgnoreCase(params, "range");
    if (range != null) {
      try {
        String r = range.trim().toLowerCase(java.util.Locale.US);
        if (r.startsWith("bytes=")) {
          String spec = r.substring(6);
          int dash = spec.indexOf('-');
          if (dash > 0) start = Long.parseLong(spec.substring(0, dash).trim());
          if (dash >= 0 && dash + 1 < spec.length()) {
            end = Long.parseLong(spec.substring(dash + 1).trim());
          }
        }
      } catch (Throwable ignored) {}
    }
    long chunkStart = (start / CHUNK) * CHUNK;
    byte[] chunk = fetchChunk(s, chunkStart);
    if (chunk == null) return fail(503, "tg fetch fail");
    int off = (int) (start - chunkStart);
    if (off >= chunk.length) return fail(416, "range not satisfiable");
    int len = chunk.length - off;
    if (end >= start && end - start + 1 < len) len = (int) (end - start + 1);
    byte[] body = new byte[len];
    System.arraycopy(chunk, off, body, 0, len);
    long respEnd = start + body.length - 1;
    Map<String, String> extra = new LinkedHashMap<String, String>();
    extra.put("Accept-Ranges", "bytes");
    if (s.total > 0) {
      extra.put("Content-Range", "bytes " + start + "-" + respEnd + "/" + s.total);
    }
    String mime = s.mime.isEmpty() ? "video/mp4" : s.mime;
    SpiderLog.log("tg-stream-fix2 serve start=" + start + " bytes=" + body.length
            + " total=" + s.total + " cached=" + s.cache.size());
    // Sequential prefetch: playback reads forward from the head;
    // warm the next chunks so the bridge latency hides behind play.
    if (s.total <= 0 || chunkStart < s.total / 2) prefetch(s, chunkStart);
    int status = extra.containsKey("Content-Range") ? 206 : 200;
    return new Object[]{Integer.valueOf(status), mime, body, extra};
  }

  private static void prefetch(final Session s, final long chunkStart) {
    PREFETCH.execute(new Runnable() {
      @Override public void run() {
        for (int i = 1; i <= 3; i++) {
          long next = chunkStart + (long) i * CHUNK;
          if (s.total > 0 && next >= s.total) return;
          synchronized (s.cache) {
            if (s.cache.containsKey(Long.valueOf(next))) continue;
          }
          if (fetchChunk(s, next) == null) return;
        }
      }
    });
  }

  /** Cache-first chunk fetch; serialized per session (single-flight). */
  private static byte[] fetchChunk(Session s, long chunkStart) {
    synchronized (s.cache) {
      byte[] hit = s.cache.get(Long.valueOf(chunkStart));
      if (hit != null) {
        SpiderLog.log("tg-stream-fix2 cache hit start=" + chunkStart);
        return hit;
      }
    }
    synchronized (s) {
      synchronized (s.cache) {
        byte[] hit = s.cache.get(Long.valueOf(chunkStart));
        if (hit != null) return hit;
      }
      WebView page = s.pageRef.get();
      if (page == null) return null;
      long fetchEnd = chunkStart + CHUNK - 1;
      final int reqId = SEQ.getAndIncrement();
      final Pending pending = new Pending();
      PENDING.put(Integer.valueOf(reqId), pending);
      final String js = buildFetchJs(s.url, chunkStart, fetchEnd, reqId);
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
        done = pending.latch.await(25, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        done = false;
      }
      PENDING.remove(Integer.valueOf(reqId));
      if (!done || !pending.error.isEmpty() || pending.body == null
              || (pending.status != 200 && pending.status != 206)) {
        SpiderLog.log("tg-stream-fix2 fetch fail start=" + chunkStart
                + " status=" + pending.status + " err=" + pending.error);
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

  private static String buildFetchJs(String url, long start, long end, int reqId) {
    String quoted;
    try {
      quoted = JSONObject.quote(url);
    } catch (Throwable e) {
      quoted = "\"\"";
    }
    return "(function(){var api=window.WebMonkeyMedia3;if(!api||!api.tgChunk)return;"
            + "fetch(" + quoted + ",{method:'GET',credentials:'include',"
            + "headers:{Range:'bytes=" + start + "-" + end + "'}})"
            + ".then(function(res){var cr=res.headers.get('Content-Range')||'';"
            + "var ct=(res.headers.get('Content-Type')||'').split(';')[0];"
            + "return res.arrayBuffer().then(function(buf){"
            + "var bytes=new Uint8Array(buf);var bin='';var CH=32768;"
            + "for(var i=0;i<bytes.length;i+=CH){"
            + "bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+CH));}"
            + "api.tgChunk(" + reqId + ",res.status,cr,ct,btoa(bin));});})"
            + ".catch(function(e){try{api.tgError(" + reqId
            + ",String(e&&e.message||e));}catch(_){}});})();";
  }
}
