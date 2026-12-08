package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.file_input.CaptureImageFileHelper;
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
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class BrowserActivity_Base extends WebViewGmImpl implements IBrowser {

  // 顶部标签栏（setContentView 里建的），进小窗时要藏起来只留网页。
  private LinearLayout tabBarView;

  // AI 写源（fix43）：菜单“AI 写源”打开，底部浮出写源面板；懒建，
  // 第一次点菜单时才建（那时 scriptBrowser 已有）。
  private AiSourceWriter aiSourceWriter;

  // 当前页是否正在加载（WmWebChromeClient.onProgressChanged 转发进来，
  // 见 onBrowserProgress）：决定刷新按钮显示 ✕ 还是 ↻、进度条显隐。
  private boolean browserLoading;

  // 页内查找栏是否开着（⋮ 菜单“页内查找”打开）：进小窗时随工具栏
  // 一起藏、出小窗按这个状态恢复；返回键先关它再走原来的返回。
  private boolean findBarOpen;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    // 不要标题栏：上面那行 "WebMonkey" 是 Activity 的 label，
    // 藏掉它，顶部标签栏（浏览/影视/阅读）才是第一行，跟影视一样。
    // 必须在 super.onCreate（父类可能调 setContentView）之前调。
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    super.onCreate(savedInstanceState);

    // ⋮ 菜单按钮改成 PopupMenu（见 setupMenuButton 的注释）。
    setupMenuButton();

    // 导航栏按钮（后退/前进/主页/停止-刷新合一，见 setupNavBar）。
    setupNavBar();

    // 长按菜单（链接打开/复制/分享、图片保存，见 setupLongPressMenu）。
    setupLongPressMenu();

    // 页内查找栏接线（默认隐藏，⋮ 菜单打开，见 setupFindBar）。
    setupFindBar();

    WebViewGm webViewGm = scriptBrowser.getWebView();
    customizeWebView(webViewGm);

    WebViewClientGm webViewClient = webViewGm.getWebViewClient();
    String secret = webViewClient.getSecret();
    WmJsApi jsApi = new WmJsApi(secret, /* Activity */ this, /* WebViewGm */ webViewGm, /* IBrowser */ this);

    WmScriptJsCode.initStaticResources(/* Context */ this);
    WmScriptJsCode scriptJsCode = new WmScriptJsCode(jsApi);
    webViewGm.addJavascriptInterface(jsApi.getJsInterface(), WmJsApi.GlobalJsApiNamespace);
    webViewClient.setScriptJsCode(scriptJsCode);

    initWebView(webViewGm);

    processIntent(getIntent());

    WmScriptUpdateMgr.run_check_interval(this, scriptStore);
  }

  @Override
  public void onNewIntent (Intent in) {
    super.onNewIntent(in);
    processIntent(in);
  }

  @Override
  public void setContentView(View view) {
    // 只有浏览器主视图才加顶部标签栏（浏览/影视/阅读）：脚本列表、脚本编辑器
    // 那两个子页面不加。scriptBrowser 是父类 ScriptManagerActivity 的字段。
    if (scriptBrowser != null && view == scriptBrowser.getBrowser()) {
      SpiderTheme theme = SpiderTheme.load(this);
      LinearLayout wrapper = new LinearLayout(this);
      wrapper.setOrientation(LinearLayout.VERTICAL);
      tabBarView = MainTabs.buildTabBar(this, MainTabs.TAB_BROWSE,
              theme.topBg, theme.text, theme.textSub, theme.accent, theme.border);
      wrapper.addView(tabBarView);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
              LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
      view.setLayoutParams(lp);
      // 崩溃修复：从脚本列表/编辑器返回时，浏览器视图还挂在上一个
      // wrapper 里，直接 addView 会抛 "child already has a parent"
      // 崩掉。挂新 wrapper 前先从旧 parent 上摘下来。
      if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
      wrapper.addView(view);
      // 工具栏按当前主题着色，跟标签栏一个色系，不突兀。
      applyBrowserToolbarTheme(theme);
      super.setContentView(wrapper);
    } else {
      // 同上：子页面视图若还挂在旧 parent 上，先摘再 setContentView。
      if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
      super.setContentView(view);
    }
  }

  // 浏览器工具栏（地址栏那一行）按 SpiderTheme 着色：工具栏底=顶栏底、
  // 地址 pill=输入框底、字=主字、提示=次字、分割线=边框色、刷新=次字。
  // 工具栏的视图从 ScriptBrowser 拿（库里才能用 R.id，App 侧的 R 里
  // 没有库布局的 id，直接写 R.id.browserToolbar 会编不过）。
  // 着色失败（视图拿不到之类）也不能把浏览器弄崩，包一层 try。
  private void applyBrowserToolbarTheme(SpiderTheme theme) {
    try {
      if (scriptBrowser == null) return;
      View toolbar = scriptBrowser.getToolbar();
      if (toolbar != null) toolbar.setBackgroundColor(theme.topBg);
      View pill = scriptBrowser.getAddressPill();
      if (pill != null) pill.setBackground(SpiderTheme.rounded(this, theme.inputBg, 20));
      EditText addressField = scriptBrowser.getAddressField();
      if (addressField != null) {
        addressField.setTextColor(theme.text);
        addressField.setHintTextColor(theme.textSub);
      }
      View divider = scriptBrowser.getToolbarDivider();
      if (divider != null) divider.setBackgroundColor(theme.border);
      TextView btnReload = (TextView) scriptBrowser.getReloadButton();
      if (btnReload != null) btnReload.setTextColor(theme.textSub);
      TextView btnMenu = (TextView) scriptBrowser.getMenuButton();
      if (btnMenu != null) btnMenu.setTextColor(theme.textSub);
      // 导航栏补齐的新按钮/锁图标同款着色（次字色）。
      TextView btnBack = (TextView) scriptBrowser.getBackButton();
      if (btnBack != null) btnBack.setTextColor(theme.textSub);
      TextView btnForward = (TextView) scriptBrowser.getForwardButton();
      if (btnForward != null) btnForward.setTextColor(theme.textSub);
      TextView btnHome = (TextView) scriptBrowser.getHomeButton();
      if (btnHome != null) btnHome.setTextColor(theme.textSub);
      TextView lockIcon = (TextView) scriptBrowser.getLockIcon();
      if (lockIcon != null) lockIcon.setTextColor(theme.textSub);
      // 页内查找栏同款着色：底=顶栏底、输入字=主字、提示/计数/按钮=次字。
      View findBar = scriptBrowser.getFindBar();
      if (findBar != null) findBar.setBackgroundColor(theme.topBg);
      EditText findField = scriptBrowser.getFindField();
      if (findField != null) {
        findField.setTextColor(theme.text);
        findField.setHintTextColor(theme.textSub);
      }
      TextView findCount = (TextView) scriptBrowser.getFindCount();
      if (findCount != null) findCount.setTextColor(theme.textSub);
      TextView btnFindPrev = (TextView) scriptBrowser.getFindPrevButton();
      if (btnFindPrev != null) btnFindPrev.setTextColor(theme.textSub);
      TextView btnFindNext = (TextView) scriptBrowser.getFindNextButton();
      if (btnFindNext != null) btnFindNext.setTextColor(theme.textSub);
      TextView btnFindClose = (TextView) scriptBrowser.getFindCloseButton();
      if (btnFindClose != null) btnFindClose.setTextColor(theme.textSub);
    } catch (Throwable ignored) {}
  }

  @Override
  public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode,
          Configuration newConfig) {
    super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
    // 进小窗只留网页（视频）：标签栏和工具栏都藏，网页铺满小窗；出小窗恢复。
    int vis = isInPictureInPictureMode ? View.GONE : View.VISIBLE;
    if (tabBarView != null) tabBarView.setVisibility(vis);
    if (scriptBrowser != null) {
      View toolbar = scriptBrowser.getToolbar();
      if (toolbar != null) toolbar.setVisibility(vis);
      View divider = scriptBrowser.getToolbarDivider();
      if (divider != null) divider.setVisibility(vis);
      // 进度条随工具栏一起藏；出小窗时只在还在加载时才恢复显示。
      View progress = scriptBrowser.getProgressBar();
      if (progress != null) {
        progress.setVisibility(isInPictureInPictureMode
                ? View.GONE
                : (browserLoading ? View.VISIBLE : View.GONE));
      }
      // 页内查找栏同理：进小窗藏，出小窗只在开着时才恢复。
      View findBar = scriptBrowser.getFindBar();
      if (findBar != null) {
        findBar.setVisibility(isInPictureInPictureMode
                ? View.GONE
                : (findBarOpen ? View.VISIBLE : View.GONE));
      }
    }
  }

  @Override
  public void onBackPressed() {
    // 页内查找栏开着时，返回键先关查找栏（清高亮），不退页面；
    // 没开就走原来的返回。
    if (findBarOpen) {
      hideFindBar();
      return;
    }
    super.onBackPressed();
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

  /** AI 写源面板开关（fix43）。 */
  private void toggleAiWriter() {
    try {
      if (aiSourceWriter == null) {
        if (scriptBrowser == null || scriptBrowser.getWebView() == null) {
          Toast.makeText(this, "浏览器还没准备好", Toast.LENGTH_SHORT).show();
          return;
        }
        aiSourceWriter = new AiSourceWriter(this, scriptBrowser.getWebView());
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
   * 在 onCreate 里 super.onCreate 之后调（那时 scriptBrowser 已有）。
   */
  private void setupMenuButton() {
    try {
      if (scriptBrowser == null) return;
      View btnMenu = scriptBrowser.getMenuButton();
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
   * 在 onCreate 里 setupMenuButton() 之后调。
   */
  private void setupNavBar() {
    try {
      if (scriptBrowser == null) return;
      View btnBack = scriptBrowser.getBackButton();
      if (btnBack != null) {
        btnBack.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try {
              WebViewGm webView = scriptBrowser.getWebView();
              if (webView != null && webView.canGoBack()) webView.goBack();
            } catch (Throwable ignored) {}
            refreshNavBar();
          }
        });
      }
      View btnForward = scriptBrowser.getForwardButton();
      if (btnForward != null) {
        btnForward.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try {
              WebViewGm webView = scriptBrowser.getWebView();
              if (webView != null && webView.canGoForward()) webView.goForward();
            } catch (Throwable ignored) {}
            refreshNavBar();
          }
        });
      }
      View btnHome = scriptBrowser.getHomeButton();
      if (btnHome != null) {
        btnHome.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try {
              scriptBrowser.loadUrl(SettingsUtils.getHomePage(BrowserActivity_Base.this));
            } catch (Throwable ignored) {}
          }
        });
      }
      View btnReload = scriptBrowser.getReloadButton();
      if (btnReload != null) {
        btnReload.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try {
              WebViewGm webView = scriptBrowser.getWebView();
              if (webView == null) return;
              if (browserLoading) {
                webView.stopLoading();
                // 停了之后进度回调不一定再来，手动收尾：
                // 进度条隐藏、按钮变回 ↻。
                onBrowserProgress(100);
              } else {
                webView.reload();
              }
            } catch (Throwable ignored) {}
          }
        });
      }
      refreshNavBar();
    } catch (Throwable ignored) {}
  }

  /**
   * 刷导航栏状态：后退/前进按 canGoBack/canGoForward 置灰（alpha）、
   * 锁图标按当前 URL scheme 切（https 🔒，http/其他 ⚠）、刷新按钮
   * 按加载状态切字形（加载中 ✕，否则 ↻）。页面开始/完成/历史变化
   * 时由 WmScriptBrowserWebViewClient_Base 通知调用。
   */
  public void refreshNavBar() {
    try {
      if (scriptBrowser == null) return;
      WebViewGm webView = scriptBrowser.getWebView();
      View btnBack = scriptBrowser.getBackButton();
      if (btnBack != null) {
        btnBack.setAlpha(webView != null && webView.canGoBack() ? 1f : 0.3f);
      }
      View btnForward = scriptBrowser.getForwardButton();
      if (btnForward != null) {
        btnForward.setAlpha(webView != null && webView.canGoForward() ? 1f : 0.3f);
      }
      TextView lockIcon = (TextView) scriptBrowser.getLockIcon();
      if (lockIcon != null) {
        String url = currentUrl();
        boolean https = url != null && url.toLowerCase().startsWith("https:");
        lockIcon.setText(https ? "🔒" : "⚠");
      }
      TextView btnReload = (TextView) scriptBrowser.getReloadButton();
      if (btnReload != null) {
        btnReload.setText(browserLoading ? "✕" : "↻");
      }
    } catch (Throwable ignored) {}
  }

  /**
   * 加载进度（WmWebChromeClient.onProgressChanged 转发进来；库的
   * onProgressChanged 已被 App 的 WmWebChromeClient 替换失效，所以
   * 进度必须从这里走）。驱动进度条显隐/数值并维护加载标志；
   * 加载状态翻转时刷一次导航栏（✕/↻ 字形）。
   */
  public void onBrowserProgress(int progress) {
    try {
      boolean loading = progress < 100;
      if (scriptBrowser != null) {
        ProgressBar bar = (ProgressBar) scriptBrowser.getProgressBar();
        if (bar != null) {
          bar.setProgress(progress);
          bar.setVisibility(loading ? View.VISIBLE : View.GONE);
        }
      }
      if (browserLoading != loading) {
        browserLoading = loading;
        refreshNavBar();
      }
    } catch (Throwable ignored) {}
  }

  /**
   * 页内查找栏接线（默认隐藏，⋮ 菜单“页内查找”打开）。查找栏视图
   * 在库布局 script_browser.xml 里（工具栏下方），从 ScriptBrowser
   * 拿。输入边打边查（findAllAsync 本身异步，直接查不防抖）；
   * 上一个/下一个 findNext 跳转；关闭清高亮收键盘。在 onCreate 里
   * setupLongPressMenu() 之后调。
   */
  private void setupFindBar() {
    try {
      if (scriptBrowser == null) return;
      final WebViewGm webView = scriptBrowser.getWebView();
      final EditText findField = scriptBrowser.getFindField();
      if (webView == null || findField == null) return;

      webView.setFindListener(new WebView.FindListener() {
        @Override
        public void onFindResultReceived(int activeMatchOrdinal,
                int numberOfMatches, boolean isDoneCounting) {
          try {
            TextView findCount = (TextView) scriptBrowser.getFindCount();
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
          runFind(s == null ? "" : s.toString());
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

      View btnPrev = scriptBrowser.getFindPrevButton();
      if (btnPrev != null) {
        btnPrev.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try { webView.findNext(false); } catch (Throwable ignored) {}
          }
        });
      }
      View btnNext = scriptBrowser.getFindNextButton();
      if (btnNext != null) {
        btnNext.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            try { webView.findNext(true); } catch (Throwable ignored) {}
          }
        });
      }
      View btnClose = scriptBrowser.getFindCloseButton();
      if (btnClose != null) {
        btnClose.setOnClickListener(new View.OnClickListener() {
          @Override
          public void onClick(View v) {
            hideFindBar();
          }
        });
      }
    } catch (Throwable ignored) {}
  }

  /** 按关键词在当前页查找并高亮；空关键词清高亮、计数归零。 */
  private void runFind(String keyword) {
    try {
      if (scriptBrowser == null) return;
      WebViewGm webView = scriptBrowser.getWebView();
      if (webView == null) return;
      if (keyword == null || keyword.length() == 0) {
        webView.clearMatches();
        TextView findCount = (TextView) scriptBrowser.getFindCount();
        if (findCount != null) findCount.setText("0/0");
      } else {
        webView.findAllAsync(keyword);
      }
    } catch (Throwable ignored) {}
  }

  /** 打开页内查找栏：显示、聚焦输入框（已有词全选）、弹键盘、重查。 */
  private void showFindBar() {
    try {
      if (scriptBrowser == null) return;
      final View findBar = scriptBrowser.getFindBar();
      final EditText findField = scriptBrowser.getFindField();
      if (findBar == null || findField == null) return;
      findBarOpen = true;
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
      if (keyword.length() > 0) runFind(keyword);
    } catch (Throwable ignored) {}
  }

  /** 关闭页内查找栏：清高亮、计数归零、收起、收键盘。 */
  private void hideFindBar() {
    try {
      findBarOpen = false;
      if (scriptBrowser == null) return;
      WebViewGm webView = scriptBrowser.getWebView();
      if (webView != null) webView.clearMatches();
      TextView findCount = (TextView) scriptBrowser.getFindCount();
      if (findCount != null) findCount.setText("0/0");
      View findBar = scriptBrowser.getFindBar();
      if (findBar != null) findBar.setVisibility(View.GONE);
      EditText findField = scriptBrowser.getFindField();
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
   * 事件，不占这个），直接设，不用合并。在 onCreate 里
   * setupNavBar() 之后调。
   */
  private void setupLongPressMenu() {
    try {
      if (scriptBrowser == null) return;
      final WebViewGm webView = scriptBrowser.getWebView();
      if (webView == null) return;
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

  /** 长按链接的菜单：打开/复制/分享。标题放链接本身（太长截断）。 */
  private void showLinkMenu(final String linkUrl) {
    final String[] items = new String[] {"打开链接", "复制链接", "分享链接"};
    new AlertDialog.Builder(this)
            .setTitle(shortenForTitle(linkUrl))
            .setItems(items, new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                if (which == 0) {
                  openInCurrentPage(linkUrl);
                } else if (which == 1) {
                  copyText(linkUrl);
                  Toast.makeText(BrowserActivity_Base.this,
                          "已复制链接", Toast.LENGTH_SHORT).show();
                } else if (which == 2) {
                  shareLink(linkUrl);
                }
              }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
  }

  /**
   * 长按图片的菜单：保存/复制图片链接/查看；图片还带链接时
   * （linkUrl 非空）再加打开链接/复制链接。
   */
  private void showImageMenu(final String imageUrl, final String linkUrl) {
    final boolean hasLink = linkUrl != null && linkUrl.length() > 0;
    final String[] items = hasLink
            ? new String[] {"保存图片", "复制图片链接", "查看图片", "打开链接", "复制链接"}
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
    String mediaUrl = Media3Sniffer.recent();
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
      urls = Media3Sniffer.list();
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

  private void initWebView(WebViewGm webView) {
    WmDownloadListener downloadListener = new WmDownloadListener(/* Activity */ this, /* WebView */ webView);
    webView.setDownloadListener(downloadListener);

    // media3 hand-off bridge (see Media3Bridge + res/raw/media3_inject.js)
    webView.addJavascriptInterface(new Media3Bridge(this, webView), Media3Bridge.JS_NAME);

    WmWebChromeClient webChromeClient = new WmWebChromeClient(/* Activity */ this, /* WebView */ webView);
    webView.setWebChromeClient(webChromeClient);

    WebViewSettingsMgr.initStaticResources(/* Context */ this, /* WebView */ webView);
    WebViewSettingsMgr.initWebView();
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
