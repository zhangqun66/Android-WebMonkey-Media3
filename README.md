# STT 字“停了堆一起出”修复 (Media3 仓库，基线 95e31c6)

## 症状
AssetManager 修复后模型能加载、字也出来了，但字不是跟着声音一句一句出，
而是停一会、然后好几句一起冒出来——和最开始 Vosk 那会“识别来不及”一样。

## 根因
SenseVoice 解一句要几百毫秒，`decodeVadSegments()` 是在识别线程里同步解的。
解的时候识别线程被堵住，PCM 在 pcmQueue 里越攒越多；解完一次吐好几句。
VAD 断句本身没问题（字能出来），是解码把识别线程拖住了。

## 改动（1 个文件：SpiderSenseVoice.java）
- 新增解码队列 `decodeQueue` + 解码线程 `spider-stt-decode`。
- `decodeVadSegments()` 不再直接解，只把断好的句子推进解码队列
  （队列超过 10 句丢最旧的，别越攒越多）。
- `decodeLoop()` 在解码线程里取句子、调 SenseVoice 解、发 final。
  识别线程只管喂 VAD 断句，一直跟得上实时音频。
- `start()` 起解码线程，`stop()` 等它把队列里剩下的解完再收
  （join 2 秒）。
- 日志里 `stt final` 现在带解码耗时（`xxxms`），能看出解一句要多久；
  解出来是空的会记 `stt decode empty xxxms samples=...`。

## 验证
- 补丁在 95e31c6 的全新克隆上 `git apply --check` 通过。
- javac 检查：改动处零报错；其余报错是沙盒缺 Android SDK
  （API 29 的 MediaStore 等），与本次改动无关。

## 测试
装好后进听书点开 STT，字应该一句一句跟着声音出，不再停了堆一起。
如果还觉得慢，把带 `stt final ...ms` 的几行发过来，看解一句到底要多少毫秒。
