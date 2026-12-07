media3-sniff-v55.patch (基线 reading-integration 575c24a = 嗅探 v54, 1 个文件 SpiderSniffer.java, +10/-5)
嗅探 v55：Artplayer 桩加 fetch 兜底 + 探针加 vsrc/aurl

v54 测试结果（2026-12-07 18:21 日志）：
- v54 已装，'add' 报错没了；30 秒探针 videos 从 0 变 1——桩真的建了
  <video> 元素。
- 但 m3u8 还是没被请求出来，45 秒超时。/video/play 发出去了，没 401。
- 问题：video 元素建出来了，但不知道地址到没到 video.src、播放器的
  url 又是什么——日志里看不出来。

改动（只改 SpiderSniffer.java）：
(1) Artplayer 桩：构造器和 switchUrl() 在设 video.src + load() 之外，
    再补一个 fetch(url, {mode:'no-cors'}) 兜底——请求一定过嗅探拦截，
    就算 video 元素不加载也能抓到。fetch 失败/不存在都不抛错
    （try/catch + .catch 空处理）。mode:'no-cors' 免得跨域在控制台
    刷 CORS 报错。桩 JS 已在 Node 里用最小 DOM 跑过：fetch 真调了，
    没 fetch 的环境也不崩。
(2) PROBE_JS 加两个字段：
    vsrc = 第一个 video 元素的实际 src（currentSrc || src）；
    aurl = 桩 Artplayer 的 url 属性。
    下次日志直接告诉我地址到没到。
(3) 指纹 v54→v55。

测试：播 4kvm（凡人修仙传 第1集），等到 30 秒探针或超时。
看四点：
(1) 有没有抓到 m3u8（"sniffer url ...m3u8" 或播放成功）——fetch 兜底
    应该能让它出现；
(2) 探针里的 vsrc 和 aurl 是什么——地址到底到没到；
(3) 有没有新的 console ERROR；
(4) 有没有 url 13（fetch 的那次请求）——能看到地址本身。
