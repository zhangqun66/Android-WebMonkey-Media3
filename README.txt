media3-read-glass-bg.patch (基线 reading-integration f6f3a0d = 玻璃 v2, 6 个文件, +23/-5)
玻璃加渐变底：卡片透出渐变才像毛玻璃

上一版的问题：页面底是纯色，半透明卡片后面没东西可透，
看着像浅色圆角卡片，不像玻璃。

这版：
- ReadTheme 加 pageBackground()：玻璃开时返回柔和竖渐变
  （顶部往 BG 里掺 22% 主色，到底部回到 BG），关时还是原来的纯色 BG。
  渐变跟着主题走：默认深色是 #063920 -> #080808；
  你的深青主题是 #095033 -> #0b2620。
  mixColor() 是两色按比例混，0.22 这个数改一行就能调深浅。
- 5 个外围页的 root 底全换成它：书架、搜索、详情、书源、发现
  （ReadingHomeActivity / ReadingSearchActivity /
  ReadingDetailActivity / ReadingSourceActivity /
  ReadingExploreActivity 各 1 行）。
- 玻璃关的时候和原来一模一样；开关还是书架上那个“玻璃：开/关”。

测试：书架点“玻璃：开”→ 页面底从上往下微微变深带一点绿，
卡片上下颜色不一样，透出渐变就是毛玻璃的感觉了；
点“玻璃：关”→ 全回纯色。
