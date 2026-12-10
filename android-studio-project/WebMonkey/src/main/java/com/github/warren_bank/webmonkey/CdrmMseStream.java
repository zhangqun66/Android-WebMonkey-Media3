package com.github.warren_bank.webmonkey;

import android.util.Base64;
import android.webkit.ValueCallback;
import android.webkit.WebView;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * sniff-cdrm-js: CCTV CDRM descramble reuse.
 *
 * The official web player descrambles the scrambled TS in page
 * JS/WASM and transmuxes it to fMP4 for MSE. The injected script
 * (media3_inject.js, cctv/cntv hosts only) hooks
 * SourceBuffer.appendBuffer, keeps the init segment plus the last
 * few media chunks per track, and on start() forwards init +
 * recent + every new chunk here through Media3Bridge.mseChunk
 * (base64). This class queues the descrambled fMP4 per track and
 * serves it as a blocking InputStream through the local proxy
 * (/proxy?do=cdrm&track=video|audio, chunked), so mpv plays the
 * video track and audio-adds the audio track.
 *
 * The page must stay alive and playing (muted) while mpv plays:
 * prepareIfCdrm() flips active before the player activity opens,
 * and BrowserActivity_Base / WebViewGmImpl skip stopLoading +
 * pauseTimers while active. stop() runs when the mpv page is
 * destroyed and unmutes the page.
 */
public final class CdrmMseStream {

  private CdrmMseStream() {}

  private static volatile boolean active = false;
  private static WeakReference<WebView> pageRef = null;

  private static final class Track {
    byte[] init = null;
    final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<byte[]>();
    long bytes = 0L;
    int chunks = 0;
    int lastSeq = 0;
  }

  private static final Track VIDEO = new Track();
  private static final Track AUDIO = new Track();

  public static boolean isCdrmUrl(String url) {
    if (url == null) return false;
    String lower = url.toLowerCase(Locale.US);
    int cut = lower.indexOf('?');
    String path = cut < 0 ? lower : lower.substring(0, cut);
    return path.contains("cdrmld") || path.contains("/cdrm");
  }

  public static boolean isActive() {
    return active;
  }

  /** Called on every sniffed-play entry that knows the page WebView. */
  public static void prepareIfCdrm(WebView webView, String mediaUrl) {
    if (webView != null) pageRef = new WeakReference<WebView>(webView);
    if (!isCdrmUrl(mediaUrl)) return;
    resetTracks();
    active = true;
    droppedLogged = false;
    SpiderLog.log("sniff-cdrm-js prepare page kept alive");
  }

  private static void resetTracks() {
    synchronized (VIDEO) { VIDEO.init = null; VIDEO.queue.clear(); VIDEO.bytes = 0L; VIDEO.chunks = 0; VIDEO.lastSeq = 0; }
    synchronized (AUDIO) { AUDIO.init = null; AUDIO.queue.clear(); AUDIO.bytes = 0L; AUDIO.chunks = 0; AUDIO.lastSeq = 0; }
  }

  /**
   * Ask the page to flush init + recent chunks and forward live.
   * @return false when no page WebView is registered any more.
   */
  public static boolean startForwarding() {
    WebView page = pageRef == null ? null : pageRef.get();
    if (page == null) {
      SpiderLog.log("sniff-cdrm-js start fail no page");
      return false;
    }
    active = true;
    // sniff-cdrm-js-fix2: re-inject first (hook may have missed
    // this document), then start with the return value logged --
    // sent=0 / no-hook was invisible before. Retry twice while
    // no chunk has arrived (page player may start late, or the
    // player iframe only gets the postMessage broadcast once
    // its document exists). Re-flushes are deduped by seq.
    try { Media3Injector.inject(page); } catch (Throwable ignored) {}
    evalStart(page, 300L);
    evalStart(page, 2000L);
    evalStart(page, 5000L);
    SpiderLog.log("sniff-cdrm-js start forwarding");
    return true;
  }

  private static void evalStart(final WebView page, long delayMs) {
    page.postDelayed(new Runnable() {
      @Override public void run() {
        if (!active) return;
        synchronized (VIDEO) { if (VIDEO.chunks > 0) return; }
        try {
          page.evaluateJavascript(
              "window.__wmCdrm?window.__wmCdrm.start():'no-hook host='+location.hostname",
              new ValueCallback<String>() {
                @Override public void onReceiveValue(String value) {
                  SpiderLog.log("sniff-cdrm-js start result=" + value);
                }
              });
        } catch (Throwable e) {
          SpiderLog.log("sniff-cdrm-js start eval fail " + e);
        }
      }
    }, delayMs);
  }

