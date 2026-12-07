package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.file_input.CaptureImageFileHelper;
import com.github.warren_bank.webmonkey.file_input.FileUriListener;
import com.github.warren_bank.webmonkey.file_input.InputFileHelper;

import com.github.warren_bank.webmonkey.settings.SettingsUtils;

import android.app.Activity;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.Toast;

public class WmWebChromeClient extends WebChromeClient implements FileUriListener {
  private Activity activity;
  private WebView webView;
  private ValueCallback<Uri[]> currentFilePathCallback;

  private View customView;
  private CustomViewCallback customViewCallback;

  public WmWebChromeClient(Activity activity) {
    this(activity, null);
  }

  public WmWebChromeClient(Activity activity, WebView webView) {
    this.activity = activity;
    this.webView = webView;

    CaptureImageFileHelper.setFileUriListener(this);
    InputFileHelper.setFileUriListener(this);
  }

  // 加载进度转发给浏览器导航栏（进度条 + 停止/刷新字形）。
  // 库 ScriptBrowser 的 onProgressChanged 已被本类替换失效，
  // 进度只能从这里走。
  @Override
  public void onProgressChanged(WebView view, int newProgress) {
    super.onProgressChanged(view, newProgress);
    if (activity instanceof BrowserActivity_Base) {
      ((BrowserActivity_Base) activity).onBrowserProgress(newProgress);
    }
  }

  // API 21+
  @Override
  public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, WebChromeClient.FileChooserParams fileChooserParams) {
    if (activity == null)
      return false;

    if (currentFilePathCallback != null) {
      currentFilePathCallback.onReceiveValue(null);
    }
    currentFilePathCallback = filePathCallback;

    if ((fileChooserParams != null) && fileChooserParams.isCaptureEnabled()) {
      String[] acceptTypes = fileChooserParams.getAcceptTypes();
      if (acceptTypes != null) {
        for (int i=0; i < acceptTypes.length; i++) {
          if (acceptTypes[i].equals("image/*") || acceptTypes[i].equals("image/jpeg")) {
            CaptureImageFileHelper.chooseCameraImageFile(activity);
            return true;
          }
        }
      }
    }

    InputFileHelper.chooseInputFile(activity);
    return true;
  }

  // ---------------------------------------------------------------------------------------------
  // Full screen video: hand it over to Media3 (covers players inside iframes / blob: URLs)
  // ---------------------------------------------------------------------------------------------

  @Override
  public void onShowCustomView(View view, CustomViewCallback callback) {
    if (tryHandOffToMedia3()) {
      try {
        callback.onCustomViewHidden();
      } catch (Exception ignored) {}
      return;
    }

    if (customView != null) {
      try {
        callback.onCustomViewHidden();
      } catch (Exception ignored) {}
      return;
    }
    if (activity == null) {
      super.onShowCustomView(view, callback);
      return;
    }

    ViewGroup decorView = (ViewGroup) activity.getWindow().getDecorView();
    customView = view;
    customViewCallback = callback;

    FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT,
      ViewGroup.LayoutParams.MATCH_PARENT
    );
    params.gravity = Gravity.CENTER;
    decorView.addView(view, params);
  }

  @Override
  public void onHideCustomView() {
    if (customView == null) {
      super.onHideCustomView();
      return;
    }

    try {
      if (activity != null) {
        ViewGroup decorView = (ViewGroup) activity.getWindow().getDecorView();
        decorView.removeView(customView);
      }
    } catch (Exception ignored) {}

    customView = null;

    if (customViewCallback != null) {
      try {
        customViewCallback.onCustomViewHidden();
      } catch (Exception ignored) {}
      customViewCallback = null;
    }
  }

  private boolean tryHandOffToMedia3() {
    if (activity == null) return false;

    try {
      if (!SettingsUtils.isMedia3Enabled(activity)) return false;
    } catch (Exception e) {
      return false;
    }

    String mediaUrl = Media3Sniffer.recent();
    if (mediaUrl == null) return false;

    String pageUrl = null;
    String ua = null;
    try {
      if (webView != null) {
        pageUrl = webView.getUrl();
        ua = webView.getSettings().getUserAgentString();
      }
    } catch (Exception ignored) {}

    String cookie = null;
    try {
      cookie = CookieManager.getInstance().getCookie(mediaUrl);
    } catch (Exception ignored) {}

    boolean started = Media3Launcher.launch(activity, mediaUrl, pageUrl, ua, cookie);
    if (started) {
      try {
        Toast.makeText(activity, "Media3 播放器", Toast.LENGTH_SHORT).show();
      } catch (Exception ignored) {}
    }
    return started;
  }

  @Override
  public void onFileUri(Uri[] files) {
    if (currentFilePathCallback != null) {
      currentFilePathCallback.onReceiveValue(files);
      currentFilePathCallback = null;
    }
  }
}
