# STT 半句卡住重复解修复 (Media3 仓库，基线 9ac8273)

## 症状
日志 09:32–09:36：同一句“感觉到压力山大只能连连摆手”重复解了 3 分多钟，
解一次从 2 秒涨到 9 秒。音频停了（暂停/没新 PCM），半句快照缓冲没变，
还在每 2.5 秒重复解同一段，白白烧 CPU，越解越慢。

## 根因
`maybePartialDecode` 只看时间到了没，不看缓冲长了没。音频停了以后缓冲
不再长，但每 2.5 秒还是把同一段快照送去解，解同一段音频几十次。

## 改动（1 个文件：SpiderSenseVoice.java）
- 加 `lastPartialBufSamples`：记上次发半句时缓冲里有多少采样。
- `maybePartialDecode` 里：缓冲没长（`partialBufSamples <= lastPartialBufSamples`）
  就跳过，不重解。发半句时更新这个值。
- 缓冲清掉时（start/stop/定稿段出来）把这个值归零。

## 验证
- 补丁在 9ac8273 的全新克隆上 `git apply --check` 通过。
- javac 检查：SpiderSenseVoice.java 零报错；其余报错是沙盒缺 Android SDK
  （API 29 的 MediaStore 等），与本次改动无关。

## 测试
装好后暂停听书：半句不再重复解同一句，日志里不会再出现同一句几十次；
正常播放时半句还是 2.5 秒一跳地往外冒。
