WebMonkey 阅读：趣悦《大明国师》目录为空修复
================================================

基线：8906418（fix reading java ajaxAll and js segment item context，reading-integration）
改动：1 个文件，+55 行
  android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java
    - parseDetailBody()：tocUrl 求值后加 bookId 兜底（fillEmptyBookId）
    - 新增 fillEmptyBookId() / extractBookId()（包内可见，供测试）

问题（日志 2026-12-08 05:08，趣悦小说（优++），《大明国师》）
  detail POST https://vreader.vivo.com.cn/book/detail.do 200，1990 字节
  detail 给出的 tocUrl = https://vreader.vivo.com.cn/book/catalogue.do,{'method': 'POST',
    'body': '{"model":"MI PAD 4",...,"bookId":""}'}   <-- bookId 是空串
  toc POST 同地址 200，只回 45 字节，listItems=0 listRule=$.data[*]，目录为空

根因（JVM 复现验证过，不是猜的）
  1. tocUrl 由 parseDetailBody（ReadEngine.java:1938）对详情 JSON 求值产生：
     safeEval(parseBody, baseUrl, ruleBookInfo.tocUrl, jsonRoot, null, "detail.tocUrl")，
     其中 jsonRoot 是详情响应 JSON。规则里的 {{$.bookId}} 只在详情 JSON 顶层
     有 bookId 时才取得到。
  2. JVM 复现（Rhino + Jsoup + JsonPath，真跑应用代码）：
     - 详情嵌套在 data 下 {"code":0,"data":{"bookId":"987654",...}}（与搜索
       $.data.bookList 同构）+ 规则 {{$.bookId}} -> bookId:""，与日志完全一致；
     - 同样详情 + 规则 {{$.data.bookId}} -> bookId 正常；
     - 扁平详情 {"bookId":"987654",...} + {{$.bookId}} -> 正常。
     所以：规则引用的路径在详情 JSON 里不存在时，展开静默为空。
  3. 目录请求本身没问题：loadToc 经 fetchCore / splitUrlOptions 解析
     ,{'method':'POST','body':...}，POST 体确实发出去了（日志 fetch POST），
     只是 bookId 为空，服务器只回 45 字节。bookId 为空是目录为空的唯一原因。
  4. 详情能抓到，说明抓详情用的 book.bookUrl 里一定有这个 bookId（detail.do
     是 POST 接口，靠体里的 bookId 认书）。put/get 是静态 map，跨求值能留住，
     所以规则用 java.get('bookId') 的话也不会丢——排除后，最可能就是上面第 2 条。
  注意：没拿到趣悦源 JSON 和详情 JSON 原文，规则原文（{{$.bookId}} 还是别的
  写法）无法 100% 确认；但本补丁不依赖规则原文——只要 toc 体里的 bookId 为空、
  且 bookUrl 里有，就补上。

修法（应用兜底，不改书源）
  parseDetailBody 求出 tocUrl 后调 fillEmptyBookId(tocUrl, book.bookUrl)：
  tocUrl 的 POST 体 / 查询串里 bookId 为空时，从 bookUrl 里找同一个 bookId 补上。
  取法：先解析 bookUrl 的 ,{...} 选项取 POST 体 JSON 的 bookId，再退到整串正则
  找 "bookId":"..." / 'bookId':'...' / ?bookId=...。
  只在 tocUrl 确实有个空 bookId、且 bookUrl 里能找到非空 bookId 时才改；
  bookId 已有、或 bookUrl 里没有时原样返回，不影响别的源。

验证（沙箱，未手机实测）
  1. javac（JDK 17，Rhino 1.7.14 + Jsoup 1.15.3 + json-path 2.10.0 + org.json，
     最小 Android 桩 + SpiderLog 桩）：ReadEngine/ReadRule/ReadJs 等核心文件
     干净编译通过，0 错误。
  2. JVM 功能测试（TestFillBookId，8 项全过）：
     - 嵌套详情 + {{$.bookId}} 求值出 bookId:""（复现日志），兜底后变 987654；
     - 已有 bookId 的 tocUrl 不动；bookUrl 里没有 bookId 时不动；
     - 查询串 bookId=、单引号空值、bookUrl 查询串里的 bookId 都能补；
     - {{$.data.bookId}} 仍正常。
     注：沙箱是 UTC，timeFormat 的日期比手机（UTC+8）晚 8 小时，属时区差，
     与代码无关；日志里 updateTime 的 16 字符在嵌套详情下是 1970/01/01 08:00
     （取空的回落值），这是同一嵌套问题的另一症状，本批只修目录 bookId。
  3. 第二份全新克隆（同样 8906418）git apply --check 通过，实际 apply 后
     diff 与 patch 的 md5 相同。

手机测试
  趣悦打开《大明国师》，目录应出章；detail 日志里的 tocUrl 应带上非空 bookId。
  若仍为空，看新日志：tocUrl 里的 bookId 是否已填上、toc 返回字节数是否大于 45。

没修的
  updateTime 在嵌套详情下可能显示 1970/01/01（同源问题，待确认详情 JSON 结构
  后再定是源规则改 $.data. 还是应用兜底）；猫眼 run()、陶越 ruid、书耽 java.ajax、
  顶点 raw()、番薯 POST 选项、UC <js>、401/超时等不在本批。

应用指令（按用户模板）
  cd ~/webmonkey-media3
  unzip -o ~/storage/downloads/media3-reading-toc-bookid.zip
  git apply media3-reading-toc-bookid.patch
  git add -A
  git commit -m "fix reading toc bookId fallback from detail request"
  git push origin reading-integration
