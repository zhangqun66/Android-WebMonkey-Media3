package com.github.warren_bank.webmonkey.settings;

import android.content.Context;
import android.os.Build;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

import com.github.warren_bank.webmonkey.spider.SpiderTheme;

public class WebViewSettingsMgr {

  // fix42 去指纹：干净的 Chrome UA（取自用户 Aizy_11_w7qo.java 的常量，
  // Chrome 124，无 `; wv`）。系统默认 WebView UA 带 `; wv`，是机器人
  // 检测最直接的记号；默认就用这条，不要系统那条。
  public static final String UA_MOBILE =
          "Mozilla/5.0 (Linux; Android 13; Pixel 7 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.6367.82 Mobile Safari/537.36";
  public static final String UA_DESKTOP =
          "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

  // fix42 反 webdriver 注入（同样取自 Aizy 的做法）：页面加载完就注，
  // 把 navigator.webdriver 藏起来、补一个 window.chrome。注入失败也不
  // 影响页面（JS 里自己 try/catch）。
  public static final String ANTI_WEBDRIVER_JS =
          "(function(){try{Object.defineProperty(navigator,'webdriver',{get:function(){return false;}});window.chrome={runtime:{}};}catch(e){}})();";

  /**
   * fix42：去掉 UA 里的 `; wv` 记号（WebView 的自白）。处理两种写法：
   * "… Safari/537.36; wv" 和 "… Safari/537.36; wv)"。传 null/空就原样返回。
   */
  public static String stripWvMarker(String ua) {
    if (ua == null || ua.length() == 0) return ua;
    String out = ua;
    // 先处理 ")” 前的 "; wv"，再处理末尾的 "; wv"。
    out = out.replace("; wv)", ")");
    if (out.endsWith("; wv")) out = out.substring(0, out.length() - 4);
    out = out.replace("; wv;", ";");
    return out;
  }

  /**
   * fix42：把任意 UA 洗成干净的 Chrome UA——有 `; wv` 就去掉；空的就
   * 用 UA_MOBILE。源传来的 UA 可能带 `; wv`，嗅探器那边用这个洗。
   */
  public static String cleanUserAgent(String ua) {
    if (ua == null || ua.trim().length() == 0) return UA_MOBILE;
    String out = stripWvMarker(ua.trim());
    if (out.length() == 0) return UA_MOBILE;
    return out;
  }

  private static Context context = null;
  private static WebView webView = null;

  public static void initStaticResources(Context context, WebView webView) {
    WebViewSettingsMgr.context = context;
    WebViewSettingsMgr.webView = webView;
  }

  public static void initWebView() {
    if ((webView == null) || (context == null)) return;

    updateRemoteDebugger();

    WebSettings webSettings = webView.getSettings();
    webSettings.setLoadWithOverviewMode(true);
    webSettings.setSupportZoom(true);
    webSettings.setBuiltInZoomControls(true);
    webSettings.setDisplayZoomControls(true);
    // 桌面版开着时用宽视口（页面按桌面宽度排版再整体缩放），
    // 关着跟以前一样不用宽视口。开关在 ⋮ 菜单，见 applyDesktopMode。
    webSettings.setUseWideViewPort(SettingsUtils.isDesktopMode(context));
    // 字号档位（⋮ 菜单“字号”，100=标准），启动时应用上次的选择。
    webSettings.setTextZoom(SettingsUtils.getTextZoom(context));
    webSettings.setJavaScriptEnabled(true);
    webSettings.setDomStorageEnabled(true);
    if (Build.VERSION.SDK_INT >= 17) {
      webSettings.setMediaPlaybackRequiresUserGesture(false);
    }
    if (Build.VERSION.SDK_INT >= 21) {
      webSettings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
    }
    // 主题统一：影视侧是深色主题时，WebView 内容也强制深色（平台 API 29-32
    // 有效，33+ 无操作；项目无 androidx.webkit 依赖，用平台 setForceDark）。
    if (Build.VERSION.SDK_INT >= 29) {
      boolean dark = SpiderTheme.load(context).isDark();
      webSettings.setForceDark(dark ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
    }
    updateUserAgent(webSettings);

    webView.setInitialScale(0);
    webView.setHorizontalScrollBarEnabled(false);
    webView.setVerticalScrollBarEnabled(false);
    webView.clearCache(true);
    // 不清历史：clearHistory() 会把后退栈一起清掉，历史记录功能
    // （BrowserHistory）也要靠浏览记录留着。启动只清缓存。
  }

  public static String getDefaultUserAgent() {
    if ((webView == null) || (context == null)) return null;

    // fix42：不再返回系统默认 WebView UA（带 `; wv`，验证一眼认出是
    // 内嵌 WebView）。默认就是干净的 UA_MOBILE；以后 Chrome 版本要跟进，
    // 只改上面 UA_MOBILE 常量。
    return UA_MOBILE;
  }

  public static void updateUserAgent() {
    if ((webView == null) || (context == null)) return;

    WebSettings webSettings = webView.getSettings();
    updateUserAgent(webSettings);
  }

  private static void updateUserAgent(WebSettings webSettings) {
    if ((webView == null) || (context == null) || (webSettings == null)) return;

    // 桌面版开关（⋮ 菜单）开着时盖一层桌面 UA，不管设置页选的
    // 是哪个；关掉走下面原逻辑，设置页的选择原样恢复、不被冲掉。
    if (SettingsUtils.isDesktopMode(context)) {
      webSettings.setUserAgentString(UA_DESKTOP);
      return;
    }

    String agent = SettingsUtils.getUserAgent(/* Context */ context, false);
    // fix42：用户没自定义 UA 时 getUserAgent 返回 null（= 用系统默认，
    // 带 `; wv`），这里改成干净的 UA_MOBILE；用户在设置里选了桌面 UA
    // 或自定义 UA 的，上面返回的不是 null，原样不动。
    if (agent == null) agent = UA_MOBILE;
    webSettings.setUserAgentString(agent);
  }

  /**
   * 桌面版开关切换后应用到当前 WebView：UA（开=桌面 UA、关=设置页
   * 选的那个）+ 视口（开=宽视口+概览缩放、关=不用宽视口）。
   * 调用方随后 reload 当前页才看得到排版变化。
   */
  public static void applyDesktopMode() {
    if ((webView == null) || (context == null)) return;

    WebSettings webSettings = webView.getSettings();
    boolean desktop = SettingsUtils.isDesktopMode(context);
    webSettings.setUseWideViewPort(desktop);
    webSettings.setLoadWithOverviewMode(true);
    updateUserAgent(webSettings);
  }

  /** 字号档位改完立即应用（不用刷新页面就生效）。 */
  public static void applyTextZoom() {
    if ((webView == null) || (context == null)) return;

    webView.getSettings().setTextZoom(SettingsUtils.getTextZoom(context));
  }

  public static void updateRemoteDebugger() {
    if ((webView == null) || (context == null)) return;

    boolean enabled = (Build.VERSION.SDK_INT >= 19)
      ? SettingsUtils.getEnableRemoteDebuggerPreference(/* Context */ context)
      : false;

    WebView.setWebContentsDebuggingEnabled(enabled);
  }

  public static void removeAllCookies() {
    CookieManager cookieMgr = CookieManager.getInstance();

    cookieMgr.removeSessionCookie();
    cookieMgr.removeAllCookie();
  }

}
