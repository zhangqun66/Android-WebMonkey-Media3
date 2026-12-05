# 听书语音转文字：Vosk 换成 sherpa-onnx + SenseVoice

## 这是干嘛的

把原来 Vosk 小模型（42MB，识别率低、字和字之间带空格）换成阿里 SenseVoice
（sherpa-onnx 离线推理，中文准得多，支持粤语，自动加标点）。模型 237MB，
首次用时下载一次、缓存，之后全程离线。sherpa-onnx 是 Apache-2.0 开源库，
没有 license 绑定（百度输入法那条路走不通就是卡在 license 绑包名）。

## 怎么用（按你的模板，一行一行敲）

```
cd ~/webmonkey-media3
unzip -o ~/storage/downloads/media3-stt-sensevoice.zip
git apply media3-stt-sensevoice.patch
git add -A
git commit -m "STT换SenseVoice"
git push origin reading-integration
```

基线：远程 dd94b32（STT 200ms 攒批那版）。patch 在全新克隆上 `git apply --check`
通过；新引擎用真 sherpa-onnx + 真 Media3 类 javac 全编译通过，零错误。

## 改了什么

- 新增 `SpiderSenseVoice.java`：新引擎，接口和原来 SpiderStt 一模一样
  （Listener、prepareAsync/start/stop/release、feedPcmRaw、Tap 分流器），
  所以 Activity 只改了换名 + 一处 SRT 时间。
- 删掉 `SpiderStt.java`（Vosk 不用了）。
- `SpiderMpvPlayerActivity.java`：SpiderStt 改名 SpiderSenseVoice；
  onSttFinal 里 SRT 开始时间改成用本句时长反推（下面说）。
- `WebMonkey/build.gradle`：删 Vosk 依赖，加
  `com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v1.13.6`。
- 根 `build.gradle`：allprojects 里加 JitPack 仓库（sherpa-onnx 只在 JitPack 上）。

## 模型下载（首次开语音转文字时）

一次下三个文件，共约 238MB，WiFi 下几分钟。状态栏会显示进度：

| 文件 | 大小 | 来源 |
|---|---|---|
| model.int8.onnx | 237,115,547 字节 | HuggingFace csukuangfj 直链 |
| tokens.txt | 315,894 字节 | HuggingFace csukuangfj 直链 |
| silero_vad.onnx | 643,854 字节 | GitHub k2-fsa/sherpa-onnx releases |

下完校验大小 + SHA-256，不对就删掉重下。存到应用 filesDir
`sensevoice-zh-en-ja-ko-yue-int8-2025-09-09/`，以后不再下载。

注意：没用 GitHub 的 tar.bz2——Android 自带 zip 但没有 bzip2，解不开
tar.bz2，所以三个文件是单个下的（和 tar.bz2 里是同一个文件）。

## 字是怎么出来的（和原来不一样的地方）

- **一句一句出，不是逐字出。**SenseVoice 是非流式模型：Silero VAD 先按
  静音断句（约 700ms 静音收一句），每句整句解码，定稿后整句显示。
  听书是连续独白，一句接一句滚动，体验和原来差不多，只是没有逐字
  冒字的过程。
- 识别准了就不用 AI 纠错顶着了，但 **AI 纠错和 SRT 导出都还在**，
  照常吃 final 句子，不用改设置。SRT 的开始时间：原来靠第一个 partial
  到达时的位置，现在没有 partial 了，改成用本句时长反推
  （开始 = 定稿位置 − 本句时长），导出时间轴照样对得上。
- VAD 参数照 fcitx5-sensevoice：阈值 0.5，静音 0.7 秒收句，
  最短 0.25 秒才算一句，一句最长 30 秒。识别 4 线程。
- 200ms 攒批的速度修复保留了（喂 VAD 不攒也不会卡，但队列满了还是
  丢最旧的，不一把全清）。
- 模型识别出 `<|zh|><|NEUTRAL|>` 这类标记时代码会去掉，只留正文。

## 测试步骤

1. 应用 patch，push，装新 APK。
2. 打开一本有声书，点 ⚙，开“语音转文字”。
3. 第一次会显示“正在下载 SenseVoice 模型（237MB）…”，等下完
   （状态栏报 MB 进度），然后显示“正在加载 SenseVoice 模型…”。
4. 开始播放：句子应该一句一句滚动出来，标点齐全，错字明显比 Vosk 少。
5. 开 AI 纠错再播一会儿，点“导出SRT字幕”，到 Download 里看
   `stt_<书名>_<时间>.srt`，时间轴应该对得上。

## 万一有问题

- 下载卡住/失败：看状态栏提示，换 WiFi 重试；已下好的文件不删，
  只重下没下完的那个。
- 句子出不来：先确认是不是 Media3 播放（听书默认就是 Media3）；
  mpv 那路取不到 PCM，STT 本来就不走 mpv。
- 模型文件占 237MB，手机空间不够会下载失败。
