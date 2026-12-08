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

import java.util.List;

import at.pardus.android.webview.gm.demo.WebViewGmImpl;
import at.pardus.android.webview.gm.run.WebViewClientGm;
import at.pardus.android.webview.gm.run.WebViewGm;
import at.pardus.android.webview.gm.store.ui.ScriptBrowser;

import android.app.AlertDialog;
import android.app.DownloadManager;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Rational;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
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

  // WmScriptJsCode 静态资源只初始化一次（每标签接线都会走到这里）。
  private boolean scriptJsCodeStaticInitDone;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    // 不要标题栏：上面那行 "WebMonkey" 是 Activity 的 label，
    // 藏掉它，顶部标签栏（浏览/影视/阅读）才是第一行，跟影视一样。
    // 必须在 super.onCreate（父类可能调 setContentView）之前调。
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    super.onCreate(savedInstanceState);

    // 文件选择回调路由：静态监听只注册这一个路由器，转发给当前
    // 标签的 WmWebChromeClient（见 registerFileUriRouter）。
    registerFileUriRouter();

    // 首个标签：父类 openScriptBrowser 已建好 scriptBrowser 并
    // setContentView（主页加载的 250ms 防抖还没到），登记成
    // tab[0] 并接线，跟单标签时同一套接线、同一时机。
    BrowserTab firstTab = new BrowserTab(nextTabId++, scriptBrowser);
    tabs.add(firstTab);
    activationOrder.add(firstTab);
    currentTabIndex = 0;
    wireTab(firstTab);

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
      tabs.add(tab);
      wireTab(tab);
      if (switchTo) {
        switchToTab(tabs.size() - 1);
      } else {
        try { tab.webView.onPause(); } catch (Throwable ignored) {}
        updateTabCountButtons();
      }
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
    BrowserTab target = tabs.get(index);
    BrowserTab current = currentTab();
    target.lastActiveAt = System.currentTimeMillis();
    // 激活栈：目标挪到栈顶（最近用过的）。关当前标签时按这个
    // 顺序回退，见 closeTab。
    activationOrder.remove(target);
    activationOrder.add(target);
    if (target == current) return;

    if (current != null) {
      try { current.webView.onPause(); } catch (Throwable ignored) {}
    }
    currentTabIndex = index;
    scriptBrowser = target.scriptBrowser;
    showBrowserView(target.scriptBrowser.getBrowser());
    WebViewSettingsMgr.setCurrentWebView(target.webView);
    try { target.webView.onResume(); } catch (Throwable ignored) {}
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
    return true;
  }

  /** window.close()：关对应标签（只剩一个时变主页新标签）。 */
  public void onCloseWindow(WebView window) {
    try {
      BrowserTab tab = tabForWebView(window);
      if (tab != null) closeTab(tab);
    } catch (Throwable ignored) {}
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
      tvNew.setPadding(dp(12), dp(4), 0, dp(4));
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
      // 从子页面（脚本列表/编辑器）回来：顶部标签栏按当前主题
      // 重建一次（影视侧可能改过主题），容器和标签视图不动。
      SpiderTheme theme = SpiderTheme.load(this);
      LinearLayout newTabBar = MainTabs.buildTabBar(this, MainTabs.TAB_BROWSE,
              theme.topBg, theme.text, theme.textSub, theme.accent, theme.border);
      if (tabBarView != null) browserWrapper.removeView(tabBarView);
      tabBarView = newTabBar;
      browserWrapper.addView(tabBarView, 0);
      super.setContentView(browserWrapper);
      browserWrapperShown = true;
    }
    // 工具栏按当前主题着色，跟标签栏一个色系，不突兀。
    ScriptBrowser sb = scriptBrowserForView(view);
    if (sb != null) applyBrowserToolbarTheme(sb, SpiderTheme.load(this));
  }

  /** 浏览器视图对应的 ScriptBrowser（主题着色用）。 */
  private ScriptBrowser scriptBrowserForView(View view) {
    for (BrowserTab tab : tabs) {
      if (tab.scriptBrowser.getBrowser() == view) return tab.scriptBrowser;
    }
    return scriptBrowser;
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
      if (toolbar != null) toolbar.setBackgroundColor(theme.topBg);
      View pill = sb.getAddressPill();
      if (pill != null) pill.setBackground(SpiderTheme.rounded(this, theme.inputBg, 20));
      EditText addressField = sb.getAddressField();
      if (addressField != null) {
        addressField.setTextColor(theme.text);
        addressField.setHintTextColor(theme.textSub);
      }
      View divider = sb.getToolbarDivider();
      if (divider != null) divider.setBackgroundColor(theme.border);
      TextView btnReload = (TextView) sb.getReloadButton();
      if (btnReload != null) btnReload.setTextColor(theme.textSub);
      TextView btnMenu = (TextView) sb.getMenuButton();
      if (btnMenu != null) btnMenu.setTextColor(theme.textSub);
      // 导航栏补齐的新按钮/锁图标同款着色（次字色）。
      TextView btnBack = (TextView) sb.getBackButton();
      if (btnBack != null) btnBack.setTextColor(theme.textSub);
      TextView btnForward = (TextView) sb.getForwardButton();
      if (btnForward != null) btnForward.setTextColor(theme.textSub);
      TextView btnHome = (TextView) sb.getHomeButton();
      if (btnHome != null) btnHome.setTextColor(theme.textSub);
      TextView lockIcon = (TextView) sb.getLockIcon();
      if (lockIcon != null) lockIcon.setTextColor(theme.textSub);
      TextView btnTabs = (TextView) sb.getTabsButton();
      if (btnTabs != null) btnTabs.setTextColor(theme.textSub);
      // 页内查找栏同款着色：底=顶栏底、输入字=主字、提示/计数/按钮=次字。
      View findBar = sb.getFindBar();
      if (findBar != null) findBar.setBackgroundColor(theme.topBg);
      EditText findField = sb.getFindField();
      if (findField != null) {
        findField.setTextColor(theme.text);
        findField.setHintTextColor(theme.textSub);
      }
      TextView findCount = (TextView) sb.getFindCount();
      if (findCount != null) findCount.setTextColor(theme.textSub);
      TextView btnFindPrev = (TextView) sb.getFindPrevButton();
      if (btnFindPrev != null) btnFindPrev.setTextColor(theme.textSub);
      TextView btnFindNext = (TextView) sb.getFindNextButton();
      if (btnFindNext != null) btnFindNext.setTextColor(theme.textSub);
      TextView btnFindClose = (TextView) sb.getFindCloseButton();
      if (btnFindClose != null) btnFindClose.setTextColor(theme.textSub);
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
      // 页内查找栏同理：进小窗藏，出小窗只在当前标签开着时才恢复。
      View findBar = scriptBrowser.getFindBar();
      if (findBar != null) {
        findBar.setVisibility(isInPictureInPictureMode
                ? View.GONE
                : (current != null && current.findBarOpen ? View.VISIBLE : View.GONE));
      }
    }
  }

  @Override
  public void onBackPressed() {
    BrowserTab current = currentTab();
    // 页内查找栏开着时，返回键先关查找栏（清高亮），不退页面。
    if (current != null && current.findBarOpen) {
      hideFindBar(current);
      return;
    }
    // 多标签：当前标签没后退栈（比如刚开的新标签）且还有别的
    // 标签时，返回键关掉当前标签、切回最近用过的那个，不走父类
    // 的 placeHistory（不然会跳去脚本列表/退出，很反直觉）。
    if (current != null && tabs.size() > 1 && !current.webView.canGoBack()) {
      closeTab(current);
      return;
    }
    super.onBackPressed();
  }

  @Override
  protected void onPause() {
    // 去影视/阅读或退后台：先停掉所有标签的加载，再走父类
    //（父类存 lastUrl、停当前标签、关脚本库）。不停后台标签的话，
    // 它加载完查脚本会撞已关闭的脚本库。
    for (BrowserTab tab : tabs) {
      try { tab.webView.stopLoading(); } catch (Throwable ignored) {}
    }
    super.onPause();
  }

  @Override
  protected void onResume() {
    super.onResume();
    // 父类已开脚本库 + resumeTimers（进程级）；只恢复当前标签的
    // WebView，后台标签保持 onPause 状态（省电、不出声）。
    BrowserTab current = currentTab();
    if (current != null) {
      try { current.webView.onResume(); } catch (Throwable ignored) {}
    }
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
      // 收藏当前页：标题取网页标题，没有就用网址。
      String url = currentUrl();
      if (url == null || url.length() == 0) {
        Toast.makeText(this, "当前页没有网址", Toast.LENGTH_SHORT).show();
      } else if (BrowserBookmarks.add(this, currentTitle(), url)) {
        Toast.makeText(this, "已收藏", Toast.LENGTH_SHORT).show();
      } else {
        Toast.makeText(this, "已经收藏过了", Toast.LENGTH_SHORT).show();
      }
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
    } else if (item.getItemId() == R.id.menu_find) {
      showFindBar();
      return true;
    } else if (item.getItemId() == R.id.menu_desktop) {
      toggleDesktopMode();
      return true;
    } else if (item.getItemId() == R.id.menu_textzoom) {
      showTextZoomDialog();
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
    } else if (item.getItemId() == R.id.menu_media3_play) {
      playCurrentVideoWithMedia3();
      return true;
    } else if (item.getItemId() == R.id.menu_media3_sniff_list) {
      showSniffList();
      return true;
    } else if (item.getItemId() == R.id.menu_settings) {
      Intent in = new Intent(BrowserActivity_Base.this, SettingsActivity.class);
      startActivity(in);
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
          android.widget.PopupMenu popup = new android.widget.PopupMenu(BrowserActivity_Base.this, v);
          popup.getMenuInflater().inflate(R.menu.impl_menu, popup.getMenu());
          // 桌面版开关的勾选状态每次打开菜单时现刷（菜单每次新建，
          // 状态以偏好为准，重启应用也对）。
          try {
            MenuItem desktopItem = popup.getMenu().findItem(R.id.menu_desktop);
            if (desktopItem != null) {
              desktopItem.setChecked(SettingsUtils.isDesktopMode(BrowserActivity_Base.this));
            }
          } catch (Throwable ignored) {}
          popup.setOnMenuItemClickListener(new android.widget.PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
              return onOptionsItemSelected(item);
            }
          });
          popup.show();
        }
      });
    } catch (Throwable ignored) {}
  }

  /**
   * 导航栏按钮接线（后退/前进/主页/停止-刷新合一）。按钮视图从
   * ScriptBrowser 拿（库布局 id，App 侧 R 里没有）。刷新按钮库里
   * 原本接的是 reload()，这里重设监听覆盖成停止/刷新合一：
   * 加载中显示 ✕、点了 stopLoading()；加载完显示 ↻、点了 reload()。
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
            try {
              tab.scriptBrowser.loadUrl(SettingsUtils.getHomePage(BrowserActivity_Base.this));
            } catch (Throwable ignored) {}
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
                tab.webView.stopLoading();
                // 停了之后进度回调不一定再来，手动收尾：
                // 进度条隐藏、按钮变回 ↻。
                onBrowserProgress(tab.webView, 100);
              } else {
                tab.webView.reload();
              }
            } catch (Throwable ignored) {}
          }
        });
      }
      refreshNavBar(tab);
    } catch (Throwable ignored) {}
  }

  /**
   * 刷导航栏状态：后退/前进按 canGoBack/canGoForward 置灰（alpha）、
   * 锁图标按当前 URL scheme 切（https 🔒，http/其他 ⚠）、刷新按钮
   * 按加载状态切字形（加载中 ✕，否则 ↻）。页面开始/完成/历史变化
   * 时由 WmScriptBrowserWebViewClient_Base 通知调用。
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
      TextView lockIcon = (TextView) sb.getLockIcon();
      if (lockIcon != null) {
        String url = tab.webView.getUrl();
        boolean https = url != null && url.toLowerCase().startsWith("https:");
        lockIcon.setText(https ? "🔒" : "⚠");
      }
      TextView btnReload = (TextView) sb.getReloadButton();
      if (btnReload != null) {
        btnReload.setText(tab.loading ? "✕" : "↻");
      }
    } catch (Throwable ignored) {}
  }

  /**
   * 加载进度（WmWebChromeClient.onProgressChanged 转发进来，带来源
   * WebView；库的 onProgressChanged 已被 App 的 WmWebChromeClient
   * 替换失效，所以进度必须从这里走）。记到来源标签上；是当前标签
   * 才驱动进度条显隐/数值，加载状态翻转时刷一次导航栏（✕/↻）。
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
      // 切回来时 switchToTab 按记录恢复进度条和 ✕/↻。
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
    if (openNewTab(url, false)) {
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

    boolean started = Media3Launcher.launch(this, mediaUrl, pageUrl, ua, cookie);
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
    for (int i = 0; i < urls.size(); i++) items[i] = sniffLabel(urls.get(i));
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

  protected void customizeWebView(WebViewGm webViewGm) {
    try {
      WebViewClientGm webViewClient = (WebViewClientGm) new WmScriptBrowserWebViewClient_Base(BrowserActivity_Base.this, webViewGm);

      webViewGm.setWebViewClient(webViewClient);
    }
    catch(Exception e) {}
  }

  protected void exit() {
    if (Build.VERSION.SDK_INT >= 21)
      finishAndRemoveTask();
    else
      finish();
  }

  private void processIntent(Intent in) {
    String url = in.getDataString();

    if ((url != null) && (url.length() > 0))
      scriptBrowser.loadUrl(url);
  }

  // ---------------------------------------------------------------------------------------------
  // WebView:
  // ---------------------------------------------------------------------------------------------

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
    // 标签应用设置；清缓存等进程级初始化只在第一个标签时做。
    WebViewSettingsMgr.initStaticResources(/* Context */ this, /* WebView */ webView);
    WebViewSettingsMgr.initWebView(webView);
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
