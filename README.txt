media3-sniff-v45.patch (基线 reading-integration 061e6dd = v44, 1 个文件 SpiderSniffer.java, +23/-22)
嗅探 v45：退回 v43 挂法 + defer 脚本诊断

v44 测试结果（用户 02:10 日志，两轮）：放最上层反而更差——
第一轮全 undefined，第二轮只 hls 出来、artp 还是 undefined、
body 还是 false。v43 插底层解析是通的（body/nav/vp true，
hls/artp function，ready interactive）。放最上层这个思路错了，
退回 v43。

v45 改了什么：
- 挂法退回 v43：满屏插内容视图（android.R.id.content）最底层
  （index 0），被播放器界面盖住；拿不到 content 视图才 fallback
  到 addContentView 满屏，再 fallback 到 1x1。
- 探针加两个字段，定位 defer 脚本问题：
  alpTag = alpine.js 的 <script> 标签在不在 DOM 里，
  appTag = app.ultra.min.js 的 <script> 标签在不在 DOM 里。
  标签在、Alpine 还是 undefined = 下了没执行；标签不在 = 解析没到那一行。
- 指纹 v44 -> v45。

测试：播 4kvm，看 6 秒探针。重点看 alpTag/appTag 是 true 还是 false，
以及 alpine/em/ap/videos。
