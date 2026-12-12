package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.settings.SettingsUtils;
import com.github.warren_bank.webmonkey.spider.SpiderLog;

import android.app.Activity;
import android.content.Intent;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * JS bridge: the injected page script calls play() when the user starts a video,
 * and the media is handed over to the native Media3 (ExoPlayer) activity.
 */
public final class Media3Bridge {

  private static final String TAG = "Media3Bridge";
  public static final String JS_NAME = "WebMonkeyMedia3";

  private final Activity activity;
  private final WebView webView;

  public Media3Bridge(Activity activity, WebView webView) {
    this.activity = activity;
    this.webView = webView;
  }

  @JavascriptInterface
  public boolean enabled() {
    try {
      return SettingsUtils.isMedia3Enabled(activity);
    } catch (Exception e) {
      return false;
    }
  }

  @JavascriptInterface
  public boolean autoHandoff() {
    try {
      return SettingsUtils.isMedia3AutoHandoff(activity);
    } catch (Exception e) {
      return false;
    }
  }

  // sniff-direct-fix1: live-read so toggling the menu switch takes
  // effect on the already-injected page without a reload.
  @JavascriptInterface
  public boolean directPlay() {
    try {
      return SettingsUtils.isSniffDirectPlay(activity);
    } catch (Exception e) {
      return false;
    }
  }

  /**
   * @return "ok" when the player activity was started, otherwise a short reason.
   */
  @JavascriptInterface
  public String play(String json) {
    if (!enabled()) return "off";

    final String url;
    final String page;
    final String ua;
    final String cookie;
    final String title;
    final String poster;
    final String desc;
    final String source;
    final long duration;
    final long position;

    try {
      JSONObject o = new JSONObject(json == null ? "{}" : json);

      url = o.optString("url", "");
      if (url.isEmpty()) return "no-url";
      boolean tg = o.optInt("tg", 0) == 1
              || TgStreamRelay.isTelegramPage(o.optString("page", ""));
      if (!tg && !(url.startsWith("http://") || url.startsWith("https://"))) return "scheme";

      page = o.optString("page", "");
      String uaValue = o.optString("ua", "");
      String jsCookie = o.optString("cookie", "");
      title = o.optString("title", "");
      poster = o.optString("poster", "");
      desc = o.optString("desc", "");
      source = o.optString("source", "");
      duration = o.optLong("dur", 0L);
      position = o.optLong("pos", 0L);

      if (uaValue.isEmpty() && webView != null) {
        try {
          uaValue = webView.getSettings().getUserAgentString();
        } catch (Exception ignored) {}
      }
      ua = uaValue;
      cookie = mergeCookie(url, jsCookie);
    } catch (Exception e) {
      Log.w(TAG, "bad payload: " + e.getMessage());
      return "bad-payload";
    }

    // sniff-episodes-fix4: page/album sibling videos ride the
    // payload; note them before the snapshot so direct play
    // already lists all of them as 分集.
    noteEpisodesFrom(json, url);
    // sniff-episodes-fix1: other videos sniffed on this page go
    // to the player as 分集, current one marked.
    final java.util.ArrayList<String[]> eps = Media3Sniffer.episodeSnapshot(
            webView, url, title, desc, source, duration, poster);
    final int epIndex = Media3Sniffer.episodeIndex(eps, url);

    // tg-stream-fix1: TG src is blob:/service-worker only the page
    // can read; relay Range fetches through the local proxy.
    if (TgStreamRelay.isTelegramPage(page)) {
      final String relayUrl = TgStreamRelay.register(webView, url);
      if (relayUrl == null) return "tg-relay-fail";
      activity.runOnUiThread(new Runnable() {
        @Override
        public void run() {
          boolean started = Media3Launcher.launch(activity, relayUrl, page, ua, cookie, title, poster, position, desc, source, duration, eps, epIndex);
          if (!started) {
            Toast.makeText(activity, "Media3 播放器启动失败", Toast.LENGTH_LONG).show();
          }
        }
      });
      return "ok";
    }

    // sniff-cdrm-js: register the page (and keep it alive) before
    // the player opens; CDRM descramble happens in this page.
    CdrmMseStream.prepareIfCdrm(webView, url);

    activity.runOnUiThread(new Runnable() {
      @Override
      public void run() {
        boolean started = Media3Launcher.launch(activity, url, page, ua, cookie, title, poster, position, desc, source, duration, eps, epIndex);
        if (!started) {
          Toast.makeText(activity, "Media3 播放器启动失败", Toast.LENGTH_LONG).show();
        }
      }
    });

    return "ok";
  }

  private static long lastNotifyTs;
  private static String lastNotifyKey;
  private static long lastNotifyKeyTs;
  private static int lastNotifyDescLen;
  private static long lastNotifyDur;

  // sniff-newclick-fix2: JS sniff diagnostics into spider-debug
  @JavascriptInterface
  public void sniffDiag(String msg) {
    try {
      String m = msg == null ? "" : msg;
      if (m.length() > 160) m = m.substring(0, 160);
      SpiderLog.log("sniff-newclick-fix2 diag " + m);
    } catch (Throwable ignored) {}
  }

