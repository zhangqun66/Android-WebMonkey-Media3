package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;

import java.nio.ByteBuffer;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 听书语音转文字：离线 Vosk 中文小模型，实时把 Media3 播的声音转成文字。
 * 音频由 SpiderMpvPlayerActivity 里的 TeeAudioProcessor 分流出来（PCM），
 * 这里转成 16k 单声道喂给识别，半句/定稿回调到主线程，界面拿去滚动显示。
 * 模型 42MB，首次用时下载一次、解压缓存，之后全程离线。mpv 那路取不到
 * PCM，所以只走 Media3（默认播放器），听书默认就是 Media3。
 */
public class SpiderStt {
    public interface Listener {
        void onSttReady();              // 模型就绪，可以开始识别
        void onSttPartial(String text); // 半句（还在变）
        void onSttFinal(String text);   // 一句定稿
        void onSttStatus(String msg);   // 状态（下载进度/出错）
    }

    public static final String MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip";
    public static final String MODEL_URL_MIRROR = "https://www.fun123.cn/static/models/vosk-model-small-cn-0.22.zip";
    public static final String MODEL_DIR_NAME = "vosk-model-small-cn-0.22";
    public static final int SAMPLE_RATE = 16000;

    private final Context appContext;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean preparing = false;
    private volatile boolean prepared = false;
    private volatile boolean running = false;

    private Model model;
    private Recognizer recognizer;
    private Thread workerThread;

    // 原始 PCM 队列（音频线程放，识别线程取）。只存 byte[]，格式由 onAudioFormat 记。
    private final LinkedBlockingQueue<byte[]> pcmQueue = new LinkedBlockingQueue<byte[]>();
    private volatile int srcSampleRate = 0;
    private volatile int srcChannels = 0;
    private volatile int srcEncoding = 0;

    private volatile String lastPartial = "";

