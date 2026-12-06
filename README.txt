media3-sniff-v49.patch (基线 reading-integration e1eef45 = v48, 1 个文件 SpiderSniffer.java, +14/-8)
嗅探 v49：修注入触发条件（v48 的注入一次都没跑）

v48 两轮日志都没有 "native sniffer inject defer start"。
原因：evaluateJavascript 回调收到的 value 是 JSON 转义过的字符串
（"{\"alpine\":\"undefined\",...}"，引号前有反斜杠），v48 按
不带反斜杠的 "alpine":"undefined" 匹配，永远对不上。
另外第一轮 ready 一直是 loading（解析没走完），触发条件也得放宽。

v49 改了什么：
- 触发匹配改成转义后的样子：\"alpine\":\"undefined\"、
  \"ready\":\"interactive\" / \"ready\":\"complete\"，
  再加 \"body\":true 也可以触发（集数链接已在 DOM 里）。
  Java 小程序验证过：alpine undefined + body true + ready
  interactive 时 TRIGGER=true；Alpine 已是 function 时不触发。
- 指纹 v48 -> v49。注入本身（injectDeferScripts、桩、空响应）不动。

测试：播 4kvm。日志里这次应该有 "native sniffer inject defer start"、
"native sniffer inject fetched app=... alpine=... resume=..."、
"native sniffer inject done app.ultra/alpine/resume-play"、
"native sniffer inject alpine=... after ..."。
重点看 14 秒探针：alpine 是不是出来了、em/ap 是不是 true、
videos 是不是 >0、有没有抓到 m3u8。
