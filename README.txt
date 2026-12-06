media3-sniff-v37.patch (基线 reading-integration 6f42388, 1 个文件 SpiderSniffer.java, +9/-3)
嗅探 v37：探针钉死卡在哪个同步脚本

v36 测试结论（用户 00:44 日志，cgzq7f3tf）：
- v36（Activity context）也没修好，解析照样卡死。
- 但探针定位到了：body:false、nav:false、vp:false，wasmCfg:true。
  也就是解析卡在 <head> 里、<body>（64 行）之前，卡在 58/59/61/63 行
  那 4 个同步脚本（hls、artplayer、danmaku、artplayer-ads）之一。
- 脚本本身查过：都是标准库，加载时只定义类，无同步请求、无限循环、
  document.write，执行上不会挂；拦截代码也干净（只记地址、不拖下载）。
  所以只剩一种可能：某个同步脚本一直没下完，解析器在等它。

v37 改了什么：
- 探针加 r.hls（window.Hls 是否已定义）和 r.artp（window.Artplayer）。
  Hls 未定义 = 卡在 hls.js（58 行）没下完；Hls 有了、Artplayer 没有 =
  卡在 artplayer.js（59 行）；两个都有、body 还没有 = 卡在 danmaku
  （61 行）或 artplayer-ads（63 行）。
- 指纹 v36 -> v37。

测试：播 4kvm，看 6 秒探针那一行，把 hls/artp 两个值发回来。
