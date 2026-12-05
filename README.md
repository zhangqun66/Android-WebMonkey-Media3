# STT AI 纠错也换屏幕定稿行（带标点）(Media3 仓库，基线 8c39c52)

## 背景
模型本身不出标点（ITN 模型配置和 stream 级 setOption 都试过，raw 里还是没有）。
屏幕上要标点，只能用 AI 纠错的结果。用户已同意：定稿行 AI 回来就换一次。

## 改动（1 个文件：SpiderMpvPlayerActivity.java，6 行）
`sttCorrectAsync` 的 UI 回调里，AI 纠错回来后：
- SRT 条目换成纠错后的文本（原来就这样）；
- 屏幕上那行（lineIdx，onSttFinal 传进来的行号）也换成纠错后的文本。
护栏不变：只在那句还是原文时才换（SRT 条目和屏幕那行都还是 raw 才换），
用户切集/清屏后不乱改。日志行改成 `stt ai fixed: ...`（不再是 srt only）。

## 验证
- 补丁在 8c39c52（ITN 版）的全新克隆上 `git apply --check` 通过。
- javac 检查：改动行（3179–3192）零报错；其余报错是沙盒缺 Media3/mpv/
  okhttp 等库（老问题），与本次改动无关。

## 测试
装好后进听书点开 STT（AI纠错要开着，Key 已设）：
- 定稿那行先出原文，几秒后换成带标点的版本（日志 `stt ai fixed: ...`）。
- 半句还是边读边出，不受影响。
