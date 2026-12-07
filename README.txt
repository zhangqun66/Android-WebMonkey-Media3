media3-sniff-v52.patch (基线 reading-integration ac2ffb9 = 玻璃加重版, 1 个文件 SpiderSniffer.java, +15/-27)
嗅探 v52：挂法改回 TVBox 原样（1x1 挂最上层）

背景：用户发来 TVBox 的 4KVM 源（4KVM_6_gmm4.py），确认两边的源
一模一样，都跑同一个文件：playerContent 返回 {"parse": 1,
"url": "https://www.4kvm.net/play/{id}", "header": 桌面 UA + Referer
+ Accept + Accept-Language}。所以源、parse、header 都排除了；
v42 也早已原样照抄 TVBox 的 WebView 设置。剩下的唯一结构差别
就是 WebView 怎么挂：
- TVBox：1x1 addContentView 挂窗口最上层（有非零可见区域，不被节流）
- 咱们 v43：满屏挂内容视图最底层、被播放器界面全盖住
  → defer 脚本下了也不执行（v47），疑似被当成不可见而节流
v44 满屏放最上层更差（盖住整个播放器），但 1x1 在最上层不盖东西，
TVBox 就是这么跑的。v41 试过 1x1，但那时还没 v46 的 stub，
同步脚本卡住把什么都盖住了；现在 stub + 注入 + WASM 修补都有了，
再试一次挂法。验证弹窗和 cleanupWebView 都是用 getParent() 通取的，
换挂法不用另改。指纹 v51→v52。

改动（只改挂法那一段）：
- 删掉满屏插底层（addView(webView, 0, MATCH_PARENT)）和满屏
  addContentView 两路，改成 activity.addContentView(webView, 1x1)；
- 兜底不变：activity 为空时挂 parent（videoBox）1x1；
- 指纹改成 "native sniffer start v52"。

测试：播 4kvm（凡人修仙传 第1集 cgzq7f3tf），等 30 秒探针或超时。
看两点：
(1) 6 秒 / 14 秒探针里 alpine、em、ap 是不是自己就变成 object/true
    （不用等注入）——要是自己变了，说明挂法就是原因，defer 脚本
    终于自己跑起来了；
(2) 有没有发 /video/play、有没有抓到 m3u8。
如果探针还是 alpine undefined、要靠注入才起来，那挂法也不是原因，
再往下查。
