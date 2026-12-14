package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.WmScriptBrowserWebViewClient_Base;
import com.github.warren_bank.webmonkey.settings.AdBlockSettingsUtils;
import com.github.warren_bank.webmonkey.settings.SettingsUtils;
import com.github.warren_bank.webmonkey.util.AdBlockListHelper;

import at.pardus.android.webview.gm.run.WebViewGm;
import at.pardus.android.webview.gm.store.ScriptStore;
import at.pardus.android.webview.gm.store.ui.ScriptBrowser;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.TextUtils;
import android.webkit.WebView;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;

public class WmScriptBrowserWebViewClient_AdBlock extends WmScriptBrowserWebViewClient_Base {
  private boolean isEnabled;
  private boolean isPopulatingHosts;
  private boolean shouldRepopulateHosts;
  private TreeMap<String, Object> blockedHosts;
  // 白名单快照（P2-1）：逐请求判定只查内存集合，偏好变了由
  // 下面的监听刷新，免得每个子资源都读偏好解析 JSON。
  private volatile java.util.Set<String> whitelistHosts;
  // 当前页面主机（onPageStarted 在主线程记，拦截判定在后台线程
  // 读；不在后台线程调 view.getUrl()，WebView 方法要求主线程）。
  private volatile String pageHost;
  private volatile boolean tgAdFirstLogged;
  private SharedPreferences.OnSharedPreferenceChangeListener prefsChangeListener;

  public WmScriptBrowserWebViewClient_AdBlock(Context context, WebViewGm webView) throws Exception {
    this(
      context,
      (ScriptBrowser.ScriptBrowserWebViewClientGm) webView.getWebViewClient()
    );
  }

  public WmScriptBrowserWebViewClient_AdBlock(Context context, ScriptBrowser.ScriptBrowserWebViewClientGm webViewClient) {
    this(
      context,
      webViewClient.getScriptStore(),
      webViewClient.getJsBridgeName(),
      webViewClient.getSecret(),
      webViewClient.getScriptBrowser()
    );
  }

  public WmScriptBrowserWebViewClient_AdBlock(Context context, ScriptStore scriptStore, String jsBridgeName, String secret, ScriptBrowser scriptBrowser) {
    super(context, scriptStore, jsBridgeName, secret, scriptBrowser);

    updateIsEnabled(context);
    updateBlockedHosts(context);
    whitelistHosts = SettingsUtils.getAdBlockWhitelist(context);
    addPreferenceChangeListener(context);
  }

  @Override
  public void onPageStarted(WebView view, String url,
                            android.graphics.Bitmap favicon) {
    try {
      String host = (url == null) ? null : Uri.parse(url).getHost();
      pageHost = (host == null) ? null
              : host.toLowerCase(java.util.Locale.US).trim();
    } catch (Throwable ignored) {
      pageHost = null;
    }
    super.onPageStarted(view, url, favicon);
  }

