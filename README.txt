media3-sniff-v51.patch (基线 reading-integration 3ed2f8f = v50, 1 个文件 SpiderSniffer.java, +66/-14)
嗅探 v51：wasm-cfg 路径改绝对地址

v50 的 30 秒探针钉死了根因：loadPlayUrl 里的动态
import('/static/wasm/nbmovie_wasm.426511b7.js') 失败，
"The base URL is about:blank because import() is called from a
CORS-cross-origin script"——evaluateJavascript 打进去的脚本
base URL 是 about:blank，相对路径的 import 解析不出来。
这个路径不是写在 app.ultra 源码里的（源码里只有一处回退值），
是运行时从页面上 #wasm-cfg 元素的 data-js 读出来的，
所以改源码没用，得改 DOM 上的属性。

v51 改了什么：
- 注入 app.ultra 之前，先跑 WASM_CFG_FIX_JS：把 #wasm-cfg 的
  data-js / data-bg 从 /static/wasm/... 改成
  https://www.4kvm.net/static/wasm/...（绝对地址不需要
  base URL 就能引）。Node 验证过：改完是
  js=https://www.4kvm.net/static/wasm/nbmovie_wasm.426511b7.js，
  bg=https://www.4kvm.net/static/wasm/nbmovie_wasm_bg.d5d51939.wasm。
- 改完的回调里再按顺序注 app.ultra -> alpine -> resume-play
  （evaluateJavascript 是异步的，不等回调就注，loadPlayUrl
  可能读到没改完的相对路径）。
- 指纹 v50 -> v51。注入、踢一脚、桩、空响应都不动。

测试：播 4kvm，等到 30 秒探针或 45 秒超时。日志里应该有
"native sniffer wasm-cfg:js=https://..."，然后看有没有发
/video/play、有没有抓到 m3u8。
如果 /video/play 发了但回 401（没令牌），那是下一步的令牌问题；
如果还是没有 /video/play，看 30 秒探针的 errMsg 是什么。
