package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.file_input.CaptureImageFileHelper;
import com.github.warren_bank.webmonkey.file_input.FileUriListener;
import com.github.warren_bank.webmonkey.file_input.InputFileHelper;
import com.github.warren_bank.webmonkey.settings.SettingsActivity;
import com.github.warren_bank.webmonkey.settings.SettingsUtils;
import com.github.warren_bank.webmonkey.spider.SpiderLine;
import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderSheet;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import com.github.warren_bank.webmonkey.aiwrite.AiSourceWriter;
import com.github.warren_bank.webmonkey.settings.WebViewSettingsMgr;
import com.github.warren_bank.webmonkey.util.BackupRestoreHelper;
import com.github.warren_bank.webmonkey.util.SaveFileHelper;

import java.net.URLEncoder;
import java.util.List;
import java.util.Locale;

import at.pardus.android.webview.gm.demo.WebViewGmImpl;
import at.pardus.android.webview.gm.run.WebViewClientGm;
import at.pardus.android.webview.gm.run.WebViewGm;
import at.pardus.android.webview.gm.store.ui.ScriptBrowser;

import android.Manifest;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.InsetDrawable;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Rational;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class BrowserActivity_Base extends WebViewGmImpl implements IBrowser {

  // 顶部标签栏（setContentView 里建的），进小窗时要藏起来只留网页。
  private LinearLayout tabBarView;

  // AI 写源（fix43）：菜单“AI 写源”打开，底部浮出写源面板；懒建，
  // 第一次点菜单时才建（那时 scriptBrowser 已有）。多标签下它绑的是
  // 建它时那个标签的 WebView，切了标签再开要按当前 WebView 重建，
  // 所以把绑定的 WebView 也记下来比对。
  private AiSourceWriter aiSourceWriter;
  private WebView aiSourceWriterWebView;

  // ---- 多标签（P1-1 第一轮）----
  // 每标签一个完整的 ScriptBrowser（工具栏+地址栏+查找栏+WebViewGm
  // 整套），切换就是把整套视图换进常驻容器；父类字段 scriptBrowser
  // 始终指向当前标签，既有代码读它即操作当前标签。
  // 不变量：scriptBrowser == tabs.get(currentTabIndex).scriptBrowser
  //（tabs 非空时）。
  private static final int MAX_TABS = 10;
  private final java.util.List<BrowserTab> tabs =
          new java.util.ArrayList<BrowserTab>();
  private int currentTabIndex = -1;
  private long nextTabId = 1;

  // 激活栈（多标签第二轮）：按最近使用顺序排的标签，最后一个是
  // 当前标签。关当前标签时切回栈顶剩下的那个（最近用过的），
  // 而不是按列表位置切邻居。后台开的标签（长按新标签打开、
  // 非手势 window.open）没被切到过之前不进栈，免得关当前时
  // 跳到一个从没看过的后台标签。
  private final java.util.List<BrowserTab> activationOrder =
          new java.util.ArrayList<BrowserTab>();

  // 浏览器外壳：顶部标签栏 + 容器，只建一次；切标签只换容器里的
  // 子视图（整套 ScriptBrowser 视图），不重建外壳，防
  // child-already-has-parent 崩溃（换子视图前摘 parent）。
  private LinearLayout browserWrapper;
  private FrameLayout browserContainer;
  private boolean browserWrapperShown;

  // browser-home-fix1: 主页覆盖层（荷塘背景），当前页空白/主页时盖在
  // 网页上，导航到真实网址自动隐藏。homeForced 是底栏主页按钮强制
  // 显示（不改当前页地址，搜索/点功能后清掉）。
  private View browserHomeView;
  private BrowserHome browserHome;
  // browser-home-fix2: 启动/进浏览优先荷塘主页。初始强制显示，
  // 会话恢复的旧页（Google 等）只在主页底下恢复、不盖主页判定；
  // 用户搜索、选标签、切影视/阅读后才清掉。
  private boolean homeForced = true;
  private final Handler homeCheckHandler = new Handler(Looper.getMainLooper());
  private final Runnable homeCheckRunnable = new Runnable() {
    @Override public void run() {
      updateBrowserHomeVisibility();
      homeCheckHandler.postDelayed(this, 600);
    }
  };

  // WmScriptJsCode 静态资源只初始化一次（每标签接线都会走到这里）。
  private boolean scriptJsCodeStaticInitDone;

  // 会话恢复（P1-7）：restoringSession 是恢复过程中防 saveTabSession
  // 把半成品状态覆盖掉存档的闸；restoredSessionAtStartup 标记本次
  // 启动恢复过会话，processIntent 靠它决定外部网址开新标签还是
  // 顶掉当前标签（用完清掉，之后的 onNewIntent 走常规路径）。
  private boolean restoringSession;
  private boolean restoredSessionAtStartup;

  // 网页权限（P1-6）：同一时间只处理一个请求（站点询问对话框是
  // 模态的，处理期间再来的请求直接拒绝，页面可重试）。pending*
  // 记请求来自哪个标签，系统权限结果回来时标签已关就 deny，
  // 不对失效请求 grant。REQUEST_CODE_WEB_PERMISSION 是
  // onRequestPermissionsResult 的码（文件选择走 onActivityResult
  // 的 3/4/5，不撞），取个没人用的。
  private static final int REQUEST_CODE_WEB_PERMISSION = 7101;
  private PermissionRequest pendingPermissionRequest;
  private BrowserTab pendingPermissionTab;
  private java.util.List<String> pendingGrantKinds;
  private boolean pendingGrantDrm;
  private GeolocationPermissions.Callback pendingGeoCallback;
  private BrowserTab pendingGeoTab;
  private String pendingGeoOrigin;
  private AlertDialog pendingPermissionDialog;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    // 不要标题栏：上面那行 "WebMonkey" 是 Activity 的 label，
    // 藏掉它，顶部标签栏（浏览/影视/阅读）才是第一行，跟影视一样。
    // 必须在 super.onCreate（父类可能调 setContentView）之前调。
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    super.onCreate(savedInstanceState);

    // browser-tg-crash-fix1: 崩溃捕获日志，闪退前把异常类/
    // 消息/栈头同步写进 spider-debug，下次贴日志能直接定位，
    // 不再只有启动行靠猜。
    installCrashLogger();
    // browser-tg-mem-fix3: 启动必经同步标记。fix2 标记在
    // customizeWebView 内用异步 log 且异常被吞，日志缺失时
    // 分不清没装新版还是没调用；此处 logSync 必落盘。
    SpiderLog.logSync("browser-tg-mem-fix3 start heap=" + heapMb()
        + " tabs=" + tabs.size());
    // browser-render-fix7: abc 与 TG 同秒回收证明系统级回收，
    // 应用堆仅 5-11MB 不是元凶。启动即记系统内存内容证据：
    // 可用/总内存、低内存标志、进程重要性、native heap、
    // WebView provider 版本，下次日志直接判断是手机整体内存
    // 压力还是 WebView 本体占用，不靠猜。
    SpiderLog.logSync("browser-render-fix7 sysmem where=start "
        + sysMemEvidence());
    // browser-render-fix10: 干净 profile 仍 gone 已排除 profile
    // 层，回退旧 profile 恢复登录态；trim 时 importance=400
    // （缓存级）后 gone，前台进程被系统降级是新嫌疑，浏览器
    // 打开期间起前台保活服务防降级，日志记 importance 变化。
    SpiderLog.logSync("browser-render-fix10 profile=old start "
        + sysMemEvidence());

    // 文件选择回调路由：静态监听只注册这一个路由器，转发给当前
    // 标签的 WmWebChromeClient（见 registerFileUriRouter）。
    registerFileUriRouter();

    // 内置划词翻译插件预置/一次性开启（browser-translate-fix3）：
    // 启动即做，不等用户打开插件页，否则划词浮动按钮不出现。
    try {
      at.pardus.android.webview.gm.store.ScriptStore store =
              getPluginScriptStore();
      if (store != null) BrowserPlugins.ensureBuiltin(this, store);
    } catch (Throwable ignored) {}

    // 首个标签：父类 openScriptBrowser 已建好 scriptBrowser 并
    // setContentView（主页加载的 250ms 防抖还没到），登记成
    // tab[0] 并接线，跟单标签时同一套接线、同一时机。
    BrowserTab firstTab = new BrowserTab(nextTabId++, scriptBrowser);
    tabs.add(firstTab);
    activationOrder.add(firstTab);
    currentTabIndex = 0;
    wireTab(firstTab);

    // browser-home-fix2: 主页都是进荷塘主页，不恢复上次网页；
    // 原来看的网页通过浏览器历史进入。外部 intent 网址仍照常开。
    restoredSessionAtStartup = false;
    applyCookieMode();

    processIntent(getIntent());

    WmScriptUpdateMgr.run_check_interval(this, scriptStore);
  }

  /**
   * 给一个标签全套接线：菜单/导航/长按/查找栏/标签计数按钮、
   * WebViewClient（嗅探+注入）、WmJsApi 桥、下载/Media3 桥/
   * WebChromeClient/WebView 设置。首个标签和新建标签都走这里；
   * ScriptBrowser 构造即开始加载主页（250ms 防抖），同步接线在
   * 首载之前完成，嗅探/注入不会漏首载。
   */
  private void wireTab(final BrowserTab tab) {
    ScriptBrowser sb = tab.scriptBrowser;

    // ⋮ 菜单按钮改成 PopupMenu（见 setupMenuButton 的注释）。
    setupMenuButton(sb);

    // 导航栏按钮（后退/前进/主页/停止-刷新合一，见 setupNavBar）。
    setupNavBar(tab);

    // 长按菜单（链接打开/复制/分享、图片保存，见 setupLongPressMenu）。
    setupLongPressMenu(tab);

    // 页内查找栏接线（默认隐藏，⋮ 菜单打开，见 setupFindBar）。
    setupFindBar(tab);

    // 地址栏接线：回车判定网址/搜索 + 本地联想（见 setupAddressBar，
    // 覆盖库里原文 loadUrl 的回车处理）。
    setupAddressBar(tab);

    // 下拉刷新接线（页面在最顶部下拉触发 reload，见 setupPullRefresh）。
    setupPullRefresh(tab);

    // 标签计数按钮（点开标签列表、长按新建，见 setupTabsButton）。
    setupTabsButton(tab);

    WebViewGm webViewGm = sb.getWebView();
    customizeWebView(webViewGm);

    WebViewClientGm webViewClient = webViewGm.getWebViewClient();
    tab.webViewClient = webViewClient;
    String secret = webViewClient.getSecret();
    // IBrowser 按标签绑定：后台标签的 GM 脚本调 loadUrl 只改它自己
    // 的地址栏，不串到前台（见 tabBrowser）。
    WmJsApi jsApi = new WmJsApi(secret, /* Activity */ this, /* WebViewGm */ webViewGm, /* IBrowser */ tabBrowser(tab));

    if (!scriptJsCodeStaticInitDone) {
      scriptJsCodeStaticInitDone = true;
      WmScriptJsCode.initStaticResources(/* Context */ this);
    }
    WmScriptJsCode scriptJsCode = new WmScriptJsCode(jsApi);
    webViewGm.addJavascriptInterface(jsApi.getJsInterface(), WmJsApi.GlobalJsApiNamespace);
    webViewClient.setScriptJsCode(scriptJsCode);

    initWebView(tab);

    updateTabCountButtons();
  }

  /** 绑到某个标签的 IBrowser：GM 脚本读/改的都是这个标签的地址。 */
  private IBrowser tabBrowser(final BrowserTab tab) {
    return new IBrowser() {
      @Override
      public String getCurrentUrl() {
        return tab.scriptBrowser.getCurrentUrl();
      }

      @Override
      public void setCurrentUrl(String url) {
        tab.scriptBrowser.changeAddressField(url);
      }
    };
  }

  // ---- 多标签管理（新建/切换/关闭/列表）----

  /** 当前标签（没有则 null）。 */
  private BrowserTab currentTab() {
    if (currentTabIndex < 0 || currentTabIndex >= tabs.size()) return null;
    return tabs.get(currentTabIndex);
  }

  /** WebView 对应的标签（进度回调等按来源找标签用）。 */
  private BrowserTab tabForWebView(WebView view) {
    if (view == null) return null;
    for (BrowserTab tab : tabs) {
      if (tab.webView == view) return tab;
    }
    return null;
  }

  /**
   * 这个 WebView 是不是当前标签的。嗅探/进度/SSL/Media3 交接等
   * 回调靠它区分前台后台：后台标签的事件不碰前台 UI、不抢播放器。
   */
  public boolean isCurrentTabWebView(WebView view) {
    BrowserTab current = currentTab();
    return current != null && current.webView == view;
  }

  /** 这个 WebView 是不是无痕标签的（历史记录点靠它跳过无痕）。 */
  public boolean isIncognitoWebView(WebView view) {
    BrowserTab tab = tabForWebView(view);
    return tab != null && tab.incognito;
  }

  /** 插件管理页用的脚本库（browser-plugin-fix1）：没开就开，
   * 和父类 openScriptList 同一实例，启停即时对新页面生效。 */
  at.pardus.android.webview.gm.store.ScriptStore getPluginScriptStore() {
    try {
      if (scriptStore == null) {
        scriptStore = new at.pardus.android.webview.gm.store.ScriptStoreSQLite(this);
      }
      scriptStore.open();
      return scriptStore;
    } catch (Throwable e) {
      return null;
    }
  }

  /**
   * Cookie 接受开关按当前标签切（无痕近似隔离，P1-2）：CookieManager
   * 是进程全局单例，没有按 WebView 隔离的 API（项目无 androidx.webkit
   * 的 profile 依赖，也不为此新加依赖），只能当前标签是无痕时整体
   * setAcceptCookie(false)——无痕里不发送、不存储 Cookie（登录态
   * 带不进去、也存不下来），切回普通标签恢复 true，普通模式已存的
   * 登录态原样还在。边界：后台普通标签已 onPause 不发请求，竞态
   * 影响小；但无痕当前时后台标签若被脚本触发请求也不会带 Cookie。
   * 切标签/关标签/进浏览器时都要调，免得开关跟当前标签对不上。
   */
  private void applyCookieMode() {
    try {
      BrowserTab current = currentTab();
      boolean accept = current == null || !current.incognito;
      android.webkit.CookieManager.getInstance().setAcceptCookie(accept);
    } catch (Throwable ignored) {}
  }

  /**
   * 文件选择回调路由：InputFileHelper/CaptureImageFileHelper 的静态
   * 监听只注册这一个路由器，结果转发给当前标签的 WmWebChromeClient。
   * 以前每建一个 WmWebChromeClient 就把自己注册进去，多标签下后建
   * 的顶掉先建的，在旧标签点上传回调会投递错标签、选择丢失。
   * 上传选择器打开期间浏览器不在前台、切不了标签，回来时当前标签
   * 还是发起上传的那个，路由到当前标签是对的。
   */
  private void registerFileUriRouter() {
    FileUriListener router = new FileUriListener() {
      @Override
      public void onFileUri(Uri[] files) {
        BrowserTab current = currentTab();
        if (current != null && current.chromeClient != null) {
          current.chromeClient.onFileUri(files);
        }
      }
    };
    CaptureImageFileHelper.setFileUriListener(router);
    InputFileHelper.setFileUriListener(router);
  }

  /** 标签计数按钮接线：点开标签列表，长按直接新建标签。 */
  private void setupTabsButton(BrowserTab tab) {
    try {
      View btnTabs = tab.scriptBrowser.getTabsButton();
      if (btnTabs == null) return;
      btnTabs.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          showTabList();
        }
      });
      btnTabs.setOnLongClickListener(new View.OnLongClickListener() {
        @Override
        public boolean onLongClick(View v) {
          openNewTab(null, true);
          return true;
        }
      });
    } catch (Throwable ignored) {}
  }

  /** 所有标签的计数按钮同步显示标签个数。 */
  private void updateTabCountButtons() {
    String count = String.valueOf(tabs.size());
    for (BrowserTab tab : tabs) {
      try {
        TextView btnTabs = (TextView) tab.scriptBrowser.getTabsButton();
        if (btnTabs != null) btnTabs.setText(count);
      } catch (Throwable ignored) {}
    }
  }

  /**
   * 新建标签：url 为 null/空开主页。满 10 个提示先关几个。
   * switchTo=false 时后台开（长按“新标签打开”、非手势
   * window.open 用），开完即 onPause，不出声、不抢前台，
   * 也不进激活栈（没被看过，关当前时不该跳到它）。
   * 返回开没开成（满了/失败时已 Toast，调用方不用再提示）。
   */
  public boolean openNewTab(String url, boolean switchTo) {
    return openNewTab(url, switchTo, false);
  }

  /**
   * 新建标签（可指定无痕，P1-2）：无痕标志在接线前定死，wireTab
   * 里的 initWebView 按它关 DOM 存储/缓存。无痕里开的新标签
   *（window.open、长按新标签打开）继承无痕，调用方传进来。
   */
  public boolean openNewTab(String url, boolean switchTo, boolean incognito) {
    try {
      if (tabs.size() >= MAX_TABS) {
        Toast.makeText(this, "标签已满（最多 " + MAX_TABS + " 个），先关几个",
                Toast.LENGTH_SHORT).show();
        return false;
      }
      if (scriptStore == null) {
        Toast.makeText(this, "浏览器还没准备好", Toast.LENGTH_SHORT).show();
        return false;
      }
      String startUrl = (url != null && url.length() > 0)
              ? url : SettingsUtils.getHomePage(this);
      ScriptBrowser sb = new ScriptBrowser(this, scriptStore, startUrl);
      BrowserTab tab = new BrowserTab(nextTabId++, sb);
      tab.incognito = incognito;
      tabs.add(tab);
      wireTab(tab);
      if (switchTo) {
        switchToTab(tabs.size() - 1);
        if (incognito) {
          Toast.makeText(this, "无痕模式：不记历史、不存 Cookie",
                  Toast.LENGTH_SHORT).show();
        }
      } else {
        try { tab.webView.onPause(); } catch (Throwable ignored) {}
        updateTabCountButtons();
      }
      saveTabSession();
      return true;
    } catch (Throwable e) {
      Toast.makeText(this, "新建标签失败", Toast.LENGTH_SHORT).show();
      return false;
    }
  }

  /**
   * 切到某个标签：旧标签 webView.onPause()（只停它自己的 JS/渲染，
   * 绝不能用 ScriptBrowser.pause()，pauseTimers 是进程级的，会把
   * 所有标签的定时器都停了）→ 容器换整套视图 → 父类字段改指 →
   * 新标签 onResume + 主题着色 + 导航栏/进度条按记录的状态恢复。
   */
  private void switchToTab(int index) {
    if (index < 0 || index >= tabs.size()) return;
    // browser-home-fix2: 用户明确选标签才退出主页覆盖层。
    if (!restoringSession && homeForced) {
      homeForced = false;
      if (browserHomeView != null) browserHomeView.setVisibility(View.GONE);
    }
    BrowserTab target = tabs.get(index);
    // browser-render-fix6: 后台标签渲染回收后只标记不重开，
    // 用户切过去时才原位重建加载，免多标签同时恢复闪动。
    if (target.renderGoneUrl != null) {
      BrowserTab fresh = replaceTabInPlace(target, target.renderGoneUrl);
      if (fresh != null && fresh != target) {
        switchToTab(index);
        return;
      }
      target.renderGoneUrl = null;
    }
    BrowserTab current = currentTab();
    target.lastActiveAt = System.currentTimeMillis();
    // 激活栈：目标挪到栈顶（最近用过的）。关当前标签时按这个
    // 顺序回退，见 closeTab。
    activationOrder.remove(target);
    activationOrder.add(target);
    if (target == current) return;

    if (current != null) {
      // 切走前收起下拉指示/联想列表，免得切回来高度/列表残留
      //（手势中途切标签时 UP 事件可能到不了旧标签）。
      collapsePullIndicator(current);
      hideSuggestions(current);
      try { current.webView.onPause(); } catch (Throwable ignored) {}
    }
    currentTabIndex = index;
    scriptBrowser = target.scriptBrowser;
    showBrowserView(target.scriptBrowser.getBrowser());
    WebViewSettingsMgr.setCurrentWebView(target.webView);
    try { target.webView.onResume(); } catch (Throwable ignored) {}
    applyExclusiveRendererPolicy("switch");
    try { target.webView.requestFocus(); } catch (Throwable ignored) {}
    applyBrowserToolbarTheme(target.scriptBrowser, SpiderTheme.load(this));
    refreshNavBar(target);
    // 进度条按这个标签记录的加载状态恢复。
    try {
      ProgressBar bar = (ProgressBar) target.scriptBrowser.getProgressBar();
      if (bar != null) {
        bar.setProgress(target.progress);
        bar.setVisibility(target.loading ? View.VISIBLE : View.GONE);
      }
    } catch (Throwable ignored) {}
    updateTabCountButtons();
    // Cookie 开关跟当前标签走（无痕关、普通开，见 applyCookieMode）；
    // 当前标签变了，会话存档里的当前下标也要跟上。
    applyCookieMode();
    saveTabSession();
  }

  /**
   * 关闭一个标签：关当前切回最近用过的标签（激活栈栈顶剩下的
   * 那个；栈空了——剩下的都是没看过的后台标签——才按列表位置
   * 切邻居）；关到只剩一个再关，变成主页新标签（保持浏览器
   * 可用）。销毁走 destroyTab 的释放顺序。
   */
  private void closeTab(BrowserTab tab) {
    int index = tabs.indexOf(tab);
    if (index < 0) return;
    if (tabs.size() == 1) {
      // 先后台开一个主页标签，再关旧的（递归走下面的正常关闭，
      // 当前标签切到新主页标签）。新建失败就留着旧的，不关。
      openNewTab(null, false);
      if (tabs.size() == 1) return;
      closeTab(tab);
      return;
    }
    boolean wasCurrent = (index == currentTabIndex);
    tabs.remove(index);
    activationOrder.remove(tab);
    if (index < currentTabIndex) currentTabIndex--;
    if (wasCurrent) {
      currentTabIndex = -1;
      BrowserTab back = activationOrder.isEmpty()
              ? null
              : activationOrder.get(activationOrder.size() - 1);
      int backIndex = back == null ? -1 : tabs.indexOf(back);
      switchToTab(backIndex >= 0 ? backIndex : (index > 0 ? index - 1 : 0));
    }
    destroyTab(tab);
    updateTabCountButtons();
    // 关的是无痕标签时 Cookie 开关要切回普通（switchToTab 已调过，
    // 这里再兜一次，关后台无痕标签时当前没变、开关本来就对）；
    // 会话存档去掉已关的标签。关最后一个无痕标签不清全局
    // Cookie/WebStorage——无痕期间没存下东西，清了反而伤普通登录态。
    applyCookieMode();
    saveTabSession();
  }

  /**
   * 销毁一个已从列表摘掉的标签，释放顺序：摘视图 → 清防抖定时器
   * 并停加载（ScriptBrowser.dispose）→ 注销偏好监听（Client.dispose）
   * → 从设置注册表移除 → 摘 JS 接口 → destroy。
   */
  private void destroyTab(BrowserTab tab) {
    try {
      View browserView = tab.scriptBrowser.getBrowser();
      if (browserView != null && browserView.getParent() != null) {
        ((ViewGroup) browserView.getParent()).removeView(browserView);
      }
    } catch (Throwable ignored) {}
    try { tab.scriptBrowser.dispose(); } catch (Throwable ignored) {}
    try {
      if (tab.webViewClient instanceof WmScriptBrowserWebViewClient_Base) {
        ((WmScriptBrowserWebViewClient_Base) tab.webViewClient).dispose();
      }
    } catch (Throwable ignored) {}
    WebViewSettingsMgr.unregisterWebView(tab.webView);
    try { tab.webView.removeJavascriptInterface("WebViewGM"); } catch (Throwable ignored) {}
    try { tab.webView.removeJavascriptInterface(WmJsApi.GlobalJsApiNamespace); } catch (Throwable ignored) {}
    try { tab.webView.removeJavascriptInterface(Media3Bridge.JS_NAME); } catch (Throwable ignored) {}
    try { tab.webView.destroy(); } catch (Throwable ignored) {}
    if (aiSourceWriterWebView == tab.webView) {
      aiSourceWriter = null;
      aiSourceWriterWebView = null;
    }
  }

  /**
   * window.open / target=_blank 开新窗口（WmWebChromeClient 转发
   * 进来）：建一个全套接线的新标签，把它的 WebView 用
   * WebViewTransport 交回 Chromium，目标地址由 Chromium 自己
   * 导航（所以 ScriptBrowser 传 null startUrl，不预加载主页，
   * 免得跟目标导航打架；接线同步完成，注入/嗅探不漏首载）。
   *
   * 弹窗策略：用户手势触发（点 _blank 链接、点播放按钮跳播放页）
   * 开新标签并切过去；非手势（广告弹窗类）也开，但后台开 +
   * Toast，不抢前台——不直接拦截，免得误杀视频站的播放跳转。
   * 标签满 10 个时拒绝并 Toast（不在当前标签打开，免得把正在
   * 看的/播的页面顶掉）。
   */
  public boolean onCreateWindow(WebView opener, boolean isUserGesture,
          Message resultMsg) {
    BrowserTab tab = null;
    try {
      if (isFinishing() || scriptStore == null) return false;
      if (tabs.size() >= MAX_TABS) {
        Toast.makeText(this, "标签已满（最多 " + MAX_TABS + " 个），先关几个",
                Toast.LENGTH_SHORT).show();
        return false;
      }
      ScriptBrowser sb = new ScriptBrowser(this, scriptStore, null);
      tab = new BrowserTab(nextTabId++, sb);
      // 无痕继承：无痕标签里 window.open 开的还是无痕。
      BrowserTab openerTab = tabForWebView(opener);
      tab.incognito = openerTab != null && openerTab.incognito;
      tabs.add(tab);
      wireTab(tab);
      WebView.WebViewTransport transport =
              (WebView.WebViewTransport) resultMsg.obj;
      transport.setWebView(tab.webView);
      resultMsg.sendToTarget();
    } catch (Throwable e) {
      // 交接失败：把刚建的标签摘掉销毁，别留一个没人管的标签。
      if (tab != null) {
        tabs.remove(tab);
        activationOrder.remove(tab);
        destroyTab(tab);
        updateTabCountButtons();
      }
      return false;
    }
    // 交接已完成，下面切不切过去都不能再返回 false。
    try {
      if (isUserGesture) {
        switchToTab(tabs.indexOf(tab));
      } else {
        try { tab.webView.onPause(); } catch (Throwable ignored) {}
        updateTabCountButtons();
        Toast.makeText(this, "已在新标签打开", Toast.LENGTH_SHORT).show();
      }
    } catch (Throwable ignored) {}
    saveTabSession();
    return true;
  }

  // browser-tg-crash-fix1: 崩溃日志只装一次，链回原处理器
  // （系统崩溃弹窗/进程退出行为不变，只是先落盘）。
  private static boolean crashLoggerInstalled;

  private void installCrashLogger() {
    if (crashLoggerInstalled) return;
    crashLoggerInstalled = true;
    final Thread.UncaughtExceptionHandler previous =
        Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler(
        new Thread.UncaughtExceptionHandler() {
          @Override
          public void uncaughtException(Thread thread, Throwable e) {
            try {
              StringBuilder sb = new StringBuilder();
              sb.append("browser-tg-crash-fix1 uncaught thread=")
                  .append(thread == null ? "?" : thread.getName())
                  .append(" err=").append(e);
              if (e != null) {
                StackTraceElement[] frames = e.getStackTrace();
                for (int i = 0; i < frames.length && i < 8; i++) {
                  sb.append(" | ").append(frames[i]);
                }
                Throwable cause = e.getCause();
                if (cause != null && cause != e) {
                  sb.append(" cause=").append(cause);
                }
              }
              SpiderLog.logSync(sb.toString());
            } catch (Throwable ignored) {}
            if (previous != null) {
              previous.uncaughtException(thread, e);
            }
          }
        });
  }

  // browser-tg-crash-fix1: 同一 host 60 秒内第二次渲染崩溃
  // 就不再自动重开原址（防崩溃循环），改开主页并提示。
  private String lastRenderCrashHost;
  private long lastRenderCrashAt;
  // browser-tg-mem-fix1: 恢复退避计数，防渲染回收循环
  private int renderCrashCount;
  private long renderCrashWindowAt;
  // browser-render-fix6: abc 与 TG 同时 render gone 证明是
  // 系统级共享渲染进程回收，非单站 cookie。当前/后台分别
  // 计数写日志；当前恢复只排一次，后台不重开防闪动。
  private int renderGoneCurrentCount;
  private int renderGoneBgCount;
  private boolean renderRecoverScheduled;

  private String heapMb() {
    Runtime rt = Runtime.getRuntime();
    long used = (rt.totalMemory() - rt.freeMemory()) / 1048576;
    return used + "/" + (rt.maxMemory() / 1048576) + "MB";
  }

  // browser-render-fix7: 系统内存内容证据。availMem 接近
  // threshold 且 lowMemory=true 说明手机整体内存压力（其他
  // 应用/系统占用），渲染进程被系统回收与本站无关；avail
  // 充足但 nativeHeap/PSS 高才是 WebView 本体占用。
  private String sysMemEvidence() {
    try {
      android.app.ActivityManager am =
          (android.app.ActivityManager)
              getSystemService(android.content.Context.ACTIVITY_SERVICE);
      android.app.ActivityManager.MemoryInfo mi =
          new android.app.ActivityManager.MemoryInfo();
      if (am != null) am.getMemoryInfo(mi);
      int importance = -1;
      if (am != null) {
        java.util.List<android.app.ActivityManager.RunningAppProcessInfo>
            procs = am.getRunningAppProcesses();
        if (procs != null) {
          int myPid = android.os.Process.myPid();
          for (android.app.ActivityManager.RunningAppProcessInfo pi
              : procs) {
            if (pi.pid == myPid) { importance = pi.importance; break; }
          }
        }
      }
      String provider = "?";
      try {
        android.content.pm.PackageInfo wp =
            WebView.getCurrentWebViewPackage();
        if (wp != null) provider = wp.packageName + "/" + wp.versionName;
      } catch (Throwable ignored) {}
      return "availMB=" + (mi.availMem / 1048576)
          + " totalMB=" + (mi.totalMem / 1048576)
          + " thresholdMB=" + (mi.threshold / 1048576)
          + " lowMemory=" + mi.lowMemory
          + " importance=" + importance
          + " nativeHeapMB="
          + (android.os.Debug.getNativeHeapAllocatedSize() / 1048576)
          + "/" + (android.os.Debug.getNativeHeapSize() / 1048576)
          + " pssMB=" + (android.os.Debug.getPss() / 1024)
          + " webview=" + provider;
    } catch (Throwable e) {
      return "sysmemFail=" + e;
    }
  }

  // browser-tg-mem-fix1: 内存压力释放后台标签缓存，严重时关后台标签
  @Override
  public void onTrimMemory(int level) {
    super.onTrimMemory(level);
    try {
      int released = 0;
      BrowserTab current = currentTab();
      java.util.List<BrowserTab> bg = new java.util.ArrayList<BrowserTab>();
      for (BrowserTab tab : tabs) if (tab != current) bg.add(tab);
      for (BrowserTab tab : bg) {
        try { tab.webView.onPause(); } catch (Throwable ignored) {}
        try { tab.webView.clearCache(false); } catch (Throwable ignored) {}
        released++;
      }
      if (level >= TRIM_MEMORY_RUNNING_CRITICAL) {
        for (BrowserTab tab : bg) if (tabs.contains(tab)) closeTab(tab);
      }
      // browser-render-fix7: trim 时释放 WebView native 缓存，
      // 降渲染进程被回收概率；日志带系统内存证据判断压力来源。
      // browser-render-fix8: freeMemory 是实例方法不能静态调用
      // （构建347编译错误），改当前标签 WebView 实例调用。
      try {
        if (current != null && current.webView != null)
          current.webView.freeMemory();
      } catch (Throwable ignored) {}
      SpiderLog.logSync("browser-tg-mem-fix1 trim level=" + level
          + " heap=" + heapMb() + " tabs=" + tabs.size()
          + " bgReleased=" + released);
      SpiderLog.logSync("browser-render-fix7 sysmem where=trim"
          + level + " " + sysMemEvidence());
    } catch (Throwable ignored) {}
  }

  /**
   * 渲染进程 gone 恢复（Client 转发）：崩溃的标签 WebView 已
   * 不可用，开新标签按原址重载（无痕继承），再关旧标签；
   * 应用不退、其他标签不受影响。原址依次取记录 URL/地址栏/
   * WebView URL，跟刷新恢复同一套取法。
   */
  public void handleRenderProcessGone(final WebView view,
      final boolean didCrash) {
    runOnUiThread(new Runnable() {
      @Override
      public void run() {
        try {
          BrowserTab crashed = tabForWebView(view);
          if (crashed == null) return;
          String recorded = null;
          String address = null;
          String webUrl = null;
          try { recorded = crashed.scriptBrowser.getCurrentUrl(); }
          catch (Throwable ignored) {}
          try {
            EditText field = crashed.scriptBrowser.getAddressField();
            if (field != null) address = field.getText().toString().trim();
          } catch (Throwable ignored) {}
          try { webUrl = view.getUrl(); } catch (Throwable ignored) {}
          String target = isHttpUrl(recorded) ? recorded
              : isHttpUrl(address) ? address
              : isHttpUrl(webUrl) ? webUrl : null;
          String host = hostOf(target);
          long now = System.currentTimeMillis();
          long interval = lastRenderCrashAt == 0 ? -1 : now - lastRenderCrashAt;
          boolean repeat = host.equals(lastRenderCrashHost)
              && now - lastRenderCrashAt < 60000;
          // browser-render-fix6: 2 秒内多个标签同时 gone 是
          // 同一次系统回收（共享渲染进程），不重复计数，
          // 免退避被同批事件推高、TG 清数据被误触发。
          boolean sameBatch = interval >= 0 && interval < 2000;
          if (!sameBatch) {
            if (now - renderCrashWindowAt > 300000) {
              renderCrashCount = 0;
              renderCrashWindowAt = now;
              renderGoneCurrentCount = 0;
              renderGoneBgCount = 0;
            }
            renderCrashCount++;
          }
          boolean wasCurrentTab = crashed == currentTab();
          if (wasCurrentTab) renderGoneCurrentCount++;
          else renderGoneBgCount++;
          lastRenderCrashHost = host;
          lastRenderCrashAt = now;
          // browser-tg-mem-fix1: 退避恢复，间隔越短等越久，
          // 给系统回收内存的时间，不立即重载重页面形成循环
          final long delayMs = renderCrashCount <= 1 ? 3000
              : renderCrashCount == 2 ? 10000
              : renderCrashCount == 3 ? 30000 : 60000;
          SpiderLog.logSync("browser-render-fix6 gone didCrash="
              + didCrash + " host=" + host + " repeat=" + repeat
              + " sameBatch=" + sameBatch
              + " wasCurrent=" + wasCurrentTab
              + " currentGone=" + renderGoneCurrentCount
              + " bgGone=" + renderGoneBgCount
              + " count=" + renderCrashCount + " intervalMs=" + interval
              + " delayMs=" + delayMs + " heap=" + heapMb()
              + " tabs=" + tabs.size());
          // browser-render-fix7: 回收瞬间系统内存证据，与启动
          // 行对比：avail 骤降/lowMemory=true 是手机整体压力。
          SpiderLog.logSync("browser-render-fix7 sysmem where=gone "
              + sysMemEvidence());
          final boolean wasCurrent = crashed == currentTab();
          final boolean incognito = crashed.incognito;
          final String targetUrl = target;
          final BrowserTab crashedTab = crashed;
          // 先释放后台标签缓存降内存，再延迟重开
          BrowserTab current = currentTab();
          for (BrowserTab tab : tabs) {
            if (tab == current || tab == crashedTab) continue;
            try { tab.webView.onPause(); } catch (Throwable ignored) {}
            try { tab.webView.clearCache(false); } catch (Throwable ignored) {}
          }
          // browser-tg-mem-fix3: TG 回收后清缓存与站点存储降
          // 渲染负担，再退避重开。browser-tg-mem-fix5: 原来
          // 正常、手机重启后才反复回收，疑 TG cookie/站点
          // 存储损坏或膨胀，加载时拖死渲染进程。第一次回收
          // 只清缓存保登录；5 分钟内第二次起连 telegram
          // cookie 一起清（需重新登录），验证是否数据问题。
          if (host != null && host.contains("telegram.org")) {
            // browser-render-fix9: TG 数据已清 cookieNames=0 仍
            // 回收，重复清数据无意义且逼用户反复重登，停掉
            // fix5 重复清 cookie/站点存储。只清缓存，登录态
            // 保留；profile 已在 App 层换干净目录验证。
            try { crashedTab.webView.clearCache(true); }
            catch (Throwable ignored) {}
            SpiderLog.logSync("browser-render-fix10 tg cache only"
                + " host=" + host + " intervalMs=" + interval
                + " profile=old heap=" + heapMb());
          }
          // browser-render-fix6: 后台标签只标记待恢复，不
          // 重开、不弹提示；切过去时 switchToTab 原位重建。
          // 多标签同时回收时只有当前标签恢复，页面不闪动。
          if (!wasCurrentTab) {
            crashedTab.renderGoneUrl = targetUrl;
            SpiderLog.logSync("browser-render-fix6 bg marked host="
                + host + " currentGone=" + renderGoneCurrentCount
                + " bgGone=" + renderGoneBgCount
                + " tabs=" + tabs.size());
            return;
          }
          if (renderRecoverScheduled) {
            crashedTab.renderGoneUrl = targetUrl;
            SpiderLog.logSync("browser-render-fix6 current already"
                + " scheduled host=" + host
                + " currentGone=" + renderGoneCurrentCount
                + " bgGone=" + renderGoneBgCount);
            return;
          }
          renderRecoverScheduled = true;
          // browser-tg-chan-fix21: the seconds shown are our own
          // recovery backoff (3/10/30/60 by repeat count), not a
          // TG-imposed wait. Say so in toast and log.
          SpiderLog.logSync("browser-tg-chan-fix21 backoff count="
              + renderCrashCount + " delayMs=" + delayMs
              + " host=" + host + " note=recovery-backoff-not-tg-timer");
          Toast.makeText(BrowserActivity_Base.this,
              "页面渲染回收，" + (delayMs / 1000)
                  + "秒后恢复（恢复退避）",
              Toast.LENGTH_LONG).show();
          new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
              try {
                renderRecoverScheduled = false;
                // browser-render-fix6: 原位重载——同位置换新
                // WebView 加载原址，不新建标签、不切标签，
                // 标签数和顺序不变，免恢复闪动。死 WebView
                // 按 Android 合同必须销毁，不能直接 loadUrl。
                BrowserTab fresh = tabs.contains(crashedTab)
                    ? replaceTabInPlace(crashedTab, targetUrl) : null;
                if (fresh != null && crashedTab == currentTab()) {
                  switchToTab(tabs.indexOf(fresh));
                }
                SpiderLog.logSync("browser-render-fix6 recovered inPlace="
                    + (fresh != null) + " host=" + hostOf(targetUrl)
                    + " currentGone=" + renderGoneCurrentCount
                    + " bgGone=" + renderGoneBgCount
                    + " heap=" + heapMb() + " tabs=" + tabs.size());
              } catch (Throwable e) {
                renderRecoverScheduled = false;
                SpiderLog.logSync("browser-render-fix6 recover fail err=" + e);
              }
            }
          }, delayMs);
        } catch (Throwable e) {
          SpiderLog.logSync("browser-tg-crash-fix1 recover fail err=" + e);
        }
      }
    });
  }

  /**
   * browser-render-fix6: 原位替换标签——同下标建新
   * ScriptBrowser/WebView 加载原址并全套接线，旧标签销毁，
   * 标签数、顺序、无痕标志不变；若旧标签是当前标签，视图
   * 和父类字段同步换到新标签。失败返回旧标签不丢页。
   */
  private BrowserTab replaceTabInPlace(BrowserTab old, String url) {
    int index = tabs.indexOf(old);
    if (index < 0 || scriptStore == null) return null;
    try {
      String startUrl = isHttpUrl(url) ? url
          : SettingsUtils.getHomePage(this);
      ScriptBrowser sb = new ScriptBrowser(this, scriptStore, startUrl);
      BrowserTab fresh = new BrowserTab(nextTabId++, sb);
      fresh.incognito = old.incognito;
      boolean wasCurrent = index == currentTabIndex;
      tabs.set(index, fresh);
      int act = activationOrder.indexOf(old);
      if (act >= 0) activationOrder.set(act, fresh);
      wireTab(fresh);
      if (wasCurrent) {
        scriptBrowser = fresh.scriptBrowser;
        showBrowserView(fresh.scriptBrowser.getBrowser());
        WebViewSettingsMgr.setCurrentWebView(fresh.webView);
        try { fresh.webView.onResume(); } catch (Throwable ignored) {}
        refreshNavBar(fresh);
        applyCookieMode();
      } else {
        try { fresh.webView.onPause(); } catch (Throwable ignored) {}
      }
      destroyTab(old);
      updateTabCountButtons();
      saveTabSession();
      SpiderLog.logSync("browser-render-fix6 replaced index=" + index
          + " wasCurrent=" + wasCurrent + " host=" + hostOf(startUrl)
          + " tabs=" + tabs.size());
      return fresh;
    } catch (Throwable e) {
      SpiderLog.logSync("browser-render-fix6 replace fail err=" + e);
      return null;
    }
  }

  /**
   * browser-tg-mem-fix5: 清 telegram 全部站点数据。Cookie
   * 无按域名删除 API，逐个 cookie 名写过期值（host-only 与
   * .telegram.org 两种 Domain 都写）；站点存储按 origin 删
   * （含 localStorage/IndexedDB/ServiceWorker 注册存储），
   * 缓存由调用方 clearCache。日志只记域名与 cookie 名个数，
   * 不记 cookie 值。清后 TG 需重新登录。
   */
  private void clearTelegramSiteData(String host, long interval) {
    String[] origins = {
        "https://webk.telegram.org",
        "https://web.telegram.org",
        "https://webz.telegram.org",
        "https://telegram.org" };
    int cookieNames = 0;
    try {
      CookieManager cm = CookieManager.getInstance();
      for (String origin : origins) {
        String cookie = null;
        try { cookie = cm.getCookie(origin); }
        catch (Throwable ignored) {}
        if (cookie == null) continue;
        for (String pair : cookie.split(";")) {
          int eq = pair.indexOf('=');
          String name = (eq > 0 ? pair.substring(0, eq) : pair).trim();
          if (name.isEmpty()) continue;
          cookieNames++;
          String expired = name + "=; Expires=Thu, 01 Jan 1970 "
              + "00:00:00 GMT; Path=/";
          try { cm.setCookie(origin, expired); }
          catch (Throwable ignored) {}
          try {
            cm.setCookie(origin, expired + "; Domain=.telegram.org");
          } catch (Throwable ignored) {}
        }
      }
      try { cm.flush(); } catch (Throwable ignored) {}
    } catch (Throwable ignored) {}
    for (String origin : origins) {
      try { WebStorage.getInstance().deleteOrigin(origin); }
      catch (Throwable ignored) {}
    }
    SpiderLog.logSync("browser-tg-mem-fix5 tg data cleared"
        + " host=" + host + " intervalMs=" + interval
        + " origins=webk,web,webz,telegram.org"
        + " cookieNames=" + cookieNames
        + " storage=deleted cache=cleared heap=" + heapMb());
  }

  /** window.close()：关对应标签（只剩一个时变主页新标签）。 */
  public void onCloseWindow(WebView window) {
    try {
      BrowserTab tab = tabForWebView(window);
      if (tab != null) closeTab(tab);
    } catch (Throwable ignored) {}
  }

  // ---- 会话恢复（P1-7）----

  /** 普通标签网址/标题变化时 Client 通知过来，顺手存会话。 */
  public void onTabNavigated(WebView view) {
    saveTabSession();
  }

  /**
   * 把普通标签会话存下来：网址+标题列表+当前下标，JSON 一份。
   * 无痕标签不进会话；全是无痕时存空（下次启动开主页）。
   * 保存时机：新建/关闭/切换标签、页面网址变化（Client 通知）、
   * onPause。恢复开关关着、或正在恢复过程中都不存（防半成品
   * 覆盖存档）。只存网址和标题，不存后退栈——WebView.saveState
   * 的 Bundle 落盘跨 WebView 版本太脆，恢复后每个标签从当前页
   * 重新加载，后退栈是空的。
   */
  private void saveTabSession() {
    try {
      if (restoringSession) return;
      if (!SettingsUtils.isRestoreSession(this)) return;
      org.json.JSONArray arr = new org.json.JSONArray();
      // 当前下标按激活栈算：最近用过的普通标签在存档里的位置
      //（当前是无痕时恢复到最近用的普通标签，而不是无痕的邻居）。
      BrowserTab recentNormal = null;
      for (int i = activationOrder.size() - 1; i >= 0; i--) {
        if (!activationOrder.get(i).incognito) {
          recentNormal = activationOrder.get(i);
          break;
        }
      }
      int current = 0;
      for (BrowserTab tab : tabs) {
        if (tab.incognito) continue;
        String url = null;
        try { url = tab.webView.getUrl(); } catch (Throwable ignored) {}
        if (url == null || url.length() == 0) {
          try { url = tab.scriptBrowser.getCurrentUrl(); } catch (Throwable ignored) {}
        }
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
          continue;
        }
        String title = null;
        try { title = tab.webView.getTitle(); } catch (Throwable ignored) {}
        org.json.JSONObject o = new org.json.JSONObject();
        o.put("url", url);
        o.put("title", title == null ? "" : title);
        if (tab == recentNormal) current = arr.length();
        arr.put(o);
      }
      if (arr.length() == 0) {
        SettingsUtils.clearTabSession(this);
        return;
      }
      org.json.JSONObject root = new org.json.JSONObject();
      root.put("tabs", arr);
      root.put("current", current);
      SettingsUtils.saveTabSession(this, root.toString());
    } catch (Throwable ignored) {}
  }

  /**
   * 启动恢复上次会话：存档里的普通标签逐个开出来（首标签复用
   * 父类已建的那个，恢复网址覆盖它的防抖主页加载；其余后台开），
   * 最后切到存档的当前下标。开关关着、没存档、存档损坏都返回
   * false，保持单标签主页原行为，绝不因恢复崩启动。恢复开着且
   * 有存档时以会话为准，主页“上次网址”选项这时不生效（没存档
   * 时照旧走主页逻辑）。
   */
  private boolean restoreSessionIfNeeded() {
    try {
      if (!SettingsUtils.isRestoreSession(this)) return false;
      String json = SettingsUtils.getTabSession(this);
      if (json == null || json.length() == 0) return false;
      org.json.JSONObject root = new org.json.JSONObject(json);
      org.json.JSONArray arr = root.optJSONArray("tabs");
      if (arr == null || arr.length() == 0) return false;

      java.util.List<String> urls = new java.util.ArrayList<String>();
      for (int i = 0; i < arr.length() && urls.size() < MAX_TABS; i++) {
        org.json.JSONObject o = arr.optJSONObject(i);
        if (o == null) continue;
        String url = o.optString("url", "");
        if (url.startsWith("http://") || url.startsWith("https://")) {
          urls.add(url);
        }
      }
      if (urls.isEmpty()) return false;
      int current = root.optInt("current", 0);
      if (current < 0 || current >= urls.size()) current = 0;

      restoringSession = true;
      try {
        // 首标签已登记并接线（普通标签），直接加载存档第一个网址。
        tabs.get(0).scriptBrowser.loadUrl(urls.get(0));
        for (int i = 1; i < urls.size(); i++) {
          openNewTab(urls.get(i), false, false);
        }
        switchToTab(current);
      } finally {
        restoringSession = false;
      }
      // 恢复完存一次，把存档规范化成实际恢复出来的样子。
      saveTabSession();
      return true;
    } catch (Throwable e) {
      restoringSession = false;
      return false;
    }
  }

  /** ⋮ 菜单“恢复上次标签”开关：关掉清存档，开着立刻存当前会话。 */
  private void toggleRestoreSession() {
    boolean enabled = !SettingsUtils.isRestoreSession(this);
    SettingsUtils.setRestoreSession(this, enabled);
    if (enabled) {
      saveTabSession();
      Toast.makeText(this, "下次启动恢复上次标签", Toast.LENGTH_SHORT).show();
    } else {
      SettingsUtils.clearTabSession(this);
      Toast.makeText(this, "下次启动只开主页", Toast.LENGTH_SHORT).show();
    }
  }

  private int dp(int v) {
    return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
  }

  /**
   * 标签列表弹窗：顶部“标签（N）”+“+ 新建”，下面卡片列表
   *（仿历史页版式）：标题+网址+右侧 ✕，当前标签 accent 描边并
   * 标“当前”。点卡片切换并关弹窗；点 ✕ 关该标签，弹窗不关、
   * 列表刷新、计数同步。
   */
  private void showTabList() {
    try {
      final SpiderTheme theme = SpiderTheme.load(this);
      int pad = dp(16);

      LinearLayout root = new LinearLayout(this);
      root.setOrientation(LinearLayout.VERTICAL);
      root.setBackgroundColor(theme.bg);
      root.setPadding(pad, pad, pad, pad);

      LinearLayout head = new LinearLayout(this);
      head.setOrientation(LinearLayout.HORIZONTAL);
      head.setGravity(Gravity.CENTER_VERTICAL);
      final TextView tvTitle = new TextView(this);
      tvTitle.setTextSize(18);
      tvTitle.setTextColor(theme.text);
      tvTitle.getPaint().setFakeBoldText(true);
      tvTitle.setLayoutParams(new LinearLayout.LayoutParams(
              0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
      head.addView(tvTitle);
      TextView tvNew = new TextView(this);
      tvNew.setText("+ 新建");
      tvNew.setTextSize(15);
      tvNew.setTextColor(theme.accent);
      // 触控区加高 + 按下涟漪（第十三批美化，顶栏文字按钮同款）。
      tvNew.setPadding(dp(12), dp(8), 0, dp(8));
      tvNew.setForeground(SpiderTheme.ripple(this, true));
      head.addView(tvNew);
      root.addView(head);

      ScrollView scroll = new ScrollView(this);
      final LinearLayout list = new LinearLayout(this);
      list.setOrientation(LinearLayout.VERTICAL);
      scroll.addView(list);
      LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
              LinearLayout.LayoutParams.MATCH_PARENT,
              LinearLayout.LayoutParams.WRAP_CONTENT);
      scrollLp.setMargins(0, dp(8), 0, 0);
      scroll.setLayoutParams(scrollLp);
      root.addView(scroll);

      final AlertDialog dialog = new AlertDialog.Builder(this)
              .setView(root)
              .create();

      final Runnable rebuild = new Runnable() {
        @Override
        public void run() {
          rebuildTabList(theme, tvTitle, list, dialog, this);
        }
      };

      tvNew.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          if (tabs.size() >= MAX_TABS) {
            Toast.makeText(BrowserActivity_Base.this,
                    "标签已满（最多 " + MAX_TABS + " 个），先关几个",
                    Toast.LENGTH_SHORT).show();
            return;
          }
          openNewTab(null, true);
          dialog.dismiss();
        }
      });

      rebuild.run();
      dialog.show();
    } catch (Throwable ignored) {}
  }

  /** 重建标签列表弹窗的卡片（关标签后刷新用）。 */
  private void rebuildTabList(SpiderTheme theme, TextView tvTitle,
          LinearLayout list, AlertDialog dialog, Runnable rebuild) {
    tvTitle.setText("标签（" + tabs.size() + "）");
    list.removeAllViews();
    for (BrowserTab tab : tabs) {
      list.addView(buildTabCard(theme, tab, rebuild, dialog));
    }
  }

  /** 标签列表里的一张卡片：标题+网址+✕，当前标签 accent 描边。 */
  private View buildTabCard(final SpiderTheme theme, final BrowserTab tab,
          final Runnable rebuild, final AlertDialog dialog) {
    boolean isCurrent = tab == currentTab();

    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.HORIZONTAL);
    card.setGravity(Gravity.CENTER_VERTICAL);
    card.setBackground(isCurrent
            ? SpiderTheme.roundedStroke(this, theme.card, theme.accent, 12)
            : SpiderTheme.card(this, theme, 12));
    // 按下涟漪（圆形扩散，不溢出圆角四角）。
    card.setForeground(SpiderTheme.ripple(this, true));
    int p = dp(12);
    card.setPadding(p, p, dp(4), p);
    LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
    cardLp.setMargins(0, dp(8), 0, 0);
    card.setLayoutParams(cardLp);

    LinearLayout texts = new LinearLayout(this);
    texts.setOrientation(LinearLayout.VERTICAL);
    texts.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

    String title = null;
    String url = null;
    try { title = tab.webView.getTitle(); } catch (Throwable ignored) {}
    try { url = tab.webView.getUrl(); } catch (Throwable ignored) {}
    if (url == null || url.length() == 0) {
      try { url = tab.scriptBrowser.getCurrentUrl(); } catch (Throwable ignored) {}
    }
    if (title == null || title.length() == 0) title = url;
    if (title == null || title.length() == 0) title = "新标签";
    if (url == null) url = "";

    LinearLayout titleRow = new LinearLayout(this);
    titleRow.setOrientation(LinearLayout.HORIZONTAL);
    titleRow.setGravity(Gravity.CENTER_VERTICAL);
    TextView tvTitle = new TextView(this);
    tvTitle.setText(title);
    tvTitle.setTextSize(16);
    tvTitle.setTextColor(theme.text);
    tvTitle.setSingleLine(true);
    tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
    tvTitle.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
    titleRow.addView(tvTitle);
    if (tab.incognito) {
      // 无痕徽标：accent 底 + accentText 字（白字压 amber 的
      // accent 对比只有约 2:1，accentText 是主题备好的深色字），
      // 跟“当前”的 accent 字区分开。
      TextView tvIncognito = new TextView(this);
      tvIncognito.setText("无痕");
      tvIncognito.setTextSize(12);
      tvIncognito.setTextColor(theme.accentText);
      tvIncognito.setBackground(SpiderTheme.rounded(this, theme.accent, 8));
      tvIncognito.setPadding(dp(6), dp(1), dp(6), dp(1));
      LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
              LinearLayout.LayoutParams.WRAP_CONTENT,
              LinearLayout.LayoutParams.WRAP_CONTENT);
      badgeLp.setMargins(dp(8), 0, 0, 0);
      tvIncognito.setLayoutParams(badgeLp);
      titleRow.addView(tvIncognito);
    }
    if (isCurrent) {
      TextView tvCurrent = new TextView(this);
      tvCurrent.setText("当前");
      tvCurrent.setTextSize(12);
      tvCurrent.setTextColor(theme.accent);
      tvCurrent.setPadding(dp(8), 0, 0, 0);
      titleRow.addView(tvCurrent);
    }
    texts.addView(titleRow);

    TextView tvUrl = new TextView(this);
    tvUrl.setText(url);
    tvUrl.setTextSize(13);
    tvUrl.setTextColor(theme.textSub);
    tvUrl.setSingleLine(true);
    tvUrl.setEllipsize(android.text.TextUtils.TruncateAt.END);
    texts.addView(tvUrl);

    card.addView(texts);

    TextView btnClose = new TextView(this);
    btnClose.setText("✕");
    btnClose.setTextSize(18);
    btnClose.setTextColor(theme.textSub);
    btnClose.setGravity(Gravity.CENTER);
    btnClose.setForeground(SpiderTheme.ripple(this, true));
    btnClose.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
    btnClose.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        closeTab(tab);
        rebuild.run();
      }
    });
    card.addView(btnClose);

    card.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        int index = tabs.indexOf(tab);
        if (index >= 0) switchToTab(index);
        dialog.dismiss();
      }
    });

    return card;
  }

  @Override
  public void onNewIntent (Intent in) {
    super.onNewIntent(in);
    processIntent(in);
  }

  @Override
  public void setContentView(View view) {
    // 只有浏览器主视图（任一标签的整套视图）才加顶部标签栏
    //（浏览/影视/阅读）：脚本列表、脚本编辑器那两个子页面不加。
    if (isBrowserView(view)) {
      showBrowserView(view);
    } else {
      // 子页面视图若还挂在旧 parent 上，先摘再 setContentView，
      // 防 "child already has a parent" 崩溃。
      if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
      browserWrapperShown = false;
      super.setContentView(view);
    }
  }

  /** 这个视图是不是某个标签的浏览器整套视图。 */
  private boolean isBrowserView(View view) {
    if (view == null) return false;
    for (BrowserTab tab : tabs) {
      if (tab.scriptBrowser.getBrowser() == view) return true;
    }
    // 首个标签登记进 tabs 之前（父类 onCreate 里 openScriptBrowser
    // 先 setContentView），靠父类字段认。
    return scriptBrowser != null && view == scriptBrowser.getBrowser();
  }

  /** 建浏览器外壳（容器），只建一次；顶部标签栏在显示时建/重建。 */
  private void ensureBrowserWrapper() {
    if (browserWrapper != null) return;
    browserWrapper = new LinearLayout(this);
    browserWrapper.setOrientation(LinearLayout.VERTICAL);
    browserContainer = new FrameLayout(this);
    browserWrapper.addView(browserContainer, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
  }

  /**
   * 把某个标签的整套视图放进容器并显示浏览器外壳。切标签、从脚本
   * 列表/编辑器返回、父类 openScriptBrowser 都走这里：外壳只建
   * 一次，换子视图前先摘 parent（沿用第一批已验证的崩溃修复手法）。
   */
  private void showBrowserView(View view) {
    ensureBrowserWrapper();
    if (view.getParent() != browserContainer) {
      if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
      browserContainer.removeAllViews();
      view.setLayoutParams(new FrameLayout.LayoutParams(
              FrameLayout.LayoutParams.MATCH_PARENT,
              FrameLayout.LayoutParams.MATCH_PARENT));
      browserContainer.addView(view);
    }
    if (!browserWrapperShown) {
      // browser-notop-fix1: 浏览页去掉顶部影视/阅读/浏览三段按钮，
      // 主页图标行已有影视/阅读，网页浏览时点工具栏主页回荷塘
      // 主页再切换；影视/阅读页顶部三段保留，可切回浏览。
      if (tabBarView != null) {
        browserWrapper.removeView(tabBarView);
        tabBarView = null;
      }
      super.setContentView(browserWrapper);
      browserWrapperShown = true;
      SpiderLog.log("browser-notop-fix1 top tabs removed");
    }
    // 工具栏按当前主题着色，跟标签栏一个色系，不突兀。
    ScriptBrowser sb = scriptBrowserForView(view);
    if (sb != null) applyBrowserToolbarTheme(sb, SpiderTheme.load(this));
    ensureBrowserHome();
    updateBrowserHomeVisibility();
  }

  // browser-home-fix1: 建主页覆盖层并挂到容器最上层（只建一次）。
  private void ensureBrowserHome() {
    if (browserContainer == null) return;
    if (browserHomeView == null) {
      BrowserHome[] holder = new BrowserHome[1];
      browserHomeView = BrowserHome.build(this, browserHomeCallbacks(), holder);
      browserHome = holder[0];
      browserHomeView.setVisibility(View.GONE);
    }
    if (browserHomeView.getParent() != browserContainer) {
      if (browserHomeView.getParent() != null)
        ((ViewGroup) browserHomeView.getParent()).removeView(browserHomeView);
      browserContainer.addView(browserHomeView, new FrameLayout.LayoutParams(
              FrameLayout.LayoutParams.MATCH_PARENT,
              FrameLayout.LayoutParams.MATCH_PARENT));
    } else {
      browserHomeView.bringToFront();
    }
    homeCheckHandler.removeCallbacks(homeCheckRunnable);
    homeCheckHandler.postDelayed(homeCheckRunnable, 600);
  }

  private void updateBrowserHomeVisibility() {
    if (browserHomeView == null) return;
    boolean show = homeForced;
    if (!show) {
      BrowserTab tab = currentTab();
      String url = null;
      try { if (tab != null) url = tab.webView.getUrl(); } catch (Throwable ignored) {}
      show = url == null || url.length() == 0
              || "about:blank".equals(url)
              || url.equals(SettingsUtils.getHomePage(this));
    }
    int vis = show ? View.VISIBLE : View.GONE;
    if (browserHomeView.getVisibility() != vis) {
      browserHomeView.setVisibility(vis);
      SpiderLog.log("browser-home-fix2 visible=" + show);
    }
    if (show && browserHome != null) browserHome.refresh();
  }

  private BrowserHome.Callbacks browserHomeCallbacks() {
    return new BrowserHome.Callbacks() {
      @Override public void onSpider() {
        homeForced = false;
        MainTabs.switchTab(BrowserActivity_Base.this, MainTabs.TAB_SPIDER);
      }
      @Override public void onReading() {
        homeForced = false;
        MainTabs.switchTab(BrowserActivity_Base.this, MainTabs.TAB_READING);
      }
      @Override public void onBookmarks() {
        startActivity(new Intent(BrowserActivity_Base.this, BrowserBookmarkActivity.class));
      }
      @Override public void onHistory() {
        startActivity(new Intent(BrowserActivity_Base.this, BrowserHistoryActivity.class));
      }
      @Override public void onSettings() {
        startActivity(new Intent(BrowserActivity_Base.this, SettingsActivity.class));
      }
      @Override public void onSearch(String input) {
        BrowserTab tab = currentTab();
        if (tab == null) return;
        homeForced = false;
        openAddressInput(tab, input);
        if (browserHomeView != null) browserHomeView.setVisibility(View.GONE);
      }
      @Override public void onScan() {
        Toast.makeText(BrowserActivity_Base.this,
                "扫码还没接入，先用搜索框粘贴网址", Toast.LENGTH_SHORT).show();
      }
      @Override public void onPlayHistory() {
        startActivity(new Intent(BrowserActivity_Base.this,
                com.github.warren_bank.webmonkey.spider.PlayHistoryActivity.class));
      }
      @Override public void onVpmPlugins() {
        // home-group-fix1: 影视插件 .vpm，和影视菜单同一入口
        startActivity(new Intent(BrowserActivity_Base.this,
                com.github.warren_bank.webmonkey.spider.VpmPluginActivity.class));
      }
      @Override public void onWebPlugins() {
        // home-group-fix1: 浏览器网页插件
        BrowserPlugins.show(BrowserActivity_Base.this);
      }
      @Override public void onHome() {
        homeForced = true;
        updateBrowserHomeVisibility();
      }
      @Override public void onTabs() { showTabList(); }
      @Override public void onMenu(View anchor) { showBrowserMenu(anchor); }
      @Override public int bookmarkCount() {
        try { return BrowserBookmarks.load(BrowserActivity_Base.this).size(); }
        catch (Throwable e) { return 0; }
      }
      @Override public int playHistoryCount() {
        try {
          return com.github.warren_bank.webmonkey.spider.PlayHistory
                  .list(BrowserActivity_Base.this).size();
        } catch (Throwable e) { return 0; }
      }
      @Override public int historyCount() {
        try { return BrowserHistory.load(BrowserActivity_Base.this).size(); }
        catch (Throwable e) { return 0; }
      }
      @Override public int webPluginCount() {
        try {
          at.pardus.android.webview.gm.store.ScriptStore store =
                  getPluginScriptStore();
          if (store == null) return 0;
          at.pardus.android.webview.gm.model.Script[] all = store.getAll();
          return all == null ? 0 : all.length;
        } catch (Throwable e) { return 0; }
      }
      @Override public int vpmPluginCount() {
        int n = 0;
        try {
          java.io.File dl = Environment.getExternalStoragePublicDirectory(
                  Environment.DIRECTORY_DOWNLOADS);
          java.io.File[] dirs = new java.io.File[]{
                  new java.io.File(dl, "lz/plugins"), dl};
          for (java.io.File d : dirs) {
            java.io.File[] fs = d.listFiles();
            if (fs == null) continue;
            for (java.io.File f : fs)
              if (f.getName().toLowerCase(Locale.US).endsWith(".vpm")) n++;
          }
        } catch (Throwable ignored) {}
        return n;
      }
      @Override public int tabCount() { return Math.max(1, tabs.size()); }
    };
  }

  /** 浏览器视图对应的 ScriptBrowser（主题着色用）。 */
  private ScriptBrowser scriptBrowserForView(View view) {
    for (BrowserTab tab : tabs) {
      if (tab.scriptBrowser.getBrowser() == view) return tab.scriptBrowser;
    }
    return scriptBrowser;
  }

  /** 工具栏/查找栏向量图标按主题色着色（第十三批美化）。 */
  private void tintIcon(View v, int color) {
    if (v instanceof ImageView) ((ImageView) v).setColorFilter(color);
  }

  private static int mixColor(int a, int b, float t) {
    int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
    int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
    int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
    return 0xFF000000 | (r << 16) | (g << 8) | bl;
  }

  // 公共主题入口（⋮ 菜单一级）：主题是三页共用的，影视里的
  // 🎨 抽屉保留，这里再加一个外面入口，选完顶栏/工具栏即时换色。
  private void showThemePicker() {
    try {
      SpiderTheme cur = SpiderTheme.load(this);
      String[] labels = new String[SpiderTheme.ALL.length];
      int checked = 0;
      for (int i = 0; i < SpiderTheme.ALL.length; i++) {
        labels[i] = SpiderTheme.ALL[i].label;
        if (SpiderTheme.ALL[i].key.equals(cur.key)) checked = i;
      }
      new AlertDialog.Builder(this)
              .setTitle("主题背景（公共）")
              .setSingleChoiceItems(labels, checked,
                      new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                          SpiderTheme.saveTheme(BrowserActivity_Base.this,
                                  SpiderTheme.ALL[which].key);
                          SpiderTheme theme = SpiderTheme.load(BrowserActivity_Base.this);
                          if (tabBarView != null) {
                            MainTabs.styleTabBar(tabBarView, MainTabs.TAB_BROWSE,
                                    theme.topBg, theme.text, theme.textSub,
                                    theme.accent, theme.border);
                          }
                          BrowserTab tab = currentTab();
                          if (tab != null) {
                            applyBrowserToolbarTheme(tab.scriptBrowser, theme);
                          }
                          d.dismiss();
                        }
                      })
              .setNegativeButton("取消", null)
              .show();
    } catch (Throwable ignored) {}
  }

  // 浏览器工具栏（地址栏那一行）按 SpiderTheme 着色：工具栏底=顶栏底、
  // 地址 pill=输入框底、字=主字、提示=次字、分割线=边框色、刷新=次字。
  // 工具栏的视图从 ScriptBrowser 拿（库里才能用 R.id，App 侧的 R 里
  // 没有库布局的 id，直接写 R.id.browserToolbar 会编不过）。
  // 着色失败（视图拿不到之类）也不能把浏览器弄崩，包一层 try。
  private void applyBrowserToolbarTheme(ScriptBrowser sb, SpiderTheme theme) {
    try {
      if (sb == null) return;
      View toolbar = sb.getToolbar();
      if (toolbar != null) toolbar.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{theme.topBg | 0xFF000000, mixColor(theme.topBg, theme.accent, 0.55f)}));
      // 地址 pill 加 border 描边（第十三批美化）：purewhite 下
      // inputBg 只有 5% 黑、无描边时几乎看不见边界。
      View pill = sb.getAddressPill();
      if (pill != null) {
        pill.setBackground(SpiderTheme.roundedStroke(this, theme.inputBg, theme.border, 20));
      }
      EditText addressField = sb.getAddressField();
      if (addressField != null) {
        addressField.setTextColor(theme.text);
        addressField.setHintTextColor(theme.textSub);
      }
      View divider = sb.getToolbarDivider();
      if (divider != null) divider.setBackgroundColor(Color.TRANSPARENT);
      // 工具栏/查找栏按钮已是线性向量图标（第十三批美化），统一
      // 按主题 textSub 着色；锁图标同色，警告态 refreshNavBar 里
      // 改 accent 提醒。
      tintIcon(sb.getReloadButton(), theme.text);
      tintIcon(sb.getMenuButton(), theme.text);
      tintIcon(sb.getBackButton(), theme.text);
      tintIcon(sb.getForwardButton(), theme.text);
      tintIcon(sb.getHomeButton(), theme.text);
      tintIcon(sb.getLockIcon(), theme.text);
      // 标签计数：数字 textSub，描边框跟主题走（原来静态图写死
      // #8A8A8A）：透明底 + 1.5dp textSub 描边 + 圆角 6dp，
      // inset 5dp 与原 tab_count_bg 一致，占位仍 38dp。
      TextView btnTabs = (TextView) sb.getTabsButton();
      if (btnTabs != null) {
        btnTabs.setTextColor(theme.text);
        GradientDrawable countBox = new GradientDrawable();
        countBox.setShape(GradientDrawable.RECTANGLE);
        countBox.setColor(Color.TRANSPARENT);
        countBox.setStroke(Math.round(1.5f * getResources().getDisplayMetrics().density),
                theme.textSub);
        countBox.setCornerRadius(dp(6));
        int inset = dp(5);
        btnTabs.setBackground(new InsetDrawable(countBox, inset, inset, inset, inset));
      }
      // 加载进度条跟主题 accent（原来没设 tint，11 款主题全是
      // 平台默认色）。
      View progress = sb.getProgressBar();
      if (progress instanceof ProgressBar) {
        ((ProgressBar) progress).setProgressTintList(
                ColorStateList.valueOf(theme.accent));
      }
      // 页内查找栏同款着色：底=顶栏底、输入框套同款描边 pill
      //（跟地址栏一个语言）、输入字=主字、提示/计数=次字。
      View findBar = sb.getFindBar();
      if (findBar != null) findBar.setBackgroundColor(theme.topBg);
      EditText findField = sb.getFindField();
      if (findField != null) {
        findField.setBackground(
                SpiderTheme.roundedStroke(this, theme.inputBg, theme.border, 20));
        findField.setTextColor(theme.text);
        findField.setHintTextColor(theme.textSub);
      }
      TextView findCount = (TextView) sb.getFindCount();
      if (findCount != null) findCount.setTextColor(theme.textSub);
      tintIcon(sb.getFindPrevButton(), theme.textSub);
      tintIcon(sb.getFindNextButton(), theme.textSub);
      tintIcon(sb.getFindCloseButton(), theme.textSub);
      // 下拉刷新指示行 + 地址栏联想容器同款着色（联想行是动态建的，
      // 建的时候按当前主题取色，见 updateSuggestions）。
      TextView pullIndicator = (TextView) sb.getPullIndicator();
      if (pullIndicator != null) {
        pullIndicator.setBackgroundColor(theme.topBg);
        pullIndicator.setTextColor(theme.textSub);
      }
      View suggestList = sb.getSuggestList();
      if (suggestList != null) suggestList.setBackgroundColor(theme.topBg);
    } catch (Throwable ignored) {}
  }

  @Override
  public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode,
          Configuration newConfig) {
    super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
    // 进小窗只留网页（视频）：标签栏和工具栏都藏，网页铺满小窗；出小窗恢复。
    // scriptBrowser 始终是当前标签，藏/恢复的都是它的工具栏。
    int vis = isInPictureInPictureMode ? View.GONE : View.VISIBLE;
    if (tabBarView != null) tabBarView.setVisibility(vis);
    if (scriptBrowser != null) {
      BrowserTab current = currentTab();
      View toolbar = scriptBrowser.getToolbar();
      if (toolbar != null) toolbar.setVisibility(vis);
      View divider = scriptBrowser.getToolbarDivider();
      if (divider != null) divider.setVisibility(vis);
      // 进度条随工具栏一起藏；出小窗时只在当前标签还在加载时才恢复。
      View progress = scriptBrowser.getProgressBar();
      if (progress != null) {
        progress.setVisibility(isInPictureInPictureMode
                ? View.GONE
                : (current != null && current.loading ? View.VISIBLE : View.GONE));
      }
      // 地址栏联想是瞬时下拉：进小窗藏，出小窗不自动恢复（重新
      // 输入再出）；下拉指示行收起，免得高度残留。
      View suggestList = scriptBrowser.getSuggestList();
      if (suggestList != null && isInPictureInPictureMode) {
        suggestList.setVisibility(View.GONE);
      }
      if (isInPictureInPictureMode && current != null) {
        collapsePullIndicator(current);
      }
      // 页内查找栏同理：进小窗藏，出小窗只在当前标签开着时才恢复。
      View findBar = scriptBrowser.getFindBar();
      if (findBar != null) {
        findBar.setVisibility(isInPictureInPictureMode
                ? View.GONE
                : (current != null && current.findBarOpen ? View.VISIBLE : View.GONE));
      }
    }
  }

  // 预见性返回回调在父类 WebViewGmImpl 注册，统一进 handleBackPressed；
  // 这里覆写加浏览器自己的层（查找栏/关标签），其余交父类 placeHistory。
  @Override
  protected boolean handleBackPressed() {
    BrowserTab current = currentTab();
    // 页内查找栏开着时，返回键先关查找栏（清高亮），不退页面。
    if (current != null && current.findBarOpen) {
      hideFindBar(current);
      return true;
    }
    // 多标签：当前标签没后退栈（比如刚开的新标签）且还有别的
    // 标签时，返回键关掉当前标签、切回最近用过的那个，不走父类
    // 的 placeHistory（不然会跳去脚本列表/退出，很反直觉）。
    if (current != null && tabs.size() > 1 && !current.webView.canGoBack()) {
      closeTab(current);
      return true;
    }
    return super.handleBackPressed();
  }

  @Override
  protected void onPause() {
    // 会话存档：退后台/去影视阅读前把普通标签存下来（恢复开关
    // 关着时 saveTabSession 自己跳过）。
    saveTabSession();
    // 父类 onPause 会把当前网址存成 lastUrl（主页“上次网址”用）；
    // 当前是无痕标签时不能把无痕网址存进去，先记下旧值、父类
    // 存完再还原。
    BrowserTab current = currentTab();
    String savedLastUrl = (current != null && current.incognito)
            ? SettingsUtils.getLastUrl(this) : null;
    // 去影视/阅读或退后台：先停掉所有标签的加载，再走父类
    //（父类存 lastUrl、停当前标签、关脚本库）。不停后台标签的话，
    // 它加载完查脚本会撞已关闭的脚本库。
    // sniff-cdrm-js: the CCTV page is the descrambler; while mpv
    // plays its MSE output the page must keep loading/playing.
    if (!CdrmMseStream.isActive() && !TgStreamRelay.isActive()) {
      for (BrowserTab tab : tabs) {
        try { tab.webView.stopLoading(); } catch (Throwable ignored) {}
      }
    }
    super.onPause();
    if (savedLastUrl != null) {
      SettingsUtils.setLastUrl(this, savedLastUrl);
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    // browser-render-fix10: 前台保活防 importance 降到 400
    // 被系统回收渲染进程；服务随浏览器存活，onDestroy 才停。
    BrowserKeepAliveService.start(this);
    SpiderLog.logSync("browser-render-fix10 keepalive start "
        + sysMemEvidence());
    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
      @Override public void run() {
        SpiderLog.logSync("browser-render-fix10 keepalive after2s "
            + sysMemEvidence());
      }
    }, 2000);
    // 父类已开脚本库 + resumeTimers（进程级）；只恢复当前标签的
    // WebView，后台标签保持 onPause 状态（省电、不出声）。
    BrowserTab current = currentTab();
    applyExclusiveRendererPolicy("resume");
    if (current != null) {
      try { current.webView.onResume(); } catch (Throwable ignored) {}
    }
    // Cookie 开关按当前标签重申（别的页面如 AI 写源可能改过它）。
    applyCookieMode();
  }

  @Override
  protected void onDestroy() {
    try { BrowserKeepAliveService.stop(this); } catch (Throwable ignored) {}
    SpiderLog.logSync("browser-render-fix10 keepalive stop "
        + sysMemEvidence());
    super.onDestroy();
  }

  @Override
  public boolean onCreateOptionsMenu(Menu menu) {
    super.onCreateOptionsMenu(menu);

    // only enable backup and restore when SAF is available
    if (Build.VERSION.SDK_INT < 19) {
      MenuItem menu_database_backup  = menu.findItem(R.id.menu_database_backup);
      MenuItem menu_database_restore = menu.findItem(R.id.menu_database_restore);

      menu_database_backup.setVisible(false);
      menu_database_restore.setVisible(false);
    }

    return true;
  }

  @Override
  public boolean onOptionsItemSelected(MenuItem item) {
    if (item.getItemId() == R.id.menu_bookmark_add) {
      // 收藏当前页：先选文件夹（P2-4），已收藏的选文件夹是移动。
      showBookmarkAddDialog();
      return true;
    } else if (item.getItemId() == R.id.menu_bookmarks) {
      Intent in = new Intent(BrowserActivity_Base.this, BrowserBookmarkActivity.class);
      startActivity(in);
      return true;
    } else if (item.getItemId() == R.id.menu_history) {
      Intent in = new Intent(BrowserActivity_Base.this, BrowserHistoryActivity.class);
      startActivity(in);
      return true;
    } else if (item.getItemId() == R.id.menu_downloads) {
      Intent in = new Intent(BrowserActivity_Base.this, BrowserDownloadsActivity.class);
      startActivity(in);
      return true;
    } else if (item.getItemId() == R.id.menu_new_tab) {
      openNewTab(null, true);
      return true;
    } else if (item.getItemId() == R.id.menu_new_incognito_tab) {
      openNewTab(null, true, true);
      return true;
    } else if (item.getItemId() == R.id.menu_restore_session) {
      toggleRestoreSession();
      return true;
    } else if (item.getItemId() == R.id.menu_find) {
      showFindBar();
      return true;
    } else if (item.getItemId() == R.id.menu_desktop) {
      toggleDesktopMode();
      return true;
    } else if (item.getItemId() == R.id.menu_night_mode) {
      toggleNightMode();
      return true;
    } else if (item.getItemId() == R.id.menu_textzoom) {
      showTextZoomDialog();
      return true;
    } else if (item.getItemId() == R.id.menu_search_engine) {
      showSearchEngineDialog();
      return true;
    } else if (item.getItemId() == R.id.menu_clear_data) {
      showClearDataDialog();
      return true;
    } else if (item.getItemId() == R.id.menu_adblock) {
      toggleAdBlock();
      return true;
    } else if (item.getItemId() == R.id.menu_adblock_whitelist) {
      toggleAdBlockWhitelist();
      return true;
    } else if (item.getItemId() == R.id.menu_edge_gesture) {
      toggleEdgeGesture();
      return true;
    } else if (item.getItemId() == R.id.menu_add_home) {
      addToHomeScreen();
      return true;
    } else if (item.getItemId() == R.id.menu_print) {
      printCurrentPage();
      return true;
    } else if (item.getItemId() == R.id.menu_reader) {
      openReaderMode();
      return true;
    } else if (item.getItemId() == R.id.menu_translate_selection) {
      BrowserTab current = currentTab();
      if (current != null) {
        BrowserTranslate.translateSelection(this, current.webView,
                current.incognito, openAiSettings());
      }
      return true;
    } else if (item.getItemId() == R.id.menu_translate_page) {
      translateWholePage();
      return true;
    } else if (item.getItemId() == R.id.menu_plugins) {
      // 插件管理（browser-plugin-fix1）：油猴脚本列表/开关/安装，
      // 内置划词翻译插件默认关闭在这里开启。
      BrowserPlugins.show(BrowserActivity_Base.this);
      return true;
    } else if (item.getItemId() == R.id.menu_extract_cookie) {
      showCookieDialog();
      return true;
    } else if (item.getItemId() == R.id.menu_copy_url) {
      String url = currentUrl();
      if (url == null || url.length() == 0) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      } else {
        copyText(url);
        Toast.makeText(this, "网址已复制", Toast.LENGTH_SHORT).show();
      }
      return true;
    } else if (item.getItemId() == R.id.menu_share) {
      String url = currentUrl();
      if (url == null || url.length() == 0) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      } else {
        Intent in = new Intent(Intent.ACTION_SEND);
        in.setType("text/plain");
        in.putExtra(Intent.EXTRA_TEXT, url);
        startActivity(Intent.createChooser(in, "分享网址"));
      }
      return true;
    } else if (item.getItemId() == R.id.menu_open_in_browser) {
      // fix42：在系统浏览器中打开——顽固的人机验证退路。真 Chrome 里过
      // 验证一般能成；但注意 Cookie 留在 Chrome 里、回不到本 App，
      // 只能看，不能接着在 App 里用（要 Cookie 回流得走嗅探器的验证弹窗）。
      String url = currentUrl();
      if (url == null || url.length() == 0) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      } else {
        try {
          Intent in = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
          startActivity(in);
        } catch (ActivityNotFoundException e) {
          Toast.makeText(this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
          Toast.makeText(this, "打不开系统浏览器", Toast.LENGTH_SHORT).show();
        }
      }
      return true;
    } else if (item.getItemId() == R.id.menu_update_scripts) {
      WmScriptUpdateMgr.run_check_now(BrowserActivity_Base.this, scriptStore);
      return true;
    } else if (item.getItemId() == R.id.menu_remove_cookies) {
      WebViewSettingsMgr.removeAllCookies();
      return true;
    } else if (item.getItemId() == R.id.menu_play_history) {
      // play-history-fix1: 影视播放历史
      startActivity(new Intent(BrowserActivity_Base.this,
              com.github.warren_bank.webmonkey.spider.PlayHistoryActivity.class));
      return true;
    } else if (item.getItemId() == R.id.menu_vpm_plugins) {
      // vpm-host-fix1: .vpm plugin page
      startActivity(new Intent(BrowserActivity_Base.this,
              com.github.warren_bank.webmonkey.spider.VpmPluginActivity.class));
      return true;
    } else if (item.getItemId() == R.id.menu_sftp) {
      startActivity(new Intent(BrowserActivity_Base.this, com.github.warren_bank.webmonkey.spider.SftpActivity.class));
      return true;
    } else if (item.getItemId() == R.id.menu_media3_play) {
      playCurrentVideoWithMedia3();
      return true;
    } else if (item.getItemId() == R.id.menu_media3_sniff_list) {
      showSniffList();
      return true;
    } else if (item.getItemId() == R.id.menu_sniff_direct) {
      toggleSniffDirectPlay();
      return true;
    } else if (prefKeyForMenu(item.getItemId()) != null) {
      // menu-pref-dialog-fix1: 点设置项直接弹框，不进设置界面。
      showPrefDialog(prefKeyForMenu(item.getItemId()));
      return true;
    } else if (item.getItemId() == R.id.menu_database_backup) {
      BackupRestoreHelper.chooseBackupFile(BrowserActivity_Base.this, getDbFilename());
      return true;
    } else if (item.getItemId() == R.id.menu_database_restore) {
      BackupRestoreHelper.chooseRestoreFile(BrowserActivity_Base.this, getDbFilename());
      return true;
    } else if (item.getItemId() == R.id.menu_test_pattern) {
      Intent in = new Intent(BrowserActivity_Base.this, TestPatternActivity.class);
      startActivity(in);
      return true;
    } else if (item.getItemId() == R.id.menu_pip) {
      // 小窗播放：把浏览器缩成小窗，视频继续播（像 Chrome 的画中画）。
      // 16:9 是常见视频比例；进小窗后标签栏和工具栏会藏起来只留网页。
      try {
        PictureInPictureParams params = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(16, 9)).build();
        enterPictureInPictureMode(params);
      } catch (Throwable e) {
        try { enterPictureInPictureMode(); } catch (Throwable ignored) {}
      }
      return true;
    } else if (item.getItemId() == R.id.menu_ai_writer) {
      // AI 写源（fix43）：底部浮出写源面板，当前页就是分析页。
      toggleAiWriter();
      return true;
    } else if (item.getItemId() == R.id.menu_select_line) {
      // 选择线路（fix60）：线路从影视源弹窗挪到浏览器菜单里了，点这里
      // 选一条线路（lines.json 里的线路 + 内置线路），选好再进影视，
      // 影视里就是这条线路的全部源。
      showLinePicker();
      return true;
    } else if (item.getItemId() == R.id.menu_exit) {
      exit();
      return true;
    } else {
      return super.onOptionsItemSelected(item);
    }
  }

  /** AI 写源面板开关（fix43）。多标签下它绑建它时那个标签的
   * WebView，切了标签再开要按当前 WebView 重建。 */
  private void toggleAiWriter() {
    try {
      WebView currentWebView = scriptBrowser == null ? null : scriptBrowser.getWebView();
      if (currentWebView == null) {
        Toast.makeText(this, "浏览器还没准备好", Toast.LENGTH_SHORT).show();
        return;
      }
      if (aiSourceWriter == null || aiSourceWriterWebView != currentWebView) {
        aiSourceWriter = new AiSourceWriter(this, currentWebView);
        aiSourceWriterWebView = currentWebView;
      }
      aiSourceWriter.togglePanel();
    } catch (Throwable e) {
      Toast.makeText(this, "AI 写源打开失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 选择线路（fix60）：浏览器 ⋮ 菜单里的入口。列表就是 lines.json 里的
   * 线路 + 内置线路（复用 SpiderLine.scanLocalLines，不另起一套读取；
   * 打开前先清一次缓存，改了 lines.json 不用重启就能看到新线路）。
   * 点一条线路 = 立即选定（见 applyPickedLine），只点一下；选好再进
   * 影视，影视里就是这条线路的全部源。
   */
  private void showLinePicker() {
    try {
      SpiderLine.refreshLocalLines();
      final List<SpiderLine.Line> lines = SpiderLine.scanLocalLines();
      final SpiderLine.Line current = SpiderLine.getSavedLine(this);
      SpiderSheet.showLineSheet(this, SpiderTheme.load(this), lines, current,
              new SpiderSheet.LineSheetListener() {
                @Override
                public void onLineSelected(SpiderLine.Line line) {
                  applyPickedLine(line);
                }
              });
    } catch (Throwable e) {
      Toast.makeText(this, "线路列表打不开", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 选定一条线路：后台线程里存下来并应用配置（读配置、换共用 SiteApi）。
   * 点的已经是当前线路就只提示、不重做。应用失败（lines.json 没了、
   * 配置读不出）时把保存的线路改回原来那条，留在原线路继续用，不卡死。
   */
  private void applyPickedLine(final SpiderLine.Line picked) {
    if (picked == null) return;
    final SpiderLine.Line oldLine = SpiderLine.getSavedLine(this);
    if (picked.toPref().equals(oldLine.toPref())) {
      Toast.makeText(this, "已经是" + picked.name, Toast.LENGTH_SHORT).show();
      return;
    }
    new Thread(new Runnable() {
      @Override
      public void run() {
        SpiderLine.saveLine(BrowserActivity_Base.this, picked);
        final boolean ok = SpiderLine.applyLine(BrowserActivity_Base.this);
        runOnUiThread(new Runnable() {
          @Override
          public void run() {
            if (ok) {
              SpiderLog.log("native line browser switch ok: " + picked.toPref());
              Toast.makeText(BrowserActivity_Base.this,
                      "已切到" + picked.name, Toast.LENGTH_SHORT).show();
            } else {
              // 失败：保存的线路改回原来那条（applyLine 本来就没动共用
              // SiteApi，再调一次只是让它的缓存和保存的线路对上）。
              SpiderLine.saveLine(BrowserActivity_Base.this, oldLine);
              SpiderLine.applyLine(BrowserActivity_Base.this);
              SpiderLog.log("native line browser switch fail: " + picked.toPref()
                      + ", stay on " + oldLine.toPref());
              Toast.makeText(BrowserActivity_Base.this,
                      "线路加载失败，已留在" + oldLine.name, Toast.LENGTH_LONG).show();
            }
          }
        });
      }
    }).start();
  }

  // ---- 浏览器基础功能（收藏 / Cookie / 复制 / 分享）----

  private String currentUrl() {
    try {
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        return scriptBrowser.getWebView().getUrl();
      }
    } catch (Throwable ignored) {}
    return null;
  }

  private String currentTitle() {
    try {
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        String t = scriptBrowser.getWebView().getTitle();
        if (t != null && t.length() > 0) return t;
      }
    } catch (Throwable ignored) {}
    return null;
  }

  private void copyText(String s) {
    try {
      ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("text", s));
    } catch (Throwable ignored) {}
  }

  /** 提取 Cookie：把当前站的 Cookie 显示出来，点“复制”拷走。 */
  private void showCookieDialog() {
    String url = currentUrl();
    if (url == null || url.length() == 0) {
      Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      return;
    }
    String cookie = null;
    try { cookie = CookieManager.getInstance().getCookie(url); } catch (Throwable ignored) {}
    if (cookie == null || cookie.length() == 0) {
      Toast.makeText(this, "当前站没有 Cookie", Toast.LENGTH_SHORT).show();
      return;
    }
    final String text = cookie;
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(14);
    tv.setTextIsSelectable(true);
    int p = (int) (16 * getResources().getDisplayMetrics().density + 0.5f);
    tv.setPadding(p, p, p, p);
    ScrollView sv = new ScrollView(this);
    sv.addView(tv);
    new AlertDialog.Builder(this)
            .setTitle("当前站 Cookie")
            .setView(sv)
            .setPositiveButton("复制", new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                copyText(text);
                Toast.makeText(BrowserActivity_Base.this, "Cookie 已复制", Toast.LENGTH_SHORT).show();
              }
            })
            .setNegativeButton("关闭", null)
            .show();
  }

  /**
   * ⋮ 菜单按钮：不要用 openOptionsMenu()——藏了标题栏之后它第二次点
   * 经常弹不出来（疑似被 WebView 盖住）。改成 PopupMenu 直接挂在 ⋮
   * 按钮上，每次点都新建一个，稳。
   * 每标签接线时调（wireTab），菜单动作读父类字段 scriptBrowser，
   * 即作用于当前标签（⋮ 按钮只在可见标签上点得到）。
   */
  private void setupMenuButton(ScriptBrowser sb) {
    try {
      if (sb == null) return;
      View btnMenu = sb.getMenuButton();
      if (btnMenu == null) return;
      btnMenu.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          showBrowserMenu(v);
        }
      });
    } catch (Throwable ignored) {}
  }

  // browser-menu-fix2: 一级菜单弹出抽成方法，子菜单「← 返回」点击后
  // 关掉子菜单再以同一锚点重弹一级，开关勾选状态照常现刷。
  // menu-pref-dialog-fix1: 所有分支设置项就地弹框/切换。
  private void showPrefDialog(final String key) {
    try {
      final android.content.SharedPreferences prefs =
              android.preference.PreferenceManager.getDefaultSharedPreferences(this);
      if ("pref_reading_open".equals(key)) {
        startActivity(new Intent(this,
                com.github.warren_bank.webmonkey.reading.ReadingHomeActivity.class));
        return;
      }
      // 开关类：直接切换 + 提示
      String[] toggles = {"pref_direct_play_skip_tmdb", "pref_media3_enabled",
              "pref_media3_autoplay", "pref_enableremotedebugger"};
      String[] toggleNames = {"点视频直接播放", "Media3 播放器",
              "接管自动播放视频", "远程调试"};
      for (int i = 0; i < toggles.length; i++) {
        if (toggles[i].equals(key)) {
          boolean def = "pref_media3_enabled".equals(key);
          boolean now = !prefs.getBoolean(key, def);
          prefs.edit().putBoolean(key, now).apply();
          android.widget.Toast.makeText(this,
                  toggleNames[i] + (now ? "：已开启" : "：已关闭"),
                  android.widget.Toast.LENGTH_SHORT).show();
          return;
        }
      }
      // 单选类
      String title = null;
      String[] names = null;
      String[] values = null;
      if ("pref_player_bg".equals(key)) {
        title = "播放背景";
        names = new String[]{"青光渐变","蓝光渐变","紫光渐变","玫瑰光渐变",
                "翠绿光渐变","金光渐变","银灰光渐变","青紫光渐变"};
        values = new String[]{"0","1","2","3","4","5","6","7"};
      } else if ("pref_homepage".equals(key)) {
        title = "启动主页";
        names = getResources().getStringArray(R.array.pref_homepage_array_names);
        values = getResources().getStringArray(R.array.pref_homepage_array_values);
      } else if ("pref_useragent".equals(key)) {
        title = "用户代理";
        names = getResources().getStringArray(R.array.pref_useragent_array_names);
        values = getResources().getStringArray(R.array.pref_useragent_array_values);
      } else if ("pref_run_at_document_end_implementation".equals(key)) {
        title = "脚本运行时机";
        names = getResources().getStringArray(
                R.array.pref_run_at_document_end_implementation_array_names);
        values = getResources().getStringArray(
                R.array.pref_run_at_document_end_implementation_array_values);
      } else if ("pref_badssl_pageloadbehavior".equals(key)) {
        title = "HTTPS 证书错误";
        names = getResources().getStringArray(R.array.pref_pageloadbehavior_array_names);
        values = getResources().getStringArray(R.array.pref_pageloadbehavior_array_values);
      }
      if (names != null) {
        final String[] fValues = values;
        String cur = prefs.getString(key, values[0]);
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
          if (values[i].equals(cur)) checked = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(names, checked,
                        new android.content.DialogInterface.OnClickListener() {
                          @Override public void onClick(
                                  android.content.DialogInterface d, int which) {
                            prefs.edit().putString(key, fValues[which]).apply();
                            d.dismiss();
                          }
                        })
                .setNegativeButton("取消", null)
                .show();
        return;
      }
      // 输入类（AI 三项存 spider_ui，其余默认 prefs）
      final boolean isAi = key.startsWith("pref_ai_");
      final android.content.SharedPreferences store = isAi
              ? getSharedPreferences("spider_ui", MODE_PRIVATE) : prefs;
      final String storeKey = "pref_ai_base_url_entry".equals(key) ? "stt_ai_base_url"
              : "pref_ai_key_entry".equals(key) ? "stt_ai_key"
              : "pref_ai_model_entry".equals(key) ? "stt_ai_model" : key;
      String editTitle = "pref_tmdb_key".equals(key) ? "TMDB Key"
              : "pref_custom_homepage".equals(key) ? "自定义主页"
              : "pref_custom_useragent".equals(key) ? "自定义用户代理"
              : "pref_updateinterval".equals(key) ? "脚本更新间隔（天）"
              : "pref_sharedsecret".equals(key) ? "共享密钥"
              : "pref_ai_base_url_entry".equals(key) ? "AI地址"
              : "pref_ai_key_entry".equals(key) ? "AI Key"
              : "pref_ai_model_entry".equals(key) ? "AI模型"
              : "pref_file_play_dir".equals(key) ? "文件播放目录" : key;
      final android.widget.EditText input = new android.widget.EditText(this);
      input.setSingleLine(true);
      // file-play-fix1: 文件播放目录预填当前值/默认值，不用从头打。
      input.setText(store.getString(storeKey,
              "pref_file_play_dir".equals(key)
                      ? "/storage/emulated/0/Movies" : ""));
      new android.app.AlertDialog.Builder(this)
              .setTitle(editTitle)
              .setView(input)
              .setPositiveButton("保存",
                      new android.content.DialogInterface.OnClickListener() {
                        @Override public void onClick(
                                android.content.DialogInterface d, int which) {
                          store.edit().putString(storeKey,
                                  input.getText().toString().trim()).apply();
                        }
                      })
              .setNegativeButton("取消", null)
              .show();
    } catch (Throwable ignored) {}
  }

  private String prefKeyForMenu(int id) {
    if (id == R.id.menu_pref_player_bg) return "pref_player_bg";
    if (id == R.id.menu_pref_tmdb) return "pref_tmdb_key";
    if (id == R.id.menu_pref_direct) return "pref_direct_play_skip_tmdb";
    if (id == R.id.menu_pref_media3) return "pref_media3_enabled";
    if (id == R.id.menu_pref_autoplay) return "pref_media3_autoplay";
    if (id == R.id.menu_pref_ai_url) return "pref_ai_base_url_entry";
    if (id == R.id.menu_pref_ai_key) return "pref_ai_key_entry";
    if (id == R.id.menu_pref_ai_model) return "pref_ai_model_entry";
    if (id == R.id.menu_pref_homepage) return "pref_homepage";
    if (id == R.id.menu_pref_custom_home) return "pref_custom_homepage";
    if (id == R.id.menu_pref_ua) return "pref_useragent";
    if (id == R.id.menu_pref_custom_ua) return "pref_custom_useragent";
    if (id == R.id.menu_pref_runat) return "pref_run_at_document_end_implementation";
    if (id == R.id.menu_pref_badssl) return "pref_badssl_pageloadbehavior";
    if (id == R.id.menu_pref_update) return "pref_updateinterval";
    if (id == R.id.menu_pref_secret) return "pref_sharedsecret";
    if (id == R.id.menu_pref_debugger) return "pref_enableremotedebugger";
    if (id == R.id.menu_pref_reading) return "pref_reading_open";
    if (id == R.id.menu_pref_file_dir) return "pref_file_play_dir";
    return null;
  }

  private void showBrowserMenu(final View anchor) {
    try {
          android.widget.PopupMenu popup = new android.widget.PopupMenu(BrowserActivity_Base.this, anchor);
          popup.getMenuInflater().inflate(R.menu.impl_menu, popup.getMenu());
          // browser-tg-chan-fix21: webz contrast entry for the TG
          // blocking hypothesis (webk vs webz same account/host
          // family). Programmatic item, no new resource id.
          try {
            popup.getMenu().add(0, 902102, 1, "主题背景（公共）");
            // menu-branches-fix1: TG 入口归影视分支，不再挂一级。
            MenuItem mediaGroup = popup.getMenu().findItem(R.id.menu_group_media);
            if (mediaGroup != null && mediaGroup.getSubMenu() != null) {
              mediaGroup.getSubMenu().add(0, 902101, 99,
                  "TG webz 对照入口（封控验证）");
            }
          } catch (Throwable ignored) {}
          SpiderLog.log("browser-menu-fix1 grouped menu shown items=" + popup.getMenu().size());
          // sniff-entry-fix1: 一级菜单顶部嗅探项带本页已嗅探数量，第一眼可见
          try {
            MenuItem sniffItem = popup.getMenu().findItem(R.id.menu_media3_sniff_list);
            BrowserTab sniffTab = currentTab();
            int sniffCount = Media3Sniffer.list(sniffTab == null ? null : sniffTab.webView).size();
            if (sniffItem != null) {
              sniffItem.setTitle(getString(R.string.menu_media3_sniff_list) + " (" + sniffCount + ")");
            }
            SpiderLog.log("sniff-entry-fix1 menu top sniff count=" + sniffCount);
            MenuItem directItem = popup.getMenu().findItem(R.id.menu_sniff_direct);
            if (directItem != null) {
              directItem.setChecked(SettingsUtils.isSniffDirectPlay(BrowserActivity_Base.this));
            }
          } catch (Throwable ignored) {}
          // 旧英文 Browse/List Scripts 入口藏起来，插件管理走中文「插件」。
          try {
            MenuItem browseItem = popup.getMenu().findItem(R.id.menu_browse);
            if (browseItem != null) browseItem.setVisible(false);
            MenuItem listItem = popup.getMenu().findItem(R.id.menu_list);
            if (listItem != null) listItem.setVisible(false);
          } catch (Throwable ignored) {}
          // 桌面版开关的勾选状态每次打开菜单时现刷（菜单每次新建，
          // 状态以偏好为准，重启应用也对）。
          try {
            MenuItem desktopItem = popup.getMenu().findItem(R.id.menu_desktop);
            if (desktopItem != null) {
              desktopItem.setChecked(SettingsUtils.isDesktopMode(BrowserActivity_Base.this));
            }
            MenuItem restoreItem = popup.getMenu().findItem(R.id.menu_restore_session);
            if (restoreItem != null) {
              restoreItem.setChecked(SettingsUtils.isRestoreSession(BrowserActivity_Base.this));
            }
            MenuItem nightItem = popup.getMenu().findItem(R.id.menu_night_mode);
            if (nightItem != null) {
              nightItem.setChecked(WebViewSettingsMgr.isNightModeEffective(BrowserActivity_Base.this));
            }
            MenuItem adblockItem = popup.getMenu().findItem(R.id.menu_adblock);
            if (adblockItem != null) {
              adblockItem.setChecked(SettingsUtils.isAdBlockEnabled(BrowserActivity_Base.this));
            }
            MenuItem whitelistItem = popup.getMenu().findItem(R.id.menu_adblock_whitelist);
            if (whitelistItem != null) {
              String host = currentHost();
              whitelistItem.setEnabled(host != null);
              whitelistItem.setChecked(host != null
                      && SettingsUtils.isAdBlockWhitelisted(BrowserActivity_Base.this, host));
            }
            MenuItem gestureItem = popup.getMenu().findItem(R.id.menu_edge_gesture);
            if (gestureItem != null) {
              gestureItem.setChecked(SettingsUtils.isEdgeGestureEnabled(BrowserActivity_Base.this));
            }
          } catch (Throwable ignored) {}
          popup.setOnMenuItemClickListener(new android.widget.PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
              int id = item.getItemId();
              if (id == 902102) {
                showThemePicker();
                return true;
              }
              if (id == 902101) {
                SpiderLog.logSync("browser-tg-chan-fix21 webz open"
                    + " url=https://web.telegram.org/a/");
                try {
                  BrowserTab cur = currentTab();
                  if (cur != null) {
                    cur.scriptBrowser.loadUrl(
                        "https://web.telegram.org/a/");
                  }
                } catch (Throwable ignored) {}
                return true;
              }
              return onOptionsItemSelected(item);
            }
          });
          popup.show();
    } catch (Throwable ignored) {}
  }

  /**
   * 导航栏按钮接线（后退/前进/主页/停止-刷新合一）。按钮视图从
   * ScriptBrowser 拿（库布局 id，App 侧 R 里没有）。刷新按钮库里
   * 原本接的是 reload()，这里重设监听覆盖成停止/刷新合一：
   * 加载中显示停止图标、点了 stopLoading()；加载完显示刷新图标、点了 reload()。
   * 每标签接线时调（wireTab），监听闭包捕获这个标签实例。
   */
  private void setupNavBar(final BrowserTab tab) {
    try {
      ScriptBrowser sb = tab.scriptBrowser;
      View btnBack = sb.getBackButton();
      if (btnBack != null) {
        btnBack.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try {
              if (tab.webView.canGoBack()) tab.webView.goBack();
            } catch (Throwable ignored) {}
            refreshNavBar(tab);
          }
        });
      }
      View btnForward = sb.getForwardButton();
      if (btnForward != null) {
        btnForward.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try {
              if (tab.webView.canGoForward()) tab.webView.goForward();
            } catch (Throwable ignored) {}
            refreshNavBar(tab);
          }
        });
      }
      View btnHome = sb.getHomeButton();
      if (btnHome != null) {
        btnHome.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            // browser-home-fix2: 主页按钮回荷塘主页，不导航网址。
            homeForced = true;
            ensureBrowserHome();
            updateBrowserHomeVisibility();
          }
        });
      }
      View btnReload = sb.getReloadButton();
      if (btnReload != null) {
        btnReload.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try {
              if (tab.loading) {
                SpiderLog.log("browser-reload-fix1 stop host="
                    + hostOf(tab.webView.getUrl())
                    + " progress=" + tab.progress);
                tab.webView.stopLoading();
                // 停了之后进度回调不一定再来，手动收尾：
                // 进度条隐藏、按钮变回刷新图标。
                onBrowserProgress(tab.webView, 100);
              } else {
                reloadCurrentTab(tab);
              }
            } catch (Throwable ignored) {}
          }
        });
      }
      refreshNavBar(tab);
    } catch (Throwable ignored) {}
  }

  /** URL 的 host（日志内容证据，只记 host 不记全址）。 */
  private static String hostOf(String url) {
    try {
      if (url == null) return "null";
      String host = Uri.parse(url).getHost();
      return host == null ? url.split(":")[0] : host;
    } catch (Throwable ignored) {
      return "?";
    }
  }

  private static boolean isHttpUrl(String url) {
    return url != null && (url.startsWith("http://")
        || url.startsWith("https://"));
  }

  /**
   * 真正刷新当前标签（browser-reload-fix1）。白屏/加载失败时
   * webView.getUrl() 常是 about:blank 或空（地址栏还显示原址、
   * 锁图标变警告三角），这时 reload() 只刷空白页、点了没反应；
   * 改按记录 URL/地址栏文本重新 loadUrl。正常页保持原 reload()
   * 行为兼容。刷新前 onResume 唤醒可能被切标签暂停的渲染，
   * 并手动同步加载状态/进度条/停止图标，进度回调随后接管。
   */
  private void reloadCurrentTab(BrowserTab tab) {
    String webUrl = null;
    String recorded = null;
    String address = null;
    try { webUrl = tab.webView.getUrl(); } catch (Throwable ignored) {}
    try { recorded = tab.scriptBrowser.getCurrentUrl(); }
    catch (Throwable ignored) {}
    try {
      EditText field = tab.scriptBrowser.getAddressField();
      if (field != null) address = field.getText().toString().trim();
    } catch (Throwable ignored) {}
    String target = isHttpUrl(webUrl) ? webUrl
        : isHttpUrl(recorded) ? recorded
        : isHttpUrl(address) ? address : null;
    SpiderLog.log("browser-reload-fix1 refresh webHost=" + hostOf(webUrl)
        + " recordedHost=" + hostOf(recorded)
        + " addressHost=" + hostOf(address)
        + " targetHost=" + hostOf(target)
        + " loading=" + tab.loading + " progress=" + tab.progress);
    try { tab.webView.onResume(); } catch (Throwable ignored) {}
    if (target == null) {
      tab.webView.reload();
    } else if (target.equals(webUrl)) {
      tab.webView.reload();
    } else {
      // 白屏恢复：绕过库 loadUrl 的同址去重，直接载入原址。
      tab.webView.loadUrl(target);
    }
    // 手动同步状态：进度条显示、按钮变停止图标；进度回调到
    // 100 时 onBrowserProgress 收尾。回调不来也不会卡死图标，
    // 再点一次走停止分支。
    tab.loading = true;
    tab.progress = 0;
    try {
      ProgressBar bar = (ProgressBar) tab.scriptBrowser.getProgressBar();
      if (bar != null) {
        bar.setProgress(0);
        bar.setVisibility(View.VISIBLE);
      }
    } catch (Throwable ignored) {}
    refreshNavBar(tab);
  }

  /**
   * 刷导航栏状态：后退/前进按 canGoBack/canGoForward 置灰（alpha）、
   * 锁图标按当前 URL scheme 切（https 锁、http/其他警告三角）、
   * 刷新按钮按加载状态切图标（加载中停止，否则刷新）。页面开始/
   * 完成/历史变化时由 WmScriptBrowserWebViewClient_Base 通知调用。
   */
  public void refreshNavBar() {
    BrowserTab current = currentTab();
    if (current != null) refreshNavBar(current);
  }

  /** 刷某个标签的导航栏状态（状态全读这个标签自己的）。 */
  private void refreshNavBar(BrowserTab tab) {
    try {
      ScriptBrowser sb = tab.scriptBrowser;
      View btnBack = sb.getBackButton();
      if (btnBack != null) {
        btnBack.setAlpha(tab.webView.canGoBack() ? 1f : 0.3f);
      }
      View btnForward = sb.getForwardButton();
      if (btnForward != null) {
        btnForward.setAlpha(tab.webView.canGoForward() ? 1f : 0.3f);
      }
      String url = tab.webView.getUrl();
      boolean https = url != null && url.toLowerCase().startsWith("https:");
      sb.setLockIcon(https);
      // 警告态用 accent 提醒，https 锁保持 textSub（第十三批美化；
      // applyBrowserToolbarTheme 先刷 textSub，这里再按状态覆盖）。
      SpiderTheme theme = SpiderTheme.load(this);
      tintIcon(sb.getLockIcon(), https ? theme.textSub : theme.accent);
      sb.setReloadIcon(tab.loading);
    } catch (Throwable ignored) {}
  }

  /**
   * 加载进度（WmWebChromeClient.onProgressChanged 转发进来，带来源
   * WebView；库的 onProgressChanged 已被 App 的 WmWebChromeClient
   * 替换失效，所以进度必须从这里走）。记到来源标签上；是当前标签
   * 才驱动进度条显隐/数值，加载状态翻转时刷一次导航栏（停止/刷新图标）。
   */
  public void onBrowserProgress(WebView source, int progress) {
    try {
      BrowserTab tab = tabForWebView(source);
      if (tab == null) return;
      boolean loading = progress < 100;
      tab.progress = progress;
      boolean flipped = tab.loading != loading;
      tab.loading = loading;
      // 只有当前标签的进度刷前台 UI；后台标签只记状态，
      // 切回来时 switchToTab 按记录恢复进度条和停止/刷新图标。
      if (tab == currentTab()) {
        ProgressBar bar = (ProgressBar) tab.scriptBrowser.getProgressBar();
        if (bar != null) {
          bar.setProgress(progress);
          bar.setVisibility(loading ? View.VISIBLE : View.GONE);
        }
        if (flipped) refreshNavBar(tab);
      }
    } catch (Throwable ignored) {}
  }

  /**
   * 页内查找栏接线（默认隐藏，⋮ 菜单“页内查找”打开）。查找栏视图
   * 在库布局 script_browser.xml 里（工具栏下方），从 ScriptBrowser
   * 拿。输入边打边查（findAllAsync 本身异步，直接查不防抖）；
   * 上一个/下一个 findNext 跳转；关闭清高亮收键盘。每标签接线时
   * 调（wireTab），查找栏随标签视图走，开合状态存标签对象。
   */
  private void setupFindBar(final BrowserTab tab) {
    try {
      final ScriptBrowser sb = tab.scriptBrowser;
      final WebViewGm webView = tab.webView;
      final EditText findField = sb.getFindField();
      if (findField == null) return;

      webView.setFindListener(new WebView.FindListener() {
        @Override
        public void onFindResultReceived(int activeMatchOrdinal,
                int numberOfMatches, boolean isDoneCounting) {
          try {
            TextView findCount = (TextView) sb.getFindCount();
            if (findCount == null) return;
            if (numberOfMatches <= 0) {
              findCount.setText("0/0");
            } else {
              findCount.setText((activeMatchOrdinal + 1) + "/" + numberOfMatches);
            }
          } catch (Throwable ignored) {}
        }
      });

      findField.addTextChangedListener(new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {}

        @Override
        public void afterTextChanged(Editable s) {
          runFind(tab, s == null ? "" : s.toString());
        }
      });

      // 键盘上的搜索键 = 跳下一个匹配。
      findField.setOnEditorActionListener(new TextView.OnEditorActionListener() {
        @Override
        public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
          try { webView.findNext(true); } catch (Throwable ignored) {}
          return true;
        }
      });

      View btnPrev = sb.getFindPrevButton();
      if (btnPrev != null) {
        btnPrev.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try { webView.findNext(false); } catch (Throwable ignored) {}
          }
        });
      }
      View btnNext = sb.getFindNextButton();
      if (btnNext != null) {
        btnNext.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try { webView.findNext(true); } catch (Throwable ignored) {}
          }
        });
      }
      View btnClose = sb.getFindCloseButton();
      if (btnClose != null) {
        btnClose.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            hideFindBar(tab);
          }
        });
      }
    } catch (Throwable ignored) {}
  }

  /** 按关键词在该标签页面查找并高亮；空关键词清高亮、计数归零。 */
  private void runFind(BrowserTab tab, String keyword) {
    try {
      if (keyword == null || keyword.length() == 0) {
        tab.webView.clearMatches();
        TextView findCount = (TextView) tab.scriptBrowser.getFindCount();
        if (findCount != null) findCount.setText("0/0");
      } else {
        tab.webView.findAllAsync(keyword);
      }
    } catch (Throwable ignored) {}
  }

  /** 打开页内查找栏：显示、聚焦输入框（已有词全选）、弹键盘、重查。 */
  private void showFindBar() {
    try {
      final BrowserTab tab = currentTab();
      if (tab == null) return;
      final View findBar = tab.scriptBrowser.getFindBar();
      final EditText findField = tab.scriptBrowser.getFindField();
      if (findBar == null || findField == null) return;
      tab.findBarOpen = true;
      findBar.setVisibility(View.VISIBLE);
      findField.requestFocus();
      findField.selectAll();
      // 栏刚显示出来，键盘要等布局完再弹。
      findField.post(new Runnable() {
        @Override
        public void run() {
          try {
            InputMethodManager imm = (InputMethodManager)
                    getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
              imm.showSoftInput(findField, InputMethodManager.SHOW_IMPLICIT);
            }
          } catch (Throwable ignored) {}
        }
      });
      String keyword = findField.getText() == null
              ? "" : findField.getText().toString();
      if (keyword.length() > 0) runFind(tab, keyword);
    } catch (Throwable ignored) {}
  }

  /** 关闭页内查找栏：清高亮、计数归零、收起、收键盘。 */
  private void hideFindBar(BrowserTab tab) {
    try {
      tab.findBarOpen = false;
      tab.webView.clearMatches();
      TextView findCount = (TextView) tab.scriptBrowser.getFindCount();
      if (findCount != null) findCount.setText("0/0");
      View findBar = tab.scriptBrowser.getFindBar();
      if (findBar != null) findBar.setVisibility(View.GONE);
      EditText findField = tab.scriptBrowser.getFindField();
      if (findField != null) {
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
          imm.hideSoftInputFromWindow(findField.getWindowToken(), 0);
        }
      }
    } catch (Throwable ignored) {}
  }

  /**
   * 一键桌面版开关（⋮ 菜单，带勾选）：状态存独立偏好，是盖在设置页
   * UA 选择上面的一层——开着用桌面 UA + 宽视口，关掉恢复设置页选
   * 的 UA（不冲掉）。切换后刷新当前页看排版变化，重启应用保持。
   */
  // sniff-direct-fix1: 点视频直达嗅探播放开关。注入脚本每次接管
  // 都现读桥 directPlay(),切换不用刷新页面;关掉回到提示+列表。
  private void toggleSniffDirectPlay() {
    try {
      boolean direct = !SettingsUtils.isSniffDirectPlay(this);
      SettingsUtils.setSniffDirectPlay(this, direct);
      SpiderLog.log("sniff-direct-fix1 direct play " + (direct ? "on" : "off"));
      Toast.makeText(this, direct
              ? "已开：点页面视频直接进嗅探播放"
              : "已关：嗅探只提示，点列表播放",
              Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(this, "直达嗅探播放切换失败", Toast.LENGTH_SHORT).show();
    }
  }

  private void toggleDesktopMode() {
    try {
      boolean desktop = !SettingsUtils.isDesktopMode(this);
      SettingsUtils.setDesktopMode(this, desktop);
      WebViewSettingsMgr.applyDesktopMode();
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        scriptBrowser.getWebView().reload();
      }
      Toast.makeText(this, desktop ? "已切到桌面版" : "已切到手机版",
              Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(this, "桌面版切换失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 夜间模式独立开关（P2-6，⋮ 菜单，带勾选）：没动过时跟影视
   * 主题，点一次落成显式深/浅、之后不再跟主题。应用到全部标签
   * 并刷新当前页。平台 setForceDark 在 API 33+ 基本无操作，新
   * 系统上效果有限（站点自己的深色模式不受这个开关控制）。
   */
  private void toggleNightMode() {
    try {
      boolean night = !WebViewSettingsMgr.isNightModeEffective(this);
      SettingsUtils.setNightMode(this, night ? 1 : 0);
      WebViewSettingsMgr.applyNightMode();
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        scriptBrowser.getWebView().reload();
      }
      Toast.makeText(this, night ? "已开夜间模式" : "已关夜间模式",
              Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(this, "夜间模式切换失败", Toast.LENGTH_SHORT).show();
    }
  }

  /** 当前标签页面主机名（白名单开关用），拿不到返回 null。 */
  private String currentHost() {
    try {
      String url = currentUrl();
      if (url == null || url.length() == 0) return null;
      String host = Uri.parse(url).getHost();
      if (host == null || host.length() == 0) return null;
      return host.toLowerCase(Locale.US).trim();
    } catch (Throwable ignored) {
      return null;
    }
  }

  /**
   * 广告拦截开关（P2-1，⋮ 菜单，带勾选，默认开）：写的是
   * withAdBlock flavor 的 AdBlock Client 监听的同一个偏好键，
   * 各标签 Client 自动更新拦截状态，这里刷新当前页看效果。
   * noAdBlock 变体没有拦截代码，这个开关写了也不生效（装机包
   * 是 withAdBlock 变体，正常生效）。
   */
  private void toggleAdBlock() {
    try {
      boolean enabled = !SettingsUtils.isAdBlockEnabled(this);
      SettingsUtils.setAdBlockEnabled(this, enabled);
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        scriptBrowser.getWebView().reload();
      }
      Toast.makeText(this, enabled ? "已开广告拦截" : "已关广告拦截",
              Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(this, "广告拦截切换失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 本站不拦截广告（P2-1，⋮ 菜单，带勾选）：把当前站主机加入/
   * 移出白名单，白名单站整页资源都不拦（AdBlock Client 查
   * SettingsUtils 白名单快照）。切换后刷新当前页生效。
   */
  private void toggleAdBlockWhitelist() {
    try {
      String host = currentHost();
      if (host == null) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
        return;
      }
      boolean whitelisted = !SettingsUtils.isAdBlockWhitelisted(this, host);
      SettingsUtils.setAdBlockWhitelisted(this, host, whitelisted);
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        scriptBrowser.getWebView().reload();
      }
      Toast.makeText(this, whitelisted
                      ? host + " 已加入白名单，不拦截广告"
                      : host + " 已移出白名单，恢复拦截",
              Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(this, "白名单切换失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 边缘手势开关（P2-5，⋮ 菜单，带勾选，默认关）：左边缘右滑
   * 后退、右边缘左滑前进。跟系统返回手势同区，默认关免得打架，
   * 需要时自己开（接线在 setupPullRefresh 的触摸监听里合并处理）。
   */
  private void toggleEdgeGesture() {
    try {
      boolean enabled = !SettingsUtils.isEdgeGestureEnabled(this);
      SettingsUtils.setEdgeGestureEnabled(this, enabled);
      Toast.makeText(this, enabled
                      ? "已开边缘手势：左边缘右滑后退，右边缘左滑前进"
                      : "已关边缘手势",
              Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(this, "边缘手势切换失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 字号档位（⋮ 菜单）：小/标准/大/特大/超大，选了立即生效
   * （setTextZoom 不用刷新），记住选择、重启保持，当前档位打勾。
   */
  private void showTextZoomDialog() {
    final int[] levels = new int[] {85, 100, 115, 130, 150};
    final String[] labels = new String[] {
            "小（85%）", "标准（100%）", "大（115%）", "特大（130%）", "超大（150%）"};
    int current = SettingsUtils.getTextZoom(this);
    int checked = 1;
    for (int i = 0; i < levels.length; i++) {
      if (levels[i] == current) checked = i;
    }
    new AlertDialog.Builder(this)
            .setTitle("字号")
            .setSingleChoiceItems(labels, checked,
                    new DialogInterface.OnClickListener() {
                      @Override
                      public void onClick(DialogInterface dialog, int which) {
                        try {
                          SettingsUtils.setTextZoom(
                                  BrowserActivity_Base.this, levels[which]);
                          WebViewSettingsMgr.applyTextZoom();
                          Toast.makeText(BrowserActivity_Base.this,
                                  "字号：" + labels[which],
                                  Toast.LENGTH_SHORT).show();
                        } catch (Throwable ignored) {}
                        dialog.dismiss();
                      }
                    })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
  }

  /**
   * 长按菜单：长按链接/图片弹菜单（打开/复制/分享、保存图片），
   * 纯文本/输入框/空白放行（返回 false），系统选字等默认行为不受
   * 影响。现有代码没给这个 WebView 设过长按监听（GM 脚本走 JS
   * 事件，不占这个），直接设，不用合并。每标签接线时调
   *（wireTab）；长按只可能发生在可见标签，菜单动作读当前标签。
   */
  private void setupLongPressMenu(BrowserTab tab) {
    try {
      final WebViewGm webView = tab.webView;
      webView.setOnLongClickListener(new View.OnLongClickListener() {
        @Override
        public boolean onLongClick(View v) {
          try {
            WebView.HitTestResult result = webView.getHitTestResult();
            if (result == null) return false;
            String extra = result.getExtra();
            if (extra == null || extra.length() == 0) return false;
            switch (result.getType()) {
              case WebView.HitTestResult.SRC_ANCHOR_TYPE:
                showLinkMenu(extra);
                return true;
              case WebView.HitTestResult.IMAGE_TYPE:
                showImageMenu(extra, null);
                return true;
              case WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE: {
                // extra 只有图片地址，链接地址要 requestFocusNodeHref
                // 异步拿（回调的 Bundle 里 url=链接、src=图片）。
                final String imageUrl = extra;
                Handler handler = new Handler(Looper.getMainLooper()) {
                  @Override
                  public void handleMessage(Message msg) {
                    if (isFinishing()) return;
                    String linkUrl = null;
                    String src = imageUrl;
                    try {
                      if (msg.getData() != null) {
                        linkUrl = msg.getData().getString("url");
                        String s = msg.getData().getString("src");
                        if (s != null && s.length() > 0) src = s;
                      }
                    } catch (Throwable ignored) {}
                    showImageMenu(src, linkUrl);
                  }
                };
                webView.requestFocusNodeHref(handler.obtainMessage());
                return true;
              }
              default:
                return false;
            }
          } catch (Throwable ignored) {
            return false;
          }
        }
      });
    } catch (Throwable ignored) {}
  }

  /** 长按链接的菜单：打开/新标签打开/复制/分享。标题放链接本身（太长截断）。 */
  private void showLinkMenu(final String linkUrl) {
    final String[] items = new String[] {"打开链接", "新标签打开", "复制链接", "分享链接"};
    new AlertDialog.Builder(this)
            .setTitle(shortenForTitle(linkUrl))
            .setItems(items, new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                if (which == 0) {
                  openInCurrentPage(linkUrl);
                } else if (which == 1) {
                  openInNewTab(linkUrl);
                } else if (which == 2) {
                  copyText(linkUrl);
                  Toast.makeText(BrowserActivity_Base.this,
                          "已复制链接", Toast.LENGTH_SHORT).show();
                } else if (which == 3) {
                  shareLink(linkUrl);
                }
              }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
  }

  /**
   * 长按菜单里新标签打开一个地址：后台开 + Toast，不打断当前页
   *（跟 Chrome 一致）。满 10 个时 openNewTab 已 Toast 提示。
   */
  private void openInNewTab(String url) {
    // 无痕继承：长按只发生在当前标签上，当前是无痕就开无痕。
    BrowserTab current = currentTab();
    boolean incognito = current != null && current.incognito;
    if (openNewTab(url, false, incognito)) {
      Toast.makeText(this, "已在新标签打开", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 长按图片的菜单：保存/复制图片链接/查看；图片还带链接时
   * （linkUrl 非空）再加打开链接/新标签打开/复制链接。
   */
  private void showImageMenu(final String imageUrl, final String linkUrl) {
    final boolean hasLink = linkUrl != null && linkUrl.length() > 0;
    final String[] items = hasLink
            ? new String[] {"保存图片", "复制图片链接", "查看图片", "打开链接", "新标签打开", "复制链接"}
            : new String[] {"保存图片", "复制图片链接", "查看图片"};
    new AlertDialog.Builder(this)
            .setTitle(shortenForTitle(imageUrl))
            .setItems(items, new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                if (which == 0) {
                  saveImage(imageUrl);
                } else if (which == 1) {
                  copyText(imageUrl);
                  Toast.makeText(BrowserActivity_Base.this,
                          "已复制图片链接", Toast.LENGTH_SHORT).show();
                } else if (which == 2) {
                  openInCurrentPage(imageUrl);
                } else if (which == 3) {
                  openInCurrentPage(linkUrl);
                } else if (which == 4) {
                  openInNewTab(linkUrl);
                } else if (which == 5) {
                  copyText(linkUrl);
                  Toast.makeText(BrowserActivity_Base.this,
                          "已复制链接", Toast.LENGTH_SHORT).show();
                }
              }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
  }

  /** 长按菜单里打开一个地址：当前页直接跳（跟点链接一样）。 */
  private void openInCurrentPage(String url) {
    try {
      if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
        scriptBrowser.getWebView().loadUrl(url);
      }
    } catch (Throwable ignored) {}
  }

  /** 分享一个链接（纯文本；当前页标题能拿到就带上作主题）。 */
  private void shareLink(String linkUrl) {
    try {
      Intent in = new Intent(Intent.ACTION_SEND);
      in.setType("text/plain");
      String title = currentTitle();
      if (title != null && title.length() > 0) {
        in.putExtra(Intent.EXTRA_SUBJECT, title);
      }
      in.putExtra(Intent.EXTRA_TEXT, linkUrl);
      startActivity(Intent.createChooser(in, "分享链接"));
    } catch (Throwable e) {
      Toast.makeText(this, "没有可用的分享应用", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 保存图片：走系统 DownloadManager（免存储权限、自带进度/完成
   * 通知，存到系统“下载”目录）。不复用 WmDownloadListener 那条
   * 通道——它是给脚本下载设计的：先弹窗确认、再弹 SAF 让用户选
   * 保存位置，存图每次都选位置太麻烦。带上 Referer/UA/Cookie，
   * 很多图床防盗链，不带会 403。
   */
  private void saveImage(String imageUrl) {
    try {
      String lower = imageUrl.toLowerCase();
      if (lower.startsWith("data:") || lower.startsWith("blob:")) {
        // 内嵌/内存里的图片没有可下载的地址，DownloadManager 存不了。
        Toast.makeText(this, "这种内嵌图片存不了", Toast.LENGTH_SHORT).show();
        return;
      }
      if (!lower.startsWith("http:") && !lower.startsWith("https:")) {
        Toast.makeText(this, "这个图片地址存不了", Toast.LENGTH_SHORT).show();
        return;
      }
      DownloadManager.Request request =
              new DownloadManager.Request(Uri.parse(imageUrl));
      String pageUrl = currentUrl();
      if (pageUrl != null && pageUrl.length() > 0) {
        request.addRequestHeader("Referer", pageUrl);
      }
      try {
        if (scriptBrowser != null && scriptBrowser.getWebView() != null) {
          String ua = scriptBrowser.getWebView().getSettings().getUserAgentString();
          if (ua != null && ua.length() > 0) {
            request.addRequestHeader("User-Agent", ua);
          }
        }
      } catch (Throwable ignored) {}
      try {
        String cookie = CookieManager.getInstance().getCookie(imageUrl);
        if (cookie != null && cookie.length() > 0) {
          request.addRequestHeader("Cookie", cookie);
        }
      } catch (Throwable ignored) {}
      String fileName = URLUtil.guessFileName(imageUrl, null, null);
      if (fileName == null || fileName.length() == 0) fileName = "image.jpg";
      if (fileName.indexOf('.') < 0) fileName = fileName + ".jpg";
      request.setTitle(fileName);
      request.setDescription("正在保存图片");
      request.setNotificationVisibility(
              DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
      if (Build.VERSION.SDK_INT >= 29) {
        // Android 10+：系统“下载”目录免权限（DownloadManager 是系统服务）。
        request.setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS, fileName);
      } else {
        // 老系统写公共目录要存储权限（不加新权限），退到应用自己的
        // 外部下载目录，免权限，就是位置深一点。
        request.setDestinationInExternalFilesDir(
                this, Environment.DIRECTORY_DOWNLOADS, fileName);
      }
      DownloadManager dm =
              (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
      if (dm == null) {
        Toast.makeText(this, "保存图片失败", Toast.LENGTH_SHORT).show();
        return;
      }
      dm.enqueue(request);
      Toast.makeText(this, "正在保存图片", Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(this, "保存图片失败", Toast.LENGTH_SHORT).show();
    }
  }

  /** 菜单标题里的网址：太长就截断，免得对话框被撑爆。 */
  private static String shortenForTitle(String url) {
    if (url == null) return "";
    if (url.length() <= 80) return url;
    return url.substring(0, 77) + "...";
  }

  @Override
  public void onActivityResult(int requestCode, int resultCode, Intent data) {
    boolean handled;

    handled = BrowserPlugins.onFileResult(BrowserActivity_Base.this, requestCode, resultCode, data);
    if (handled) return;

    handled = BackupRestoreHelper.onActivityResult(BrowserActivity_Base.this, scriptStore, requestCode, resultCode, data);
    if (handled) return;

    handled = InputFileHelper.onActivityResult(requestCode, resultCode, data);
    if (handled) return;

    handled = CaptureImageFileHelper.onActivityResult(BrowserActivity_Base.this, requestCode, resultCode, data);
    if (handled) return;

    handled = SaveFileHelper.onActivityResult(BrowserActivity_Base.this, requestCode, resultCode, data);
    if (handled) return;
  }

  private void playCurrentVideoWithMedia3() {
    // 只读当前标签的嗅探记录，不会播错标签的视频。
    BrowserTab current = currentTab();
    String mediaUrl = Media3Sniffer.recent(current == null ? null : current.webView);
    if (mediaUrl == null) {
      android.widget.Toast.makeText(this, R.string.menu_media3_play_nothing, android.widget.Toast.LENGTH_SHORT).show();
      return;
    }
    playMediaUrl(mediaUrl);
  }

  /** 用 Media3 播一个指定地址（嗅探列表点选和“Play with Media3”共用）。 */
  private void playMediaUrl(String mediaUrl) {
    if (mediaUrl == null || mediaUrl.length() == 0) return;

    WebViewGm webViewGm = scriptBrowser.getWebView();
    String pageUrl = null;
    String ua = null;
    try {
      pageUrl = webViewGm.getUrl();
      ua = webViewGm.getSettings().getUserAgentString();
    } catch (Exception ignored) {}

    String cookie = null;
    try {
      cookie = android.webkit.CookieManager.getInstance().getCookie(mediaUrl);
    } catch (Exception ignored) {}

    CdrmMseStream.prepareIfCdrm(webViewGm, mediaUrl);
    // tg-list-relay-fix1: notify only stored the raw TG blob/stream
    // address; list play must register the page relay like the
    // direct handoff does, else media3 fetches the service-worker
    // URL itself and fails IO_NETWORK_CONNECTION_FAILED. Registering
    // also flips TgStreamRelay.isActive() so onPause keeps the page
    // (and its service worker) alive while media3 plays.
    String playUrl = mediaUrl;
    if (TgStreamRelay.isTelegramPage(pageUrl)
            || mediaUrl.startsWith("blob:") || mediaUrl.contains("stream/")) {
      BrowserTab tgTab = currentTab();
      android.webkit.WebView tgView = (tgTab != null && tgTab.webView != null)
              ? tgTab.webView : webViewGm;
      String relayUrl = TgStreamRelay.register(tgView, mediaUrl);
      SpiderLog.log("tg-list-relay-fix1 list play relay="
              + (relayUrl != null) + " blob=" + mediaUrl.startsWith("blob:"));
      if (relayUrl == null) {
        android.widget.Toast.makeText(this, R.string.menu_media3_play_failed,
                android.widget.Toast.LENGTH_SHORT).show();
        return;
      }
      playUrl = relayUrl;
      // tg-early-fix1: page video keeps pulling the same stream
      // through the service worker and starves the relay (spinning
      // start). Pause page videos; relay fetch does not need them.
      try {
        tgView.evaluateJavascript(
            "document.querySelectorAll('video').forEach(function(v){try{v.pause()}catch(e){}})",
            null);
      } catch (Exception ignored) {}
      SpiderLog.log("tg-early-fix1 page video paused for relay");
    }
    // sniff-main-fix2: list play carries saved intro meta
    BrowserTab cur = currentTab();
    String[] meta = Media3Sniffer.metaFor(cur == null ? null : cur.webView, mediaUrl);
    String title = null, desc = null, source = null, poster = null;
    long durMs = 0L;
    if (meta != null && meta.length >= 4) {
      title = meta[0]; desc = meta[1]; source = meta[2];
      try { durMs = Long.parseLong(meta[3]); } catch (Exception ignored) {}
      if (meta.length > 4) poster = meta[4];
    }
    if (title == null || title.isEmpty()) {
      try { title = webViewGm.getTitle(); } catch (Exception ignored) {}
    }
    // sniff-eps-display-fix1: sniff list as-is becomes the player
    // 分集 row display; list/sniff logic itself untouched.
    // sniff-eps-current-fix1: 列表点播无 payload，分集只留
    // 当前视频（相册视频只留带格序号的行），旧嗅探行不进
    // 分集显示；嗅探列表本身不动。
    java.util.ArrayList<String[]> sniffEps = Media3Sniffer.filterCurrentMeta(
            Media3Sniffer.episodeSnapshot(
                cur == null ? null : cur.webView, mediaUrl, title, desc, source, durMs, poster),
            mediaUrl, null, null, false);
    boolean started = Media3Launcher.launch(this, playUrl, pageUrl, ua, cookie,
            title, poster, 0L, desc, source, durMs,
            sniffEps, Media3Sniffer.episodeIndex(sniffEps, mediaUrl));
    if (!started) {
      android.widget.Toast.makeText(this, R.string.menu_media3_play_failed, android.widget.Toast.LENGTH_SHORT).show();
    }
  }

  /** 浏览器嗅探列表：本页抓到的媒体地址，点哪个播哪个。 */
  private void showSniffList() {
    final java.util.ArrayList<String> urls;
    try {
      BrowserTab current = currentTab();
      urls = Media3Sniffer.list(current == null ? null : current.webView);
    } catch (Throwable ignored) {
      return;
    }
    if (urls == null || urls.isEmpty()) {
      android.widget.Toast.makeText(this, R.string.menu_media3_play_nothing, android.widget.Toast.LENGTH_SHORT).show();
      return;
    }
    final String[] items = new String[urls.size()];
    BrowserTab curTab = currentTab();
    for (int i = 0; i < urls.size(); i++) {
      String[] m = Media3Sniffer.metaFor(curTab == null ? null : curTab.webView, urls.get(i));
      items[i] = (m != null && m.length > 0 && !m[0].isEmpty())
              ? m[0] + "  " + sniffLabel(urls.get(i)) : sniffLabel(urls.get(i));
    }
    new android.app.AlertDialog.Builder(this)
        .setTitle(getString(R.string.menu_media3_sniff_list) + " (" + urls.size() + ")")
        .setItems(items, new android.content.DialogInterface.OnClickListener() {
          @Override
          public void onClick(android.content.DialogInterface dialog, int which) {
            if (which >= 0 && which < urls.size()) playMediaUrl(urls.get(which));
          }
        })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  /** 嗅探列表里一行显示什么：类型 + 域名 + 末尾一段，太长就截掉中间。 */
  private static String sniffLabel(String url) {
    if (url == null) return "";
    String lower = url.toLowerCase();
    int cut = lower.indexOf('?');
    if (cut < 0) cut = lower.indexOf('#');
    String path = (cut < 0) ? lower : lower.substring(0, cut);
    String type = "?";
    if (path.endsWith(".m3u8")) type = "m3u8";
    else if (path.endsWith(".mpd")) type = "mpd";
    else if (path.endsWith(".mp4")) type = "mp4";
    else if (path.endsWith(".webm")) type = "webm";
    else if (path.endsWith(".mkv")) type = "mkv";
    else if (path.endsWith(".flv")) type = "flv";
    else if (path.contains("/m3u8/")) type = "m3u8";
    String host = "";
    try {
      host = android.net.Uri.parse(url).getHost();
      if (host == null) host = "";
    } catch (Throwable ignored) {
    }
    String tail = path;
    int slash = path.lastIndexOf('/');
    if (slash >= 0 && slash + 1 < path.length()) tail = path.substring(slash + 1);
    String label = "[" + type + "] " + host + "/" + tail;
    if (label.length() > 90) label = label.substring(0, 42) + "..." + label.substring(label.length() - 45);
    return label;
  }

  private String getDbFilename() {
    return getString(R.string.app_name) + ".db";
  }

  // browser-tg-chan-fix19: system layer. Platform facts (checked
  // Android/Chromium docs): multiprocess renderer is default on
  // API 26+ 64-bit, no manifest meta-data enables it; one profile
  // has ONE shared renderer, priority = max of attached WebViews.
  // Separate profile would isolate TG but lose its login, so keep
  // login and make priority exclusive: current tab IMPORTANT
  // waived=false, background tabs WAIVED waived=true + onPause +
  // stopLoading so they neither hold nor load the shared renderer.
  // browser-tg-chan-fix20: exclusive priority (fix19) still
  // reclaimed with 3-4 tabs sharing one renderer. Entering TG
  // now closes/destroys every other tab WebView, leaving TG as
  // the only tab. History/bookmarks/cookies/login untouched
  // (closeTab only drops the tab and saves the session list).
  private boolean tgSingleClosing;
  public void onTgPageStarted(final WebView view, String url) {
    // browser-tg-chan-fix23: single-tab did not stop reclaim;
    // stop auto-closing other tabs, keep them and old login.
    SpiderLog.logSync("browser-tg-chan-fix23 tabs-kept url=" + url);
    // storage-swcap-fix2: TG SW cache hit 4GB; trim to 100MB on
    // TG entry (async, login/IndexedDB untouched).
    com.github.warren_bank.webmonkey.spider.StorageAudit.trimSwCacheAsync(this, "tg-entry");
    if (true) return;
    try {
      String host = android.net.Uri.parse(url).getHost();
      if (host == null || !(host.equals("telegram.org")
          || host.endsWith(".telegram.org"))) return;
    } catch (Throwable ignored) { return; }
    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
      @Override public void run() {
        if (isCurrentTabWebView(view)) closeOtherTabsForTg("page-started");
      }
    }, 500);
  }
  private void closeOtherTabsForTg(String where) {
    if (tgSingleClosing) return;
    BrowserTab current = currentTab();
    if (current == null || tabs.size() <= 1) return;
    String url = currentUrl();
    String host = null;
    try { host = android.net.Uri.parse(url).getHost(); }
    catch (Throwable ignored) {}
    if (host == null || !(host.equals("telegram.org")
        || host.endsWith(".telegram.org"))) return;
    int before = tabs.size();
    java.util.List<BrowserTab> others =
        new java.util.ArrayList<BrowserTab>();
    for (BrowserTab tab : tabs) if (tab != current) others.add(tab);
    tgSingleClosing = true;
    try {
      for (BrowserTab tab : others) {
        if (tabs.contains(tab)) closeTab(tab);
      }
    } finally { tgSingleClosing = false; }
    SpiderLog.logSync("browser-tg-chan-fix20 tg-single where=" + where
        + " host=" + host + " tabsBefore=" + before
        + " tabs=" + tabs.size() + " closed=" + others.size());
  }
  private void applyExclusiveRendererPolicy(String where) {
    closeOtherTabsForTg(where);
    BrowserTab current = currentTab();
    // resumeTimers is process-wide: do it before pausing bg tabs.
    try { if (current != null) current.webView.resumeTimers(); }
    catch (Throwable ignored) {}
    int bg = 0;
    for (BrowserTab tab : tabs) {
      try {
        if (tab == current) {
          tab.webView.setRendererPriorityPolicy(
              WebView.RENDERER_PRIORITY_IMPORTANT, false);
        } else {
          bg++;
          tab.webView.setRendererPriorityPolicy(
              WebView.RENDERER_PRIORITY_WAIVED, true);
          try { tab.webView.stopLoading(); } catch (Throwable ignored) {}
          try { tab.webView.onPause(); } catch (Throwable ignored) {}
        }
      } catch (Throwable e) {
        SpiderLog.logSync("browser-tg-chan-fix19 policy fail where="
            + where + " err=" + e);
      }
    }
    String proc = "?", imp = "?";
    try {
      android.app.ActivityManager am = (android.app.ActivityManager)
          getSystemService(android.content.Context.ACTIVITY_SERVICE);
      java.util.List<android.app.ActivityManager.RunningAppProcessInfo> ps =
          am.getRunningAppProcesses();
      if (ps != null) for (android.app.ActivityManager.RunningAppProcessInfo pi : ps) {
        if (pi.processName != null && (pi.processName.contains("sandboxed")
            || pi.processName.contains("webview")
            || pi.processName.equals(getPackageName()))) {
          proc += pi.processName + ":" + pi.importance + " ";
        }
      }
    } catch (Throwable ignored) {}
    String pkg = "?";
    try {
      android.content.pm.PackageInfo wp = WebView.getCurrentWebViewPackage();
      if (wp != null) pkg = wp.packageName + "/" + wp.versionName;
    } catch (Throwable ignored) {}
    int pri = -1; boolean waived = false;
    try {
      if (current != null) {
        pri = current.webView.getRendererRequestedPriority();
        waived = current.webView.getRendererPriorityWaivedWhenNotVisible();
      }
    } catch (Throwable ignored) {}
    SpiderLog.logSync("browser-tg-chan-fix19 exclusive where=" + where
        + " tabs=" + tabs.size() + " bgPaused=" + bg
        + " curPriority=" + pri + " curWaived=" + waived
        + " webviewPkg=" + pkg + " procs=" + proc);
  }

  // browser-tg-mem-fix3: 全标签统一渲染设置，同步日志带设置值
  private void applyRendererPolicy(WebView view, String where) {
    try {
      view.setRendererPriorityPolicy(
          WebView.RENDERER_PRIORITY_IMPORTANT, false);
      // browser-render-fix6: 回退 fix4 软件渲染层。abc 与 TG
      // 同时回收证明系统级回收，软件层没断循环还拖慢滚动，
      // 恢复硬件加速层；优先级 important 保留。
      view.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null);
      // browser-render-fix11: 保活 importance=100、avail 约
      // 2.8GB 仍约 12 秒 gone，排除内存/降级/profile/cookie。
      // WebView 无公开 Chromium flags API（disable-gpu/site
      // isolation 只能系统 webview-command-line，应用设不了），
      // 本轮关安全浏览（渲染进程额外服务）并要求手势才播媒体，
      // 降 GPU/watchdog 负担；旧登录/保活/止闪保留。
      try { view.getSettings().setSafeBrowsingEnabled(false); } catch (Throwable ignored) {}
      try { view.getSettings().setMediaPlaybackRequiresUserGesture(true); } catch (Throwable ignored) {}
      SpiderLog.logSync("browser-render-fix11 renderer where=" + where
          + " layer=hardware layerType=" + view.getLayerType()
          + " priority=important waived=false cacheMode="
          + view.getSettings().getCacheMode()
          + " safeBrowsing="
          + view.getSettings().getSafeBrowsingEnabled()
          + " heap=" + heapMb() + " tabs=" + tabs.size());
    } catch (Throwable e) {
      SpiderLog.logSync("browser-render-fix11 renderer fail where="
          + where + " err=" + e);
    }
  }

  // browser-tg-chan-fix18: TG service-worker requests bypass
  // WebViewClient; route them through the same TG media block.
  // Static guard: install once per process.
  private static boolean tgSwInstalled;
  protected void installTgServiceWorkerBlock() {
    if (tgSwInstalled) return;
    tgSwInstalled = true;
    try {
      android.webkit.ServiceWorkerController.getInstance()
        .setServiceWorkerClient(new android.webkit.ServiceWorkerClient() {
          @Override
          public android.webkit.WebResourceResponse shouldInterceptRequest(
              android.webkit.WebResourceRequest request) {
            return WmScriptBrowserWebViewClient_Base
                .interceptServiceWorker(request);
          }
        });
      SpiderLog.logSync("browser-tg-chan-fix18 sw-client installed");
    } catch (Throwable e) {
      SpiderLog.logSync("browser-tg-chan-fix18 sw-client fail err=" + e);
    }
  }

  protected void customizeWebView(WebViewGm webViewGm) {
    try {
      WebViewClientGm webViewClient = (WebViewClientGm) new WmScriptBrowserWebViewClient_Base(BrowserActivity_Base.this, webViewGm);

      webViewGm.setWebViewClient(webViewClient);
      installTgServiceWorkerBlock();
      // browser-tg-mem-fix2: 渲染进程优先级设为重要且不可见时
      // 不降级。默认策略下 TG 重页面渲染进程每约 11 秒被系统
      // 回收（didCrash=false、应用堆仅 5-9MB），恢复后又回收
      // 循环。IMPORTANT + waived=false 让系统优先保前台页面。
      applyRendererPolicy(webViewGm, "wire");
    }
    catch(Exception e) {
      SpiderLog.logSync("browser-tg-mem-fix3 customize fail err=" + e);
    }
  }

  protected void exit() {
    if (Build.VERSION.SDK_INT >= 21)
      finishAndRemoveTask();
    else
      finish();
  }

  private void processIntent(Intent in) {
    String url = in.getDataString();

    if ((url == null) || (url.length() == 0)) return;

    // 本次启动刚恢复过会话：外部网址开新标签，不顶掉恢复出来的
    // 当前标签（满 10 个才退回在当前标签打开）。标记用完清掉，
    // 之后的 onNewIntent 不走这条。
    boolean justRestored = restoredSessionAtStartup;
    restoredSessionAtStartup = false;
    BrowserTab current = currentTab();
    if (justRestored || (current != null && current.incognito)) {
      // 当前是无痕标签时外部网址也开普通新标签，不进无痕。
      if (openNewTab(url, true, false)) return;
    }
    scriptBrowser.loadUrl(url);
  }

  // ---------------------------------------------------------------------------------------------
  // 清除数据中心 / 搜索引擎 / 地址栏搜索与联想 / 下拉刷新 / 添加到主屏幕
  // ---------------------------------------------------------------------------------------------

  // ---- 清除数据中心（⋮ 菜单“清除数据”）----

  private static final String[] CLEAR_DATA_LABELS = new String[] {
          "缓存", "Cookie", "站点数据（含站点权限）", "历史记录"};

  /**
   * 清除数据中心：多选要清的项，点“清除所选”或“全部清除”都先
   * 弹确认（说清清什么、不清什么）再执行。书签、下载记录、脚本
   * 不在这个中心里，永远不清。菜单原有“清除 Cookie”入口保留。
   */
  private void showClearDataDialog() {
    final boolean[] checked = new boolean[CLEAR_DATA_LABELS.length];
    new AlertDialog.Builder(this)
            .setTitle("清除数据")
            .setMultiChoiceItems(CLEAR_DATA_LABELS, checked,
                    new DialogInterface.OnMultiChoiceClickListener() {
                      @Override
                      public void onClick(DialogInterface dialog, int which,
                                          boolean isChecked) {
                        checked[which] = isChecked;
                      }
                    })
            .setPositiveButton("清除所选", new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                boolean any = false;
                for (boolean c : checked) if (c) any = true;
                if (!any) {
                  Toast.makeText(BrowserActivity_Base.this,
                          "先勾选要清除的项", Toast.LENGTH_SHORT).show();
                  return;
                }
                confirmClearData(checked);
              }
            })
            .setNeutralButton("全部清除", new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                confirmClearData(new boolean[] {true, true, true, true});
              }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
  }

  private void confirmClearData(final boolean[] items) {
    StringBuilder names = new StringBuilder();
    for (int i = 0; i < items.length; i++) {
      if (!items[i]) continue;
      if (names.length() > 0) names.append("、");
      names.append(CLEAR_DATA_LABELS[i]);
    }
    new AlertDialog.Builder(this)
            .setTitle("确认清除")
            .setMessage("将清除：" + names.toString()
                    + "。\n书签、下载记录和脚本不会被清除。")
            .setPositiveButton("清除", new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                doClearData(items);
              }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
  }

  private void doClearData(boolean[] items) {
    StringBuilder done = new StringBuilder();
    try {
      if (items[0]) {
        // 缓存是进程共享的，任一标签的 WebView 调 clearCache 都清
        // 全部标签的缓存；用当前标签的调即可。
        BrowserTab current = currentTab();
        WebView wv = current != null ? current.webView
                : (scriptBrowser != null ? scriptBrowser.getWebView() : null);
        if (wv != null) wv.clearCache(true);
        done.append("缓存");
      }
      if (items[1]) {
        WebViewSettingsMgr.removeAllCookies();
        if (done.length() > 0) done.append("、");
        done.append("Cookie");
      }
      if (items[2]) {
        WebStorage.getInstance().deleteAllData();
        // 站点权限记忆（P1-6）跟站点数据一起清：清完站点再请求
        // 定位/摄像头/麦克风会重新弹站点询问。
        SettingsUtils.clearSitePermissions(this);
        if (done.length() > 0) done.append("、");
        done.append(CLEAR_DATA_LABELS[2]);
      }
      if (items[3]) {
        BrowserHistory.clear(this);
        if (done.length() > 0) done.append("、");
        done.append("历史记录");
      }
    } catch (Throwable ignored) {}
    Toast.makeText(this,
            done.length() > 0 ? "已清除：" + done.toString() : "清除失败",
            Toast.LENGTH_SHORT).show();
  }

  // ---- 搜索引擎（⋮ 菜单“搜索引擎”）----

  /**
   * 搜索引擎选择：百度/Bing/Google/自定义模板，当前打勾，选了
   * 存偏好（SettingsUtils），地址栏输关键词时按它拼搜索网址。
   * 入口放 ⋮ 菜单跟字号/桌面版挨着，好找；设置页不另加。
   */
  private void showSearchEngineDialog() {
    final String[] ids = new String[] {
            SettingsUtils.SEARCH_BAIDU, SettingsUtils.SEARCH_BING,
            SettingsUtils.SEARCH_GOOGLE, SettingsUtils.SEARCH_CUSTOM};
    final String[] labels = new String[] {"百度", "Bing", "Google", "自定义…"};
    String current = SettingsUtils.getSearchEngine(this);
    int checked = 1;
    for (int i = 0; i < ids.length; i++) {
      if (ids[i].equals(current)) checked = i;
    }
    new AlertDialog.Builder(this)
            .setTitle("搜索引擎")
            .setSingleChoiceItems(labels, checked,
                    new DialogInterface.OnClickListener() {
                      @Override
                      public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        if (SettingsUtils.SEARCH_CUSTOM.equals(ids[which])) {
                          showCustomSearchTemplateDialog();
                        } else {
                          SettingsUtils.setSearchEngine(
                                  BrowserActivity_Base.this, ids[which]);
                          Toast.makeText(BrowserActivity_Base.this,
                                  "搜索引擎：" + labels[which],
                                  Toast.LENGTH_SHORT).show();
                        }
                      }
                    })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
  }

  private void showCustomSearchTemplateDialog() {
    final EditText input = new EditText(this);
    input.setSingleLine(true);
    input.setHint("如 https://example.com/search?q=%s");
    String existing = SettingsUtils.getCustomSearchTemplate(this);
    if (existing != null && existing.length() > 0) {
      input.setText(existing);
      input.setSelection(existing.length());
    }
    int p = (int) (16 * getResources().getDisplayMetrics().density + 0.5f);
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(p, p / 2, p, 0);
    box.addView(input);
    new AlertDialog.Builder(this)
            .setTitle("自定义搜索引擎")
            .setMessage("填搜索网址模板，%s 是关键词占位。")
            .setView(box)
            .setPositiveButton("保存", new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                String template = input.getText().toString().trim();
                SettingsUtils.setCustomSearchTemplate(
                        BrowserActivity_Base.this, template);
                SettingsUtils.setSearchEngine(BrowserActivity_Base.this,
                        SettingsUtils.SEARCH_CUSTOM);
                Toast.makeText(BrowserActivity_Base.this,
                        template.length() > 0
                                ? "搜索引擎：自定义"
                                : "模板为空，搜索时暂用 Bing",
                        Toast.LENGTH_SHORT).show();
              }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
  }

  // ---- 地址栏：网址/搜索判定 + 本地联想（每标签接线，wireTab）----

  /**
   * 地址栏接线：覆盖库里“回车原文 loadUrl”的处理，改成先判定
   * 是网址还是关键词——网址补协议直接打开，关键词按所选搜索
   * 引擎打开；输入时下拉本地联想（历史+收藏匹配，不联网）。
   * 每标签一份，监听闭包捕获标签实例，联想列表随标签视图走，
   * 切标签不串。
   */
  private void setupAddressBar(final BrowserTab tab) {
    try {
      final EditText addressField = tab.scriptBrowser.getAddressField();
      if (addressField == null) return;
      // 聚焦时的原文快照：没改动就不出联想（点地址栏看当前网址
      // 时不该弹一列），改了才按输入匹配。
      final String[] focusSnapshot = new String[] {null};

      addressField.setOnEditorActionListener(
              new TextView.OnEditorActionListener() {
                @Override
                public boolean onEditorAction(TextView v, int actionId,
                                              KeyEvent event) {
                  if (actionId == EditorInfo.IME_ACTION_GO
                          || actionId == EditorInfo.IME_NULL) {
                    hideSuggestions(tab);
                    openAddressInput(tab, v.getText().toString());
                    tab.webView.requestFocus();
                    InputMethodManager imm = (InputMethodManager)
                            getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                      imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
                    }
                    return true;
                  }
                  return false;
                }
              });

      addressField.setOnFocusChangeListener(new View.OnFocusChangeListener() {
        @Override
        public void onFocusChange(View v, boolean hasFocus) {
          if (hasFocus) {
            focusSnapshot[0] = addressField.getText().toString();
            // 全选当前网址，直接打字就替换（跟 Chrome 一样）。
            addressField.selectAll();
          } else {
            focusSnapshot[0] = null;
            hideSuggestions(tab);
          }
        }
      });

      addressField.addTextChangedListener(new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start,
                                      int count, int after) {}
        @Override
        public void onTextChanged(CharSequence s, int start,
                                  int before, int count) {}
        @Override
        public void afterTextChanged(Editable s) {
          // 没聚焦时的改字是导航同步地址栏（changeAddressField），
          // 不是用户输入，不出联想；跟聚焦快照一样也没改动，不出。
          if (!addressField.hasFocus()) return;
          String text = s.toString();
          if (text.equals(focusSnapshot[0])) {
            hideSuggestions(tab);
            return;
          }
          // 导航把地址栏同步成新网址时（用户正聚焦着），文本会
          // 变成当前页网址，那也不是输入，收起联想。
          String current = tab.webView.getUrl();
          if (current != null && text.equals(current)) {
            hideSuggestions(tab);
            return;
          }
          updateSuggestions(tab, text);
        }
      });
    } catch (Throwable ignored) {}
  }

  /** 地址栏回车：判定网址/关键词后在当前标签打开。 */
  private void openAddressInput(BrowserTab tab, String raw) {
    if (raw == null) return;
    String input = raw.trim();
    if (input.length() == 0) return;
    String url = normalizeAddressInput(input);
    if (url == null) return;
    // 跟当前页同一个网址：刷新（沿用库里回车同址 reload 的行为）。
    String current = tab.webView.getUrl();
    if (url.equals(current)) {
      tab.webView.reload();
    } else {
      tab.scriptBrowser.loadUrl(url);
    }
  }

  /**
   * 输入判定：像网址就补协议返回网址，否则按所选搜索引擎拼
   * 搜索网址。localhost/IP/主机:端口算网址（走 http），带点
   * 域名算网址（走 https），带空格/单个词算关键词走搜索。
   */
  private String normalizeAddressInput(String input) {
    String lower = input.toLowerCase(Locale.US);
    // 已带协议/特殊 scheme：原样打开（跟以前行为一致）。
    if (lower.contains("://") || lower.startsWith("about:")
            || lower.startsWith("data:") || lower.startsWith("file:")
            || lower.startsWith("view-source:")) {
      return input;
    }
    if (!input.contains(" ") && looksLikeHost(input)) {
      String host = hostPart(input).toLowerCase(Locale.US);
      boolean local = host.equals("localhost") || isIpv4(host)
              || host.indexOf('.') < 0;
      return (local ? "http://" : "https://") + input;
    }
    try {
      String encoded = URLEncoder.encode(input, "UTF-8");
      String template = SettingsUtils.getSearchTemplate(this);
      return template.contains("%s")
              ? template.replace("%s", encoded)
              : template + encoded;
    } catch (Throwable e) {
      return null;
    }
  }

  /** 主机部分（第一个 / ? # 之前，去掉端口）。 */
  private static String hostPart(String input) {
    int end = input.length();
    for (int i = 0; i < input.length(); i++) {
      char c = input.charAt(i);
      if (c == '/' || c == '?' || c == '#') { end = i; break; }
    }
    String host = input.substring(0, end);
    int colon = host.lastIndexOf(':');
    if (colon > 0) host = host.substring(0, colon);
    return host;
  }

  private static boolean isIpv4(String host) {
    String[] parts = host.split("\\.");
    if (parts.length != 4) return false;
    for (String part : parts) {
      if (part.length() == 0 || part.length() > 3) return false;
      for (int i = 0; i < part.length(); i++) {
        if (!Character.isDigit(part.charAt(i))) return false;
      }
      try {
        if (Integer.parseInt(part) > 255) return false;
      } catch (NumberFormatException e) {
        return false;
      }
    }
    return true;
  }

  /** 输入像不像网址主机：localhost / IP / 带点域名 / 主机:端口。 */
  private static boolean looksLikeHost(String input) {
    int end = input.length();
    for (int i = 0; i < input.length(); i++) {
      char c = input.charAt(i);
      if (c == '/' || c == '?' || c == '#') { end = i; break; }
    }
    String authority = input.substring(0, end);
    if (authority.length() == 0) return false;
    String host = authority;
    int colon = authority.lastIndexOf(':');
    if (colon >= 0) {
      // 带端口：端口必须是数字，主机不能为空。
      String port = authority.substring(colon + 1);
      if (port.length() == 0) return false;
      for (int i = 0; i < port.length(); i++) {
        if (!Character.isDigit(port.charAt(i))) return false;
      }
      host = authority.substring(0, colon);
      if (host.length() == 0) return false;
    }
    String lowerHost = host.toLowerCase(Locale.US);
    if (lowerHost.equals("localhost") || isIpv4(lowerHost)) return true;
    // 主机字符集：字母/数字/连字符/点，首尾不能是点或连字符。
    for (int i = 0; i < lowerHost.length(); i++) {
      char c = lowerHost.charAt(i);
      boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
              || c == '-' || c == '.';
      if (!ok) return false;
    }
    if (lowerHost.startsWith(".") || lowerHost.startsWith("-")
            || lowerHost.endsWith(".") || lowerHost.endsWith("-")
            || lowerHost.contains("..")) {
      return false;
    }
    if (lowerHost.contains(".")) {
      // 带点域名：末段（顶级域）至少 2 个字母，免得把 "3.14"
      // 这类数字误判成网址。
      String tld = lowerHost.substring(lowerHost.lastIndexOf('.') + 1);
      if (tld.length() < 2) return false;
      for (int i = 0; i < tld.length(); i++) {
        char c = tld.charAt(i);
        if (c < 'a' || c > 'z') return false;
      }
      return true;
    }
    // 单个主机名只在带端口时算网址（myserver:8080），
    // 不带端口的单个词是关键词，走搜索。
    return colon >= 0;
  }

  /** 地址栏联想：历史在前、收藏在后，按网址去重，最多 8 条。 */
  private void updateSuggestions(final BrowserTab tab, String query) {
    try {
      View containerView = tab.scriptBrowser.getSuggestList();
      if (!(containerView instanceof LinearLayout)) return;
      LinearLayout container = (LinearLayout) containerView;
      String q = query == null ? "" : query.trim();
      if (q.length() == 0) {
        hideSuggestions(tab);
        return;
      }
      java.util.List<String[]> rows = new java.util.ArrayList<String[]>();
      java.util.Set<String> seen = new java.util.HashSet<String>();
      for (BrowserHistory.Entry e : BrowserHistory.search(this, q)) {
        if (rows.size() >= 8) break;
        if (seen.add(e.url)) rows.add(new String[] {e.title, e.url});
      }
      if (rows.size() < 8) {
        String kw = q.toLowerCase(Locale.US);
        for (BrowserBookmarks.Bookmark b : BrowserBookmarks.load(this)) {
          if (rows.size() >= 8) break;
          boolean match = b.title.toLowerCase(Locale.US).contains(kw)
                  || b.url.toLowerCase(Locale.US).contains(kw);
          if (match && seen.add(b.url)) {
            rows.add(new String[] {"★ " + b.title, b.url});
          }
        }
      }
      container.removeAllViews();
      if (rows.isEmpty()) {
        container.setVisibility(View.GONE);
        return;
      }
      SpiderTheme theme = SpiderTheme.load(this);
      float density = getResources().getDisplayMetrics().density;
      int padH = (int) (16 * density + 0.5f);
      int padV = (int) (8 * density + 0.5f);
      for (String[] row : rows) {
        final String url = row[1];
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setPadding(padH, padV, padH, padV);
        item.setBackgroundResource(
                android.R.drawable.list_selector_background);
        TextView tvTitle = new TextView(this);
        tvTitle.setText(row[0]);
        tvTitle.setTextSize(15);
        tvTitle.setTextColor(theme.text);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView tvUrl = new TextView(this);
        tvUrl.setText(url);
        tvUrl.setTextSize(12);
        tvUrl.setTextColor(theme.textSub);
        tvUrl.setSingleLine(true);
        tvUrl.setEllipsize(android.text.TextUtils.TruncateAt.END);
        item.addView(tvTitle);
        item.addView(tvUrl);
        item.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            hideSuggestions(tab);
            String current = tab.webView.getUrl();
            if (url.equals(current)) {
              tab.webView.reload();
            } else {
              tab.scriptBrowser.loadUrl(url);
            }
            tab.webView.requestFocus();
            InputMethodManager imm = (InputMethodManager)
                    getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
              imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
          }
        });
        container.addView(item);
      }
      container.setVisibility(View.VISIBLE);
    } catch (Throwable ignored) {}
  }

  private void hideSuggestions(BrowserTab tab) {
    try {
      View container = tab.scriptBrowser.getSuggestList();
      if (container != null) container.setVisibility(View.GONE);
    } catch (Throwable ignored) {}
  }

  // ---- 下拉刷新 + 边缘手势（每标签接线，wireTab）----

  /**
   * 下拉刷新：页面在最顶部（scrollY==0）时下拉，指示行按距离
   * 撑高，拉够松手 reload，不够回弹取消。自绘、无新依赖。
   * 只在顶部 + 下拉方向明确 + 手势刚开始就移动时接管触摸，
   * 其余全部放行：页面滚动、长按菜单（按住不动先触发，移动
   * 接管有时间窗保护）、选字、视频控件都不受影响。加载中、
   * 查找栏开着时不接管（不重复触发、不跟查找打架）。
   *
   * 边缘手势（P2-5，⋮ 菜单开关，默认关）：同一个触摸监听里
   * 合并判定——一个 WebView 只能挂一个 OnTouchListener。左
   * 边缘窄带起手右滑=后退、右边缘左滑=前进；横向主导才接管，
   * 竖向主导让给下拉刷新/页面滚动，页面中间起手的横滑（轮播
   * 图）不碰。接管后指示行显示方向，滑够距离松手才导航，
   * 不够取消。长按时间窗保护同下拉刷新（按住不动是长按菜单/
   * 选字，不抢）；小窗模式不触发；全屏视频时触摸在全屏视图
   * 上、到不了这里。只作用当前标签（后台标签摸不到）。
   */
  private void setupPullRefresh(final BrowserTab tab) {
    try {
      final WebView webView = tab.webView;
      final float density = getResources().getDisplayMetrics().density;
      final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
      final int triggerPx = (int) (56 * density + 0.5f);
      final int maxPullPx = (int) (96 * density + 0.5f);
      final int edgePx = (int) (24 * density + 0.5f);
      final int edgeTriggerPx = (int) (64 * density + 0.5f);
      // 手势状态（闭包持有，每标签一份）。
      final float[] downXY = new float[2];
      final long[] downTime = new long[1];
      final boolean[] tracking = new boolean[1];
      final boolean[] pulling = new boolean[1];
      // 边缘手势：0 无候选、1 左边缘（后退）、2 右边缘（前进）；
      // edgeActive=已接管（横向主导确认，指示行已显示）。
      final int[] edge = new int[1];
      final boolean[] edgeActive = new boolean[1];

      webView.setOnTouchListener(new View.OnTouchListener() {
        @Override
        public boolean onTouch(View v, MotionEvent event) {
          try {
            switch (event.getActionMasked()) {
              case MotionEvent.ACTION_DOWN:
                downXY[0] = event.getX();
                downXY[1] = event.getY();
                downTime[0] = event.getEventTime();
                pulling[0] = false;
                tracking[0] = webView.getScrollY() <= 0
                        && !tab.loading && !tab.findBarOpen;
                edge[0] = 0;
                edgeActive[0] = false;
                if (SettingsUtils.isEdgeGestureEnabled(BrowserActivity_Base.this)
                        && !isInPictureInPictureMode()) {
                  if (downXY[0] <= edgePx) {
                    edge[0] = 1;
                  } else if (downXY[0] >= webView.getWidth() - edgePx) {
                    edge[0] = 2;
                  }
                }
                return false;
              case MotionEvent.ACTION_MOVE: {
                float dx = event.getX() - downXY[0];
                float dy = event.getY() - downXY[1];
                // 边缘手势判定（下拉接管后不再判，方向已定）。
                if (edge[0] != 0 && !pulling[0]) {
                  if (event.getPointerCount() > 1) {
                    edge[0] = 0;
                    if (edgeActive[0]) {
                      edgeActive[0] = false;
                      collapsePullIndicator(tab);
                    }
                  } else {
                    float inward = (edge[0] == 1) ? dx : -dx;
                    if (!edgeActive[0]) {
                      if (inward > touchSlop
                              && inward > Math.abs(dy) * 1.5f
                              && event.getEventTime() - downTime[0] < 400) {
                        edgeActive[0] = true;
                        tracking[0] = false;
                      } else if (Math.abs(dy) > touchSlop
                              || inward < -touchSlop
                              || event.getEventTime() - downTime[0] >= 400) {
                        // 竖向主导/向外滑/按住太久：放弃边缘候选，
                        // 交给下拉刷新、滚动或长按。
                        edge[0] = 0;
                      }
                    }
                    if (edgeActive[0]) {
                      setEdgeIndicator(tab, edge[0],
                              inward >= edgeTriggerPx);
                      return true;
                    }
                  }
                }
                if (!tracking[0]) return false;
                if (event.getPointerCount() > 1) {
                  // 双指缩放：放弃接管，收起指示行。
                  tracking[0] = false;
                  if (pulling[0]) {
                    pulling[0] = false;
                    collapsePullIndicator(tab);
                  }
                  return false;
                }
                if (!pulling[0]) {
                  // 接管条件：下拉超 slop、方向明显向下、还在顶部、
                  // 且手势刚开始就移动（按住超过 400ms 才移动多半
                  // 是长按/选字，不抢）。
                  if (dy > touchSlop && dy > Math.abs(dx) * 1.5f
                          && webView.getScrollY() <= 0
                          && event.getEventTime() - downTime[0] < 400) {
                    pulling[0] = true;
                    edge[0] = 0;
                  } else if (dy < -touchSlop
                          || Math.abs(dx) > touchSlop) {
                    tracking[0] = false;
                    return false;
                  } else {
                    return false;
                  }
                }
                int height = (int) Math.min((dy - touchSlop) * 0.5f,
                        maxPullPx);
                if (height < 0) height = 0;
                setPullIndicator(tab, height, height >= triggerPx);
                return true;
              }
              case MotionEvent.ACTION_UP:
              case MotionEvent.ACTION_CANCEL: {
                boolean wasPulling = pulling[0];
                pulling[0] = false;
                tracking[0] = false;
                if (edgeActive[0]) {
                  int dir = edge[0];
                  edge[0] = 0;
                  edgeActive[0] = false;
                  collapsePullIndicator(tab);
                  float inward = (dir == 1)
                          ? event.getX() - downXY[0]
                          : downXY[0] - event.getX();
                  if (event.getActionMasked() == MotionEvent.ACTION_UP
                          && inward >= edgeTriggerPx) {
                    if (dir == 1) {
                      if (webView.canGoBack()) {
                        webView.goBack();
                      } else {
                        Toast.makeText(BrowserActivity_Base.this,
                                "已经是第一页", Toast.LENGTH_SHORT).show();
                      }
                    } else {
                      if (webView.canGoForward()) {
                        webView.goForward();
                      } else {
                        Toast.makeText(BrowserActivity_Base.this,
                                "已经是最后一页", Toast.LENGTH_SHORT).show();
                      }
                    }
                  }
                  return true;
                }
                edge[0] = 0;
                if (!wasPulling) return false;
                float dy = event.getY() - downXY[1];
                int height = (int) Math.min((dy - touchSlop) * 0.5f,
                        maxPullPx);
                collapsePullIndicator(tab);
                if (event.getActionMasked() == MotionEvent.ACTION_UP
                        && height >= triggerPx && !tab.loading) {
                  reloadCurrentTab(tab);
                }
                return true;
              }
              default:
                return false;
            }
          } catch (Throwable ignored) {
            return false;
          }
        }
      });
    } catch (Throwable ignored) {}
  }

  /** 边缘手势指示：复用下拉刷新指示行，固定高度显示方向文字。 */
  private void setEdgeIndicator(BrowserTab tab, int dir, boolean ready) {
    try {
      TextView indicator = (TextView) tab.scriptBrowser.getPullIndicator();
      if (indicator == null) return;
      float density = getResources().getDisplayMetrics().density;
      int heightPx = (int) (40 * density + 0.5f);
      ViewGroup.LayoutParams lp = indicator.getLayoutParams();
      if (lp != null && lp.height != heightPx) {
        lp.height = heightPx;
        indicator.setLayoutParams(lp);
      }
      if (dir == 1) {
        indicator.setText(ready ? "← 松手后退" : "← 后退");
      } else {
        indicator.setText(ready ? "松手前进 →" : "前进 →");
      }
    } catch (Throwable ignored) {}
  }

  private void setPullIndicator(BrowserTab tab, int heightPx,
                                boolean ready) {
    try {
      TextView indicator = (TextView) tab.scriptBrowser.getPullIndicator();
      if (indicator == null) return;
      ViewGroup.LayoutParams lp = indicator.getLayoutParams();
      if (lp != null && lp.height != heightPx) {
        lp.height = heightPx;
        indicator.setLayoutParams(lp);
      }
      indicator.setText(ready ? "↑ 松手刷新" : "↓ 下拉刷新");
    } catch (Throwable ignored) {}
  }

  private void collapsePullIndicator(BrowserTab tab) {
    setPullIndicator(tab, 0, false);
  }

  // ---- 添加到主屏幕（⋮ 菜单“添加到主屏幕”）----

  /** 当前页 favicon 到达：存到对应标签（带主机名核对）。 */
  public void onTabFavicon(WebView view, Bitmap icon) {
    try {
      BrowserTab tab = tabForWebView(view);
      if (tab == null || icon == null) return;
      tab.favicon = icon;
      String url = view.getUrl();
      tab.faviconHost = url == null ? null : Uri.parse(url).getHost();
    } catch (Throwable ignored) {}
  }

  /**
   * 添加到主屏幕：ShortcutManager 固定快捷方式（minSdk 26 可用，
   * 无需新权限）。标题用页面标题，图标优先当前站 favicon，
   * 没有就用首字生成。点击走现有外部网址打开机制
   *（ACTION_VIEW + 数据网址进 BrowserActivity 的 processIntent）。
   */
  private void addToHomeScreen() {
    try {
      String url = currentUrl();
      if (url == null || !(url.startsWith("http://")
              || url.startsWith("https://"))) {
        Toast.makeText(this, "当前页不能添加到主屏幕",
                Toast.LENGTH_SHORT).show();
        return;
      }
      ShortcutManager manager =
              (ShortcutManager) getSystemService(ShortcutManager.class);
      if (manager == null || !manager.isRequestPinShortcutSupported()) {
        Toast.makeText(this, "桌面不支持添加快捷方式",
                Toast.LENGTH_SHORT).show();
        return;
      }
      String host = Uri.parse(url).getHost();
      String title = currentTitle();
      if (title == null || title.length() == 0) {
        title = host != null ? host : url;
      }
      if (title.length() > 24) title = title.substring(0, 24);

      Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
      intent.setClassName(getPackageName(),
              "com.github.warren_bank.webmonkey.BrowserActivity");
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
              | Intent.FLAG_ACTIVITY_CLEAR_TOP
              | Intent.FLAG_ACTIVITY_SINGLE_TOP);

      ShortcutInfo info = new ShortcutInfo.Builder(this,
              "web_" + Integer.toHexString(url.hashCode()))
              .setShortLabel(title)
              .setLongLabel(title)
              .setIcon(Icon.createWithBitmap(makeShortcutIcon(title, host)))
              .setIntent(intent)
              .build();
      boolean requested = manager.requestPinShortcut(info, null);
      Toast.makeText(this,
              requested ? "已请求添加到主屏幕" : "添加失败，桌面没接受",
              Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(this, "添加到主屏幕失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 快捷方式图标（192x192）：当前站 favicon 居中放大垫白底；
   * 没有 favicon（或不是当前站的）就用主题色底 + 标题首字。
   */
  private Bitmap makeShortcutIcon(String title, String host) {
    int size = 192;
    Bitmap bitmap = Bitmap.createBitmap(size, size,
            Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(bitmap);
    BrowserTab current = currentTab();
    Bitmap favicon = null;
    if (current != null && current.favicon != null
            && host != null && host.equals(current.faviconHost)) {
      favicon = current.favicon;
    }
    if (favicon != null && favicon.getWidth() > 0
            && favicon.getHeight() > 0) {
      canvas.drawColor(Color.WHITE);
      int inner = 144;
      int left = (size - inner) / 2;
      RectF dst = new RectF(left, left, left + inner, left + inner);
      Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG
              | Paint.FILTER_BITMAP_FLAG);
      canvas.drawBitmap(favicon, null, dst, paint);
      return bitmap;
    }
    SpiderTheme theme = SpiderTheme.load(this);
    Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    bg.setColor(theme.accent);
    canvas.drawRect(0, 0, size, size, bg);
    String letter = "?";
    if (title != null && title.length() > 0) {
      letter = title.substring(0, 1).toUpperCase(Locale.US);
    } else if (host != null && host.length() > 0) {
      letter = host.substring(0, 1).toUpperCase(Locale.US);
    }
    Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    text.setColor(theme.accentText);
    text.setTextSize(96);
    text.setTextAlign(Paint.Align.CENTER);
    text.setFakeBoldText(true);
    Paint.FontMetrics fm = text.getFontMetrics();
    float y = size / 2f - (fm.ascent + fm.descent) / 2f;
    canvas.drawText(letter, size / 2f, y, text);
    return bitmap;
  }

  // ---------------------------------------------------------------------------------------------
  // WebView:
  // ---------------------------------------------------------------------------------------------

  // ---------------------------------------------------------------------------------------------
  // 网页权限（P1-6：定位/摄像头/麦克风）+ 打印/存 PDF（P2-3）
  // ---------------------------------------------------------------------------------------------

  /**
   * 权限种类（camera/mic/geo）对应的系统运行时权限；未知种类
   * 返回 null。站点询问文案和记忆键也用这套种类名。
   */
  private static String systemPermissionForKind(String kind) {
    if ("camera".equals(kind)) return Manifest.permission.CAMERA;
    if ("mic".equals(kind)) return Manifest.permission.RECORD_AUDIO;
    if ("geo".equals(kind)) return Manifest.permission.ACCESS_FINE_LOCATION;
    return null;
  }

  private static String labelForKind(String kind) {
    if ("camera".equals(kind)) return "摄像头";
    if ("mic".equals(kind)) return "麦克风";
    if ("geo".equals(kind)) return "你的位置";
    return kind;
  }

  /** origin 归一化成记忆键（去尾部斜杠，摄像头和定位共用一套）。 */
  private static String permissionOriginKey(String origin) {
    if (origin == null) return "";
    String key = origin.trim();
    while (key.endsWith("/")) key = key.substring(0, key.length() - 1);
    return key;
  }

  private static String permissionOriginHost(String originKey) {
    try {
      String host = Uri.parse(originKey).getHost();
      if (host != null && host.length() > 0) return host;
    } catch (Throwable ignored) {}
    return originKey;
  }

  private boolean hasSystemPermission(String permission) {
    try {
      return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    } catch (Throwable e) {
      return false;
    }
  }

  /** 有没有网页权限请求正在处理（站点询问/等系统权限结果）。 */
  private boolean webPermissionBusy() {
    return pendingPermissionRequest != null || pendingGeoCallback != null
            || pendingPermissionDialog != null;
  }

  private void clearPendingWebPermission() {
    pendingPermissionRequest = null;
    pendingPermissionTab = null;
    pendingGrantKinds = null;
    pendingGrantDrm = false;
    pendingGeoCallback = null;
    pendingGeoTab = null;
    pendingGeoOrigin = null;
    pendingPermissionDialog = null;
  }

  /**
   * 站点请求摄像头/麦克风（WmWebChromeClient.onPermissionRequest
   * 转发）。流程：DRM 直接 grant 保播放（不弹框）；摄像头/麦克风
   * 非当前标签直接 deny（跟后台 SSL 同保守策略）；当前标签先看
   * 站点记忆（无痕不读不写、每次都问），没记忆的种类弹站点
   * 询问，允许后再走系统运行时权限，任一环节拒绝就 deny 对应
   * 资源，页面拿到错误不崩。未知资源一律不 grant。
   */
  public void onWebPermissionRequest(WebView view, PermissionRequest request) {
    if (request == null) return;
    try {
      boolean wantCamera = false;
      boolean wantMic = false;
      boolean wantDrm = false;
      String[] resources = request.getResources();
      if (resources != null) {
        for (String resource : resources) {
          if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
            wantCamera = true;
          } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
            wantMic = true;
          } else if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(resource)) {
            wantDrm = true;
          }
        }
      }

      // 只要 DRM（或什么可 grant 的都没有）：直接处理，不弹框、
      // 不分前后台——后台标签的视频也要 DRM 才能继续播。
      if (!wantCamera && !wantMic) {
        if (wantDrm) {
          request.grant(new String[] {
                  PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID});
        } else {
          request.deny();
        }
        return;
      }

      BrowserTab tab = tabForWebView(view);
      if (tab == null || tab != currentTab() || webPermissionBusy()
              || isFinishing()) {
        request.deny();
        return;
      }

      String originKey = permissionOriginKey(
              request.getOrigin() == null ? "" : request.getOrigin().toString());
      java.util.List<String> wanted = new java.util.ArrayList<String>();
      if (wantCamera) wanted.add("camera");
      if (wantMic) wanted.add("mic");

      // 按站点记忆分拣：记过允许的直接进待 grant，记过拒绝的
      // 丢掉，没记过的弹站点询问。无痕标签不读记忆、全部询问。
      final java.util.List<String> approvedKinds =
              new java.util.ArrayList<String>();
      final java.util.List<String> askKinds =
              new java.util.ArrayList<String>();
      for (String kind : wanted) {
        Boolean remembered = tab.incognito ? null
                : SettingsUtils.getSitePermission(this, originKey, kind);
        if (remembered == null) {
          askKinds.add(kind);
        } else if (remembered.booleanValue()) {
          approvedKinds.add(kind);
        }
      }

      if (askKinds.isEmpty()) {
        finishWebPermissionRequest(tab, request, approvedKinds, wantDrm);
        return;
      }

      final BrowserTab askTab = tab;
      final PermissionRequest askRequest = request;
      final boolean askDrm = wantDrm;
      StringBuilder names = new StringBuilder();
      for (String kind : askKinds) {
        if (names.length() > 0) names.append("和");
        names.append(labelForKind(kind));
      }
      pendingPermissionRequest = request;
      pendingPermissionTab = tab;
      AlertDialog dialog = new AlertDialog.Builder(this)
              .setTitle("站点请求权限")
              .setMessage(permissionOriginHost(originKey)
                      + " 请求使用" + names.toString()
                      + "。\n允许后还会向系统申请权限。")
              .setPositiveButton("允许", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                  pendingPermissionDialog = null;
                  if (!askTab.incognito) {
                    for (String kind : askKinds) {
                      SettingsUtils.setSitePermission(
                              BrowserActivity_Base.this, originKey, kind, true);
                    }
                  }
                  approvedKinds.addAll(askKinds);
                  // pendingPermissionRequest 还留着：finish 里若要
                  // 申请系统权限，靠它在结果回来时完成 grant。
                  finishWebPermissionRequest(
                          askTab, askRequest, approvedKinds, askDrm);
                }
              })
              .setNegativeButton("拒绝", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                  pendingPermissionDialog = null;
                  if (!askTab.incognito) {
                    for (String kind : askKinds) {
                      SettingsUtils.setSitePermission(
                              BrowserActivity_Base.this, originKey, kind, false);
                    }
                  }
                  finishWebPermissionRequest(
                          askTab, askRequest, approvedKinds, askDrm);
                }
              })
              .setOnCancelListener(new DialogInterface.OnCancelListener() {
                @Override
                public void onCancel(DialogInterface dialog) {
                  // 取消（返回键/点外面）= 这次不给询问的种类，
                  // 但不记选择，下次还问；记过允许的照常 grant。
                  pendingPermissionDialog = null;
                  finishWebPermissionRequest(
                          askTab, askRequest, approvedKinds, askDrm);
                }
              })
              .show();
      pendingPermissionDialog = dialog;
    } catch (Throwable e) {
      clearPendingWebPermission();
      try {
        request.deny();
      } catch (Throwable ignored) {}
    }
  }

  /** 页面取消了权限请求：收掉询问对话框，清 pending，不 grant。 */
  public void onWebPermissionRequestCanceled(PermissionRequest request) {
    if (request != null && request == pendingPermissionRequest) {
      if (pendingPermissionDialog != null) {
        try {
          pendingPermissionDialog.dismiss();
        } catch (Throwable ignored) {}
      }
      clearPendingWebPermission();
    }
  }

  /**
   * 站点询问走完后收尾：待 grant 的种类查系统运行时权限，全有
   * 就直接 grant，缺的先 requestPermissions、结果回来再 grant
   * （见 onRequestPermissionsResult）。什么都 grant 不了就 deny。
   */
  private void finishWebPermissionRequest(BrowserTab tab,
          PermissionRequest request, java.util.List<String> kinds,
          boolean wantDrm) {
    try {
      java.util.List<String> missing = new java.util.ArrayList<String>();
      for (String kind : kinds) {
        String permission = systemPermissionForKind(kind);
        if (permission != null && !hasSystemPermission(permission)
                && !missing.contains(permission)) {
          missing.add(permission);
        }
      }
      if (missing.isEmpty()) {
        grantWebPermission(tab, request, kinds, wantDrm);
        return;
      }
      pendingPermissionRequest = request;
      pendingPermissionTab = tab;
      pendingGrantKinds = kinds;
      pendingGrantDrm = wantDrm;
      requestPermissions(
              missing.toArray(new String[missing.size()]),
              REQUEST_CODE_WEB_PERMISSION);
    } catch (Throwable e) {
      clearPendingWebPermission();
      try {
        request.deny();
      } catch (Throwable ignored) {}
    }
  }

  /**
   * 真正 grant：只 grant 系统权限已给的种类（+ DRM），一个都
   * 没有就 deny。标签已关/请求已失效就 deny 兜底，不崩。
   */
  private void grantWebPermission(BrowserTab tab, PermissionRequest request,
          java.util.List<String> kinds, boolean wantDrm) {
    clearPendingWebPermission();
    try {
      if (tab == null || !tabs.contains(tab)) {
        request.deny();
        return;
      }
      java.util.List<String> grant = new java.util.ArrayList<String>();
      if (wantDrm) {
        grant.add(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID);
      }
      if (kinds != null) {
        for (String kind : kinds) {
          String permission = systemPermissionForKind(kind);
          if (permission == null || !hasSystemPermission(permission)) continue;
          if ("camera".equals(kind)) {
            grant.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE);
          } else if ("mic".equals(kind)) {
            grant.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE);
          }
        }
      }
      if (grant.isEmpty()) {
        request.deny();
      } else {
        request.grant(grant.toArray(new String[grant.size()]));
      }
    } catch (Throwable e) {
      try {
        request.deny();
      } catch (Throwable ignored) {}
    }
  }

  /**
   * 站点请求位置（WmWebChromeClient
   * .onGeolocationPermissionsShowPrompt 转发）。流程跟摄像头/
   * 麦克风一致：非当前标签直接拒绝；站点记忆（无痕不读不写）；
   * 站点询问；系统定位权限；最后 callback.invoke。retain 一律
   * false——记忆由我们自己存，清除站点数据时能一并清掉。
   */
  public void onWebGeolocationPrompt(WebView view, final String origin,
          final GeolocationPermissions.Callback callback) {
    if (callback == null) return;
    try {
      BrowserTab tab = tabForWebView(view);
      if (tab == null || tab != currentTab() || webPermissionBusy()
              || isFinishing()) {
        callback.invoke(origin, false, false);
        return;
      }
      final String originKey = permissionOriginKey(origin);
      Boolean remembered = tab.incognito ? null
              : SettingsUtils.getSitePermission(this, originKey, "geo");
      if (remembered != null) {
        if (remembered.booleanValue()) {
          finishGeolocationPrompt(tab, origin, callback);
        } else {
          callback.invoke(origin, false, false);
        }
        return;
      }
      final BrowserTab askTab = tab;
      pendingGeoCallback = callback;
      pendingGeoTab = tab;
      pendingGeoOrigin = origin;
      AlertDialog dialog = new AlertDialog.Builder(this)
              .setTitle("站点请求权限")
              .setMessage(permissionOriginHost(originKey)
                      + " 请求获取你的位置。\n允许后还会向系统申请权限。")
              .setPositiveButton("允许", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                  pendingPermissionDialog = null;
                  if (!askTab.incognito) {
                    SettingsUtils.setSitePermission(
                            BrowserActivity_Base.this, originKey, "geo", true);
                  }
                  finishGeolocationPrompt(askTab, origin, callback);
                }
              })
              .setNegativeButton("拒绝", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                  pendingPermissionDialog = null;
                  if (!askTab.incognito) {
                    SettingsUtils.setSitePermission(
                            BrowserActivity_Base.this, originKey, "geo", false);
                  }
                  clearPendingWebPermission();
                  callback.invoke(origin, false, false);
                }
              })
              .setOnCancelListener(new DialogInterface.OnCancelListener() {
                @Override
                public void onCancel(DialogInterface dialog) {
                  pendingPermissionDialog = null;
                  clearPendingWebPermission();
                  callback.invoke(origin, false, false);
                }
              })
              .show();
      pendingPermissionDialog = dialog;
    } catch (Throwable e) {
      clearPendingWebPermission();
      try {
        callback.invoke(origin, false, false);
      } catch (Throwable ignored) {}
    }
  }

  /** 定位站点询问走完：系统定位权限有了就 invoke(true)，缺就申请。 */
  private void finishGeolocationPrompt(BrowserTab tab, String origin,
          GeolocationPermissions.Callback callback) {
    try {
      if (hasSystemPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
        clearPendingWebPermission();
        callback.invoke(origin, true, false);
        return;
      }
      pendingGeoCallback = callback;
      pendingGeoTab = tab;
      pendingGeoOrigin = origin;
      requestPermissions(
              new String[] {Manifest.permission.ACCESS_FINE_LOCATION},
              REQUEST_CODE_WEB_PERMISSION);
    } catch (Throwable e) {
      clearPendingWebPermission();
      try {
        callback.invoke(origin, false, false);
      } catch (Throwable ignored) {}
    }
  }

  /**
   * 系统运行时权限结果（网页权限专用码）：回来按当前授权状态
   * 完成 grant/invoke——用户给一部分就 grant 一部分，全拒就
   * deny，页面拿到错误不崩。申请期间标签关了也在这里兜底。
   */
  @Override
  public void onRequestPermissionsResult(int requestCode,
          String[] permissions, int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    if (requestCode != REQUEST_CODE_WEB_PERMISSION) return;
    if (pendingPermissionRequest != null) {
      grantWebPermission(pendingPermissionTab, pendingPermissionRequest,
              pendingGrantKinds, pendingGrantDrm);
    } else if (pendingGeoCallback != null) {
      GeolocationPermissions.Callback callback = pendingGeoCallback;
      BrowserTab tab = pendingGeoTab;
      String origin = pendingGeoOrigin;
      clearPendingWebPermission();
      boolean allow = tab != null && tabs.contains(tab)
              && hasSystemPermission(Manifest.permission.ACCESS_FINE_LOCATION);
      try {
        callback.invoke(origin, allow, false);
      } catch (Throwable ignored) {}
    }
  }

  /**
   * 打印/存 PDF（P2-3，⋮ 菜单）：当前标签交给系统打印框架，
   * 系统界面里可选打印机或存 PDF。标题空用网址，空白页不调。
   */
  private void printCurrentPage() {
    BrowserTab current = currentTab();
    WebView webView = current != null ? current.webView
            : (scriptBrowser != null ? scriptBrowser.getWebView() : null);
    String url = currentUrl();
    if (webView == null || url == null || url.length() == 0
            || "about:blank".equals(url)) {
      Toast.makeText(this, "当前页没有可打印的内容", Toast.LENGTH_SHORT).show();
      return;
    }
    try {
      PrintManager printManager =
              (PrintManager) getSystemService(Context.PRINT_SERVICE);
      if (printManager == null) {
        Toast.makeText(this, "系统打印不可用", Toast.LENGTH_SHORT).show();
        return;
      }
      String title = currentTitle();
      if (title == null || title.length() == 0) title = url;
      PrintDocumentAdapter adapter = webView.createPrintDocumentAdapter(title);
      printManager.print(title, adapter, null);
    } catch (Throwable e) {
      Toast.makeText(this, "打印打开失败", Toast.LENGTH_SHORT).show();
    }
  }


  // ---- 阅读模式（P2-2）：JS 抽正文套干净模板，新标签显示 ----

  // 正文抽取脚本：选段落文本量最高的容器（链接占比/杂项类名
  // 扣分），按文档顺序抽标题/段落/图片/列表/引用；抽不到
  // （正文太短）返回 null。小说章节类 div+br 页面走行兜底。
  // 自写启发式，不引 readability 库。返回 JSON 字符串。
  private static final String READER_JS =

          "(function () {\n" +
          "try {\n" +
          "var BAD = /(nav|menu|sidebar|side-bar|footer|header|comment|advert|promo|related|share|social|popup|modal|banner|breadcrumb|pagination|toolbar|widget|recommend|ranking|hotlist)/i;\n" +
          "var GOOD = /(article|content|post|entry|text|body|detail|news|story|chapter|read)/i;\n" +
          "function txt(el) {\n" +
          "return (el.innerText || el.textContent || '').replace(/\\s+/g, ' ').trim();\n" +
          "}\n" +
          "function linkRatio(el) {\n" +
          "var t = txt(el).length;\n" +
          "if (!t) return 1;\n" +
          "var l = 0;\n" +
          "var as = el.getElementsByTagName('a');\n" +
          "for (var i = 0; i < as.length; i++) l += txt(as[i]).length;\n" +
          "return l / t;\n" +
          "}\n" +
          "function visible(el) {\n" +
          "var s = window.getComputedStyle(el);\n" +
          "return s.display !== 'none' && s.visibility !== 'hidden';\n" +
          "}\n" +
          "function ident(el) {\n" +
          "var c = '';\n" +
          "try { c = (el.className && el.className.toString) ? el.className.toString() : ''; } catch (e) {}\n" +
          "return c + ' ' + (el.id || '');\n" +
          "}\n" +
          "function badAncestor(el, root) {\n" +
          "var n = el;\n" +
          "while (n && n !== root) {\n" +
          "if (BAD.test(ident(n))) return true;\n" +
          "n = n.parentElement;\n" +
          "}\n" +
          "return false;\n" +
          "}\n" +
          "var cands = [];\n" +
          "var els = document.querySelectorAll('article,main,[role=\"main\"],div,section');\n" +
          "for (var i = 0; i < els.length; i++) {\n" +
          "var el = els[i];\n" +
          "var ps = el.getElementsByTagName('p');\n" +
          "if (ps.length < 2) continue;\n" +
          "var plen = 0;\n" +
          "for (var j = 0; j < ps.length; j++) {\n" +
          "var pt = txt(ps[j]);\n" +
          "if (pt.length > 20) plen += pt.length;\n" +
          "}\n" +
          "if (plen < 200) continue;\n" +
          "var lr = linkRatio(el);\n" +
          "if (lr > 0.5) continue;\n" +
          "var score = plen * (1 - lr);\n" +
          "var tag = el.tagName.toLowerCase();\n" +
          "if (tag === 'article' || tag === 'main') score *= 1.5;\n" +
          "var idt = ident(el);\n" +
          "if (GOOD.test(idt)) score *= 1.3;\n" +
          "if (BAD.test(idt)) score *= 0.3;\n" +
          "var n = el.getElementsByTagName('*').length;\n" +
          "score /= (1 + Math.log(n + 1) / Math.log(10));\n" +
          "cands.push({ el: el, score: score, plen: plen });\n" +
          "}\n" +
          "if (!cands.length) return null;\n" +
          "cands.sort(function (a, b) { return b.score - a.score; });\n" +
          "var root = cands[0].el;\n" +
          "var blocks = [];\n" +
          "var totalText = 0;\n" +
          "var lastText = '';\n" +
          "function pushBlock(t, x, src, alt, level) {\n" +
          "if (blocks.length >= 400) return;\n" +
          "if (x && x.length > 5000) x = x.substring(0, 5000);\n" +
          "if (t !== 'img') {\n" +
          "if (!x) return;\n" +
          "if (x === lastText) return;\n" +
          "lastText = x;\n" +
          "totalText += x.length;\n" +
          "}\n" +
          "blocks.push({ t: t, x: x || '', src: src || '', alt: alt || '', level: level || 0 });\n" +
          "}\n" +
          "var nodes = root.querySelectorAll('h1,h2,h3,h4,h5,h6,p,img,li,blockquote,pre');\n" +
          "for (var k = 0; k < nodes.length; k++) {\n" +
          "var node = nodes[k];\n" +
          "var tg = node.tagName.toLowerCase();\n" +
          "if (!visible(node)) continue;\n" +
          "if (badAncestor(node, root)) continue;\n" +
          "if (tg === 'img') {\n" +
          "var src = node.currentSrc || node.src || '';\n" +
          "if (!/^https?:\\/\\//i.test(src)) continue;\n" +
          "if (node.naturalWidth && node.naturalWidth < 100) continue;\n" +
          "if (node.naturalHeight && node.naturalHeight < 60) continue;\n" +
          "pushBlock('img', '', src, (node.alt || '').trim(), 0);\n" +
          "} else if (tg.charAt(0) === 'h') {\n" +
          "var ht = txt(node);\n" +
          "if (ht && ht.length < 200) pushBlock('h', ht, '', '', parseInt(tg.charAt(1), 10));\n" +
          "} else if (tg === 'p') {\n" +
          "if (node.querySelector('p')) continue;\n" +
          "var pt2 = txt(node);\n" +
          "if (pt2.length >= 15 && linkRatio(node) < 0.6) pushBlock('p', pt2, '', '', 0);\n" +
          "} else if (tg === 'li') {\n" +
          "var lt = txt(node);\n" +
          "if (lt.length >= 5 && linkRatio(node) < 0.6) pushBlock('li', lt, '', '', 0);\n" +
          "} else if (tg === 'blockquote') {\n" +
          "var qt = txt(node);\n" +
          "if (qt.length >= 15 && linkRatio(node) < 0.6) pushBlock('q', qt, '', '', 0);\n" +
          "} else if (tg === 'pre') {\n" +
          "var rt = (node.innerText || node.textContent || '').trim();\n" +
          "if (rt.length >= 10) pushBlock('pre', rt, '', '', 0);\n" +
          "}\n" +
          "}\n" +
          "if (totalText < 300) {\n" +
          "var lines = (root.innerText || '').split('\\n');\n" +
          "var fb = [];\n" +
          "var fbText = 0;\n" +
          "var prev = '';\n" +
          "for (var m = 0; m < lines.length; m++) {\n" +
          "var line = lines[m].replace(/\\s+/g, ' ').trim();\n" +
          "if (line.length < 20 || line === prev) continue;\n" +
          "if (linkRatio(root) > 0.5) break;\n" +
          "prev = line;\n" +
          "fb.push({ t: 'p', x: line.substring(0, 5000), src: '', alt: '', level: 0 });\n" +
          "fbText += line.length;\n" +
          "if (fb.length >= 400) break;\n" +
          "}\n" +
          "if (fbText > totalText) {\n" +
          "var imgs = [];\n" +
          "for (var q = 0; q < blocks.length; q++) if (blocks[q].t === 'img') imgs.push(blocks[q]);\n" +
          "blocks = fb.concat(imgs);\n" +
          "totalText = fbText;\n" +
          "}\n" +
          "}\n" +
          "if (totalText < 200 || !blocks.length) return null;\n" +
          "var title = '';\n" +
          "var h1 = root.querySelector('h1') || document.querySelector('h1');\n" +
          "if (h1) title = txt(h1);\n" +
          "if (!title || title.length > 120) {\n" +
          "title = (document.title || '').split(/[-_|–—·]/)[0].trim();\n" +
          "}\n" +
          "if (!title) title = location.hostname;\n" +
          "if (blocks.length && blocks[0].t === 'h' && blocks[0].x === title) blocks.shift();\n" +
          "var out = JSON.stringify({ title: title, url: location.href, blocks: blocks });\n" +
          "if (out.length > 600000) out = out.substring(0, 600000);\n" +
          "return out;\n" +
          "} catch (e) {\n" +
          "return null;\n" +
          "}\n" +
          "})()";

  /**
   * 阅读模式（P2-2，⋮ 菜单）：当前页跑抽取 JS，结果在新标签
   * 用 loadDataWithBaseURL 显示（地址栏还是原文网址，返回键
   * 关标签回原文页，原文页状态保留）。无痕标签开的阅读标签
   * 继承无痕；满 10 个 openNewTab 已 Toast。抽不到正文
   *（首页/列表页/视频页）Toast 提示，不崩。
   */
  private void openReaderMode() {
    final BrowserTab current = currentTab();
    final String url = currentUrl();
    if (current == null || url == null
            || !(url.startsWith("http://") || url.startsWith("https://"))) {
      Toast.makeText(this, "当前页不能用阅读模式", Toast.LENGTH_SHORT).show();
      return;
    }
    final boolean incognito = current.incognito;
    try {
      current.webView.evaluateJavascript(READER_JS,
              new android.webkit.ValueCallback<String>() {
        @Override
        public void onReceiveValue(String value) {
          if (isFinishing()) return;
          String json = null;
          try {
            Object parsed = new org.json.JSONTokener(
                    value == null ? "null" : value).nextValue();
            if (parsed instanceof String) json = (String) parsed;
          } catch (Throwable ignored) {}
          if (json == null || json.length() == 0) {
            Toast.makeText(BrowserActivity_Base.this,
                    "这页没抽到正文", Toast.LENGTH_SHORT).show();
            return;
          }
          showReaderPage(url, incognito, json);
        }
      });
    } catch (Throwable e) {
      Toast.makeText(this, "这页没抽到正文", Toast.LENGTH_SHORT).show();
    }
  }

  // ---- 翻译（browser-translate-fix1）：划词 + 整页 ----

  private Runnable openAiSettings() {
    return new Runnable() {
      @Override
      public void run() {
        startActivity(new Intent(BrowserActivity_Base.this,
                SettingsActivity.class));
      }
    };
  }

  /** 网页选中文字的系统选区菜单里加“翻译”。 */
  @Override
  public void onActionModeStarted(android.view.ActionMode mode) {
    super.onActionModeStarted(mode);
    try {
      Menu menu = mode.getMenu();
      SpiderLog.log("browser-translate-fix3 actionMode type=" + mode.getType()
              + " items=" + menu.size());
      if (menu.findItem(991001) == null) {
        MenuItem item = menu.add(Menu.NONE, 991001, 0, "翻译");
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        item.setOnMenuItemClickListener(
                new MenuItem.OnMenuItemClickListener() {
          @Override
          public boolean onMenuItemClick(MenuItem mi) {
            BrowserTab current = currentTab();
            if (current != null) {
              BrowserTranslate.translateSelection(
                      BrowserActivity_Base.this, current.webView,
                      current.incognito, openAiSettings());
            }
            return true;
          }
        });
        // 浮动选区工具栏菜单已生成，后加的项须 invalidate 才显示。
        mode.invalidate();
      }
    } catch (Throwable e) {
      SpiderLog.log("browser-translate-fix3 actionMode fail: " + e);
    }
  }

  /** 整页翻译（⋮ 菜单）：复用阅读模式抽取，译完在新标签显示，
   * 原文/译文可切换；无痕继承。 */
  private void translateWholePage() {
    final BrowserTab current = currentTab();
    final String url = currentUrl();
    if (current == null || url == null
            || !(url.startsWith("http://") || url.startsWith("https://"))) {
      Toast.makeText(this, "当前页不能整页翻译", Toast.LENGTH_SHORT).show();
      return;
    }
    final boolean incognito = current.incognito;
    try {
      current.webView.evaluateJavascript(READER_JS,
              new android.webkit.ValueCallback<String>() {
        @Override
        public void onReceiveValue(String value) {
          if (isFinishing()) return;
          String json = null;
          try {
            Object parsed = new org.json.JSONTokener(
                    value == null ? "null" : value).nextValue();
            if (parsed instanceof String) json = (String) parsed;
          } catch (Throwable ignored) {}
          if (json == null || json.length() == 0) {
            Toast.makeText(BrowserActivity_Base.this,
                    "这页没抽到正文", Toast.LENGTH_SHORT).show();
            return;
          }
          org.json.JSONObject readerJson;
          try {
            readerJson = new org.json.JSONObject(json);
          } catch (Throwable e) {
            Toast.makeText(BrowserActivity_Base.this,
                    "这页没抽到正文", Toast.LENGTH_SHORT).show();
            return;
          }
          BrowserTranslate.translatePage(BrowserActivity_Base.this,
                  readerJson, url, incognito, openAiSettings(),
                  new BrowserTranslate.PageCallback() {
            @Override
            public void onHtml(String html) {
              if (isFinishing() || html == null) return;
              if (!openNewTab("about:blank", true, incognito)) return;
              BrowserTab reader = currentTab();
              if (reader == null) return;
              try {
                reader.scriptBrowser.loadDataWithBaseURL(url, html);
              } catch (Throwable e) {
                Toast.makeText(BrowserActivity_Base.this,
                        "整页翻译打开失败", Toast.LENGTH_SHORT).show();
              }
            }
          });
        }
      });
    } catch (Throwable e) {
      Toast.makeText(this, "这页没抽到正文", Toast.LENGTH_SHORT).show();
    }
  }

  /** 抽取结果拼模板 HTML，在新标签显示。 */
  private void showReaderPage(String origUrl, boolean incognito, String json) {
    String html;
    try {
      html = buildReaderHtml(origUrl, new org.json.JSONObject(json));
    } catch (Throwable e) {
      html = null;
    }
    if (html == null) {
      Toast.makeText(this, "这页没抽到正文", Toast.LENGTH_SHORT).show();
      return;
    }
    if (!openNewTab("about:blank", true, incognito)) return;
    BrowserTab reader = currentTab();
    if (reader == null) return;
    try {
      reader.scriptBrowser.loadDataWithBaseURL(origUrl, html);
    } catch (Throwable e) {
      Toast.makeText(this, "阅读模式打开失败", Toast.LENGTH_SHORT).show();
    }
  }

  /** 抽取块拼干净模板：颜色跟浏览器主题，图片自适应宽度。 */
  private String buildReaderHtml(String origUrl, org.json.JSONObject root) {
    org.json.JSONArray blocks = root.optJSONArray("blocks");
    if (blocks == null || blocks.length() == 0) return null;
    String title = root.optString("title", "");
    if (title.length() == 0) title = "阅读模式";
    SpiderTheme theme = SpiderTheme.load(this);
    StringBuilder sb = new StringBuilder();
    sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">");
    sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">");
    sb.append("<title>").append(escapeHtmlText(title)).append("</title><style>");
    sb.append("body{margin:0;padding:20px 18px 48px;background:")
            .append(hexColor(theme.bg)).append(";color:").append(hexColor(theme.text))
            .append(";font-size:18px;line-height:1.8;font-family:sans-serif;word-break:break-word}");
    sb.append("h1{font-size:24px;line-height:1.4;margin:8px 0 12px}");
    sb.append("h2{font-size:21px;line-height:1.4}h3{font-size:19px;line-height:1.4}");
    sb.append("h4,h5,h6{font-size:18px;line-height:1.4}");
    sb.append("p{margin:0 0 14px;text-align:justify}");
    sb.append("img{max-width:100%;height:auto;display:block;margin:12px auto;border-radius:6px}");
    sb.append("figure{margin:0}figcaption{font-size:13px;color:")
            .append(hexColor(theme.textSub)).append(";text-align:center;margin:-6px 0 14px}");
    sb.append("ul{margin:0 0 14px;padding-left:22px}li{margin:0 0 8px}");
    sb.append("blockquote{margin:0 0 14px;padding:4px 14px;border-left:3px solid ")
            .append(hexColor(theme.accent)).append(";color:")
            .append(hexColor(theme.textSub)).append("}");
    sb.append("pre{white-space:pre-wrap;font-size:14px;background:")
            .append(hexColor(theme.card)).append(";padding:12px;border-radius:6px;overflow-x:auto}");
    sb.append(".meta{font-size:13px;color:").append(hexColor(theme.textSub))
            .append(";margin-bottom:20px}");
    sb.append(".meta a,.foot a{color:").append(hexColor(theme.accent))
            .append(";text-decoration:none}");
    sb.append(".foot{margin-top:32px;padding-top:16px;border-top:1px solid ")
            .append(hexColor(theme.border)).append(";font-size:14px}");
    sb.append("</style></head><body>");
    sb.append("<h1>").append(escapeHtmlText(title)).append("</h1>");
    sb.append("<div class=\"meta\">阅读模式 · <a href=\"")
            .append(escapeHtmlText(origUrl)).append("\">查看原文</a></div>");
    boolean inList = false;
    for (int i = 0; i < blocks.length(); i++) {
      org.json.JSONObject b = blocks.optJSONObject(i);
      if (b == null) continue;
      String t = b.optString("t", "");
      String x = b.optString("x", "");
      if ("li".equals(t)) {
        if (!inList) { sb.append("<ul>"); inList = true; }
        sb.append("<li>").append(escapeHtmlText(x)).append("</li>");
        continue;
      }
      if (inList) { sb.append("</ul>"); inList = false; }
      if ("h".equals(t)) {
        int level = b.optInt("level", 2);
        if (level < 2) level = 2;
        if (level > 6) level = 6;
        sb.append("<h").append(level).append(">")
                .append(escapeHtmlText(x))
                .append("</h").append(level).append(">");
      } else if ("p".equals(t)) {
        sb.append("<p>").append(escapeHtmlText(x)).append("</p>");
      } else if ("q".equals(t)) {
        sb.append("<blockquote>").append(escapeHtmlText(x)).append("</blockquote>");
      } else if ("pre".equals(t)) {
        sb.append("<pre>").append(escapeHtmlText(x)).append("</pre>");
      } else if ("img".equals(t)) {
        String src = b.optString("src", "");
        String alt = b.optString("alt", "");
        if (src.length() == 0) continue;
        sb.append("<figure><img src=\"").append(escapeHtmlText(src))
                .append("\" alt=\"").append(escapeHtmlText(alt)).append("\">");
        if (alt.length() > 0) {
          sb.append("<figcaption>").append(escapeHtmlText(alt)).append("</figcaption>");
        }
        sb.append("</figure>");
      }
    }
    if (inList) sb.append("</ul>");
    sb.append("<div class=\"foot\"><a href=\"").append(escapeHtmlText(origUrl))
            .append("\">查看原文</a></div>");
    sb.append("</body></html>");
    return sb.toString();
  }

  private static String escapeHtmlText(String s) {
    if (s == null) return "";
    return s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;");
  }

  private static String hexColor(int color) {
    return String.format(Locale.US, "#%06X", 0xFFFFFF & color);
  }

  // ---- 收藏当前页选文件夹（P2-4） ----

  /**
   * 收藏当前页：先选文件夹（未分类/现有文件夹/新建文件夹）。
   * 已经收藏过的，选文件夹等于移动过去，选当前所在文件夹
   * 提示已经收藏过了。
   */
  private void showBookmarkAddDialog() {
    final String url = currentUrl();
    if (url == null || url.length() == 0) {
      Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      return;
    }
    final String title = currentTitle();
    final BrowserBookmarks.Bookmark existing = BrowserBookmarks.find(this, url);
    final java.util.List<String> labels = new java.util.ArrayList<String>();
    final java.util.List<String> values = new java.util.ArrayList<String>();
    labels.add("未分类" + (existing != null && existing.folder.length() == 0 ? "（当前）" : ""));
    values.add("");
    for (String f : BrowserBookmarks.folders(this)) {
      labels.add(f + (existing != null && f.equals(existing.folder) ? "（当前）" : ""));
      values.add(f);
    }
    labels.add("＋ 新建文件夹…");
    values.add(null);
    new AlertDialog.Builder(this)
            .setTitle(existing == null ? "收藏当前页" : "已收藏，移到文件夹")
            .setItems(labels.toArray(new String[labels.size()]),
                    new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                String target = values.get(which);
                if (target == null) {
                  showBookmarkNewFolderDialog(title, url, existing);
                } else {
                  doBookmarkAdd(title, url, target, existing);
                }
              }
            })
            .show();
  }

  private void showBookmarkNewFolderDialog(final String title, final String url,
                                           final BrowserBookmarks.Bookmark existing) {
    final EditText et = new EditText(this);
    et.setHint("文件夹名");
    int p = (int) (16 * getResources().getDisplayMetrics().density + 0.5f);
    LinearLayout form = new LinearLayout(this);
    form.setPadding(p, p, p, p);
    form.addView(et);
    new AlertDialog.Builder(this)
            .setTitle("新建文件夹")
            .setView(form)
            .setPositiveButton("确定", new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                String name = et.getText().toString().trim();
                if (name.length() == 0) {
                  Toast.makeText(BrowserActivity_Base.this,
                          "文件夹名不能为空", Toast.LENGTH_SHORT).show();
                  return;
                }
                doBookmarkAdd(title, url, name, existing);
              }
            })
            .setNegativeButton("取消", null)
            .show();
  }

  private void doBookmarkAdd(String title, String url, String folder,
                             BrowserBookmarks.Bookmark existing) {
    if (existing == null) {
      if (BrowserBookmarks.add(this, title, url, folder)) {
        Toast.makeText(this, folder.length() == 0
                ? "已收藏" : "已收藏到「" + folder + "」",
                Toast.LENGTH_SHORT).show();
      } else {
        Toast.makeText(this, "已经收藏过了", Toast.LENGTH_SHORT).show();
      }
    } else if (folder.equals(existing.folder)) {
      Toast.makeText(this, "已经收藏过了", Toast.LENGTH_SHORT).show();
    } else if (BrowserBookmarks.moveToFolder(this, url, folder)) {
      Toast.makeText(this, folder.length() == 0
              ? "已移到未分类" : "已移到「" + folder + "」",
              Toast.LENGTH_SHORT).show();
    }
  }

  private void initWebView(BrowserTab tab) {
    WebViewGm webView = tab.webView;

    WmDownloadListener downloadListener = new WmDownloadListener(/* Activity */ this, /* WebView */ webView);
    webView.setDownloadListener(downloadListener);

    // media3 hand-off bridge (see Media3Bridge + res/raw/media3_inject.js)
    webView.addJavascriptInterface(new Media3Bridge(this, webView), Media3Bridge.JS_NAME);

    WmWebChromeClient webChromeClient = new WmWebChromeClient(/* Activity */ this, /* WebView */ webView);
    tab.chromeClient = webChromeClient;
    webView.setWebChromeClient(webChromeClient);

    // 注册进设置管理器（桌面版/字号/UA 应用到全部标签）并给这个
    // 标签应用设置（无痕标签关 DOM 存储/缓存）；清缓存等进程级
    // 初始化只在第一个标签时做。
    WebViewSettingsMgr.initStaticResources(/* Context */ this, /* WebView */ webView);
    WebViewSettingsMgr.initWebView(webView, tab.incognito);
    // 第三方 Cookie 按标签：无痕标签不接受（这是少数能按 WebView
    // 设的 Cookie 开关）；普通标签保持默认接受。
    try {
      android.webkit.CookieManager.getInstance()
              .setAcceptThirdPartyCookies(webView, !tab.incognito);
    } catch (Throwable ignored) {}
  }

  // ---------------------------------------------------------------------------------------------
  // IBrowser:
  // ---------------------------------------------------------------------------------------------

  public String getCurrentUrl() {
    return scriptBrowser.getCurrentUrl();
  }

  public void setCurrentUrl(String url) {
    scriptBrowser.changeAddressField(url);
  }

}
