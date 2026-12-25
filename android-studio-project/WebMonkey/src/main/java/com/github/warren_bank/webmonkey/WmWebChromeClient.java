package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.file_input.CaptureImageFileHelper;
import com.github.warren_bank.webmonkey.file_input.FileUriListener;
import com.github.warren_bank.webmonkey.file_input.InputFileHelper;

import com.github.warren_bank.webmonkey.settings.SettingsUtils;

import android.app.Activity;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Message;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.Toast;

public class WmWebChromeClient extends WebChromeClient implements FileUriListener {
  // browser-tg-chan-fix15: browser console.log had no bridge to
  // spider-debug (only sniffer/webplayer had onConsoleMessage), so
  // inject iso markers were invisible on device even if they ran.
  @Override
  public boolean onConsoleMessage(ConsoleMessage msg) {
    try {
      String m = msg == null ? null : msg.message();
      if (m != null && (m.contains("browser-tg-") || m.contains("sniff-")
          || m.contains("media3") || m.contains("iso scan"))) {
        com.github.warren_bank.webmonkey.spider.SpiderLog.logSync(m);
      }
    } catch (Throwable ignored) {}
    return true;
  }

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

    // 多标签：不再把自己注册成文件选择的静态监听——每标签一个本类
    // 实例，后建的标签会顶掉先建的，上传回调就投递错标签。静态监听
    // 改由 BrowserActivity_Base 注册一个路由器，转发给当前标签的
    // 本类实例（onFileUri）。
  }

  // 加载进度转发给浏览器导航栏（进度条 + 停止/刷新字形），带上来源
  // WebView：后台标签的进度只记在它自己标签上，不翻前台的 ✕/进度条。
  // 库 ScriptBrowser 的 onProgressChanged 已被本类替换失效，
  // 进度只能从这里走。
  @Override
  public void onProgressChanged(WebView view, int newProgress) {
    super.onProgressChanged(view, newProgress);
    if (activity instanceof BrowserActivity_Base) {
      ((BrowserActivity_Base) activity).onBrowserProgress(view, newProgress);
    }
  }

  // 多标签第二轮：window.open / target=_blank 开新窗口。转给
  // BrowserActivity_Base 建一个全套接线的新标签（注入/嗅探隔离/
  // 设置继承都在 wireTab 里），用 WebViewTransport 把新标签的
  // WebView 交回 Chromium，它随后自己导航到目标地址。手势触发
  // 切过去，非手势（广告弹窗类）后台开 + Toast，不抢前台。
  @Override
  public boolean onCreateWindow(WebView view, boolean isDialog,
          boolean isUserGesture, Message resultMsg) {
    if (activity instanceof BrowserActivity_Base) {
      return ((BrowserActivity_Base) activity)
              .onCreateWindow(view, isUserGesture, resultMsg);
    }
    return false;
  }

  // 当前页 favicon：存到对应标签上，添加到主屏幕时做快捷方式
  // 图标（见 BrowserActivity_Base.addToHomeScreen）。后台标签的
  // 也存它自己标签上，不串。
  @Override
  public void onReceivedIcon(WebView view, Bitmap icon) {
    super.onReceivedIcon(view, icon);
    if (activity instanceof BrowserActivity_Base) {
      ((BrowserActivity_Base) activity).onTabFavicon(view, icon);
    }
  }

  // window.close()：关掉对应标签（只剩一个时变主页新标签，
  // 跟手动关标签行为一致，见 BrowserActivity_Base.closeTab）。
  @Override
  public void onCloseWindow(WebView window) {
    if (activity instanceof BrowserActivity_Base) {
      ((BrowserActivity_Base) activity).onCloseWindow(window);
    }
  }

  // 网页权限（P1-6）：站点请求摄像头/麦克风（getUserMedia）。
  // 转给 BrowserActivity_Base 走“站点询问 → 系统运行时权限 →
  // grant/deny”流程；后台标签的请求在那边直接 deny（跟 SSL
  // 同保守策略），DRM（RESOURCE_PROTECTED_MEDIA_ID）直接
  // grant 保播放。转不出去就 deny，页面拿到错误不崩。
  @Override
  public void onPermissionRequest(PermissionRequest request) {
    if (activity instanceof BrowserActivity_Base) {
      ((BrowserActivity_Base) activity).onWebPermissionRequest(webView, request);
    } else {
      try {
        request.deny();
      } catch (Exception ignored) {}
    }
  }

  // 权限请求被页面取消（如导航走了）：通知 Activity 收掉还没
  // 处理完的询问对话框，免得对着已失效的请求 grant。
  @Override
  public void onPermissionRequestCanceled(PermissionRequest request) {
    if (activity instanceof BrowserActivity_Base) {
      ((BrowserActivity_Base) activity).onWebPermissionRequestCanceled(request);
    }
  }

  // 网页定位（P1-6）：站点请求位置（geolocation）。转给
  // BrowserActivity_Base 走“站点询问 → 系统定位权限 →
  // callback.invoke”流程；后台标签直接拒绝。转不出去就拒绝。
  @Override
  public void onGeolocationPermissionsShowPrompt(
          String origin, GeolocationPermissions.Callback callback) {
    if (activity instanceof BrowserActivity_Base) {
      ((BrowserActivity_Base) activity)
              .onWebGeolocationPrompt(webView, origin, callback);
    } else {
      try {
        callback.invoke(origin, false, false);
      } catch (Exception ignored) {}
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
    // 多标签：后台标签请求全屏不抢前台（切走时已 webView.onPause，
    // 这里再兜一层），直接告诉它全屏已隐藏。
    if ((activity instanceof BrowserActivity_Base)
            && !((BrowserActivity_Base) activity).isCurrentTabWebView(webView)) {
      try {
        callback.onCustomViewHidden();
      } catch (Exception ignored) {}
      return;
    }

    // sniff-main-fix1: fullscreen stays in web, no auto media3.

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

    // 多标签：只交接当前标签的视频，嗅探记录也只读本标签的。
    if ((activity instanceof BrowserActivity_Base)
            && !((BrowserActivity_Base) activity).isCurrentTabWebView(webView)) {
      return false;
    }

    try { String pu = webView.getUrl();
      if (pu != null && (pu.contains(":2593") || pu.contains(":2595") || pu.contains(":2577"))) return false;
    } catch (Throwable ignored) {}
    String mediaUrl = Media3Sniffer.recent(webView);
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

    CdrmMseStream.prepareIfCdrm(webView, mediaUrl);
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
