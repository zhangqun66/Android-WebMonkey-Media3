package com.github.warren_bank.webmonkey;

import at.pardus.android.webview.gm.run.WebViewClientGm;
import at.pardus.android.webview.gm.run.WebViewGm;
import at.pardus.android.webview.gm.store.ui.ScriptBrowser;

/**
 * 一个浏览器标签：整套 ScriptBrowser（工具栏+地址栏+查找栏+WebViewGm）
 * 加上接线时建的 Client 和每标签的 UI 状态（加载中/进度/查找栏开合）。
 *
 * 多标签方案：每标签一个完整的 ScriptBrowser 实例，切换就是把整套视图
 * 换进容器；父类字段 scriptBrowser 始终指向当前标签，既有代码读它即
 * 操作当前标签。GM 注入/secret/桥随 WebViewGm 实例天生隔离；嗅探列表、
 * 加载进度、文件选择回调、WebView 设置另行按标签隔离（见各处注释）。
 */
public class BrowserTab {

  public final long id;
  public final ScriptBrowser scriptBrowser;
  public final WebViewGm webView;

  // 接线时填：关标签时注销偏好监听（webViewClient.dispose）、
  // 文件选择回调路由到当前标签（chromeClient.onFileUri）。
  public WebViewClientGm webViewClient;
  public WmWebChromeClient chromeClient;

  // 加载状态：进度回调维护，切回标签时恢复进度条和 ✕/↻ 字形。
  public boolean loading;
  public int progress;

  // 页内查找栏是否开着（进小窗藏、出小窗按这个恢复；返回键先关它）。
  public boolean findBarOpen;

  // 无痕标签（P1-2）：不记历史、当前时关 Cookie 接受、关 DOM
  // 存储和缓存，会话恢复也不保存它。建标签时定死，不中途切换
  //（切了的话已加载页面的 Cookie/存储状态说不清）。
  public boolean incognito;

  // 当前页 favicon（WmWebChromeClient.onReceivedIcon 填，添加到
  // 主屏幕时做快捷方式图标；没有就用首字生成图标兜底）。
  public android.graphics.Bitmap favicon;
  // favicon 是哪个站的（主机名）：添加到主屏幕时核对跟当前页
  // 同站才用，免得新站没图标时用上一个站的图标。
  public String faviconHost;

  // browser-render-fix6: 渲染进程回收后待恢复原址。后台
  // 标签回收只记这里不重开，切过去时原位重建加载；
  // null 表示 WebView 正常可用。
  public String renderGoneUrl;

  public final long createdAt;
  public long lastActiveAt;

  public BrowserTab(long id, ScriptBrowser scriptBrowser) {
    this.id = id;
    this.scriptBrowser = scriptBrowser;
    this.webView = scriptBrowser.getWebView();
    this.createdAt = System.currentTimeMillis();
    this.lastActiveAt = this.createdAt;
  }
}
