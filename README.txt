media3-sniff-tvbox.patch (基线 reading-integration 6f35ec0, 1 个文件 SpiderSniffer.java)
嗅探对齐 TVBox：fix43，v34 -> v35

改了什么（对标 takagen99/Box PlayActivity.configWebViewSys）：
1. WebView 1x1 挂进窗口：parent.addView(webView, 1x1)，parent 就是播放页的
   videoBox（已在窗口里）。fix34 的 detached 是误读——takagen99/Box 源码里
   根本没有 ParseJob/CustomWebView，它的 WebView 就是 1x1 挂窗口的。
   脱离窗口的渲染器会被降级，4kvm 解析永远走不完。
2. 默认禁网络图片：settings.setBlockNetworkImage(true)。4kvm 一页 20 多张
   海报全下会把解析器饿死；TVBox 默认禁图。视频地址来自 JS/API，禁图不影响嗅探。
3. 指纹 v34 -> v35，日志里认 "native sniffer start v35"。

没改的：UA 仍是 fix42 去指纹版（TVBox 用默认 UA，这处先不动；若 v35 还不行再试）；
驱动/探针/超时 45 秒/广告拦截都不动。

测试（4KVM）：
- 播一部 4kvm 的片，看日志第一行是不是 "native sniffer start v35"。
- 看 6 秒探针：ready 是不是变成 "complete"、alpine 是不是不再是 undefined、
  link/em 是不是 true；再看有没有抓到 m3u8 直接播起来。
- 若 6 秒还是 loading，把 14 秒/30 秒探针和超时那行发回来。
