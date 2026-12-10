package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.R;
import com.github.warren_bank.webmonkey.settings.SettingsUtils;
import com.github.warren_bank.webmonkey.settings.WebViewSettingsMgr;
import com.github.warren_bank.webmonkey.spider.SpiderCookieBridge;
import com.github.warren_bank.webmonkey.spider.SpiderLog;

import at.pardus.android.webview.gm.run.WebViewClientGm;
import at.pardus.android.webview.gm.run.WebViewGm;
import at.pardus.android.webview.gm.store.ScriptStore;
import at.pardus.android.webview.gm.store.ui.ScriptBrowser;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.http.SslError;
import android.os.Build;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class WmScriptBrowserWebViewClient_Base extends ScriptBrowser.ScriptBrowserWebViewClientGm implements SharedPreferences.OnSharedPreferenceChangeListener {
  protected Context context;

  public WmScriptBrowserWebViewClient_Base(Context context, WebViewGm webView) throws Exception {
    this(
      context,
      (ScriptBrowser.ScriptBrowserWebViewClientGm) webView.getWebViewClient()
    );
  }

  public WmScriptBrowserWebViewClient_Base(Context context, ScriptBrowser.ScriptBrowserWebViewClientGm webViewClient) {
    this(
      context,
      webViewClient.getScriptStore(),
      webViewClient.getJsBridgeName(),
      webViewClient.getSecret(),
      webViewClient.getScriptBrowser()
    );
  }

  public WmScriptBrowserWebViewClient_Base(Context context, ScriptStore scriptStore, String jsBridgeName, String secret, ScriptBrowser scriptBrowser) {
    super(scriptStore, jsBridgeName, secret, scriptBrowser);

    this.context = context;

    updateRunAtDocumentEndImplementation();
    SettingsUtils.getPrefs(context).registerOnSharedPreferenceChangeListener(this);
  }

  // 插件无痕门控（browser-plugin-fix1）：无痕标签默认不跑油猴插件，
  // 插件页可开。只压脚本注入，导航/嗅探照常。
  private void applyPluginIncognitoGate(WebView view) {
    try {
      boolean suppress = false;
      if (context instanceof BrowserActivity_Base) {
        suppress = ((BrowserActivity_Base) context).isIncognitoWebView(view)
            && !BrowserPlugins.runInIncognito(context);
      }
      WebViewClientGm.setScriptsSuppressed(view, suppress);
    } catch (Throwable ignored) {}
  }

  private void updateRunAtDocumentEndImplementation() {
    SettingsUtils.DocumentEndImplementation runAtDocumentEndImplementation = SettingsUtils.getRunAtDocumentEndImplementation(context);

    emulateOnPageFinished = (runAtDocumentEndImplementation == SettingsUtils.DocumentEndImplementation.document_domcontentloaded);
  }

  // fix42 去指纹：页面开始加载和加载完都注一次反 webdriver JS
  //（WebViewSettingsMgr.ANTI_WEBDRIVER_JS，取自用户 Aizy 的做法）。
  // super.onPageFinished 是父类的脚本注入，必须先调、不能省；
  // 注入本身包了 try/catch，失败也不影响页面。
  @Override
  public void onPageStarted(WebView view, String url, Bitmap favicon) {
    applyPluginIncognitoGate(view);
    super.onPageStarted(view, url, favicon);
    // 浏览器嗅探列表：进新页就清空本标签的，列表里只留当前页抓到的
    // 地址（按 WebView 分键，后台标签进新页不会清掉当前标签的列表）。
    try {
      Media3Sniffer.clear(view);
    } catch (Throwable ignored) {
    }
    injectAntiWebdriver(view);
    // Media3：早注视频拦截脚本，免得页面自己的脚本先抢 play()。
    // sniff-cdrm-js-fix2: 同步注 + 400ms 再注，document 还没建好
    // 时第一次会丢，第二次补上（脚本幂等）。
    Media3Injector.inject(view);
    Media3Injector.inject(view, 400);
    // 导航栏：新页开始加载，刷后退/前进置灰和锁图标（只刷当前标签）。
    notifyNavBar(view);
  }

  @Override
  public void onPageFinished(WebView view, String url) {
    applyPluginIncognitoGate(view);
    super.onPageFinished(view, url);
    injectAntiWebdriver(view);
    // Media3：DOM 就绪后再注一次（幂等），单页应用跳转也覆盖。
    Media3Injector.inject(view, 150);
    Media3Injector.inject(view, 1200);
    // 导航栏：页面加载完，刷后退/前进置灰和锁图标（只刷当前标签）。
    notifyNavBar(view);
    // 历史记录：页面加载完记一条，标题这时一般已经到了。
    recordHistory(view, url, true);
    injectPluginLibraryInstallButton(view, url);
  }

  @Override
  public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
    super.doUpdateVisitedHistory(view, url, isReload);
    // 导航栏：历史栈变化（前进/后退可用性、当前 URL）就刷状态
    //（只刷当前标签，后台标签导航不碰前台工具栏）。
    notifyNavBar(view);
    // 历史记录：网址一变先记网址（单页应用跳转不走 onPageFinished，
    // 只靠它会漏记）；标题还没到，不带标题记，加载完 onPageFinished
    // 会把标题补上，已有标题不会被覆盖。
    recordHistory(view, url, false);
  }

  /**
   * 记历史：只记 http/https（BrowserHistory.record 里过滤），失败
   * 不影响页面。无痕标签不记（P1-2），也不触发会话保存（它的网址
   * 不进会话，见 BrowserActivity_Base.saveTabSession）。普通标签
   * 记完顺带通知 Activity 存会话（网址/标题变了，恢复时要用）。
   */
  private void recordHistory(WebView view, String url, boolean withTitle) {
    try {
      if (context instanceof BrowserActivity_Base) {
        BrowserActivity_Base activity = (BrowserActivity_Base) context;
        if (activity.isIncognitoWebView(view)) return;
        String title = null;
        if (withTitle && view != null) title = view.getTitle();
        BrowserHistory.record(context, title, url);
        activity.onTabNavigated(view);
        return;
      }
      String title = null;
      if (withTitle && view != null) title = view.getTitle();
      BrowserHistory.record(context, title, url);
    } catch (Throwable ignored) {
    }
  }

  /**
   * 通知浏览器 Activity 刷导航栏状态（后退/前进置灰、锁图标、✕/↻）。
   * 只在事件来自当前标签时刷，后台标签的页面事件不碰前台工具栏。
   */
  private void notifyNavBar(WebView view) {
    try {
      if (context instanceof BrowserActivity_Base) {
        BrowserActivity_Base activity = (BrowserActivity_Base) context;
        if (activity.isCurrentTabWebView(view)) {
          activity.refreshNavBar();
        }
      }
    } catch (Throwable ignored) {
    }
  }

  /**
   * 关标签时调：注销构造时注册的偏好监听，免得旧 Client 泄漏、
   * 还响应设置变化。AdBlock 子类覆盖它再注销自己那份。
   */
  public void dispose() {
    try {
      SettingsUtils.getPrefs(context)
              .unregisterOnSharedPreferenceChangeListener(this);
    } catch (Throwable ignored) {
    }
  }

  private void injectAntiWebdriver(WebView view) {
    try {
      if (view == null) return;
      view.evaluateJavascript(WebViewSettingsMgr.ANTI_WEBDRIVER_JS, null);
    } catch (Throwable ignored) {
    }
  }

  // fix42 去指纹：去掉 X-Requested-With 请求头（WebView 发请求时自带
  // 的 App 包名，是机器人检测的另一个记号）。
  //
  // WebView 没有开关能关掉这个头，唯一办法是在 shouldInterceptRequest
  // 里自己把请求重发一遍（不带这个头），再把响应还给 WebView。
  // 为了不破坏正常加载，只接手这一种请求，其余全部放回（返回 null）：
  // ① 主文档（isForMainFrame）——验证页、Cloudflare 挑战页都是主文档，
  //    子资源（图片/CSS/JS）不接手；② GET——POST 表单提交不动；
  // ③ http/https——about:/data: 不动。接手后任何一步出错都返回 null，
  //    等于没拦截，页面照常加载。
  // 注意：父类（WebViewClientGm / ScriptBrowserWebViewClientGm）没有
  // 重写 shouldInterceptRequest，这里是唯一的一处，不会打断脚本注入
  //（脚本注入在 onPageFinished 里，不走这里）。
  private static final String HEADER_X_REQUESTED_WITH = "X-Requested-With";

  @Override
  public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
    // Media3：先记下这个地址，嗅探视频地址（子资源也要记，视频一般都是子资源）。
    // 按 WebView 分键记，后台标签的地址不会混进当前标签的嗅探列表。
    try {
      if (request != null && request.getUrl() != null) {
        Media3Sniffer.note(view, request.getUrl().toString());
      }
    } catch (Throwable ignored) {
    }
    try {
      if (request == null) return null;
      if (!"GET".equalsIgnoreCase(request.getMethod())) return null;
      android.net.Uri uri = request.getUrl();
      if (uri == null) return null;
      String scheme = uri.getScheme();
      if (scheme == null
              || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
      // sniff-cdrm-js-fix2: cctv/cntv 的播放器多半在跨域 iframe
      // 里，主框架 evaluateJavascript 注不进去、postMessage 广播
      // 也要子框架先有 hook。所以 cctv/cntv 的 HTML 文档（主框架
      // + iframe）都接手重发，把 hook 写进 <head> 最前面，页面
      // 任何脚本跑之前 hook 就在。其他站仍只接手主文档。
      boolean cdrmDoc = isCctvHost(uri.getHost()) && isHtmlDocument(request);
      if (!request.isForMainFrame() && !cdrmDoc) return null;
      return fetchWithoutXRequestedWith(request, cdrmDoc);
    } catch (Throwable ignored) {
      return null;
    }
  }

  /**
   * 重发一次主文档 GET 请求（不带 X-Requested-With），把响应还给 WebView。
   * 成功返回 WebResourceResponse；任何失败返回 null（= 不拦截）。
   * 成功时不断开连接——流的读取权交给 WebView，读完它会关流。
   */
  private static boolean isCctvHost(String host) {
    if (host == null) return false;
    String h = host.toLowerCase(java.util.Locale.US);
    // fix2: tv.cctv.com is .com, player hosts may be .cn.
    return h.equals("cctv.com") || h.endsWith(".cctv.com")
        || h.equals("cctv.cn") || h.endsWith(".cctv.cn")
        || h.equals("cntv.com") || h.endsWith(".cntv.com")
        || h.equals("cntv.cn") || h.endsWith(".cntv.cn");
  }

  private static boolean isHtmlDocument(WebResourceRequest request) {
    try {
      Map<String, String> headers = request.getRequestHeaders();
      if (headers == null) return request.isForMainFrame();
      for (Map.Entry<String, String> e : headers.entrySet()) {
        if (e.getKey() == null || e.getValue() == null) continue;
        String k = e.getKey().toLowerCase(java.util.Locale.US);
        String v = e.getValue().toLowerCase(java.util.Locale.US);
        if (k.equals("accept") && v.contains("text/html")) return true;
        if (k.equals("sec-fetch-dest")
            && (v.contains("document") || v.contains("iframe"))) return true;
      }
    } catch (Throwable ignored) {}
    return request.isForMainFrame();
  }

  private WebResourceResponse fetchWithoutXRequestedWith(WebResourceRequest request) {
    return fetchWithoutXRequestedWith(request, false);
  }

  private WebResourceResponse fetchWithoutXRequestedWith(WebResourceRequest request,
      boolean injectCdrmHook) {
    HttpURLConnection conn = null;
    try {
      String urlStr = request.getUrl().toString();
      URL url = new URL(urlStr);
      conn = (HttpURLConnection) url.openConnection();
      conn.setInstanceFollowRedirects(true);
      conn.setRequestMethod("GET");
      conn.setConnectTimeout(15000);
      conn.setReadTimeout(30000);
      // 原请求头全抄过来，只摘掉 X-Requested-With；Accept-Encoding
      // 强制 identity——HttpURLConnection 不自动解 gzip，拿 gzip 回来
      // 会把乱码当页面还给 WebView。
      Map<String, String> headers = request.getRequestHeaders();
      if (headers != null) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
          if (e.getKey() == null) continue;
          if (HEADER_X_REQUESTED_WITH.equalsIgnoreCase(e.getKey())) continue;
          if ("Accept-Encoding".equalsIgnoreCase(e.getKey())) continue;
          conn.setRequestProperty(e.getKey(), e.getValue());
        }
      }
      conn.setRequestProperty("Accept-Encoding", "identity");
      // Cookie 从 CookieManager 拿（WebView 的请求头里不含 Cookie，
      // 它由 CookieManager 管；不带上会把登录态丢了）。
      String cookie = SpiderCookieBridge.getCookieHeader(urlStr);
      if (cookie != null && cookie.length() > 0) {
        conn.setRequestProperty("Cookie", cookie);
      }
      int code = conn.getResponseCode();
      // 非 2xx 就不接手，让 WebView 自己去拿（错误页等都原样）。
      if (code < 200 || code >= 300) {
        try { conn.disconnect(); } catch (Throwable ignored) {}
        return null;
      }
      // Set-Cookie 写回 CookieManager，双向同步。
      try {
        SpiderCookieBridge.applySetCookieHeaders(urlStr, conn.getHeaderFields());
      } catch (Throwable ignored) {
      }
      // Content-Type 拆成 mimeType + 编码；拿不到就按 html/utf-8 猜。
      String contentType = conn.getContentType();
      String mimeType = "text/html";
      String encoding = "utf-8";
      if (contentType != null && contentType.length() > 0) {
        String[] parts = contentType.split(";");
        if (parts.length > 0 && parts[0].trim().length() > 0) {
          mimeType = parts[0].trim();
        }
        for (int i = 1; i < parts.length; i++) {
          String p = parts[i].trim();
          if (p.toLowerCase().startsWith("charset=")) {
            String cs = p.substring(8).trim();
            if (cs.length() > 0) encoding = cs;
          }
        }
      }
      // 响应头透传（去掉逐跳头和 Content-Type/Content-Length，
      // 这两个由 mimeType/encoding/流本身表达）。
      Map<String, String> respHeaders = new HashMap<String, String>();
      Map<String, List<String>> fields = conn.getHeaderFields();
      if (fields != null) {
        for (Map.Entry<String, List<String>> e : fields.entrySet()) {
          String k = e.getKey();
          if (k == null) continue;
          String lk = k.toLowerCase();
          if (lk.equals("content-type") || lk.equals("content-length")
                  || lk.equals("transfer-encoding") || lk.equals("connection")
                  || lk.equals("keep-alive") || lk.equals("te")
                  || lk.equals("trailer") || lk.equals("proxy-connection")
                  || lk.equals("upgrade")) continue;
          List<String> vals = e.getValue();
          if (vals == null || vals.isEmpty()) continue;
          StringBuilder sb = new StringBuilder();
          for (int i = 0; i < vals.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(vals.get(i));
          }
          respHeaders.put(k, sb.toString());
        }
      }
      InputStream in = conn.getInputStream();
      if (injectCdrmHook && mimeType.toLowerCase(java.util.Locale.US).contains("html")) {
        // sniff-cdrm-js-fix2: inline hook 会被页面 CSP 挡掉，
        // 这类文档去掉 CSP 头（只 cctv/cntv HTML）。
        respHeaders.remove("Content-Security-Policy");
        respHeaders.remove("content-security-policy");
        respHeaders.remove("Content-Security-Policy-Report-Only");
        respHeaders.remove("content-security-policy-report-only");
        byte[] body = readAllCapped(in, 6 * 1024 * 1024);
        if (body != null) {
          byte[] injected = injectCdrmHookIntoHtml(body, encoding, urlStr);
          return new WebResourceResponse(mimeType, encoding, 200, "OK",
              respHeaders, new ByteArrayInputStream(injected));
        }
        // body 太大读不完：流已消费，只能把读到的部分还回去会截断
        // 页面，所以这种情况上面 readAllCapped 返回 null 前已读
        // 满上限——直接返回已读字节同样截断。实际 cctv 文档远小
        // 于上限，这里兜底返回空流让 WebView 显示错误而不是乱码。
        SpiderLog.log("sniff-cdrm-js diag html too big, no inject url-host="
            + request.getUrl().getHost());
        return new WebResourceResponse(mimeType, encoding, 200, "OK",
            respHeaders, new ByteArrayInputStream(new byte[0]));
      }
      // 注意：4 参数的 WebResourceResponse 构造器不存在，要用 6 参数版
      //（mimeType、encoding、状态码、原因短语、响应头、流）。
      return new WebResourceResponse(mimeType, encoding, 200, "OK", respHeaders, in);
    } catch (Throwable e) {
      if (conn != null) {
        try { conn.disconnect(); } catch (Throwable ignored) {}
      }
      return null;
    }
  }

  private static byte[] readAllCapped(InputStream in, int cap) {
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[16384];
      int n;
      while ((n = in.read(buf)) > 0) {
        out.write(buf, 0, n);
        if (out.size() > cap) return null;
      }
      return out.toByteArray();
    } catch (Throwable e) {
      return null;
    } finally {
      try { in.close(); } catch (Throwable ignored) {}
    }
  }

  /** sniff-cdrm-js-fix2: hook 写进 <head> 最前面（document-start）。 */
  private byte[] injectCdrmHookIntoHtml(byte[] body, String encoding, String urlStr) {
    try {
      String script = Media3Injector.getScriptSource(context);
      if (script == null || script.length() == 0) return body;
      String html = new String(body, encoding);
      String safe = script.replace("</script", "<\\/script");
      String tag = "<script>try{window.__wm3Src="
          + org.json.JSONObject.quote(script) + ";}catch(e){}"
          + safe + "</script>";
      String lower = html.toLowerCase(java.util.Locale.US);
      int head = lower.indexOf("<head");
      int insertAt = -1;
      if (head >= 0) {
        int gt = html.indexOf('>', head);
        if (gt >= 0) insertAt = gt + 1;
      }
      if (insertAt < 0) {
        int firstScript = lower.indexOf("<script");
        insertAt = firstScript >= 0 ? firstScript : 0;
      }
      String out = html.substring(0, insertAt) + tag + html.substring(insertAt);
      SpiderLog.log("sniff-cdrm-js diag html hook injected host="
          + android.net.Uri.parse(urlStr).getHost()
          + " at=" + insertAt + " bytes=" + body.length);
      return out.getBytes(encoding);
    } catch (Throwable e) {
      SpiderLog.log("sniff-cdrm-js diag html inject fail " + e);
      return body;
    }
  }

  @Override
  public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
    if (context.getString(R.string.pref_run_at_document_end_implementation_key).equals(key)) {
      updateRunAtDocumentEndImplementation();
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Media3: hand every page's <video> over to the native player
  // （onPageStarted/onPageFinished/shouldInterceptRequest(WebResourceRequest)
  //  已和上面的去指纹版合并，只留这里的 String 版——老版 WebView 调它嗅探地址。）
  // ---------------------------------------------------------------------------------------------

  @Override
  public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
    Media3Sniffer.note(view, url);
    return super.shouldInterceptRequest(view, url);
  }

  // ---------------------------------------------------------------------------------------------
  // Media3: a link that points straight at a stream/file would leave the WebView on a blank
  // page (video sites do this a lot). Play it natively instead.
  // ---------------------------------------------------------------------------------------------

  @Override
  public boolean shouldOverrideUrlLoading(WebView view, String url) {
    if (interceptPluginInstall(url)) return true;
    if (handOffNavigation(view, url)) return true;
    return super.shouldOverrideUrlLoading(view, url);
  }

  @Override
  public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
    if (request != null && request.getUrl() != null) {
      if (interceptPluginInstall(request.getUrl().toString())) return true;
      if (handOffNavigation(view, request.getUrl().toString())) return true;
    }
    return super.shouldOverrideUrlLoading(view, request);
  }


  // browser-plugin-fix3：.user.js 链接拦截弹安装确认（名称/版本/匹配/权限），
  // 不再走父类无确认直接入库。带查询串的安装链接也认。
  private boolean interceptPluginInstall(String url) {
    if (url == null) return false;
    String lower = url.toLowerCase(java.util.Locale.US);
    int cut = lower.indexOf('?');
    if (cut < 0) cut = lower.indexOf('#');
    String path = cut >= 0 ? lower.substring(0, cut) : lower;
    if (!path.endsWith(".user.js")) return false;
    if (!(context instanceof BrowserActivity_Base)) return false;
    BrowserPlugins.installFromUrl((BrowserActivity_Base) context, url);
    return true;
  }

  // browser-plugin-fix3：插件库详情页注入醒目安装按钮，复用 .user.js 拦截确认。
  private void injectPluginLibraryInstallButton(WebView view, String url) {
    try {
      if (view == null || url == null) return;
      String lower = url.toLowerCase(java.util.Locale.US);
      if (!lower.contains("greasyfork.org") && !lower.contains("openuserjs.org")) return;
      String js = "(function(){"
          + "if(document.getElementById('wm-plugin-install'))return;"
          + "var a=document.querySelector('a[href$=\".user.js\"],a[href*=\".user.js?\"]');"
          + "if(!a)return;"
          + "var b=document.createElement('a');"
          + "b.id='wm-plugin-install';b.href=a.href;"
          + "b.textContent='安装此插件';"
          + "b.style.cssText='position:fixed;right:16px;bottom:72px;z-index:99999;"
          + "background:#1a73e8;color:#fff;padding:12px 20px;border-radius:24px;"
          + "font-size:16px;text-decoration:none;box-shadow:0 2px 8px rgba(0,0,0,.35)';"
          + "document.body.appendChild(b);"
          + "})()";
      view.evaluateJavascript(js, null);
    } catch (Throwable ignored) {}
  }

  private boolean handOffNavigation(WebView view, String url) {
    if (url == null || url.isEmpty()) return false;

    try {
      if (!(context instanceof android.app.Activity)) return false;
      if (!SettingsUtils.isMedia3Enabled(context)) return false;
      // 多标签：后台标签跳到媒体直链不抢前台播放器，让它自己加载；
      // 切过去后用户可从嗅探列表播。
      if ((context instanceof BrowserActivity_Base)
              && !((BrowserActivity_Base) context).isCurrentTabWebView(view)) {
        return false;
      }
    } catch (Exception e) {
      return false;
    }

    String lower = url.toLowerCase(java.util.Locale.US);
    int cut = lower.indexOf('?');
    if (cut < 0) cut = lower.indexOf('#');
    String path = (cut < 0) ? lower : lower.substring(0, cut);

    boolean manifest = path.endsWith(".m3u8") || path.endsWith(".mpd");
    boolean file = path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")
      || path.endsWith(".flv") || path.endsWith(".m4v") || path.endsWith(".mov");

    // a page URL never ends like this; only media links are taken over
    if (!manifest && !file) return false;

    String ua = null;
    String page = null;
    String cookie = null;
    try { ua = view.getSettings().getUserAgentString(); } catch (Exception ignored) {}
    try { page = view.getUrl(); } catch (Exception ignored) {}
    try { cookie = android.webkit.CookieManager.getInstance().getCookie(url); } catch (Exception ignored) {}

    return Media3Launcher.launch((android.app.Activity) context, url, page, ua, cookie);
  }

  @Override
  public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
    // 多标签：后台标签的证书错误直接取消，不在前台弹窗——免得用户
    // 对着别的标签的证书误点“继续”。切过去刷新会再按设置弹询问。
    if ((context instanceof BrowserActivity_Base)
            && !((BrowserActivity_Base) context).isCurrentTabWebView(view)) {
      handler.cancel();
      return;
    }

    String behavior = SettingsUtils.getBadSslPageloadBehavior(context);

    if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_ask)))
      askBadSslPageloadBehavior(handler, error);
    else if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_proceed)))
      handler.proceed();
    else if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_cancel)))
      handler.cancel();
    else
      handler.cancel();
  }

  private void askBadSslPageloadBehavior(SslErrorHandler handler, SslError error) {
    AlertDialog.Builder builder = new AlertDialog.Builder(context);

    StringBuilder sb = new StringBuilder();

    int error_code = error.getPrimaryError();
    switch(error_code) {
      case SslError.SSL_DATE_INVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_date_invalid));
        break;
      case SslError.SSL_EXPIRED:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_expired));
        break;
      case SslError.SSL_IDMISMATCH:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_idmismatch));
        break;
      case SslError.SSL_INVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_invalid));
        break;
      case SslError.SSL_NOTYETVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_notyetvalid));
        break;
      case SslError.SSL_UNTRUSTED:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_untrusted));
        break;
    }

    if (Build.VERSION.SDK_INT >= 14) {
      String url = error.getUrl();

      if ((url != null) && !url.isEmpty()) {
        if (sb.length() > 0) {
          sb.append("\n\n");
        }

        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_label_url));
        sb.append("\n");
        sb.append(url);
      }
    }

    if (sb.length() > 0) {
      builder.setMessage(sb.toString());
    }

    builder
      .setTitle(
        R.string.alertdialog_badssl_pageloadbehavior_title
      )
      .setPositiveButton(
        R.string.alertdialog_badssl_pageloadbehavior_label_button_positive,
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            handler.proceed();
          }
        }
      )
      .setNegativeButton(
        R.string.alertdialog_badssl_pageloadbehavior_label_button_negative,
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            handler.cancel();
          }
        }
      )
      .show();
  }
}
