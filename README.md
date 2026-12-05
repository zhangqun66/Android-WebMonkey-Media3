# SenseVoice 加载模型 native 闪退修复 (Media3 仓库，基线 617ef64)

## 症状
点开 STT 约 1 秒后进程重开。同步日志证实可用内存 2980MB（不是 OOM），
线程降到 1 也没用，崩在 `new OfflineRecognizer(...)` 里面，是 native 崩。

## 根因
`new OfflineRecognizer(appContext.getAssets(), rc)` 和
`new Vad(appContext.getAssets(), vc)` 传了真的 AssetManager。
sherpa-onnx 的这两个构造方法是 Kotlin 写的，AssetManager 参数可空、
默认就是 null；参考实现 fcitx5-sensevoice 只传 config（AssetManager
省略即 null），并显式设 `provider = "cpu"`。传真 AssetManager +
绝对路径文件时，native 层拿 AssetManager 去开文件路径就崩。
（用 javap 对过真 AAR 的 classes.jar 确认过构造方法和 setProvider 都存在。）

## 改动（1 个文件：SpiderSenseVoice.java）
- `new OfflineRecognizer(appContext.getAssets(), rc)` → `new OfflineRecognizer(null, rc)`
- `new Vad(appContext.getAssets(), vc)` → `new Vad(null, vc)`
- `mc.setProvider("cpu")`、`vc.setProvider("cpu")`（对齐参考实现）
- 线程保持 1，同步日志（memAvail）保留不动。

## 验证
- 补丁在 617ef64 的全新克隆上 `git apply --check` 通过。
- javac 检查：改动处（175-212 行）零报错；其余报错是沙盒缺 Android
  SDK（API 29 的 MediaStore 等），与本次改动无关。
- 另用 javap 核对过 sherpa-onnx v1.13.6 真 AAR：OfflineRecognizer /
  Vad 的 AssetManager 参数可空，OfflineModelConfig / VadModelConfig
  都有 setProvider。

## 测试
装好后进听书点开 STT，应该直接开始逐句出字（不再重启）。
如果还重启，把带 `memAvail=` / `recognizer loaded` 的最后几行发过来。
