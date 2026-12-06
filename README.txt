media3-sniff-v50.patch (基线 reading-integration ddbdb64 = v49, 1 个文件 SpiderSniffer.java, +60/-3)
嗅探 v50：注入完手动踢一脚自动加载

v49 证明注入成功了：Alpine 是 object，em/ap 都是 true，页面 JS
也在跑（viewer、评分、评论接口都发了）。但 videos 还是 0，
/video/play 一次没发。app.ultra 里 init() 是靠 $nextTick 再调
autoLoadCurrentEpisode，手动注入的时机可能错过了那个 $nextTick，
自动加载没跑起来。

v50 改了什么：
- 加 KICK_JS + kickEpisodeLoad()：直接调一次
  window.episodeManagerInstance.autoLoadCurrentEpisode()，顺便把
  currentLine/currentEpisode 和链接找没找到记进日志
  （好定位是选择器问题还是 loadPlayUrl 内部问题）。
  Node 验证过这段 JS 能跑：返回 "kick:line=1 ep=1 link=true
  dataid=... called"，autoLoad 确实被调到了。
- 探针回调里触发：注入完了（deferInjected）、em 是 true、
  videos 还是 0，就踢一脚，只踢一次（loadKicked）。
- 指纹 v49 -> v50。注入本身（桩、空响应、injectDeferScripts）不动。

测试：播 4kvm。日志里应该有 "native sniffer kick:line=... ep=...
link=... dataid=... called"，然后看有没有发 /video/play、
有没有抓到 m3u8。
如果踢完还是没有 /video/play，说明问题在 loadPlayUrl 内部
（WASM 动态 import 或令牌），下次再看 kick 日志里的 line/ep/link
定位。
