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

  // 当前标签的 WebView（切标签时由 setCurrentWebView 更新）。
  // 旧调用（getDefaultUserAgent 等）读它；桌面版/字号/UA 的应用
  // 不再只作用于它，而是遍历下面注册表里的全部标签。
  private static WebView webView = null;

  // 多标签注册表：所有活着的标签 WebView（WeakHashMap 集合，标签
  // 关掉注销、或 WebView 被回收后条目自动消失）。桌面版/字号/设置页
  // 改 UA 都遍历它应用，免得只改一个标签、其余还是旧设置。
  private static final java.util.Set<WebView> webViews =
          java.util.Collections.newSetFromMap(
                  new java.util.WeakHashMap<WebView, Boolean>());

  // 进程级只做一次的初始化（清缓存、远程调试开关）做过没有。
  private static boolean processInitialized = false;

  public static void initStaticResources(Context context, WebView webView) {
    WebViewSettingsMgr.context = context;
    WebViewSettingsMgr.webView = webView;
    if (webView != null) {
      synchronized (webViews) {
        webViews.add(webView);
      }
    }
  }

  /** 切标签时更新“当前标签”指针（注册表不变）。 */
  public static void setCurrentWebView(WebView webView) {
    WebViewSettingsMgr.webView = webView;
    if (webView != null) {
      synchronized (webViews) {
        webViews.add(webView);
      }
    }
  }

  /** 关标签时从注册表摘掉，之后设置变更不再碰它。 */
  public static void unregisterWebView(WebView webView) {
    if (webView == null) return;
    synchronized (webViews) {
      webViews.remove(webView);
    }
    if (WebViewSettingsMgr.webView == webView) {
      WebViewSettingsMgr.webView = null;
    }
  }

  /** 注册表快照（遍历应用设置时用，免得边遍历边改）。 */
  private static java.util.List<WebView> registeredWebViews() {
    synchronized (webViews) {
      return new java.util.ArrayList<WebView>(webViews);
    }
  }

  public static void initWebView() {
    initWebView(webView, false);
  }

  public static void initWebView(WebView target) {
    initWebView(target, false);
  }

  /**
   * 给一个标签的 WebView 应用全部设置（新建标签时调，新标签继承
   * 当前桌面版/字号/UA）。清缓存和远程调试是进程级的，只在第一个
   * 标签时做一次——每开一个标签 clearCache(true) 会把所有标签的
   * 缓存冲掉、页面全要重下。
   *
   * 无痕标签（P1-2）：关 DOM 存储、不读不写缓存。Cookie 的开关是
   * 进程全局的（CookieManager 单例，没有按 WebView 隔离的 API，
   * 项目也没有 androidx.webkit 的 profile），由 BrowserActivity
   * 按“当前标签是不是无痕”切 setAcceptCookie，这里管不到。
   */
  public static void initWebView(WebView target, boolean incognito) {
    if ((target == null) || (context == null)) return;

    if (!processInitialized) {
      processInitialized = true;
      updateRemoteDebugger();
      // 启动只清缓存，不清历史：clearHistory() 会把后退栈一起清掉，
      // 历史记录功能（BrowserHistory）也要靠浏览记录留着。
      // browser-opt-fix1: 不再每次冷启动清 HTTP 缓存
    }

    WebSettings webSettings = target.getSettings();
    webSettings.setLoadWithOverviewMode(true);
    webSettings.setSupportZoom(true);
    webSettings.setBuiltInZoomControls(true);
    webSettings.setDisplayZoomControls(false); // browser-opt-fix1
    // 桌面版开着时用宽视口（页面按桌面宽度排版再整体缩放），
    // 关着跟以前一样不用宽视口。开关在 ⋮ 菜单，见 applyDesktopMode。
    webSettings.setUseWideViewPort(SettingsUtils.isDesktopMode(context));
    // 字号档位（⋮ 菜单“字号”，100=标准），启动时应用上次的选择。
    webSettings.setTextZoom(SettingsUtils.getTextZoom(context));
    webSettings.setJavaScriptEnabled(true);
    // 无痕标签关 DOM 存储（localStorage/sessionStorage 不落盘）、
    // 不读不写 HTTP 缓存；普通标签照旧。注意 WebStorage 本身是
    // 进程全局的，关掉只是这个 WebView 不用它，不清普通模式已存的。
    webSettings.setDomStorageEnabled(!incognito);
    webSettings.setCacheMode(incognito
            ? WebSettings.LOAD_NO_CACHE
            : WebSettings.LOAD_DEFAULT);
    // 多标签第二轮：允许 window.open / target=_blank 开新窗口，
    // WmWebChromeClient.onCreateWindow 把它接成新标签（全套接线、
    // 注入、嗅探隔离）。JS 自动开窗也放行（视频站播放跳转常用），
    // 非手势弹窗在 onCreateWindow 里后台开 + Toast，不抢前台。
    webSettings.setSupportMultipleWindows(true);
    webSettings.setJavaScriptCanOpenWindowsAutomatically(true);
    // 网页定位（P1-6）：打开定位开关，站点请求位置时走
    // WmWebChromeClient.onGeolocationPermissionsShowPrompt 弹
    // 站点询问 + 系统定位权限，允许了才给位置；不开这个开关
    // 页面拿到的永远是定位失败。无痕标签也开（询问时每次都问、
    // 不记选择，隔离在 BrowserActivity_Base 那边做）。
    webSettings.setGeolocationEnabled(true);
    if (Build.VERSION.SDK_INT >= 17) {
      webSettings.setMediaPlaybackRequiresUserGesture(false);
    }
    if (Build.VERSION.SDK_INT >= 21) {
      webSettings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
    }
    // 夜间模式（P2-6）：没动过菜单开关时跟影视主题走（旧行为，
    // 影视侧深色主题则网页强制深色）；动过就按显式选择强制深/浅，
    // 不再跟主题。平台 setForceDark API 29-32 有效，33+ 基本无
    // 操作（项目无 androidx.webkit 依赖，不为此新加）——新系统上
    // 网页深色主要靠站点自己的 prefers-color-scheme。
    applyNightMode(webSettings);
    updateUserAgent(webSettings);

    target.setInitialScale(0);
    target.setHorizontalScrollBarEnabled(false);
    target.setVerticalScrollBarEnabled(false);
    // 清缓存只在进程级初始化时做一次（见上面 processInitialized），
    // 每开一个标签都清会把所有标签的缓存冲掉。
  }

  public static String getDefaultUserAgent() {
    if ((webView == null) || (context == null)) return null;

    // fix42：不再返回系统默认 WebView UA（带 `; wv`，验证一眼认出是
    // 内嵌 WebView）。默认就是干净的 UA_MOBILE；以后 Chrome 版本要跟进，
    // 只改上面 UA_MOBILE 常量。
    return UA_MOBILE;
  }

  /** 设置页改了 UA 后应用到全部标签（不只是当前标签）。 */
  public static void updateUserAgent() {
    if (context == null) return;

    for (WebView target : registeredWebViews()) {
      try {
        updateUserAgent(target.getSettings());
      } catch (Throwable ignored) {
      }
    }
  }

  private static void updateUserAgent(WebSettings webSettings) {
    if ((context == null) || (webSettings == null)) return;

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
   * 桌面版开关切换后应用到全部标签：UA（开=桌面 UA、关=设置页
   * 选的那个）+ 视口（开=宽视口+概览缩放、关=不用宽视口）。
   * 调用方随后 reload 当前页才看得到排版变化；后台标签切过去
   * 刷新后同样是新排版。
   */
  public static void applyDesktopMode() {
    if (context == null) return;

    boolean desktop = SettingsUtils.isDesktopMode(context);
    for (WebView target : registeredWebViews()) {
      try {
        WebSettings webSettings = target.getSettings();
        webSettings.setUseWideViewPort(desktop);
        webSettings.setLoadWithOverviewMode(true);
        updateUserAgent(webSettings);
      } catch (Throwable ignored) {
      }
    }
  }

  /**
   * 夜间模式当前实际是否生效：菜单开关没动过（-1）跟影视主题，
   * 动过按显式选择（1 深 / 0 浅）。菜单勾选显示的就是这个值。
   */
  public static boolean isNightModeEffective(Context context) {
    if (context == null) return false;
    int mode = SettingsUtils.getNightMode(context);
    if (mode >= 0) return mode == 1;
    try {
      return SpiderTheme.load(context).isDark();
    } catch (Throwable ignored) {
      return false;
    }
  }

  private static void applyNightMode(WebSettings webSettings) {
    if (Build.VERSION.SDK_INT < 29) return;
    try {
      boolean dark = isNightModeEffective(context);
      webSettings.setForceDark(dark
              ? WebSettings.FORCE_DARK_ON
              : WebSettings.FORCE_DARK_OFF);
    } catch (Throwable ignored) {
    }
  }

  /**
   * 夜间模式开关切换后应用到全部标签。setForceDark 对已加载页面
   * 不一定立刻重排，调用方随后 reload 当前页；后台标签切过去
   * 刷新后同样生效，新标签创建时 initWebView 继承。
   */
  public static void applyNightMode() {
    if (context == null) return;

    for (WebView target : registeredWebViews()) {
      try {
        applyNightMode(target.getSettings());
      } catch (Throwable ignored) {
      }
    }
  }

  /** 字号档位改完立即应用到全部标签（不用刷新页面就生效）。 */
  public static void applyTextZoom() {
    if (context == null) return;

    int zoom = SettingsUtils.getTextZoom(context);
    for (WebView target : registeredWebViews()) {
      try {
        target.getSettings().setTextZoom(zoom);
      } catch (Throwable ignored) {
      }
    }
  }

  public static void updateRemoteDebugger() {
    if (context == null) return;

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
