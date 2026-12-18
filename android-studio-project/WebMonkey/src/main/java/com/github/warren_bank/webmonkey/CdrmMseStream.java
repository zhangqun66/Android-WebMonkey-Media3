package com.github.warren_bank.webmonkey;

import android.util.Base64;
import android.webkit.ValueCallback;
import android.webkit.WebView;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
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
    final ArrayDeque<byte[]> recent = new ArrayDeque<byte[]>(); // fix4 replay ring
    long bytes = 0L;
    int chunks = 0;
    int lastSeq = 0;
    long firstTfdt = -1L; // sniff-cdrm-tfdt-norm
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
    // sniff-cdrm-mse-fix6: re-enabled. udrm playlist exists but
    // its segments are scrambled too (green mosaic in Media3,
    // audio-only in mpv), so intercept the page MSE stream.
    if (webView != null) pageRef = new WeakReference<WebView>(webView);
    if (!isCdrmUrl(mediaUrl)) return;
    resetTracks();
    active = true;
    droppedLogged = false;
    SpiderLog.log("sniff-cdrm-js prepare page kept alive");
  }

  private static void resetTracks() {
    synchronized (VIDEO) { VIDEO.init = null; VIDEO.queue.clear(); VIDEO.recent.clear(); VIDEO.bytes = 0L; VIDEO.chunks = 0; VIDEO.lastSeq = 0; VIDEO.firstTfdt = -1L; }
    synchronized (AUDIO) { AUDIO.init = null; AUDIO.queue.clear(); AUDIO.recent.clear(); AUDIO.bytes = 0L; AUDIO.chunks = 0; AUDIO.lastSeq = 0; AUDIO.firstTfdt = -1L; }
  }

  /**
   * Ask the page to flush init + recent chunks and forward live.
   * @return false when no page WebView is registered any more.
   */
  public static boolean startForwarding() {
    // sniff-cdrm-mse-fix6: forwarding re-enabled, see above.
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
    try { Media3Injector.injectCdrm(page); } catch (Throwable ignored) {}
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
    byte[] data;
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
    if (!isInit) {
      // sniff-cdrm-tfdt-norm: live tfdt is ~6.7h in (video
      // 2159759242/90000, audio 1151868955/48000, same instant).
      // mpv plays the audio but schedules video frames at that
      // offset, so no picture. Rebase each track to its first
      // chunk; both tracks start at the same live instant.
      for (int i = 4; i + 16 < data.length; i++) {
        if (data[i] == 't' && data[i+1] == 'f' && data[i+2] == 'd' && data[i+3] == 't') {
          int ver = data[i+4] & 0xff;
          int off = i + 8;
          int len = ver == 1 ? 8 : 4;
          long v = 0;
          for (int k = 0; k < len && off + k < data.length; k++)
            v = (v << 8) | (data[off+k] & 0xffL);
          synchronized (track) {
            if (track.firstTfdt < 0) track.firstTfdt = v;
          }
          long nv = v - track.firstTfdt;
          if (nv < 0) nv = 0;
          data = data.clone();
          for (int k = len - 1; k >= 0; k--) {
            data[off+k] = (byte) (nv & 0xff);
            nv >>= 8;
          }
          break;
        }
      }
    }
    synchronized (track) {
      // sniff-cdrm-js-fix2: start retries re-flush init+recent;
      // drop seq already queued so mpv never sees duplicates.
      if (seq > 0 && seq <= track.lastSeq && track.chunks > 0) return;
      if (seq > track.lastSeq) track.lastSeq = seq;
      if (isInit) {
        boolean firstInit = track.init == null;
        track.init = data;
        SpiderLog.log("sniff-cdrm-js-fix4 init track=" + (audio ? "audio" : "video")
            + " bytes=" + data.length + " first=" + firstInit);
        // fix4: page player recreates MSE every ~16s and re-appends
        // init. Clearing the queue + re-sending init mid-fMP4 broke
        // mpv (gap + re-init = mosaic). Only the first init enters
        // the stream; later inits only refresh the replay copy.
        if (!firstInit) return;
      } else {
        track.recent.addLast(data);
        while (track.recent.size() > 8) track.recent.pollFirst();
      }
      // Cap the backlog: a stalled player must not grow memory.
      while (track.queue.size() > 48) track.queue.poll();
      track.queue.offer(data);
      track.bytes += data.length;
      track.chunks++;
      if (!isInit && track.chunks <= 3) {
        // sniff-cdrm-tfdt: dump moof tfdt base decode time; live
        // fMP4 may carry epoch timestamps that mpv schedules far
        // in the future (sound but no picture).
        for (int i = 4; i + 16 < data.length; i++) {
          if (data[i] == 't' && data[i+1] == 'f' && data[i+2] == 'd' && data[i+3] == 't') {
            int ver = data[i+4] & 0xff;
            long v = 0;
            int off = i + 8;
            int len = ver == 1 ? 8 : 4;
            for (int k = 0; k < len && off + k < data.length; k++)
              v = (v << 8) | (data[off+k] & 0xffL);
            SpiderLog.log("sniff-cdrm-tfdt track=" + (audio ? "audio" : "video")
                + " seq=" + seq + " ver=" + ver + " tfdt=" + v);
            break;
          }
        }
      }
      if (!isInit && !audio && track.chunks <= 2) {
        // sniff-cdrm-nal: dump first NAL types in mdat; clean
        // h264 starts 1/5 (slice/IDR), scrambled data will not.
        for (int i = 4; i + 8 < data.length; i++) {
          if (data[i] == 'm' && data[i+1] == 'd' && data[i+2] == 'a' && data[i+3] == 't') {
            StringBuilder sb = new StringBuilder();
            int pos = i + 4;
            for (int n = 0; n < 6 && pos + 5 < data.length; n++) {
              long len = ((data[pos] & 0xffL) << 24) | ((data[pos+1] & 0xffL) << 16)
                  | ((data[pos+2] & 0xffL) << 8) | (data[pos+3] & 0xffL);
              sb.append(" nal=").append(data[pos+4] & 0x1f).append("/").append(len);
              if (len <= 0 || len > data.length) break;
              pos += 4 + (int) len;
            }
            SpiderLog.log("sniff-cdrm-nal seq=" + seq + sb.toString());
            break;
          }
        }
      }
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
      private List<byte[]> replay = null;
      private int replayIdx = 0;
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
                if (track.queue.peek() == track.init) track.queue.poll();
                // fix4: replay recent media after init on (re)connect
                // so mpv/audio-add never start at a bare init followed
                // by far-future tfdt. Queued copies are skipped by
                // identity below.
                replay = new ArrayList<byte[]>(track.recent);
                replayIdx = 0;
                SpiderLog.log("sniff-cdrm-js-fix4 proxy replay track=" + name
                    + " chunks=" + replay.size());
                continue;
              }
            }
          }
          if (replay != null && replayIdx < replay.size()) {
            current = replay.get(replayIdx++);
            pos = 0;
            continue;
          }
          try {
            current = track.queue.poll(5L, TimeUnit.SECONDS);
            // skip queued copies already replayed
            while (current != null && replay != null && replay.contains(current)) {
              current = track.queue.poll(5L, TimeUnit.SECONDS);
            }
          } catch (InterruptedException e) {
            throw new IOException("interrupted");
          }
          pos = 0;
          if (current != null && current.length == 0) return false; // stop()
          if (current == null) {
            if (!active) return false;
            if (System.currentTimeMillis() > deadline) { // fix4: page stopped feeding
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