  // P2-1 修 fix42 绕过：以前这里只嗅探 + 拦截、从不调 super，
  // 基类主文档去 X-Requested-With 重发（fix42）在带广告拦截的包
  // 里整条被绕过。现在顺序是：先判拦截（带放行保护，见
  // shouldBlockRequest），拦下的返回空响应；没拦的全部走 super
  // ——嗅探 note 和主文档重发都在基类里，一次不漏、不重复记。
  // 主文档永远不拦：那是用户主动打开的页面（视频站播放页域名
  // 也可能在拦截列表里），拦了整页空白；且主文档要走 fix42
  // 重发链。广告/追踪都是子资源，拦子资源足够。
  @Override
  public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
    // 老签名没有 isForMainFrame 信息（minSdk 26 实际走下面的新
    // 签名，这里是兜底）：照样判拦截，放行保护在判定里。
    WebResourceResponse blocked = shouldBlockRequest(view, url);
    if (blocked != null) {
      Media3Sniffer.note(view, url);
      return blocked;
    }
    return super.shouldInterceptRequest(view, url);
  }

  @Override
  public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
    // browser-tg-chan-fix18: this AdBlock client is the active one
    // in the withAdBlock flavor; first entry must log.
    // browser-tg-chan-fix20: TG only, once per client; non-TG
    // first requests no longer log (abc spam).
    if (!tgAdFirstLogged && request != null && request.getUrl() != null
        && request.getUrl().getHost() != null
        && (request.getUrl().getHost().equals("telegram.org")
            || request.getUrl().getHost().endsWith(".telegram.org"))) {
      tgAdFirstLogged = true;
      try {
        com.github.warren_bank.webmonkey.spider.SpiderLog.logSync(
          "browser-tg-chan-fix20 adblock-req-first host="
          + request.getUrl().getHost()
          + " main=" + request.isForMainFrame());
      } catch (Throwable ignored) {}
    }
    if (request != null && !request.isForMainFrame()
            && request.getUrl() != null) {
      String url = request.getUrl().toString();
      WebResourceResponse blocked = shouldBlockRequest(view, url);
      if (blocked != null) {
        Media3Sniffer.note(view, url);
        return blocked;
      }
    }
    return super.shouldInterceptRequest(view, request);
  }

  /** 关标签时调：注销自己的偏好监听，再走父类的注销。 */
  @Override
  public void dispose() {
    try {
      if (prefsChangeListener != null) {
        SettingsUtils.getPrefs(context)
                .unregisterOnSharedPreferenceChangeListener(prefsChangeListener);
        prefsChangeListener = null;
      }
    } catch (Throwable ignored) {
    }
    super.dispose();
  }

  private void updateIsEnabled(Context context) {
    isEnabled = AdBlockSettingsUtils.getEnableAdBlockPreference(context);
  }

  private void updateBlockedHosts(Context context) {
    if (isPopulatingHosts) {
      shouldRepopulateHosts = true;
      return;
    }

    if (isEnabled) {
      // don't perform networking on main thread
      new Thread(new Runnable(){
        @Override
        public void run(){
          isPopulatingHosts = true;
          populateBlockedHosts(context);
          isPopulatingHosts = false;
        }
      }).start();
    }
    else {
      blockedHosts = null;
    }
  }

  private void populateBlockedHosts(Context context) {
    try {
      InputStream is = AdBlockListHelper.open(context);
      if (is == null) throw new Exception();

      BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
      String line;

      blockedHosts = new TreeMap<String, Object>();

      while (isEnabled && !shouldRepopulateHosts && ((line = br.readLine()) != null)) {
        line = line.toLowerCase().trim();

        if (!line.isEmpty() && !line.startsWith("#")) {
          blockedHosts.put(line, null);
        }
      }
    }
    catch (Exception e) {
      blockedHosts = null;
    }

    if (!isEnabled) {
      blockedHosts = null;
      return;
    }

    if (shouldRepopulateHosts) {
      shouldRepopulateHosts = false;
      populateBlockedHosts(context);
      return;
    }
  }

  private void addPreferenceChangeListener(Context context) {
    // https://stackoverflow.com/a/3104265
    prefsChangeListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
      public void onSharedPreferenceChanged (SharedPreferences sharedPreferences, String key) {
        if (key.equals(AdBlockSettingsUtils.getEnableAdBlockPreferenceKey(context))) {
          updateIsEnabled(context);
          updateBlockedHosts(context);
          return;
        }
        if (key.equals(AdBlockSettingsUtils.getCustomAdBlockListUrlKey(context))) {
          AdBlockListHelper.delete(context);
          updateBlockedHosts(context);
          return;
        }
        if (key.equals(AdBlockSettingsUtils.getCustomAdBlockListUpdateIntervalDaysKey(context))) {
          updateBlockedHosts(context);
          return;
        }
        if (key.equals(context.getString(
                com.github.warren_bank.webmonkey.R.string.pref_adblock_whitelist_key))) {
          whitelistHosts = SettingsUtils.getAdBlockWhitelist(context);
          return;
        }
      }
    };

    SharedPreferences prefs = SettingsUtils.getPrefs(context);
    prefs.registerOnSharedPreferenceChangeListener(prefsChangeListener);
  }

  private boolean isHostBlocked(String host) {
    if (!isEnabled || isPopulatingHosts || (blockedHosts == null)) return false;
    if (host == null || host.length() == 0) return false;

    try {
      List<String> domains = Arrays.asList(host.split("\\."));
      String domain;

      while (domains.size() > 1) {
        domain = TextUtils.join(".", domains);
        if (blockedHosts.containsKey(domain)) {
          return true;
        }
        domains = domains.subList(1, domains.size());
      }
    }
    catch(Exception e) {}
    return false;
  }

  // 媒体文件后缀：播放链路绝不误拦。视频站 CDN 域名偶尔会进
  // 广告列表，m3u8/mp4 等一旦被拦就是播不了（播放是头等问题），
  // 这类地址无条件放行，嗅探照常记。
  private static final String[] MEDIA_EXTENSIONS = {
          ".m3u8", ".mpd", ".mp4", ".webm", ".mkv", ".flv", ".m4v",
          ".mov", ".mp3", ".m4a", ".aac", ".ts"
  };

  private static boolean isMediaUrl(String url) {
    if (url == null) return false;
    String lower = url.toLowerCase(java.util.Locale.US);
    int cut = lower.indexOf('?');
    if (cut < 0) cut = lower.indexOf('#');
    String path = (cut < 0) ? lower : lower.substring(0, cut);
    for (String ext : MEDIA_EXTENSIONS) {
      if (path.endsWith(ext)) return true;
    }
    return false;
  }

  /**
   * 判一个子资源要不要拦。放行保护（拿不准就放行）：
   * ① 媒体文件不拦（保播放）；② 页面自身主机（含子域）的资源
   * 不拦——站自己域名在列表里时不把整站打残，第三方广告/追踪
   * 照拦；③ 白名单站（菜单“本站不拦截广告”）整页不拦，
   * 资源主机本身在白名单也不拦。其余主机在拦截列表里才拦。
   */
  private WebResourceResponse shouldBlockRequest(WebView view, String url) {
    try {
      if (!isEnabled || isPopulatingHosts || (blockedHosts == null)) return null;
      if (url == null || isMediaUrl(url)) return null;

      Uri uri = Uri.parse(url);
      String host = uri.getHost();
      if (host == null || host.length() == 0) return null;
      host = host.toLowerCase(java.util.Locale.US).trim();

      String page = pageHost;
      if (page != null && page.length() > 0) {
        if (host.equals(page) || host.endsWith("." + page)) {
          return null;
        }
        if (isWhitelisted(page)) {
          return null;
        }
      }
      if (isWhitelisted(host)) {
        return null;
      }

      if (isHostBlocked(host)) {
        ByteArrayInputStream EMPTY = new ByteArrayInputStream("".getBytes());
        return new WebResourceResponse("text/plain", "utf-8", EMPTY);
      }
    } catch (Throwable ignored) {
    }
    return null;
  }

  /** 主机在白名单快照里（逐级父域匹配，同 SettingsUtils 判定）。 */
  private boolean isWhitelisted(String host) {
    java.util.Set<String> hosts = whitelistHosts;
    if (hosts == null || hosts.isEmpty()
            || host == null || host.length() == 0) return false;
    for (String entry : hosts) {
      if (host.equals(entry) || host.endsWith("." + entry)) return true;
    }
    return false;
  }
}
