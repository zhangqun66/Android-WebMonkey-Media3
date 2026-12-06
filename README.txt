media3-sniff-v41.patch (基线 reading-integration e66ef50, 1 个文件 SpiderSniffer.java, +20/-9)
嗅探 v41：WebView 直接挂窗口根（addContentView），排除渲染器节流

v40 测试结论（用户 01:26 日志，cgzq7f3tf）：
- fetch ok 都回来了（artplayer len=159238、danmaku、ads），响应也改成
  完整 200 了，但 artp 还是 undefined，body 还是 false。
  字节到了 WebView，脚本就是不执行。
- 小桩能执行（hls:"object"），大脚本不执行——这像是渲染器限速：
  WebView 被当成不可见，JS 解析被节流。
- 之前是挂在 videoBox 里（fix43）。videoBox 要是还没排版出来
  （0 尺寸），里头的 WebView 会被渲染器当成不可见。

v41 改了什么：
- WebView 改成 activity.addContentView(webView, 1x1)，直接挂窗口根，
  跟 TVBox PlayActivity.configWebViewSys 一模一样，不再经过 videoBox。
  addContentView 失败才 fallback 回 parent.addView。
  验证弹窗和 cleanupWebView 都是用 webView.getParent() 通取的，不用另改。
- 指纹 v40 -> v41。

测试：播 4kvm，看 6 秒探针 artp 是不是出来了、body 是不是 true、
ready 是不是 complete、有没有抓到 m3u8。
如果 artp 还是 undefined，说明不是挂法问题，下一步直接拿浏览器的
WebView（可见的）对比，或者走 WASM 直算地址那条路。
