media3-sniff-v53.patch (基线 reading-integration 85114f1 = TTS 修复版, 1 个文件 SpiderSniffer.java, +30/-4)
嗅探 v53：弹幕插件桩 + HTTP 错误日志

v52 测试结果（2026-12-07 17:57 日志）：
- v52 已装（"native sniffer start v52"），4 个同步脚本 stub 正常，
  defer 脚本照常走注入，WASM 修补生效：
  "wasm-cfg:js=https://www.4kvm.net/static/wasm/nbmovie_wasm.426511b7.js"
- 14 秒探针 alpine object、em true、ap true；kick 成功
  "kick:line=1 ep=1 link=true dataid=1551 called"；
- WASM 的 JS 被请求了（url 12），/video/play 真的发出去了（url 13，
  带完整签名 s=...&t=...&k=...）——嗅探第一次走到这一步。
- 但没抓到 m3u8。8 秒后退出前只多了一条：
  "console ERROR: Uncaught ReferenceError: artplayerPluginDanmaku
  is not defined"。

根因（查了 app.ultra.min.js 的引用）：
- artplayerPluginAds 有 typeof 保护（'undefined' != typeof ... ? ... : []），
  缺了也没事；
- artplayerPluginDanmaku 是直接调用的（danmakuEnabled ? [artplayerPluginDanmaku({...})] : []），
  没有保护。v46 把弹幕脚本 stub 成空（/* stub */），这个全局不存在，
  播剧集创建播放器时一调就抛错，播放器建不起来，/video/play 回来了
  也没人把 m3u8 挂上去。

改动（只改 SpiderSniffer.java）：
(1) stubJsFor 的 danmaku/ads 不再回空桩，改回插件工厂：
    window.artplayerPluginDanmaku = function(){ return {name:'danmaku'}; };
    window.artplayerPluginAds = function(){ return {name:'ads'}; };
    （嗅探的桩 Artplayer 根本不用插件对象，只求创建时不抛错。）
(2) WebViewClient 加 onReceivedHttpError：记 "native sniffer http error
    <状态码> <url>"——下次直接看到 /video/play 是 200 还是 401，
    不用再靠猜。只记错误（4xx/5xx），200 不记。
(3) 指纹 v52→v53。

测试：播 4kvm（凡人修仙传 第1集），等到 30 秒探针或超时。
看三点：
(1) 还有没有 artplayerPluginDanmaku 报错——应该没了；
(2) 有没有 "http error 401 .../video/play"——有就是令牌问题，
    没有就是 200；
(3) 有没有抓到 m3u8（"sniffer url ...m3u8" 或播放成功）。
