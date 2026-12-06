media3-read-glass.patch (基线 reading-integration 501d1fd = v51, 4 个文件, +99/-11)
阅读区玻璃效果 + 开关（默认关，不满意随时切回）

开关在哪：进一本小说 -> 点设置（⚙ 或底栏“设置”）-> 最下面
“玻璃效果”开/关。默认关，样子和现在一模一样；打开立即变玻璃，
再关回来就是原来样子，不用重装。

玻璃做在哪：
- 外围页（书架 / 搜索 / 详情 / 书源 / 发现）：卡片、输入框、弹窗
  换成玻璃卡片（半透明底 + 亮色描边 + 20dp 大圆角 + 顶部高光）。
  书架在 onResume 时重刷，开关切完回书架就生效。
- 阅读器浮层：顶栏、底栏、目录抽屉、TTS 面板、设置面板换成玻璃底。
  正文区（纸）不动，字还是清楚的。
- 没做真模糊（RenderEffect 会连面板里的字一起模糊），毛玻璃感靠
  半透明底；划词翻译小弹窗这次没动。

实现：
- ReadStore 加 glassEffect 开关（SharedPreferences "reading"，阅读区共用）。
- ReadTheme 加 GLASS 标志 + 玻璃色（跟着主题字色走：字白则白玻璃，
  字黑则黑玻璃），refresh() 时从 ReadStore 读。
- ReadUi.cardBackground / inputBackground / roundDialogWindow 玻璃时
  返回玻璃卡片，关时原样。
- NovelUiManager：glassBg / glassTopBg 两个 helper；applyChromeTheme()
  玻璃时换玻璃底；打开阅读器建完 chrome 后补调一次 applyChromeTheme()；
  设置弹窗加“玻璃效果”开关行。

测试：打开关 → 和原来一样；打开 → 书架卡片、阅读器顶栏底栏目录都变
玻璃半透明；再关 → 全回来。
