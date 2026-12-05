STT AI纠错 + SRT导出（WebMonkey Media3，基于 f8a743f 去空格版）

功能：
1. AI纠错：听书时一句定稿后，自动发给 Agnes（OpenAI 兼容接口）改错字，
   改好就把屏幕上那行换成改好的句子。上一句当上下文，纠错更准。
   接口失败/超时就留原文，不影响显示。
2. SRT导出：把本集定稿的句子（纠错后的文本）按时间戳写成 .srt，存到下载目录，
   文件名：stt_<集名>_<时间戳>.srt。

设置（播放器 ⚙，只在纯音频时出现）：
- AI纠错：开/关（默认关；存在手机本地，下次打开还在）
- AI地址：默认 https://apihub.agnes-ai.com/v1（点进去可改）
- AI Key：点进去填你的 key（列表只显示“已设置/未设置”，不回显 key）
- AI模型：默认 agnes-3.0-flash（点进去可改）
- 导出SRT字幕：点一下就导出本集已识别的句子

使用：
1. 先在“AI Key”里填 key，再开“AI纠错”。
2. 打开听书，⚙ 里开“语音转文字”，句子定稿后 1-2 秒会看到错字被改过来。
3. 听完点“导出SRT字幕”，文件在下载目录。

注意：
- key 只存在你手机本地（spider_ui），不写进代码、不进仓库。
- 免费版有请求频率限制，纠错失败就留原文，日志见 Download/spider-debug.txt。
- SRT 时间戳是播放位置：开始=这句第一个字出现时的位置，结束=定稿时的位置。

打补丁（按老张模板）：
cd ~/webmonkey-media3
unzip -o ~/storage/downloads/media3-stt-ai.zip
git apply media3-stt-ai.patch
git add -A
git commit -m "feat: STT AI纠错+SRT导出"
git push origin reading-integration
