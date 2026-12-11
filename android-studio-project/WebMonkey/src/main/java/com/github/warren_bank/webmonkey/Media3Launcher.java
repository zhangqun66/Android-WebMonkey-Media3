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
    if (activity == null) return false;

    String url = (mediaUrl == null) ? "" : mediaUrl.trim();
    if (url.isEmpty()) return false;
    if (!(url.startsWith("http://") || url.startsWith("https://"))) return false;

    try {
      Intent intent = new Intent(activity, Media3PlayerActivity.class);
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
      activity.startActivity(intent);
      return true;
    } catch (Exception e) {
      Log.w(TAG, "launch failed: " + e.getMessage());
      return false;
    }
  }
}
