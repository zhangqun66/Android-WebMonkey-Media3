media3-sniff-v42.patch (基线 reading-integration 055f5b6, 1 个文件 SpiderSniffer.java, +52/-198)
嗅探 v42：跟 TVBox 一模一样（设置逐项照抄 + 脚本不再拦截）

背景：v35→v41 零敲碎打都没修好。v41 跟 TVBox 的挂法都一样了还是不行。
这次直接把 TVBox（takagen99/Box，258a5fe）PlayActivity.configWebViewSys
+ SysWebClient 原样搬过来。

v42 改了什么：
- 设置逐项照抄 TVBox：setFocusable(false)、setFocusableInTouchMode(false)、
  clearFocus()、setOverScrollMode(OVER_SCROLL_ALWAYS)、setNeedInitialFocus(false)、
  setAllowContentAccess(true)、setAllowFileAccess(true)、
  setAllowUniversalAccessFromFileURLs(true)、setAllowFileAccessFromFileURLs(true)、
  setDatabaseEnabled(true)、setDomStorageEnabled(true)、setJavaScriptEnabled(true)、
  setMediaPlaybackRequiresUserGesture(false)、setBlockNetworkImage(true)、
  setUseWideViewPort(true)、setJavaScriptCanOpenWindowsAutomatically(true)、
  setSupportMultipleWindows(false)、setLoadWithOverviewMode(true)、
  setBuiltInZoomControls(true)、setSupportZoom(false)、
  setMixedContentMode(MIXED_CONTENT_ALWAYS_ALLOW)、setCacheMode(LOAD_DEFAULT)、
  setDefaultTextEncodingName("utf-8")、setBackgroundColor(BLACK)。
  之前不一样的三处都改过来了：SupportZoom(false)、JS开窗(true)。
- UA 用 WebView 默认原样，不再洗 `; wv`（TVBox 就是原样；curl 已验证
  服务器对三种 UA 下脚本都是一秒多、200，UA 不是根因）。
- WebChromeClient 照抄 TVBox：onJsAlert/Confirm/Prompt 都返回 true（吞掉）。
- 脚本拦截全拿掉：hls 桩、OkHttp 取、isHlsLib/isPlayerScript 等 helper
  都删了。拦截器只剩 TVBox 的做法——广告返回空、其余返回 null 放行，
  logUrl/checkHit（嗅视频地址）不动。探针（hls/artp/body）不动。
- WebView 创建仍用 Activity context、addContentView 1x1 挂窗口根（v36/v41，
  已跟 TVBox 一致）。
- 指纹 v41 -> v42。

测试：播 4kvm，看 6 秒探针 hls/artp 是不是都出来了、body 是不是 true、
ready 是不是 complete、有没有抓到 m3u8。
如果还是卡在 58/59 行，说明差的根本不在 WebView 设置里，下一步走
WASM 直算地址那条路（不经过 WebView 解析页面）。
