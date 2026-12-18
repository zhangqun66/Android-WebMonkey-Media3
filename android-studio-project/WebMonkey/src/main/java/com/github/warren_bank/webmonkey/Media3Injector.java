package com.github.warren_bank.webmonkey;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Injects the Media3 hand-off script into every page (and same-origin iframes).
 *
 * The script is kept in res/raw/media3_inject.js so it stays readable and can be
 * edited without touching Java string escaping.
 */
public final class Media3Injector {

  private static final String TAG = "Media3Injector";
  private static final Handler MAIN = new Handler(Looper.getMainLooper());

  private static int injectCount;
  private static String cachedScript;
  private static String cachedWrapped;
  private static String cachedCdrm;

  private Media3Injector() {}

  public static void inject(final WebView view) {
    inject(view, 0);
  }

  public static void inject(final WebView view, long delayMs) {
    if (view == null) return;

    Runnable task = new Runnable() {
      @Override
      public void run() {
        try {
          String js = getWrappedScript(view.getContext());
          if (js == null || js.isEmpty()) return;
          injectCount++;
          try {
            String u = view.getUrl();
            String host = u == null ? "null" : android.net.Uri.parse(u).getHost();
            if (host != null && host.contains("telegram")) {
              com.github.warren_bank.webmonkey.spider.SpiderLog.logSync(
                "browser-tg-chan-fix15 inject n=" + injectCount + " host=" + host);
            }
          } catch (Throwable ignored) {}
          if (Build.VERSION.SDK_INT >= 19) {
            view.evaluateJavascript(js, null);
          } else {
            view.loadUrl("javascript:" + js);
          }
        } catch (Exception e) {
          Log.w(TAG, "inject failed: " + e.getMessage());
        }
      }
    };

    if (delayMs > 0) {
      MAIN.postDelayed(task, delayMs);
    } else {
      // sniff-cdrm-js-fix2: run now, not posted -- onPageStarted
      // must beat the page player creating its MediaSource.
      task.run();
    }
  }

  // cctv-minimal-hook: CCTV pages get only the small CDRM MSE
  // capture script; full inject broke webpage descramble.
  public static void injectCdrm(final WebView view) {
    if (view == null) return;
    try {
      if (cachedCdrm == null) {
        InputStream in = view.getContext().getResources()
            .openRawResource(R.raw.cdrm_hook);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int len;
        while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
        in.close();
        cachedCdrm = new String(out.toByteArray(), "UTF-8");
      }
      if (Build.VERSION.SDK_INT >= 19) view.evaluateJavascript(cachedCdrm, null);
      else view.loadUrl("javascript:" + cachedCdrm);
    } catch (Exception e) {
      Log.w(TAG, "cdrm inject failed: " + e.getMessage());
    }
  }

  private static String getWrappedScript(Context context) {
    if (cachedWrapped != null) return cachedWrapped;

    if (cachedScript == null) {
      cachedScript = readRaw(context);
    }
    if (cachedScript == null || cachedScript.isEmpty()) return null;

    String quoted;
    try {
      quoted = JSONObject.quote(cachedScript);
    } catch (Exception e) {
      return null;
    }

    // the outer wrapper exposes the source so same-origin iframes can be booted too
    cachedWrapped = "(function(){try{window.__wm3Src=" + quoted + ";}catch(e){}"
      + cachedScript
      + "})();";
    return cachedWrapped;
  }

  private static String readRaw(Context context) {
    InputStream in = null;
    try {
      in = context.getResources().openRawResource(R.raw.media3_inject);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[8192];
      int len;
      while ((len = in.read(buf)) > 0) {
        out.write(buf, 0, len);
      }
      return new String(out.toByteArray(), "UTF-8");
    } catch (Exception e) {
      Log.w(TAG, "read script failed: " + e.getMessage());
      return null;
    } finally {
      if (in != null) {
        try { in.close(); } catch (Exception ignored) {}
      }
    }
  }
}
