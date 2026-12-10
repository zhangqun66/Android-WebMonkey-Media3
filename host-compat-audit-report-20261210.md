# WebMonkey 系统兼容审计报告 host-compat-audit1

基线：远程 tip 1933ac3（py-proxy-fix8 已推）。三路并行审计后合并，12 文件无重叠。本地未编译（未跑 Gradle），各路干净基线 git apply --check、javalang/py_compile、重名查重通过。

## A 蜘蛛调用层（SiteApi/WmPySpider/WmJsSpider/base spider.py/net.py）
- home：加 homeContent(filter) 重载与 homeVideoContent 入口（UI 尚未接）。
- category/detail/search/player：pg/tid/id/flag null 归一，坏 extend/vipFlags 降级不整页失败，py 搜索只在真抛错时兜底。
- 返回：py None 不再变字面 "null"，dict 含 bytes 可序列化，js 错误标记不再当载荷，Promise 超时 30s。
- 异常：py init/import traceback、js print/log/console 进 spider-debug；ext 日志只打长度不打原文。
- py base：proxy 兜底用实际端口+siteKey，local 按站隔离，getCache 落地，默认 UA+超时，删单例串站，模块隔离。
- js base：siteKey 注入，local 持久化按站隔离，每实例 CookieJar，任意 method/body/data，headers 双大小写；proxy→localProxy 兜底、headers/dict 形状支持。
- 转发 isVideoFormat/manualVideoCheck/live/action/getName（尚无调用方接嗅探/直播层）。
- 缺口：JS dialog 仍桩（QuickJS 封闭）；jar 内部合同无源码未核；net cookie 非 WebView Cookie。

## B 代理与播放（ProxyHttpServer/SpiderProxyServer/SpiderMpvPlayerActivity）
- params 合并顺序恢复 FongMi（query→headers→POST，保护 do/siteKey/sp/type），query 键 trim。
- POST json/multipart/chunked/100-continue 补齐；HEAD/PUT/DELETE 放行。
- 返回 status/mime/header 全形态归一，CRLF 过滤，204/304 无 body，流截断打日志。
- /file/ 加 Range 206、Content-Length、扩展名 mime、HEAD。
- null/异常同预算重试，status 字符串解析，type 大小写不敏感；连接上限 64、60s 超时。
- parse=1 误嗅探修：format/清单/本地代理/.mpd/.ts/.webm/音频后缀一律直播。
- data 清单无 mime 时嗅头部；proxy:// 长形式兼容、代理未起明确弹框。
- sub 字段兜底、外挂字幕 mime 按扩展名；danmaku 打不支持日志（只打长度）。
- 缺口：/file/ 目录 JSON 未做；旧 SpiderPlayerActivity 未同步 sub/danmaku 兜底；parsePlay 多字幕只取首条。

## C 配置层（Site/SpiderConfig/SpiderLine/SpiderSources）
- ext 裸字符串不再被吞；相对路径 ./ ../ 按配置目录解析（URL/绝对/token 不变）。
- 站点 int 字段容错（"3"/true 不再整线路挂）；主配置剥 BOM。
- 重复 key 首个胜出、无 key 丢弃；本地 spider ./x.jar;md5; 后缀拆分解析。
- 线路切换加类锁串行，防四线程交错盖 setApi。
- 源扫描毒化修：冷启动权限未给时延期重试，任一可读后严格扫一次；cj 去重、解析失败打日志、xl 缓存失效。
- 冷启动自愈已有不动。

## 已知缺口（明说）
- 9978 直播 FLV：jar proxyLocal 把生成器串化，宿主只能转发。修法二选一：反射直调 jar PyExternalSpider pyModule 迭代，或宿主 Chaquopy 再加载同名 py。需真机直播源验证，本批未做。
- JS dialog：QuickJS 封闭无注入 API。修法：宿主本地 HTTP 对话端点+shim，或改 jar。本批未做。
- 1988 端口：本仓无监听端，归属仍等装机 logcat 绑定失败行，未擅自加监听。

## 验收
央视频 CCTV9、华视影院、哔哩 DASH/清晰度、油管各播一遍；日志见 host-compat-audit1。相对 ext 站点能起、重复 key 只显示一份、冷启动后给权限源能出来。
