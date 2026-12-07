趣悦《大明国师》正文空修复补丁
================================

基线：reading-integration 832e448
      （fix reading toc bookId fallback from detail request）
改动：1 个文件 +51 行，只改
  android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadEngine.java
  - parseTocPage：JSON 目录条目算出章节地址后调 fillEmptyChapterIds 补空 ID；
    HTML 目录条目只补 bookId（没有 JSON 条目可取章节 ID）。
  - 新增 fillEmptyChapterIds（放在 fillEmptyBookId 后面）。
  - fillEmptyBookId 顺带支持转义写法（选项 JSON 里 body 是字符串、内层引号带反斜杠时）。
没有改书源文件，没有改别的源、别的页面。

一、根因（已用 vivo 真接口验证，不是猜的）
------------------------------------------
1. 目录已通，但点第一章正文请求只回 67 字节，$..content 取空，报“内容为空”。
2. 章节地址是在目录解析时由 chapterUrl 规则对目录条目求值拼出来的。
   vivo 目录接口返回的条目只有 title / order / cpChapterId / isFree /
   isPaid / wordCount / cpOrderId，根本没有 bookId / chapterId 字段。
   沙箱用真条目跑应用自己的 ReadRule.expandInner 验证过：
   {{$.bookId}} 展开为空，{{$.chapterId}} 展开为空，
   {{$.cpChapterId}} 能取到 67840188767855026（第一章）。
   所以规则里写 {{$.bookId}} / {{$.chapterId}} 的章节地址，POST 体里
   这两个字段就是空的——跟上一轮目录 tocUrl 里 bookId 为空是同一类毛病，
   但上一轮补丁只修了 tocUrl，没修章节地址。
3. 沙箱直接调 https://vreader.vivo.com.cn/book/chapter/content.do 验证过：
   - bookId 有效时回 272 字节，$..content 能取到文字，不会报空；
   - 67 字节正好是 {"code":20000,"msg":"书籍ID不能为空; 章节ID不能为空; "}
     的长度，即服务端两个 ID 都没收到的校验错。
   所以手机上 67 字节 = 正文请求里 bookId 和 chapterId 都空了。

二、修法（应用兜底，不改书源）
------------------------------
只在章节地址里 bookId / chapterId 确实为空、且能从别处找到时才补：
- bookId：从抓详情用的 bookUrl 里取（与 tocUrl 兜底同法）。
- chapterId：从本条目的 cpChapterId 取（vivo 目录接口的章节 ID 字段名）。
其余情况原样返回，不影响别的源。补上后日志里会多一行
  native reading toc chapter url fill ...（可用来确认补丁生效）。
已存的旧章节地址不受影响，重进书拉一次目录后生效。

三、验证（沙箱，未手机实测）
------------------------------
- javac（JDK 17，Rhino 1.7.14 + Jsoup 1.15.3 + json-path 2.10.0 +
  org.json + 最小 Android 桩）：改动文件干净编译通过，0 错误。
- JVM 功能测试 TestContentEmpty：16 项全过，包括
  {{$.bookId}} / {{$.chapterId}} 在真条目上展开为空、
  {{$.cpChapterId}} 取到值、双引号 / 单引号 / 转义 / 查询串四种
  写法补 ID、已填好的不动、无 cpChapterId 时只补 bookId、
  67 字节体上 $..content 取空、bookId 有效后 $..content 取到文字、
  以及 fillEmptyBookId 的 4 项回归。
- 第二份全新克隆（同样 832e448）git apply --check 通过，
  实际 apply 后 diff 与 patch 一致。

四、手机测试（重要：有两层，请按实测结果回日志）
------------------------------------------------
1. 按模板 apply / commit / push / 重编。
2. 趣悦重新打开《大明国师》（重进书拉目录，旧存的章节地址不会自动修），
   点第一章。
3. 可能出现两种结果，请按实际回：
   a. 出正文：修好了。
   b. 章节显示“您可以在浏览器的[设置]中点击[检查更新]，更新至最新版本后
      阅读本书。”——这是服务端回的占位文字，说明请求已经合法了（不再是
      67 字节校验错），但 vivo 服务端不给这个版本模板返回真正文。
      沙箱试过很多参数组合（chapterId / cpChapterId / order / isFree /
      imei、clientVersion 121020 / 121030 / 131000 / 141000），
      只要 bookId 有效一律回这 272 字节占位文字，应用补丁改不了服务端
      的版本门槛。那一步要趣悦源的 ruleContent / 章节地址规则原文，
      或更新的请求模板才能继续。
   c. 仍报“内容为空”：发新日志，看有没有 "toc chapter url fill" 这一行，
      以及 content.do 那行是多少字节。

五、没修的
----------
- 猫眼 run()、陶越 ruid、书耽 java.ajax、顶点 java.connect().raw()、
  番薯 POST url option、UC <js>、七猫/阅读助手 401、搜索超时等，
  不在本批。
- 上面第四节 b 的服务端版本门槛不在本批。

应用指令（按模板，提交信息里不要有 $）：
  cd ~/webmonkey-media3
  unzip -o ~/storage/downloads/media3-reading-content-empty.zip
  git apply media3-reading-content-empty.patch
  git add -A
  git commit -m "fix reading chapter url empty bookId chapterId"
  git push origin reading-integration
