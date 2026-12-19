package com.github.warren_bank.webmonkey.spider;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.SpeechSegment;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 听书语音转文字：离线 SenseVoice 中文模型（sherpa-onnx），实时把 Media3 播的声音转成文字。
 * 替代原来的 Vosk 小模型：SenseVoice 是阿里开源的 Transformer 模型，中文准得多，
 * 支持粤语，自动加标点；sherpa-onnx 是开源推理库（Apache-2.0），没有 license 绑定。
 *
 * 流程：Media3 的 Tap 分流 PCM -> 转 16k 单声道 float -> Silero VAD 按静音断句
 * （约 700ms 静音收一句）-> 每句调 SenseVoice 离线解码 -> 定稿回调到主线程，
 * 界面拿去滚动显示。SenseVoice 是非流式模型，没有逐字 partial，字是一句一句出
 * （onSttPartial 不回调，只回调 onSttFinal）；AI 纠错和 SRT 导出都只吃 final，
 * 所以不受影响。SRT 的开始时间用本句时长反推（见 getLastSegmentDurationMs）。
 *
 * 模型 237MB，首次用时下载一次、缓存，之后全程离线。模型文件是单个下的
 * （HuggingFace 直链），没用 GitHub 的 tar.bz2——Android 自带 zip 但没有
 * bzip2，解不开 tar.bz2。mpv 那路取不到 PCM，所以只走 Media3（默认播放器），
 * 听书默认就是 Media3。
 */
public class SpiderSenseVoice {
    public interface Listener {
        void onSttReady();              // 模型就绪，可以开始识别
        void onSttPartial(String text); // 半句（还在变）：当前这段的快照，2.5 秒发一次
        void onSttFinal(String text);   // 一句定稿
        void onSttStatus(String msg);   // 状态（下载进度/出错）
    }

    // 模型文件：HuggingFace 直链（和 GitHub tar.bz2 里是同一个文件）。
    public static final String MODEL_URL = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/resolve/main/model.int8.onnx";
    public static final String TOKENS_URL = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/resolve/main/tokens.txt";
    public static final String VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx";
    public static final String MODEL_DIR_NAME = "sensevoice-zh-en-ja-ko-yue-int8-2025-09-09";
    public static final int SAMPLE_RATE = 16000;

    // 模型文件大小 + SHA-256（2026-12-06 核对过，下完校验用）。
    public static final long MODEL_SIZE = 237115547L;
    public static final String MODEL_SHA256 = "12ca1a2ae7ecf3e0019ef2822307ee0b5cadc9196569e379b4c4026f8205276d";
    public static final long TOKENS_SIZE = 315894L;
    public static final String TOKENS_SHA256 = "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc";
    public static final long VAD_SIZE = 643854L;
    public static final String VAD_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6";

    // VAD 参数（照 fcitx5-sensevoice）：512 采样一帧，静音 700ms 收一句，
    // 最短 0.25 秒才算一句话，一句最长 15 秒（长独白不断句也照常解；原来 30 秒，
    // 一大段攒一起解要 7 秒多，字还堆成一行）。
    private static final float VAD_THRESHOLD = 0.5f;
    private static final float VAD_MIN_SILENCE_S = 0.7f;
    private static final float VAD_MIN_SPEECH_S = 0.25f;
    private static final int VAD_WINDOW_SIZE = 512;
    private static final float VAD_MAX_SPEECH_S = 15.0f;

    private final Context appContext;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean preparing = false;
    private volatile boolean prepared = false;
    private volatile boolean running = false;

    private OfflineRecognizer recognizer;
    private Vad vad;
    private Thread workerThread;

    // 原始 PCM 队列（音频线程放，识别线程取）。只存 byte[]，格式由 onAudioFormat 记。
    private final LinkedBlockingQueue<byte[]> pcmQueue = new LinkedBlockingQueue<byte[]>();
    private volatile int srcSampleRate = 0;
    private volatile int srcChannels = 0;
    private volatile int srcEncoding = 0;

