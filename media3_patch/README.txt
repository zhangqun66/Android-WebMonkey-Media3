Android-WebMonkey Media3 默认播放器补丁
目标仓库：zhangqun66/Android-WebMonkey-Media3，分支 v04。

在仓库根目录解压后运行：
python media3_patch/apply_media3.py

修改内容：
- 增加 Media3 ExoPlayer、HLS、UI 依赖（1.5.1）
- minSdk 调整为 23
- 新增 Media3 播放 Activity
- WebView HTML5 video 播放事件转交 Media3
- 传递 User-Agent、Referer、Cookie
- 保留现有 WebView、用户脚本和广告过滤实现

限制：HTTP/HTTPS 直链可接管；blob/MSE/DRM 等网页流不保证支持。
本补丁尚未在完整 Android 构建环境中编译验证。
