media3-sniff-v46.patch (基线 reading-integration 3f59fdb = v45, 1 个文件 SpiderSniffer.java, +72/-4)
嗅探 v46：4 个同步播放器脚本全回桩

v45 探针钉死了：alpTag/appTag 都是 true（脚本标签在 DOM 里），但
hls/artp/alpine 全是 undefined，body false、ready loading——
解析器还是卡在 58 行 hls.js，根本没下完。v43 那次是运气好，
不是挂法修好的。同步脚本在 WebView 里下不完，而且是不确定的。

v46 改了什么：
- shouldInterceptRequest（两个签名）里，4 个同步播放器脚本直接回桩，
  不让解析器等网络下它们：
  hls.js -> window.Hls={isSupported:()=>false,...}（v38 的桩，页面走原生 HLS）；
  artplayer.js -> 最小 Artplayer 构造器（new 能跑，方法空操作）；
  danmaku / artplayer-ads -> 空桩。
  只认文件名（Node 验证过）：app.ultra、alpine、comments、lazy-load、
  resume-play、wasm 都不动。
- 挂法不动（v45/v43 的满屏插底层）。
- 嗅探只要 m3u8 地址：桩让解析立刻走完，defer 脚本（Alpine、
  app.ultra.min.js）跑起来发 /video/play，m3u8 照样被请求、照样嗅得到。
  页面自己的播放器跑不跑无所谓，播是用 mpv。
- 指纹 v45 -> v46。

测试：播 4kvm，看 6 秒探针。重点看 body 是不是 true、ready 是不是
interactive、alpine/em/ap 是不是出来了、videos 是不是 >0、有没有抓到 m3u8。
日志里应该有 4 行 "native sniffer stub ..."。