    // 解码队列 + 解码线程：SenseVoice 解一句要几百毫秒，同步解会堵住识别线程，
    // PCM 在队列里越攒越多，字就“停了堆一起出”。解码挪到单独线程，识别线程只管
    // 喂 VAD 断句，VAD 一直跟得上实时音频；解码在另一个线程慢慢解。
    /** 解码任务：final 是一句定稿（VAD 断好的段），partial 是当前这段的快照（边读边出）。 */
    private static class DecodeTask {
        final float[] samples;
        final boolean partial;
        DecodeTask(float[] samples, boolean partial) {
            this.samples = samples;
            this.partial = partial;
        }
    }
    private final LinkedBlockingQueue<DecodeTask> decodeQueue = new LinkedBlockingQueue<DecodeTask>();
    private Thread decodeThread;
    private volatile boolean decoding = false;

    // 半句快照：识别线程把喂给 VAD 的 PCM 也攒一份，定时把当前这段的快照送去解码，
    // 字就边读边出，不用等 VAD 一段结束。定稿（VAD 段）出来时清掉，重新攒下一段。
    private final List<float[]> partialBuf = new ArrayList<float[]>();
    private int partialBufSamples = 0;
    private long lastPartialMs = 0;
    private int lastPartialBufSamples = 0; // 上次发半句时缓冲里有多少采样，没长就不重解
    // 半句节流：最快 2.5 秒发一次，最少 1.5 秒音频才解，最多只解最近 4 秒，
    // 解码队列里已有 2 个任务就跳过，别堆起来。
    private static final long PARTIAL_INTERVAL_MS = 800;
    private static final int PARTIAL_MIN_SAMPLES = 12800;   // 0.8 秒 @16k
    private static final int PARTIAL_MAX_SAMPLES = 64000;   // 4 秒 @16k
    private static final int PARTIAL_QUEUE_LIMIT = 2;

    // 最近解完的一句时长（毫秒），给 SRT 反推开始时间用（没有 partial 时）。
    private volatile long lastSegmentDurationMs = 0;

