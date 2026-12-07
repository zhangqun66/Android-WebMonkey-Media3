WebMonkey 阅读补丁：java.ajaxAll + 阅友 @js: 段条目上下文修复
================================================================

基线：d719027（fix reading java getString randomUUID getStringList and search diag height）
分支：reading-integration
改动：2 个文件，+39 / -2

  reading/ReadJs.java    （+30）：加 java.ajaxAll
  reading/ReadRule.java  （+9 / -2）：@js: 分段的普通段不再用整页 body 覆盖条目上下文

应用方法（按用户模板）：
  cd ~/webmonkey-media3
  unzip -o ~/storage/downloads/media3-reading-ajaxall.zip
  git apply media3-reading-ajaxall.patch
  git add -A
  git commit -m "fix reading java ajaxAll and js segment item context"
  git push origin reading-integration

一、java.ajaxAll（言情小说阁）
--------------------------------
日志：java.ajaxAll(ht) 报 Cannot find function ajaxAll。规则：
  h = java.getStringList("a@href", bookList);
  ht = h[1].includes("http") ? Array.from(h) : Array.from(h, x => `${source.key}${x}`);
  d = java.ajaxAll(ht).map(x => x.body());
修法：JsJava 加 ajaxAll(urls[, timeout])，按 Legado 语义批量抓 URL，
逐个复用现有 connectImpl 顺序抓（不并行、不另写请求逻辑），返回
JsResponse 数组。Rhino 里 Java 数组就是真数组（[i]/length/.map 都能用，
实测；返回 List 时 .map 不可用）。每项都是真实 code/body/url，单个 URL
失败只影响该项（IO 失败 code 0、body ""；HTTP 错误返回真实 code），
不抛错、不中断整批，与 connect 的失败语义一致。入参是 JS 数组/Java
数组/List/JSONArray 都认，单个字符串当一个 URL，空入参返回空数组。

二、阅友 @js: 段条目上下文（阅友小说（优++）搜出 0 条）
---------------------------------------------------------
日志：listItems=20 但 results=0，search empty，第一条明明是
《大明：寒门辅臣》。书名/简介/标签规则都是
bookName@js:String(result).match(/[^\x00-\xff]+/g).join("") 这类，
报错 Cannot call method "join" of null。
根因（JVM 复现验证过，不是猜的）：规则切成普通段 "bookName" + JS 段。
普通段求值时上一段的结果仍是整页 body 字符串，evalSegmentPlainString
把它重解析成整页 JSON，覆盖了当前条目（jsonRoot）。整页 JSON 没有顶层
bookName，字段取空，JS 段 String("").match(...) 返回 null，join 抛错，
safeEval 返回空串，书名空、整本书被丢。
修法：evalSegmentPlainString / evalSegmentPlainList 里，只有上一段 JS
产出了新内容（result != body）时才把 result 重解析当新的 JSON 上下文；
结果仍是整页 body 时保留条目上下文。只影响 @js:/<js> 分段规则里普通段
对 JSON 条目求值这一条路，$. 规则、CSS 规则、纯 JS 规则行为不变。
没改书源文件。

三、验证（均为沙箱验证，未手机实测）
--------------------------------------
1. javac（JDK 17，Rhino 1.7.14 + Jsoup 1.15.3 + json-path 2.10.0 +
   org.json，最小 Android 桩）：ReadJs/ReadRule/ReadEngine 等核心文件
   干净编译通过（exit 0，0 错误）。
2. 功能测试（JVM 上真跑 Rhino + Jsoup + JsonPath）：
   - TestAjaxAll：8 项全过。阅友复现：整页 JSON + 条目 bookName 带
     <font>，bookName/intro/tag 三条 @js: 规则现在分别出
     “大明：寒门辅臣”/“大明洪武六年，朱元璋停罢科举！”/“大明”，
     $.bookName 对照不变；ajaxAll 对 2 个 URL：.map(x => x.body())、
     length、[0].code()、失败 URL 不抛错都通。
   - 上一轮回归 TestGetString：13 项全过（getString/randomUUID/
     getStringList 不变）。
   - 注意：沙箱里 Java 的 HttpURLConnection 被拦截（连本地 HttpServer
     和 example.com 都返回 code=-1，连已有的 java.ajax/connect 也一样），
     所以 ajaxAll 的正文/code 两项在沙箱只验了“与 connect 委托等价”
     （同 URL 下 body/code 与 java.connect 完全一致），真实正文要到
     手机上验（手机上 connect 一直是真实 200）。
3. git apply 验证：第二份全新克隆（同样 d719027）上
   git apply --check 通过，实际 apply 后 diff 与 patch 一致（md5 相同）。

四、手机测试
------------
搜“大明”：
- 言情小说阁不再报 ajaxAll 错，应出结果（详情字段从 d[i] 取）。
- 阅友小说（优++）不再 results=0，《大明：寒门辅臣》应出现，书名/
  简介/标签正常。

五、这批没修的（下一批候选）
------------------------------
猫眼看书的 run() 未定义、陶越文华的 ruid 未定义、书耽的 java.ajax
被认成 Java 包、顶点的 java.connect().raw()、番薯的搜索地址 POST
选项、UC 小说的 <js> 当 CSS 解析、七猫/阅读助手的 401、超时等站点问题。
