/*
 *    Copyright 2012 Werner Bayer
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package at.pardus.android.webview.gm.store.ui;

import at.pardus.android.webview.gm.model.Script;
import at.pardus.android.webview.gm.run.WebViewClientGm;
import at.pardus.android.webview.gm.run.WebViewGm;
import at.pardus.android.webview.gm.store.ScriptStore;
import at.pardus.android.webview.gm.util.DownloadHelper;
import at.pardus.android.webview.gm.util.UrlUtils;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.DownloadListener;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Combines an address field and a WebView intercepting .user.js file downloads
 * to add them to a provided script store.
 */
public class ScriptBrowser {

  private static final String TAG = ScriptBrowser.class.getName();

  protected ScriptManagerActivity activity;

  protected ScriptStore scriptStore;

  private String startUrl;
  private String currentLoadingUrl;
  private String pendingLoadingUrl;
  private String pendingLoadingUrlWithHash;
  private String currentUrl;

  private Handler handler;
  private Runnable loadUrlRunnable;

  protected View browser;
  protected WebViewGm webView;
  protected EditText addressField;

  /**
   * Installs a new script.
   *
   * Not to be run on the UI thread.
   *
   * @param url
   *            the location of the script to install
   */
  protected void installScript(String url) {
    makeToastOnUiThread(activity, activity.getString(R.string.starting_download_of) + " " + url, Toast.LENGTH_SHORT);
    String scriptStr = DownloadHelper.downloadScript(url);
    if (TextUtils.isEmpty(scriptStr)) {
      makeToastOnUiThread(activity, activity.getString(R.string.error_downloading_from) + " " + url, Toast.LENGTH_LONG);
      return;
    }
    Script script = Script.parse(scriptStr, url);
    if (script == null) {
      Log.d(TAG, "Error parsing script:\n" + scriptStr);
      makeToastOnUiThread(activity, activity.getString(R.string.error_parsing_at) + " " + url, Toast.LENGTH_LONG);
      return;
    }

    scriptStore.add(script);
    makeToastOnUiThread(activity, activity.getString(R.string.added_new_script) + " " + script, Toast.LENGTH_LONG);
  }

  protected boolean checkDownload(final String url) {
    if ((url != null) && url.endsWith(".user.js")) {
      // TODO ask before installing new script
      new Thread() {
        public void run() {
          installScript(url);
        }
      }.start();
      return true;
    }
    return false;
  }