  /** sniff-cdrm-js-fix2: page hook diagnostics to spider-debug. */
  public static void onDiag(String msg) {
    if (msg == null) return;
    String clean = msg.length() > 240 ? msg.substring(0, 240) : msg;
    SpiderLog.log("sniff-cdrm-js diag " + clean);
  }

  public static void stop() {
    if (!active) return;
    active = false;
    WebView page = pageRef == null ? null : pageRef.get();
    if (page != null) {
      page.post(new Runnable() {
        @Override public void run() {
          try {
            WebView p = pageRef == null ? null : pageRef.get();
            if (p != null) {
              p.evaluateJavascript(
                  "window.__wmCdrm?window.__wmCdrm.stop():'no-hook'", null);
            }
          } catch (Throwable ignored) {}
        }
      });
    }
    // Wake any proxy readers so their connections close.
    VIDEO.queue.offer(new byte[0]);
    AUDIO.queue.offer(new byte[0]);
    SpiderLog.log("sniff-cdrm-js stop");
  }

  /** Bridge entry: one descrambled fMP4 chunk from the page. */
  private static volatile boolean droppedLogged = false;

  public static void onChunk(String mime, int seq, String base64) {
    if (!active || base64 == null || base64.length() == 0) {
      if (!droppedLogged) {
        droppedLogged = true;
        SpiderLog.log("sniff-cdrm-js chunk dropped active=" + active
            + " seq=" + seq);
      }
      return;
    }
    final byte[] data;
    try {
      data = Base64.decode(base64, Base64.DEFAULT);
    } catch (Throwable e) {
      SpiderLog.log("sniff-cdrm-js chunk decode fail " + e);
      return;
    }
    if (data.length == 0) return;
    boolean audio = mime != null && mime.toLowerCase(Locale.US).contains("audio");
    Track track = audio ? AUDIO : VIDEO;
    boolean isInit = data.length > 8
        && data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p';
    synchronized (track) {
      // sniff-cdrm-js-fix2: start retries re-flush init+recent;
      // drop seq already queued so mpv never sees duplicates.
      if (seq > 0 && seq <= track.lastSeq && track.chunks > 0) return;
      if (seq > track.lastSeq) track.lastSeq = seq;
      if (isInit) {
        track.init = data;
        track.queue.clear();
        SpiderLog.log("sniff-cdrm-js init track=" + (audio ? "audio" : "video")
            + " bytes=" + data.length + " mime=" + mime);
      }
      // Cap the backlog: a stalled player must not grow memory.
      while (track.queue.size() > 48) track.queue.poll();
      track.queue.offer(data);
      track.bytes += data.length;
      track.chunks++;
      if (track.chunks <= 5 || track.chunks % 10 == 0) {
        SpiderLog.log("sniff-cdrm-js chunk track=" + (audio ? "audio" : "video")
            + " seq=" + seq + " bytes=" + data.length
            + " total=" + track.bytes + " queued=" + track.queue.size());
      }
    }
  }

  /** Blocking fMP4 stream for the local proxy (chunked by caller). */
  public static InputStream openStream(String trackName) {
    final Track track = "audio".equals(trackName) ? AUDIO : VIDEO;
    final String name = track == AUDIO ? "audio" : "video";
    SpiderLog.log("sniff-cdrm-js proxy open track=" + name);
    return new InputStream() {
      private byte[] current = null;
      private int pos = 0;
      private boolean servedInit = false;
      private boolean closed = false;
      private long deadline = System.currentTimeMillis() + 30000L;

      private boolean fill() throws IOException {
        while (!closed && (current == null || pos >= current.length)) {
          if (!servedInit) {
            servedInit = true;
            synchronized (track) {
              if (track.init != null) {
                current = track.init;
                pos = 0;
                // The same init is also head of the queue on first
                // connect; drop that copy so it is not sent twice.
                if (track.queue.peek() == track.init) track.queue.poll();
                continue;
              }
            }
          }
          try {
            current = track.queue.poll(5L, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            throw new IOException("interrupted");
          }
          pos = 0;
          if (current != null && current.length == 0) return false; // stop()
          if (current == null) {
            if (!active) return false;
            if (System.currentTimeMillis() > deadline
                && track.chunks == 0) {
              SpiderLog.log("sniff-cdrm-js proxy timeout track=" + name);
              return false;
            }
          } else {
            deadline = System.currentTimeMillis() + 30000L;
          }
        }
        return !closed && current != null && pos < current.length;
      }

      @Override public int read() throws IOException {
        if (!fill()) return -1;
        return current[pos++] & 0xff;
      }

      @Override public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        if (!fill()) return -1;
        int n = Math.min(len, current.length - pos);
        System.arraycopy(current, pos, b, off, n);
        pos += n;
        return n;
      }

      @Override public void close() {
        closed = true;
      }
    };
  }
}
