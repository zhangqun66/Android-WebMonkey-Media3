media3-sniff-v54.patch (基线 reading-integration 6573333 = 嗅探 v53, 1 个文件 SpiderSniffer.java, +40/-9)
嗅探 v54：Artplayer 桩改成真能加载的最小播放器

v53 测试结果（2026-12-07 18:09 日志）：
- v53 已装，弹幕 ReferenceError 没了；新加的 http error 日志生效，
  抓到一个 401——但那是 /api/ratings/my-rating（要登录的评分接口），
  跟播放无关。/video/play 没有 401，说明它回了 200。
- 14 秒探针 alpine object、em true、ap true；kick 成功；
  WASM JS 和 /video/play 都发出去了。
- 但新报错：Uncaught TypeError: Cannot read properties of undefined
  (reading 'add')，随后 45 秒超时，m3u8 还是没出来。

根因（查了 app.ultra.min.js）：
(1) buildQualitySettings / buildNextEpisodeControl 调
    this.player.controls.add(...)，保护条件是
    controls && controls['next-episode']——桩 Artplayer 没有 controls，
    保护直接穿过去，一调 .add 就崩。layers 同理。
(2) 更深一层：就算 controls 补上，桩也不加载 url。initPlayer 是
    new Artplayer({container:'.video-player', url:<m3u8>, customType:
    {m3u8(t,e,i){ Hls.isSupported() ? Hls加载 : t.src=e }}, ...})，
    我们的 Hls 桩 isSupported()=false，走原生 t.src=e——但前提是
    t 得是个真的 <video> 元素。桩没有 video 元素，地址永远不会被请求。

改动（只改 SpiderSniffer.java 的 Artplayer 桩）：
- 构造器建一个真的 <video> 插进 .video-player（找不到就挂 body），
  拿到 options.url 就设 video.src 并 load()——m3u8 马上被请求；
  switchUrl(url) 同理，返回已 resolve 的 Promise。
- 补上 app.ultra 摸到的属性：controls/layers（add/remove 空操作）、
  loading{show}、notice{show}、on/once 空操作、currentTime/paused、
  video（真元素）、destroy（停掉 video）。
- 不走 customType.m3u8（它要 canPlayType('application/vnd.apple.mpegurl')
  为真才设 src，这台 WebView 未必认）——直接设 src 最稳。
  play 不调真播放，只要 src 被请求出来就行。
- danmaku/ads 插件工厂（v53）和 http error 日志（v53）原样保留。
- 指纹 v53→v54。
- 桩 JS 已在 Node 里用最小 DOM 跑过：video 真建出来、构造器和
  switchUrl 都会设 src 并 load()、controls/layers 都在。

测试：播 4kvm（凡人修仙传 第1集），等到 30 秒探针或超时。
看三点：
(1) 探针里 videos 是不是变成 1（桩建了真 video 元素）；
(2) 还有没有 'add' 报错、还有没有别的 console ERROR；
(3) 有没有抓到 m3u8（"sniffer url ...m3u8" 或播放成功）。