  /**
   * Inflates the WebViewGm from XML and sets up its WebViewClient,
   * WebChromeClient and DownloadListener. Also inflates and sets up the
   * address field EditText component.
   */
  @SuppressLint("InflateParams")
  private void init() {
    currentLoadingUrl = null;
    pendingLoadingUrl = null;
    pendingLoadingUrlWithHash = null;
    currentUrl = null;
    handler = new Handler();
    loadUrlRunnable = new Runnable() {
      public void run() {
        if ((pendingLoadingUrl != null) && !pendingLoadingUrl.equals(currentLoadingUrl) && !pendingLoadingUrl.equals(currentUrl)) {
          loadUrlOnUiThread(webView, pendingLoadingUrlWithHash);
        }
        pendingLoadingUrl = null;
        pendingLoadingUrlWithHash = null;
      }
    };
    browser = activity.getLayoutInflater().inflate(R.layout.script_browser, null);
    webView = (WebViewGm) browser.findViewById(R.id.webView);
    webView.setScriptStore(scriptStore);
    addressField = (EditText) browser.findViewById(R.id.addressField);
    addressField
        .setOnEditorActionListener(new EditText.OnEditorActionListener() {
          @Override
          public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
            if ((actionId == EditorInfo.IME_ACTION_GO) || (actionId == EditorInfo.IME_NULL)) {
              String url = v.getText().toString();
              loadUrl(url, /* reloadCurrentUrl= */ true);
              webView.requestFocus();
              ((InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE))
                  .hideSoftInputFromWindow(v.getWindowToken(), 0);
              return true;
            }
            return false;
          }
        });
    // 工具栏刷新按钮：点一下重载当前页。
    View btnReload = browser.findViewById(R.id.btnReload);
    if (btnReload != null) {
      btnReload.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          webView.reload();
        }
      });
    }
    // 工具栏菜单按钮（⋮）：这里不再接 openOptionsMenu()——藏了标题栏
    // 之后它第二次点经常弹不出来（疑似被 WebView 盖住）。
    // App 侧 BrowserActivity_Base.setupMenuButton() 给它接 PopupMenu，
    // 直接挂在按钮上，每次点都新建一个，稳。
    webView.setWebViewClient(
      new ScriptBrowserWebViewClientGm(
        scriptStore,
        webView.getWebViewClient().getJsBridgeName(),
        webView.getWebViewClient().getSecret(),
        this
      )
    );
    webView.setDownloadListener(new ScriptBrowserDownloadListener(this));
    webView.setWebChromeClient(new ScriptBrowserWebChromeClient(this));
    loadUrl(startUrl);
  }

  public void changeAddressField(String url) {
    if (TextUtils.isEmpty(url)) return;

    String urlWithHash = url;

    url = UrlUtils.removeHash(url);
    if (url.equals(currentUrl)) return;

    addressField.setText(urlWithHash);
  }

  /**
   * Load the given URL.
   *
   * @param url
   *            the address to load
   */
  public void loadUrl(String url) {
    loadUrl(url, /* reloadCurrentUrl= */ false);
  }

  protected void loadUrl(String url, boolean reloadCurrentUrl) {
    if (TextUtils.isEmpty(url)) return;

    String urlWithHash = url;

    url = UrlUtils.removeHash(url);

    if (url.equals(currentUrl) && reloadCurrentUrl) {
      webView.reload();
    }

    if (url.equals(currentUrl) || url.equals(currentLoadingUrl) || url.equals(pendingLoadingUrl)) return;

    if ((currentUrl == null) && (currentLoadingUrl == null)) {
      changeAddressField(urlWithHash);
    }

    pendingLoadingUrl = url;
    pendingLoadingUrlWithHash = urlWithHash;
    setLoadUrlTimer();
  }

  private void setLoadUrlTimer() {
    long delayMillis = (currentUrl == null)
      ?  250l
      : 2500l;

    setLoadUrlTimer(delayMillis);
  }

  private void setLoadUrlTimer(long delayMillis) {
    unsetLoadUrlTimer();

    handler.postDelayed(
      loadUrlRunnable,
      delayMillis
    );
  }

  private void unsetLoadUrlTimer() {
    handler.removeCallbacks(loadUrlRunnable);
  }

  protected void setCurrentLoadingUrl(String url) {
    currentLoadingUrl = UrlUtils.removeHash(url);

    changeAddressField(url);

    if (UrlUtils.areEqual(currentLoadingUrl, pendingLoadingUrl)) {
      pendingLoadingUrl = null;
      pendingLoadingUrlWithHash = null;
    }
  }

  protected void setCurrentUrl(String url) {
    currentUrl = UrlUtils.removeHash(url);

    changeAddressField(url);

    if (UrlUtils.areEqual(currentUrl, currentLoadingUrl)) {
      currentLoadingUrl = null;
    }
  }

  public String getCurrentUrl() {
    if (currentLoadingUrl != null) {
      try {
        WebViewClientGm webViewClient = (WebViewClientGm) webView.getWebViewClient();
        if (webViewClient.getEmulateOnPageFinished()) {
          return currentLoadingUrl;
        }
      }
      catch(Exception e) {}
    }
    return currentUrl;
  }

  /**
   * 直接载入一段本地 HTML（阅读模式用，P2-2）：baseUrl 是原文
   * 地址，地址栏显示它、相对链接按它解析、历史/会话也记它。
   * 必须先取消 loadUrl 的防抖定时器并清掉 pending，否则新建
   * 标签时排队的 startUrl 会在 250ms 后把阅读内容盖掉。
   */
  public void loadDataWithBaseURL(String baseUrl, String html) {
    unsetLoadUrlTimer();
    pendingLoadingUrl = null;
    pendingLoadingUrlWithHash = null;
    changeAddressField(baseUrl);
    currentLoadingUrl = UrlUtils.removeHash(baseUrl);
    currentUrl = UrlUtils.removeHash(baseUrl);
    webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", baseUrl);
  }

  /**
   * Constructor.
   *
   * @param activity
   *            the application's activity
   * @param scriptStore
   *            the database to use
   */
  public ScriptBrowser(ScriptManagerActivity activity, ScriptStore scriptStore, String startUrl) {
    this.activity = activity;
    this.scriptStore = scriptStore;
    this.startUrl = startUrl;
    init();
  }

  /**
   * Goes back to the previous browser page.
   *
   * @return false if the browser history is empty
   */
  public boolean back() {
    if (webView.canGoBack()) {
      webView.goBack();
      return true;
    }
    return false;
  }

  /**
   * Stops any browser activity.
   */
  public void pause() {
    webView.stopLoading();
    webView.pauseTimers();
  }

  /**
   * Resumes browser timers.
   */
  public void resume() {
    webView.resumeTimers();
  }

  /**
   * @return the browser view group
   */
  public View getBrowser() {
    return browser;
  }

  /**
   * @return the webView
   */
  public WebViewGm getWebView() {
    return webView;
  }

  /**
   * 浏览器工具栏（地址栏那一行）等视图，供 App 侧着色 / 进小窗时隐藏。
   * 只能从库里拿：AGP 9 默认非传递 R，App 侧的 R 里没有库布局的 id，
   * 直接写 R.id.browserToolbar 会编不过（cannot find symbol）。
   */
  public View getToolbar() {
    return browser == null ? null : browser.findViewById(R.id.browserToolbar);
  }

  public View getAddressPill() {
    return browser == null ? null : browser.findViewById(R.id.addressPill);
  }

  public EditText getAddressField() {
    return addressField;
  }

  public View getToolbarDivider() {
    return browser == null ? null : browser.findViewById(R.id.toolbarDivider);
  }

  public View getReloadButton() {
    return browser == null ? null : browser.findViewById(R.id.btnReload);
  }

  public View getMenuButton() {
    return browser == null ? null : browser.findViewById(R.id.btnMenu);
  }

  // 标签计数按钮（多标签）：跟上面同款，App 侧
  // BrowserActivity_Base.setupTabsButton() 接点击（开标签列表）、
  // updateTabCountButtons() 刷数字。
  public View getTabsButton() {
    return browser == null ? null : browser.findViewById(R.id.btnTabs);
  }

  /**
   * 关标签时调：清掉 loadUrl 防抖定时器的待执行回调，免得关标签后
   * 定时器对已销毁的 WebView 调 loadUrl；并停掉当前加载。
   * WebView 本身的 destroy 由 App 侧在摘完 JS 接口后调。
   */
  public void dispose() {
    unsetLoadUrlTimer();
    pendingLoadingUrl = null;
    pendingLoadingUrlWithHash = null;
    if (webView != null) {
      webView.stopLoading();
    }
  }

  // 导航栏补齐（后退/前进/主页/锁图标/进度条）：跟上面同款，
  // App 侧 BrowserActivity_Base.setupNavBar() 接点击、refreshNavBar()
  // 刷状态、onBrowserProgress() 驱动进度条。
  public View getBackButton() {
    return browser == null ? null : browser.findViewById(R.id.btnBack);
  }

  public View getForwardButton() {
    return browser == null ? null : browser.findViewById(R.id.btnForward);
  }

  public View getHomeButton() {
    return browser == null ? null : browser.findViewById(R.id.btnHome);
  }

  public View getLockIcon() {
    return browser == null ? null : browser.findViewById(R.id.lockIcon);
  }

  public View getProgressBar() {
    return browser == null ? null : browser.findViewById(R.id.browserProgress);
  }

  // 工具栏图标切换（第十三批界面美化）：刷新/停止、锁/警告是向量
  // 图标，drawable 只在库的 R 里（App 侧非传递 R 拿不到），所以
  // 切换方法放库里，App 侧 refreshNavBar() 调。着色仍归 App 侧
  // applyBrowserToolbarTheme() 按主题 setColorFilter，换图不丢色。
  public void setReloadIcon(boolean loading) {
    if (browser == null) return;
    View v = browser.findViewById(R.id.btnReload);
    if (v instanceof ImageView) {
      ((ImageView) v).setImageResource(loading ? R.drawable.ic_stop : R.drawable.ic_refresh);
    }
  }

  public void setLockIcon(boolean https) {
    if (browser == null) return;
    View v = browser.findViewById(R.id.lockIcon);
    if (v instanceof ImageView) {
      ((ImageView) v).setImageResource(https ? R.drawable.ic_lock : R.drawable.ic_warning);
    }
  }

  // 页内查找栏（输入框/计数/上一个/下一个/关闭）：跟上面同款，
  // App 侧 BrowserActivity_Base.setupFindBar() 接线、showFindBar()
  // 打开、hideFindBar() 关闭，进小窗时随工具栏一起隐藏。
  public View getFindBar() {
    return browser == null ? null : browser.findViewById(R.id.findBar);
  }

  public EditText getFindField() {
    return browser == null ? null : (EditText) browser.findViewById(R.id.findField);
  }

  public View getFindCount() {
    return browser == null ? null : browser.findViewById(R.id.findCount);
  }

  public View getFindPrevButton() {
    return browser == null ? null : browser.findViewById(R.id.btnFindPrev);
  }

  public View getFindNextButton() {
    return browser == null ? null : browser.findViewById(R.id.btnFindNext);
  }

  public View getFindCloseButton() {
    return browser == null ? null : browser.findViewById(R.id.btnFindClose);
  }

  // 下拉刷新指示行 + 地址栏联想列表容器：跟上面同款，App 侧
  // BrowserActivity_Base.setupPullRefresh() / setupAddressBar()
  // 接线，着色跟工具栏主题走。
  public View getPullIndicator() {
    return browser == null ? null : browser.findViewById(R.id.pullIndicator);
  }

  public View getSuggestList() {
    return browser == null ? null : browser.findViewById(R.id.suggestList);
  }

  private void runOnUiThread(Runnable action) {
    if ((activity == null) || activity.isDestroyed() || activity.isFinishing()) return;

    activity.runOnUiThread(action);
  }

  private void makeToastOnUiThread(final Context context, final String message, final int length) {
    runOnUiThread(
      new Runnable() {
        public void run() {
          Toast.makeText(context, message, length).show();
        }
      }
    );
  }

  private void loadUrlOnUiThread(final WebView webView, final String url) {
    runOnUiThread(
      new Runnable() {
        public void run() {
          webView.stopLoading();
          webView.loadUrl(url);
        }
      }
    );
  }

  /**
   * Detect whether a data URI is loaded in WebView.
   *
   * This occurs when:
   * - GM_loadFrame() is called by userscript
   *     reference: https://github.com/warren-bank/Android-WebMonkey/blob/v01.00.23/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/WmJsApi.java#L334
   * - loadFrame() handles call, by deferring to either..
   *     reference: https://github.com/warren-bank/Android-WebMonkey/blob/v01.00.23/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/WmJsApi.java#L191
   * - loadFrame_srcdoc()
   *     reference: https://github.com/warren-bank/Android-WebMonkey/blob/v01.00.23/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/WmJsApi.java#L211
   *       - title: https://github.com/warren-bank/Android-WebMonkey/blob/v01.00.23/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/WmJsApi.java#L236
   *       - mime:  https://github.com/warren-bank/Android-WebMonkey/blob/v01.00.23/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/WmJsApi.java#L253
   * - loadFrame_src()
   *     reference: https://github.com/warren-bank/Android-WebMonkey/blob/v01.00.23/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/WmJsApi.java#L267
   *       - title: https://github.com/warren-bank/Android-WebMonkey/blob/v01.00.23/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/WmJsApi.java#L273
   *       - mime:  https://github.com/warren-bank/Android-WebMonkey/blob/v01.00.23/android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/WmJsApi.java#L282
   *
   * Summary:
   * - HTML content does not include a <title> tag
   * - MIME is: "text/html; charset=utf-8"
   * - data URI will begin with: "data:text/html; charset=utf-8,<HTML content>"
   * - WebView will report a truncated portion of the data URI for its title
   */
  protected static boolean didWebViewLoadData(WebView view) {
    String title = view.getTitle();
    return ((title != null) && title.startsWith("data:text/html"));
  }

  /**
   * WebViewClientGm component for the ScriptBrowser intercepting .user.js
   * downloads.
   */
  public static class ScriptBrowserWebViewClientGm extends WebViewClientGm {

    private ScriptBrowser scriptBrowser;

    /**
     * Constructor.
     *
     * @param scriptStore
     *            the script database to query for scripts to run when a
     *            page starts/finishes loading
     * @param jsBridgeName
     *            the variable name to access the webview GM functions from
     *            javascript code
     * @param secret
     *            a random string that is added to calls of the GM API
     * @param scriptBrowser
     *            reference to its enclosing ScriptBrowser
     */
    public ScriptBrowserWebViewClientGm(ScriptStore scriptStore, String jsBridgeName, String secret, ScriptBrowser scriptBrowser) {
      super(scriptStore, jsBridgeName, secret);
      this.scriptBrowser = scriptBrowser;
    }

    public ScriptBrowser getScriptBrowser() {
      return scriptBrowser;
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, final String url) {
      if ((view == null) || ScriptBrowser.didWebViewLoadData(view)) return false;

      return TextUtils.isEmpty(url)
        ? false
        : scriptBrowser.checkDownload(url);
    }

    @Override
    public void onPageStarted(WebView view, String url, Bitmap favicon) {
      scriptBrowser.setCurrentLoadingUrl(url);

      handlePageNavigation(view, url, false);
      super.onPageStarted(view, url, favicon);
    }

    @Override
    public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
      handlePageNavigation(view, null, false);
      super.doUpdateVisitedHistory(view, url, isReload);
    }

    @Override
    public void onPageFinished(WebView view, String url) {
      boolean setCurrentUrl = (view != null) && UrlUtils.areEqual(url, view.getUrl());

      handlePageNavigation(view, null, setCurrentUrl);
      super.onPageFinished(view, url);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
      if ((scriptBrowser.activity == null) || scriptBrowser.activity.isDestroyed() || scriptBrowser.activity.isFinishing()) return;

      String text = scriptBrowser.activity.getString(R.string.error_while_loading)
        + " "  + failingUrl
        + ": " + errorCode
        + " "  + description;

      Toast.makeText(
        scriptBrowser.activity,
        text,
        Toast.LENGTH_LONG
      ).show();
    }

    private void handlePageNavigation(WebView view, String url, boolean setCurrentUrl) {
      if ((view == null) || ScriptBrowser.didWebViewLoadData(view)) return;

      if (TextUtils.isEmpty(url)) {
        url = view.getUrl();
      }

      if (TextUtils.isEmpty(url)) return;

      scriptBrowser.loadUrl(url);

      if (setCurrentUrl) {
        scriptBrowser.setCurrentUrl(url);
      }
    }

  }

  /**
   * DownloadListener for .user.js downloads.
   */
  public static class ScriptBrowserDownloadListener implements DownloadListener {

    private ScriptBrowser scriptBrowser;

    /**
     * Constructor.
     *
     * @param scriptBrowser
     *            reference to its enclosing ScriptBrowser
     */
    public ScriptBrowserDownloadListener(ScriptBrowser scriptBrowser) {
      this.scriptBrowser = scriptBrowser;
    }

    @Override
    public void onDownloadStart(final String url, String userAgent, String contentDisposition, String mimetype, long contentLength) {
      scriptBrowser.checkDownload(url);
    }

  }

  /**
   * WebChromeClient setting the app's title and progress.
   */
  public static class ScriptBrowserWebChromeClient extends WebChromeClient {

    private ScriptBrowser scriptBrowser;

    /**
     * Constructor.
     *
     * @param scriptBrowser
     *            reference to its enclosing ScriptBrowser
     */
    public ScriptBrowserWebChromeClient(ScriptBrowser scriptBrowser) {
      this.scriptBrowser = scriptBrowser;
    }

    // browser-tg-chan-fix17: this client may stay active, so TG
    // iso console markers need bridging here too (reflection
    // avoids a lib->app dependency on SpiderLog).
    @Override
    public boolean onConsoleMessage(android.webkit.ConsoleMessage msg) {
      try {
        String m = msg == null ? null : msg.message();
        if (m != null && (m.contains("browser-tg-") || m.contains("sniff-")
            || m.contains("media3") || m.contains("iso scan"))) {
          Class<?> c = Class.forName(
            "com.github.warren_bank.webmonkey.spider.SpiderLog");
          c.getMethod("logSync", String.class).invoke(null, m);
        }
      } catch (Throwable ignored) {}
      return true;
    }

    @Override
    public void onProgressChanged(WebView view, int progress) {
      if ((scriptBrowser.activity == null) || scriptBrowser.activity.isDestroyed() || scriptBrowser.activity.isFinishing()) return;

      scriptBrowser.activity.setProgress(progress * 100);
    }

    @Override
    public void onReceivedTitle(WebView view, String title) {
      if ((view == null) || ScriptBrowser.didWebViewLoadData(view)) return;

      if ((scriptBrowser.activity == null) || scriptBrowser.activity.isDestroyed() || scriptBrowser.activity.isFinishing()) return;

      scriptBrowser.activity.setTitle(title);
    }

  }

}
