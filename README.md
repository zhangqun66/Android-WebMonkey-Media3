# AI 纠错只改 SRT、不动屏幕 + 识别线程提速 (Media3 仓库，基线 831f7c8)

## 改动 1：AI 纠错不再后台改屏幕输出
以前：一句定稿先显示原文，几秒后 AI 回来把屏幕上那行换成纠错后的版本
（`lrcLineViews.setText`），字在眼前变来变去。
现在：`sttCorrectAsync` 回来只改 SRT 条目（`sttSrtEntries`），屏幕上那行
永远不动。屏幕只显示 SenseVoice 原文一次；导出的 .srt 还是纠错后的版本。
日志改成 `stt ai fixed (srt only): ...`。

## 改动 2：识别线程 1 → 4，解码提速
日志里解一句要 0.7–3.5 秒（1 线程跑满才跟得上实时，用户说“还是感觉卡住了”）。
加载闪退是 AssetManager 的问题（已改传 null），不是线程数，所以解码线程
可以加回 4。VAD 保持 1 线程（轻量，不是瓶颈）。
（骁龙 680 是 8 核，4 线程解码没问题；模型已加载，权重是共享的。）

## 验证
- 补丁在 831f7c8 的全新克隆上 `git apply --check` 通过。
- javac 检查：改动处（sttCorrectAsync、加载块）零报错；其余报错是沙盒缺
  Android SDK / Media3 / mpv / okhttp 依赖，旧代码也一样，与本次改动无关。

## 测试
装好后进听书点开 STT：
- 屏幕上的字出现后不再变来变去；导出 SRT 时里面是纠错后的版本。
- `stt final ...ms` 的毫秒数应该比以前小（4 线程解码），字跟得更紧。
  如果还卡，把带 `stt final ...ms` 的几行发过来。