  /** sniff-main-fix1: hint only, never auto-launch media3. */
  @JavascriptInterface
  public String notify(String json) {
    try {
      JSONObject o = new JSONObject(json == null ? "{}" : json);
      String url = o.optString("url", "");
      if (url.isEmpty()) return "no-url";
      long dur = o.optLong("dur", 0L);
      // sniff-main-fix2: drop short previews, dedupe repeats
      if (dur > 0L && dur < 15000L) {
        // tg-early-fix1: was early-notified with dur unknown
        Media3Sniffer.removeCandidate(webView, url);
        return "short";
      }
      // sniff-episodes-fix4: sibling page videos into 分集,
      // even when this notify itself is an update/dup.
      noteEpisodesFrom(json, url);
      long nowMs = System.currentTimeMillis();
      // tg-early-fix1: early hint (dur/desc not ready) then an
      // update with real duration/description must refresh meta,
      // not be dropped as dup; only toast/log the first one.
      int descLen = o.optString("desc", "").length();
      boolean update = url.equals(lastNotifyKey)
              && (nowMs - lastNotifyKeyTs) < 120000L
              && ((lastNotifyDur == 0L && dur > 0L)
                  || descLen > lastNotifyDescLen + 20);
      if (url.equals(lastNotifyKey) && !update
              && (nowMs - lastNotifyKeyTs) < 120000L) return "dup";
      lastNotifyKey = url;
      lastNotifyKeyTs = nowMs;
      lastNotifyDescLen = descLen;
      lastNotifyDur = dur;
      if (update) {
        Media3Sniffer.noteCandidate(webView, url, o.optString("title", ""),
                o.optString("desc", ""), o.optString("source", ""), dur, o.optString("poster", ""));
        SpiderLog.log("sniff-rollback-fix1 notify update durMs=" + dur
                + " descLen=" + descLen);
        return "ok";
      }
      Media3Sniffer.noteCandidate(webView, url, o.optString("title", ""),
              o.optString("desc", ""), o.optString("source", ""), dur, o.optString("poster", ""));
      long now = System.currentTimeMillis();
      if (now - lastNotifyTs > 8000L) {
        lastNotifyTs = now;
        activity.runOnUiThread(new Runnable() {
          @Override public void run() {
            Toast.makeText(activity, "已嗅到主视频，点菜单嗅探列表播放", Toast.LENGTH_SHORT).show();
          }
        });
      }
      SpiderLog.log((o.optInt("early", 0) == 1
              ? "sniff-rollback-fix1 notify early score=" : "sniff-rollback-fix1 notify score=")
              + o.optInt("score", 0) + " durMs=" + dur);
      return "ok";
    } catch (Exception e) { return "bad-payload"; }
  }

  /** sniff-cdrm-js: descrambled fMP4 chunk from the page MSE hook. */
  @JavascriptInterface
  public void mseChunk(String mime, int seq, String base64) {
    CdrmMseStream.onChunk(mime, seq, base64);
  }

  /** tg-stream-fix1: Range chunk fetched in TG page context. */
  @JavascriptInterface
  public void tgChunk(int reqId, int status, String contentRange, String mime, String base64) {
    TgStreamRelay.onChunk(reqId, status, contentRange, mime, base64);
  }

  @JavascriptInterface
  public void tgError(int reqId, String error) {
    TgStreamRelay.onError(reqId, error);
  }

  /** sniff-cdrm-js-fix2: hook diagnostics (host/mime/counts only). */
  @JavascriptInterface
  public void mseDiag(String msg) {
    CdrmMseStream.onDiag(msg);
  }

  // sniff-episodes-fix4: eps rows from JS page registry.
  private void noteEpisodesFrom(String json, String currentUrl) {
    try {
      JSONObject o = new JSONObject(json == null ? "{}" : json);
      JSONArray eps = o.optJSONArray("eps");
      if (eps == null || eps.length() < 2) return;
      java.util.ArrayList<String[]> rows = new java.util.ArrayList<String[]>();
      for (int i = 0; i < eps.length() && rows.size() < 20; i++) {
        JSONObject e = eps.optJSONObject(i);
        if (e == null) continue;
        String u = e.optString("url", "");
        if (u.isEmpty()) continue;
        rows.add(new String[]{u, e.optString("title", ""),
                e.optString("desc", ""), e.optString("source", ""),
                String.valueOf(e.optLong("dur", 0L)),
                e.optString("poster", "")});
      }
      if (rows.size() > 1) {
        Media3Sniffer.noteEpisodes(webView, currentUrl, rows);
      }
    } catch (Exception ignored) {}
  }

  private String mergeCookie(String url, String jsCookie) {
    String cookie = jsCookie == null ? "" : jsCookie;

    try {
      String nativeCookie = CookieManager.getInstance().getCookie(url);
      if (nativeCookie != null && !nativeCookie.isEmpty()) {
        if (cookie.isEmpty()) {
          cookie = nativeCookie;
        } else {
          cookie = cookie + "; " + nativeCookie;
        }
      }
    } catch (Exception ignored) {}

    return cookie;
  }
}
