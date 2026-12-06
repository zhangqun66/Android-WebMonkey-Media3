media3-sniff-v38.patch (基线 reading-integration 934a2cd, 1 个文件 SpiderSniffer.java, +56/-3)
嗅探 v38：hls.js 回桩，解析不再等它

v37 测试结论（用户 00:51 日志，cgzq7f3tf）：
- 钉死了：hls:"undefined"、artp:"undefined"，body:false。
  536KB 的 hls.min.last.js 请求发出去了，但 30 秒都没下完、没执行，
  解析器卡在 58 行等它，body 出不来。根因是这个大文件在嗅探 WebView 里
  下不完（curl 下它不到 1 秒，服务器没问题；拦截代码也干净，不拖下载）。

v38 改了什么：
- shouldInterceptRequest 拦截 hls.js 库（文件名 hls.min*/hls.js），直接回
  一个很小的桩，不等网络下它：
  window.Hls={isSupported:function(){return false;},Events:{},ErrorTypes:{},ErrorDetails:{}};
- 不能回空：页面 JS 是 if(Hls.isSupported()){...}else if(video.canPlayType
  ('application/vnd.apple.mpegurl')){video.src=url}，Hls 未定义会抛
  ReferenceError，走不到 fallback。回桩则 isSupported() 为 false，页面走
  原生 HLS（安卓 WebView 原生支持 m3u8），m3u8 照样被请求、照样嗅得到。
- 桩只认 hls.js 库文件名，artplayer/artplayer-ads/app.ultra 这些都不动。
- 指纹 v37 -> v38，拦截成功记 "native sniffer hls stub <url>"。

已在 Node 里验证：isHlsLib 只拦 hls.js、不误伤别的脚本；桩执行后
Hls.isSupported() 为 false，页面逻辑走到 video.src = m3u8。

测试：播 4kvm，看日志有没有 "native sniffer hls stub"、6 秒探针 body 是不是
true、ready 是不是 complete、alpine 是不是出来了、有没有抓到 m3u8。
