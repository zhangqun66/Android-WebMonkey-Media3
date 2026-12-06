media3-sniff-v39.patch (基线 reading-integration 776ef8f, 1 个文件 SpiderSniffer.java, +117/-3)
嗅探 v39：播放器脚本改走 OkHttp 取，绕开 WebView 里卡住的下载

v38 测试结论（用户 01:02 日志，cgzq7f3tf）：
- 桩起作用了：hls:"object"，解析过了 58 行。
- 但 artplayer.js（159KB）接着卡在 59 行：artp 还是 undefined，body 还是 false，
  30 秒下不完。说明不只 hls.js 一个在卡，WebView 的网络在拖这些脚本。
- 已确认探针没查错：artplayer.js 确实定义 window.Artplayer，页面也确实
  new Artplayer(...)，artp undefined 就是没执行。
- CSS 不是瓶颈：hls 桩能执行，说明同步脚本要等的样式表已经下完了。

v39 改了什么：
- 拦截器里，播放器脚本（artplayer.js / artplayer-plugin-danmaku /
  artplayer-ads，只认文件名）改走 OkHttp 同步取，10 秒超时，把字节直接
  还给 WebView（text/javascript），绕开 WebView 里卡住的下载。
  取不到/超时/非 200 就返回 null，让 WebView 照常走，不比原来更差。
  带上请求的 UA/Referer。hls.js 保持回桩（fix46）。
- 拦截成功记 "native sniffer fetch ok <url> len=N"，失败记 "native sniffer fetch fail <url>"。
- 指纹 v38 -> v39。
- OkHttp 在工程里是现成的（WmServerManager、WmProxy 等 5 个文件都在用），
  不用加依赖。

测试：播 4kvm，看日志有没有 "native sniffer fetch ok"（artplayer 那几行）、
6 秒探针 body 是不是 true、artp 是不是不再是 undefined、ready 是不是 complete、
有没有抓到 m3u8。
