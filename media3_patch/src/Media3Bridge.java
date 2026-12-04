package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.content.Intent;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

public final class Media3Bridge {
  private final Activity activity;
  private final WebView webView;

  public Media3Bridge(Activity activity, WebView webView) {
    this.activity = activity;
    this.webView = webView;
  }

  @JavascriptInterface
  public void play(String mediaUrl, String pageUrl, String userAgent) {
    if (mediaUrl == null || !(mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://"))) {
      activity.runOnUiThread(() -> Toast.makeText(activity,
        "Media3 暂不支持此类视频地址", Toast.LENGTH_SHORT).show());
      return;
    }
    activity.runOnUiThread(() -> {
      try {
        String cookie = CookieManager.getInstance().getCookie(mediaUrl);
        Intent intent = new Intent(activity, Media3PlayerActivity.class);
        intent.putExtra(Media3PlayerActivity.EXTRA_URL, mediaUrl);
        intent.putExtra(Media3PlayerActivity.EXTRA_REFERER, pageUrl == null ? "" : pageUrl);
        intent.putExtra(Media3PlayerActivity.EXTRA_USER_AGENT, userAgent == null ? "" : userAgent);
        intent.putExtra(Media3PlayerActivity.EXTRA_COOKIE, cookie == null ? "" : cookie);
        activity.startActivity(intent);
      } catch (Exception e) {
        Toast.makeText(activity, "无法启动 Media3：" + e.getMessage(), Toast.LENGTH_LONG).show();
      }
    });
  }
}
