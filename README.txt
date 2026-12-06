media3-sniff-v43.patch (基线 reading-integration 271bd35 = v42, 1 个文件 SpiderSniffer.java, +29/-11)
嗅探 v43：WebView 改满屏、插内容视图最底层

决定性证据：用户实测，App 自带浏览器（可见、满屏 WebView）开
https://www.4kvm.net/play/cgzq7f3tf，能嗅到 m3u8、点一下就能播。
而隐形嗅探 WebView（1x1）同样设置、同样 UA，就是解析不完。
差的是尺寸/可见性，不是设置也不是 UA：1x1 的 WebView 渲染器当它
不可见、JS 解析被节流，大脚本跑不起来。

v43 改了什么：
- WebView 不再 addContentView 1x1，改成 MATCH_PARENT 满屏，插到
  Activity 内容视图（android.R.id.content）最底层（index 0）。
  渲染器把它当正常可见页面跑；播放器界面（不透明）盖在上面，
  用户看不到网页。
- 拿不到 content 视图才 fallback 到 addContentView（满屏 + 透明 alpha=0），
  再 fallback 到原来的 1x1。
- 验证弹窗和 cleanupWebView 都是用 webView.getParent() 通取的，换挂法不用另改。
- 指纹 v42 -> v43。

测试：播 4kvm，看 6 秒探针 hls/artp 是不是都出来了、body 是不是 true、
ready 是不是 complete、有没有抓到 m3u8。
注意：播的时候屏幕上不应该看到网页闪出来（被播放器界面盖住了）。
如果还是卡，说明满屏+底层还不够，下一步就让它播的时候短暂可见。
