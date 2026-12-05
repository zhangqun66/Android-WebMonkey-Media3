# STT 边读边出 + 当前行不超宽 (Media3 仓库，基线 f1763f1 = 换行那版)

## 症状
1. 字要等 VAD 一段结束才蹦出来，读到什么不能马上写在字幕上。
2. 中间当前行放大 1.3 倍，字宽超出屏幕，换行也兜不住，字从两边被切掉。

## 根因
1. SenseVoice 是非流式模型：VAD 一段结束（0.7 秒静音或 15 秒上限）才送去
   解码，解完才发 final；`onSttPartial` 接口早就在 Activity 里接好了，
   但引擎从来没调过它。
2. `setLrcLineActive` 把当前行 scale 1.3 倍，TextView 布局宽不变，画出来的
   字宽是 1.3 倍，从两边溢出屏幕。

## 改动（2 个文件）
1. `SpiderSenseVoice.java`——半句快照：
   - 识别线程把喂给 VAD 的 PCM 也攒一份（partialBuf）。
   - 每 2.5 秒、攒够 1.5 秒音频、解码队列不忙（<2 个任务）时，把最近 4 秒
     音频快照送去解码，发 `onSttPartial`，字边读边出。
   - 解码队列改成 `DecodeTask`（带 partial/final 标记），解码线程分开发
     partial 和 final。
   - VAD 定稿段出来时清掉快照缓冲，重新攒下一段；start/stop 也清。
   - Activity 的 `onSttPartial` 本来就接好了：半句更新同一行，定稿替换它。
2. `SpiderMpvPlayerActivity.setLrcLineActive`：STT 模式下当前行不放大
   （1.0 倍），白+加粗+粉光已经够显眼；歌词模式仍用 1.3 倍卡拉 OK 放大。

## 验证
- 补丁在 f1763f1（用户推的换行版）的全新克隆上 `git apply --check` 通过。
- javac 检查：改动处零报错；其余报错是沙盒缺 Android SDK / Media3 /
  mpv / okhttp / catvod 依赖，旧代码也一样，与本次改动无关。
- 注意：半句是快照解出来的 provisional 文本（可能和定稿略有出入），
  定稿一到就替换成准的。半句只上屏，不进 SRT（SRT 还是定稿）。

## 测试
装好后进听书点开 STT：字应该 2–3 秒一跳地往外冒，不用等一段说完；
当前行不再从两边切掉，整句都在屏宽内换行显示。看日志应有
`stt partial ...ms` 的行，定稿仍是 `stt final ...ms`。
