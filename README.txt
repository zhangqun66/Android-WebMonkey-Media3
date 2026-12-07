media3-tts-npe.patch (基线 reading-integration ffa6035 = 嗅探 v52, 1 个文件 NovelUiManager.java, +6)
小说朗读 TTS 空指针崩溃修复

崩溃（2026-12-07 16:56:22）：
java.lang.NullPointerException: Attempt to invoke virtual method
'int android.speech.tts.TextToSpeech.setLanguage(java.util.Locale)'
on a null object reference
at NovelUiManager.lambda$initTTS$... (NovelUiManager.java:1350)

根因（时序竞态，不是引擎问题）：
- initTTS() 里 new TextToSpeech(act, ttsListener) 是异步绑定 TTS 服务，
  onInit 回调要过一会儿才到（主线程）。
- 用户在这之前关掉阅读器 → closeReader() → shutdownTTS()
  把 tts 字段置空（NovelUiManager.java:1555）。
- 迟到的 onInit 回调跑起来：tts.getVoices() 那下抛的空指针被
  try-catch 吞掉了，voiceOk 保持 false，走到 1350 行的
  tts.setLanguage(Locale.CHINA)（在 try-catch 外面）就崩了。

修复（只加 6 行，NovelUiManager.java 的 onInit 回调开头）：
  if (tts == null) return;
onInit 和 shutdownTTS 都在主线程跑，回调开头判一次空就够了，
中间不会再被置空。TTS 已经释放了，回调直接返回，什么都不做。

测试：打开小说 → 马上关掉阅读器（TTS 还没初始化完就退出），
反复几次，不应再崩；正常打开小说朗读不受影响。
