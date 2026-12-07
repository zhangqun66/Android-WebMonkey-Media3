WebMonkey 阅读搜索补丁：补 java.getString / randomUUID / getStringList + 搜索诊断区限高
================================================================================

基线：872374b（fix reading text rule tocUrl，reading-integration）
文件：2 个，+248 / -5
  - android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadJs.java（+232）
  - android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadingSearchActivity.java（+21/-5）

一、修了什么（任务 1：java.* 助手函数）
----------------------------------------
2026-12-08 04:25 搜“大明”（62 个源）的日志里，大量书源报：
  Cannot find function getString / randomUUID / getStringList in ReadJs$JsJava

1. java.getString(rule[, obj])：按规则从 obj 取一个字符串，obj 缺省是当前
   result（expandInner 里是当前条目：JSON 条目是 JSONObject/Map，HTML 条目
   是外层 HTML 字符串）。规则本身走现成的 ReadRule.evalString（JSON 的 $.、
   CSS 的 class./tag.、@js:、&&/||、## 替换都已接好），新代码只把 obj 拆成
   evalString 要的 (body, jsonRoot, htmlEl)。
   修后日志原片段可用：java.getString('$.status')=='50'?'完结':'连载'、
   String(Math.round(java.getString('$.score'))/10)、
   java.timeFormat(java.getString('$.u_time')*1000)。
2. java.getStringList(rule[, obj])：批量版。列表型 obj（JS 数组/Java 数组/
   List/JSONArray，如言情小说阁的 bookList）逐个元素求值；单个 obj 按列表
   规则直接求值。返回 String[]，Rhino 里就是 JS 数组（h[1] / Array.from(h) /
   length 都能用）。修后 java.getStringList("a@href", bookList) 可用。
3. java.randomUUID()：返回 UUID 字符串。修后阅友/陶越文华的
   java.randomUUID().toString().replace("-","").toLowerCase() 可用。
4. 顺手补了 ReadJs.toJavaString 对 Java 数组/List 的处理：@js: 整段返回
   getStringList 的结果时，以前会拼成 [Ljava.lang.String;@...，现在按
   NativeArray 同款 "\n" 连接。JsJava 构造时多传当前 result 和 baseUrl，
   旧构造保留，不影响其他调用。

二、修了什么（任务 2：搜索日志挤占界面）
----------------------------------------
根因：ReadingSearchActivity 顶部的 tvDiag（诊断区）是无高度上限的 TextView，
放在结果 ListView 上面；finishOne() 把全部诊断（每源一行）全贴上去。62 个
源里大量失败/无结果时，tvDiag 撑到几十行，把 ListView 一路往下顶、顶出屏幕。
修法（小改动，不改结果逻辑）：
  - finishOne() 只显示最后 5 条诊断 + 一行总数（“…等 N 个源失败/无结果
    （仅显示最后 5 条）”）；
  - tvDiag 加 setMaxLines(6) 作第二道防线；
  - ListView 改成 height=0 + weight=1，永远占满剩余空间；
  - 0 条和 30 秒超时的诊断同时写进 spider-debug.txt（SpiderLog.log），
    全量记录还在文件里，只是不再全贴页面上。

三、沙箱验证（均未手机实测）
----------------------------------------
1. javac（JDK 17，Rhino 1.7.14 + Jsoup 1.15.3 + json-path 2.10.0 + org.json，
   最小 Android 桩）：ReadJs/ReadRule/ReadEngine 等核心文件干净编译通过
   （exit 0）；新旧版错误集对比无新增错误；ReadingSearchActivity 单独编译
   的 100 个错误新旧版完全一致（全是桩里缺的 Android UI 类，与本次改动无关）。
2. 功能测试（JVM 上真跑 Rhino + Jsoup + JsonPath，13 项全过）：
   getString 完结判断/评分/评分换算/timeFormat/缺失字段返回空/Map 条目/
   HTML 字符串取 a@href；randomUUID 格式 + 32 位 hex token；
   getStringList（JSON 单 target、Element 列表 h[1]、Array.from 长度、
   缺省 result）；@js: 返回数组拼成文本。
3. 第二份全新克隆（同样 872374b）上 git apply --check 通过，实际 apply 后
   diff 与 patch 一致（md5 a31b6ec59ff0bf1c3200bdea3c37f71f）。

四、手机测试
----------------------------------------
1. 搜“大明”：全免小说/爱淘小说/疯读小说不再报 getString 错，完结/评分字段
   正常显示；阅友小说不再报 randomUUID 错；言情小说阁不再报 getStringList 错。
2. 搜“大明”：诊断区最多 6 行，搜到的书一直在屏幕内，不再被往下顶出界面；
   失败的源在 spider-debug.txt 里仍能查到。
3. 天地中文网目录（上一轮 text. 补丁）不受影响。

五、应用指令（按老张模板）
----------------------------------------
cd ~/webmonkey-media3
unzip -o ~/storage/downloads/media3-reading-java-helpers.zip
git apply media3-reading-java-helpers.patch
git add -A
git commit -m "fix reading java getString randomUUID getStringList and search diag height"
git push origin reading-integration

注意：这次日志里还有别的缺口没在这批里修（以后按日志再补）：
  猫眼看书的 run() 未定义、陶越文华的 ruid 未定义、书耽的 java.ajax 认成
  Java 包、顶点的 java.connect().raw()、番薯的搜索地址 POST 选项、UC 小说的
  <js> 当 CSS 解析、七猫/阅读助手的 401、追书 403、笔趣阁 503 等站点问题。