    public SpiderSenseVoice(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    /** 最近解完的一句时长（毫秒）。SRT 导出时，没有 partial 就用它反推开始时间。 */
    public long getLastSegmentDurationMs() {
        return lastSegmentDurationMs;
    }

    /** 模型在不在（三个文件都下好、大小对得上）。 */
    public boolean isModelReady() {
        File dir = new File(appContext.getFilesDir(), MODEL_DIR_NAME);
        return new File(dir, "model.int8.onnx").length() == MODEL_SIZE
                && new File(dir, "tokens.txt").length() == TOKENS_SIZE
                && new File(dir, "silero_vad.onnx").length() == VAD_SIZE;
    }

    /** 系统当前可用内存（MB），加载模型前记进日志定位 OOM；拿不到返回 -1。 */
    private long availMemMB() {
        try {
            ActivityManager am = (ActivityManager) appContext.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.availMem / 1024 / 1024;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 模型是否已加载（能开始识别）。 */
    public boolean isPrepared() {
        return prepared && recognizer != null && vad != null;
    }

    /** 音频格式知不知道（采样率/声道都记下来了）。 */
    public boolean isFormatKnown() {
        return srcSampleRate > 0 && srcChannels > 0;
    }

    /** 异步准备模型（下载+校验+加载），好了回调 onSttReady。 */
    public void prepareAsync() {
        if (prepared || preparing) return;
        preparing = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    File modelDir = new File(appContext.getFilesDir(), MODEL_DIR_NAME);
                    File modelFile = new File(modelDir, "model.int8.onnx");
                    File tokensFile = new File(modelDir, "tokens.txt");
                    File vadFile = new File(modelDir, "silero_vad.onnx");
                    if (!isModelReady()) {
                        modelDir.mkdirs();
                        postStatus("正在下载 SenseVoice 模型（237MB）…");
                        if (!downloadFile(MODEL_URL, modelFile, MODEL_SIZE, MODEL_SHA256, 10 * 1024 * 1024)) {
                            postStatus("SenseVoice 模型下载失败，请检查网络后重试");
                            preparing = false;
                            return;
                        }
                        postStatus("正在下载 tokens…");
                        if (!downloadFile(TOKENS_URL, tokensFile, TOKENS_SIZE, TOKENS_SHA256, 0)) {
                            postStatus("tokens 下载失败，请检查网络后重试");
                            preparing = false;
                            return;
                        }
                        postStatus("正在下载 VAD 模型…");
                        if (!downloadFile(VAD_URL, vadFile, VAD_SIZE, VAD_SHA256, 0)) {
                            postStatus("VAD 模型下载失败，请检查网络后重试");
                            preparing = false;
                            return;
                        }
                    }
                    postStatus("正在加载 SenseVoice 模型…");
                    // 识别线程 4：解一句 0.7–3.5 秒（1 线程跑满才跟得上实时，
                    // 用户说“还是感觉卡住了”）。加载闪退是 AssetManager 的问题
                    // （已改传 null），不是线程数，解码用 4 线程提速。
                    // VAD 保持 1 线程（轻量，不是瓶颈）。
                    SpiderLog.logSync("native mpvplayer stt loading recognizer memAvail=" + availMemMB() + "MB");
                    OfflineSenseVoiceModelConfig sv = new OfflineSenseVoiceModelConfig();
                    sv.setModel(modelFile.getAbsolutePath());
                    sv.setLanguage("auto"); // 中英文自动识别：听书中文、英文广播都能转
                    sv.setUseInverseTextNormalization(true);
                    OfflineModelConfig mc = new OfflineModelConfig();
                    mc.setSenseVoice(sv);
                    mc.setTokens(tokensFile.getAbsolutePath());
                    mc.setNumThreads(4);
                    mc.setProvider("cpu");
                    FeatureConfig fc = new FeatureConfig();
                    fc.setSampleRate(SAMPLE_RATE);
                    fc.setFeatureDim(80);
                    OfflineRecognizerConfig rc = new OfflineRecognizerConfig();
                    rc.setFeatConfig(fc);
                    rc.setModelConfig(mc);
                    rc.setDecodingMethod("greedy_search");
                    recognizer = new OfflineRecognizer(null, rc);
                    SpiderLog.logSync("native mpvplayer stt recognizer loaded memAvail=" + availMemMB() + "MB");
                    SileroVadModelConfig svc = new SileroVadModelConfig(
                            vadFile.getAbsolutePath(), VAD_THRESHOLD,
                            VAD_MIN_SILENCE_S, VAD_MIN_SPEECH_S,
                            VAD_WINDOW_SIZE, VAD_MAX_SPEECH_S);
                    VadModelConfig vc = new VadModelConfig();
                    vc.setSileroVadModelConfig(svc);
                    vc.setSampleRate(SAMPLE_RATE);
                    vc.setNumThreads(1);
                    vc.setProvider("cpu");
                    vad = new Vad(null, vc);
                    SpiderLog.logSync("native mpvplayer stt vad loaded memAvail=" + availMemMB() + "MB");
                    prepared = true;
                    preparing = false;
                    postReady();
                } catch (Throwable e) {
                    preparing = false;
                    postStatus("SenseVoice 加载失败：" + e.getMessage());
                    SpiderLog.log("native mpvplayer stt prepare fail " + e);
                }
            }
        }).start();
    }

    /** 开始识别。 */
    public void start() {
        if (!isPrepared() || running) return;
        running = true;
        pcmQueue.clear();
        decodeQueue.clear();
        synchronized (partialBuf) {
            partialBuf.clear();
            partialBufSamples = 0;
        }
        lastPartialMs = 0;
        lastPartialBufSamples = 0;
        lastSegmentDurationMs = 0;
        try { if (vad != null) vad.reset(); } catch (Throwable ignored) {}
        decoding = true;
        decodeThread = new Thread(new Runnable() {
            @Override public void run() {
                decodeLoop();
            }
        }, "spider-stt-decode");
        decodeThread.start();
        workerThread = new Thread(new Runnable() {
            @Override public void run() {
                sttLoop();
            }
        }, "spider-stt");
        workerThread.start();
        SpiderLog.log("native mpvplayer stt start");
    }

    /** 停止识别（保留模型，下次 start 接着用）。 */
    public void stop() {
        running = false;
        decoding = false;
        pcmQueue.clear();
        synchronized (partialBuf) {
            partialBuf.clear();
            partialBufSamples = 0;
        }
        lastPartialBufSamples = 0;
        if (workerThread != null) {
            try { workerThread.join(1000); } catch (Throwable ignored) {}
            workerThread = null;
        }
        if (decodeThread != null) {
            try { decodeThread.join(2000); } catch (Throwable ignored) {}
            decodeThread = null;
        }
        SpiderLog.log("native mpvplayer stt stop");
    }

    /** 彻底释放（退出播放页时）。 */
    public void release() {
        stop();
        try { if (vad != null) vad.release(); } catch (Throwable ignored) {}
        vad = null;
        try { if (recognizer != null) recognizer.release(); } catch (Throwable ignored) {}
        recognizer = null;
        prepared = false;
        preparing = false;
    }

    /** 音频格式变了：记下来，清掉旧格式的残音频。 */
    public void onAudioFormat(int sampleRateHz, int channelCount, int encoding) {
        if (sampleRateHz == srcSampleRate && channelCount == srcChannels
                && encoding == srcEncoding) return;
        srcSampleRate = sampleRateHz;
        srcChannels = channelCount;
        srcEncoding = encoding;
        pcmQueue.clear();
        SpiderLog.log("native mpvplayer stt format rate=" + sampleRateHz
                + " ch=" + channelCount + " enc=" + encoding);
    }

    /** 喂原始 PCM（音频线程调，只入队、不阻塞）。 */
    public void feedPcmRaw(byte[] data, int len) {
        if (!running || data == null || len <= 0) return;
        byte[] copy = Arrays.copyOf(data, len);
        // 队列太长就丢最旧的几块（识别跟不上时别越攒越多），别一把全清。
        while (pcmQueue.size() > 50) pcmQueue.poll();
        pcmQueue.offer(copy);
    }

    // ---- 识别线程：VAD 断句 -> 每句 SenseVoice 解码 -> 定稿 ----
    private void sttLoop() {
        Resampler resampler = null;
        int lastRate = 0;
        boolean firstPcmLogged = false;
        while (running) {
            byte[] chunk;
            try {
                chunk = pcmQueue.poll(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                continue;
            }
            // 没新音频（停顿/暂停）也把 VAD 里攒的句子吐出来，别一直攥着。
            if (chunk == null) {
                decodeVadSegments();
                maybePartialDecode();
                continue;
            }
            if (srcSampleRate <= 0 || srcChannels <= 0) continue;
            // 转 16k 单声道 short。单块出问题只跳过这一块，别杀掉整个线程。
            short[] mono;
            try {
                mono = toMono16(chunk, srcSampleRate, srcChannels, srcEncoding);
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer stt chunk fail " + e);
                continue;
            }
            if (mono == null || mono.length == 0) continue;
            if (resampler == null || lastRate != srcSampleRate) {
                resampler = new Resampler(srcSampleRate);
                lastRate = srcSampleRate;
            }
            short[] pcm16k;
            try {
                pcm16k = resampler.process(mono, mono.length);
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer stt resample fail " + e);
                continue;
            }
            if (pcm16k == null || pcm16k.length == 0) continue;
            if (!firstPcmLogged) {
                firstPcmLogged = true;
                SpiderLog.log("native mpvplayer stt first pcm rate=" + srcSampleRate
                        + " ch=" + srcChannels);
            }
            // short -> float（归一化到 [-1, 1)），喂给 VAD。
            float[] floats = new float[pcm16k.length];
            for (int i = 0; i < pcm16k.length; i++) {
                floats[i] = pcm16k[i] / 32768.0f;
            }
            // stt-denoise-fix1: 视频背景音降噪——80Hz 高通去低频轰鸣，
            // 软噪声门压低小声背景，保留人声
            denoise(floats);
            try {
                if (vad != null) vad.acceptWaveform(floats);
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer stt vad fail " + e);
                continue;
            }
            // 也攒一份给半句快照用（floats 每轮都是新数组，直接放进去就行）。
            synchronized (partialBuf) {
                partialBuf.add(floats);
                partialBufSamples += floats.length;
            }
            decodeVadSegments();
            maybePartialDecode();
        }
        // 停了：VAD 里剩的半句也吐出来解掉。
        try { if (vad != null) vad.flush(); } catch (Throwable ignored) {}
        decodeVadSegments();
    }

    /** 把 VAD 里已断好的句子送进解码队列（不直接解，免得堵住识别线程）。 */
    private void decodeVadSegments() {
        if (vad == null || recognizer == null) return;
        try {
            boolean popped = false;
            while (!vad.empty()) {
                SpeechSegment seg = vad.front();
                vad.pop();
                if (seg == null) continue;
                float[] samples = seg.getSamples();
                if (samples == null || samples.length < 1600) continue; // 短于 0.1 秒不要
                lastSegmentDurationMs = samples.length * 1000L / SAMPLE_RATE;
                popped = true;
                // 解码队列太长（解码跟不上）就丢最旧的，别越攒越多。
                while (decodeQueue.size() > 10) decodeQueue.poll();
                decodeQueue.offer(new DecodeTask(Arrays.copyOf(samples, samples.length), false));
            }
            // 定稿出来了，半句快照清掉重新攒下一段（段尾到弹出之间喂的那一点
            // 新音频也一起清了，顶多少半句开头一两百毫秒，定稿会补回来）。
            if (popped) {
                synchronized (partialBuf) {
                    partialBuf.clear();
                    partialBufSamples = 0;
                }
                lastPartialBufSamples = 0;
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer stt decode segments fail " + e);
        }
    }

    /** 半句快照：当前这段攒够了、时间到了、解码不忙，就把最近几秒的音频快照送去解码，
     *  字边读边出。解码跟不上时跳过，别堆队列。 */
    private void maybePartialDecode() {
        if (vad == null || recognizer == null || !decoding) return;
        long now = System.currentTimeMillis();
        if (now - lastPartialMs < PARTIAL_INTERVAL_MS) return;
        float[] snap;
        synchronized (partialBuf) {
            if (partialBufSamples < PARTIAL_MIN_SAMPLES) return;
            // 音频停了（暂停/没新 PCM），缓冲没长就别重解同一段，白白烧 CPU，
            // 解一次还越来越慢。定稿清缓冲时会把 lastPartialBufSamples 归零。
            if (partialBufSamples <= lastPartialBufSamples) return;
            if (decodeQueue.size() >= PARTIAL_QUEUE_LIMIT) return;
            lastPartialMs = now;
            lastPartialBufSamples = partialBufSamples;
            // 只取最近 PARTIAL_MAX_SAMPLES 个采样（4 秒），别越解越长。
            int take = Math.min(partialBufSamples, PARTIAL_MAX_SAMPLES);
            snap = new float[take];
            int pos = take;
            for (int i = partialBuf.size() - 1; i >= 0 && pos > 0; i--) {
                float[] chunk = partialBuf.get(i);
                int n = Math.min(chunk.length, pos);
                System.arraycopy(chunk, chunk.length - n, snap, pos - n, n);
                pos -= n;
            }
        }
        decodeQueue.offer(new DecodeTask(snap, true));
    }

    /** 解码线程：从解码队列取句子，SenseVoice 解码，定稿发 final，快照发 partial。 */
    private void decodeLoop() {
        while (decoding || !decodeQueue.isEmpty()) {
            DecodeTask task;
            try {
                task = decodeQueue.poll(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                continue;
            }
            if (task == null || task.samples == null) continue;
            long t0 = System.currentTimeMillis();
            String text = decodeSamples(task.samples);
            long ms = System.currentTimeMillis() - t0;
            if (text != null && text.length() > 0) {
                if (task.partial) {
                    SpiderLog.log("native mpvplayer stt partial " + ms + "ms " + text);
                    postPartial(text);
                } else {
                    SpiderLog.log("native mpvplayer stt final " + ms + "ms " + text);
                    postFinal(text);
                }
            } else {
                SpiderLog.log("native mpvplayer stt decode empty " + ms + "ms samples=" + task.samples.length
                        + (task.partial ? " partial" : ""));
            }
        }
    }

    private float hpPrevIn = 0f;
    private float hpPrevOut = 0f;
    private void denoise(float[] x) {
        final float a = 0.97f;
        for (int i = 0; i < x.length; i++) {
            float in = x[i];
            float out = a * (hpPrevOut + in - hpPrevIn);
            hpPrevIn = in;
            hpPrevOut = out;
            float abs = Math.abs(out);
            float gain = abs < 0.01f ? 0.2f : abs < 0.03f ? 0.6f : 1.0f;
            x[i] = out * gain;
        }
    }

    /** 一句音频（float 16k 单声道）交给 SenseVoice 解码，返回干净文本。 */
    private String decodeSamples(float[] samples) {
        OfflineStream stream = null;
        try {
            stream = recognizer.createStream();
            // ITN（标点）要每个 stream 单独开：新版 sherpa-onnx 的 use_itn 是从
            // stream 的 option 读的，模型配置里开了也不一定接得上。显式开，
            // raw 输出里才有逗号句号。值是 "1"（GetOptionInt 读整数）。
            try { stream.setOption("use_itn", "1"); } catch (Throwable ignored) {}
            stream.acceptWaveform(samples, SAMPLE_RATE);
            recognizer.decode(stream);
            OfflineRecognizerResult result = recognizer.getResult(stream);
            if (result == null) return null;
            String text = result.getText();
            if (text == null) return null;
            // 诊断：模型原样输出（去标签、去空格之前），看标点是不是模型就没给，
            // 还是我们程序吃掉了。确认后可删掉这一行。
            SpiderLog.log("native mpvplayer stt raw [" + text + "]");
            text = stripSenseVoiceTags(text.trim());
            return text.length() > 0 ? text : null;
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer stt decode fail " + e);
            return null;
        } finally {
            try { if (stream != null) stream.release(); } catch (Throwable ignored) {}
        }
    }

    /** SenseVoice 有时会把 <|zh|><|NEUTRAL|><|Speech|><|withitn|> 这类标记带进
     *  文本里，去掉，只留正文。没有标记时原样返回。 */
    private static String stripSenseVoiceTags(String text) {
        if (text == null || text.indexOf("<|") < 0) return text;
        StringBuilder sb = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            int j = text.indexOf("<|", i);
            if (j < 0) {
                sb.append(text, i, text.length());
                break;
            }
            sb.append(text, i, j);
            int k = text.indexOf("|>", j + 2);
            if (k < 0) break;
            i = k + 2;
        }
        return sb.toString().trim();
    }

    /** 原始 PCM 转单声道 short（16-bit 或 float 都接；其它编码跳过）。 */
    private static short[] toMono16(byte[] data, int sampleRateHz, int channelCount, int encoding) {
        if (channelCount <= 0) return null;
        if (encoding == C.ENCODING_PCM_16BIT) {
            int frames = data.length / 2 / channelCount;
            if (frames <= 0) return null;
            short[] mono = new short[frames];
            for (int i = 0; i < frames; i++) {
                int sum = 0;
                for (int ch = 0; ch < channelCount; ch++) {
                    int off = (i * channelCount + ch) * 2;
                    int v = (data[off] & 0xFF) | (data[off + 1] << 8);
                    sum += v;
                }
                mono[i] = (short) (sum / channelCount);
            }
            return mono;
        } else if (encoding == C.ENCODING_PCM_FLOAT) {
            int frames = data.length / 4 / channelCount;
            if (frames <= 0) return null;
            short[] mono = new short[frames];
            for (int i = 0; i < frames; i++) {
                float sum = 0;
                for (int ch = 0; ch < channelCount; ch++) {
                    int off = (i * channelCount + ch) * 4;
                    int bits = (data[off] & 0xFF)
                            | ((data[off + 1] & 0xFF) << 8)
                            | ((data[off + 2] & 0xFF) << 16)
                            | (data[off + 3] << 24);
                    sum += Float.intBitsToFloat(bits);
                }
                float avg = sum / channelCount;
                if (avg > 1f) avg = 1f;
                if (avg < -1f) avg = -1f;
                mono[i] = (short) (avg * 32767);
            }
            return mono;
        }
        return null;
    }

    /** 线性插值重采样：单声道 in（inputRate）-> 单声道 16k，跨块不断（带余数）。 */
    private static class Resampler {
        private final double ratio; // inputRate / 16000
        private short[] buf = new short[8192];
        private int bufLen = 0;
        private double readPos = 0;

        Resampler(int inputRate) {
            this.ratio = (double) inputRate / (double) SAMPLE_RATE;
        }

        short[] process(short[] in, int len) {
            if (ratio == 1.0) {
                return Arrays.copyOf(in, len);
            }
            if (bufLen + len > buf.length) {
                int newCap = buf.length * 2;
                while (newCap < bufLen + len) newCap *= 2;
                buf = Arrays.copyOf(buf, newCap);
            }
            System.arraycopy(in, 0, buf, bufLen, len);
            bufLen += len;
            int outCap = (int) ((bufLen - readPos) / ratio) + 1;
            if (outCap <= 0) return new short[0];
            short[] out = new short[outCap];
            int outLen = 0;
            while (readPos + 1 < bufLen) {
                int idx = (int) readPos;
                double frac = readPos - idx;
                short a = buf[idx];
                short b = buf[idx + 1];
                out[outLen++] = (short) (a + (b - a) * frac);
                readPos += ratio;
            }
            // readPos 每步加 ratio（44.1k->16k 是 2.76），退出循环时可能冲过
            // bufLen，consumed 就比 bufLen 大，arraycopy 长度成负数就崩。
            // 夹住：最多清掉现有的 bufLen，超出的余数留在 readPos 里等下一块。
            int consumed = (int) readPos;
            if (consumed > bufLen) consumed = bufLen;
            if (consumed > 0) {
                System.arraycopy(buf, consumed, buf, 0, bufLen - consumed);
                bufLen -= consumed;
                readPos -= consumed;
            }
            return Arrays.copyOf(out, outLen);
        }

        void reset() {
            bufLen = 0;
            readPos = 0;
        }
    }

    /** 下一个文件，下完校验大小 + SHA-256（不对就删掉、算失败，下次重下）。
     *  reportEveryBytes <= 0 不报进度，否则每下够这么多字节报一次（大模型别刷屏）。 */
    private boolean downloadFile(String urlStr, File outFile, long expectedSize,
                                 String expectedSha256, long reportEveryBytes) {
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(true);
            conn.connect();
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return false;
            long total = conn.getContentLength();
            if (total <= 0) total = expectedSize;
            in = new BufferedInputStream(conn.getInputStream());
            out = new FileOutputStream(outFile);
            byte[] buf = new byte[8192];
            int n;
            long done = 0;
            long lastReport = 0;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                done += n;
                if (reportEveryBytes > 0 && done - lastReport >= reportEveryBytes) {
                    lastReport = done;
                    postStatus("正在下载 SenseVoice 模型…" + (done / 1024 / 1024) + "MB/"
                            + (total / 1024 / 1024) + "MB");
                }
            }
            out.flush();
            try { out.close(); } catch (Throwable ignored) {}
            out = null;
            if (expectedSize > 0 && done != expectedSize) return false;
            if (expectedSha256 != null && expectedSha256.length() > 0) {
                String sha = sha256Hex(outFile);
                if (!expectedSha256.equalsIgnoreCase(sha)) {
                    try { outFile.delete(); } catch (Throwable ignored) {}
                    SpiderLog.log("native mpvplayer stt download sha mismatch " + urlStr);
                    return false;
                }
            }
            return true;
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer stt download fail " + e);
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
            if (conn != null) conn.disconnect();
        }
    }

    /** 文件的 SHA-256（小写 hex），算不出来返回 null。 */
    private static String sha256Hex(File file) {
        InputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            in = new BufferedInputStream(new FileInputStream(file));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
        }
    }

    /**
     * 直通的音频分流器（代替 TeeAudioProcessor）：把解出来的 PCM 原样送去播放，
     * 同时分流一份给识别。onConfigure 在播放一开始就调，格式当场记下来——
     * TeeAudioProcessor 的 sink.flush() 只在 seek/重置/播完时才调，正常播放
     * 根本不调，格式永远记不下来，识别线程就把所有音频都跳过了。格式存在
     * currentFormat 里，STT 后开也能从 Tap 上现取。
     */
    public static class Tap extends BaseAudioProcessor {
        public interface PcmListener {
            void onPcmFormat(int sampleRateHz, int channelCount, int encoding);
            void onPcmData(byte[] data, int len);
        }

        private final PcmListener listener;
        private volatile AudioProcessor.AudioFormat currentFormat;
        private volatile boolean active = false;
        // 声音延迟：识别开着时，听到的声音往后推 3 秒，文字解出来时
        // 正好听到那句，同步。识别吃的是未延迟的 PCM。
        private static final int DELAY_MS = 3000;
        private final java.util.ArrayDeque<byte[]> delayQueue =
                new java.util.ArrayDeque<byte[]>();
        private int delayBuffered = 0;

        /** 识别开着才复制 PCM；关着时直通，影视播放零分流开销。 */
        public void setActive(boolean on) {
            active = on;
            if (!on) { delayQueue.clear(); delayBuffered = 0; }
        }

        private int delayBytes() {
            AudioProcessor.AudioFormat f = currentFormat;
            if (f == null) return 0;
            int bps = (f.encoding == C.ENCODING_PCM_FLOAT) ? 4 : 2;
            return f.sampleRate * f.channelCount * bps * DELAY_MS / 1000;
        }

        public Tap(PcmListener listener) {
            this.listener = listener;
        }

        /** 当前音频格式（onConfigure 记的；还没配好返回 null）。 */
        public AudioProcessor.AudioFormat getCurrentFormat() {
            return currentFormat;
        }

        @Override
        protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat inputAudioFormat) {
            currentFormat = inputAudioFormat;
            if (listener != null) {
                listener.onPcmFormat(inputAudioFormat.sampleRate,
                        inputAudioFormat.channelCount, inputAudioFormat.encoding);
            }
            return inputAudioFormat; // 直通，不改格式
        }

        @Override
        public void queueInput(ByteBuffer inputBuffer) {
            int remaining = inputBuffer.remaining();
            if (remaining == 0) return;
            if (active && listener != null) {
                ByteBuffer copy = inputBuffer.duplicate();
                byte[] data = new byte[remaining];
                copy.get(data);
                listener.onPcmData(data, remaining);
            }
            if (!active) {
                ByteBuffer out = replaceOutputBuffer(remaining);
                out.put(inputBuffer);
                out.flip();
                return;
            }
            // 进延迟队列；队列没攒够 3 秒先输出静音，攒够后输出最旧的。
            byte[] chunk = new byte[remaining];
            inputBuffer.get(chunk);
            delayQueue.addLast(chunk);
            delayBuffered += remaining;
            ByteBuffer out = replaceOutputBuffer(remaining);
            int need = remaining;
            if (delayBuffered <= delayBytes()) {
                out.put(new byte[need]);
            } else {
                while (need > 0 && !delayQueue.isEmpty()) {
                    byte[] head = delayQueue.peekFirst();
                    int take = Math.min(need, head.length);
                    out.put(head, 0, take);
                    need -= take;
                    delayBuffered -= take;
                    if (take == head.length) {
                        delayQueue.pollFirst();
                    } else {
                        byte[] rest = new byte[head.length - take];
                        System.arraycopy(head, take, rest, 0, rest.length);
                        delayQueue.pollFirst();
                        delayQueue.addFirst(rest);
                    }
                }
                if (need > 0) out.put(new byte[need]);
            }
            out.flip();
        }

        @Override
        protected void onFlush() {
            delayQueue.clear();
            delayBuffered = 0;
        }

        @Override
        protected void onReset() {
            currentFormat = null;
        }
    }

    private void postReady() {
        mainHandler.post(new Runnable() {
            @Override public void run() {
                try { listener.onSttReady(); } catch (Throwable ignored) {}
            }
        });
    }

    private void postPartial(final String text) {
        mainHandler.post(new Runnable() {
            @Override public void run() {
                try { listener.onSttPartial(text); } catch (Throwable ignored) {}
            }
        });
    }

    private void postFinal(final String text) {
        mainHandler.post(new Runnable() {
            @Override public void run() {
                try { listener.onSttFinal(text); } catch (Throwable ignored) {}
            }
        });
    }

    private void postStatus(final String msg) {
        mainHandler.post(new Runnable() {
            @Override public void run() {
                try { listener.onSttStatus(msg); } catch (Throwable ignored) {}
            }
        });
    }
}
