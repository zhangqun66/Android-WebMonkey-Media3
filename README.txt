media3-sniff-v44.patch (基线 reading-integration 7bade3e = v43, 1 个文件 SpiderSniffer.java, +22/-20)
嗅探 v44：WebView 放最上层、真正可见

v43 进展（用户 02:04 日志）：解析通了——body/nav/vp 全 true，
hls/artp 都是 function，ready 是 interactive，58/59 行全过了。
还差一步：defer 脚本（Alpine）一直不初始化，em/ap 还是 false，
没发 /video/play，videos:0，errMsg 是页面自己的“视频加载失败”。
满屏插底层还是被播放器界面盖住（occluded），渲染器把解析后的
defer 脚本拖住了。浏览器（满屏可见）实测能播，所以嗅探时也让它
真正可见。

v44 改了什么：
- WebView 改成 addContentView 满屏、放最上层、真正可见（跟浏览器一样）。
- 代价：嗅探这几秒用户会看到 4kvm 网页；抓到 m3u8 就立刻
  cleanupWebView() 撤掉（checkHit 里先清后回调），超时也清掉，
  然后视频正常播。
- 拿不到 activity 才 fallback 到内容视图底层（v43），再 fallback 到 1x1。
- 指纹 v43 -> v44。

测试：播 4kvm。嗅探时会看到网页闪几秒（正常），然后应该直接播。
看 6 秒探针 alpine 是不是出来了、em/ap 是不是 true、videos 是不是 >0、
有没有抓到 m3u8。
