media3-sniff-v48.patch (基线 reading-integration 8a1ac0b = v47, 1 个文件 SpiderSniffer.java, +119/-29)
嗅探 v48：defer 脚本手动注入

v47 钉死了：3 个 defer 脚本 OkHttp 都取到了（fetch ok 全有），
字节也还给 WebView 了，但 6/14/30 秒探针 Alpine 还是 undefined。
下载不是问题，问题是 defer 脚本在被盖住的 WebView 里根本不执行
——解析能跑、同步脚本能跑（桩），defer 在解析完之后才跑，那会儿
页面被当成不可见，JS 被节流。v43 那次也一样，defer 就没起来过。

v48 改了什么：
- 拦截器里 defer 脚本改回空响应（不让 WebView 等它下载）。
- 探针回调里：解析完了（ready interactive/complete）但 Alpine
  还是 undefined，就触发 injectDeferScripts()，只做一次。
- injectDeferScripts()：后台线程 OkHttp 取 3 个脚本正文
  （app.ultra.min.js、alpine.js、resume-play.js），UI 线程按
  HTML 里 defer 的顺序用 evaluateJavascript 打进去
  （回调链保证顺序：app.ultra -> alpine -> resume-play），
  每注完一步都查一次 typeof window.Alpine 记进日志。
- v46 的 4 个同步脚本桩不动；v47 的 fetchJsResponse 删了（没人调）。
- 指纹 v47 -> v48。

测试：播 4kvm。日志里应该有 "native sniffer inject defer start"、
"native sniffer inject fetched app=... alpine=... resume=..."、
"native sniffer inject done app.ultra/alpine/resume-play"、
"native sniffer inject alpine=... after ..."。
重点看 14 秒探针：alpine 是不是出来了、em/ap 是不是 true、
videos 是不是 >0、有没有抓到 m3u8。
