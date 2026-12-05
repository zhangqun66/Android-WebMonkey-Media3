# 详情页 site not found 修复 (Media3 仓库，基线 219f541)

## 症状
冷启动后（或应用被系统杀掉重开后），点视频进详情页报
`site not found: TSty`，详情为空；但首页能正常加载 TSty 的内容。

## 原因
详情页恢复时先拿到了 App 启动时 verify 建的内置 3 站 SiteApi
（线路配置还没应用），这份 api 里没有 TSty；首页是后加载的，
`applyLine` 已经把共用 SiteApi 换成了线路的 86 站，所以首页正常。

## 改动（3 个文件）
1. `spider/SpiderDetailActivity.java` — `loadDetail()` 里第一次
   `detailContent` 报 "site not found" 时，强制重拉一次当前线路
   （重建共用 SiteApi）再重试一次；重试还失败就按原样报错，不循环。
2. `spider/SpiderLine.java` — 新增 `applyLineForced(Context)`：
   清掉 `applyLine` 的缓存键（文件签名 + URL 10 分钟 TTL）再调
   `applyLine`，保证重试时真的重建，不走缓存。
3. `spider/SiteApi.java` — 五个接口（home/category/detail/player/search）
   的 "site not found" 日志都加上当时配置里的站点数 `configSites=`：
   再出问题看日志一眼就知道拿的是 3 站的旧 api 还是 86 站的线路 api。

## 验证
- 补丁在 219f541 的全新克隆上 `git apply --check` 通过。
- javac 检查：改动的三处（重试逻辑、applyLineForced、configSites 日志）
  零报错；其余报错全是沙盒缺 Android SDK/ Media3 / mpv 等依赖，
  与本次改动无关。

## 测试
装好后：杀掉应用重开 → 直接点《十日终焉》进详情，应该一次打开。
如果还报 site not found，把 spider-debug.txt 里带 `configSites=` 的那行
发过来（3 = 旧 api，86 = 线路 api），再往下查。
