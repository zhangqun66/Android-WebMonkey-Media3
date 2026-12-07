media3-read-glass-strong.patch (基线 reading-integration a55c34e = 粉彩底+亮带+投影, 2 个文件, +16/-13)
玻璃加重：卡片更透、底色更浓、阴影更重

上一版的问题（用户 16:03 截图）：卡片还是像实心白卡片。
原因：卡片顶部 95% 白、整张偏白，透不出底色；背景粉彩太淡，
透过去也没颜色；阴影 6dp 太轻。

这版只改数值，不动结构：
- 卡片四段渐变（ReadUi.glassCardBackground）：
  95% -> 88%（上三分之一亮带）-> 60% -> 45%（下半截最透）。
  以前是 95% -> 70% -> 55%，整张偏白。
  ReadTheme：glassMidColor 70% -> 88%，glassCardColor 55% -> 60%，
  新加 glassLowColor 45%（最下端）。
- 背景粉彩加浓（ReadTheme.pageBackground）：
  桃粉 #FAD9C8 -> 粉 #F2CDE8 -> 薄荷 #C8EED8 -> 蓝 #C2D9F2。
  以前那组太淡（#FBE7DF / #F6E3F2 / #E3F2E8 / #DDEAF6），
  透过去看不出颜色。
- 阴影 6dp -> 8dp（ReadUi.cardShadow）。

测试：书架点“玻璃：开”→ 卡片上亮、下半截透出粉彩（上面偏粉、
下面偏蓝绿），卡片浮起来投影更明显；点“玻璃：关”→ 全回深色。
要是觉得透得过了、字有点飘，跟我说一声，往回拧一点就行。
