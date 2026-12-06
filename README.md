# AI 按歌词匹配意境背景 (Media3 仓库，基线 b957c5e)

## 功能
音乐播放器（纯音频+歌词浮层）原来有 5 种意境背景，10 秒轮换一次。
这个补丁：
- 再加 5 种意境，共 10 种：0 秋叶细雨、1 海洋、2 飞鸟暮空、3 荷塘、
  4 水波潋滟、5 雪夜、6 落日、7 星空、8 竹林、9 草原。
- 一首歌的歌词加载后，把歌词前 800 字发给 Agnes AI，让它从这 10 种里
  选一个最贴合歌词情感的，只返回意境名；整首歌就锁定用那个意境做
  动画背景，不再 10 秒轮换。

## 改动（1 个文件：SpiderMpvPlayerActivity.java，354 行新增）
### LyricsBgView（意境背景 View）
- `THEME_COUNT` 5→10；`THEME_GRADIENTS` 加 5 组渐变底色；
  新增 `THEME_NAMES`（10 个意境名，AI 匹配用）。
- 新增 5 种画法（复用已有 helper，不每帧分配对象）：
  雪夜=雪花慢飘；落日=落日圆盘三层晕+底部暖色霞光正弦线；
  星空=星星闪烁+每 7 秒一颗流星；竹林=竹竿摇摆+顶端竹叶；
  草原=底部绿色正弦线草浪+云慢漂（复用飞鸟的云）。
- 锁定机制：`setLockedTheme(int)` / `clearLockedTheme()` /
  `isThemeLocked()`；锁定时 `nextTheme()` 直接返回，10 秒轮换跳过；
  解锁后恢复轮换。

### Activity（AI 匹配）
- 新增 `requestMoodMatch()`：歌词加载后（`refreshLyricsOverlay` 里
  有真歌词时）调一次 Agnes `POST {base}/chat/completions`（写法照
  `sttCorrectAsync`），prompt 列出 10 个意境名、要求只返回意境名。
  回来用 `contains` 匹配意境名（容错：AI 可能带标点/多余字），
  匹配到就 `lyricsBg.setLockedTheme(idx)`，并记日志
  `mood locked theme=N (名字)`。
- 设置复用 STT 那套（`sttAiBaseUrl` / `sttAiKey` / `sttAiModel`，
  存在 SharedPreferences "spider_ui"），不新增设置项；Key 为空就不调。
  AI 纠错开关（`sttAiEnabled`）不管这个功能，只看 Key 有没有。
- 防重复/防串歌：`moodMatchKey`（当前歌的 epUrl/currentPlayUrl）
  一首歌只调一次 AI；AI 回来时对不上当前歌就丢掉。
- 切歌/切集：`hideLyricsOverlay` 里清掉锁定和匹配（恢复轮换），
  等新歌词来了再重新匹配。
- STT 模式：不锁定、保持 10 秒轮换（原来 STT 就是轮换的）；匹配结果
  留着，关掉 STT 回到歌词时直接重新锁上，不用重调 AI。
- 没歌词（古诗词滚动）时不调 AI，保持轮换。

## 回退行为（AI 失败时）
以下情况都保持现在 10 秒轮换不变，不弹错、不黑屏：
- 没设 AI Key；AI 返回非 200（如 429）或网络异常；AI 返回的文本里
  没有 10 个意境名中的任何一个；歌词为空；STT 模式；古诗词模式。

## 验证
- 补丁在 b957c5e 的全新克隆上 `git apply --check` 通过，再实际
  `git apply` 通过。
- 大括号/小括号平衡。
- javac 检查：改动行零报错（其余报错是沙盒缺 Media3/mpv/okhttp、
  sherpa-onnx 等库的老问题，与本次改动无关）。
- Key 没有写进代码或 patch，只从设置里读。

## 测试
1. 先在 ⚙ 设置里确认 AI Key 已设置（AI地址/AI模型默认即可）。
2. 进音乐播放器放一首带歌词的歌，等 2~3 秒，看日志：
   `mood locked theme=N (名字)` —— 出现就是 AI 挑中并锁住了，
   背景停在那个意境不再轮换；看一眼意境和歌词情绪配不配。
3. 切下一首：背景先恢复轮换，几秒后重新锁定（新日志行）。
4. 把 AI Key 清空再放一首歌：不锁定，一直 10 秒轮换（日志里没有
   mood locked，也没有报错弹窗）。
5. 没歌词的歌（古诗词滚动）：不锁定，一直轮换。
6. 开 STT 再关掉：STT 时轮换，关掉后回到歌词时重新锁上（不用重调 AI）。