    public SpiderStt(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    /** 模型在不在（已下载解压好）。 */
    public boolean isModelReady() {
        File dir = new File(appContext.getFilesDir(), MODEL_DIR_NAME);
        return new File(dir, "am/final.mdl").exists()
                || new File(dir, "conf/model.conf").exists();
    }

    /** 模型是否已加载（能开始识别）。 */
    public boolean isPrepared() {
        return prepared && recognizer != null;
    }

    /** 音频格式知不知道（采样率/声道都记下来了）。 */
    public boolean isFormatKnown() {
        return srcSampleRate > 0 && srcChannels > 0;
    }

    /** 异步准备模型（下载+解压+加载），好了回调 onSttReady。 */
    public void prepareAsync() {
        if (prepared || preparing) return;
        preparing = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    File modelDir = new File(appContext.getFilesDir(), MODEL_DIR_NAME);
                    if (!isModelReady()) {
                        postStatus("正在下载语音模型（42MB）…");
                        File zipFile = new File(appContext.getFilesDir(), MODEL_DIR_NAME + ".zip");
                        boolean ok = downloadFile(MODEL_URL, zipFile);
                        if (!ok) {
                            postStatus("官网下载失败，换镜像再试…");
                            ok = downloadFile(MODEL_URL_MIRROR, zipFile);
                        }
                        if (!ok) {
                            postStatus("语音模型下载失败，请检查网络后重试");
                            preparing = false;
                            return;
                        }
                        postStatus("正在解压语音模型…");
                        unzip(zipFile, appContext.getFilesDir());
                        try { zipFile.delete(); } catch (Throwable ignored) {}
                    }
                    postStatus("正在加载语音模型…");
                    model = new Model(modelDir.getAbsolutePath());
                    recognizer = new Recognizer(model, SAMPLE_RATE);
                    prepared = true;
                    preparing = false;
                    postReady();
                } catch (Throwable e) {
                    preparing = false;
                    postStatus("语音模型加载失败：" + e.getMessage());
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
        lastPartial = "";
        try { recognizer.reset(); } catch (Throwable ignored) {}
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
        pcmQueue.clear();
        if (workerThread != null) {
            try { workerThread.join(500); } catch (Throwable ignored) {}
            workerThread = null;
        }
        SpiderLog.log("native mpvplayer stt stop");
    }

    /** 彻底释放（退出播放页时）。 */
    public void release() {
        stop();
        try { if (recognizer != null) recognizer.close(); } catch (Throwable ignored) {}
        recognizer = null;
        try { if (model != null) model.close(); } catch (Throwable ignored) {}
        model = null;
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

    // ---- 识别线程 ----
    private void sttLoop() {
        Resampler resampler = null;
        int lastRate = 0;
        boolean firstPcmLogged = false;
        // 攒一批 16k PCM 再喂 Vosk（约 200ms 一批）：原来每小块（约 10ms）调一次
        // acceptWaveForm、查一次 partial（还要解析 JSON），一秒上百次 JNI+JSON，
        // 识别跟不上，音频越攒越多。改成 200ms 一批，JNI 和查 partial 降到一秒 5 次。
        short[] batch = new short[8192];
        int batchLen = 0;
        while (running) {
            byte[] chunk;
            try {
                chunk = pcmQueue.poll(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                continue;
            }
            // 没新音频（停顿/静音）也把攒的喂进去，别一直攥着。
            if (chunk == null) {
                if (batchLen > 0) batchLen = sttFeedBatch(batch, batchLen);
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
            // 攒进批里，满 200ms（16k * 0.2 = 3200 采样）再喂一次。
            if (batchLen + pcm16k.length > batch.length) {
                int newCap = batch.length * 2;
                while (newCap < batchLen + pcm16k.length) newCap *= 2;
                batch = Arrays.copyOf(batch, newCap);
            }
            System.arraycopy(pcm16k, 0, batch, batchLen, pcm16k.length);
            batchLen += pcm16k.length;
            if (batchLen >= 3200) {
                batchLen = sttFeedBatch(batch, batchLen);
            }
        }
        // 停了：先把攒的喂完，再把最后一句定稿。
        if (batchLen > 0) sttFeedBatch(batch, batchLen);
        try {
            String text = parseText(recognizer.getFinalResult());
            if (text != null && text.length() > 0) postFinal(text);
        } catch (Throwable ignored) {}
    }

    /** 把一批 16k PCM 喂给 Vosk，处理 final/partial。返回 0（批已消费）。 */
    private int sttFeedBatch(short[] batch, int len) {
        if (len <= 0) return 0;
        boolean isFinal;
        try {
            isFinal = recognizer.acceptWaveForm(batch, len);
        } catch (Throwable e) {
            return 0;
        }
        if (isFinal) {
            String text = parseText(safeGetResult());
            if (text != null && text.length() > 0) {
                lastPartial = "";
                postFinal(text);
            }
        } else {
            String text = parsePartial(safeGetPartialResult());
            if (text != null && !text.equals(lastPartial)) {
                lastPartial = text;
                postPartial(text);
            }
        }
        return 0;
    }

    private String safeGetResult() {
        try { return recognizer.getResult(); } catch (Throwable ignored) { return null; }
    }

    private String safeGetPartialResult() {
        try { return recognizer.getPartialResult(); } catch (Throwable ignored) { return null; }
    }

    private static String parseText(String json) {
        if (json == null) return null;
        try {
            return new JSONObject(json).optString("text", "");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String parsePartial(String json) {
        if (json == null) return null;
        try {
            return new JSONObject(json).optString("partial", "");
        } catch (Throwable ignored) {
            return null;
        }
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

    private boolean downloadFile(String urlStr, File outFile) {
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.connect();
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return false;
            int total = conn.getContentLength();
            in = new BufferedInputStream(conn.getInputStream());
            out = new FileOutputStream(outFile);
            byte[] buf = new byte[8192];
            int n;
            long done = 0;
            long lastReport = 0;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                done += n;
                if (total > 0 && done - lastReport > 1024 * 1024) {
                    lastReport = done;
                    postStatus("正在下载语音模型…" + (done / 1024 / 1024) + "MB/" + (total / 1024 / 1024) + "MB");
                }
            }
            out.flush();
            return total <= 0 || done >= total;
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer stt download fail " + e);
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
            if (conn != null) conn.disconnect();
        }
    }

    private void unzip(File zipFile, File destDir) throws IOException {
        ZipInputStream zis = null;
        try {
            zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)));
            ZipEntry entry;
            byte[] buf = new byte[8192];
            String destPath = destDir.getCanonicalPath();
            while ((entry = zis.getNextEntry()) != null) {
                File outFile = new File(destDir, entry.getName());
                String outPath = outFile.getCanonicalPath();
                if (!outPath.startsWith(destPath + File.separator)) {
                    throw new IOException("bad zip entry: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    outFile.mkdirs();
                } else {
                    File parent = outFile.getParentFile();
                    if (parent != null) parent.mkdirs();
                    FileOutputStream fos = new FileOutputStream(outFile);
                    BufferedOutputStream bos = new BufferedOutputStream(fos);
                    int n;
                    while ((n = zis.read(buf)) != -1) bos.write(buf, 0, n);
                    bos.close();
                }
                zis.closeEntry();
            }
        } finally {
            if (zis != null) zis.close();
        }
    }

    /**
     * 直通的音频分流器（代替 TeeAudioProcessor）：把解出来的 PCM 原样送去播放，
     * 同时分流一份给识别。onConfigure 在播放一开始就调，格式当场记下来——
     * TeeAudioProcessor 的 sink.flush() 只在 seek/重置/播完时才调，正常播放
     * 根本不调，格式永远记不下来，识别线程就把所有音频都跳过了（00:12 那次
     * 一句字都没有就是这个原因）。格式存在 currentFormat 里，STT 后开也能
     * 从 Tap 上现取。
     */
    public static class Tap extends BaseAudioProcessor {
        public interface PcmListener {
            void onPcmFormat(int sampleRateHz, int channelCount, int encoding);
            void onPcmData(byte[] data, int len);
        }

        private final PcmListener listener;
        private volatile AudioProcessor.AudioFormat currentFormat;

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
            if (listener != null) {
                ByteBuffer copy = inputBuffer.duplicate();
                byte[] data = new byte[remaining];
                copy.get(data);
                listener.onPcmData(data, remaining);
            }
            // 直通：原样写到输出。
            ByteBuffer out = replaceOutputBuffer(remaining);
            out.put(inputBuffer);
            out.flip();
        }

        @Override
        protected void onFlush() {
            // flush 时格式不变；下次 onConfigure 会重报。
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
