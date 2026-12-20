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
    final String epsJson;
    final int curOrd;
    final String curMid;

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
      epsJson = o.optJSONArray("eps") == null ? ""
              : o.optJSONArray("eps").toString();
      curOrd = o.optInt("curOrd", -1);
      curMid = o.optString("curMid", "");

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

    // sniff-album-fix1: album sibling rows only append to the
    // sniff list (no candidate change), then snapshot as before.
    noteEps(epsJson);
    Media3Sniffer.noteEpisodeOrd(webView, url, curOrd);
    // sniff-eps-display-fix1: snapshot the sniff list as-is for
    // the player 分集 row display; notify/sniff logic untouched.
    final java.util.ArrayList<String[]> epsAll = Media3Sniffer.episodeSnapshot(
            webView, url, title, desc, source, duration, poster);
    // sniff-album-fix6: album siblings with no stream address yet
    // arrive as placeholder rows (url empty, tile mid set). Merge
    // them by grid index so 分集 shows the whole album; tapping
    // one clicks that tile in the page to load its address.
    mergePlaceholders(epsAll, epsJson);
    // sniff-eps-current-fix1: 分集只留当前 meta（当前行 +
    // payload 点名的兄弟/占位行），旧嗅探行不进分集显示。
    // 只过滤显示，嗅探/直达/relay 不动；点占位集仍模拟
    // 点击页面格子，再走原有嗅探播放。
    java.util.HashSet<String> siblingUrls =
        new java.util.HashSet<String>();
    java.util.HashSet<Integer> placeholderOrds =
        new java.util.HashSet<Integer>();
    try {
      if (epsJson != null && !epsJson.isEmpty()) {
        JSONArray arr = new JSONArray(epsJson);
        for (int i = 0; i < arr.length() && i < 11; i++) {
          JSONObject e = arr.optJSONObject(i);
          if (e == null) continue;
          String u = e.optString("url", "");
          if (!u.isEmpty()) siblingUrls.add(u);
          else if (e.optInt("ord", -1) >= 0)
            placeholderOrds.add(Integer.valueOf(e.optInt("ord", -1)));
        }
      }
    } catch (Exception ignored) {}
    // sniff-eps-flow-fix1: episodes are built ONLY from this
    // payload's meta tiles + the current row at curOrd, sorted
    // by grid slot. The old snapshot+filter path shrank 4->3->2
    // across taps (stale ord collisions, dropped rows) and
    // accumulated placeholders. One meta = one set, every tap.
    // Fallback to the old filter only when curOrd is unknown.
    java.util.ArrayList<String[]> epsBuilt = null;
    int epIndexBuilt = -1;
    if (curOrd >= 0 && epsJson != null && !epsJson.isEmpty()) {
      try {
        java.util.TreeMap<Integer, String[]> bySlot =
            new java.util.TreeMap<Integer, String[]>();
        JSONArray arr = new JSONArray(epsJson);
        for (int i = 0; i < arr.length() && i < 11; i++) {
          JSONObject e = arr.optJSONObject(i);
          if (e == null) continue;
          int ord = e.optInt("ord", -1);
          if (ord < 0 || ord == curOrd) continue;
          bySlot.put(Integer.valueOf(ord), new String[]{
              e.optString("url", ""), e.optString("title", ""),
              e.optString("desc", ""), e.optString("source", ""),
              String.valueOf(e.optLong("dur", 0L)),
              e.optString("poster", ""), String.valueOf(ord),
              e.optString("mid", "")});
        }
        if (!bySlot.isEmpty()) {
          bySlot.put(Integer.valueOf(curOrd), new String[]{url,
              title, desc, source, String.valueOf(duration),
              poster, String.valueOf(curOrd), curMid});
          epsBuilt = new java.util.ArrayList<String[]>(bySlot.values());
          epIndexBuilt = new java.util.ArrayList<Integer>(
              bySlot.keySet()).indexOf(Integer.valueOf(curOrd));
          SpiderLog.log("sniff-eps-flow-fix1 eps meta-only eps="
                  + epsBuilt.size() + " index=" + epIndexBuilt
                  + " curOrd=" + curOrd);
        }
      } catch (Exception ignored) { epsBuilt = null; }
    }
    final java.util.ArrayList<String[]> eps = epsBuilt != null
        ? epsBuilt
        : Media3Sniffer.filterCurrentMeta(epsAll, url, siblingUrls,
            placeholderOrds, true);
    final int epIndex = epsBuilt != null ? epIndexBuilt
        : Media3Sniffer.episodeIndex(eps, url);
    // sniff-intro-eps-fix3: direct payload may carry empty desc
    // while sniff meta/eps row already has the caption; never
    // launch the player with 暂无简介 when meta knows it.
    String playTitle = title;
    String playDesc = desc;
    if (epIndex >= 0 && epIndex < eps.size()) {
      String[] row = eps.get(epIndex);
      if ((playDesc == null || playDesc.isEmpty())
          && row.length > 2 && row[2] != null) playDesc = row[2];
      if ((playTitle == null || playTitle.isEmpty())
          && row.length > 1 && row[1] != null) playTitle = row[1];
    }
    // sniff-meta-intro-fix1: one meta = one intro. eps here is
    // only the current meta's set; use a row desc when the
    // payload/current row lost it on an episode switch, and
    // stamp it on every row so first play and every switch
    // show the same intro.
    // sniff-intro-identity-fix1: longest-wins let another
    // meta's longer intro override this video's own intro
    // (title 设计师, intro 寻找1999的月老). Row desc only
    // fills an empty playDesc, never replaces a present one.
    if (eps.size() > 1
        && (playDesc == null || playDesc.isEmpty())) {
      for (String[] row : eps) {
        if (row.length > 2 && row[2] != null
            && (playDesc == null
                || row[2].length() > playDesc.length()))
          playDesc = row[2];
      }
      if (playDesc != null && !playDesc.isEmpty()) {
        for (int i = 0; i < eps.size(); i++) {
          String[] row = eps.get(i);
          if (row.length > 2
              && (row[2] == null || row[2].isEmpty())) {
            String[] grown = java.util.Arrays.copyOf(row, row.length);
            grown[2] = playDesc;
            eps.set(i, grown);
          }
        }
      }
    }
    final String launchTitle = playTitle;
    final String launchDesc = playDesc;
    SpiderLog.log("sniff-meta-intro-fix1 play descLen="
            + (launchDesc == null ? 0 : launchDesc.length())
            + " eps=" + eps.size() + " index=" + epIndex);

    // tg-stream-fix1: TG src is blob:/service-worker only the page
    // can read; relay Range fetches through the local proxy.
    if (TgStreamRelay.isTelegramPage(page)) {
      final String relayUrl = TgStreamRelay.register(webView, url);
      if (relayUrl == null) return "tg-relay-fail";
      activity.runOnUiThread(new Runnable() {
        @Override
        public void run() {
          boolean started = Media3Launcher.launch(activity, relayUrl, page, ua, cookie, launchTitle, poster, position, launchDesc, source, duration, eps, epIndex);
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
        boolean started = Media3Launcher.launch(activity, url, page, ua, cookie, launchTitle, poster, position, launchDesc, source, duration, eps, epIndex);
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
      noteEps(o.optJSONArray("eps") == null ? ""
              : o.optJSONArray("eps").toString());
      Media3Sniffer.noteEpisodeOrd(webView, url, o.optInt("curOrd", -1));
      if (update) {
        Media3Sniffer.noteCandidate(webView, url, o.optString("title", ""),
                o.optString("desc", ""), o.optString("source", ""), dur, o.optString("poster", ""));
        SpiderLog.log("sniff-rollback-fix1 notify update durMs=" + dur
                + " descLen=" + descLen);
        return "ok";
      }
      Media3Sniffer.noteCandidate(webView, url, o.optString("title", ""),
              o.optString("desc", ""), o.optString("source", ""), dur, o.optString("poster", ""));
      // auto-takeover-fix1: 接管自动播放开着就直接进播放器，
      // 不用再点嗅探列表；短预览上面已挡掉
      if (autoHandoff() && enabled()) {
        SpiderLog.log("auto-takeover-fix1 launch durMs=" + dur);
        return play(json);
      }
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

  // sniff-album-fix6: insert placeholder album rows (no address
  // yet) into the snapshot in grid order. Display rows only:
  // sniff list/candidate/notify logic untouched.
  private void mergePlaceholders(java.util.ArrayList<String[]> eps,
                                 String epsJson) {
    try {
      if (eps == null || epsJson == null || epsJson.isEmpty()) return;
      JSONArray arr = new JSONArray(epsJson);
      int merged = 0;
      for (int i = 0; i < arr.length() && i < 11; i++) {
        JSONObject e = arr.optJSONObject(i);
        if (e == null) continue;
        String u = e.optString("url", "");
        String mid = e.optString("mid", "");
        int ord = e.optInt("ord", -1);
        // sniff-eps-simclick-fix1: real-address album rows also
        // carry their tile mid now; stamp it onto the matching
        // snapshot row so tapping that 分集 can close the player
        // and simulate-click the tile. Display row only.
        if (!u.isEmpty() && !mid.isEmpty()) {
          for (int j = 0; j < eps.size(); j++) {
            String[] r = eps.get(j);
            if (r.length > 0 && u.equals(r[0])) {
              if (r.length > 7) {
                if (r[7] == null || r[7].isEmpty()) r[7] = mid;
              } else {
                String[] grown = new String[8];
                System.arraycopy(r, 0, grown, 0, r.length);
                for (int k = r.length; k < 8; k++) grown[k] = "";
                grown[7] = mid;
                eps.set(j, grown);
              }
              break;
            }
          }
          continue;
        }
        if (!u.isEmpty() || mid.isEmpty() || ord < 0) continue;
        boolean dup = false;
        for (String[] r : eps) {
          if (r.length > 7 && mid.equals(r[7])) { dup = true; break; }
          try {
            if (r.length > 6 && Integer.parseInt(r[6]) == ord) {
              dup = true; break;
            }
          } catch (Exception ignored) {}
        }
        if (dup) continue;
        String[] row = new String[]{"", e.optString("title", ""),
                e.optString("desc", ""), e.optString("source", ""),
                String.valueOf(e.optLong("dur", 0L)),
                e.optString("poster", ""), String.valueOf(ord), mid};
        int at = eps.size();
        for (int j = 0; j < eps.size(); j++) {
          int ro = -1;
          try {
            if (eps.get(j).length > 6) ro = Integer.parseInt(eps.get(j)[6]);
          } catch (Exception ignored) {}
          if (ro > ord) { at = j; break; }
          if (ro < 0 && j > 0) { at = j; break; }
        }
        eps.add(at, row);
        merged++;
      }
      if (merged > 0) SpiderLog.log(
              "sniff-album-fix6 placeholders merged=" + merged
              + " eps=" + eps.size());
    } catch (Exception ignored) {}
  }

  // sniff-album-fix1: append album sibling episodes carried in
  // the payload; sniff candidate/notify/direct logic untouched.
  private void noteEps(String epsJson) {
    try {
      if (epsJson == null || epsJson.isEmpty()) return;
      JSONArray arr = new JSONArray(epsJson);
      int noted = 0;
      for (int i = 0; i < arr.length() && i < 11; i++) {
        JSONObject e = arr.optJSONObject(i);
        if (e == null) continue;
        String u = e.optString("url", "");
        if (u.isEmpty() || u.startsWith("blob:")) continue;
        Media3Sniffer.noteEpisode(webView, u,
                e.optString("title", ""), e.optString("desc", ""),
                e.optString("source", ""), e.optLong("dur", 0L),
                e.optString("poster", ""), e.optInt("ord", -1));
        noted++;
      }
      if (noted > 0) SpiderLog.log("sniff-album-fix1 eps noted=" + noted);
    } catch (Exception ignored) {}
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
