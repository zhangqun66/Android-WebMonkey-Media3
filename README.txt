media3-read-glass-finish.patch (基线 reading-integration a8b0bfe = 浅色玻璃, 8 个文件, +30/-17)
玻璃补齐三处：多色粉彩底 + 亮高光 + 柔和投影

和用户发的 LeekOS 图对比，差的三处：
1. 背景太素：单色浅薄荷渐变，卡片透过去全是一个色。
   改：ReadTheme.pageBackground() 玻璃时返回多色粉彩斜渐变
   （桃粉 #FBE7DF -> 淡紫 #F6E3F2 -> 薄荷 #E3F2E8 -> 淡蓝 #DDEAF6，
   左上到右下），卡片透过去颜色有变化才像玻璃。
   关了还是原来的纯色 BG。
2. 高光太弱：以前两段 85% -> 55%，基本看不出来。
   改：ReadUi.glassCardBackground() 三段渐变
   （顶 95% 白 -> 中 70% -> 底 55%），顶上那道亮带看得出来；
   ReadTheme 加 glassMidColor()（70% 白）。
   mixColor() 没人用了，删掉。
3. 没有阴影、没有厚度：卡片平贴在底上。
   改：ReadUi 加 cardShadow()（玻璃开时 elevation 6dp，关时清 0，
   ListView 行复用也要清）；7 处卡片都调它：
   书行（ReadBookAdapter）、详情卡、发现行、书源行、导入卡、
   书架搜索框、搜索页搜索框。

测试：书架点“玻璃：开”→ 底是粉彩斜渐变，卡片顶上有亮带，
卡片浮起来带一点投影，透过去颜色有变化；点“玻璃：关”→
全回深色纯底、无投影。
