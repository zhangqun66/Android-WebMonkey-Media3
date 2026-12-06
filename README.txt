media3-sniff-v47.patch (基线 reading-integration 61c10ba = v46, 1 个文件 SpiderSniffer.java, +90/-3)
嗅探 v47：defer 脚本 OkHttp 帮下

v46 证明解析通了（body true、ready interactive、hls/artp 都有了），
但 6/14/30 秒探针 alpine 还是 undefined——defer 脚本（app.ultra.min.js、
alpine.js、resume-play.js）跟同步脚本一个毛病，在 WebView 里下不下来。
浏览器实测：页面本身能打开、播放器能出来，站没问题，是嗅探 WebView
下不到这几个脚本。

v47 改了什么：
- shouldInterceptRequest（两个签名）里，3 个 defer 脚本改走 OkHttp
  同步取（10 秒超时，单例 client，带 UA/Referer 默认头），把字节
  直接还给 WebView（完整 200 响应，Content-Type + Content-Length），
  取不到/超时/非 200 返回 null，让 WebView 照常走。
- 这 3 个不能回桩：app.ultra.min.js 里就是 episodeManager 和
  loadPlayUrl，桩了就没人调 /video/play。v46 的 4 个同步脚本桩不动。
- 只认文件名（Node 验证过）：comments、lazy-load、wasm 都不动。
- 拦截成功记 "native sniffer fetch ok <url>"，失败记 "native sniffer
  fetch fail <url>"；指纹 v46 -> v47。

测试：播 4kvm，看 6 秒探针。重点看 alpine 是不是出来了、em/ap
是不是 true、videos 是不是 >0、有没有抓到 m3u8。
日志里应该有 "native sniffer fetch ok ..."（app.ultra、alpine、
resume-play 各一行）+ 之前 4 行 "native sniffer stub ..."。
