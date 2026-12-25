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
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;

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
    // browser-tg-chan-fix18: record page host here (main thread);
    // intercept runs on IO thread and must not call view.getUrl().
    try { tgPageHost = android.net.Uri.parse(url).getHost(); }
    catch (Throwable ignored) { tgPageHost = null; }
    applyPluginIncognitoGate(view);
    applyTgDesktopUa(view, url, "page-started");
    // browser-tg-chan-fix20: entering TG closes other tabs.
    try {
      if (context instanceof BrowserActivity_Base) {
        ((BrowserActivity_Base) context).onTgPageStarted(view, url);
      }
    } catch (Throwable ignored) {}
    super.onPageStarted(view, url, favicon);
    // 浏览器嗅探列表：进新页就清空本标签的，列表里只留当前页抓到的
    // 地址（按 WebView 分键，后台标签进新页不会清掉当前标签的列表）。
    try {
      Media3Sniffer.clear(view);
    } catch (Throwable ignored) {
    }
    // browser-tg-minimal-fix27: TG 页极简模式。132KB 全量注入脚本
    // 每页注 3 次 + 反 webdriver + 主文档重发，对 webk 重页面太重，
    // 渲染进程约 11 秒被系统回收循环。TG 只注一小段（禁 SW +
    // 关动画），不注全量嗅探、不注反 webdriver；先验证回收是否
    // 断掉，稳定后再把点击嗅探小脚本加回来。
    if (isTelegramHost(hostOf(url))) {
      injectTgMinimal(view);
      notifyNavBar(view);
      return;
    }
    // cctv-page-ab: skip all inject on cctv, webpage descramble test
    if (isCctvUrl(url)) { Media3Injector.injectCdrm(view); notifyNavBar(view); return; }
    if (url != null && (url.contains(":2593") || url.contains(":2595") || url.contains(":2577"))) { notifyNavBar(view); return; }
    injectAntiWebdriver(view);
    // Media3：早注视频拦截脚本，免得页面自己的脚本先抢 play()。
    // sniff-cdrm-js-fix2: 同步注 + 400ms 再注，document 还没建好
    // 时第一次会丢，第二次补上（脚本幂等）。
    // browser-tg-crash-fix1: 注入异常隔离，注不上只记日志，
    // 绝不拖垮页面加载（TG 重页面闪退排查）。
    try {
      Media3Injector.inject(view);
      Media3Injector.inject(view, 400);
    } catch (Throwable e) {
      SpiderLog.logSync("browser-tg-crash-fix1 inject started fail host="
          + hostOf(url) + " err=" + e);
    }
    // 导航栏：新页开始加载，刷后退/前进置灰和锁图标（只刷当前标签）。
    notifyNavBar(view);
  }

  @Override
  public void onPageFinished(WebView view, String url) {
    applyPluginIncognitoGate(view);
    super.onPageFinished(view, url);
    // browser-tg-minimal-fix27: TG 页不注全量脚本/反 webdriver。
    if (isTelegramHost(hostOf(url))) {
      injectTgMinimal(view);
      notifyNavBar(view);
      recordHistory(view, url, true);
      return;
    }
    if (!isCctvUrl(url)) injectAntiWebdriver(view);
    // sniff-cdrm-js-fix3: cctv/cntv 只在 onPageStarted 注 hook，
    // 加载完不再注，免得打扰页面自己的播放器；其他站照旧。
    if (!isCctvUrl(url) && !(url != null && (url.contains(":2593") || url.contains(":2595") || url.contains(":2577")))) {
      try {
        Media3Injector.inject(view, 150);
      } catch (Throwable e) {
        SpiderLog.logSync("browser-tg-crash-fix1 inject finished fail host="
            + hostOf(url) + " err=" + e);
      }
    }
    // 导航栏：页面加载完，刷后退/前进置灰和锁图标（只刷当前标签）。
    notifyNavBar(view);
    // 历史记录：页面加载完记一条，标题这时一般已经到了。
    recordHistory(view, url, true);
    injectPluginLibraryInstallButton(view, url);
  }

  /**
   * browser-tg-crash-fix1: WebView 渲染进程崩溃/被系统回收
   * （TG 这类重页面内存吃紧时常见）。不重写这个回调，系统
   * 默认直接杀掉整个应用——用户看到的就是进 TG 闪退、日志
   * 只剩启动行。返回 true 表示我们自己处理：记内容证据日志
   * 后交 Activity 重建标签恢复原址，应用不退。
   */
  @Override
  public boolean onRenderProcessGone(WebView view,
      RenderProcessGoneDetail detail) {
    boolean didCrash = false;
    try { didCrash = detail != null && detail.didCrash(); }
    catch (Throwable ignored) {}
    String url = null;
    try { url = view.getUrl(); } catch (Throwable ignored) {}
    SpiderLog.logSync("browser-tg-crash-fix1 render gone didCrash="
        + didCrash + " host=" + hostOf(url));
    try {
      if (context instanceof BrowserActivity_Base) {
        ((BrowserActivity_Base) context).handleRenderProcessGone(view, didCrash);
      }
    } catch (Throwable e) {
      SpiderLog.logSync("browser-tg-crash-fix1 render recover fail err=" + e);
    }
    return true;
  }

  private static String hostOf(String url) {
    try {
      if (url == null) return "null";
      String host = android.net.Uri.parse(url).getHost();
      return host == null ? url.split(":")[0] : host;
    } catch (Throwable ignored) {
      return "?";
    }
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

  // browser-tg-minimal-fix27: TG 极简注入（禁 SW 注册 + 注销已有
  // SW + 关 CSS 动画），几百字节，不带全量嗅探逻辑。
  // browser-tg-sniff-fix28: 极简模式已验证不回收，加小嗅探：
  // 点击记意图（标题/消息），hook fetch/XHR + 点击后 30 秒扫
  // performance 资源找 /stream/ /hls_stream/，找到就 notify
  // （直达开时 play）。relay 取流由 TgStreamRelay 自己注入
  // fetch，不依赖全量脚本。脚本约 2KB，不轮询常驻。
  private void injectTgMinimal(WebView view) {
    try {
      if (view == null) return;
      view.evaluateJavascript(TG_MINIMAL_JS, null);
      SpiderLog.logSync("browser-tg-sniff-fix28 tg-sniff host="
          + tgPageHost);
    } catch (Throwable ignored) {}
  }

  private static final String TG_MINIMAL_JS =
      "(function(){try{if(window.__wmTgMin)return;window.__wmTgMin=1;var s=document.createElement"
      + "('style');s.textContent='*{animation:none!important;transition:none!important}';(document."
      + "head||document.documentElement).appendChild(s);var api=window.WebMonkeyMedia3;var intent={"
      + "at:0,title:'',desc:''};var sent={};function isStream(u){return typeof u==='string'&&(u.ind"
      + "exOf('/stream/')>=0||u.indexOf('/hls_stream/')>=0)}function fire(u){try{if(!api||!isStream"
      + "(u))return;u=new URL(u,location.href).href;if(Date.now()-intent.at>180000||intent.done)return;if(intent.old&&intent.old[u]&&u!==intent.target)return;try{var _idm=decodeURIComponent(u).match(/(?:id|docId)[^0-9]*(\\d{6,})/);var _uid=_idm?_idm[1]:'';var _vs0=document.querySelectorAll('video');for(var _z=0;_z<_vs0.length;_z++){var _s0=_vs0[_z].currentSrc||_vs0[_z].src||'';if(!isStream(_s0))continue;var _id0=decodeURIComponent(_s0).match(/(?:id|docId)[^0-9]*(\\d{6,})/);if(_uid&&_id0&&_id0[1]===_uid&&intent.dur>0&&isFinite(_vs0[_z].duration)&&Math.abs(_vs0[_z].duration-intent.dur)>2&&!_vs0[_z].closest('[class*=\"media-viewer\"],[class*=\"MediaViewer\"]'))return}}catch(e){}try{var _idm=decodeURIComponent(u).match(/(?:id|docId)[^0-9]*(\\d{6,})/);var _uid=_idm?_idm[1]:'';var _vs0=document.querySelectorAll('video');for(var _z=0;_z<_vs0.length;_z++){var _s0=_vs0[_z].currentSrc||_vs0[_z].src||'';if(!isStream(_s0))continue;var _id0=decodeURIComponent(_s0).match(/(?:id|docId)[^0-9]*(\\d{6,})/);if(_uid&&_id0&&_id0[1]===_uid&&intent.dur>0&&isFinite(_vs0[_z].duration)&&Math.abs(_vs0[_z].duration-intent.dur)>2&&!_vs0[_z].closest('[class*=\"media-viewer\"],[class*=\"MediaViewer\"]'))return}}catch(e){}var _ok=(u===intent.target);if(!_ok){try{var _vs2=document.querySelectorAll('video');for(var _k=0;_k<_vs2.length;_k++){var _s2=_vs2[_k].currentSrc||_vs2[_k].src||'';if(!isStream(_s2))continue;if(new URL(_s2,location.href).href!==u)continue;var _vw=_vs2[_k].closest('[class*=\"media-viewer\"],[class*=\"MediaViewer\"]');var _mm=_vs2[_k].closest('[data-mid]');if(_vw||(_mm&&intent.mid&&_mm.getAttribute('data-mid')===intent.mid)){_ok=true;break}}}catch(e){}}if(!_ok&&intent.dur>0){try{var _vs3=document.querySelectorAll('video');for(var _m=0;_m<_vs3.length;_m++){var _vw3=_vs3[_m].closest('[class*=\"media-viewer\"],[class*=\"MediaViewer\"]');if(_vw3&&_vs3[_m].duration&&Math.abs(_vs3[_m].duration-intent.dur)<2){_ok=true;break}}}catch(e){}}if(!_ok)return;if(u.indexOf('/hls_stream/')>=0&&!intent.force){if(!intent.hlsWait){intent.hlsWait=1;var _hu=u;setTimeout(function(){if(!intent.done){intent.force=1;fire(_hu)}},8000)}return}intent.done=1;if(sent[u"
      + "]&&Date.now()-sent[u]<60000)return;sent[u]=Date.now();var payload={url:u,page:location.hre"
      + "f,tg:1,title:intent.title||document.title||'',desc:intent.desc||'',poster:intent.poster||'"
      + "',\neps:(intent.album?intent.album.tiles.map(function(t,i){return{url:'',mid:intent.album.d"
      + "up?'':t.mid,title:intent.title,desc:intent.desc,ord:i};}):[]),\ncurOrd:intent.album?intent."
      + "album.tap:-1,\ncurMid:(intent.album&&intent.album.tap>=0&&!intent.album.dup)?intent.album.t"
      + "iles[intent.album.tap].mid:'',ua:navigator.userAgent,cookie:document.cookie||''};var direc"
      + "t=false;try{direct=api.directPlay&&api.directPlay()}catch(e){}var r=direct&&api.play?api.p"
      + "lay(JSON.stringify(payload)):api.notify(JSON.stringify(payload));console.log('browser-tg-s"
      + "niff-fix28 tg-sniff fire direct='+direct+' r='+r+' url='+u.slice(0,120));}catch(e){}}funct"
      + "ion cleanText(t, cap) {\n  return String(t || '').replace(/\\s+/g, ' ').trim().slice(0, cap "
      + "|| 800);\n}\n// sniff-intro-fix2: borrow TG catalog parsing (main.go/media.go):\n// title cle"
      + "anup, episode range, intro fields, hashtag filtering.\nfunction cnNum(t) {\n  if (/^\\d+$/.te"
      + "st(t)) return parseInt(t, 10);\n  var d = {'零':0,'〇':0,'一':1,'二':2,'三':3,'四':4,'五':5,'六':6,"
      + "'七':7,'八':8,'九':9};\n  var n = 0, cur = 0;\n  for (var i = 0; i < t.length; i++) {\n    var c"
      + " = t[i];\n    if (d[c] !== undefined) cur = d[c];\n    else if (c === '十') { n += (cur || 1)"
      + " * 10; cur = 0; }\n    else if (c === '百') { n += (cur || 1) * 100; cur = 0; }\n  }\n  return"
      + " n + cur;\n}\nfunction epLabel(text) {\n  var m = text.match(/[【\\[]\\s*第\\s*([\\d一二三四五六七八九十百零〇]+"
      + ")\\s*[集话話]\\s*[】\\]]/)\n    || text.match(/第\\s*([\\d一二三四五六七八九十百零〇]+)\\s*[集话話]/);\n  if (m) { var "
      + "n = cnNum(m[1]); if (n > 0) return '第' + n + '集'; }\n  m = text.match(/S\\s*\\d+\\s*E\\s*(\\d+)/"
      + "i);\n  if (m) return '第' + parseInt(m[1], 10) + '集';\n  m = text.match(/(\\d{1,3})\\s*[-~到至]\\s"
      + "*(\\d{1,3})\\s*(?:[集话話]|合集|全集)/);\n  if (m) return '第' + m[1] + '-' + m[2] + '集';\n  if (text."
      + "indexOf('上集') >= 0) return '上集';\n  if (text.indexOf('下集') >= 0) return '下集';\n  return '';\n"
      + "}\nfunction cleanTitle(t) {\n  t = cleanText(t, 160).replace(/^【[^】]*】\\s*/, '');\n  var idx ="
      + " t.indexOf('#');\n  if (idx > 0) t = t.slice(0, idx).replace(/[_\\-,，、\\s]+$/, '');\n  t = t.r"
      + "eplace(/第\\s*([\\d一二三四五六七八九十百零〇]+)\\s*([集话話])/g, '第$1$2');\n  return t.trim();\n}\nfunction extr"
      + "actField(text, keys) {\n  var stop = '片名|名称|标题|剧名|又名|主演|演员|导演|监制|类型|地区|国家|语言|年份|年代|简介|剧情简介|"
      + "剧情介绍|内容简介|介绍|剧情';\n  var re = new RegExp('(?:^|\\\\n|。|；|;)\\\\s*(?:' + keys + ')(?:[:：\\\\s]+|讲述"
      + "了|叙述了|讲述|叙述)?\\\\s*([\\\\s\\\\S]+)$');\n  var m = text.match(re);\n  if (!m) return '';\n  var res "
      + "= m[1];\n  var sm = res.match(new RegExp('\\\\n\\\\s*(?:' + stop + ')\\\\s*[:：]|\\\\n\\\\s*#|\\\\n\\\\s*【"
      + "'));\n  if (sm) res = res.slice(0, sm.index);\n  return cleanText(res.split('\\n#')[0], 500);"
      + "\n}\n// sniff-tags-fix1: hashtags are taken ONLY from tagText,\n// which callers set to the c"
      + "urrent video message (TG) or\n// the page's own meta (web). Text found by searching other\n/"
      + "/ messages passes tagText='' so no foreign tags are shown;\n// no current-message tags = no"
      + " tag line at all.\nfunction parseCatalog(raw, fallbackTitle, tagText) {\n  var text = String"
      + "(raw || '').slice(0, 4000);\n  var title = '';\n  var m = text.match(/(?:片名|名称|标题|剧名)\\s*[:：]"
      + "\\s*([^\\n]+)/);\n  if (m) title = cleanTitle(m[1].replace(/#/g, ''));\n  if (!title) { m = te"
      + "xt.match(/《([^》]{1,60})》/); if (m) title = cleanTitle(m[1]); }\n  if (!title) {\n    var lin"
      + "es = text.split('\\n');\n    for (var i = 0; i < lines.length && i < 4; i++) {\n      var lin"
      + "e = lines[i].trim();\n      if (!line || line.length < 2 || line[0] === '@' || /^(主演|导演|类型|地区|语言|年份|简介)\\s*[:：]"
      + "/.test(line)) continue;\n      var tm = line.match(/^(?:AI短剧|AI漫剧|短剧|电影|电视剧|剧集|纪录片|影视)\\s*[:"
      + "：]\\s*(.+)$/);\n      title = cleanTitle(tm ? tm[1] : line.replace(/#\\S+/g, ''));\n      // s"
      + "niff-intro-fast-fix1: a bare duration line\n      // (2:02:42 screenshot) is not a title.\n "
      + "     if (/^\\d{1,2}:\\d{2}(:\\d{2})?$/.test(title)) title = '';\n      if (title && title.leng"
      + "th <= 60 && !/https?:|t\\.me\\/|telegram/i.test(title)) break;\n      title = '';\n    }\n  }\n "
      + " if (!title || /^\\d+$/.test(title)) title = cleanTitle(fallbackTitle || '');\n  var ep = ep"
      + "Label(title) || epLabel(text.slice(0, 300));\n  if (ep && title.indexOf(ep) < 0) title = ti"
      + "tle ? title + ' ' + ep : ep;\n  var plot = extractField(text, '简介|剧情简介|剧情介绍|内容简介|介绍|剧情');\n "
      + " if (!plot && text) {\n    var valid = [];\n    text.split('\\n').forEach(function(l) {\n     "
      + " l = cleanText(l.replace(/#\\S+/g, ''), 500);\n      if (l) valid.push(l);\n    });\n    plot "
      + "= valid.length > 1 ? valid.slice(1).join(' ') : (valid[0] || '');\n  }\n  var deny = /计划|创作者"
      + "|共创|抖音|即梦|热门|推荐|全集|合集|剧集|电影|短剧|创作|成长|造梦/;\n  var tags = [], seen = {};\n  var tagRe = /#([^\\"
      + "s#\\n]+)/g, tg;\n  var tagSrc = (tagText == null ? text : String(tagText || ''));\n  while (("
      + "tg = tagRe.exec(tagSrc)) && tags.length < 8) {\n    var tag = tg[1].replace(/[_\\-,，、;；.。!！?"
      + "？]+$/, '');\n    if (tag && !seen[tag] && !deny.test(tag) && !/^\\d+$/.test(tag)) { seen[tag"
      + "] = 1; tags.push(tag); }\n  }\n  // explicit tag line only counts from current message too\n "
      + " var explicit = tagSrc ? extractField(tagSrc, '标签|Tag|tags') : '';\n  if (explicit) explici"
      + "t.split(/[\\/\\s,，、]+/).forEach(function(t) {\n    t = t.replace(/^#/, '').trim();\n    if (t "
      + "&& !seen[t] && tags.length < 8) { seen[t] = 1; tags.push(t); }\n  });\n  if (plot) plot = pl"
      + "ot.replace(/(^|\\n)\\s*标签\\s*[:：][^\\n]*/g, '$1').trim();\n  var fields = [];\n  [['类型','类型'],['"
      + "地区','地区|国家|制片国家|产地'],['语言','语言|语种'],['年份','年份|年代'],['导演','导演|监制'],['主演','主演|演员']].forEach("
      + "function(pair) {\n    var val = extractField(text, pair[1]);\n    if (val) fields.push(pair["
      + "0] + '：' + cleanText(val, 120));\n  });\n  if (tags.length) fields.push('标签：' + tags.join(' "
      + "/ '));\n  var desc = fields.join('\\n');\n  if (plot) desc = desc ? desc + '\\n简介：' + cleanTex"
      + "t(plot, 700) : cleanText(plot, 800);\n  return { title: cleanText(title, 160), desc: desc.s"
      + "lice(0, 1000), ep: ep, tags: tags.length };\n}\n\nfunction albumLite(msg, ev) {\n  var el = ms"
      + "g, best = null;\n  for (var i = 0; i < 7 && el; i++) {\n    var mids = el.querySelectorAll ?"
      + " el.querySelectorAll('[data-mid]') : [];\n    var txt = String(el.innerText || el.textConte"
      + "nt || '');\n    if (mids.length >= 2 && mids.length <= 13 && txt.length < 2500) {\n      var"
      + " tiles = [], seenMid = {}, dup = false;\n      for (var j = 0; j < mids.length; j++) {\n    "
      + "    var mid = mids[j].getAttribute('data-mid') || '';\n        // browser-tg-eps-photo-fix3"
      + "3: 图片不算分集。视频格证据：\n        // video 元素 / media-video 类 / 时长角标；纯图片跳过。\n        var hasMedia = "
      + "mids[j].querySelector && mids[j].querySelector('video');\n        if (!hasMedia) {\n        "
      + "  var clsChain = String(mids[j].className || '');\n          var mediaEls = mids[j].querySe"
      + "lectorAll ? mids[j].querySelectorAll('img, canvas, [class*=\"media\"]') : [];\n          for "
      + "(var me = 0; me < mediaEls.length; me++) clsChain += ' ' + String(mediaEls[me].className |"
      + "| '');\n          var tileTxt = String(mids[j].innerText || mids[j].textContent || '');\n   "
      + "       hasMedia = /media-video|video-thumb|video-item|message-video/i.test(clsChain)\n     "
      + "       || /(^|\\s)\\d{1,2}:\\d{2}(:\\d{2})?(\\s|$)/.test(tileTxt);\n        }\n        if (!hasMe"
      + "dia) continue;\n        if (seenMid[mid]) dup = true;\n        seenMid[mid] = 1;\n        til"
      + "es.push({ mid: mid, el: mids[j] });\n      }\n      // browser-tg-album-fix35: 祖先里消息数必须接近视频格"
      + "数，\n      // 否则是整个聊天列（eps=12、标题变日期）。第一个合格的\n      // 祖先就是相册，不再往上爬。\n      var _sib=tiles.length>1&&tiles.every(function(t){return t.el.parentElement===tiles[0].el.parentElement});var _grid=false;for(var _a=0;_a<tiles.length&&!_grid;_a++)for(var _b=_a+1;_b<tiles.length;_b++){var _ra=tiles[_a].el.getBoundingClientRect(),_rb=tiles[_b].el.getBoundingClientRect();if(Math.abs(_ra.top-_rb.top)<10)_grid=true}var _grid=false;for(var _a=0;_a<tiles.length&&!_grid;_a++)for(var _b=_a+1;_b<tiles.length;_b++){var _ra=tiles[_a].el.getBoundingClientRect(),_rb=tiles[_b].el.getBoundingClientRect();if(Math.abs(_ra.top-_rb.top)<10)_grid=true}\n      if (_sib && _grid && tiles.length >="
      + " 2 && tiles.length <= 12\n          && mids.length <= tiles.length + 2) {\n        best = { "
      + "tiles: tiles, txt: txt, dup: dup };\n        break;\n      }\n    }\n    el = el.parentElement"
      + ";\n  }\n  if (!best) return null;\n  var tap = -1;\n  var msgMid = msg && msg.getAttribute ? ("
      + "msg.getAttribute('data-mid') || '') : '';\n  for (var q = 0; q < best.tiles.length; q++) {\n"
      + "    var r = best.tiles[q].el.getBoundingClientRect ? best.tiles[q].el.getBoundingClientRec"
      + "t() : null;\n    if (ev && r && ev.clientX >= r.left && ev.clientX <= r.right && ev.clientY"
      + " >= r.top && ev.clientY <= r.bottom) { tap = q; break; }\n    if (msgMid && best.tiles[q].m"
      + "id === msgMid) tap = q;\n  }\n  return { tiles: best.tiles, txt: best.txt, tap: tap, dup: be"
      + "st.dup };\n}\n\n\nfunction captionNear(msg) {\n  // browser-tg-caption-fix37: 说明消息是相册的邻居消息。按文档顺序\n  // 找 msg 在所有 [data-mid] 里的位置，扫前后各 4 条，挑带\n  // 片名/简介/类型/主演的。旧版向上爬祖先，爬到聊天列 mids>14\n  // 就 break，永远扫不到旁边的说明。\n  var all = document.querySelectorAll('[data-mid]');\n  var idx = -1;\n  for (var i = 0; i < all.length; i++) { if (all[i] === msg) { idx = i; break; } }\n  if (idx < 0) return '';\n  var best = '', bestScore = 0; var _order=[]; for(var _d=1;_d<=4;_d++){_order.push(idx+_d);_order.push(idx-_d)}\n  for (var _oi=0;_oi<_order.length;_oi++) { var j=_order[_oi]; if(j<0||j>=all.length) continue;\n    if (j === idx) continue;\n    var t = String(all[j].innerText || all[j].textContent || '');\n    if (t.length < 10 || t.length > 4000) continue;\n    var score = 0;\n    if (/片名|名称|剧名|标题\\s*[:：]/.test(t)) score += 2;\n    if (/简介|剧情/.test(t)) score += 2;\n    if (/类型|主演|导演|年份|地区|演员/.test(t)) score += 1;\n    if (/《[^》]{2,60}》/.test(t)) score += 2;\n    if (/#\\S+/.test(t) && t.length > 30) score += 1;\n    if (score >= 2) { return t; } if (false && (score > bestScore || (score === bestScore && t.length > best.length))) {\n      best = t; bestScore = score;\n    }\n  }\n  return best;\n}\n\ndocument.addEventListener('pointerdown',function(ev){try{var t=ev.ta"
      + "rget;if(!t||!t.closest)return;var msg=t.closest('[data-mid]')||t.closest('.bubble,.Message"
      + ",.message');var viewer=t.closest('[class*=\"media-viewer\"],[class*=\"MediaViewer\"]');if(!msg"
      + "&&!viewer)return;var onMedia=t.closest('video,img,canvas,[class*=\"media\"],[class*=\"Media\"]"
      + "');if(msg&&!viewer&&!onMedia)return;var raw=msg?(msg.innerText||msg.textContent||'').slice"
      + "(0,2000):'';var alb=msg?albumLite(msg,ev):null;\nsent={};var _old={},_tgt='';try{var _vs=document.querySelectorAll('video');for(var _i=0;_i<_vs.length;_i++){var _u=_vs[_i].currentSrc||_vs[_i].src||'';if(isStream(_u))_old[new URL(_u,location.href).href]=1}var _es=performance.getEntriesByType('resource');for(var _j=0;_j<_es.length;_j++)if(isStream(_es[_j].name))_old[_es[_j].name]=1;var _mv=msg?msg.querySelector('video'):null;var _mu=_mv?(_mv.currentSrc||_mv.src||''):'';var _dm0=String(raw||'').match(/(\\d{1,2}):(\\d{2})(?::(\\d{2}))?/);var _dur0=_dm0?(_dm0[3]?(+_dm0[1])*3600+(+_dm0[2])*60+(+_dm0[3]):(+_dm0[1])*60+(+_dm0[2])):0;if(isStream(_mu)&&(!_dur0||!isFinite(_mv.duration)||Math.abs(_mv.duration-_dur0)<2))_tgt=new URL(_mu,location.href).href;}catch(e){}try{performance.clearResourceTimings()}catch(e){}var capRaw=(alb&&alb.txt&&alb.txt.length>r"
      + "aw.length)?alb.txt:raw;\nvar capNear=msg?captionNear(msg):'';\nif(capNear)capRaw=capRaw+'\\n'+capNear;\nvar cat=parseCatalog(capRaw,'',raw);\nvar poster=''"
      + ";try{var im=msg?msg.querySelector('img'):null;poster=im?(im.src||''):'';}catch(e){}\nintent"
      + "={at:Date.now(),done:0,old:_old,target:_tgt,mid:(msg&&msg.getAttribute?msg.getAttribute('data-mid')||'':''),dur:(function(){var _dm=String(raw||'').match(/(\\d{1,2}):(\\d{2})(?::(\\d{2}))?/);if(!_dm)return 0;return _dm[3]?(+_dm[1])*3600+(+_dm[2])*60+(+_dm[3]):(+_dm[1])*60+(+_dm[2])})(),title:cat.title,desc:cat.desc,poster:poster,album:alb};console.log('browse"
      + "r-tg-meta-fix32 tg-meta intent title='+intent.title+' dur='+intent.dur+' mid='+intent.mid);try{console.log('tg-raw '+(String(raw||'').replace(/\\s+/g,' ').slice(0,220)))}catch(e){}var n=0;var diagDone=0;var iv=setInte"
      + "rval(function(){n++;if(!diagDone&&n>=3){diagDone=1;try{var vs=document.querySelectorAll('v"
      + "ideo');var vinfo=[];for(var vi=0;vi<vs.length;vi++)vinfo.push((vs[vi].currentSrc||vs[vi].s"
      + "rc||'').slice(0,100)+' rs='+vs[vi].readyState+' dur='+vs[vi].duration);var es2=performance"
      + ".getEntriesByType('resource');var rinfo=[];for(var ri=Math.max(0,es2.length-15);ri<es2.len"
      + "gth;ri++)rinfo.push(es2[ri].name.slice(0,110));console.log('browser-tg-diag-fix29 videos='"
      + "+JSON.stringify(vinfo)+' res='+JSON.stringify(rinfo));}catch(e){}}try{var vvs=document.que"
      + "rySelectorAll('video');for(var vv=0;vv<vvs.length;vv++){var vsrc=vvs[vv].currentSrc||vvs[v"
      + "v].src||'';if(isStream(vsrc)){fire(vsrc);break}}\nvar es=performance.getEntriesByType('reso"
      + "urce');for(var i=es.length-1;i>=0;i--){var eat=(performance.timeOrigin||0)+es[i].startTime"
      + ";if(eat<intent.at)continue;if(isStream(es[i].name)){fire(es[i].name);break}}if(es.len"
      + "gth>120)performance.clearResourceTimings();}catch(e){}if(n>=60)clearInterval(iv);},1000);}"
      + "catch(e){}},true);if(window.fetch&&!window.__wmTgFetch){window.__wmTgFetch=1;var of=window"
      + ".fetch;window.fetch=function(){try{var a=arguments[0];fire(typeof a==='string'?a:(a&&a.url"
      + "));}catch(e){}return of.apply(this,arguments)};}if(window.XMLHttpRequest&&!window.__wmTgXh"
      + "r){window.__wmTgXhr=1;var oo=XMLHttpRequest.prototype.open;XMLHttpRequest.prototype.open=f"
      + "unction(m,u){try{fire(u)}catch(e){}return oo.apply(this,arguments)};}console.log('browser-"
      + "tg-sniff-fix28 tg-sniff armed');}catch(e){}})()";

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
  private static int tgMediaBlocked;
  private static int tgReqSeen;
  private static int tgSwReqSeen;
  private volatile String tgPageHost;
  // browser-tg-chan-fix21: user hypothesis TG throttles/blocks
  // WebView clients. Test it: TG pages get desktop Chrome UA
  // (no Mobile, no wv token) before subresources/API load.
  private final java.util.Set<WebView> tgUaReloaded =
      java.util.Collections.newSetFromMap(
          new java.util.WeakHashMap<WebView, Boolean>());
  private void applyTgDesktopUa(WebView view, String url, String where) {
    try {
      String host = android.net.Uri.parse(url).getHost();
      // browser-tg-chan-fix23: desktop UA did not stop reclaim;
      // restore normal UA/layout, keep webz entry and login.
      if (isTelegramHost(host)) {
        SpiderLog.logSync("browser-tg-chan-fix23 ua-restored host=" + host);
      }
      if (true) return;
      String ua = view.getSettings().getUserAgentString();
      if (!WebViewSettingsMgr.UA_DESKTOP.equals(ua)) {
        view.getSettings().setUserAgentString(
            WebViewSettingsMgr.UA_DESKTOP);
        SpiderLog.logSync("browser-tg-chan-fix21 ua-set where=" + where
            + " host=" + host + " ua=" + WebViewSettingsMgr.UA_DESKTOP);
        if ("page-started".equals(where) && tgUaReloaded.add(view)) {
          SpiderLog.logSync("browser-tg-chan-fix21 ua reload host=" + host);
          view.reload();
        }
      } else if ("page-started".equals(where)) {
        SpiderLog.logSync("browser-tg-chan-fix21 ua already-desktop host="
            + host + " ua=" + ua);
      }
    } catch (Throwable e) {
      SpiderLog.logSync("browser-tg-chan-fix21 ua fail where=" + where
          + " err=" + e);
    }
  }
  private volatile boolean tgFirstLogged;
  private static boolean isTelegramHost(String h) {
    return h != null && (h.equals("telegram.org") || h.endsWith(".telegram.org")
        || h.contains("telegram-cdn") || h.endsWith(".telesco.pe"));
  }
  private boolean isTelegramPage() {
    // browser-tg-chan-fix18: was view.getUrl() on the IO thread,
    // which throws off the UI thread; the outer catch swallowed
    // it and every TG request returned null before the req log.
    return isTelegramHost(tgPageHost);
  }
  // browser-tg-chan-fix18: TG media mostly goes through its
  // service worker, which bypasses WebViewClient entirely.
  // BrowserActivity installs this via ServiceWorkerController.
  // browser-tg-worker-fix26: animation workers only; crypto/index
  // workers kept so TG login/session still work.
  private static boolean isTgAnimWorker(android.net.Uri uri) {
    if (uri == null || !isTelegramHost(uri.getHost())) return false;
    String p = uri.getPath() == null ? "" : uri.getPath();
    return p.contains("compositor.worker") || p.contains("tlottie.worker");
  }
  private static boolean isTgSwScript(android.net.Uri uri) {
    // browser-tg-sw-on-fix31: 不再拦 SW 脚本，stream 嗅探靠它。
    if (true) return false;
    if (uri == null || !isTelegramHost(uri.getHost())) return false;
    String p = uri.getPath() == null ? "" : uri.getPath();
    return p.matches("(?i).*/sw[^/]*\\.js$");
  }
  public static WebResourceResponse interceptServiceWorker(
      WebResourceRequest request) {
    try {
      if (request == null || request.getUrl() == null) return null;
      android.net.Uri uri = request.getUrl();
      String referer = headerIgnoreCase(
          request.getRequestHeaders(), "Referer");
      boolean tg = isTelegramHost(uri.getHost())
          || (referer != null && referer.contains("telegram.org"));
      if (!tg) return null;
      // browser-tg-sw-disable-fix25: fix24 never landed in tip
      // (only its .patch file was committed, log had no marker
      // and SW cache stayed 99MB). Block the TG SW script itself
      // here, where log already proved /sw-*.js requests pass.
      if (isTgSwScript(uri)) {
        SpiderLog.logSync("browser-tg-sw-disable-fix25 sw-disabled"
          + " where=sw-client host=" + uri.getHost()
          + " path=" + uri.getPath());
        return new WebResourceResponse("application/javascript", null,
          404, "Not Found", new HashMap<String, String>(),
          new java.io.ByteArrayInputStream(new byte[0]));
      }
      if (isTgAnimWorker(uri)) {
        SpiderLog.logSync("browser-tg-worker-fix26 worker-disabled"
          + " where=sw-client host=" + uri.getHost()
          + " path=" + uri.getPath());
        return new WebResourceResponse("application/javascript", null,
          404, "Not Found", new HashMap<String, String>(),
          new java.io.ByteArrayInputStream(new byte[0]));
      }
      String dest = headerIgnoreCase(
          request.getRequestHeaders(), "Sec-Fetch-Dest");
      tgSwReqSeen++;
      boolean blocked = isTgBlockedSubresource(uri, dest);
      if (blocked) tgMediaBlocked++;
      if (tgSwReqSeen <= 5 || tgSwReqSeen % 50 == 0) {
        SpiderLog.logSync("browser-tg-chan-fix20 sw-req n=" + tgSwReqSeen
          + " blocked=" + blocked + " blockN=" + tgMediaBlocked
          + " dest=" + dest + " host=" + uri.getHost()
          + " path=" + uri.getPath());
      }
      if (blocked) {
        return new WebResourceResponse("application/octet-stream", null,
          204, "No Content", new HashMap<String, String>(),
          new java.io.ByteArrayInputStream(new byte[0]));
      }
    } catch (Throwable ignored) {}
    return null;
  }
  // browser-tg-chan-fix17: fix12-fix16 inject/block changes never
  // landed in tip (only .patch files were committed), so iso and
  // media-block markers could never appear. Decisive native block:
  // on a TG page every subresource that is media/image/video/fetch
  // to a media host is 204'd; only main document, script, style,
  // font and API/interface requests pass. Sniff relay paths
  // /stream/ /hls_stream/ pass so click takeover is unchanged.
  private static boolean isTgBlockedSubresource(android.net.Uri uri, String dest) {
    // browser-tg-chan-fix23: media/SW block did not stop reclaim;
    // restore TG images/covers/media preload. Stop-flash in-place
    // recovery and its logs stay; system layer awaits WebView update.
    if (true) return false;
    String host = uri == null ? null : uri.getHost();
    String path = uri == null ? null : uri.getPath();
    String p = path == null ? "" : path.toLowerCase(java.util.Locale.US);
    if (p.contains("/stream/") || p.contains("/hls_stream/")) return false;
    if ("script".equals(dest) || "style".equals(dest) || "font".equals(dest)
        || "document".equals(dest) || "iframe".equals(dest)) return false;
    if ("video".equals(dest) || "audio".equals(dest) || "image".equals(dest)
        || "track".equals(dest)) return true;
    if (p.endsWith(".mp4") || p.endsWith(".webm") || p.endsWith(".mov")
        || p.endsWith(".m4v") || p.endsWith(".mp3") || p.endsWith(".ogg")
        || p.endsWith(".m4s") || p.endsWith(".ts") || p.endsWith(".jpg")
        || p.endsWith(".jpeg") || p.endsWith(".png") || p.endsWith(".webp")
        || p.endsWith(".gif") || p.endsWith(".avif")) return true;
    if (host != null && (host.contains("telegram-cdn")
        || host.endsWith(".telesco.pe")
        || (host.startsWith("cdn") && host.endsWith(".telegram.org")))) return true;
    // fetch/XHR to TG media endpoints (dest empty/empty-string):
    // interface calls go to webk/api paths and pass; media file
    // fetches carry file/photo/video/document markers in path.
    if ((dest == null || dest.isEmpty() || "empty".equals(dest))
        && (p.contains("/file/") || p.contains("/photo") || p.contains("/video")
            || p.contains("/document") || p.contains("/media"))) return true;
    return false;
  }
  private static String headerIgnoreCase(Map<String, String> headers, String name) {
    if (headers == null) return null;
    for (Map.Entry<String, String> e : headers.entrySet()) {
      if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
    }
    return null;
  }

  @Override
  public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
    // Media3：先记下这个地址，嗅探视频地址（子资源也要记，视频一般都是子资源）。
    // 按 WebView 分键记，后台标签的地址不会混进当前标签的嗅探列表。
    try {
      if (request != null && request.getUrl() != null) {
        String sniffUrl = request.getUrl().toString();
        if (!sniffUrl.contains(":2593") && !sniffUrl.contains(":2595") && !sniffUrl.contains(":2577")) {
            Media3Sniffer.note(view, sniffUrl);
        }
      }
    } catch (Throwable ignored) {
    }
    try {
      if (request == null) return null;
      // browser-tg-chan-fix18: first request through the active
      // client must log, before any gate, proving the chain runs.
      // browser-tg-chan-fix20: req-first used tgReqSeen==0 but
      // that counter only grows on TG subresources, so every
      // non-TG request logged forever (abc spam). Log TG only,
      // once per client.
      if (!tgFirstLogged && request.getUrl() != null
          && (isTelegramHost(request.getUrl().getHost())
              || isTelegramPage())) {
        tgFirstLogged = true;
        SpiderLog.logSync("browser-tg-chan-fix20 req-first host="
          + request.getUrl().getHost()
          + " main=" + request.isForMainFrame()
          + " method=" + request.getMethod()
          + " pageHost=" + tgPageHost);
        // browser-tg-sw-disable-fix25: unconditional first TG log,
        // proves this build carries the SW-disable code even if
        // the SW script is cached and never re-fetched.
        SpiderLog.logSync("browser-tg-sw-disable-fix25 sw-disabled"
          + " armed host=" + request.getUrl().getHost());
      }
      if (request.getUrl() != null && isTgSwScript(request.getUrl())) {
        SpiderLog.logSync("browser-tg-sw-disable-fix25 sw-disabled"
          + " where=client host=" + request.getUrl().getHost()
          + " path=" + request.getUrl().getPath());
        return new WebResourceResponse("application/javascript", null,
          404, "Not Found", new HashMap<String, String>(),
          new java.io.ByteArrayInputStream(new byte[0]));
      }
      if (request.getUrl() != null && isTgAnimWorker(request.getUrl())) {
        SpiderLog.logSync("browser-tg-worker-fix26 worker-disabled"
          + " where=client host=" + request.getUrl().getHost()
          + " path=" + request.getUrl().getPath());
        return new WebResourceResponse("application/javascript", null,
          404, "Not Found", new HashMap<String, String>(),
          new java.io.ByteArrayInputStream(new byte[0]));
      }
      if (!"GET".equalsIgnoreCase(request.getMethod())) return null;
      android.net.Uri uri = request.getUrl();
      if (uri == null) return null;
      String scheme = uri.getScheme();
      if (scheme == null
              || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
      // sniff-cdrm-js-fix3: cctv/cntv 一律不接手（主文档和 iframe
      // 都不重发 HTML、不动 CSP），页面完全按原始方式加载播放；
      // hook 只靠 onPageStarted 注入，注不上就只是没原生转发，
      // 网页播放不受影响。其他站仍只接手主文档去 X-Requested-With。
      if (isCctvHost(uri.getHost())) return null;
      // browser-tg-minimal-fix27: TG 主文档不重发（去 X-Requested-With
      // 的重发会让 webk 拿不到正常响应头/流式加载），原样放行。
      if (isTelegramHost(uri.getHost())) return null;
      // browser-tg-chan-fix15: native-side TG media preload block.
      // Page <video>/<audio> preloads carry Sec-Fetch-Dest video/audio;
      // relay/sniff fetches are fetch() with empty dest and pass through,
      // click takeover unchanged. Channel media wall stops loading
      // unplayed streams into the renderer.
      String referer = headerIgnoreCase(request.getRequestHeaders(), "Referer");
      boolean tgPage = isTelegramPage() || isTelegramHost(uri.getHost())
          || (referer != null && referer.contains("telegram.org"));
      if (!request.isForMainFrame() && tgPage) {
        String dest = headerIgnoreCase(request.getRequestHeaders(), "Sec-Fetch-Dest");
        tgReqSeen++;
        boolean blocked = isTgBlockedSubresource(uri, dest);
        if (blocked) tgMediaBlocked++;
        if (tgReqSeen <= 5 || tgReqSeen % 50 == 0) {
          SpiderLog.logSync("browser-tg-chan-fix20 req n=" + tgReqSeen
            + " blocked=" + blocked + " blockN=" + tgMediaBlocked
            + " dest=" + dest + " host=" + uri.getHost()
            + " path=" + uri.getPath());
        }
        if (blocked) {
          return new WebResourceResponse("application/octet-stream", null, 204,
            "No Content", new HashMap<String, String>(),
            new java.io.ByteArrayInputStream(new byte[0]));
        }
        return null;
      }
      if (!request.isForMainFrame()) return null;
      return fetchWithoutXRequestedWith(request);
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

  private static boolean isCctvUrl(String url) {
    try {
      return url != null && isCctvHost(android.net.Uri.parse(url).getHost());
    } catch (Throwable ignored) {
      return false;
    }
  }

  private WebResourceResponse fetchWithoutXRequestedWith(WebResourceRequest request) {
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
    applyTgDesktopUa(view, url, "navigate");
    if (interceptPluginInstall(url)) return true;
    if (handOffNavigation(view, url)) return true;
    return super.shouldOverrideUrlLoading(view, url);
  }

  @Override
  public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
    if (request != null && request.getUrl() != null) {
      applyTgDesktopUa(view, request.getUrl().toString(), "navigate");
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

    // sniff-main-fix1: hint only, stay on page, manual sniff list play.
    Media3Sniffer.noteCandidate(view, url);
    try {
      android.widget.Toast.makeText(context, "已嗅到视频，点菜单嗅探列表播放", android.widget.Toast.LENGTH_SHORT).show();
    } catch (Exception ignored) {}
    SpiderLog.log("sniff-main-fix1 direct link hint only");
    return true;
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
