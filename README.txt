media3-browser-sniff-list.patch (基线 reading-integration 9a20159 = v35 已在远程, 5 个文件, +108)
浏览器嗅探列表：浏览播放页，自动嗅出地址，点哪个播哪个

改了什么：
1. Media3Sniffer.java：原来只留最新一个地址。现加列表 list()（去重、最新在前、
   上限 20 条）+ clear()（进新页清空）。recent()/hasRecentManifest() 不动，
   菜单“Play with Media3”和全屏交接还走它们。
2. WmScriptBrowserWebViewClient_Base.java：onPageStarted 里 Media3Sniffer.clear()，
   列表只留当前页抓到的地址。
3. BrowserActivity_Base.java：菜单加“嗅探到的视频” -> showSniffList()，弹列表
   （一行：[类型] 域名/末尾一段），点哪个就用 Media3 播哪个；playCurrentVideoWithMedia3
   抽成 playMediaUrl(url) 共用。
4. res/menu/impl_menu.xml：菜单在“Play with Media3”下面加“嗅探到的视频”。
5. res/values/strings.xml：加 menu_media3_sniff_list。

注意：列表只收浏览器 WebView 拦截到的地址（m3u8/mpd/mp4/webm/mkv/flv/m4v/mov，
含 /m3u8/ 路径段）。4kvm 这种页面 JS 还没跑起来、地址根本没被请求的，浏览器里也
嗅不到——那是 v35 要修的解析问题，列表只能列出页面实际发过的地址。

测试：
- 浏览器打开一个能播的视频页（比如 123TV 线路190 那种），点菜单“嗅探到的视频”，
  列表里应有 m3u8，点它就进 Media3 播。
- 切到另一个页再点菜单，列表应只剩新页的地址（旧的已清空）。
- 没视频的页点菜单，提示“No video address found on this page”。
