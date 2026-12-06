media3-sniff-v36.patch (基线 reading-integration d24a88f, 1 个文件 SpiderSniffer.java, +16/-16)
嗅探 v36：WebView 改用 Activity context + 探针定位卡点

v35 测试结论（用户 00:33 日志，cgzq7f3tf 两轮）：
- 图片一张不下了（20 多张海报全没了），13 个脚本 3 秒内全下完。
- 但解析照样卡死：6/14/30 秒探针全是 ready:"loading"、alpine undefined。
- 所以挂窗口 + 禁图只解决了加载，没解决解析。

v36 改了什么：
1. WebView 改用 Activity context 创建（new WebView(activity)），对标 TVBox
   PlayActivity 的 new MyWebView(mContext)。fix34 的 Application context 也是
   那份错误“原版”注释带来的；Application context 建的 WebView 挂进 Activity
   布局后，渲染器可能把它当后台页节流。销毁走 cleanupWebView()，不泄漏。
2. 探针加定位：body（64 行）、nav（约 70 行）、vp（.video-player，约 404 行）。
   卡点就在最后一个出现和第一个没出现的元素之间；body 都没有就是卡在同步脚本。
3. 指纹 v35 -> v36，日志里认 "native sniffer start v36"。

已排除：UA——两种 UA（带/不带 ; wv）服务器回的页面一模一样（380357 字节，
只差时间戳和 userlink），UA 不是原因。

测试：
- 播 4kvm，看日志是不是 v36、6 秒探针 ready 是不是 complete、alpine 是不是出来了。
- 若还卡死，把 6 秒探针整行发回来：body/nav/vp 三个值能定位卡在哪一段。
