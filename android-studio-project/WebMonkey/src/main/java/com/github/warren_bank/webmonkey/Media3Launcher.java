package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.content.Intent;
import android.util.Log;

/**
 * Single entry point that turns a media URL into the native Media3 player.
 */
public final class Media3Launcher {

  private static final String TAG = "Media3Launcher";

  private Media3Launcher() {}

  public static boolean launch(Activity activity, String mediaUrl, String pageUrl,
                               String ua, String cookie) {
    return launch(activity, mediaUrl, pageUrl, ua, cookie, null, null, 0L);
  }

  public static boolean launch(Activity activity, String mediaUrl, String pageUrl,
                               String ua, String cookie, String title,
                               String poster, long positionMs) {
    return launch(activity, mediaUrl, pageUrl, ua, cookie, title, poster, positionMs, null, null, 0L);
  }

  // sniff-intro-fix1: title/desc/source/duration for intro area
  public static boolean launch(Activity activity, String mediaUrl, String pageUrl,
                               String ua, String cookie, String title,
                               String poster, long positionMs,
                               String desc, String source, long durationMs) {
    return launch(activity, mediaUrl, pageUrl, ua, cookie, title, poster,
            positionMs, desc, source, durationMs, null, -1);
  }

  // sniff-eps-display-fix1: eps rows [url,title,desc,source,durMs,
  // poster] are a read-only snapshot of the sniff list at launch;
  // the player only displays them as a 分集 row. Every existing extra stays exactly as before (SINGLE_TOP
  // added by sniff-album-fix11,
  // no merge, no rotation change).
  public static boolean launch(Activity activity, String mediaUrl, String pageUrl,
                               String ua, String cookie, String title,
                               String poster, long positionMs,
                               String desc, String source, long durationMs,
                               java.util.ArrayList<String[]> eps, int epIndex) {
    if (activity == null) return false;

    String url = (mediaUrl == null) ? "" : mediaUrl.trim();
    if (url.isEmpty()) return false;
    if (!(url.startsWith("http://") || url.startsWith("https://"))) return false;

    try {
      Intent intent = new Intent(activity, Media3PlayerActivity.class);
      // sniff-album-fix11: one player interface only. Direct
      // launch, list play and placeholder sim-click sniff can
      // all launch for consecutive videos; without SINGLE_TOP
      // each stacked a new player Activity (two interfaces,
      // back revealed the old one). Reuse the top player and
      // let onNewIntent replace the video in place. Sniff
      // candidate/notify/relay logic untouched.
      intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
      intent.putExtra(Media3PlayerActivity.EXTRA_URL, url);
      intent.putExtra(Media3PlayerActivity.EXTRA_REFERER, pageUrl);
      intent.putExtra(Media3PlayerActivity.EXTRA_USER_AGENT, ua);
      intent.putExtra(Media3PlayerActivity.EXTRA_COOKIE, cookie);
      intent.putExtra(Media3PlayerActivity.EXTRA_TITLE, title);
      intent.putExtra(Media3PlayerActivity.EXTRA_POSTER, poster);
      intent.putExtra(Media3PlayerActivity.EXTRA_POSITION, positionMs);
      intent.putExtra(Media3PlayerActivity.EXTRA_DESC, desc);
      intent.putExtra(Media3PlayerActivity.EXTRA_SOURCE, source);
      intent.putExtra(Media3PlayerActivity.EXTRA_DURATION, durationMs);
      if (eps != null && eps.size() > 1) {
        java.util.ArrayList<String> urls = new java.util.ArrayList<String>();
        java.util.ArrayList<String> titles = new java.util.ArrayList<String>();
        java.util.ArrayList<String> descs = new java.util.ArrayList<String>();
        java.util.ArrayList<String> sources = new java.util.ArrayList<String>();
        java.util.ArrayList<String> posters = new java.util.ArrayList<String>();
        java.util.ArrayList<String> mids = new java.util.ArrayList<String>();
        long[] durs = new long[eps.size()];
        for (int i = 0; i < eps.size(); i++) {
          String[] r = eps.get(i);
          urls.add(r.length > 0 ? r[0] : "");
          titles.add(r.length > 1 ? r[1] : "");
          descs.add(r.length > 2 ? r[2] : "");
          sources.add(r.length > 3 ? r[3] : "");
          try { durs[i] = Long.parseLong(r.length > 4 ? r[4] : "0"); }
          catch (Exception ignored) { durs[i] = 0L; }
          posters.add(r.length > 5 ? r[5] : "");
          mids.add(r.length > 7 && r[7] != null ? r[7] : "");
        }
        intent.putStringArrayListExtra(Media3PlayerActivity.EXTRA_EP_URLS, urls);
        intent.putStringArrayListExtra(Media3PlayerActivity.EXTRA_EP_TITLES, titles);
        intent.putStringArrayListExtra(Media3PlayerActivity.EXTRA_EP_DESCS, descs);
        intent.putStringArrayListExtra(Media3PlayerActivity.EXTRA_EP_SOURCES, sources);
        intent.putStringArrayListExtra(Media3PlayerActivity.EXTRA_EP_POSTERS, posters);
        intent.putStringArrayListExtra(Media3PlayerActivity.EXTRA_EP_MIDS, mids);
        intent.putExtra(Media3PlayerActivity.EXTRA_EP_DURS, durs);
        intent.putExtra(Media3PlayerActivity.EXTRA_EP_INDEX, epIndex);
      }
      activity.startActivity(intent);
      return true;
    } catch (Exception e) {
      Log.w(TAG, "launch failed: " + e.getMessage());
      return false;
    }
  }
}
