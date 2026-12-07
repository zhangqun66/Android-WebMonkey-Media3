WebMonkey 阅读器 text. 规则补丁
================================

基线：78fbd43（remove reading glass effect）
分支：reading-integration
只改 1 个文件，+10 行：
  android-studio-project/WebMonkey/src/main/java/com/github/warren_bank/webmonkey/reading/ReadRule.java

问题
----
书源“👍 天地中文网” ruleBookInfo.tocUrl = "text.目录@href"。
详情页 http://www.tiandizw.com/newbookinfo/1221173.html 里确实有
<li><a href="http://www.tiandizw.com/newbooklist/1221173.html">目录</a>，
目录页里有 class="mulu_list clear"，237 章。
但手机日志里 tocUrl 回退成详情页本身，ruleToc class.mulu_list@li
得 listItems=0，目录为空。

根因
----
ReadRule.selectScope() 里，"text.目录" 这种无索引段，
findIndexSet 返回 split=' '，于是走 chainSelector("text.目录")，
translateCss 不会转它，Jsoup select("text.目录") 被当成
<text class=目录> 去查，永远为空，evalChainString 返回 ""，
ReadEngine 里 tocUrl 为空回退 bookUrl。
text. 的处理只在有索引分支（text.目录.0 这种）里才走
getElementsContainingOwnText，无索引时走不到。

改法
----
selectScope() 无索引分支里先判断：段以 "text." 开头时，
直接用 scopeEl/doc 的 getElementsContainingOwnText(后面的文本)
取元素，不走 chainSelector。
evalChainString / evalCssPrefixedString / evalChainList
都走 selectScope，所以一次修好三处入口。
class./tag./id./索引（.0/.1/.-1/[...]）行为不变。

沙箱验证（未在手机实测）
--------------------------
1. git apply --check 在第二份全新克隆上通过（基线 78fbd43）。
2. Jsoup 1.15.3 实测（详情页原 HTML，51955 字节）：
   - 旧路 doc.select("text.目录") size=0
   - 新路 doc.getElementsContainingOwnText("目录") size=1，
     唯一命中 <a ownText=目录 href=http://www.tiandizw.com/newbooklist/1221173.html>
   - 对照 class.navBiaoti@tag.a.1@href 同样取到该链接
   结论：text.目录@href 修后能取到目录页。
3. javac（JDK 17，-encoding UTF-8，仅 jsoup 在 classpath 上）：
   改动行 353-365 无错误；全部 70 个错误都是既有缺包噪声
   （json-path / org.json / JsoupXpath / ReadJs / ReadBook /
   SpiderLog 等依赖不在沙箱），与原版文件同类错误一致，无新增。

应用方法（按用户模板，只换 zip/patch 名和提交信息）
------------------------------------------------------
cd ~/webmonkey-media3
unzip -o ~/storage/downloads/media3-toc-text-rule.zip
git apply media3-toc-text-rule.patch
git add -A
git commit -m "fix reading text rule tocUrl"
git push origin reading-integration

手机测试
--------
1. 导入原版天地中文网书源（不要用之前改 tocUrl 的绕过版，
   那个绕过版也可以继续用，两者不冲突）。
2. 打开《开局荣嬷嬷扎针？妹控的我杀疯了》。
3. 点目录，应出 237 章，第 1 章到第 237 章大结局。
4. 其他书源的 class./tag. 规则应不受影响。
