media3-sniff-v40.patch (基线 reading-integration f2daf9a, 1 个文件 SpiderSniffer.java, +12/-4)
嗅探 v40：脚本响应改完整构造（200 + 头），排除响应格式问题

v39 测试结论（用户 01:18 日志，cgzq7f3tf）：
- OkHttp 取回来了：fetch ok artplayer len=159238、danmaku len=72681、
  ads len=7081，三秒就下完。
- 但 artp 还是 undefined，body 还是 false，解析还是卡着。
  也就是说瓶颈已经不在下载了，是还给 WebView 的字节没被执行。
- 简单构造器回的 hls 桩能执行（hls:"object"），所以问题不在“能不能回”，
  很可能是 WebView 没把取回的大脚本当成一次正常的 200 脚本响应。

v40 改了什么：
- scriptResponse() 改用完整构造：
  WebResourceResponse("text/javascript","utf-8",200,"OK",
  {Content-Type: text/javascript; charset=utf-8,
   Content-Length: <字节数>}, stream)。
  显式给状态码和长度，排除响应格式这一层。
  hls 桩不动（它已经能执行）。
- 指纹 v39 -> v40。

测试：播 4kvm，看 6 秒探针 artp 是不是不再是 undefined、body 是不是 true、
ready 是不是 complete、有没有抓到 m3u8。
如果 artp 还是 undefined，说明不是响应格式问题，下一步查渲染器节流
（1x1 WebView 被当成不可见、JS 被限速）。
