# STT 让模型出标点：每个解码 stream 显式开 use_itn (Media3 仓库，基线 9ac8822)

## 症状
`stt raw [...]` 证实模型原样输出就没有标点，不是我们程序吃的。
模型配置里 `useInverseTextNormalization(true)` 是开了的，但没起作用。

## 根因
新版 sherpa-onnx 的 use_itn 是从每个 `OfflineStream` 的 option 读的
（`GetOptionInt("use_itn", model_default)`），模型配置只是默认值，
不一定接得上。用 javap 对过真 AAR（sherpa-onnx v1.13.6）：
`OfflineStream` 确实有 `setOption(String, String)` / `getOption(String)`。

## 改动（1 个文件：SpiderSenseVoice.java，4 行）
`decodeSamples` 里建 stream 后显式开：
`stream.setOption("use_itn", "1")`（值是 "1"，GetOptionInt 读整数）。
每次解码（半句快照和定稿）都走这里，所以都生效。

## 验证
- 补丁在 9ac8822（guard 版）的全新克隆上 `git apply --check` 通过。
- javac 检查：改动处零报错（stub 已按真 AAR 补上 setOption/getOption）；
  其余报错是沙盒缺 Android SDK（API 29 的 MediaStore 等），与本次改动无关。
- 注意：这是第一次试 stream 级 ITN，手机上能不能出标点要看日志验证。
  如果 raw 里还是没标点，说明这条路也不通，再想别的办法。

## 测试
装好后进听书点开 STT，看日志里 `stt raw [...]` 方括号里有没有逗号句号：
- 有了 → ITN 通了，屏幕上的字就带标点了。
- 还是没有 → 把几行 raw 日志发回来，我再查。
