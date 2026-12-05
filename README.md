# SenseVoice 开 STT 就重启修复 (Media3 仓库，基线 fa29fee)

## 症状
点开“语音转文字”后约 1 秒，整个应用进程重开（python prestart、
verify 从头跑）。两次都一样（07:42、08:04）。没有 Download/crash.txt，
说明不是 Java 层闪退，是 native 崩或系统因内存不足杀掉进程。
模型文件本身没问题（07:42 下完后大小 + SHA-256 校验通过了才继续）。

## 崩点
`SpiderSenseVoice.prepareAsync()` 里 `new OfflineRecognizer(...)`
加载 237MB 模型那一步。07:42 那次“正在加载 SenseVoice 模型…”
打出来之后就重开，`postReady` 从没到过；08:04 那次连这行都没落盘，
因为 SpiderLog 是异步写（最多 1 秒写一次），进程被杀时最后几行丢了。

## 改动（2 个文件）
1. `spider/SpiderSenseVoice.java`
   - 推理线程 `setNumThreads(4)` → `1`：省内存。SenseVoice 解码很快，
     1 线程逐句解也远快于实时。
   - 加载前后同步记日志并立刻落盘：
     `loading recognizer memAvail=xxxMB` → `recognizer loaded` →
     `vad loaded`。再崩也能看到死在哪、还剩多少内存。
   - 新增 `availMemMB()`（ActivityManager 拿系统可用内存）。
2. `spider/SpiderLog.java`
   - 新增 `flushSync()`（把 pending 日志立刻写进文件，不等后台写线程）
     和 `logSync(msg)`（记一行并立刻落盘）。

## 验证
- 补丁在 fa29fee 的全新克隆上 `git apply --check` 通过。
- javac 检查：改动的三段（flushSync/logSync、availMemMB、加载块）
  零报错；其余报错是沙盒缺 Android SDK（API 29 的 MediaStore 等），
  与本次改动无关。

## 测试
装好后进听书点开 STT：
- 如果识别开始逐句出字，说明就是内存/线程问题，修好了。
- 如果还是重启，把 spider-debug.txt 里带 `memAvail=` 的最后几行发过来：
  能看到死在 recognizer 还是 vad、当时还剩多少内存，再往下查。
