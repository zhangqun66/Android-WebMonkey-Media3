package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.DlnaCast;
import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.os.PowerManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.os.Build;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.os.Bundle;
import android.os.Handler;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.util.Rational;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.json.JSONArray;
import org.json.JSONObject;

import dev.jdtech.mpv.MPVLib;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.TrackSelectionDialogBuilder;

/**
 * SpiderMpvPlayerActivity：第 7 期，mpv（libmpv）播放页；fix6 起是默认播放器。
 *
 * 背景：内置 MediaPlayer 播不了 DASH、FLV、VP9/AV1 2160P，Go 中继的慢速
 * MP4 也会卡住（Accept-Ranges: none）；media3/ExoPlayer 那条线被拦下
 * 了不做。mpv 是另一条路：预编译 AAR 在 Maven Central
 * （io.github.midasvo:libmpv:1.4.0，mpv 0.42.0 + FFmpeg 9.1），
 * API 是 Kotlin dev.jdtech.mpv.MPVLib（@JvmStatic create，Java 直调），
 * 不依赖 AndroidX，不用加 Kotlin 插件。
 *
 * 做法（fix6）：详情页点剧集直接进这里，不再先进老播放器。
 * 先在后台线程调 SiteApi.playerContent 解析出直链地址和 header，
 * 再 create → 设 option（vo=gpu、gpu-context=android、hwdec=mediacodec、
 * ao=audiotrack，外加 playerContent 给的 User-Agent / Referer）
 * → init → attachSurface（surface 就绪时）→ command loadfile。
 * 老播放页的「MPV 播放」按钮跳过来时只带 playUrl，那就直接播，不解析。
 * 点画面切换控制条显/隐（4 秒无操作自动隐藏）；顶部条是返回+标题，
 * 底部区是进度条+时间、两行按钮：播放/暂停、倍速、选集、下一集、
 * 全屏、小窗、后台、换播放器。布局直接用代码建，不加 layout xml。
 *
 * 失败时弹选择框：内置播放 / 网页播放 / 外部播放器（返回键 = 知道了）。
 * 后台播放不走 SpiderPlaybackService（那是 MediaPlayer 的，MPV 的流交不
 * 过去）——本页实例留在 Activity 里继续播，只把应用切到后台，通知栏留
 * 一个“点此回到播放”的通知。
 *
 * fix7：parse==1 不再直接跳过——地址本身是媒体就直接播，否则启动内置
 * WebView（SpiderSniffer）嗅探出真地址再播，20 秒嗅不到走失败选择框。
 *
 * fix8：parse==0 的直链永远直接播、不嗅探；MPV 日志写进 getFilesDir()/mpv.log，
 * -13 失败时把最后 40 行打进 spider-debug；第一次 -13 后嗅探重试一次（抓
 * 浏览器请求头合并进 header）；选择框改成三个显式按钮、全程打日志；
 * 控制条加「小窗」按钮（PiP）。
 *
 * 第 9 期：TVBox 式上下结构——上面视频窗口（默认 16:9，开播后按视频实际比例
 * 改高度），下面详情区（选集网格 / 线路 / 简介 / 地区年份导演演员）；控制条
 * 全部改成图标按钮，不用中文词；全屏智能判断（宽视频旋转横屏、竖视频不旋转
 * 直接放大）；小窗只留画面，不留按钮。
 *
 * 第 10 期：控制条改内嵌图标——画面上只剩 [▶/❚❚][时间][SeekBar][时间][⚙][⛶][❐]
 * 一行，删掉两行按钮框；下一集/倍速/后台/换播放器/查看信息挪进 ⚙ 设置弹窗
 *（清晰度=换线路 from、声道=MPV track-list 的 audio 轨道）；全屏改真正沉浸式
 *（藏状态栏+导航栏，播放器占满整个界面）；小窗按视频比例智能（竖屏竖窗、横屏横窗）。
 */
public class SpiderMpvPlayerActivity extends Activity implements SurfaceHolder.Callback {

    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private MPVLib mpv;
    private MPVLib.EventObserver observer;
    // Media3 引擎（嵌在本页）：ExoPlayer + PlayerView，和 mpv 的 SurfaceView
    // 共用同一个 videoBox，一次只显示一个。默认引擎是 Media3
    //（SpiderPlayerPrefs），切引擎只换内部播放器，不跳去别的播放页。
    private ExoPlayer exoPlayer;
    private PlayerView exoPlayerView;
    private boolean exoErrorHandled = false;
    // guazi-fix1: one forced fresh re-resolve after HTTP 403.
    private boolean freshRetryDone = false;
    private boolean forceFreshNextResolve = false;
    // ysp-live-fix1: direct-CDN live (yangshipin.py) starts then
    // segment/playlist 403s seconds later as the signed url
    // expires. One fresh re-resolve (ole-fix1) is not enough and
    // falling back to mpv replays the same dead url. Allow a
    // bounded number of fresh playerContent re-signs with
    // backoff; sustained playback resets the budget so quota
    // is not burned in a tight loop.
    private int freshRetryCount = 0;
    private long exoReadySinceMs = 0;
    // py-proxy-fix9: consecutive media3 network-error recoveries
    // on local-proxy live streams; reset on STATE_READY.
    private int exoLiveRetryCount = 0;
    // playinfo-fix1：Media3 实际解码器名（AnalyticsListener 回调记下，
    // 视频信息框判硬解/软解用；重建播放器时清掉）。
    private String exoVideoDecoder = "";
    private String exoAudioDecoder = "";
    // bili-dash-fix1：Media3 失败自动兜底 mpv 只试一次（按 url 记，换集/换址重置）。
    private String exoFallbackUrl = "";
    // bili-dash-fix2：当前集 playerContent 的 format 字段（TVBox 合同，
    // FongMi PlaySpec.getFormat 同款），mime 决策优先于后缀/data 猜测。
    private String currentPlayFormat = "";
    private String sniffedManifestMime = null;
    private String sniffedForUrl = null;
    private SpiderTheme theme;
    // 第 8 期：TVBox 式控制界面（顶部条 + 底部区，两行图标按钮）。
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    // 第 9 期：上下结构——上面视频窗口、下面详情区。
    private FrameLayout videoBox;
    private ScrollView detailScroll;
    private LinearLayout detailInner;
    private LinearLayout epsSection;
    private LinearLayout srcSection;
    private LinearLayout descSection;
    private LinearLayout infoSection;
    private TextView epsTitle;
    private HorizontalScrollView epsScroll;
    private LinearLayout epsRow;
    // 第 11 期 fix9：行尾固定“更多”按钮（在滚动条外面，不跟着滚）。
    private Button btnEpsMore;
    // 分集倒序：点一下把 eps 原地反转，当前集下标跟着换算；换线路重载 eps 时
    // 也按这个状态反转，保持一致。符号接在“选集”标题后面，不用文字按钮：
    // 正序时 →，倒序时 ←，点一下切换。
    private TextView tvEpsReverseArrow;
    private boolean epsReversed = false;
    private LinearLayout srcRow;
    private TextView tvDesc;
    // 全屏模式：0 正常，1 横屏全屏（宽视频），2 竖屏放大（竖视频，不旋转）。
    private int fullscreenMode = 0;
    private boolean inPip = false;
    private boolean stoppedInPip;
    private boolean pipViaFullscreen;
    private android.view.ViewGroup.LayoutParams savedVideoBoxLp;
    // 第 11 期 fix14：小窗 surfaceChanged 诊断防抖——只在尺寸真的变了时
    // 才打 logPipDiag("surfaceChanged")，窗口动画里连调多次不刷屏。
    private int lastPipSurfaceW = -1;
    private int lastPipSurfaceH = -1;
    // 第 11 期 fix19：小窗 VO 切换节流——每种尺寸只做一次，两次尝试至少
    // 隔 800ms；进小窗时重置，允许本次小窗会话做一次。
    private int lastVoSwitchW = -1;
    private int lastVoSwitchH = -1;
    private long lastVoSwitchAtMs = 0;
    // 第 11 期 fix12：播放比例档位（0 自动 / 1 4:3 / 2 16:9 / 3 全框），
    // 记在 SharedPreferences "spider_ui" 的 "mpv_aspect_mode" 里，
    // 重进播放页、旋转、切集都保持，不回自动。
    private static final int ASPECT_AUTO = 0;
    private static final int ASPECT_4_3 = 1;
    private static final int ASPECT_16_9 = 2;
    private static final int ASPECT_FILL = 3;
    private static final String[] ASPECT_LABELS =
            new String[]{"自动", "4:3", "16:9", "全框"};
    private int aspectMode = ASPECT_AUTO;
    private TextView icAspect;
    // FILE_LOADED 拿到的视频实际宽高（全屏判断和视频窗口比例用）。
    private int videoW = 0;
    private int videoH = 0;
    // 第 11 期 fix9：纯音频播放时显示的封面图（详情页传 poster extra；没有就不显示）。
    private ImageView ivCover;
    private String posterUrl = "";
    // 氛围背景（2026-12-08 详情页 B2 定稿延续）：详情页算好的海报主色四色
    // 经 Intent 传进来，下方详情区背景延续同一渐变；没带就按海报自己算，
    // 算不出/浅色主题回落主题底。视频区永远纯黑，不碰渲染面。
    private boolean ambientOn = false;
    private int ambientTop = 0;
    private int ambientBottom = 0;
    private int ambientChipBg = 0;
    private int ambientChipStroke = 0;
    private final java.util.List<View> ambientDividers = new java.util.ArrayList<View>();
    // 歌词浮层：纯音频且有 lrc 时，把 videoBox 空出来的画面区利用起来——
    // 照音乐播放器的样子：全部歌词行排成一列滚动，当前行居中、放大 1.14 倍、
    // 加粗、粉紫光晕，上下行稍亮稍大，其余行暗灰；切行时列表平滑滚动，
    // 把当前行送到 42% 高度。有视频画面时不显示（歌词仍走原来的小字幕）。
    private LinearLayout lyricsOverlay;
    private ScrollView lrcScroll;
    private LinearLayout lrcList;
    // STT 译文固定区：贴浮层底部单独一块，不进原文滚动列表，不挤原文。
    private TextView sttTransView;
    private ArrayList<TextView> lrcLineViews;
    private static final int LRC_LINE_H_DP = 46;
    // 动态背景：纯音频+歌词时的画面底（深色渐变 + 漂浮光斑），和歌词浮层一起显/隐。
    private LyricsBgView lyricsBg;
    // 随机背景图：每首歌从 picsum 拉一张不同的图（seed 按集+时间），
    // 失败就退回封面/渐变。randomBgForEp 记这张图是给哪集的，换集才重拉。
    private String randomBgForEp = "";
    private boolean randomBgFetching = false;
    // 意境轮换：浮层显示时每 10 秒换一个意境模板，藏起来就停。
    // 背景图一首歌一张就够了（高斯模糊了，换不换没关系），换的是意境。
    private static final long THEME_ROTATE_MS = 10000;
    private final Runnable themeRotateRunnable = new Runnable() {
        @Override public void run() {
            if (lyricsBg != null) lyricsBg.nextTheme();
            handler.postDelayed(this, THEME_ROTATE_MS);
        }
    };
    private ArrayList<Long> lrcTimes;
    private ArrayList<String> lrcTexts;
    private int lrcCurIdx = -1;
    // 语音转文字（听书）：Media3 直通分流器（SpiderSenseVoice.Tap）分流 PCM -> SpiderSenseVoice
    //（SenseVoice 离线中文，sherpa-onnx），识别出的句子走歌词滚动列表。开关在 ⚙ 设置里，
    // 默认关；只走 Media3（默认播放器），mpv 取不到 PCM。
    private boolean sttEnabled = false;
    private SpiderSenseVoice stt;
    private boolean sttRunning = false;
    private boolean sttMode = false;
    private int sttPartialIdx = -1;
    private String sttLastPartial = "";
    private SpiderSenseVoice.Tap sttTap;
    // AI 纠错 + SRT 导出：Agnes OpenAI 兼容接口，设置存在 spider_ui 里（key 不写进代码）。
    private boolean sttAiEnabled = false;
    private String sttAiBaseUrl = "https://apihub.agnes-ai.com/v1";
    private String sttAiKey = "";
    private String sttAiModel = "agnes-3.0-flash";
    // AI 意境匹配：一首歌的歌词加载后调一次 Agnes，从 10 种意境里挑一个
    // 最贴合歌词情感的，锁住背景不再轮换。moodMatchKey 记这次匹配是给
    // 哪首歌的（epUrl/currentPlayUrl），回来对不上就丢掉；moodMatchedTheme
    // 记挑中的意境（-1 = 还没挑中/失败），STT 开关切换回来时不用重调 AI。
    private String moodMatchKey = "";
    private int moodMatchedTheme = -1;
    // 轮换所有意境（⚙ 设置里切，存 spider_ui）：开 = 不走 AI 锁定，10 秒一个
    // 轮着看全部 10 种意境；关 = 回到 AI 按歌词锁定。默认关。
    private boolean moodRotateAll = false;
    private ArrayList<SttSrtEntry> sttSrtEntries = new ArrayList<SttSrtEntry>();
    // AI 整理批次：原文一句一行即时上屏、永不回改；攒 3 句（或 12 秒）
    // 再发 AI 翻译/纠错成一个段落，另起一行追加在后面。
    private final ArrayList<String> sttAiBatch = new ArrayList<String>();
    // 识别记录：原文行 + 整理段落按上屏顺序记，存 txt 到下载目录。
    // 不要 SRT：声音没录下来，时间戳没用。
    private final ArrayList<String> sttTranscript = new ArrayList<String>();
    private int sttTranscriptSaved = 0;
    private boolean sttFileHeaderWritten = false;
    private final Runnable sttAiFlushRunnable = new Runnable() {
        @Override public void run() { sttAiFlush(); }
    };
    private long sttSentenceStartMs = 0;

    /** SRT 一句：开始/结束毫秒 + 文本 + 对应显示行（AI 纠错回来按行号更新）。 */
    private static class SttSrtEntry {
        long startMs;
        long endMs;
        String text;
        int lineIdx;
        SttSrtEntry(long s, long e, String t, int l) { startMs = s; endMs = e; text = t; lineIdx = l; }
    }
    // 直通分流器的回调：格式记给 SpiderSenseVoice，PCM 入队给识别；识别没开就丢掉。
    private final SpiderSenseVoice.Tap.PcmListener sttPcmListener =
            new SpiderSenseVoice.Tap.PcmListener() {
        @Override
        public void onPcmFormat(int sampleRateHz, int channelCount, int encoding) {
            if (stt != null) stt.onAudioFormat(sampleRateHz, channelCount, encoding);
        }

        @Override
        public void onPcmData(byte[] data, int len) {
            if (stt == null || !sttRunning) return; // stt-video-pcm-fix1
            stt.feedPcmRaw(data, len);
        }
    };
    // 没歌词时不放原图封面，改成古诗词滚动：每行 4 秒，循环播。
    private boolean lrcIsPoetry = false;
    private static final long POETRY_LINE_MS = 4000;
    private static final String[] POETRY_LINES = {
            "静夜思 · 李白", "床前明月光，", "疑是地上霜。", "举头望明月，", "低头思故乡。",
            "春晓 · 孟浩然", "春眠不觉晓，", "处处闻啼鸟。", "夜来风雨声，", "花落知多少。",
            "登鹳雀楼 · 王之涣", "白日依山尽，", "黄河入海流。", "欲穷千里目，", "更上一层楼。",
            "相思 · 王维", "红豆生南国，", "春来发几枝。", "愿君多采撷，", "此物最相思。",
            "江雪 · 柳宗元", "千山鸟飞绝，", "万径人踪灭。", "孤舟蓑笠翁，", "独钓寒江雪。",
            "枫桥夜泊 · 张继", "月落乌啼霜满天，", "江枫渔火对愁眠。", "姑苏城外寒山寺，", "夜半钟声到客船。",
            "悯农 · 李绅", "锄禾日当午，", "汗滴禾下土。", "谁知盘中餐，", "粒粒皆辛苦。",
            "咏鹅 · 骆宾王", "鹅鹅鹅，", "曲项向天歌。", "白毛浮绿水，", "红掌拨清波。",
            "早发白帝城 · 李白", "朝辞白帝彩云间，", "千里江陵一日还。", "两岸猿声啼不住，", "轻舟已过万重山。",
            "望庐山瀑布 · 李白", "日照香炉生紫烟，", "遥看瀑布挂前川。", "飞流直下三千尺，", "疑是银河落九天。"
    };
    private TextView tvTitle;
    // player-title-fix1：视频下方常显片名行 + 集名次行（顶栏会随控制条自动隐藏，
    // 且旧逻辑顶栏只显示集名，片名在播放页无处可见）。
    private TextView tvFilmTitle;
    private TextView tvFilmEp;
    private String lastTitleLog = "";
    private TextView tvCur;
    private TextView tvTotal;
    private SeekBar seekBar;
    // 第 10 期：底部只剩内嵌图标（不要按钮框）：播放、设置、全屏、小窗。
    // 下一集/倍速/后台/换播放器/查看信息都挪进设置弹窗；选集在下面详情区。
    private TextView icPlay;
    private TextView icSettings;
    private TextView icFull;
    private TextView icPip;
    // 第 10 期：暂停时画面中央的大 ▶。
    private TextView tvCenterPlay;
    private LinearLayout centerBar;
    private TextView icCenterPlay;
    private TextView tvResolution;
    private boolean actualEngineKnown = false;
    private boolean longPressSpeed = false;
    // 第 10 期：设置弹窗同一时间只弹一个（防连点）。
    private boolean settingsShown = false;
    private boolean controlsVisible = true;
    private boolean seekDragging = false;
    private double lastDuration = -1;
    private boolean bgMode = false;
    // home-sound-fix1: 主页显示时暂停后台影视/广播播放
    private static java.lang.ref.WeakReference<SpiderMpvPlayerActivity> sInstance;
    public static void pauseForHome() {
        SpiderMpvPlayerActivity a = sInstance == null ? null : sInstance.get();
        if (a == null) { SpiderLog.log("home-sound-fix1 spider player none"); return; }
        a.runOnUiThread(new Runnable() { @Override public void run() {
            boolean wasBg = a.bgMode;
            a.bgMode = false;
            a.pausedByLifecycle = false;
            a.paused = true;
            try { if (a.exoPlayer != null) a.exoPlayer.setPlayWhenReady(false); } catch (Throwable ignored) {}
            try { if (a.mpv != null) a.mpv.setPropertyBoolean("pause", true); } catch (Throwable ignored) {}
            try { a.stopBgKeepAlive(); } catch (Throwable ignored) {}
            try { a.cancelBgNotification(); } catch (Throwable ignored) {}
            try { a.updatePlayBtn(); } catch (Throwable ignored) {}
            SpiderLog.log("home-sound-fix1 spider paused title=" + a.title
                    + " ep=" + a.epName + " bgMode=" + wasBg
                    + " engine=" + (a.isExoActive() ? "media3" : "mpv"));
        }});
    }
    // player-bg-next-fix1：后台保活（前台 Service + WakeLock）与后台
    // 切集失败跳过计数。以前后台只是 moveTaskToBack + 普通通知，
    // 进程进缓存后 OPPO 易冻结，EOF 回调/下一集解析跑不起来。
    private PowerManager.WakeLock bgWakeLock = null;
    private int bgSkipCount = 0;
    private static final double[] SPEEDS = new double[]{0.5, 0.75, 1.0, 1.25, 1.5, 2.0};
    private static final String[] SPEED_LABELS =
            new String[]{"0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};
    private int speedIdx = 2;
    // fongmi-panel-fix1: 缩放/循环/定时/片头片尾
    private int scaleMode = 0;
    private boolean loopPlay = false;
    private int sleepMinutes = 0;
    private Runnable sleepRunnable = null;
    private static final int BG_NOTIF_ID = 1002;
    private static final String BG_CHANNEL_ID = "spider_playback";
    private Handler handler = new Handler();
    private Runnable hideControlsRunnable = new Runnable() {
        @Override
        public void run() {
            hideControls();
        }
    };
    private Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            handler.postDelayed(this, 500);
        }
    };

    // play-history-fix1: 每 10 秒记一次播放历史（暂停/退出另记）
    private Runnable historyRecorder = new Runnable() {
        @Override
        public void run() {
            recordPlayHistory();
            handler.postDelayed(this, 10000);
        }
    };

    private long historyDurationMs() {
        try {
            if (isExoActive() && exoPlayer != null) {
                long d = exoPlayer.getDuration();
                return d > 0 ? d : 0;
            }
            double d = propDouble("duration");
            return d > 0 ? (long) (d * 1000) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private void recordPlayHistory() {
        try {
            if (!fileLoaded) return;
            long pos = sttCurrentPosMs();
            if (pos < 3000) return;
            PlayHistory.Item it = new PlayHistory.Item();
            it.siteKey = siteKey;
            it.siteName = siteName; // source-name-fix1
            it.vodId = vodId;
            it.title = title;
            it.poster = posterUrl;
            it.flag = flag;
            it.epIndex = epIndex;
            it.epName = epName;
            it.epUrl = epUrl; // play-history-fix2
            it.posMs = pos;
            it.durMs = historyDurationMs();
            PlayHistory.record(this, it);
        } catch (Throwable e) {
            SpiderLog.log("play-history-fix1 record fail " + e);
        }
    }

    // 详情页传进来的源信息（下一集、内置播放回跳都需要）。
    private String siteKey = "";
    private String siteName = ""; // source-name-fix1
    private String flag = "";
    private String epUrl = "";
    private String title = "";
    private String epName = "";
    private ArrayList<SpiderHelper.Episode> eps;
    private int epIndex = 0;
    // 第 9 期：详情页传进来的线路和简介信息（下面详情区用）。
    private ArrayList<SpiderHelper.Source> sources;
    private int srcIdx = 0;
    private String vodId = "";
    // player-lines-fix1：切线路解析失败时回退原线路（旧流没停，继续播）。
    private boolean lineSwitchPending = false;
    private int prevSrcIdx = 0;
    private String prevFlag = "";
    private ArrayList<SpiderHelper.Episode> prevEps;
    private int prevEpIndex = 0;
    private String prevEpName = "";
    private String vodContent = "";
    private String vodArea = "";
    private String vodActor = "";
    private String vodYear = "";
    private String vodDirector = "";

    // 老播放页跳过来时只带这一个已解析地址，直接播，不再解析。
    private String playUrl = "";
    // sniff-live-mpvfallback: sniffed live handed over after Media3
    // software+hardware both failed; force mpv, do not bounce back.
    private boolean forceMpvEngine = false;
    // sniff-cdrm-js: external descrambled audio fMP4 (proxy) + marker.
    private String cdrmAudioUrl = "";
    private boolean cdrmJs = false;
    private boolean cdrmAudioAdded = false;
    // 本集实际要播的地址（解析后；parse==1 时这里先是解析链接，嗅探出真地址后再换成它）。
    private String currentPlayUrl = "";
    // 本集是否经过嗅探：新候选地址进来时清零，嗅探回调里置 true（查看信息里显示“嗅探/直链”用）。
    private boolean sniffed = false;
    // fix51：本集的外挂字幕地址（py 音乐源 playerContent 的 subs[0].url，
    // SRT，指向 py 自己起的本地小服务）。解析成功时记下，文件加载完再 sub-add。
    private String currentSubsUrl = "";
    private java.util.ArrayList<String> currentSubsNames = new java.util.ArrayList<String>();
    private java.util.ArrayList<String> currentSubsUrls = new java.util.ArrayList<String>();
    // subs-overlay-fix1: 字幕自己下载解析叠加显示，不进 Exo 媒体源，
    // 免得字幕慢拖住起播
    private TextView subsOverlayView;
    private final java.util.ArrayList<long[]> subsCueTimes = new java.util.ArrayList<long[]>();
    private final java.util.ArrayList<String> subsCueTexts = new java.util.ArrayList<String>();
    private boolean subsOverlayOn = true;
    private final Runnable subsTick = new Runnable() {
        @Override public void run() {
            updateSubsOverlay();
            handler.postDelayed(this, 250);
        }
    };
    // fix55：本集内联 lrc 转成的临时 SRT 文件路径（App 自己把 lrc 转 SRT 写进
    // getCacheDir()，不依赖 py 的本地小服务）。解析成功时在 notePlayLyrics 里
    // 生成，文件加载完 sub-add 这个本地文件；切音质线路后 FILE_LOADED 再触发，
    // 路径还在，重新加一次。currentLrcSrtLen 是 SRT 文本长度（只记日志用）。
    private String currentLrcSrtPath = "";
    private int currentLrcSrtLen = 0;
    // fix71：本集内联 lrc 原文（进音乐播放器对话框时传给 MusicUiManager.open()；
    // 对话框自己不取歌词。notePlayLyrics 里跟着解析结果一起记，换集/换源时一起清）。
    private String currentLrc = "";
    // fix53：本集的多线路（音质线路）：playerContent 的 url 数组解析出的
    // label/url 对。切音质时直接换 URL 播，不重新调 playerContent；切线路后
    // FILE_LOADED 会再触发，currentSubsUrl 还在，外挂字幕自动重新 sub-add。
    private ArrayList<SpiderHelper.PlayLine> qualityLines = new ArrayList<SpiderHelper.PlayLine>();
    private int qualityIdx = 0;
    // bili-quality-fix2：哔哩式清晰度档位在 ep id 的 acceptQuality 列表里
    //（aid+cid+qn列表+名字列表），playerContent 只回首档的单条 data 清单。
    // currentQn 是当前在播档位；切档把目标档排到 ep id 首位重新解析，
    // pendingSeekMs 记切档前进度，起播就绪后 seek 回去保进度。
    private int currentQn = 0;
    private long pendingSeekMs = 0;
    // quality-menu-fix1：onTracksChanged 时缓存的 media3 视频高度档位。
    // 轨道就绪比 STATE_READY 早，fileLoaded 还没置位时打开 ⚙ 也能列全档。
    private java.util.ArrayList<Integer> cachedExoHeights =
            new java.util.ArrayList<Integer>();
    private Map<String, String> playHeaders = new HashMap<String, String>();
    // 本集最近一次解析出的 PlayInfo（切播放器时用，不用重新解析）。
    private SpiderHelper.PlayInfo lastPlayInfo = null;
    // 顶部条里的播放器切换按钮（显示当前引擎：Media3 / mpv）。
    private Button btnEngine;
    private Button btnCast; // dlna-cast-fix1 投屏（顶部条可见，不藏菜单）
    // 预取下一集：本集开始播后，在后台把下一集的播放地址先取好缓存起来，
    // 切到下一集时直接用缓存，秒播。缓存的是 PlayInfo（url/parse/headers），
    // 切集时照常走 playCandidateUrl，直链直接播、parse==1 该嗅探还嗅探。
    private int prefetchedEpIndex = -1;
    // duoju-switch-fix1: 切集耗时分解打点（只多聚）。
    private long duojuSwitchStartMs = 0;
    private long duojuResolveDoneMs = 0;
    private long duojuPrepareMs = 0;
    private boolean duojuRelayHit = false;
    private String exoBuiltHeadersKey = null;
    private SpiderHelper.PlayInfo prefetchedPlayInfo = null;
    private String vodTag = "";
    private boolean quotaGuardLogged = false;
    // fix58：分集头部中继。currentLoadUrl = 实际交给 loadfile 的地址（中继地址或源地址）；
    // currentPlayUrl 还是源地址（重试嗅探、歌词文件名都用它，别动）。
    // relayActive = 正在播本地中继地址；relayBypass = 这集中继已失败过一次，
    // 别再绕回中继（防循环）；换集时清零。
    private String currentLoadUrl = "";
    private boolean relayActive = false;
    private boolean relayBypass = false;
    // hls-relay-fix3: direct url behind the hlsrelay address.
    // fix2 overwrote currentPlayUrl with the relay url, so
    // the relay-fail fallback had no source url left and
    // media3 looped on relay 500s. Keep direct for fallback.
    private String hlsRelayDirectUrl = "";

    private boolean surfaceReady = false;
    private boolean mpvReady = false;
    private boolean fileLoaded = false;
    // playinfo-fix2：实际在播的引擎。data: 清单强制走 Media3，与引擎
    // 偏好无关；以前 isExoActive 只看偏好，偏好 mpv 时信息框误标 mpv
    // 并去读没在播的 mpv 属性，字段全空。playWithExo 置 true，
    // stopExoPlayback（mpv 接管）置 false。
    private boolean exoEngineActive = false;
    private boolean paused = false;
    private boolean openingPlugin = false;
    private boolean pausedByLifecycle = false;
    private boolean destroyed = false;
    private boolean resolving = false;
    // 第 7 期 fix8：本集是否已经 -13 重试嗅探过一次（只重试一次，不循环）。
    // observer 线程写、UI 线程读（重置），用 volatile。
    private volatile boolean retrySniffed = false;
    // sniff-guard-fix1：当前候选地址的 parse 标记。失败重试嗅探只给
    // parse=1 网页地址；parse=0 直链/本地代理失败嗅探无意义。
    private volatile int currentPlayParse = 0;
    // fix80f：本集因本地代理 404 已重新解析的次数（按集号记，最多 3 次）。
    // 之前用 boolean，resolve 成功就清零，等于每解析一次就又能重试，
    // 死 token 多的时候会一直循环。改成按集号计数，换集才清零。
    private volatile int retryResolveCount = 0;
    private volatile int retryResolveEpIndex = -1;
    // 选择框（失败框 / 换播放器框）同一时间只弹一个。
    private boolean dialogShown = false;
    // 第 9 期 fix1：视频信息框同一时间只弹一个（防连点）。
    private boolean infoDialogShown = false;

    // 根布局（第 9 期：竖直 LinearLayout，上面视频窗口、下面详情 ScrollView）。
    // 嗅探 WebView 挂在视频窗口 videoBox 里（SpiderSniffer 要求 FrameLayout）。
    private LinearLayout root;
    // parse==1 时启动的内置 WebView 嗅探器。
    private SpiderSniffer sniffer;
    // fix29：处理中转圈（解析/嗅探/等 MPV 起播时显示，播起来或失败时藏）。
    // 注意 activity_spider_player.xml 里也有个 ProgressBar，但本页 UI 全是
    // 代码建的，那个 XML 从没被 inflate，圈是死的，所以这里代码里再建一个。
    private ProgressBar spinner;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sInstance = new java.lang.ref.WeakReference<SpiderMpvPlayerActivity>(this);
        registerBackCallback();
        // 第 11 期 fix7：小窗不显示 Activity 标题——manifest 的 label 已清空，
        // 这里运行时标题也清掉，防止按运行时标题显示的 ROM 仍有“影视”二字。
        setTitle("");
        aspectMode = loadAspectMode();
        loadSttAiPrefs();
        Intent in = getIntent();
        if (in != null) {
            siteKey = safeStr(in.getStringExtra("siteKey"));
            siteName = safeStr(in.getStringExtra("siteName")); // source-name-fix1
            if (siteName.length() == 0) siteName = PlayHistory.fallbackName(siteKey);
            flag = safeStr(in.getStringExtra("flag"));
            epUrl = safeStr(in.getStringExtra("epUrl"));
            title = safeStr(in.getStringExtra("title"));
            epName = safeStr(in.getStringExtra("epName"));
            playUrl = safeStr(in.getStringExtra("playUrl"));
            // 第 11 期 fix9：纯音频播放时显示的封面（详情页传 poster；老播放页
            // 跳过来没有这个 extra，空着就行，播放页保持黑屏）。
            posterUrl = safeStr(in.getStringExtra("poster"));
            epIndex = in.getIntExtra("epIndex", 0);
            // 老播放页跳过来的直传路径带的 header（没有就不设）。
            String extraUa = safeStr(in.getStringExtra("userAgent"));
            String extraRef = safeStr(in.getStringExtra("referer"));
            if (extraUa.length() > 0) playHeaders.put("User-Agent", extraUa);
            if (extraRef.length() > 0) playHeaders.put("Referer", extraRef);
            // sniff-live-mpvfallback: direct sniffed media also carries
            // its cookie and the force-mpv marker.
            String extraCookie = safeStr(in.getStringExtra("cookie"));
            if (extraCookie.length() > 0) playHeaders.put("Cookie", extraCookie);
            forceMpvEngine = in.getBooleanExtra("forceMpv", false);
            cdrmAudioUrl = safeStr(in.getStringExtra("audioUrl"));
            cdrmJs = in.getBooleanExtra("cdrmJs", false);
            if (forceMpvEngine) {
                SpiderLog.log("sniff-live-mpvfallback force mpv direct play");
            }
            // parcel-fix1: 大数据从静态 holder 取；进程重建取不到时
            // 回落旧 Intent extra，再不行用 epUrl 拼单集，不崩。
            PlayerPayloadHolder.Payload payload =
                    PlayerPayloadHolder.take(in.getLongExtra("payloadToken", 0));
            if (payload != null) {
                eps = payload.eps;
                sources = payload.sources;
            } else {
                try {
                    Object o = in.getSerializableExtra("eps");
                    if (o instanceof ArrayList) {
                        eps = (ArrayList<SpiderHelper.Episode>) o;
                    }
                } catch (Throwable ignored) {
                }
            }
            if ((eps == null || eps.isEmpty()) && epUrl.length() > 0) {
                eps = new ArrayList<SpiderHelper.Episode>();
                SpiderHelper.Episode single = new SpiderHelper.Episode();
                single.name = epName.length() > 0 ? epName : "播放";
                single.url = epUrl;
                eps.add(single);
                epIndex = 0;
                SpiderLog.log("parcel-fix1 payload fallback single ep");
            }
            // 第 9 期：详情页传进来的线路和简介信息；缺哪个下面对应区就隐藏，不崩。
            vodContent = safeStr(in.getStringExtra("vodContent"));
            vodArea = safeStr(in.getStringExtra("vodArea"));
            vodActor = safeStr(in.getStringExtra("vodActor"));
            vodYear = safeStr(in.getStringExtra("vodYear"));
            vodDirector = safeStr(in.getStringExtra("vodDirector"));
            vodTag = safeStr(in.getStringExtra("vodTag"));
            srcIdx = in.getIntExtra("srcIdx", 0);
            vodId = safeStr(in.getStringExtra("vodId"));
            // play-history-fix1: 历史续播位置，起播就绪后 seek 过去
            long resumePosMs = in.getLongExtra("resumePosMs", 0);
            if (resumePosMs > 3000) {
                pendingSeekMs = resumePosMs;
                SpiderLog.log("play-history-fix1 resume seek ms=" + resumePosMs);
            }
            // 详情页传来的海报主色（没有就是 0，后面按海报自己算）。
            ambientTop = in.getIntExtra("ambientTop", 0);
            ambientBottom = in.getIntExtra("ambientBottom", 0);
            ambientChipBg = in.getIntExtra("ambientChipBg", 0);
            ambientChipStroke = in.getIntExtra("ambientChipStroke", 0);
            if (sources == null) {
                try {
                    Object so = in.getSerializableExtra("sources");
                    if (so instanceof ArrayList) {
                        sources = (ArrayList<SpiderHelper.Source>) so;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        String logUrl = epUrl.length() > 0 ? epUrl : playUrl;
        if (logUrl.length() > 120) logUrl = logUrl.substring(0, 120);
        SpiderLog.log("native mpvplayer open site=" + siteKey + " flag=" + flag
                + " ep=" + epName + " idx=" + epIndex + " url=" + logUrl);
        SpiderLog.log("player-lines-fix1 open sources="
                + (sources == null ? 0 : sources.size())
                + " srcIdx=" + srcIdx + " flag=" + flag);

        // 第 7 期 fix7：和家里三个 XML 页一样，内容不压状态栏/导航栏。
        // 这页是代码建布局，之前没这段设置，画面直接顶到状态栏下面。
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(0xFF000000);
            getWindow().setNavigationBarColor(0xFF000000);
        }

        theme = SpiderTheme.load(this);
        // 第 9 期：上下结构——上面视频窗口、下面详情（选集/线路/简介/信息）。
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        // player-bg-gradient-fix1: 播放背景渐变预设（影视设置可选）。
        root.setBackground(playerBgGradient());
        videoBox = new FrameLayout(this);
        videoBox.setBackgroundColor(0xFF000000);
        surfaceView = new SurfaceView(this);
        videoBox.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // Media3 画面：PlayerView，和 surfaceView 共用 videoBox；不用它自带的
        // 控制器（本页有自己的 bottomBar），也不用它自带的缓冲圈（本页有 spinner）。
        exoPlayerView = (PlayerView) LayoutInflater.from(this).inflate(R.layout.view_media3_player_surface, videoBox, false);
        exoPlayerView.setUseController(false);
        exoPlayerView.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER);
        exoPlayerView.setVisibility(View.GONE);
        // 点按显隐控制栏 + 上下滑切集（同一套手势，见 installSwipeGesture）。
        installSwipeGesture(exoPlayerView);
        videoBox.addView(exoPlayerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // 动态背景：深色渐变 + 漂浮光斑，纯音频+歌词时才显示；盖在 surface
        // 上面、封面和歌词下面；点它和点画面一样切换控制条显/隐。
        lyricsBg = new LyricsBgView(this);
        lyricsBg.setVisibility(View.GONE);
        lyricsBg.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleControls();
            }
        });
        videoBox.addView(lyricsBg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // 第 11 期 fix9：纯音频封面图（FIT_CENTER 按比例居中、不拉伸），默认隐藏；
        // 盖在 surface 上面、控制条下面，有视频画面时再藏起来。
        ivCover = new ImageView(this);
        ivCover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivCover.setVisibility(View.GONE);
        videoBox.addView(ivCover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        // 歌词浮层：铺满 videoBox（和音乐播放器一样，歌词列表占满画面区），
        // 默认隐藏；点它和点画面一样切换控制条显/隐。转圈盖在它上面。
        // 里面是 ScrollView + 全部歌词行（滚动列表），上下边缘渐隐。
        lyricsOverlay = new LinearLayout(this);
        lyricsOverlay.setOrientation(LinearLayout.VERTICAL);
        lyricsOverlay.setVisibility(View.GONE);
        float density = getResources().getDisplayMetrics().density;
        lyricsOverlay.setPadding((int) (16 * density), 0,
                (int) (16 * density), 0);
        lrcScroll = new ScrollView(this);
        lrcScroll.setVerticalScrollBarEnabled(false);
        lrcScroll.setVerticalFadingEdgeEnabled(true);
        lrcScroll.setFadingEdgeLength((int) (60 * density));
        // 点按出控制条：ScrollView 的 OnClickListener 不可靠（它要先判滚动，
        // 手指点按常被当成滚动开头吃掉，按钮就出不来），这里自己判点按——
        // 按下+抬起位移小（<12dp）、时间短（<500ms）就是点按，切控制条显/隐；
        // 滑动时放行，ScrollView 正常滚动。点按被吃掉，ScrollView 的
        // OnClickListener 不会再触发，不会重复切换。
        lrcScroll.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private long downMs;
            @Override public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getX();
                        downY = ev.getY();
                        downMs = SystemClock.uptimeMillis();
                        return false;
                    case MotionEvent.ACTION_UP: {
                        float dx = ev.getX() - downX;
                        float dy = ev.getY() - downY;
                        float slop = 12 * getResources().getDisplayMetrics().density;
                        long dt = SystemClock.uptimeMillis() - downMs;
                        if (dx * dx + dy * dy < slop * slop && dt < 500) {
                            toggleControls();
                            return true;
                        }
                        return false;
                    }
                    default:
                        return false;
                }
            }
        });
        lrcList = new LinearLayout(this);
        lrcList.setOrientation(LinearLayout.VERTICAL);
        lrcList.setGravity(Gravity.START); // stt-text-fix1 左对齐不截字
        lrcScroll.addView(lrcList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        lyricsOverlay.addView(lrcScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        sttTransView = new TextView(this);
        sttTransView.setTextColor(0xFFFFE9A8);
        sttTransView.setTextSize(15);
        sttTransView.setLineSpacing(0, 1.25f);
        // stt-trans-scroll-fix1: 固定高度可滚动，看完整翻译
        sttTransView.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        sttTransView.setVerticalScrollBarEnabled(true);
        sttTransView.setBackgroundColor(0xB3000000);
        int pad = (int) (10 * density);
        sttTransView.setPadding(pad, pad, pad, pad);
        sttTransView.setVisibility(View.GONE);
        LinearLayout.LayoutParams transLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (190 * density));
        transLp.setMargins(0, (int) (6 * density), 0, (int) (8 * density));
        lyricsOverlay.addView(sttTransView, transLp);
        lyricsOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleControls();
            }
        });
        videoBox.addView(lyricsOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        subsOverlayView = new TextView(this);
        subsOverlayView.setTextColor(0xFFFFFFFF);
        subsOverlayView.setTextSize(subsTextSize()); // subs-setting-fix1
        subsOverlayView.setGravity(Gravity.CENTER);
        subsOverlayView.setShadowLayer(4, 1, 1, 0xFF000000);
        subsOverlayView.setBackgroundColor(0x66000000);
        subsOverlayView.setPadding(24, 8, 24, 8);
        subsOverlayView.setVisibility(View.GONE);
        FrameLayout.LayoutParams subsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        subsLp.bottomMargin = (int) (subsBottomDp() * density);
        videoBox.addView(subsOverlayView, subsLp);
        // fix29：处理中转圈——大号 indeterminate，居中盖在 surface 上面；
        // 默认藏起来，解析/嗅探/等起播时显示，播起来或失败时藏。
        spinner = new ProgressBar(this, null, android.R.attr.progressBarStyleLarge);
        spinner.setVisibility(View.GONE);
        try {
            if (spinner.getIndeterminateDrawable() != null) {
                spinner.getIndeterminateDrawable().setColorFilter(theme.accent,
                        PorterDuff.Mode.SRC_IN);
            }
        } catch (Throwable ignored) {
        }
        videoBox.addView(spinner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(videoBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, defaultVideoHeight()));
        setContentView(root);

        // 第 8 期：点画面切换控制条显/隐（TVBox 做法）；播放/暂停改由按钮控制。
        // 上下滑切集并进同一套手势（点按判定不变，见 installSwipeGesture）。
        installSwipeGesture(surfaceView);

        // 顶部悬浮条：返回 + 标题，半透明黑底，贴顶部。
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBackgroundColor(0xCC000000);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.TOP);
        Button btnBack = new Button(this);
        btnBack.setText("←");
        btnBack.setTextSize(18);
        btnBack.setTextColor(0xFFFFFFFF);
        btnBack.setBackgroundColor(0x00000000);
        btnBack.setMinHeight(0);
        btnBack.setMinWidth(0);
        btnBack.setPadding(dp(12), 0, dp(8), 0);
        btnBack.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        tvTitle = new TextView(this);
        tvTitle.setTextSize(15);
        tvTitle.setTextColor(0xFFFFFFFF);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        titleLp.leftMargin = dp(4);
        titleLp.rightMargin = dp(12);
        tvTitle.setLayoutParams(titleLp);
        topBar.addView(btnBack);
        topBar.addView(tvTitle);
        // resolution-overlay-fix1: 分辨率显示在顶栏，点画面唤起时看得见。
        tvResolution = new TextView(this);
        tvResolution.setTextSize(13);
        tvResolution.setTextColor(0xFF9E9E9E);
        tvResolution.setPadding(dp(4), 0, dp(4), 0);
        topBar.addView(tvResolution);
        // 播放器切换：显示当前引擎，点一下切到另一个播本集（默认 Media3）。
        btnEngine = new Button(this);
        btnEngine.setText("▶");
        btnEngine.setTextSize(16);
        btnEngine.setTextColor(0xFFFFFFFF);
        btnEngine.setBackgroundColor(0x00000000);
        btnEngine.setMinHeight(0);
        btnEngine.setMinWidth(0);
        btnEngine.setPadding(dp(8), 0, dp(12), 0);
        btnEngine.setLayoutParams(new LinearLayout.LayoutParams(
                dp(40), ViewGroup.LayoutParams.MATCH_PARENT));
        btnEngine.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchEngine();
            }
        });
        topBar.addView(btnEngine);
        // dlna-cast-fix1: 影视播放页可见投屏按钮，第一眼看得见。
        btnCast = new Button(this);
        btnCast.setText("⧉");
        btnCast.setTextSize(18);
        btnCast.setTextColor(0xFFFFFFFF);
        btnCast.setBackgroundColor(0x00000000);
        btnCast.setMinHeight(0);
        btnCast.setMinWidth(0);
        btnCast.setPadding(dp(4), 0, dp(4), 0);
        btnCast.setLayoutParams(new LinearLayout.LayoutParams(
                dp(40), ViewGroup.LayoutParams.MATCH_PARENT));
        DlnaCast.updateButton(btnCast);
        btnCast.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCastDialog();
            }
        });
        topBar.addView(btnCast);
        // stt-top-btn-fix1: 投屏旁字幕按钮，常用直达
        Button btnStt = new Button(this);
        btnStt.setText("☰");
        btnStt.setTextSize(18);
        btnStt.setTextColor(0xFFFFFFFF);
        btnStt.setBackgroundColor(0x00000000);
        btnStt.setMinHeight(0);
        btnStt.setMinWidth(dp(36));
        btnStt.setPadding(dp(2), 0, dp(6), 0);
        btnStt.setLayoutParams(new LinearLayout.LayoutParams(
                dp(40), ViewGroup.LayoutParams.MATCH_PARENT));
        btnStt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setSttEnabled(!sttEnabled); }
        });
        topBar.addView(btnStt);
        // music-ours-fix1: 捡的音乐so 走我们的播放页时，顶栏 ♪
        // 一键切到音乐播放器（MusicUiManager，整份歌单切歌）；
        // ⚙ 里原有的「音乐播放器」入口保留。
        if (getIntent() != null
                && getIntent().getBooleanExtra("musicOurs", false)) {
            Button btnMusicPlayer = new Button(this);
            btnMusicPlayer.setText("\u266a");
            btnMusicPlayer.setTextSize(18);
            btnMusicPlayer.setTextColor(0xFFFFFFFF);
            btnMusicPlayer.setBackgroundColor(0x00000000);
            btnMusicPlayer.setMinHeight(0);
            btnMusicPlayer.setMinWidth(0);
            btnMusicPlayer.setPadding(dp(4), 0, dp(6), 0);
            btnMusicPlayer.setLayoutParams(new LinearLayout.LayoutParams(
                    dp(40), ViewGroup.LayoutParams.MATCH_PARENT));
            btnMusicPlayer.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    SpiderLog.log("music-ours-fix1 switch to music player ep="
                            + epName + " idx=" + epIndex);
                    enterMusicPlayer();
                }
            });
            topBar.addView(btnMusicPlayer);
        }
        updateEngineButton();
        videoBox.addView(topBar, topLp);
        updateTitle();

        // 第 10 期：底部只剩一行内嵌图标（不要两行按钮框），半透明黑底盖在画面底部：
        // [▶/❚❚ 播放暂停] [当前时间] [SeekBar] [总时间] [⚙ 设置] [⛶ 全屏] [❐ 小窗]。
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(0xCC000000);
        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        bottomBar.setPadding(dp(4), dp(6), dp(4), dp(6));
        icPlay = makeIcon("❚❚");
        icPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePause();
                scheduleAutoHide();
            }
        });
        bottomBar.addView(icPlay);
        tvCur = new TextView(this);
        tvCur.setText("00:00");
        tvCur.setTextSize(12);
        tvCur.setTextColor(0xFFFFFFFF);
        tvCur.setMinWidth(dp(44));
        tvCur.setGravity(Gravity.CENTER);
        tvTotal = new TextView(this);
        tvTotal.setText("00:00");
        tvTotal.setTextSize(12);
        tvTotal.setTextColor(0xFFFFFFFF);
        tvTotal.setMinWidth(dp(44));
        tvTotal.setGravity(Gravity.CENTER);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setEnabled(false);
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        seekLp.leftMargin = dp(4);
        seekLp.rightMargin = dp(4);
        seekBar.setLayoutParams(seekLp);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && lastDuration > 0) {
                    tvCur.setText(fmtTime(progress / 1000.0 * lastDuration));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                seekDragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                seekDragging = false;
                if (lastDuration <= 0) return;
                double sec = sb.getProgress() / 1000.0 * lastDuration;
                if (isExoActive()) {
                    try {
                        exoPlayer.seekTo((long) (sec * 1000));
                        SpiderLog.log("native mpvplayer media3 seek to " + sec);
                    } catch (Throwable e) {
                        Toast.makeText(SpiderMpvPlayerActivity.this,
                                "定位失败", Toast.LENGTH_SHORT).show();
                    }
                } else {
                    if (mpv == null) return;
                    try {
                        mpv.command(new String[]{"seek", String.valueOf(sec), "absolute"});
                        SpiderLog.log("native mpvplayer seek to " + sec);
                    } catch (Throwable e) {
                        Toast.makeText(SpiderMpvPlayerActivity.this,
                                "定位失败", Toast.LENGTH_SHORT).show();
                    }
                }
                scheduleAutoHide();
            }
        });
        bottomBar.addView(tvCur);
        bottomBar.addView(seekBar);
        bottomBar.addView(tvTotal);
        icSettings = makeIcon("⚙");
        icSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsDialog();
                scheduleAutoHide();
            }
        });
        icFull = makeIcon("⛶");
        icFull.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleFullscreen();
                scheduleAutoHide();
            }
        });
        icPip = makeIcon("❐");
        icPip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterPip();
                scheduleAutoHide();
            }
        });
        bottomBar.addView(icSettings);
        bottomBar.addView(icFull);
        bottomBar.addView(icPip);
        // fix12：比例按钮（自动 / 4:3 / 16:9 / 全框），点一下循环切一档。
        icAspect = makeIcon(ASPECT_LABELS[aspectMode]);
        icAspect.setTextSize(13);
        icAspect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleAspectMode();
                scheduleAutoHide();
            }
        });
        bottomBar.addView(icAspect);
        videoBox.addView(bottomBar, bottomLp);
        // 第 10 期：暂停时画面中央的大 ▶（播起来就藏；点它恢复播放）。
        tvCenterPlay = new TextView(this);
        tvCenterPlay.setText("▶");
        tvCenterPlay.setTextSize(64);
        tvCenterPlay.setTextColor(0xCCFFFFFF);
        tvCenterPlay.setGravity(Gravity.CENTER);
        tvCenterPlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams centerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        tvCenterPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePause();
                scheduleAutoHide();
            }
        });
        videoBox.addView(tvCenterPlay, centerLp);
        // controls-overlay-fix1: 中间控制组（上一集/暂停/下一集），
        // 随控制层显隐，照原始 TVBox。
        centerBar = new LinearLayout(this);
        centerBar.setOrientation(LinearLayout.HORIZONTAL);
        centerBar.setGravity(Gravity.CENTER);
        TextView icPrev = makeIcon("⏮");
        icPrev.setTextSize(28);
        icPrev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (epIndex > 0) playEpisode(epIndex - 1);
                scheduleAutoHide();
            }
        });
        icCenterPlay = makeIcon("❚❚");
        icCenterPlay.setTextSize(34);
        icCenterPlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                togglePause();
                scheduleAutoHide();
            }
        });
        TextView icNext = makeIcon("⏭");
        icNext.setTextSize(28);
        icNext.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                playNext();
                scheduleAutoHide();
            }
        });
        centerBar.addView(icPrev);
        centerBar.addView(icCenterPlay);
        centerBar.addView(icNext);
        videoBox.addView(centerBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        buildDetailSections();
        initAmbient();
        applyFullscreenLayout();
        showControls();
        handler.post(progressUpdater);
        handler.postDelayed(historyRecorder, 10000); // play-history-fix1

        holder = surfaceView.getHolder();
        holder.addCallback(this);

        if (epUrl.length() > 0) {
            // 详情页进来的：先解析出直链，再建 MPV。
            setButtonsEnabled(false);
            resolveEpisode(epUrl, epIndex);
        } else if (playUrl.length() > 0) {
            // 老播放页跳过来的直接地址：是媒体就直接播，不是就嗅探。
            currentPlayUrl = playUrl;
            playCandidateUrl(playUrl, 0);
        } else {
            SpiderLog.log("native mpvplayer fail no url");
            Toast.makeText(this, "没有可播放的链接", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void setButtonsEnabled(final boolean enabled) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (icPlay != null) icPlay.setEnabled(enabled);
                if (icSettings != null) icSettings.setEnabled(enabled);
                if (icFull != null) icFull.setEnabled(enabled);
                if (icPip != null) icPip.setEnabled(enabled);
                if (icAspect != null) icAspect.setEnabled(enabled);
            }
        });
    }

    // ---------------------------------------------------------------------------------------------
    // 取播放地址（后台线程调 spider；照搬 SpiderPlayerActivity.loadPlayUrl 的写法）
    // ---------------------------------------------------------------------------------------------

    /** 解析某一集的地址。第一集进页时调一次；点“下一集”切集时再调一次。 */
    // fix29：处理中转圈。显示/隐藏都在主线程调（resolveEpisode 的后台线程
    // 不直接碰 View，show 由主线程的调用点负责）。
    private void showSpinner() {
        if (spinner != null) spinner.setVisibility(View.VISIBLE);
    }

    private void hideSpinner() {
        if (spinner != null) spinner.setVisibility(View.GONE);
    }

    // fix80g/sniff-guard-fix1：是不是蜘蛛的本地代理地址
    // （127.0.0.1/localhost，比如汽水 41863/audio/xxx、华视影院
    // /proxy?do=py&type=m3u8）。探活、mime 判定、嗅探守卫共用
    // 这一处，勿再新增同名方法（#184/#185 重复定义编译失败）。
    private static boolean isLocalProxyUrl(String url) {
        if (url == null || url.length() == 0) return false;
        String lower = url.toLowerCase(Locale.US);
        return lower.startsWith("http://127.0.0.1:")
                || lower.startsWith("https://127.0.0.1:")
                || lower.startsWith("http://localhost:")
                || lower.startsWith("https://localhost:");
    }

    // fix80g：探一下本地代理 token 是不是活的。只取第 1 个字节（Range 0-0），
    // 活的回 200/206，死的回 404。带上解析时拿到的 header（比如 User-Agent），
    // 不带可能误判。3 秒超时，探不通按死的算（重解析拿新 token）。
    // 只在后台线程调，不卡界面；失败只记日志不抛异常。
    // py-proxy-fix8: return the HTTP code (-1 on timeout/error)
    // instead of a boolean. A slow upstream signing call makes
    // the probe time out while the token is perfectly alive
    // (yangshipin 2026-12-10 19:11: probe 8s timeout, judged
    // token dead, re-resolved, probed again, looped 3 times
    // before finally playing). Timeout/5xx must never trigger
    // a re-resolve; only an explicit 4xx says the token died.
    private static int probeLocalProxyCode(String url, Map<String, String> headers) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            // py-proxy-fix4: cold py proxy first fetch can take
            // over 3s (yangshipin probe SocketTimeout, then a
            // pointless re-resolve); 8s read. No Range header:
            // probing an m3u8 proxy with Range bytes=0-0 forwards
            // range semantics upstream for no benefit.
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(8000);
            conn.setRequestMethod("GET");
            // py-proxy-fix7: mark probe so the proxy can answer
            // from its playlist cache instead of burning another
            // upstream signing call for a liveness check.
            conn.setRequestProperty("X-Wm-Probe", "1");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = conn.getResponseCode();
            SpiderLog.log("py-proxy-fix8 probe local proxy code=" + code);
            return code;
        } catch (Throwable e) {
            SpiderLog.log("py-proxy-fix8 probe local proxy fail: " + e);
            return -1;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * host-compat-audit1: playerContent fields SpiderHelper
     * drops. FongMi Result carries "sub" (list of
     * {url,name,lang,format}) for external subtitles and
     * "danmaku" (danmu xml url). We have no danmaku renderer:
     * log it as unsupported instead of silently discarding, so
     * a source that plays with danmu in TVBox is diagnosable.
     * A "sub" first entry fills subsUrl when the music-style
     * "subs" field gave nothing. Values are never logged.
     */
    private static SpiderHelper.PlayInfo parsePlayCompat(String json) {
        SpiderHelper.PlayInfo info = SpiderHelper.parsePlay(json);
        try {
            JSONObject obj = new JSONObject(json == null ? "{}" : json);
            SpiderLog.log("play-json-keys " + obj.names());
            String danmaku = obj.optString("danmaku", "");
            if (danmaku != null && danmaku.length() > 0) {
                SpiderLog.log("host-compat-audit1 danmaku unsupported len="
                        + danmaku.length());
            }
            if (info.subsUrl == null || info.subsUrl.length() == 0) {
                Object sub = obj.opt("sub");
                String subUrl = "";
                if (sub instanceof JSONArray && ((JSONArray) sub).length() > 0) {
                    JSONObject first = ((JSONArray) sub).optJSONObject(0);
                    if (first != null) subUrl = first.optString("url", "");
                } else if (sub instanceof String) {
                    subUrl = (String) sub;
                }
                if (subUrl != null && subUrl.length() > 0) {
                    info.subsUrl = subUrl;
                    SpiderLog.log("host-compat-audit1 sub field used len="
                            + subUrl.length());
                }
            }
        } catch (Throwable ignored) {
        }
        return info;
    }

    private void resolveEpisode(String targetEpUrlIn, final int targetIndex) {
        // sniff-cdrm-js-fix2: direct sniffed play (incl. cdrm proxy
        // stream) has no spider site; resolving it only produced
        // site-not-found dialogs over a playing stream.
        if (forceMpvEngine && siteKey.length() == 0 && playUrl.length() > 0) {
            SpiderLog.log("sniff-cdrm-js skip resolve direct play");
            return;
        }
        // bili-quality-fix2：ep id 带多档 acceptQuality 时，按记住的偏好
        // 档位把该档排到首位再解析（蜘蛛只回首档清单）；没偏好/档不在
        // 列表里就原样。日志打档数与当前档，不打 cookie。
        final String targetEpUrl = applyRememberedQn(targetEpUrlIn);
        final boolean forceFreshResolve = forceFreshNextResolve;
        forceFreshNextResolve = false;
        if (!forceFreshResolve) { freshRetryDone = false; freshRetryCount = 0; }
        resolving = true;
        showSpinner();
        setButtonsEnabled(false);
        SpiderLog.log("native mpvplayer resolve start flag=" + flag + " ep=" + epName
                + " idx=" + targetIndex);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SiteApi api = SpiderHelper.getApi(SpiderMpvPlayerActivity.this);
                    if (api == null) {
                        postResolveFail("SiteApi 拿不到");
                        return;
                    }
                    // fix80g：本地代理 token 常是死的（蜘蛛 token 服务不稳，
                    // 实测 3 个里 2 个 404），开播前先在后台线程探一下；
                    // 死的就地重解析拿新 token，最多 3 次。这样 mpv 永远
                    // 拿不到死 token，不会 404、不会触发崩溃的重试，
                    // 用户也看不到弹错，只是起播慢一拍。
                    SpiderHelper.PlayInfo info = null;
                    String err = "";
                    // py-proxy-fix8: parse=0 local-proxy urls go
                    // straight to the player like TVBox (no probe
                    // at all). The probe itself burned an upstream
                    // signing call and, when that call ran over
                    // the 8s read timeout, was misjudged as a dead
                    // token, forcing a re-resolve loop (3 probes,
                    // ~24s) before playback even started. For
                    // other local-proxy urls keep one probe, but
                    // only an explicit 4xx (not 503/timeout/5xx)
                    // re-resolves, and only once.
                    for (int attempt = 0; attempt < 2; attempt++) {
                        // py-proxy-fix7: first attempt reuses the
                        // detail-prefetch result (30s cache); only a
                        // dead probe forces a fresh signature.
                        // ole-fix1: always fresh at play time (TVBox
                        // contract); 30s cache only served prefetched
                        // signed urls that CDN then 403/EOF.
                        String json = api.playerContent(siteKey, flag, targetEpUrl, "[]",
                                true);
                        err = api.getLastError();
                        info = parsePlayCompat(json);
                        SpiderLog.log("native mpvplayer playerContent done hasUrl="
                                + (info.url.length() > 0) + " parse=" + info.parse + " err=" + err + " attempt=" + (attempt + 1));
                        if (info.url.length() == 0) break;
                        if (!isLocalProxyUrl(info.url)) break;
                        if (info.parse == 0) {
                            SpiderLog.log("py-proxy-fix8 parse=0 local proxy, skip probe, play direct");
                            break;
                        }
                        int probeCode = probeLocalProxyCode(info.url, info.headers);
                        if (probeCode < 400 || probeCode >= 500) break;
                        SpiderLog.log("py-proxy-fix8 probe 4xx code=" + probeCode
                                + ", token dead, re-resolve once");
                        info = null;
                    }
                    if (info == null) {
                        // 探活 4xx 两次，兜底再解析一次（不管死活都交给播放器，别卡死）。
                        String json = api.playerContent(siteKey, flag, targetEpUrl, "[]", true);
                        err = api.getLastError();
                        info = parsePlayCompat(json);
                        SpiderLog.log("native mpvplayer playerContent fallback hasUrl="
                                + (info.url.length() > 0) + " parse=" + info.parse + " err=" + err);
                    }
                    // 冷启动自愈：恢复进播放页时可能先拿到 verify 建的内置
                    // 3 站 SiteApi（线路还没应用），playerContent 报
                    // "site not found"、空 url 白弹失败框。照详情页模式
                    // 强制重拉一次当前线路（重建共用 SiteApi）再重试一次；
                    // 重试还失败就按原样弹框，不循环。
                    if ((info == null || info.url.length() == 0)
                            && err != null && err.contains("site not found")) {
                        SpiderLog.log("native mpvplayer site not found, forcing line re-apply and retry site=" + siteKey);
                        SpiderLine.applyLineForced(SpiderMpvPlayerActivity.this);
                        SiteApi api2 = SpiderHelper.getApi(SpiderMpvPlayerActivity.this);
                        if (api2 != null) {
                            String json = api2.playerContent(siteKey, flag, targetEpUrl, "[]");
                            err = api2.getLastError();
                            info = parsePlayCompat(json);
                            SpiderLog.log("native mpvplayer playerContent retry hasUrl="
                                    + (info.url.length() > 0) + " parse=" + info.parse + " err=" + err);
                        }
                    }
                    final SpiderHelper.PlayInfo finalInfo = info;
                    final String finalErr = err;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing()) return;
                            resolving = false;
                            if (finalInfo.url.length() == 0) {
                                if (revertLineSwitchIfPending("empty url")) return;
                                showFailDialog("没有拿到播放地址"
                                        + (finalErr.length() > 0 ? "\n" + finalErr : ""));
                                return;
                            }
                            lineSwitchPending = false;
                            duojuResolveDoneMs = System.currentTimeMillis();
                            playHeaders = finalInfo.headers == null
                                    ? new HashMap<String, String>() : finalInfo.headers;
                            currentPlayFormat = finalInfo.format == null
                                    ? "" : finalInfo.format;
                            epUrl = targetEpUrl;
                            epIndex = targetIndex;
                            // hls-relay-fix3: do NOT clear
                            // relayBypass here -- fresh re-resolve
                            // of the SAME episode after a relay
                            // failure would re-register relay and
                            // loop. Episode jump clears it.
                            currentPlayUrl = finalInfo.url;
                            notePlayLyrics(finalInfo);
                            notePlayLines(finalInfo);
                            // 第 7 期 fix8：新一集重新解析成功，重试标志清零；
                            // 只打 header 的 key 名（值里可能有 token，不打）。
                            retrySniffed = false;
                            StringBuilder headerKeys = new StringBuilder();
                            if (finalInfo.headers != null) {
                                for (String k : finalInfo.headers.keySet()) {
                                    if (k == null) continue;
                                    if (headerKeys.length() > 0) headerKeys.append(", ");
                                    headerKeys.append(k);
                                }
                            }
                            SpiderLog.log("native mpvplayer headers keys=["
                                    + headerKeys.toString() + "]");
                            // bili-quality-fix1：cookie 只打长度不打值，
                            // 判别蜘蛛有没有把登录 cookie 带进 headers。
                            String cookieVal = finalInfo.headers == null ? null
                                    : finalInfo.headers.get("Cookie");
                            if (cookieVal == null && finalInfo.headers != null) {
                                cookieVal = finalInfo.headers.get("cookie");
                            }
                            SpiderLog.log("bili-quality-fix1 cookieLen="
                                    + (cookieVal == null ? -1 : cookieVal.length()));
                            // ole-fix1: header values diag (no secrets):
                            // referer host + ua length/prefix only.
                            try {
                                String refV = finalInfo.headers == null ? null
                                        : finalInfo.headers.get("Referer");
                                String uaV = finalInfo.headers == null ? null
                                        : finalInfo.headers.get("User-Agent");
                                String refHost = "";
                                if (refV != null) {
                                    try { refHost = new java.net.URL(refV).getHost(); }
                                    catch (Throwable ignored2) { refHost = "unparsed"; }
                                }
                                SpiderLog.log("ole-fix1 headers refererHost=" + refHost
                                        + " uaLen=" + (uaV == null ? -1 : uaV.length())
                                        + " uaPrefix=" + (uaV == null ? ""
                                                : uaV.substring(0, Math.min(20, uaV.length()))));
                            } catch (Throwable ignored) {
                            }
                            lastPlayInfo = finalInfo;
                            updateEngineButton();
                            // 引擎在本页内选：playCandidateUrl 按 SpiderPlayerPrefs
                            // 选引擎——Media3 用本页的 ExoPlayer，mpv 走老路。
                            // parse==1 要嗅探才能出真地址，嗅探本身走 mpv 的
                            // 内置 WebView，嗅到直链后再按引擎播。
                            // 第 7 期 fix7：parse==1 不再直接跳过——先看地址本身是不是
                            // 媒体，是就直接播；不是就启动内置 WebView 嗅探出真地址再播。
                            // ysp-relay-fix1: live direct signed HLS
                            // goes through host relay (headers,
                            // segment cache, stale playlist, 403
                            // backoff) instead of media3 hitting
                            // the signed CDN and 403ing every
                            // 15-30s. VOD/other sources unchanged.
                            String playUrl = finalInfo.url;
                            try {
                                String low = playUrl == null ? ""
                                        : playUrl.toLowerCase(Locale.US);
                                // hls-relay-fix2: ALL parse=0 HLS
                                // (live+VOD: guazi/ole/yangshipin)
                                // via host relay with spider
                                // headers. media3 DefaultHttpData-
                                // Source differs from TVBox OkHttp
                                // (redirects/EOF/403); relay uses
                                // manual redirects + empty retry.
                                boolean hlsLike = low.contains(".m3u8")
                                        || (finalInfo.format != null
                                        && finalInfo.format.toLowerCase(Locale.US)
                                                .contains("mpegurl"));
                                // tvbox-align-fix1: TVBox/FongMi
                                // plays parse=0 HLS direct via
                                // OkHttpDataSource, no relay. The
                                // relay retried the same signed
                                // URL and burned it (ole EOF /
                                // guazi 403). Direct + OkHttp
                                // datasource below is the contract.
                                if (finalInfo.parse == 0 && hlsLike
                                        && (low.startsWith("http://")
                                        || low.startsWith("https://"))
                                        && !isLocalProxyUrl(playUrl)) {
                                    hlsRelayDirectUrl = playUrl;
                                    SpiderLog.log("tvbox-align-fix1 parse0 hls direct okhttp flag=" + flag);
                                }
                            } catch (Throwable ignored) {
                            }
                            playCandidateUrl(playUrl, finalInfo.parse);
                            // ole-fix1: defer next-ep/head prefetch 25s.
                            // Running it at resolve time fired extra
                            // playerContent + playlist warm while the
                            // current signed url was still starting,
                            // rotating/consuming it (403/EOF). Only
                            // prefetch once this episode is playing.
                            final int prefetchIdx = epIndex;
                            new android.os.Handler(android.os.Looper.getMainLooper())
                                    .postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (destroyed || isFinishing()
                                            || epIndex != prefetchIdx) return;
                                    SpiderLog.log("ole-fix1 deferred prefetch ep="
                                            + prefetchIdx);
                                    prefetchNextEpisode();
                                    updateHeadWindow();
                                }
                            }, isLocalPlayUrl(playUrl) ? 0 : 12000);
                            // preload-general-fix1: 本地/无签名源不延迟;
                            // 签名源从25s提前到起播后12s, 仍避开起播
                            // 烧签名窗口, 切集前头部/地址更可能备好。
                            // 多聚本地后端无签名地址烧毁问题，短剧集短，
                            // 预取不延迟，起播即取下一集（原网页同款提前量）。
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native mpvplayer resolve fail: " + e);
                    postResolveFail("取播放地址失败：" + e.getMessage());
                }
            }
        }).start();
    }

    // ---------------------------------------------------------------------------------------------
    // Media3 引擎（嵌在本页）：ExoPlayer + PlayerView。蜘蛛视频不再跳去
    // Media3PlayerActivity——那页只留给浏览器视频。本页是唯一的播放页，
    // 引擎只是内部选择：Media3 用 ExoPlayer，mpv 走老路；切引擎只换播放器，
    // 选集、详情、线路、⚙ 设置这些界面全都不动。
    // ---------------------------------------------------------------------------------------------

    /** 当前是不是在用 Media3（ExoPlayer）播：实际引擎是 Media3（playWithExo
     *  置位，含 data: 清单强制 Media3）且 ExoPlayer 已建且已起播。
     *  playinfo-fix2：不再看引擎偏好——偏好 mpv 时 data: 清单照样强制
     *  Media3 播，看偏好会把引擎判错、信息框读到没在播的 mpv 属性。 */
    private boolean isExoActive() {
        return exoEngineActive && exoPlayer != null && fileLoaded;
    }

    // duoju-switch-fix1: 多聚本地后端流（直连 2593 或头部中继 /ep/）
    // 形态固定是 mp4，不嗅探、不重建播放器。
    private boolean isDuojuLocalStream(String url) {
        if (!"wm_duoju".equals(siteKey)) return false;
        if (url == null) return true;
        return url.contains("127.0.0.1:2593/") || url.contains("/ep/");
    }

    // preload-general-fix1: 本地/中继流形态固定, 不嗅探; 本地地址
    // 不会过期, 预取命中可复用。签名源不走这两条。
    private boolean isLocalPlayUrl(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.US);
        return low.startsWith("file://") || low.contains("127.0.0.1")
                || low.contains("localhost");
    }

    private boolean isRelayOrLocalStream(String url) {
        if (url == null) return false;
        return url.contains("/ep/") || isLocalPlayUrl(url);
    }

    private String exoHeadersKey() {
        StringBuilder sb = new StringBuilder();
        if (playHeaders != null) {
            java.util.TreeMap<String, String> sorted =
                    new java.util.TreeMap<String, String>(playHeaders);
            for (java.util.Map.Entry<String, String> e : sorted.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
            }
        }
        return sb.toString();
    }

    /** Media3 引擎：在本页用 ExoPlayer 播 currentLoadUrl（playCandidateUrl 里已算好中继/代理）。 */
    @UnstableApi
    private void playWithExo() {
        if (destroyed || isFinishing()) return;
        String loadUrl = currentLoadUrl;
        if (loadUrl == null || loadUrl.length() == 0) loadUrl = currentPlayUrl;
        if (loadUrl == null || loadUrl.length() == 0) {
            showFailDialog("没有拿到播放地址");
            return;
        }
        // live-sniff-fix1: 照蜂蜜 ContentTypeResolvingMediaSource 思路，
        // 地址无后缀、format 为空时先嗅响应头/清单头再定 mime。
        if (effectiveManifestMime(loadUrl) == null
                && !isDuojuLocalStream(loadUrl)
                && !isRelayOrLocalStream(loadUrl)
                && (loadUrl.startsWith("http://") || loadUrl.startsWith("https://"))
                && !isDirectMediaExtension(loadUrl)
                && !loadUrl.equals(sniffedForUrl)) {
            final String sniffUrl = loadUrl;
            final java.util.Map<String, String> sniffHeaders =
                    new java.util.HashMap<>(playHeaders);
            showSpinner();
            new Thread(() -> {
                String mime = sniffManifestMime(sniffUrl, sniffHeaders);
                SpiderLog.log("live-sniff-fix1 sniff mime=" + mime);
                runOnUiThread(() -> {
                    if (destroyed || isFinishing()) return;
                    sniffedForUrl = sniffUrl;
                    sniffedManifestMime = mime;
                    if (sniffUrl.equals(currentLoadUrl)
                            || sniffUrl.equals(currentPlayUrl)) {
                        playWithExo();
                    }
                });
            }).start();
            return;
        }
        // 停掉 mpv（如果它在播），避免双声；画面切到 PlayerView。
        stopMpvPlayback();
        if (surfaceView != null) surfaceView.setVisibility(View.GONE);
        if (exoPlayerView != null) exoPlayerView.setVisibility(View.VISIBLE);
        // 每集的头可能不一样（换源/换线路），播之前用当前 playHeaders
        // 重建一次播放器（ExoPlayer 的 MediaSourceFactory 只能在 Builder
        // 里设，建好后改不了；重建也顺带清掉上一集的状态）。
        if (exoPlayer != null
                && exoHeadersKey().equals(exoBuiltHeadersKey)) {
            // preload-general-fix1: 通用复用, 头不变只换MediaItem。
            // duoju-switch-fix1: 头没变就复用播放器只换 MediaItem，
            // 省解码器/Surface 重建（原网页滑动快的关键）。
            try { exoPlayer.stop(); exoPlayer.clearMediaItems(); }
            catch (Throwable ignored) {}
            SpiderLog.log("switch-timing reuse exoplayer site=" + siteKey);
        } else {
            recreateExoPlayer();
        }
        // playinfo-fix3：实际引擎标记必须在重建之后置位。以前先置 true
        // 再 recreateExoPlayer，里面 releaseExoPlayer 又清成 false，
        // Media3 在播却恒判 mpv：信息框标 mpv 读空属性全 —，seek/暂停
        // 也误走 mpv。单一事实源就是 exoEngineActive，起播/回退/切换
        // 都只改它，弹窗名称与字段查询都读它。
        exoEngineActive = true;
        actualEngineKnown = true;
        updateEngineButton();
        // 把保存的比例档位同步到 PlayerView（mpv 切过来时 PlayerView 还是默认 FIT）。
        applyAspectMode();
        fileLoaded = false;
        exoReadySinceMs = 0;
        // dlna-cast-pause-fix1: casting switch, phone paused.
        paused = DlnaCast.isCasting();
        exoErrorHandled = false;
        updatePlayBtn();
        showSpinner();
        try {
            exoPlayer.setMediaItem(buildExoMediaItem(loadUrl));
            if (speedIdx >= 0 && speedIdx < SPEEDS.length) {
                exoPlayer.setPlaybackSpeed((float) SPEEDS[speedIdx]);
            }
            duojuPrepareMs = System.currentTimeMillis();
            exoPlayer.prepare();
            exoPlayer.setPlayWhenReady(!DlnaCast.isCasting());
            if (DlnaCast.isCasting()) SpiderLog.log(
                    "dlna-cast-pause-fix1 spider exo phone paused epIndex="
                    + epIndex + " ep=[" + epName + "]");
            String hostLog = "";
            try {
                Uri u = Uri.parse(loadUrl);
                hostLog = " " + u.getScheme() + "://" + u.getHost();
            } catch (Throwable ignored) {
            }
            SpiderLog.log("native mpvplayer media3 play urlLen=" + loadUrl.length() + hostLog);
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer media3 play fail: " + e);
            showFailDialog("Media3 播放失败：" + e.getMessage());
        }
    }

    /** 播新一集前重建 ExoPlayer：用当前 playHeaders 建数据源（头每集可能变）。 */
    @UnstableApi
    private void recreateExoPlayer() {
        exoVideoDecoder = "";
        exoAudioDecoder = "";
        releaseExoPlayer();
        ensureExoPlayer();
    }

    private static boolean sExoTlsDisabled = false;

    /**
     * mpv 那边一直是 tls-verify off（有些源的证书校验不过），Media3 的
     * DefaultHttpDataSource 走 HttpsURLConnection、默认要验签，证书一有
     * 问题就握手失败（NETWORK_CONNECTION_FAILED）。这里把它也关掉，和
     * mpv 一个标准。只设一次；影响的是 HttpsURLConnection 的全局默认，
     * OkHttp 的请求不受影响。
     */
    private static void disableExoTlsVerify() {
        if (sExoTlsDisabled) return;
        sExoTlsDisabled = true;
        try {
            TrustManager[] trustAll = new TrustManager[]{
                    new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(X509Certificate[] chain, String authType)
                                throws CertificateException {
                        }

                        @Override
                        public void checkServerTrusted(X509Certificate[] chain, String authType)
                                throws CertificateException {
                        }

                        @Override
                        public X509Certificate[] getAcceptedIssuers() {
                            return new X509Certificate[0];
                        }
                    }
            };
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, trustAll, new java.security.SecureRandom());
            HttpsURLConnection.setDefaultSSLSocketFactory(ctx.getSocketFactory());
            HttpsURLConnection.setDefaultHostnameVerifier(
                    new javax.net.ssl.HostnameVerifier() {
                        @Override
                        public boolean verify(String hostname,
                                javax.net.ssl.SSLSession session) {
                            return true;
                        }
                    });
            SpiderLog.log("native mpvplayer media3 tls verify off");
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer media3 tls off fail: " + e);
        }
    }

    /** 建 ExoPlayer（只建一次）：监听起播/播完/出错/尺寸变化。 */
    @UnstableApi
    private void ensureExoPlayer() {
        if (exoPlayer != null) return;
        disableExoTlsVerify();
        // 软解兜底（和 TVBox 一样）：硬解建不出来（比如 2542x1080 超出
        // 手机 c2.qti.avc.decoder 的能力）时，自动退回系统软解
        // （OMX.google.h264.decoder），还留在 Media3 里播，不用切 mpv。
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this) {
            @Override
            protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput,
                    boolean enableAudioTrackPlaybackParams) {
                // 语音转文字：把直通分流器插进音频链，分流一份 PCM 给 SpiderSenseVoice
                //（直通，不改声音、不影响播放；没开识别就丢掉）。
                sttTap = new SpiderSenseVoice.Tap(sttPcmListener);
                return new DefaultAudioSink.Builder(context)
                        .setAudioProcessors(new AudioProcessor[]{sttTap})
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .build();
            }
        };
        renderersFactory.setEnableDecoderFallback(true);
        // py-proxy-fix9: bigger live buffer. Default LoadControl
        // (min 50s/max 50s by size thresholds) stalls hard when a
        // py-proxy segment takes 8-16s upstream (yangshipin 599
        // log 2026-12-10 19:30). Hold 20-90s of media, start at
        // 2.5s, resume after rebuffer at 5s, prioritize time over
        // size so slow segments ride on buffered media instead
        // of erroring out to the mpv fallback.
        // py-proxy-fix11: playback start threshold 2.5s -> 0.8s
        // (first frame first; rebuffer resume stays 5s). The
        // 20-90s hold is unchanged, so a slow first segment no
        // longer waits for 2.5s of media before showing video.
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(20000, 90000, 800, 5000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        exoPlayer = new ExoPlayer.Builder(this)
                .setLoadControl(loadControl)
                .setRenderersFactory(renderersFactory)
                .setMediaSourceFactory(
                        new DefaultMediaSourceFactory(buildExoDataSourceFactory()))
                .build();
        // subtitle-track-fix1: 内嵌字幕默认开（TVBox 行为）
        try {
            exoPlayer.setTrackSelectionParameters(
                    exoPlayer.getTrackSelectionParameters().buildUpon()
                            .setTrackTypeDisabled(
                                    androidx.media3.common.C.TRACK_TYPE_TEXT, false)
                            .build());
        } catch (Throwable ignored) {}
        exoBuiltHeadersKey = exoHeadersKey();
        exoPlayer.setAudioAttributes(AudioAttributes.DEFAULT, true);
        if (exoPlayerView != null) exoPlayerView.setPlayer(exoPlayer);
        // playinfo-fix1：记实际解码器名，信息框判硬解/软解。
        exoPlayer.addAnalyticsListener(new AnalyticsListener() {
            @Override
            public void onVideoDecoderInitialized(EventTime eventTime, String decoderName,
                    long initializedTimestampMs, long initializationDurationMs) {
                exoVideoDecoder = decoderName == null ? "" : decoderName;
            }

            @Override
            public void onAudioDecoderInitialized(EventTime eventTime, String decoderName,
                    long initializedTimestampMs, long initializationDurationMs) {
                exoAudioDecoder = decoderName == null ? "" : decoderName;
            }
        });
        exoPlayer.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    exoLiveRetryCount = 0;
                    if (exoReadySinceMs == 0) exoReadySinceMs = System.currentTimeMillis();
                    // 第一次就绪 = 开始播了（seek 后的 READY 不重复走，
                    // fileLoaded 已经 true）。和 mpv 的 FILE_LOADED 同款：
                    // 记尺寸、藏转圈、同步按钮、按比例改窗口、纯音频显示封面。
                    if (!fileLoaded) {
                        fileLoaded = true;
                        bgSkipCount = 0;
                        VideoSize vs = exoPlayer.getVideoSize();
                        if (vs != null) {
                            videoW = vs.width;
                            videoH = vs.height;
                        }
                        SpiderLog.log("native mpvplayer media3 started w=" + videoW
                                + " h=" + videoH);
                        if (duojuSwitchStartMs > 0) {
                            long nowMs = System.currentTimeMillis();
                            SpiderLog.log("switch-timing site=" + siteKey + " ep=" + epIndex
                                    + " resolveMs=" + (duojuResolveDoneMs > 0
                                            ? duojuResolveDoneMs - duojuSwitchStartMs : -1)
                                    + " sniffMs=0"
                                    + " prepareToReadyMs=" + (duojuPrepareMs > 0
                                            ? nowMs - duojuPrepareMs : -1)
                                    + " totalMs=" + (nowMs - duojuSwitchStartMs)
                                    + " relay=" + (duojuRelayHit ? "hit" : "miss"));
                            duojuSwitchStartMs = 0;
                        }
                        // bili-quality-fix2：切清晰度保进度，起播就绪 seek 回去。
                        if (pendingSeekMs > 3000) {
                            try {
                                exoPlayer.seekTo(pendingSeekMs);
                                SpiderLog.log("bili-quality-fix2 seek back ms="
                                        + pendingSeekMs);
                            } catch (Throwable ignored) {
                            }
                            pendingSeekMs = 0;
                        }
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                hideSpinner();
                                updatePlayBtn();
                                applyVideoAspect();
                                if (videoW > 0 && videoH > 0) {
                                    hideCover();
                                } else if (hasLyrics()) {
                                    showCoverTop();
                                } else {
                                    showCover();
                                }
                                refreshLyricsOverlay();
                                showControls();
                            }
                        });
                    }
                } else if (state == Player.STATE_ENDED) {
                    SpiderLog.log("player-bg-next-fix1 media3 eof bgMode=" + bgMode + " auto next");
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!destroyed && !isFinishing()) playNext();
                        }
                    });
                }
            }

            @Override
            public void onVideoSizeChanged(VideoSize videoSize) {
                if (videoSize != null) {
                    videoW = videoSize.width;
                    videoH = videoSize.height;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            applyVideoAspect();
                            refreshLyricsOverlay();
                            updateResolutionLabel();
                        }
                    });
                }
            }

            @Override
            public void onTracksChanged(Tracks tracks) {
                // bili-quality-fix1：轨道就绪时打高度档位，并套上记住的
                // 清晰度（有这一档才套，没有就自适应，不强切）。
                try {
                    java.util.TreeSet<Integer> heights = new java.util.TreeSet<Integer>();
                    for (Tracks.Group g : tracks.getGroups()) {
                        if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
                        for (int i = 0; i < g.length; i++) {
                            int h = g.getTrackFormat(i).height;
                            if (h > 0) heights.add(h);
                        }
                    }
                    if (!heights.isEmpty()) {
                        java.util.TreeSet<Integer> desc =
                                new java.util.TreeSet<Integer>(
                                        java.util.Collections.reverseOrder());
                        desc.addAll(heights);
                        cachedExoHeights =
                                new java.util.ArrayList<Integer>(desc);
                        SpiderLog.log("bili-quality-fix1 video heights="
                                + heights.toString());
                        int want = SpiderPlayerPrefs.recalledQualityHeight(
                                SpiderMpvPlayerActivity.this);
                        if (want > 0 && heights.contains(want)) {
                            applyExoQualityHeight(want);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                if (exoErrorHandled) return;
                exoErrorHandled = true;
                // 把底层原因也打出来（SSL？超时？连接被重置？），不然只看到
                // NETWORK_CONNECTION_FAILED 猜不到是哪一环。
                StringBuilder errLog = new StringBuilder();
                errLog.append("native mpvplayer media3 error: ")
                        .append(error.getErrorCodeName()).append(" ").append(error.getMessage());
                Throwable cause = error.getCause();
                int depth = 0;
                while (cause != null && depth < 5) {
                    errLog.append(" | cause: ").append(cause.getClass().getSimpleName())
                            .append(": ").append(cause.getMessage());
                    cause = cause.getCause();
                    depth++;
                }
                SpiderLog.log(errLog.toString());
                // hls-relay-fix3: hlsrelay 500/503 -> direct
                // media3 once (headers already in datasource).
                // Must run before py-proxy-fix9 live recover,
                // which treated any 127.0.0.1 url as live and
                // looped VOD relay failures 6 times.
                if (currentPlayUrl != null
                        && currentPlayUrl.contains("do=hlsrelay")
                        && hlsRelayDirectUrl != null
                        && hlsRelayDirectUrl.length() > 0
                        && !relayBypass) {
                    relayBypass = true;
                    final String directUrl = hlsRelayDirectUrl;
                    SpiderLog.log("hls-relay-fix3 relay fail, fallback direct media3 code="
                            + error.getErrorCodeName());
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!destroyed && !isFinishing()) {
                                exoErrorHandled = false;
                                playCandidateUrl(directUrl, 0);
                            }
                        }
                    });
                    return;
                }
                // 中继地址失败先退回源地址播一次（和 mpv 的失败处理同款）。
                if (relayActive && !relayBypass && currentPlayUrl != null
                        && currentPlayUrl.length() > 0) {
                    relayBypass = true;
                    relayActive = false;
                    final String srcUrl = currentPlayUrl;
                    SpiderLog.log("native prefetch relay fail, fallback to source");
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!destroyed && !isFinishing()) playCandidateUrl(srcUrl, 0);
                        }
                    });
                    return;
                }
                // 解码失败（硬解建不出来，比如 2542x1080 超出手机
                // c2.qti.avc.decoder 的能力，NO_EXCEEDS_CAPABILITIES）
                // → 切到 mpv 重播本集：mpv 硬解失败会自动退回软解，能播。
                // 持久化切到 mpv（这类超宽视频 Media3 在这台手机上都播
                // 不了），顶栏引擎按钮同步；想回 Media3 点按钮再切。
                // 注意：PlaybackException 的 errorCode 是公开字段，
                // 没有 getErrorCode() 方法（之前写错了，35/36/37 三次
                // 构建都卡在这里）。
                int errCode = error.errorCode;
                if ((errCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                        || errCode == PlaybackException.ERROR_CODE_DECODING_FAILED
                        || errCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
                        && SpiderPlayerPrefs.isMedia3(SpiderMpvPlayerActivity.this)
                        && currentPlayUrl != null && currentPlayUrl.length() > 0) {
                    SpiderPlayerPrefs.setEngine(SpiderMpvPlayerActivity.this,
                            SpiderPlayerPrefs.ENGINE_MPV);
                    final String srcUrl = currentPlayUrl;
                    SpiderLog.log("native mpvplayer media3 decoder fail, fallback to mpv");
                    if (isDataManifest(srcUrl)) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!destroyed && !isFinishing()) fallbackToMpv();
                            }
                        });
                        return;
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing()) return;
                            updateEngineButton();
                            Toast.makeText(SpiderMpvPlayerActivity.this,
                                    "Media3 解不了这个视频，已切到 mpv",
                                    Toast.LENGTH_SHORT).show();
                            playCandidateUrl(srcUrl, 0);
                        }
                    });
                    return;
                }
                // py-proxy-fix9: local-proxy live stream network
                // error (segment 503/599 upstream, playlist
                // timeout) is transient -- recover in place at
                // the live edge with backoff instead of tearing
                // down to mpv and re-signing everything. Up to 6
                // recoveries; STATE_READY resets the counter.
                if ((errCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                        || errCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                        || errCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                        || errCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                        && currentPlayUrl != null
                        && (currentPlayUrl.contains("127.0.0.1")
                                || currentPlayUrl.contains("localhost"))
                        && !currentPlayUrl.contains("do=hlsrelay")
                        && exoLiveRetryCount < 6) {
                    exoLiveRetryCount++;
                    final long delayMs = Math.min(2000L * exoLiveRetryCount, 10000L);
                    SpiderLog.log("py-proxy-fix9 live network error recover "
                            + exoLiveRetryCount + "/6 delayMs=" + delayMs
                            + " code=" + error.getErrorCodeName());
                    new android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (destroyed || isFinishing() || exoPlayer == null) return;
                                    exoErrorHandled = false;
                                    try {
                                        exoPlayer.seekToDefaultPosition();
                                        exoPlayer.prepare();
                                        exoPlayer.play();
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }, delayMs);
                    return;
                }
                // guazi-fix1: HTTP 403 on a direct (non-local-proxy)
                // url usually means the detail-prefetch cached address
                // expired / is one-time. Same url+headers in mpv will
                // 403 again (-13). Force one fresh playerContent
                // (bypass 30s cache) and replay; only then fall back.
                // ole-fix1: EOF/timeout on signed CDN is same class
                // as 403 (ole play.xluuss unexpected EOF), not only
                // BAD_HTTP_STATUS. Fresh re-resolve once for all IO.
                if ((errCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                        || errCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                        || errCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                        || errCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                        && siteKey.length() > 0
                        && epUrl != null && epUrl.length() > 0
                        && currentPlayUrl != null) {
                    long playedMs = exoReadySinceMs > 0
                            ? System.currentTimeMillis() - exoReadySinceMs : 0;
                    // hls-relay-fix2: VOD fresh retry once
                    // only (re-sign loop useless for guazi/
                    // ole 403/EOF); live keeps 4 with backoff.
                    boolean liveLike2 = (flag != null
                            && (flag.contains("央视")
                            || flag.contains("直播")
                            || flag.contains("频道")))
                            || (siteKey != null
                            && siteKey.contains("央视频"));
                    int maxRetry = liveLike2 ? 4 : 1;
                    if (freshRetryCount >= maxRetry) {
                        // fall through to mpv fallback below
                    } else {
                    if (playedMs >= 60000) freshRetryCount = 0;
                    freshRetryCount++;
                    freshRetryDone = freshRetryCount >= maxRetry;
                    forceFreshNextResolve = true;
                    final long delayMs = !liveLike2 ? 800L
                            : freshRetryCount <= 1 ? 3000L
                            : freshRetryCount == 2 ? 6000L
                            : freshRetryCount == 3 ? 12000L : 20000L;
                    SpiderLog.log("hls-relay-fix2 media3 io error fresh re-sign attempt="
                            + freshRetryCount + "/" + maxRetry + " delayMs=" + delayMs
                            + " playedMs=" + playedMs
                            + " code=" + error.getErrorCodeName());
                    final String retryEp = epUrl;
                    final int retryIdx = epIndex;
                    new android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (!destroyed && !isFinishing()) {
                                resolveEpisode(retryEp, retryIdx);
                            }
                        }
                    }, delayMs);
                    return;
                    }
                }
                // tvbox-align-fix5: network/IO failure (444/403/
                // EOF/timeout) on the same url+headers will fail
                // in mpv too (mpv does not use OkDns/DoH, system
                // DNS picks the same node) -- the old chain
                // media3 -> fresh -> media3 -> mpv -> -13 only
                // wasted ~15s. Show the failure dialog directly.
                // Decoder/container/format errors below still
                // fall back to mpv, where a different engine
                // can actually help.
                if (errCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                        || errCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                        || errCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                        || errCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED) {
                    SpiderLog.log("tvbox-align-fix5 io error, no mpv fallback code="
                            + error.getErrorCodeName());
                    final String ioMsg = "播放失败（" + error.getErrorCodeName() + "）";
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!destroyed && !isFinishing()) showFailDialog(ioMsg);
                        }
                    });
                    return;
                }
                // bili-dash-fix1：其余 Media3 失败（容器不支持/清单解析等）
                // 先自动兜底 mpv 试一次，还不行才弹选择框，不让用户选。
                // engine-unify-fix1: 不自动换播放器，报错停在 Media3，
                // 用户点顶部引擎按钮手动切 mpv。
                SpiderLog.log("engine-unify-fix1 media3 error no auto fallback code="
                        + error.getErrorCodeName());
                final String msg = "Media3 播放出错（" + error.getErrorCodeName() + "）";
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!destroyed && !isFinishing()) showFailDialog(msg);
                    }
                });
            }
        });
    }

    /** 按当前 playHeaders 建 ExoPlayer 的 HTTP 数据源：全部原样带上。 */
    @UnstableApi
    private DefaultDataSource.Factory buildExoDataSourceFactory() {
        // mpv 收到的头，Media3 原样全带上（Origin、Referer、Cookie、以及以后
        // 可能有的任何头都不能漏——漏一个，防盗链的源就可能直接断连接）。
        Map<String, String> headers = new HashMap<String, String>();
        if (playHeaders != null) {
            for (Map.Entry<String, String> e : playHeaders.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue().length() > 0) {
                    headers.put(e.getKey(), e.getValue());
                }
            }
        }
        String ua = findHeader("User-Agent");
        boolean uaFromSpider = ua != null && ua.length() > 0;
        if (!uaFromSpider) {
            // TVBox checkUa: only fill UA when spider gave none.
            headers.put("User-Agent",
                    "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
        }
        SpiderLog.log("tvbox-align-fix1 okhttp datasource headers="
                + headers.size() + " ua=" + (uaFromSpider ? "spider" : "default"));
        WmOkHttpDataSource.Factory httpFactory =
                new WmOkHttpDataSource.Factory()
                        .setDefaultRequestProperties(headers);
        return new DefaultDataSource.Factory(this, httpFactory);
    }

    /**
     * bili-dash-fix1：清单形态判定。哔哩源 playerContent 返回 DASH MPD 清单
     * 本身，以 data: URI 内联（urlLen 约 8000、host 为 null，日志实证），
     * 音视频分离流在清单里。MediaItem 不设 mimeType 时 ExoPlayer 按 uri
     * 推断类型，data: 推不出 DASH，落到 progressive extractor，报
     * ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED（extractors 列表里没有
     * DashExtractor 就是这么来的；dash 模块其实已在依赖里）。
     * 返回清单 mimeType（DASH/HLS），普通直链返回 null 不干预。
     */
    private static String sniffManifestMime(String url,
            java.util.Map<String, String> headers) {
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection)
                    new java.net.URL(url).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setInstanceFollowRedirects(true);
            if (headers != null) {
                for (java.util.Map.Entry<String, String> e
                        : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            String ct = conn.getContentType();
            if (ct != null) {
                String l = ct.toLowerCase(Locale.US);
                if (l.contains("mpegurl")) return MimeTypes.APPLICATION_M3U8;
                if (l.contains("dash+xml")) return MimeTypes.APPLICATION_MPD;
            }
            java.io.InputStream in = conn.getInputStream();
            byte[] buf = new byte[512];
            int n = in.read(buf);
            in.close();
            if (n > 0) {
                String head = new String(buf, 0, n, "UTF-8");
                if (head.contains("#EXTM3U")) {
                    return MimeTypes.APPLICATION_M3U8;
                }
                if (head.contains("<MPD")) return MimeTypes.APPLICATION_MPD;
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private static String manifestMimeType(String url) {
        if (url == null || url.length() == 0) return null;
        String lower = url.toLowerCase(Locale.US);
        if (lower.startsWith("data:")) {
            if (lower.contains("application/dash+xml") || lower.contains("<mpd")
                    || lower.contains("%3cmpd")) {
                return MimeTypes.APPLICATION_MPD;
            }
            if (lower.contains("mpegurl") || lower.contains("#extm3u")
                    || lower.contains("%23extm3u")) {
                return MimeTypes.APPLICATION_M3U8;
            }
            // host-compat-audit1: data:;base64,<manifest> with no
            // mime in the meta (some spiders emit exactly that)
            // used to fall through as progressive and fail both
            // engines. Decode just the head and sniff the body.
            String head = dataManifestHead(url);
            if (head != null) {
                String h = head.toLowerCase(Locale.US);
                if (h.contains("<mpd")) return MimeTypes.APPLICATION_MPD;
                if (h.contains("#extm3u")) return MimeTypes.APPLICATION_M3U8;
            }
            return null;
        }
        String path = lower;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        if (path.endsWith(".mpd")) return MimeTypes.APPLICATION_MPD;
        if (path.endsWith(".m3u8")) return MimeTypes.APPLICATION_M3U8;
        return null;
    }

    /** host-compat-audit1: first bytes of a data: body, or null. */
    private static String dataManifestHead(String url) {
        try {
            int comma = url.indexOf(',');
            if (comma < 0) return null;
            String meta = url.substring(0, comma).toLowerCase(Locale.US);
            String body = url.substring(comma + 1);
            if (body.length() > 8192) body = body.substring(0, 8192);
            if (meta.contains(";base64")) {
                // Trim to a whole base64 quantum before decoding.
                int usable = body.length() - (body.length() % 4);
                if (usable <= 0) return null;
                byte[] bytes = android.util.Base64.decode(
                        body.substring(0, usable), android.util.Base64.DEFAULT);
                return new String(bytes, "UTF-8");
            }
            return java.net.URLDecoder.decode(body, "UTF-8");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isDataManifest(String url) {
        return url != null && url.toLowerCase(Locale.US).startsWith("data:")
                && manifestMimeType(url) != null;
    }

    /**
     * bili-dash-fix2：mime 决策对齐 FongMi 合同。PlaySpec.getFormat()：
     * format 字段优先，空且 url 含 /proxy/mpd/ 时给 APPLICATION_MPD；
     * MediaItemFactory 把结果原样 setMimeType。我们在此基础上再兜底
     * data:/后缀猜测（fix1），普通直链返回 null 不干预。
     */
    private String effectiveManifestMime(String url) {
        String f = currentPlayFormat == null ? ""
                : currentPlayFormat.trim().toLowerCase(Locale.US);
        if (f.length() > 0) {
            if (f.contains("dash") || f.contains("mpd")) {
                return MimeTypes.APPLICATION_MPD;
            }
            if (f.contains("mpegurl") || f.contains("m3u8") || f.contains("hls")) {
                return MimeTypes.APPLICATION_M3U8;
            }
            if (f.contains("/")) return f;
        }
        if (url != null && url.contains("/proxy/mpd/")) {
            return MimeTypes.APPLICATION_MPD;
        }
        // bili-quality-fix2：本地代理生成的 DASH 清单（proxy://do=bili
        // 展开后的 /proxy?do=bili&qn=..&type=mpd）同样是 MPD。
        if (url != null && url.contains("/proxy?") && url.contains("type=mpd")) {
            return MimeTypes.APPLICATION_MPD;
        }
        // proxy-mime-fix1：本地代理 HLS（华视影院原版 py 手写
        // /proxy?do=py&type=m3u8&sp=..&src=<base64 m3u8>）路径是
        // /proxy 无后缀，media3 认不出 HLS 先失败才回退 mpv。
        // type=m3u8/mpd 查询参数、src 解码后后缀任一命中即给 mime。
        if (url != null && isLocalProxyUrl(url)) {
            String lower = url.toLowerCase(Locale.US);
            if (lower.contains("type=m3u8") || lower.contains("type=hls")) {
                SpiderLog.log("proxy-mime-fix1 local proxy type=m3u8 -> HLS");
                return MimeTypes.APPLICATION_M3U8;
            }
            if (lower.contains("type=mpd") || lower.contains("type=dash")) {
                SpiderLog.log("proxy-mime-fix1 local proxy type=mpd -> DASH");
                return MimeTypes.APPLICATION_MPD;
            }
            String srcMime = proxySrcMime(url);
            if (srcMime != null) {
                SpiderLog.log("proxy-mime-fix1 local proxy src -> " + srcMime);
                return srcMime;
            }
        }
        String mm = manifestMimeType(url);
        if (mm == null && url != null && url.equals(sniffedForUrl)) {
            return sniffedManifestMime;
        }
        return mm;
    }

    // proxy-mime-fix1：本地代理 src 参数常是 base64 编码的真实
    // 清单地址，解码看后缀；也兼容 src 直接是明文地址。
    private static String proxySrcMime(String url) {
        try {
            int i = url.indexOf("src=");
            if (i < 0) return null;
            String src = url.substring(i + 4);
            int amp = src.indexOf('&');
            if (amp >= 0) src = src.substring(0, amp);
            src = java.net.URLDecoder.decode(src, "UTF-8");
            String decoded = src;
            try {
                byte[] bytes = android.util.Base64.decode(src,
                        android.util.Base64.DEFAULT);
                String text = new String(bytes, "UTF-8").trim();
                if (text.startsWith("http://") || text.startsWith("https://")) {
                    decoded = text;
                }
            } catch (Throwable ignored) {
            }
            String lower = decoded.toLowerCase(Locale.US);
            int q = lower.indexOf('?');
            if (q >= 0) lower = lower.substring(0, q);
            if (lower.endsWith(".m3u8")) return MimeTypes.APPLICATION_M3U8;
            if (lower.endsWith(".mpd")) return MimeTypes.APPLICATION_MPD;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean isManifestUrl(String url) {
        return url != null && effectiveManifestMime(url) != null;
    }

    /** host-compat-audit1: media extensions isMediaUrl misses. */
    private static boolean isDirectMediaExtension(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        int h = lower.indexOf('#');
        if (h >= 0) lower = lower.substring(0, h);
        return lower.endsWith(".mp4") || lower.endsWith(".mkv")
                || lower.endsWith(".mpd") || lower.endsWith(".ts")
                || lower.endsWith(".webm") || lower.endsWith(".avi")
                || lower.endsWith(".mp3") || lower.endsWith(".m4a")
                || lower.endsWith(".aac") || lower.endsWith(".ogg")
                || lower.endsWith(".opus") || lower.endsWith(".flac")
                || lower.endsWith(".wav");
    }

    private boolean isSniffableUrl(String url) {
        if (url == null || url.length() == 0) return false;
        String lower = url.toLowerCase(Locale.US);
        if (lower.startsWith("data:") || lower.startsWith("proxy://")
                || lower.startsWith("file://")) return false;
        if (isLocalProxyUrl(url) || isManifestUrl(url)
                || SpiderSniffer.isMediaUrl(url)) return false;
        return true;
    }

    /**
     * bili-dash-fix2：把哔哩式 MPD 规范化成 ExoPlayer 常规形态。
     * 原清单每个编码一个 AdaptationSet（avc/hevc/av1 各一套、audio 两套），
     * AdaptationSet 上没有 mimeType/contentType，只有 ContentComponent；
     * media3 1.5.1 在这种多套同型清单上 loader 直接
     * IndexOutOfBounds(index 0, size 0)（真机日志）。这里合并成
     * video 一套 + audio 一套、补 mimeType/contentType，video 有 avc 时
     * 只留 avc（OPPO 硬解稳，hevc/av1 留着只会让选择器纠结）；
     * Representation 原文（含 BaseURL/SegmentBase）不动。解析不顺
     * 就原样返回，绝不把清单改坏。
     */
    private static String normalizeMpd(String xml) {
        try {
            if (xml == null || !xml.contains("<AdaptationSet")) return xml;
            java.util.regex.Matcher mpdM = java.util.regex.Pattern
                    .compile("<MPD\\b[^>]*>").matcher(xml);
            java.util.regex.Matcher perM = java.util.regex.Pattern
                    .compile("<Period\\b[^>]*>").matcher(xml);
            if (!mpdM.find() || !perM.find()) return xml;
            String mpdTag = mpdM.group();
            String periodTag = perM.group();
            java.util.ArrayList<String> videoReps = new java.util.ArrayList<String>();
            java.util.ArrayList<String> audioReps = new java.util.ArrayList<String>();
            java.util.regex.Matcher setM = java.util.regex.Pattern
                    .compile("<AdaptationSet\\b[^>]*>(.*?)</AdaptationSet>",
                            java.util.regex.Pattern.DOTALL).matcher(xml);
            while (setM.find()) {
                String setBody = setM.group(1);
                boolean isAudio = setBody.contains("contentType=\"audio\"")
                        || setBody.contains("contentType='audio'")
                        || setBody.contains("mimeType=\"audio/")
                        || setBody.contains("mimeType='audio/");
                java.util.regex.Matcher repM = java.util.regex.Pattern
                        .compile("<Representation\\b[^>]*>.*?</Representation>",
                                java.util.regex.Pattern.DOTALL).matcher(setBody);
                while (repM.find()) {
                    String rep = repM.group();
                    if (isAudio || rep.contains("mimeType=\"audio/")
                            || rep.contains("mimeType='audio/")) {
                        audioReps.add(rep);
                    } else {
                        videoReps.add(rep);
                    }
                }
            }
            if (videoReps.isEmpty() && audioReps.isEmpty()) return xml;
            // bili-quality-fix1：按高度保档。旧逻辑有 avc 就只留 avc，
            // 若 avc 只有低档、hevc/av1 才有高档，高清档会被整档砍掉，
            // 清晰度就没得选。改成每个高度留一条：同高度优先 avc
            // （兼容最稳），没有 avc 留该高度第一条。合并成一套
            // AdaptationSet 的结构不变，IndexOutOfBounds 不复发。
            java.util.LinkedHashMap<Integer, String> byHeight =
                    new java.util.LinkedHashMap<Integer, String>();
            java.util.regex.Pattern heightPat = java.util.regex.Pattern
                    .compile("height\\s*=\\s*['\"](\\d+)['\"]");
            for (String rep : videoReps) {
                java.util.regex.Matcher hm = heightPat.matcher(rep);
                int h = hm.find() ? Integer.parseInt(hm.group(1)) : 0;
                String cur = byHeight.get(h);
                boolean repAvc = rep.contains("avc1") || rep.contains("avc3");
                boolean curAvc = cur != null
                        && (cur.contains("avc1") || cur.contains("avc3"));
                if (cur == null || (repAvc && !curAvc)) byHeight.put(h, rep);
            }
            videoReps = new java.util.ArrayList<String>(byHeight.values());
            SpiderLog.log("bili-quality-fix1 normalize heights="
                    + byHeight.keySet().toString());
            StringBuilder sb = new StringBuilder();
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            sb.append(mpdTag).append("\n").append(periodTag).append("\n");
            if (!videoReps.isEmpty()) {
                sb.append("<AdaptationSet contentType=\"video\" mimeType=\"video/mp4\">\n");
                sb.append("<ContentComponent contentType=\"video\"/>\n");
                for (String rep : videoReps) sb.append(rep).append("\n");
                sb.append("</AdaptationSet>\n");
            }
            if (!audioReps.isEmpty()) {
                sb.append("<AdaptationSet contentType=\"audio\" mimeType=\"audio/mp4\">\n");
                sb.append("<ContentComponent contentType=\"audio\"/>\n");
                for (String rep : audioReps) sb.append(rep).append("\n");
                sb.append("</AdaptationSet>\n");
            }
            sb.append("</Period>\n</MPD>\n");
            SpiderLog.log("bili-dash-fix2 normalize mpd videoReps="
                    + videoReps.size() + " audioReps=" + audioReps.size());
            return sb.toString();
        } catch (Throwable e) {
            SpiderLog.log("bili-dash-fix2 normalize mpd fail " + e);
            return xml;
        }
    }

    /**
     * bili-dash-fix1：把 data: 内联清单解码落临时文件给 mpv（mpv 吃不了
     * data: URI，但能播本地 .mpd 文件；清单内分片是绝对地址，headers 由
     * applyPlayHeaders 全局带上）。解码失败返回 null。
     */
    private String writeDataManifestFile(String url) {
        try {
            int comma = url.indexOf(',');
            if (comma < 0) return null;
            String meta = url.substring(0, comma).toLowerCase(Locale.US);
            String body = url.substring(comma + 1);
            byte[] bytes;
            if (meta.contains(";base64")) {
                bytes = android.util.Base64.decode(body, android.util.Base64.DEFAULT);
            } else {
                bytes = java.net.URLDecoder.decode(body, "UTF-8")
                        .getBytes("UTF-8");
            }
            String ext = MimeTypes.APPLICATION_M3U8.equals(manifestMimeType(url))
                    ? ".m3u8" : ".mpd";
            // bili-dash-fix2：MPD 先规范化（合并 AdaptationSet）再落文件，
            // media3 和 mpv 兜底吃同一份规范清单。
            if (".mpd".equals(ext)) {
                String xml = new String(bytes, "UTF-8");
                bytes = normalizeMpd(xml).getBytes("UTF-8");
            }
            File f = new File(getCacheDir(), "bili-dash-manifest" + ext);
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(bytes);
            } finally {
                out.close();
            }
            SpiderLog.log("bili-dash-fix2 manifest file written len=" + bytes.length);
            return f.getAbsolutePath();
        } catch (Throwable e) {
            SpiderLog.log("bili-dash-fix1 manifest file fail: " + e);
            return null;
        }
    }

    /**
     * bili-dash-fix1：Media3 失败自动兜底 mpv（不再一失败就弹选择框）。
     * data: 清单先落临时文件；普通直链原样 loadfile。mpv 再失败走它自己
     * 的失败框，不循环。
     */
    private void fallbackToMpv() {
        if (destroyed || isFinishing()) return;
        String srcUrl = currentPlayUrl;
        // hls-relay-fix3: mpv gets the direct url + headers,
        // not the dead relay address.
        if (srcUrl != null && srcUrl.contains("do=hlsrelay")
                && hlsRelayDirectUrl != null
                && hlsRelayDirectUrl.length() > 0) {
            SpiderLog.log("hls-relay-fix3 fallback mpv direct");
            srcUrl = hlsRelayDirectUrl;
            currentPlayUrl = srcUrl;
            relayBypass = true;
        }
        if (srcUrl == null || srcUrl.length() == 0) {
            showFailDialog("Media3 播放出错");
            return;
        }
        exoFallbackUrl = srcUrl;
        stopExoPlayback();
        if (surfaceView != null) surfaceView.setVisibility(View.VISIBLE);
        if (exoPlayerView != null) exoPlayerView.setVisibility(View.GONE);
        String loadUrl = srcUrl;
        if (isDataManifest(srcUrl)) {
            String file = writeDataManifestFile(srcUrl);
            if (file != null) loadUrl = file;
        }
        currentLoadUrl = loadUrl;
        SpiderLog.log("bili-dash-fix1 fallback media3->mpv manifest="
                + manifestMimeType(srcUrl));
        Toast.makeText(this, "Media3 播不了，已自动切 mpv", Toast.LENGTH_SHORT).show();
        showSpinner();
        if (mpv == null) {
            initMpv();
        } else {
            applyPlayHeaders();
            try {
                fileLoaded = false;
                paused = false;
                updatePlayBtn();
                mpv.command(new String[]{"loadfile", loadUrl});
            } catch (Throwable e) {
                SpiderLog.log("bili-dash-fix1 fallback loadfile fail " + e);
                showFailDialog("loadfile 失败：" + e.getMessage());
            }
        }
    }

    /** 建 ExoPlayer 的 MediaItem：字幕优先用内联 lrc 转的本地 SRT 文件，没有才用 subsUrl。 */
    private MediaItem buildExoMediaItem(String url) {
        MediaItem.Builder builder = new MediaItem.Builder().setUri(url);
        // bili-dash-fix1：清单（尤其 data: 内联 MPD）必须显式给 mimeType，
        // DefaultMediaSourceFactory 才会建 DashMediaSource/HlsMediaSource；
        // 分片请求走 buildExoDataSourceFactory，Cookie/Referer/UA 全带上。
        String manifestMime = effectiveManifestMime(url);
        if (manifestMime == null && isDuojuLocalStream(url)) {
            manifestMime = MimeTypes.VIDEO_MP4;
        }
        if (manifestMime != null) {
            builder.setMimeType(manifestMime);
            SpiderLog.log("bili-dash-fix2 mediaitem mime=" + manifestMime
                    + " format=" + currentPlayFormat
                    + " data=" + url.toLowerCase(Locale.US).startsWith("data:"));
        }
        String showTitle = (epName != null && epName.length() > 0) ? epName : title;
        if (showTitle != null && showTitle.length() > 0) {
            builder.setMediaMetadata(new androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(showTitle).build());
        }
        // subs-lyrics-fix1: 内联 lrc 不再当字幕轨挂进 Media3，
        // 我们自己有滚动歌词，挂了就重复一行歌词字幕。
        String subtitle = null;
        // subs-overlay-fix1: http 字幕不进 MediaItem，自己叠加
        if (subtitle != null && (subtitle.startsWith("http") || subtitle.startsWith("file://"))) {
            MediaItem.SubtitleConfiguration sub =
                    new MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle))
                            .setMimeType(subtitleMimeType(subtitle))
                            .setLanguage(Locale.getDefault().getLanguage())
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .build();
            builder.setSubtitleConfigurations(
                    java.util.Collections.singletonList(sub));
        }
        return builder.build();
    }

    /**
     * host-compat-audit1: subtitle mime by extension instead of
     * always SubRip; a .vtt/.ass external sub fed to media3 as
     * APPLICATION_SUBRIP silently never renders. Local lrc SRT
     * files still land on SubRip via their .srt name.
     */
    private static String subtitleMimeType(String subtitle) {
        String lower = subtitle.toLowerCase(Locale.US);
        // subs-mime-fix1: 油管 timedtext 无扩展名，fmt 在 query 里
        if (lower.contains("fmt=vtt") || lower.contains("timedtext")) {
            return MimeTypes.TEXT_VTT;
        }
        if (lower.contains("fmt=srv3") || lower.contains("fmt=ttml")) {
            return MimeTypes.APPLICATION_TTML;
        }
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        if (lower.endsWith(".vtt")) return MimeTypes.TEXT_VTT;
        if (lower.endsWith(".ass") || lower.endsWith(".ssa")) {
            return MimeTypes.TEXT_SSA;
        }
        if (lower.endsWith(".ttml") || lower.endsWith(".dfxp")) {
            return MimeTypes.APPLICATION_TTML;
        }
        return MimeTypes.APPLICATION_SUBRIP;
    }

    /** Media3 接管时停掉 mpv（如果它在播），避免双声。stop 不会触发自动下一集。 */
    private void stopMpvPlayback() {
        if (mpv == null) return;
        try {
            mpv.command(new String[]{"stop"});
        } catch (Throwable ignored) {
        }
    }

    /** mpv 接管时停掉 ExoPlayer（如果它在播），避免双声；不释放实例，下次 Media3 还能用。 */
    private void stopExoPlayback() {
        exoEngineActive = false;
        actualEngineKnown = true;
        updateEngineButton();
        if (exoPlayer == null) return;
        try {
            exoPlayer.setPlayWhenReady(false);
        } catch (Throwable ignored) {
        }
    }

    /** 退出播放页时释放 ExoPlayer（只能在主线程调）。 */
    private void releaseExoPlayer() {
        exoEngineActive = false;
        if (exoPlayer == null) return;
        try {
            exoPlayer.stop();
            exoPlayer.release();
        } catch (Throwable ignored) {
        }
        exoPlayer = null;
        exoBuiltHeadersKey = null;
        if (exoPlayerView != null) exoPlayerView.setPlayer(null);
    }

    /** 顶部条的播放器按钮：显示当前引擎；点一下切到另一个引擎播本集。 */
    private void updateEngineButton() {
        if (btnEngine == null) return;
        // playinfo-fix3：按钮显示实际在播引擎（回退 mpv 时偏好还是
        // Media3，只看偏好会标错）；还没起播才显示偏好。
        // engine-unify-fix1: 按钮与播放信息同读实际引擎标记。
        boolean showExo = actualEngineKnown ? exoEngineActive
                : SpiderPlayerPrefs.isMedia3(this);
        btnEngine.setText(showExo ? "▶" : "◆");
    }

    private void switchEngine() {
        // sniff-live-mpvfallback: manual switch lifts the forced mpv.
        forceMpvEngine = false;
        boolean toMedia3 = !SpiderPlayerPrefs.isMedia3(this);
        SpiderPlayerPrefs.setEngine(this, toMedia3
                ? SpiderPlayerPrefs.ENGINE_MEDIA3 : SpiderPlayerPrefs.ENGINE_MPV);
        updateEngineButton();
        Toast.makeText(this, toMedia3 ? "已切到 Media3" : "已切到 mpv",
                Toast.LENGTH_SHORT).show();
        // 在本页内换引擎重播本集（不再跳去另一个播放页）。
        // playCandidateUrl 按新选择走引擎；还没解析出直链（或要嗅探）
        // 就重新解析一遍，解析成功会按新选择走。
        // engine-switch-reload-fix1: 切换引擎重新解析本集再载入，
        // 不用旧直链（旧引擎状态会让新引擎不重载）
        SpiderLog.log("engine-switch-reload-fix1 toMedia3=" + toMedia3);
        resolveEpisode(epUrl, epIndex);
    }

    // fix55：记下本集的歌词信息。优先走内联 lrc：App 自己把 lrc 转成 SRT 写进
    // getCacheDir() 的临时文件（文件名带当前 URL 的 hash，避免不同歌互相覆盖），
    // 起播后 sub-add 这个本地文件，不依赖 py 的本地小服务；只有 lrc 为空、
    // 但有 subsUrl 时，才用 fix52 原来的 sub-add <subsUrl>。两种都为空时
    // 什么都不做。写失败只记日志不崩；转出 0 条时只记 lrc 长度（沿用 fix52 日志）。
    private void notePlayLyrics(SpiderHelper.PlayInfo info) {
        // 上一集的歌词先藏起来（新一集起播时 refreshLyricsOverlay 再决定显/隐）。
        hideLyricsOverlay();
        currentSubsUrl = (info == null || info.subsUrl == null) ? "" : info.subsUrl;
        // subs-lyrics-fix1: 播放页再滤一遍歌词条目（防其它路径塞进来），
        // 字幕选择列表和字幕叠加层都不出现歌词；滚动歌词走 lrc 不受影响。
        currentSubsNames = new java.util.ArrayList<String>();
        currentSubsUrls = new java.util.ArrayList<String>();
        if (info != null && info.subsNames != null && info.subsUrls != null) {
            for (int i = 0; i < info.subsNames.size() && i < info.subsUrls.size(); i++) {
                String nm = info.subsNames.get(i);
                String u = info.subsUrls.get(i);
                String nmLow = nm == null ? "" : nm.toLowerCase(java.util.Locale.ROOT);
                String uLow = u == null ? "" : u.toLowerCase(java.util.Locale.ROOT);
                if ((nm != null && nm.contains("歌词")) || nmLow.contains("lyric")
                        || nmLow.equals("lrc") || uLow.contains(".lrc")) {
                    SpiderLog.log("subs-lyrics-fix1 excluded in player name=" + nm);
                    if (u != null && u.equals(currentSubsUrl)) currentSubsUrl = "";
                    continue;
                }
                currentSubsNames.add(nm);
                currentSubsUrls.add(u);
            }
        }
        if (currentSubsUrl.length() > 0 && !currentSubsUrls.contains(currentSubsUrl)
                && currentSubsUrls.size() > 0) {
            currentSubsUrl = currentSubsUrls.get(0);
        }
        loadSubsOverlay(currentSubsUrl);
        currentLrc = (info == null || info.lrc == null) ? "" : info.lrc;
        // 先清掉上一集的临时 SRT 路径（写新文件前删掉旧文件，避免缓存越积越多）。
        if (currentLrcSrtPath != null && currentLrcSrtPath.length() > 0) {
            try { new File(currentLrcSrtPath).delete(); } catch (Throwable ignored) {}
        }
        currentLrcSrtPath = "";
        currentLrcSrtLen = 0;
        if (info == null || info.lrc == null || info.lrc.length() == 0) return;
        try {
            String srt = SpiderHelper.lrcToSrt(info.lrc);
            if (srt == null || srt.length() == 0) {
                SpiderLog.log("native mpvplayer lrc present len=" + info.lrc.length());
                return;
            }
            File dir = getCacheDir();
            if (dir == null) return;
            String name = "lyrics_" + ((currentPlayUrl == null ? "" : currentPlayUrl).hashCode() & 0x7fffffff) + ".srt";
            File f = new File(dir, name);
            OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
            try {
                w.write(srt);
            } finally {
                try { w.close(); } catch (Throwable ignored) {}
            }
            currentLrcSrtPath = f.getAbsolutePath();
            currentLrcSrtLen = srt.length();
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer lrc srt fail: " + e);
            currentLrcSrtPath = "";
            currentLrcSrtLen = 0;
        }
    }

    // fix53：记下本集的多线路（音质线路）。每次解析成功都重新记，旧列表自然作废；
    // qualityIdx 回到 0，默认播第一条（汽水音乐第一条是“无损音质”）。
    private void notePlayLines(SpiderHelper.PlayInfo info) {
        qualityLines = new ArrayList<SpiderHelper.PlayLine>();
        qualityIdx = 0;
        if (info != null && info.lines != null) {
            qualityLines.addAll(info.lines);
        }
        StringBuilder names = new StringBuilder();
        for (SpiderHelper.PlayLine ln : qualityLines) {
            if (names.length() > 0) names.append(",");
            names.append(ln == null || ln.label == null ? "" : ln.label);
        }
        SpiderLog.log("bili-quality-fix2 qualityLines=" + qualityLines.size()
                + " names=[" + names.toString() + "] epQnCount="
                + epQnValues(epUrl).size() + " currentQn=" + currentQn);
    }

    // bili-quality-fix2：解析 ep id 里的 acceptQuality 档位。
    // 形态 aid+cid+qn1:qn2:... + 名字1:名字2:...（哔哩 detail 生成）；
    // 段数不够或 qn 段不是纯数字列表就返回空，不误伤普通 ep id。
    private static java.util.ArrayList<Integer> epQnValues(String ep) {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<Integer>();
        if (ep == null) return out;
        String[] seg = ep.split("\\+", -1);
        if (seg.length < 4) return out;
        String[] qns = seg[2].split(":", -1);
        for (String q : qns) {
            try {
                out.add(Integer.parseInt(q.trim()));
            } catch (Throwable e) {
                return new java.util.ArrayList<Integer>();
            }
        }
        return out.size() > 1 ? out : new java.util.ArrayList<Integer>();
    }

    private static java.util.ArrayList<String> epQnLabels(String ep,
            java.util.ArrayList<Integer> values) {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        String[] seg = ep == null ? new String[0] : ep.split("\\+", -1);
        String[] names = seg.length >= 4 ? seg[3].split(":", -1) : new String[0];
        for (int i = 0; i < values.size(); i++) {
            String n = i < names.length ? names[i].trim() : "";
            out.add(n.length() > 0 ? n : ("qn" + values.get(i)));
        }
        return out;
    }

    /** 把目标 qn 排到 ep id 的 acceptQuality 首位（名字同步），其余档位保留。 */
    private static String reorderEpUrlForQn(String ep, int qn) {
        java.util.ArrayList<Integer> values = epQnValues(ep);
        int at = values.indexOf(qn);
        if (at <= 0) return ep;
        java.util.ArrayList<String> labels = epQnLabels(ep, values);
        values.remove(at);
        values.add(0, qn);
        String label = labels.remove(at);
        labels.add(0, label);
        String[] seg = ep.split("\\+", -1);
        StringBuilder q = new StringBuilder();
        StringBuilder n = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                q.append(":");
                n.append(":");
            }
            q.append(values.get(i));
            n.append(labels.get(i));
        }
        seg[2] = q.toString();
        seg[3] = n.toString();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < seg.length; i++) {
            if (i > 0) out.append("+");
            out.append(seg[i]);
        }
        return out.toString();
    }

    /** 解析前套用记住的清晰度档位，并记下当前档。 */
    private String applyRememberedQn(String ep) {
        java.util.ArrayList<Integer> values = epQnValues(ep);
        if (values.isEmpty()) {
            currentQn = 0;
            return ep;
        }
        int remembered = SpiderPlayerPrefs.recalledQualityQn(this);
        String out = remembered > 0 ? reorderEpUrlForQn(ep, remembered) : ep;
        java.util.ArrayList<Integer> after = epQnValues(out);
        currentQn = after.isEmpty() ? 0 : after.get(0);
        SpiderLog.log("bili-quality-fix2 acceptQuality=" + values
                + " rememberedQn=" + remembered + " currentQn=" + currentQn);
        return out;
    }

    /** 切哔哩清晰度档：记进度、记偏好、按新档重新解析，起播后 seek 回进度。 */
    private void switchQn(int qn, String label) {
        if (qn <= 0 || qn == currentQn) return;
        pendingSeekMs = sttCurrentPosMs();
        SpiderPlayerPrefs.rememberQualityQn(this, qn);
        SpiderLog.log("bili-quality-fix2 switch qn " + currentQn + "->" + qn
                + " label=" + label + " seekMs=" + pendingSeekMs);
        Toast.makeText(this, "清晰度：" + label, Toast.LENGTH_SHORT).show();
        resolveEpisode(reorderEpUrlForQn(epUrl, qn), epIndex);
    }

    // fix53：切音质线路：直接换这条的 URL 播，不重新调 playerContent。
    // FILE_LOADED 会再次触发，currentSubsUrl 还在，外挂字幕自动重新 sub-add，
    // 不用单独处理。只记 label，不记 URL。
    private void switchQualityLine(int idx) {
        if (qualityLines == null || idx < 0 || idx >= qualityLines.size()) return;
        if (idx == qualityIdx) return;
        SpiderHelper.PlayLine ln = qualityLines.get(idx);
        if (ln == null || ln.url == null || ln.url.length() == 0) return;
        qualityIdx = idx;
        pendingSeekMs = sttCurrentPosMs();
        currentPlayUrl = ln.url;
        String label = ln.label == null ? "" : ln.label;
        SpiderLog.log("native mpvplayer switch quality line=" + label);
        Toast.makeText(this, "音质：" + (label.length() > 0 ? label : ("线路" + (idx + 1))),
                Toast.LENGTH_SHORT).show();
        playCandidateUrl(ln.url, 0);
    }

    /** 预取下一集的播放地址：本集开始播后在后台取好缓存起来。
     *  缓存 PlayInfo（url/parse/headers），切集时照常走 playCandidateUrl，
     *  直链直接播、parse==1 该嗅探还嗅探。取失败了也不影响，下次正常取。 */
    private void prefetchNextEpisode() {
        if (SpiderEpisodePrefetch.isQuotaSensitive(flag, title, siteKey, vodTag)) {
            if (!quotaGuardLogged) {
                quotaGuardLogged = true;
                SpiderLog.log("prefetch-quota-guard mpvplayer prefetch off flag=" + flag);
            }
            return;
        }
        if (eps == null || eps.isEmpty() || epIndex < 0 || epIndex + 1 >= eps.size()) return;
        final int nextIndex = epIndex + 1;
        if (prefetchedEpIndex == nextIndex && prefetchedPlayInfo != null) return;
        SpiderHelper.Episode nextEp = eps.get(nextIndex);
        if (nextEp == null || nextEp.url == null || nextEp.url.length() == 0) return;
        final String nextEpUrl = nextEp.url;
        final String nextSiteKey = siteKey;
        final String nextFlag = flag;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SiteApi api = SpiderHelper.getApi(SpiderMpvPlayerActivity.this);
                    if (api == null) return;
                    String json = api.playerContent(nextSiteKey, nextFlag, nextEpUrl, "[]");
                    SpiderHelper.PlayInfo info = parsePlayCompat(json);
                    // 期间用户要是切到别的集了，这份缓存就作废。
                    if (info != null && info.url != null && info.url.length() > 0
                            && nextIndex == epIndex + 1) {
                        prefetchedEpIndex = nextIndex;
                        prefetchedPlayInfo = info;
                        SpiderLog.log("native mpvplayer prefetch next ep=" + nextIndex + " ok");
                    }
                } catch (Throwable ignored) {}
            }
        }).start();
    }

    /**
     * fix58：算出实际交给 loadfile 的地址。这集头部已缓存好、且属于正在播的
     * 这个媒体地址（meta 里记的媒体 md5 对得上，切音质换了地址就对不上），
     * 就返回本地中继地址；否则返回源地址原样。只记日志，不弹错。
     * relayBypass 为真（这集中继已失败过一次）时直接走源地址，防循环。
     */
    private String resolveLoadUrl(String mediaUrl) {
        relayActive = false;
        if (relayBypass) return wrapSpiderProxy(mediaUrl);
        if (mediaUrl == null || mediaUrl.length() == 0) return mediaUrl;
        if (SpiderEpisodePrefetch.isPlaylistUrl(mediaUrl)) return mediaUrl;
        try {
            String relay = SpiderEpisodePrefetch.relayUrlFor(
                    this, siteKey, epUrl, mediaUrl, playHeaders);
            if (relay != null && relay.length() > 0) {
                relayActive = true;
                duojuRelayHit = true;
                SpiderLog.log("switch-timing relay=hit site=" + siteKey + " ep=" + epIndex);
                return relay;
            }
            duojuRelayHit = false;
            SpiderLog.log("switch-timing relay=miss site=" + siteKey + " ep=" + epIndex);
        } catch (Throwable ignored) {
        }
        return wrapSpiderProxy(mediaUrl);
    }

    /**
     * fix80e：蜘蛛自带的本地代理地址（比如汽水音乐 127.0.0.1:41693/audio/xxx），
     * mpv 直接去拉经常 404——蜘蛛自己的 token 服务不稳，mpv 的头也不对。
     * 改走 App 自带的万能媒体代理（18080 JarApiServer /proxy?url=...，
     * OkHttp 拉，跳过 SSL 校验，跟随重定向，支持 Range/Referer），比 mpv
     * 直连稳得多。8083 是 JsServer 的口子（js 蜘蛛服务占着），不用它。
     * App 自己的 /ep/ 中继地址和 9978 TVBox 代理地址不要动。
     * 18080 没跑起来时原样返回，不把路堵死。
     */
    private String wrapSpiderProxy(String url) {
        if (url == null || url.length() == 0) return url;
        if (!url.startsWith("http://127.0.0.1:") && !url.startsWith("https://127.0.0.1:")) return url;
        if (url.contains("/ep/")) return url;
        if (url.contains("/proxy")) return url;
        // 多聚本地后端流直连：再走 18080 代理多一跳，
        // 切集起播慢 3-4 秒（2026-12-26 日志实证）。
        if ("wm_duoju".equals(siteKey) || url.contains("127.0.0.1:2593/")) {
            SpiderLog.log("duoju-native direct local stream, skip wrap proxy");
            return url;
        }
        if (!WmServerManager.JarApiServer.isStarted()) return url;
        try {
            String encoded = java.net.URLEncoder.encode(url, "UTF-8");
            String wrapped = "http://127.0.0.1:18080/proxy?url=" + encoded;
            SpiderLog.log("native mpvplayer wrap proxy url=" + url + " -> " + wrapped);
            return wrapped;
        } catch (Throwable ignored) {
            return url;
        }
    }

    /** fix58：把头部预取窗口滑到当前集（下一集、下下集、再往后一集）。 */
    private void updateHeadWindow() {
        if (SpiderEpisodePrefetch.isQuotaSensitive(flag, title, siteKey, vodTag)) return;
        try {
            SpiderEpisodePrefetch.updateWindow(this, siteKey, flag, eps, epIndex);
        } catch (Throwable ignored) {
        }
    }

    private void postResolveFail(final String reason) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (destroyed || isFinishing()) return;
                resolving = false;
                if (revertLineSwitchIfPending(reason)) return;
                showFailDialog(reason);
            }
        });
    }

    // ---------------------------------------------------------------------------------------------
    // 候选地址统一入口 + 内置 WebView 嗅探（第 7 期 fix7）
    // ---------------------------------------------------------------------------------------------

    /**
     * 拿到候选地址后统一走这里：parse==0 的直链永远直接播（带 header）；
     * parse==1 的地址本身是媒体也直接播，不是才启动内置 WebView 嗅探出
     * 真地址再播。解析路径和直传路径都走这里，下一集切集也一样。
     */
    private void playCandidateUrl(String url, int parse) {
        if (destroyed || isFinishing()) return;
        if (url == null || url.length() == 0) {
            showFailDialog("没有拿到播放地址");
            return;
        }
        // bili-quality-fix2：proxy://do=.. 是 TVBox 本地代理形态，展开成
        // 自家代理 http 地址再播（do=bili 由 jar proxy 生成 MPD 清单）。
        if (url.startsWith("proxy://")) {
            int port = SpiderProxyServer.getPort();
            if (port <= 0) {
                // host-compat-audit1: proxy server not up (cold
                // start straight into the player). Feeding the raw
                // proxy:// url to an engine or the sniffer only
                // burns the failure path; say so plainly.
                SpiderLog.log("host-compat-audit1 proxy url but proxy server down");
                showFailDialog("本地代理未启动，无法播放代理地址");
                return;
            }
            String rest = url.substring("proxy://".length());
            // host-compat-audit1: also accept the long form
            // proxy://127.0.0.1:9978/proxy?do=.. some spiders emit.
            int proxyPath = rest.indexOf("/proxy?");
            if (proxyPath >= 0) rest = rest.substring(proxyPath + "/proxy?".length());
            String expanded = "http://127.0.0.1:" + port + "/proxy?" + rest;
            SpiderLog.log("bili-quality-fix2 expand proxy url port=" + port);
            url = expanded;
            parse = 0;
        }
        sniffed = false;
        currentPlayParse = parse;
        // bili-dash-fix2：清单（data: 内联或 format 声明 DASH/HLS）永远
        // 不进嗅探——fix1 实测 data: 清单被 retry sniff 在 WebView 里
        // 空转 40 秒。data: 清单先规范化落本地文件再喂 Media3（绕开
        // data scheme 数据源 + 多 AdaptationSet 同型清单的 loader 崩溃），
        // 分片仍走带头的 HTTP 数据源；失败由 fallbackToMpv 兜底。
        if (isDataManifest(url) || (parse == 0 && isManifestUrl(url)
                && url.toLowerCase(Locale.US).startsWith("data:"))) {
            currentPlayUrl = url;
            String file = writeDataManifestFile(url);
            currentLoadUrl = file != null ? "file://" + file : url;
            setButtonsEnabled(true);
            SpiderLog.log("bili-dash-fix2 route data manifest -> media3 mime="
                    + effectiveManifestMime(url) + " format=" + currentPlayFormat
                    + " file=" + (file != null) + " urlLen=" + url.length());
            playWithExo();
            return;
        }
        // 第 7 期 fix8：parse==0 是 spider 已经解析出的直链（比如油管3601 的
        // googlevideo videoplayback 直链，没有 .mp4/.m3u8 后缀也一样），永远
        // 直接播、不嗅探；只有 parse==1 且地址本身不是媒体地址时才启动嗅探。
        // host-compat-audit1: parse=1 with a declared format /
        // manifest / local-proxy / direct-media-extension url is
        // already a stream, not a web page; sniffing it (the old
        // isMediaUrl misses .mpd/.ts/.webm/audio) wasted the
        // sniff timeout. Only true web pages go to the sniffer.
        if (parse == 0 || SpiderSniffer.isMediaUrl(url)
                || isManifestUrl(url) || isLocalProxyUrl(url)
                || isDirectMediaExtension(url)) {
            currentPlayUrl = url;
            // dlna-cast-next-fix1: episode switch (auto/manual)
            // while casting: push new url to same TV, proxy
            // rewritten to LAN IP inside DlnaCast. Phone flow
            // below untouched; success pauses phone, failure
            // keeps phone playing. Same-url retries deduped.
            if (DlnaCast.isCasting()) {
                DlnaCast.pushNext(this, btnCast, url, title,
                        castHooks().label(), castListener(), castHooks());
            }
            // fix58：这集头部已缓存好就播本地中继地址（先吃本地头部立刻起播，
            // 剩下的字节中继从源地址边下边吐）；没缓存好就直接走源地址。
            // currentPlayUrl 保持源地址不变（重试嗅探和歌词文件名都用它）。
            currentLoadUrl = resolveLoadUrl(url);
            setButtonsEnabled(true);
            // 引擎在本页内选：Media3 用 ExoPlayer，mpv 走老路。
            // sniff-live-mpvfallback: forced handover stays on mpv.
            if (!forceMpvEngine && SpiderPlayerPrefs.isMedia3(this)) {
                playWithExo();
                return;
            }
            // mpv：先停掉 ExoPlayer（如果它在播），画面切回 SurfaceView。
            stopExoPlayback();
            if (surfaceView != null) surfaceView.setVisibility(View.VISIBLE);
            if (exoPlayerView != null) exoPlayerView.setVisibility(View.GONE);
            if (mpv == null) {
                // 第一集：先解析、再建 MPV（header 要在 init 前设进去）。
                initMpv();
            } else {
                // 切集 / 嗅探重试：换地址前先把当前 header 重新设进 MPV
                //（user-agent/referrer 是运行时可改的 option；新一集或重试
                // 嗅探抓到的 header 靠这一步生效）。
                applyPlayHeaders();
                try {
                    fileLoaded = false;
                    paused = DlnaCast.isCasting();
                    updatePlayBtn();
                    mpv.command(new String[]{"loadfile", currentLoadUrl});
                    if (paused) {
                        try { mpv.setPropertyBoolean("pause", true); }
                        catch (Throwable ignored) { }
                        SpiderLog.log("dlna-cast-pause-fix1 spider mpv phone paused epIndex="
                                + epIndex + " ep=[" + epName + "]");
                    }
                    if (bgMode && !DlnaCast.isCasting()) {
                        try { mpv.setPropertyBoolean("pause", false); }
                        catch (Throwable ignored) { }
                    }
                } catch (Throwable e) {
                    SpiderLog.log("native mpvplayer fail loadfile " + e);
                    dumpMpvLog();
                    showFailDialog("loadfile 失败：" + e.getMessage());
                }
            }
            return;
        }
        // parse==1 且不是媒体地址：启动嗅探。
        SpiderLog.log("native mpvplayer parse=1 sniff start");
        startSniff(url);
    }

    /** 启动内置 WebView 嗅探：1px 隐形 WebView 加载解析页，拦截其中的媒体地址。 */
    private void startSniff(String url) {
        // bili-dash-fix2：data:/清单绝不进嗅探，直接失败框。
        // sniff-guard-fix1：本地代理/明确媒体地址同样不进嗅探。
        if (!isSniffableUrl(url)) {
            SpiderLog.log("sniff-guard-fix1 sniff blocked parse="
                    + currentPlayParse + " localProxy=" + isLocalProxyUrl(url)
                    + " media=" + SpiderSniffer.isMediaUrl(url));
            showFailDialog("播放失败，已停止重试。\n可换线路或换集再试。");
            return;
        }
        destroySniffer();
        resolving = true;
        showSpinner();
        setButtonsEnabled(false);
        sniffer = new SpiderSniffer(this, videoBox, new SpiderSniffer.Listener() {
            @Override
            public void onFound(final String foundUrl,
                    final Map<String, String> requestHeaders) {
                if (destroyed || isFinishing()) return;
                resolving = false;
                String u = foundUrl.length() > 120 ? foundUrl.substring(0, 120) : foundUrl;
                SpiderLog.log("native mpvplayer sniff found url=" + u);
                // 第 7 期 fix8：把浏览器实际发请求时用的 header（里面有
                // Referer、User-Agent）合并进 playHeaders，抓到的优先覆盖；
                // loadfile 前 applyPlayHeaders() 会把它们重新设进 MPV。
                if (requestHeaders != null) {
                    for (Map.Entry<String, String> e : requestHeaders.entrySet()) {
                        if (e.getKey() != null && e.getValue() != null) {
                            playHeaders.put(e.getKey(), e.getValue());
                        }
                    }
                }
                setButtonsEnabled(true);
                currentPlayFormat = "";
                playCandidateUrl(foundUrl, 0);
                sniffed = true;
            }

            @Override
            public void onTimeout() {
                if (destroyed || isFinishing()) return;
                resolving = false;
                SpiderLog.log("native mpvplayer sniff timeout");
                showFailDialog("嗅探超时，没有找到播放地址。");
            }
        });
        sniffer.start(url, playHeaders);
    }

    /** 销毁嗅探器（可重复调）。 */
    private void destroySniffer() {
        if (sniffer != null) {
            try {
                sniffer.destroy();
            } catch (Throwable ignored) {
            }
            sniffer = null;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // MPV 本体
    // ---------------------------------------------------------------------------------------------

    /** 建 MPV 实例：create → 设 option → init。surface 就绪后才开播。 */
    private void initMpv() {
        try {
            mpv = MPVLib.create(this);
            if (mpv == null) {
                SpiderLog.log("native mpvplayer fail create returned null");
                showFailDialog("MPV 启动失败");
                return;
            }
            mpv.setOptionString("vo", "gpu");
            mpv.setOptionString("gpu-context", "android");
            // sniff-mpv-soft: sniffed direct play (forceMpv + playUrl,
            // no site) green-screens with mediacodec hwdec on this
            // device; force software decoding for that path only.
            // sniff-cdrm-hwdec: cdrm intercept stream gave audio
            // only with software decode (webpage too); try
            // mediacodec for this path.
            boolean sniffDirectSoft = forceMpvEngine && !cdrmJs
                    && playUrl.length() > 0 && siteKey.length() == 0;
            mpv.setOptionString("hwdec", sniffDirectSoft ? "no" : "mediacodec");
            if (sniffDirectSoft) {
                SpiderLog.log("sniff-mpv-soft hwdec=no direct sniffed play");
            }
            mpv.setOptionString("ao", "audiotrack");
            if (cdrmJs) {
                // sniff-cdrm-js-fix4: live fMP4 over local proxy; give
                // mpv a real cache so page append bursts do not starve it.
                mpv.setOptionString("cache", "yes");
                mpv.setOptionString("cache-secs", "30");
                mpv.setOptionString("demuxer-max-bytes", "64MiB");
                mpv.setOptionString("demuxer-readahead-secs", "20");
                SpiderLog.log("sniff-cdrm-js-fix4 mpv cache options set");
            }
            // 第 11 期 fix9：显式保住宽高比——默认本就是 yes，但全屏/小窗被压扁
            // 说明光靠默认不够（surface 被拉满窗口时 VO 可能跟着拉伸）；下面
            // layoutSurfaceToVideoAspect() 会把 surface 本身按视频比例定尺寸，
            // 这里再加一道保险，两处一起保证画面不变形。
            mpv.setOptionString("keepaspect", "yes");
            // fix56：纯音频（无视频轨）时也强制开视频输出。MPV 的字幕是画在
            // 视频帧上的，没有 VO，字幕轨就算加进去了也无处显示（fix55 真机
            // 日志：Subs sid=1 已选中、video=eof，画面就是没词）。force-window
            // 只影响无视频轨的文件（有视频的本来就会开窗口），在 init() 前
            // 设才生效。
            mpv.setOptionString("force-window", "yes");
            // fix57：歌词字放大一点——MPV 默认 sub-font-size 是 55，
            // 70 比默认大约 27%，用户说的“一点点大”。和 force-window
            // 一样在 init() 前设才生效；只影响字幕/歌词的字号。
            mpv.setOptionString("sub-font-size", "70");
            // fix12：建 MPV 时就按保存的比例档位设选项（4:3/16:9/全框），
            // 不然每次进播放页都要先播一会儿自动比例、再被档位纠过来。
            applyAspectModeAtInit();
            // 第 7 期 fix9：libmpv 内嵌的 mbedTLS 在 Android 上没有可用 CA 证书包，
            // 所有 https 流都会报 "TLS certificate verification failed"（fix8 日志实测：
            // "[e][curl] TLS certificate verification failed."），mpv 自己也提示
            // "pass --tls-verify=no"。关掉校验只影响 MPV 自己的流，不影响应用其他网络。
            mpv.setOptionString("tls-verify", "no");
            SpiderLog.log("native mpvplayer tls-verify off");
            // 第 7 期 fix8：把 MPV 自己的日志写进应用私有目录（-13 的真因
            // 要看这个；只在失败时把最后 40 行打进 spider-debug）。
            try {
                mpv.setOptionString("log-file",
                        new File(getFilesDir(), "mpv.log").getAbsolutePath());
                mpv.setOptionString("msg-level", "all=v");
            } catch (Throwable ignored) {
            }
            applyPlayHeaders();
            observer = new MPVLib.EventObserver() {
                @Override
                public void event(int eventId) {
                    if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) {
                        fileLoaded = true;
                        bgSkipCount = 0;
                        SpiderLog.log("native mpvplayer started");
                        if (pendingSeekMs > 3000) {
                            try {
                                mpv.command(new String[]{"seek",
                                        String.valueOf(pendingSeekMs / 1000.0), "absolute"});
                                SpiderLog.log("bili-quality-fix2 mpv seek back ms="
                                        + pendingSeekMs);
                            } catch (Throwable ignored) {
                            }
                            pendingSeekMs = 0;
                        }
                        // fix55：歌词字幕。优先走内联 lrc 转成的本地 SRT 文件（App 自己
                        // 写进 getCacheDir()，不依赖 py 的本地小服务）；只有 lrc 为空
                        // 时才用 fix52 的 subsUrl。sub-add 带 "select" 显式选中新轨，
                        // 再把 sub-visibility 打开，确保字幕可见（两条都是 mpv 标准
                        // 命令，set 的用法和换声道/改比例那几处一样）。切音质线路后
                        // FILE_LOADED 再触发，路径还在，自动重新加一次。加失败只记
                        // 日志不崩。只记 SRT 文本长度，不记路径里的敏感内容。
                        // subs-lyrics-fix1: lrc 不再 sub-add 当字幕，
                        // 滚动歌词已显示；只加真正的字幕 subsUrl。
                        if (currentSubsUrl != null && currentSubsUrl.length() > 0) {
                            try {
                                mpv.command(new String[]{"sub-add", currentSubsUrl, "select"});
                                try { mpv.command(new String[]{"set", "sub-visibility", "yes"}); } catch (Throwable ignored) {}
                                SpiderLog.log("native mpvplayer subs url len=" + currentSubsUrl.length());
                            } catch (Throwable e) {
                                SpiderLog.log("native mpvplayer sub-add fail: " + e);
                            }
                        }
                        // 第 7 期 fix10：started 时也打一次 mpv 日志（失败时才打
                        // 看不到 VO 初始化和视频流信息；这轮文件已加载开始播了，
                        // 但用户说没画面，要看看到底有没有视频轨道、用什么解码）。
                        dumpMpvLog();
                        String w = prop("video-params/w");
                        String h = prop("video-params/h");
                        String vcodec = prop("video-codec");
                        String vfmt = prop("video-format");
                        String hwdec = prop("hwdec-current");
                        String acodec = prop("audio-codec");
                        SpiderLog.log("native mpvplayer video w=" + w + " h=" + h
                                + " codec=" + vcodec + " fmt=" + vfmt
                                + " hwdec=" + hwdec + " acodec=" + acodec);
                        // 第 9 期：记下视频实际宽高，视频窗口按比例改高度；
                        // 全屏按钮靠它判断宽视频还是竖视频。
                        try {
                            videoW = Integer.parseInt(w);
                            videoH = Integer.parseInt(h);
                        } catch (Throwable ignored) {
                            videoW = 0;
                            videoH = 0;
                        }
                        if (w == null || w.length() == 0 || "?".equals(w) || "0".equals(w)) {
                            SpiderLog.log("native mpvplayer video no video track w=" + w);
                            // fix56：纯音频且有歌词——force-window 已在 init 时打开，
                            // VO 会画黑帧+字幕；记一行方便确认这条路走了。有歌词
                            // 时不弹“没有视频画面”提示（那是音乐，不是视频格式问题）。
                            if (hasLyrics()) {
                                SpiderLog.log("native mpvplayer force window for audio lyrics");
                            } else {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        Toast.makeText(SpiderMpvPlayerActivity.this,
                                                "MPV 已开播但没有视频画面（可能是视频格式问题）",
                                                Toast.LENGTH_LONG).show();
                                    }
                                });
                            }
                        }
                        setButtonsEnabled(true);
                        // 第 8 期：开播了，播放按钮同步成“暂停”，控制条重新计时 4 秒隐藏。
                        // observer 回调不在主线程，改 View 必须 post 到主线程。
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                hideSpinner();
                                updatePlayBtn();
                                applyVideoAspect();
                                // 第 11 期 fix9：纯音频（没有视频轨）显示封面图，
                                // 有视频画面就藏起来；切集时每次 FILE_LOADED 都重算。
                                // fix57：纯音频且有歌词时封面+歌词同屏——封面缩到
                                // 上半区（showCoverTop），不再像 fix56 那样整个藏
                                // 起来；底部露出来显示黑底+歌词。没歌词时照旧全屏
                                // 显示封面。
                                if (videoW > 0 && videoH > 0) {
                                    hideCover();
                                } else if (hasLyrics()) {
                                    showCoverTop();
                                } else {
                                    showCover();
                                }
                                refreshLyricsOverlay();
                                showControls();
                            }
                        });
                    }
                }

                @Override
                public void eventEndFile(int reason, int error) {
                    // 第 11 期 fix20：正常播完（EOF）自动播下一集；之前这里只处理
                    // ERROR，播完就停住了。手动切集时 loadfile 会让旧文件以 STOP
                    // 结束，不是 EOF，所以不会多跳一集；小窗里也不屏蔽。
                    if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF) {
                        SpiderLog.log("player-bg-next-fix1 mpv eof bgMode=" + bgMode + " auto next");
                        // observer 回调不在主线程，playNext 碰 UI（Toast/标题/选集）
                        // 必须 post 到主线程；最后一集/没有选集列表时 playNext
                        // 自己会弹提示，不用在这里特殊处理。
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!destroyed && !isFinishing()) {
                                    playNext();
                                }
                            }
                        });
                        return;
                    }
                    if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) {
                        SpiderLog.log("native mpvplayer fail end file error=" + error);
                        dumpMpvLog();
                        // fix58：正在播本地中继地址时失败，先退回源地址直接播一次
                        //（中继服务挂了 / 头部文件没了都可能）；源地址也失败再走
                        // 下面原有的嗅探重试。只退一次，relayBypass 防循环。
                        if (relayActive && !relayBypass && currentPlayUrl != null
                                && currentPlayUrl.length() > 0) {
                            relayBypass = true;
                            relayActive = false;
                            final String srcUrl = currentPlayUrl;
                            SpiderLog.log("native prefetch relay fail, fallback to source");
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (!destroyed && !isFinishing()) {
                                        playCandidateUrl(srcUrl, 0);
                                    }
                                }
                            });
                            return;
                        }
                        // fix80f：本地代理 404 的自动重解析已临时停用——
                        // 实测它会在重解析成功后闪退（连带详情页自动重进），
                        // 根因要看崩溃堆栈。先走下面原有的嗅探/弹框，
                        // 用户点重试就是一次新的解析，不会闪退。
                        // （重试计数 retryResolveCount/retryResolveEpIndex
                        // 保留着，等堆栈确认后再决定是否恢复自动重试。）
                        // 第 7 期 fix8：第一次失败先不弹框，启动一次嗅探重试
                        //（嗅探会抓浏览器实际请求头，合并进 header 再试一次）；
                        // 嗅不到或第二次失败再弹框。最多重试一次，不循环。
                        // sniff-guard-fix1：只有 parse=1 网页地址失败才
                        // 重试嗅探；parse=0 直链/本地代理/媒体后缀/data:/
                        // 清单失败直接弹框（代理 500 嗅探救不了）。
                        if (!retrySniffed && currentPlayParse == 1
                                && isSniffableUrl(currentPlayUrl)) {
                            retrySniffed = true;
                            String u = currentPlayUrl.length() > 120
                                    ? currentPlayUrl.substring(0, 120) : currentPlayUrl;
                            SpiderLog.log("native mpvplayer retry sniff url=" + u);
                            // observer 回调不在主线程，嗅探 WebView 要主线程建。
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (!destroyed && !isFinishing()) {
                                        startSniff(currentPlayUrl);
                                    }
                                }
                            });
                            return;
                        }
                        showFailDialog("MPV 播放出错（" + error + "）");
                    }
                }

                @Override
                public void eventProperty(String property) {
                }

                @Override
                public void eventProperty(String property, long value) {
                }

                @Override
                public void eventProperty(String property, double value) {
                }

                @Override
                public void eventProperty(String property, boolean value) {
                }

                @Override
                public void eventProperty(String property, String value) {
                }
            };
            mpv.addObserver(observer);
            mpv.init();
            mpvReady = true;
            maybeStart();
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail " + e);
            showFailDialog("MPV 启动失败：" + e.getMessage());
        }
    }

    /** header 的 key 大小写都要认（User-Agent / user-agent 都是它）。 */
    private String findHeader(String name) {
        if (playHeaders == null) return null;
        for (Map.Entry<String, String> e : playHeaders.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    /**
     * 把当前 playHeaders 里的 User-Agent / Referer 设进 MPV（这两个是
     * 运行时可改的 option，loadfile 前重设也生效；切集、-13 嗅探重试时
     * 新 header 靠这一步生效）。没有就不设。
     */
    private void applyPlayHeaders() {
        if (mpv == null) return;
        try {
            // guazi-fix1: always set (empty clears previous episode
            // headers; stale Cookie/Referer to a new CDN causes 403).
            String ua = findHeader("User-Agent");
            mpv.setOptionString("user-agent", ua == null ? "" : ua);
            if (ua != null && ua.length() > 0) {
                SpiderLog.log("native mpvplayer user-agent set");
            }
            String ref = findHeader("Referer");
            mpv.setOptionString("referrer", ref == null ? "" : ref);
            if (ref != null && ref.length() > 0) {
                SpiderLog.log("native mpvplayer referrer set");
            }
            // bili-dash-fix2：其余头（Cookie/Origin 等）走 http-header-fields
            // 全带上。fix1 兜底只设了 UA/Referer，ffmpeg dash 拉 B站分片
            // 没 Cookie 直接失败。mpv 列表选项用逗号分隔，值里的逗号/反斜杠
            // 按 mpv 规则转义。只打键名不打值。
            if (playHeaders == null || playHeaders.isEmpty()) {
                mpv.setOptionString("http-header-fields", "");
            }
            if (playHeaders != null && !playHeaders.isEmpty()) {
                StringBuilder fields = new StringBuilder();
                StringBuilder keys = new StringBuilder();
                for (Map.Entry<String, String> e : playHeaders.entrySet()) {
                    String k = e.getKey();
                    String v = e.getValue();
                    if (k == null || v == null || v.length() == 0) continue;
                    if (k.equalsIgnoreCase("User-Agent")
                            || k.equalsIgnoreCase("Referer")) continue;
                    if (fields.length() > 0) fields.append(",");
                    fields.append(k).append(": ")
                            .append(v.replace("\\", "\\\\").replace(",", "\\,"));
                    if (keys.length() > 0) keys.append(",");
                    keys.append(k);
                }
                mpv.setOptionString("http-header-fields", fields.toString());
                if (fields.length() > 0) {
                    SpiderLog.log("bili-dash-fix2 mpv http-header-fields keys=["
                            + keys.toString() + "]");
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail apply headers " + e);
        }
    }

    /**
     * 第 7 期 fix10：读一个 MPV 属性，失败或 null 就记 "?"。
     * observer 回调不在主线程，getPropertyString 本身也要包住。
     */
    private String prop(String name) {
        try {
            if (mpv == null) return "?";
            String v = mpv.getPropertyString(name);
            return v == null ? "?" : v;
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /**
     * 第 7 期 fix8：把 MPV 自己的日志文件最后 40 行打进 spider-debug
     *（每行截到 200 字符；文件不存在或读失败也不崩，只打一行失败日志）。
     */
    private void dumpMpvLog() {
        try {
            File f = new File(getFilesDir(), "mpv.log");
            if (!f.exists()) {
                SpiderLog.log("native mpvplayer log dump failed no log file");
                return;
            }
            ArrayList<String> lines = new ArrayList<String>();
            BufferedReader br = new BufferedReader(new FileReader(f));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    lines.add(line);
                    if (lines.size() > 40) lines.remove(0);
                }
            } finally {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
            for (String line : lines) {
                if (line.length() > 200) line = line.substring(0, 200);
                SpiderLog.log("native mpvlog " + line);
            }
            SpiderLog.log("native mpvplayer log dumped lines=" + lines.size());
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer log dump failed " + e.getMessage());
        }
    }

    /** mpv 和 surface 都就绪才真正开播（两个条件谁后到谁触发）。 */
    private void maybeStart() {
        if (!mpvReady || !surfaceReady || mpv == null) return;
        if (currentPlayUrl == null || currentPlayUrl.length() == 0) {
            SpiderLog.log("native mpvplayer fail empty url");
            showFailDialog("没有可播放的链接");
            return;
        }
        // 第 7 期 fix11：详情页先进解析再建 MPV，surface 往往比 MPV 先建好——
        // surfaceCreated 触发时 mpv 还是 null，attachSurface 被跳过，之后再也没
        // 人补调，MPV 拿不到画面输出口（有声没画面）。loadfile 之前在这里补调一次，
        // 覆盖所有时序；surface 后建的情况 surfaceCreated 里已经 attach 过，
        // 这里重复 attach 同一个 surface 是无害的。
        if (surfaceReady && holder != null) {
            try {
                mpv.attachSurface(holder.getSurface());
                SpiderLog.log("native mpvplayer attach surface before loadfile");
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer fail attachSurface before loadfile " + e);
            }
        }
        // 第 11 期 fix10：surface 重建（如进小窗时 surface 销毁重建）会再调到
        // 这里；已经播起来的文件只补 attach、不再 loadfile，不然进一次小窗
        // 就从头重播。切集时 fileLoaded 已在换地址前置 false，不受影响。
        if (fileLoaded) return;
        try {
            // fix58：第一次起播也走中继地址（currentLoadUrl 在 playCandidateUrl
            // 里已经算好；这里没算好时回退到源地址，不影响旧行为）。
            String loadUrl = currentLoadUrl == null || currentLoadUrl.length() == 0
                    ? currentPlayUrl : currentLoadUrl;
            mpv.command(new String[]{"loadfile", loadUrl});
            // sniff-cdrm-js: attach the descrambled audio track.
            if (cdrmJs && cdrmAudioUrl.length() > 0 && !cdrmAudioAdded) {
                cdrmAudioAdded = true;
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        try {
                            if (mpv != null) {
                                mpv.command(new String[]{"audio-add", cdrmAudioUrl, "select"});
                                SpiderLog.log("sniff-cdrm-js audio-add sent");
                            }
                        } catch (Throwable e) {
                            SpiderLog.log("sniff-cdrm-js audio-add fail " + e);
                        }
                    }
                }, 1500L);
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail loadfile " + e);
            dumpMpvLog();
            showFailDialog("loadfile 失败：" + e.getMessage());
        }
    }

    // dlna-cast-fix1: 影视投屏入口。当前播放地址（含 127.0.0.1
    // 本地代理）由 DlnaCast 改写局域网 IP 透传给电视；投屏中
    // 手机暂停，停止投屏按电视进度回手机续播。
    private DlnaCast.Listener castListener() {
        return new DlnaCast.Listener() {
            @Override public long currentPositionMs() {
                return sttCurrentPosMs();
            }
            @Override public void onCastingStarted() {
                try {
                    paused = true;
                    if (isExoActive() && exoPlayer != null) {
                        exoPlayer.setPlayWhenReady(false);
                    } else if (mpv != null) {
                        mpv.setPropertyBoolean("pause", true);
                    }
                    updatePlayBtn();
                } catch (Throwable ignored) {}
                SpiderLog.log("dlna-cast-next-fix1 spider player paused for cast"
                        + " epIndex=" + epIndex + " ep=[" + epName + "]");
            }
            @Override public void onCastingStopped(long positionMs) {
                try {
                    paused = false;
                    if (isExoActive() && exoPlayer != null) {
                        if (positionMs > 0) exoPlayer.seekTo(positionMs);
                        exoPlayer.setPlayWhenReady(true);
                    } else if (mpv != null) {
                        if (positionMs > 0) {
                            mpv.command(new String[]{"seek",
                                    String.valueOf(positionMs / 1000), "absolute"});
                        }
                        mpv.setPropertyBoolean("pause", false);
                    }
                    updatePlayBtn();
                } catch (Throwable ignored) {}
                SpiderLog.log("dlna-cast-next-fix1 spider player resume posMs="
                        + positionMs);
            }
        };
    }

    // dlna-cast-next-fix1: TV finished -> existing playNext()
    // (same line, next episode, fresh resolve); when the new
    // url reaches playCandidateUrl it is pushed to the same TV.
    private DlnaCast.Hooks castHooks() {
        return new DlnaCast.Hooks() {
            @Override public boolean hasNext() {
                return eps != null && epIndex + 1 < eps.size();
            }
            @Override public void playNextForCast() {
                SpiderLog.log("dlna-cast-next-fix1 cast auto next from="
                        + epIndex + " ep=[" + epName + "]");
                playNext();
            }
            @Override public String label() {
                return "第" + (epIndex + 1) + "集 " + epName;
            }
        };
    }

    private void showCastDialog() {
        // dlna-push-series-fix1: whole-series push to OK影视 box.
        final java.util.List<String[]> castEps = new java.util.ArrayList<String[]>();
        if (eps != null) {
            for (SpiderHelper.Episode ep : eps) {
                if (ep != null && ep.url != null && ep.url.length() > 0) {
                    castEps.add(new String[]{ep.name == null ? "" : ep.name, ep.url});
                }
            }
        }
        final String castSiteKey = siteKey;
        final String castFlag = flag;
        final android.content.Context appCtx = getApplicationContext();
        final String castPic = posterUrl;
        final String castContent = vodContent;
        final int castCur = epIndex;
        DlnaCast.Series series = castEps.size() > 1 ? new DlnaCast.Series() {
            @Override public java.util.List<String[]> episodes() { return castEps; }
            @Override public String pic() { return castPic == null ? "" : castPic; }
            @Override public String content() {
                return castContent == null ? "" : SpiderHelper.stripHtml(castContent);
            }
            @Override public String flagName() {
                return castFlag == null || castFlag.length() == 0 ? "lzweb" : castFlag;
            }
            @Override public int currentIndex() { return castCur; }
            @Override public String resolve(String epUrl) {
                try {
                    SiteApi api = SpiderHelper.getApi(appCtx);
                    if (api == null) return "";
                    String json = api.playerContent(castSiteKey, castFlag, epUrl, "[]");
                    SpiderHelper.PlayInfo info = parsePlayCompat(json);
                    if (info == null || info.url == null) return "";
                    SpiderLog.log("dlna-push-series-fix1 activity resolve ok"
                            + " urlLen=" + info.url.length() + " parse=" + info.parse);
                    return info.url;
                } catch (Throwable e) {
                    SpiderLog.log("dlna-push-series-fix1 activity resolve fail " + e);
                    return "";
                }
            }
        } : null;
        DlnaCast.showCast(this, btnCast, currentPlayUrl, title,
                castListener(), castHooks(), series);
    }

    /** 点播放/暂停按钮切换播放状态，按钮文字跟着变。 */
    private void togglePause() {
        if (!fileLoaded) return;
        if (isExoActive()) {
            try {
                paused = !paused;
                exoPlayer.setPlayWhenReady(!paused);
                updatePlayBtn();
                Toast.makeText(this, paused ? "已暂停" : "继续播放", Toast.LENGTH_SHORT).show();
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer fail togglePause media3 " + e);
            }
            return;
        }
        if (mpv == null) return;
        try {
            paused = !paused;
            mpv.setPropertyBoolean("pause", paused);
            updatePlayBtn();
            Toast.makeText(this, paused ? "已暂停" : "继续播放", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail togglePause " + e);
        }
    }

    /** 进小窗（PiP）：API 26+ 才支持；低版本提示。第 10 期：按视频比例智能——
     * 竖屏视频就是竖屏小窗，横屏就是横屏小窗；比例钳在 [1/2.39, 2.39]（Android 限制）。 */
    private void enterPip() {
        if (fullscreenMode == 0 && videoBox != null) {
            pipViaFullscreen = true;
            toggleFullscreen();
            SpiderLog.log("native mpvplayer pip via fullscreen");
            videoBox.postDelayed(new Runnable() {
                @Override public void run() { enterPipNow(); }
            }, 250);
            return;
        }
        enterPipNow();
    }

    private void enterPipNow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                if (videoW > 0 && videoH > 0) {
                    int rw = videoW;
                    int rh = videoH;
                    double ratio = rw / (double) rh;
                    if (ratio < 1.0 / 2.39) {
                        rw = 100;
                        rh = 239;
                    } else if (ratio > 2.39) {
                        rw = 239;
                        rh = 100;
                    }
                    PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                            .setAspectRatio(new Rational(rw, rh));
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setSeamlessResizeEnabled(false);
                    PictureInPictureParams params = builder.build();
                    enterPictureInPictureMode(params);
                    SpiderLog.log("native mpvplayer pip aspect=" + rw + ":" + rh);
                } else {
                    enterPictureInPictureMode();
                    SpiderLog.log("native mpvplayer pip aspect=unknown");
                }
                SpiderLog.log("native mpvplayer pip enter");
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer pip enter fail " + e);
                Toast.makeText(this, "进小窗失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, "当前系统不支持小窗", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 第 9 期：下面详情区（信息 / 线路 / 选集横排 / 简介）——第 11 期 fix8 改成这个顺序。
    // ---------------------------------------------------------------------------------------------

    /** 建下面详情区：ScrollView 里依次是信息行、线路、选集横排、简介；没数据就整区隐藏。 */
    // ---------------------------------------------------------------------------------------------
    // 氛围背景延续 + 上下滑切集（2026-12-08）
    // ---------------------------------------------------------------------------------------------

    /**
     * 氛围背景初始化：详情页带了主色就直接用；没带但有海报就自己算
     * （缓存命中同步、未命中后台算完淡入式应用）；浅色主题不整页染色，
     * 和详情页一致。只换 root/detailScroll 背景与 chip 底色，视频区纯黑不动。
     */
    private void initAmbient() {
        if (theme == null || !theme.isDark()) return;
        if (ambientTop != 0 && ambientBottom != 0) {
            ambientOn = true;
            applyAmbientBackground();
            return;
        }
        if (posterUrl == null || posterUrl.length() == 0) return;
        int[] cached = AmbientColor.getCached(posterUrl);
        if (cached != null) {
            setAmbientColors(cached);
            applyAmbientBackground();
            return;
        }
        final String url = posterUrl;
        PosterLoader.loadBitmap(url, new PosterLoader.BitmapCallback() {
            @Override
            public void onBitmap(Bitmap bmp) {
                if (bmp == null) return;
                final int[] colors = AmbientColor.compute(bmp);
                if (colors == null) return;
                AmbientColor.putCached(url, colors);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing()) return;
                        setAmbientColors(colors);
                        applyAmbientBackground();
                    }
                });
            }
        });
    }

    private void setAmbientColors(int[] colors) {
        ambientTop = colors[AmbientColor.TOP];
        ambientBottom = colors[AmbientColor.BOTTOM];
        ambientChipBg = colors[AmbientColor.CHIP_BG];
        ambientChipStroke = colors[AmbientColor.CHIP_STROKE];
        ambientOn = true;
    }

    /** 把主色渐变铺到 root，详情区透明露出渐变；chip/分隔线/更多按钮重刷底色。 */
    private void applyAmbientBackground() {
        if (!ambientOn || root == null) return;
        // player-bg-gradient-fix2: 用户选的播放背景优先，氛围色只刷 chip。
        root.setBackground(playerBgGradient());
        if (detailScroll != null) detailScroll.setBackgroundColor(0x00000000);
        for (int i = 0; i < ambientDividers.size(); i++) {
            ambientDividers.get(i).setBackgroundColor(
                    AmbientColor.withAlpha(ambientChipStroke, 0x66));
        }
        if (btnEpsMore != null) {
            btnEpsMore.setBackground(SpiderTheme.roundedStroke(this,
                    ambientChipBg, theme.accent, 16));
        }
        repaintAmbientChips();
    }

    /** 未选 chip 底：氛围开时主色派生色，否则主题 chipOff。 */
    private android.graphics.drawable.GradientDrawable ambientChipOff() {
        if (ambientOn) {
            return SpiderTheme.roundedStroke(this, ambientChipBg, ambientChipStroke, 16);
        }
        return SpiderTheme.chipOff(this, theme);
    }

    /** 主色晚到时只换未选 chip 的底色，选中态 accent 不动，不重建列表。 */
    private void repaintAmbientChips() {
        if (epsRow != null) {
            for (int i = 0; i < epsRow.getChildCount(); i++) {
                if (i != epIndex) epsRow.getChildAt(i).setBackground(ambientChipOff());
            }
        }
        if (srcRow != null) {
            for (int i = 0; i < srcRow.getChildCount(); i++) {
                if (i != srcIdx) srcRow.getChildAt(i).setBackground(ambientChipOff());
            }
        }
    }

    /** 方向映射集中一处：上滑（dy<0）= 下一集，下滑（dy>0）= 上一集。 */
    private int swipeTargetIndex(float dy) {
        return dy < 0 ? epIndex + 1 : epIndex - 1;
    }

    /**
     * 视频区手势：点按显隐控制栏（原有行为）+ 上下滑切集。
     * 审计结论：本页此前没有任何音量/亮度/横滑进度/双击/长按手势，
     * 只有单击显隐和底部 SeekBar，所以竖滑整片区域可用、不跟谁打架；
     * 判定上竖向主导（|dy|>24dp 且 |dy|>1.5|dx|）才算切集滑动，
     * 滑够 72dp 松手直接切换、不够取消；横滑不动作也不误触控制栏；
     * 顶部条/底部条是 videoBox 的子控件，触摸到不了这里，按钮照常。
     * 全屏/非全屏都挂在视频面上，PiP 小窗不触发。
     * 不显示提示文字（用户 2026-12-08 要求：直接切换就好，
     * 下方选集已标记当前第几集）；边界/单集滑动静默无动作。
     */
    private void installSwipeGesture(View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private long downMs;
            private boolean swiping;
            private Runnable longPressRunnable;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getX();
                        downY = ev.getY();
                        downMs = SystemClock.uptimeMillis();
                        swiping = false;
                        // longpress-speed-fix1: 长按 500ms 加速 2x，松手恢复。
                        longPressRunnable = new Runnable() {
                            @Override public void run() {
                                if (!swiping && fileLoaded) {
                                    longPressSpeed = true;
                                    applySpeedValue(3.0);
                                    SpiderLog.log("longpress-speed-fix2 3.0x exo="
                                            + isExoActive());
                                    Toast.makeText(SpiderMpvPlayerActivity.this,
                                            "3.0x 快进", Toast.LENGTH_SHORT).show();
                                }
                            }
                        };
                        handler.postDelayed(longPressRunnable, 500);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = ev.getX() - downX;
                        float dy = ev.getY() - downY;
                        if (!swiping && Math.abs(dy) > dp(24)
                                && Math.abs(dy) > Math.abs(dx) * 1.5f) {
                            swiping = true;
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP: {
                        if (longPressRunnable != null) {
                            handler.removeCallbacks(longPressRunnable);
                            longPressRunnable = null;
                        }
                        if (longPressSpeed) {
                            longPressSpeed = false;
                            applySpeedValue(SPEEDS[speedIdx]);
                            return true;
                        }
                        float dx = ev.getX() - downX;
                        float dy = ev.getY() - downY;
                        if (swiping) {
                            swiping = false;
                            if (Math.abs(dy) >= dp(72)) {
                                commitSwipeEpisode(dy);
                            }
                            return true;
                        }
                        // 点按：位移小、时间短，显隐控制栏（原单击行为）
                        float slop = dp(12);
                        if (dx * dx + dy * dy < slop * slop
                                && SystemClock.uptimeMillis() - downMs < 500) {
                            toggleControls();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL:
                    case MotionEvent.ACTION_POINTER_DOWN:
                        if (longPressRunnable != null) {
                            handler.removeCallbacks(longPressRunnable);
                            longPressRunnable = null;
                        }
                        if (longPressSpeed) {
                            longPressSpeed = false;
                            applySpeedValue(SPEEDS[speedIdx]);
                        }
                        swiping = false;
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    /** 松手切集：复用 playEpisode（线路不变、选集标记同步都在里面）。
     * 边界/单集静默无动作，不弹提示（用户要求不要提示文字）。 */
    private void commitSwipeEpisode(float dy) {
        if (isPipNow()) return;
        if (eps == null || eps.size() <= 1) return;
        int target = swipeTargetIndex(dy);
        if (target < 0 || target >= eps.size()) return;
        playEpisode(target);
    }

    private android.graphics.drawable.GradientDrawable playerBgGradient() {
        int idx = 0;
        try {
            idx = Integer.parseInt(android.preference.PreferenceManager
                    .getDefaultSharedPreferences(this)
                    .getString("pref_player_bg", "0"));
        } catch (Throwable ignored) {}
        // player-bg-bright-fix1: 光亮三段渐变，顶部发光、底部压暗保文字。
        int[][] presets = {
            {0xFF1DE9B6, 0xFF0B6E63, 0xFF052622}, // 青光
            {0xFF40C4FF, 0xFF1565C0, 0xFF06182E}, // 蓝光
            {0xFFE040FB, 0xFF6A1B9A, 0xFF1B0730}, // 紫光
            {0xFFFF5252, 0xFFAD1457, 0xFF2B0716}, // 玫瑰光
            {0xFF69F0AE, 0xFF1B7A43, 0xFF062B17}, // 翠绿光
            {0xFFFFD740, 0xFFB26A00, 0xFF2E1B00}, // 金光
            {0xFFB0BEC5, 0xFF455A64, 0xFF10181C}, // 银灰光
            {0xFF18FFFF, 0xFF5E35B1, 0xFF160B33}, // 青紫光
        };
        if (idx < 0 || idx >= presets.length) idx = 0;
        return new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                presets[idx]);
    }

    private void buildDetailSections() {
        detailScroll = new ScrollView(this);
        // 氛围开时详情区透明，露出 root 的主色渐变；视频区仍纯黑。
        detailScroll.setBackgroundColor(0x00000000);
        detailInner = new LinearLayout(this);
        detailInner.setOrientation(LinearLayout.VERTICAL);
        detailInner.setPadding(dp(12), dp(4), dp(12), dp(12));
        detailScroll.addView(detailInner, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(detailScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        // 选集区：标题 + 横向滚动行 + 行尾固定“更多”按钮
        epsSection = new LinearLayout(this);
        epsSection.setOrientation(LinearLayout.VERTICAL);
        // 倒序符号接在“选集”标题后面：正序 →，倒序 ←，点一下切换方向。
        LinearLayout epsTitleRow = new LinearLayout(this);
        epsTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        epsTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        epsTitle = makeSectionTitle("选集");
        epsTitleRow.addView(epsTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tvEpsReverseArrow = new TextView(this);
        tvEpsReverseArrow.setText(epsReversed ? "←" : "→");
        tvEpsReverseArrow.setTextSize(18);
        tvEpsReverseArrow.setTextColor(theme.accent);
        tvEpsReverseArrow.setPadding(dp(8), dp(2), dp(8), dp(2));
        tvEpsReverseArrow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleEpsReverse();
            }
        });
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arrowLp.leftMargin = dp(4);
        epsTitleRow.addView(tvEpsReverseArrow, arrowLp);
        epsSection.addView(epsTitleRow);
        LinearLayout epsBar = new LinearLayout(this);
        epsBar.setOrientation(LinearLayout.HORIZONTAL);
        epsBar.setGravity(Gravity.CENTER_VERTICAL);
        epsScroll = new HorizontalScrollView(this);
        epsScroll.setHorizontalScrollBarEnabled(false);
        epsRow = new LinearLayout(this);
        epsRow.setOrientation(LinearLayout.HORIZONTAL);
        epsRow.setPadding(0, dp(2), 0, dp(2));
        epsScroll.addView(epsRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        epsBar.addView(epsScroll, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        // 第 11 期 fix9：“更多”入口看不见的根因——之前“全部”按钮是滚动行里
        // 的最后一个子项，集一多就被滚出屏幕右边；renderEpsGrid 还会自动滚到
        // 当前集（一般在中间），按钮更到不了眼前；滚动条又关了，连个提示都没有。
        // 现在把它放滚动条外面固定在行尾，不管怎么滑都在这儿，点开带搜索的全集抽屉。
        btnEpsMore = new Button(this);
        btnEpsMore.setText("更多");
        btnEpsMore.setTextSize(13);
        btnEpsMore.setAllCaps(false);
        btnEpsMore.setMinWidth(dp(56));
        btnEpsMore.setPadding(dp(10), dp(6), dp(10), dp(6));
        btnEpsMore.setMaxLines(1);
        btnEpsMore.setBackground(SpiderTheme.roundedStroke(this,
                ambientOn ? ambientChipBg : theme.pillBg, theme.accent, 16));
        btnEpsMore.setTextColor(theme.accent);
        btnEpsMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEpisodesDrawer();
            }
        });
        LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        moreLp.leftMargin = dp(8);
        epsBar.addView(btnEpsMore, moreLp);
        epsSection.addView(epsBar);

        // 线路区：标题 + 横向线路 chips
        srcSection = new LinearLayout(this);
        srcSection.setOrientation(LinearLayout.VERTICAL);
        srcSection.addView(makeSectionTitle("线路"));
        HorizontalScrollView srcScroll = new HorizontalScrollView(this);
        srcScroll.setHorizontalScrollBarEnabled(false);
        srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        srcRow.setPadding(0, dp(2), 0, dp(2));
        srcScroll.addView(srcRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        srcSection.addView(srcScroll);

        // 简介区
        descSection = new LinearLayout(this);
        descSection.setOrientation(LinearLayout.VERTICAL);
        descSection.addView(makeSectionTitle("简介"));
        tvDesc = new TextView(this);
        tvDesc.setTextSize(13);
        tvDesc.setTextColor(theme.textSub);
        tvDesc.setLineSpacing(0, 1.3f);
        descSection.addView(tvDesc);

        // 信息行：地区 / 年份 / 导演 / 演员（有值才显示）
        infoSection = new LinearLayout(this);
        infoSection.setOrientation(LinearLayout.VERTICAL);
        infoSection.setPadding(0, dp(8), 0, 0);

        // player-title-fix1：片名常显在详情区最上面（不随控制条隐藏、不遮画面），
        // 集名次行；颜色走主题，深浅都可读；单行省略防长名撑版。
        tvFilmTitle = new TextView(this);
        tvFilmTitle.setTextSize(17);
        tvFilmTitle.setTextColor(theme.text);
        try {
            tvFilmTitle.setTypeface(Typeface.DEFAULT_BOLD);
        } catch (Throwable ignored) {
        }
        tvFilmTitle.setSingleLine(true);
        tvFilmTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvFilmTitle.setPadding(0, dp(8), 0, 0);
        detailInner.addView(tvFilmTitle);
        tvFilmEp = new TextView(this);
        tvFilmEp.setTextSize(13);
        tvFilmEp.setTextColor(theme.textSub);
        tvFilmEp.setSingleLine(true);
        tvFilmEp.setEllipsize(TextUtils.TruncateAt.END);
        tvFilmEp.setPadding(0, dp(2), 0, 0);
        detailInner.addView(tvFilmEp);

        // 第 11 期 fix8：顺序改成信息 → 线路 → 选集 → 简介。
        detailInner.addView(infoSection);
        detailInner.addView(makeDivider());
        detailInner.addView(srcSection);
        detailInner.addView(makeDivider());
        detailInner.addView(epsSection);
        detailInner.addView(makeDivider());
        detailInner.addView(descSection);

        renderEpsGrid();
        renderSrcRow();
        renderDescInfo();
        updateTitle();
    }

    /** 分区标题：15sp 加粗，主题文字色。 */
    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setTextColor(theme.text);
        try {
            tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } catch (Throwable ignored) {
        }
        tv.setPadding(0, dp(10), 0, dp(6));
        return tv;
    }

    /** 分区间细分隔线（主题边框色；氛围开时用主色描边的淡版）。 */
    private View makeDivider() {
        View v = new View(this);
        v.setBackgroundColor(ambientOn
                ? AmbientColor.withAlpha(ambientChipStroke, 0x66) : theme.border);
        ambientDividers.add(v);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(10);
        v.setLayoutParams(lp);
        return v;
    }

    /** 分集倒序开关：把 eps 原地反转，当前集下标跟着换算（n-1-i），
     * 按钮文字跟着变，横排重渲染。横排和抽屉都按 eps 的顺序渲染，所以
     * 下次打开抽屉就是新顺序；抽屉里也有同一个开关，点它会当场重建抽屉。 */
    private void toggleEpsReverse() {
        if (eps == null || eps.isEmpty()) return;
        java.util.Collections.reverse(eps);
        epsReversed = !epsReversed;
        if (epIndex >= 0 && epIndex < eps.size()) {
            epIndex = eps.size() - 1 - epIndex;
        }
        updateEpsReverseArrow();
        renderEpsGrid();
        SpiderLog.log("native mpvplayer eps reverse=" + epsReversed + " epIndex=" + epIndex);
    }

    /** 倒序符号：正序时 →，倒序时 ←。 */
    private void updateEpsReverseArrow() {
        if (tvEpsReverseArrow != null) {
            tvEpsReverseArrow.setText(epsReversed ? "←" : "→");
        }
    }

    /** 选集横排（第 11 期 fix8）：横向滚动行 + 尾部“全部”按钮；当前集高亮，
     * 点哪集跳哪集；渲染完滚到当前集可见；没有剧集信息就整区隐藏。 */
    private void renderEpsGrid() {
        if (epsScroll == null || epsRow == null || epsSection == null) return;
        updateEpsReverseArrow();
        epsRow.removeAllViews();
        if (eps == null || eps.isEmpty()) {
            epsSection.setVisibility(View.GONE);
            return;
        }
        epsSection.setVisibility(View.VISIBLE);
        if (epsTitle != null) epsTitle.setText("选集 (" + eps.size() + ")");
        for (int i = 0; i < eps.size(); i++) {
            final int idx = i;
            SpiderHelper.Episode ep = eps.get(i);
            Button b = new Button(this);
            b.setText(ep == null || ep.name == null ? "" : ep.name);
            b.setTextSize(13);
            b.setAllCaps(false);
            b.setMinWidth(dp(56));
            b.setPadding(dp(10), dp(6), dp(10), dp(6));
            b.setMaxLines(1);
            b.setEllipsize(TextUtils.TruncateAt.END);
            boolean cur = idx == epIndex;
            b.setBackground(cur ? SpiderTheme.chipOn(this, theme)
                    : ambientChipOff());
            b.setTextColor(cur ? theme.accentText : theme.text);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    playEpisode(idx);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.leftMargin = dp(8);
            epsRow.addView(b, lp);
        }
        // 第 11 期 fix9：旧“全部”按钮已删——它在滚动行尾，集多时滚出屏幕看不见；
        // 现在行尾固定了一个“更多”按钮（buildDetailSections 里建的），点开同一个抽屉。
        // 渲染完滚到当前集可见（只滚刚好让它可见，别滚过头；越界不滚）。
        if (epIndex >= 0 && epIndex < eps.size()) {
            final View target = epsRow.getChildAt(epIndex);
            if (target != null) {
                epsScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        int left = target.getLeft();
                        int w = target.getWidth();
                        int sw = epsScroll.getWidth();
                        int curX = epsScroll.getScrollX();
                        if (left < curX) {
                            epsScroll.smoothScrollTo(left, 0);
                        } else if (left + w > curX + sw) {
                            epsScroll.smoothScrollTo(left + w - sw, 0);
                        }
                    }
                });
            }
        }
    }

    /**
     * 第 11 期 fix9：带搜索的全集抽屉（播放页本地实现）。
     * 样式照 SpiderSheet.showEpisodesSheet 的抽屉（底部弹窗、圆角卡片、把手条、
     * 同款分集 chip），但这里不动 SpiderSheet——那份抽屉详情页/老播放页也在用，
     * 改它会影响别处。顶部多一个搜索框：输集名或集号过滤分集，不匹配的隐藏，
     * 并滚到第一个匹配；不输时显示全部，打开自动滚到当前集。键盘默认不自动弹，
     * 点搜索框再输。
     */
    private void showEpisodesDrawer() {
        if (eps == null || eps.isEmpty()) return;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final Window w = d.getWindow();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
        final ScrollView sv = new ScrollView(this);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackground(SpiderTheme.card(this, theme, 18));
        body.setPadding(dp(16), dp(10), dp(16), dp(24));
        View handle = new View(this);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(40), dp(4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(12);
        handle.setLayoutParams(hlp);
        handle.setBackground(SpiderTheme.rounded(this, theme.border, 2));
        body.addView(handle);
        // 标题行：标题占满，右边放倒序开关（和主页面同一个状态）。
        final LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("选集 (" + eps.size() + ")");
        title.setTextSize(15);
        title.setTextColor(theme.text);
        try {
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } catch (Throwable ignored) {
        }
        title.setPadding(0, dp(4), 0, dp(8));
        // 标题自适应宽，倒序符号紧跟在“选集”后面（不占满整行推到最右边）。
        titleRow.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(titleRow);
        // 搜索框：集名或集号，输完即滤。
        final EditText etSearch = new EditText(this);
        etSearch.setHint("输入集名或集号筛选");
        etSearch.setHintTextColor(theme.textSub);
        etSearch.setTextColor(theme.text);
        etSearch.setTextSize(13);
        etSearch.setSingleLine(true);
        etSearch.setBackground(SpiderTheme.roundedStroke(this, theme.inputBg, theme.border, 10));
        etSearch.setPadding(dp(12), dp(8), dp(12), dp(8));
        body.addView(etSearch);
        final LinearLayout flow = new LinearLayout(this);
        flow.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams flowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flowLp.topMargin = dp(10);
        flow.setLayoutParams(flowLp);
        body.addView(flow);
        final int maxW = getResources().getDisplayMetrics().widthPixels - dp(64);
        final View[] currentChip = new View[1];
        buildEpisodeFlow(flow, maxW, currentChip, null, d);
        // 抽屉里的倒序符号：接在“选集”标题后面，和主页面同一个状态，点它当场把抽屉重建一遍
        // （按当前搜索词过滤），并滚到当前集。正序 →，倒序 ←。
        final TextView tvDrawerReverseArrow = new TextView(this);
        tvDrawerReverseArrow.setText(epsReversed ? "←" : "→");
        tvDrawerReverseArrow.setTextSize(18);
        tvDrawerReverseArrow.setTextColor(theme.accent);
        tvDrawerReverseArrow.setPadding(dp(8), dp(2), dp(8), dp(2));
        tvDrawerReverseArrow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleEpsReverse();
                tvDrawerReverseArrow.setText(epsReversed ? "←" : "→");
                String q = etSearch == null ? "" : etSearch.getText().toString();
                buildEpisodeFlow(flow, maxW, currentChip, q, d);
                if (currentChip[0] != null) {
                    final View target = currentChip[0];
                    sv.post(new Runnable() {
                        @Override
                        public void run() {
                            scrollChipIntoView(sv, target);
                        }
                    });
                }
            }
        });
        titleRow.addView(tvDrawerReverseArrow);
        sv.addView(body);
        // 抽屉高最多 70% 屏高（照 SpiderSheet.finishSheet 的规矩）。
        int sw = getResources().getDisplayMetrics().widthPixels;
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.7f);
        sv.measure(View.MeasureSpec.makeMeasureSpec(sw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
        int h = Math.min(sv.getMeasuredHeight(), maxH);
        d.setContentView(sv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        d.show();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = sw;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        }
        // 打开自动滚到当前集（和原来抽屉一样）。
        if (currentChip[0] != null) {
            final View target = currentChip[0];
            sv.post(new Runnable() {
                @Override
                public void run() {
                    scrollChipIntoView(sv, target);
                }
            });
        }
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString().trim();
                buildEpisodeFlow(flow, maxW, currentChip, q, d);
                if (q.length() == 0) {
                    // 清空恢复全部，滚回当前集。
                    if (currentChip[0] != null) {
                        final View target = currentChip[0];
                        sv.post(new Runnable() {
                            @Override
                            public void run() {
                                scrollChipIntoView(sv, target);
                            }
                        });
                    }
                } else {
                    // 有匹配就滚到第一个匹配；没匹配什么都不做。
                    final View first = firstVisibleChip(flow);
                    if (first != null) {
                        sv.post(new Runnable() {
                            @Override
                            public void run() {
                                scrollChipIntoView(sv, first);
                            }
                        });
                    }
                }
            }
        });
        SpiderLog.log("native mpvplayer episodes drawer show count=" + eps.size());
    }

    /**
     * 按 query 建一遍分集流式行：query 为空显示全部；否则只留集名含 query
     * （不分大小写）或集号正好等于 query 的集。currentChip[0] 记下当前集的
     * chip（打开/清空搜索时定位用）。每敲一个字重建一遍（只建 TextView，
     * 没有 IO；搜索框在 flow 外面，重建不丢输入焦点）。
     */
    private void buildEpisodeFlow(LinearLayout flow, int maxW, View[] currentChip,
            String query, final Dialog d) {
        flow.removeAllViews();
        if (currentChip != null) currentChip[0] = null;
        if (eps == null) return;
        String q = query == null ? "" : query.trim().toLowerCase();
        int qNum = -1;
        if (q.length() > 0) {
            try {
                qNum = Integer.parseInt(q);
            } catch (Throwable ignored) {
            }
        }
        LinearLayout row = newFlowRow();
        int rowW = 0;
        for (int i = 0; i < eps.size(); i++) {
            SpiderHelper.Episode ep = eps.get(i);
            String name = ep == null || ep.name == null ? "" : ep.name;
            if (q.length() > 0) {
                boolean hit = name.toLowerCase().contains(q);
                if (!hit && qNum > 0 && i + 1 == qNum) hit = true;
                if (!hit) continue;
            }
            final int idx = i;
            final TextView chip = new TextView(this);
            chip.setText(name);
            chip.setTextSize(13);
            chip.setSingleLine(true);
            chip.setPadding(dp(13), dp(7), dp(13), dp(7));
            boolean on = idx == epIndex;
            if (on && currentChip != null) currentChip[0] = chip;
            chip.setBackground(on ? SpiderTheme.chipOn(this, theme) : ambientChipOff());
            chip.setTextColor(on ? theme.accentText : theme.textSub);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                    playEpisode(idx);
                }
            });
            chip.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int w = chip.getMeasuredWidth();
            if (w > maxW) w = maxW;
            if (rowW > 0 && rowW + dp(8) + w > maxW) {
                flow.addView(row);
                row = newFlowRow();
                rowW = 0;
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (rowW > 0) lp.leftMargin = dp(8);
            lp.bottomMargin = dp(8);
            row.addView(chip, lp);
            rowW += (rowW > 0 ? dp(8) : 0) + w;
        }
        if (row.getChildCount() > 0) flow.addView(row);
    }

    /** 流式行里的第一颗 chip（搜索后就是第一个匹配）。 */
    private View firstVisibleChip(LinearLayout flow) {
        if (flow == null) return null;
        for (int i = 0; i < flow.getChildCount(); i++) {
            View row = flow.getChildAt(i);
            if (!(row instanceof ViewGroup)) continue;
            ViewGroup g = (ViewGroup) row;
            for (int j = 0; j < g.getChildCount(); j++) {
                View c = g.getChildAt(j);
                if (c.getVisibility() == View.VISIBLE) return c;
            }
        }
        return null;
    }

    /** 分集流式行（一行放不下自动换行）。 */
    private LinearLayout newFlowRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** 把目标 chip 滚到 ScrollView 可见区域里（照 SpiderSheet.scrollIntoView 的写法）。 */
    private static void scrollChipIntoView(ScrollView sv, View target) {
        if (sv == null || target == null) return;
        int y = 0;
        View v = target;
        while (v != null && v != sv) {
            y += v.getTop();
            Object parent = v.getParent();
            v = parent instanceof View ? (View) parent : null;
        }
        if (v == null) return;
        int svH = sv.getHeight();
        int curY = sv.getScrollY();
        if (y < curY) {
            sv.scrollTo(0, y);
        } else if (y + target.getHeight() > curY + svH) {
            sv.scrollTo(0, y + target.getHeight() - svH);
        }
    }

    /** 线路行：常显（一条也显示当前线路名，让用户知道线路在哪）；
     *  当前线路高亮，点一下切线路。没有 sources 时用 flag 兜一个 chip。 */
    private void renderSrcRow() {
        if (srcSection == null || srcRow == null) return;
        srcRow.removeAllViews();
        if ((sources == null || sources.isEmpty())
                && (flag == null || flag.trim().length() == 0)) {
            srcSection.setVisibility(View.GONE);
            SpiderLog.log("player-lines-fix2 render sources=0 flag="
                    + flag + " show=false");
            return;
        }
        srcSection.setVisibility(View.VISIBLE);
        if (sources == null || sources.isEmpty()) {
            TextView only = new TextView(this);
            only.setText(flag.trim());
            only.setTextSize(13);
            only.setPadding(dp(13), dp(6), dp(13), dp(6));
            only.setSingleLine(true);
            only.setBackground(SpiderTheme.chipOn(this, theme));
            only.setTextColor(theme.accentText);
            srcRow.addView(only);
            return;
        }
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < sources.size(); i++) {
            final int idx = i;
            SpiderHelper.Source s = sources.get(i);
            final TextView chip = new TextView(this);
            // player-lines-fix2：线路名空时当前条用 flag 兜底、其余用
            // “线路N”，单线路也显示名，不再出现有线路却看不到名字。
            String lineName = (s == null || s.from == null) ? "" : s.from.trim();
            if (lineName.length() == 0) {
                lineName = (idx == srcIdx && flag != null
                        && flag.trim().length() > 0)
                        ? flag.trim() : ("线路" + (idx + 1));
            }
            if (names.length() > 0) names.append(",");
            names.append(lineName);
            chip.setText(lineName);
            chip.setTextSize(13);
            chip.setPadding(dp(13), dp(6), dp(13), dp(6));
            chip.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            boolean cur = idx == srcIdx;
            chip.setBackground(cur ? SpiderTheme.chipOn(this, theme)
                    : ambientChipOff());
            chip.setTextColor(cur ? theme.accentText : theme.textSub);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    switchLine(idx);
                }
            });
            srcRow.addView(chip);
        }
        SpiderLog.log("player-lines-fix2 render sources=" + sources.size()
                + " srcIdx=" + srcIdx + " flag=" + flag
                + " names=[" + names + "] show=true");
    }

    /** 切线路：换该源的剧集列表，尽量停在同一集（先按集名匹配、
     *  再按下标钳制）直接解析播放，不回第 1 集。 */
    private void switchLine(int idx) {
        if (sources == null || idx < 0 || idx >= sources.size()) return;
        if (idx == srcIdx) return;
        SpiderHelper.Source src = sources.get(idx);
        if (src == null || src.eps == null || src.eps.isEmpty()) {
            Toast.makeText(this, "这条线路没有剧集", Toast.LENGTH_SHORT).show();
            return;
        }
        // 解析失败回退用：先存原线路状态（旧流解析期间没停）。
        prevSrcIdx = srcIdx;
        prevFlag = flag;
        prevEps = eps;
        prevEpIndex = epIndex;
        prevEpName = epName;
        lineSwitchPending = true;
        String fromFlag = flag;
        String wantEpName = epName;
        int wantEpIndex = epIndex;
        srcIdx = idx;
        flag = src.from == null ? "" : src.from;
        // fix53：换源了，旧一集的音质线路作废；新解析成功后 notePlayLines 会重新记。
        qualityLines = new ArrayList<SpiderHelper.PlayLine>();
        qualityIdx = 0;
        // fix55：换源了，旧一集的歌词也作废（临时 SRT 路径和 subsUrl 一起清掉，
        // 避免 FILE_LOADED 在新解析完成前把旧歌词重新加上）。
        if (currentLrcSrtPath != null && currentLrcSrtPath.length() > 0) {
            try { new File(currentLrcSrtPath).delete(); } catch (Throwable ignored) {}
        }
        currentLrcSrtPath = "";
        currentLrcSrtLen = 0;
        currentSubsUrl = "";
        currentLrc = "";
        eps = new ArrayList<SpiderHelper.Episode>(src.eps);
        // 倒序状态跟着走：新线路的集也按倒序排，按钮文字和当前集下标才对得上。
        if (epsReversed) java.util.Collections.reverse(eps);
        // 保集：先按集名精确匹配，再按原下标钳制到新线路范围内。
        int target = -1;
        if (wantEpName != null && wantEpName.length() > 0) {
            for (int i = 0; i < eps.size(); i++) {
                SpiderHelper.Episode e = eps.get(i);
                if (e != null && wantEpName.equals(e.name)) { target = i; break; }
            }
        }
        boolean keptByName = target >= 0;
        if (target < 0) target = Math.max(0, Math.min(wantEpIndex, eps.size() - 1));
        epIndex = target;
        epName = eps.get(target).name == null ? "" : eps.get(target).name;
        if (!keptByName && wantEpName != null && wantEpName.length() > 0
                && !wantEpName.equals(epName)) {
            Toast.makeText(this, "这条线路没有" + wantEpName + "，播" + epName,
                    Toast.LENGTH_SHORT).show();
        }
        SpiderPlayerPrefs.rememberLine(this, siteKey,
                vodId.length() > 0 ? vodId : title, flag);
        updateTitle();
        renderSrcRow();
        renderEpsGrid();
        SpiderLog.log("player-lines-fix1 switch " + fromFlag + "->" + flag
                + " eps=" + eps.size() + " keepEp=" + epName
                + " idx=" + target + " byName=" + keptByName);
        resolveEpisode(eps.get(target).url, target);
    }

    /** 切线路解析失败：回退原线路 UI 状态，旧流没停继续播，不黑屏。 */
    private boolean revertLineSwitchIfPending(String reason) {
        if (!lineSwitchPending) return false;
        lineSwitchPending = false;
        hideSpinner();
        setButtonsEnabled(true);
        srcIdx = prevSrcIdx;
        flag = prevFlag;
        eps = prevEps;
        epIndex = prevEpIndex;
        epName = prevEpName;
        SpiderPlayerPrefs.rememberLine(this, siteKey,
                vodId.length() > 0 ? vodId : title, flag);
        updateTitle();
        renderSrcRow();
        renderEpsGrid();
        SpiderLog.log("player-lines-fix1 revert to=" + flag + " reason=" + reason);
        Toast.makeText(this, "这条线路没拿到播放地址，已切回" + flag,
                Toast.LENGTH_SHORT).show();
        return true;
    }

    /** 简介 + 信息行：没数据就整区隐藏。 */

    /** a=lz 打开插件前暂停，关闭回播放页 onResume 自动续播。 */
    private void pauseForPlugin() {
        openingPlugin = true;
        if (fileLoaded && !paused) {
            if (isExoActive()) {
                try { exoPlayer.setPlayWhenReady(false); } catch (Throwable ignored) {}
            } else if (mpv != null) {
                try { mpv.setPropertyBoolean("pause", true); } catch (Throwable ignored) {}
            }
            pausedByLifecycle = true;
            SpiderLog.log("lz-link pause for plugin");
        }
    }

    private void renderDescInfo() {
        if (descSection != null) {
            if (vodContent != null && vodContent.length() > 0) {
                descSection.setVisibility(View.VISIBLE);
                // 第 11 期 fix11：和详情页一样，简介先去 HTML 标签再显示。
                if (tvDesc != null) {
                    // a=lz/a=cr 简介超链接：只显示文字，点开在壳内完成。
                    SpannableStringBuilder ss = new SpannableStringBuilder();
                    for (final SpiderHelper.LinkSeg seg
                            : SpiderHelper.parseLinkSegs(
                                    SpiderHelper.stripHtml(vodContent))) {
                        int start = ss.length();
                        ss.append(seg.text);
                        if ((seg.typeId != null && seg.typeId.length() > 0)
                                || (seg.action != null && seg.action.length() > 0)) {
                            ss.setSpan(new ClickableSpan() {
                                @Override
                                public void onClick(View widget) {
                                    if ("plugin".equals(seg.action)) pauseForPlugin();
                                    SpiderHelper.handleLink(
                                            SpiderMpvPlayerActivity.this, seg,
                                            siteKey, siteName);
                                }
                                @Override
                                public void updateDrawState(TextPaint ds) {
                                    ds.setColor(theme.accent);
                                    ds.setUnderlineText(true);
                                }
                            }, start, ss.length(),
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        }
                    }
                    tvDesc.setText(ss);
                    tvDesc.setMovementMethod(LinkMovementMethod.getInstance());
                    tvDesc.setHighlightColor(0x00000000);
                }
            } else {
                descSection.setVisibility(View.GONE);
            }
        }
        if (infoSection != null) {
            infoSection.removeAllViews();
            addInfoRow(infoSection, "地区", vodArea);
            addInfoRow(infoSection, "年份", vodYear);
            addInfoRow(infoSection, "导演", vodDirector);
            addInfoRow(infoSection, "演员", vodActor);
            infoSection.setVisibility(infoSection.getChildCount() > 0
                    ? View.VISIBLE : View.GONE);
        }
    }

    private void addInfoRow(LinearLayout parent, String label, String val) {
        if (val == null || val.length() == 0) return;
        TextView tv = new TextView(this);
        // vod-link-fix1：a=cr 跳转链接只显示名字、名字可点（导演/演员）。
        SpannableStringBuilder ss = new SpannableStringBuilder();
        ss.append(label).append("：");
        int links = 0;
        for (final SpiderHelper.LinkSeg seg : SpiderHelper.parseLinkSegs(val)) {
            int start = ss.length();
            ss.append(seg.text);
            if ((seg.typeId != null && seg.typeId.length() > 0)
                    || (seg.action != null && seg.action.length() > 0)) {
                links++;
                ss.setSpan(new ClickableSpan() {
                    @Override
                    public void onClick(View widget) {
                        if ("plugin".equals(seg.action)) pauseForPlugin();
                        SpiderHelper.handleLink(SpiderMpvPlayerActivity.this, seg,
                                siteKey, siteName);
                    }

                    @Override
                    public void updateDrawState(TextPaint ds) {
                        ds.setColor(theme.accent);
                        ds.setUnderlineText(true);
                    }
                }, start, ss.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (links > 0) SpiderLog.log("vod-link-fix1 player links=" + links);
        tv.setText(ss);
        tv.setMovementMethod(LinkMovementMethod.getInstance());
        tv.setHighlightColor(0x00000000);
        tv.setTextSize(13);
        tv.setTextColor(theme.textSub);
        tv.setPadding(0, dp(2), 0, dp(2));
        parent.addView(tv);
    }

    /** 默认视频窗口高：屏宽 16:9。 */
    private int defaultVideoHeight() {
        int w = getResources().getDisplayMetrics().widthPixels;
        return w * 9 / 16;
    }

    /** 按视频实际比例改视频窗口高（夹在 200dp 到屏高 60% 之间）；全屏/小窗时铺满。 */
    private void applyVideoAspect() {
        if (videoBox == null) return;
        ViewGroup.LayoutParams lp = videoBox.getLayoutParams();
        if (lp == null) return;
        if (fullscreenMode != 0 || isPipNow()) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            videoBox.setLayoutParams(lp);
        } else if (sttMode && isAudioOnly()) {
            // 纯音频识别：没画面，窗口拉高到屏高 72%，原文看得清。
            // 视频实时字幕不拉高，播放器保持原位，板面在下面。
            lp.height = (int) (getResources().getDisplayMetrics().heightPixels * 0.72);
            videoBox.setLayoutParams(lp);
        } else {
            int w = getResources().getDisplayMetrics().widthPixels;
            int h = defaultVideoHeight();
            if (videoW > 0 && videoH > 0) {
                h = (int) (w * (videoH / (double) videoW));
                int minH = dp(200);
                int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.6);
                if (h < minH) h = minH;
                if (h > maxH) h = maxH;
            }
            lp.height = h;
            videoBox.setLayoutParams(lp);
        }
        // 第 11 期 fix9：窗口尺寸刚改完、还没量好，post 到布局完成后再按视频
        // 比例定 surface 尺寸（全屏/小窗/转屏/换集都走这里，全覆盖）。
        if (videoBox != null) {
            videoBox.post(new Runnable() {
                @Override
                public void run() {
                    layoutSurfaceToVideoAspect();
                }
            });
        }
    }

    /**
     * 第 11 期 fix9：全屏/小窗视频被压扁的根因。
     * 之前 videoBox 全屏/小窗时宽高都是 MATCH_PARENT，SurfaceView 跟着铺满
     * 整个窗口；MPV 的画面就按窗口比例拉伸——16:9 的视频在 2400x1080（2.22:1）
     * 的横屏全屏里被横向拉扁，竖视频在小窗里也一样（小窗窗口比例由系统定，
     * 不等于视频比例时同样拉伸）。normal 模式也有同款问题：窗口高被夹在
     * 200dp~屏高 60% 之间，夹住的那一刻窗口比例就不等于视频比例了。
     * 修法：videoBox 继续铺满窗口当黑底，SurfaceView 本身按视频真实宽高比
     * 取窗口里能放下的最大矩形、居中；宁可留黑边，绝不拉伸。MPV 再怎么往
     * surface 里画，surface 本身就是视频比例，画面不可能变形。
     * 还没拿到视频尺寸（videoW/H 为 0）时保持铺满，等 FILE_LOADED 再调一次。
     */
    private void layoutSurfaceToVideoAspect() {
        if (videoBox == null || surfaceView == null) return;
        FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp == null) return;
        // 第 11 期 fix11（已证伪：2026-11-30 用户用 #58 包测过，小窗仍是一半）：
        // 它以为根因是 surface 被定成旧尺寸固定像素、改回 MATCH_PARENT 就好；
        // 但 View 尺寸对了、VO 的渲染窗口还是旧的大尺寸，帧照样只画一半。
        // 真修在 onPictureInPictureModeChanged 的延迟重 attach（见下）。
        // fix12：小窗只剩一半，fix11 没修对——它只改了 View 的布局尺寸
        // （MATCH_PARENT），但 MPV 的 VO 拿着的还是进小窗前那个大 surface
        // 的尺寸在画：View 变小了、VO 的渲染窗口没变，帧只画在 surface 下半截。
        // 只改 View 尺寸修不了 VO，必须让 MPV 按小窗尺寸重新协商——见
        // onPictureInPictureModeChanged 里的 500ms 延迟重 attach。这里只管
        // View 摆法：小窗 surface 回 MATCH_PARENT 跟着 videoBox 走
        // （enterPip 已按视频比例定好小窗窗口比例）；keepaspect 按档位来，
        // 全框档位下小窗也拉满（applyAspectMode 里设）。
        if (isPipNow()) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.gravity = Gravity.CENTER;
            surfaceView.setLayoutParams(lp);
            if (exoPlayerView != null) {
                exoPlayerView.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
            }
            return;
        }
        // fix12：全框档位 surface 直接铺满 videoBox（MPV 的 keepaspect=no
        // 负责拉伸，视频拉满窗口）。
        if (aspectMode == ASPECT_FILL) {
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.gravity != Gravity.CENTER) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }
            return;
        }
        // 目标比例：强制档位用强制比，自动档用视频原始比；还没拿到视频尺寸时铺满。
        double targetRatio = -1;
        if (aspectMode == ASPECT_4_3) {
            targetRatio = 4.0 / 3.0;
        } else if (aspectMode == ASPECT_16_9) {
            targetRatio = 16.0 / 9.0;
        } else if (videoW > 0 && videoH > 0) {
            targetRatio = videoW / (double) videoH;
        }
        if (targetRatio <= 0) {
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }
            return;
        }
        int bw = videoBox.getWidth();
        int bh = videoBox.getHeight();
        if (bw <= 0 || bh <= 0) return;
        int sw = bw;
        int sh = (int) (bw / targetRatio);
        if (sh > bh) {
            sh = bh;
            sw = (int) (bh * targetRatio);
        }
        if (lp.width != sw || lp.height != sh) {
            lp.width = sw;
            lp.height = sh;
            lp.gravity = Gravity.CENTER;
            surfaceView.setLayoutParams(lp);
        }
    }

    /**
     * fix56：当前这集有没有歌词字幕（内联 lrc 转的本地 SRT，或外挂 subs）。
     * 纯音频时用它决定：记 force-window 日志、封面缩到上半区（fix57）、
     * 不弹“没有视频画面”的提示。
     */
    private boolean hasLyrics() {
        return (currentLrcSrtPath != null && currentLrcSrtPath.length() > 0)
                || (currentSubsUrl != null && currentSubsUrl.length() > 0);
    }

    /**
     * 第 11 期 fix9：纯音频时在画面中央显示封面图（详情页传的 poster）。
     * 用现成的 PosterLoader（异步下载 + 内存缓存，和列表/详情页同一套）：
     * 没图（poster 为空）直接返回，保持黑屏；下载失败它自己把图藏起来
     * （INVISIBLE），不闪退、不弹错；音频继续正常播。
     */
    private void showCover() {
        // music-bg-fix1: 音乐只用动态渐变背景，不再显示封面图。
        hideCover();
        if (true) return;
        if (ivCover == null) return;
        if (posterUrl == null || posterUrl.length() == 0) return;
        // fix57：上集可能是 showCoverTop() 留下的半区尺寸，切集时先恢复全屏尺寸。
        ivCover.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        PosterLoader.loadInto(ivCover, posterUrl);
    }

    /**
     * fix57：纯音频且有歌词时，封面+歌词同屏——封面不再整个藏起来，
     * 而是缩小到 videoBox 上半区（高约 55%，顶部对齐、宽度铺满），
     * 底部约 45% 露出来显示黑底+歌词（MPV 字幕默认底部居中，正好
     * 落在露出的区域）。封面图来源不变（还是 posterUrl + PosterLoader，
     * 只改尺寸和位置）；没图时 loadInto 自己把图藏起来。
     */
    private void showCoverTop() {
        // music-bg-fix1: 同 showCover，歌词上方也不放封面图。
        hideCover();
        if (true) return;
        if (ivCover == null) return;
        if (posterUrl == null || posterUrl.length() == 0) return;
        int boxH = videoBoxHeight();
        int coverH = (int) (boxH * 0.55);
        if (coverH <= 0) coverH = defaultVideoHeight() / 2;
        ivCover.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, coverH,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        PosterLoader.loadInto(ivCover, posterUrl);
    }

    /**
     * fix57：videoBox 当前高度（像素）。优先读 layoutParams 的 height
     * （applyVideoAspect() 刚改过的值立即生效，getHeight() 要等下一次
     * layout 才更新）；全屏/小窗时 height 是 MATCH_PARENT（-1），再读
     * 已布局的高度；最后退回默认 16:9。
     */
    private int videoBoxHeight() {
        if (videoBox == null) return defaultVideoHeight();
        ViewGroup.LayoutParams lp = videoBox.getLayoutParams();
        if (lp != null && lp.height > 0) return lp.height;
        int h = videoBox.getHeight();
        if (h > 0) return h;
        return defaultVideoHeight();
    }

    /** 有视频画面时把封面藏起来（切集时 FILE_LOADED 会重算）。 */
    private void hideCover() {
        if (ivCover != null) ivCover.setVisibility(View.GONE);
    }

    /**
     * 歌词浮层：纯音频（isAudioOnly）时显示——开了语音转文字就显示识别结果
     * （优先于歌词/古诗词）；有 lrc 就解析歌词行，没歌词就不放原图封面，
     * 改成古诗词滚动；有视频画面时隐藏。
     * 起播（mpv FILE_LOADED / Media3 READY）时调一次；切集解析时先藏旧歌词。
     */
    private void refreshLyricsOverlay() {
        if (lyricsOverlay == null) return;
        // stt-video-fix1: 视频开实时字幕也显示识别板面（播放器下方）
        if (!isAudioOnly() && !sttEnabled) {
            hideLyricsOverlay();
            return;
        }
        // 语音转文字优先：开了就显示识别结果，不走歌词/古诗词。
        if (sttEnabled) {
            sttMode = true;
            lrcIsPoetry = false;
            lrcCurIdx = -1;
            sttPartialIdx = -1;
            sttLastPartial = "";
            clearLrcList();
            sttSrtEntries.clear();
            sttTranscript.clear();
            sttTranscriptSaved = 0;
            sttFileHeaderWritten = false;
            sttAiBatch.clear();
            sttSentenceStartMs = 0;
            // stt-panel-fix1: 视频时板面只占播放器下方，不盖播放器
            if (!isAudioOnly() && lyricsOverlay.getParent() != root) {
                if (lyricsOverlay.getParent() instanceof ViewGroup) {
                    ((ViewGroup) lyricsOverlay.getParent()).removeView(lyricsOverlay);
                }
                root.addView(lyricsOverlay, 1, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
                if (detailScroll != null) detailScroll.setVisibility(View.GONE);
                if (lyricsBg != null) lyricsBg.setVisibility(View.GONE);
            }
            lyricsOverlay.setVisibility(View.VISIBLE);
            if (!isAudioOnly() && detailScroll != null) {
                detailScroll.setVisibility(View.GONE);
            }
            if (lyricsBg != null && isAudioOnly()) {
                // STT 模式下意境要 10 秒轮换，不锁定；匹配结果留着，
                // 关掉 STT 回到歌词时不用重调 AI，直接重新锁上。
                lyricsBg.clearLockedTheme();
                lyricsBg.setVisibility(View.VISIBLE);
            }
            hideCover();
            fetchRandomBg();
            startThemeRotate();
            maybeSetBgCover();
            setSmallSubtitlesVisible(false);
            sttStartIfNeeded();
            if (sttTransView != null) {
                sttTransView.setText("");
                sttTransView.setVisibility(View.VISIBLE);
            }
            applyVideoAspect();
            SpiderLog.log("native mpvplayer lyrics overlay stt");
            return;
        }
        sttMode = false;
        if (sttTransView != null) sttTransView.setVisibility(View.GONE);
        applyVideoAspect();
        lrcIsPoetry = false;
        boolean hasLrc = currentLrc != null && currentLrc.length() > 0;
        if (hasLrc) {
            parseLrcLines(stripLrcTags(currentLrc));
        }
        if (!hasLrc || lrcTimes == null || lrcTimes.size() == 0) {
            // 没歌词：不放原图封面，改成古诗词滚动。
            buildPoetryLyrics();
            SpiderLog.log("native mpvplayer lyrics overlay poetry lines=" + lrcTexts.size());
        }
        // 下一次 updateProgress 强制重算当前行（切集后 lrcCurIdx 还是上一集的）。
        lrcCurIdx = -2;
        buildLrcList();
        lyricsOverlay.setVisibility(View.VISIBLE);
        if (lyricsBg != null) lyricsBg.setVisibility(View.VISIBLE);
        // 歌词浮层出来了，中间那个小方块封面就藏掉，整屏交给动态背景+歌词。
        hideCover();
        // 每首歌一张不同的动态背景图（失败就留着封面/渐变兜底），之后每 10 秒换一个意境。
        fetchRandomBg();
        startThemeRotate();
        maybeSetBgCover();
        setSmallSubtitlesVisible(false);
        // 有真歌词：调一次 AI 按歌词情感挑意境并锁定；没歌词（古诗词）不调，
        // 锁定也清掉，保持 10 秒轮换。
        if (hasLrc && lrcTimes != null && lrcTimes.size() > 0) {
            requestMoodMatch();
        } else if (lyricsBg != null) {
            lyricsBg.clearLockedTheme();
        }
        SpiderLog.log("native mpvplayer lyrics overlay on lines=" + lrcTimes.size());
    }

    // ================= 语音转文字（听书） =================

    /** 语音转文字开关（⚙ 设置里切）。开：准备模型、刷新浮层进 STT 模式；关：停识别、回歌词/古诗词。 */
    private void setSttEnabled(boolean on) {
        sttEnabled = on;
        if (on) {
            ensureStt();
            if (stt != null) stt.prepareAsync();
            SpiderLog.log("native mpvplayer stt enabled");
        } else {
            sttStop();
            if (detailScroll != null && fullscreenMode == 0) {
                detailScroll.setVisibility(View.VISIBLE);
            }
            SpiderLog.log("native mpvplayer stt disabled");
        }
        refreshLyricsOverlay();
    }

    private void ensureStt() {
        if (stt != null) return;
        stt = new SpiderSenseVoice(this, new SpiderSenseVoice.Listener() {
            @Override public void onSttReady() {
                if (sttEnabled && sttMode) sttStartIfNeeded();
            }

            @Override public void onSttPartial(String text) {
                // 不加限定会调到匿名类自己的方法（无限递归，栈溢出后被
                // postPartial 的 catch 吃掉），外面显示方法一次都跑不到。
                SpiderMpvPlayerActivity.this.onSttPartial(text);
            }

            @Override public void onSttFinal(String text) {
                SpiderMpvPlayerActivity.this.onSttFinal(text);
            }

            @Override public void onSttStatus(String msg) {
                sttShowStatusLine(msg);
                SpiderLog.log("native mpvplayer stt status " + msg);
            }
        });
    }

    /** 模型就绪就开始识别（只在 STT 模式里调）。 */
    private void sttStartIfNeeded() {
        if (!sttEnabled || stt == null) return;
        if (!stt.isPrepared()) {
            sttShowStatusLine("正在准备语音模型…");
            return;
        }
        if (sttRunning) return;
        // 格式从 Tap 现取（onConfigure 在开 STT 前就调过了，flush 又不报格式，
        // 不现取就永远不知道采样率，识别线程会把音频全跳过）。
        if (!stt.isFormatKnown() && sttTap != null) {
            try {
                AudioProcessor.AudioFormat fmt = sttTap.getCurrentFormat();
                if (fmt != null && fmt.sampleRate > 0 && fmt.channelCount > 0) {
                    stt.onAudioFormat(fmt.sampleRate, fmt.channelCount, fmt.encoding);
                }
            } catch (Throwable ignored) {
            }
        }
        stt.start();
        sttRunning = true;
        if (sttTap != null) sttTap.setActive(true);
        // 模型好了，状态行（“正在准备语音模型…”）不要了，识别出的句子从头开始。
        clearLrcList();
        lrcCurIdx = -1;
        sttPartialIdx = -1;
        sttLastPartial = "";
    }

    private void sttStop() {
        sttAiFlush();
        saveSttTxt(false);
        if (sttTap != null) sttTap.setActive(false);
        if (stt != null) stt.stop();
        sttRunning = false;
    }

    /** 清空歌词列表（切集 / 切 STT 模式时，旧行不要了）。 */
    private void clearLrcList() {
        if (lrcList != null) lrcList.removeAllViews();
        if (lrcLineViews != null) lrcLineViews.clear();
        if (lrcTexts != null) lrcTexts.clear();
        if (lrcTimes != null) lrcTimes.clear();
        if (lrcScroll != null) lrcScroll.scrollTo(0, 0);
    }

    /** STT：模型还没好（下载/加载中），在列表里显示一行状态，好了自动开始。 */
    private void sttShowStatusLine(final String msg) {
        if (lyricsOverlay == null || lyricsOverlay.getVisibility() != View.VISIBLE) return;
        if (!sttMode) return;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (lrcLineViews == null || lrcLineViews.size() == 0) {
                    sttAppendLine(msg);
                    sttHighlightLine(0);
                } else {
                    TextView tv = lrcLineViews.get(0);
                    tv.setText(msg);
                }
            }
        });
    }

    /** STT：半句（还在变）。有半句行就改它，没有就新加一行。 */
    private void onSttPartial(final String text) {
        if (lyricsOverlay == null || lyricsOverlay.getVisibility() != View.VISIBLE) return;
        if (!sttMode || text == null) return;
        final String clean = sttLowerEnglish(stripSttSpaces(text));
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (clean.length() == 0 || clean.equals(sttLastPartial)) return;
                sttLastPartial = clean;
                SpiderLog.log("native mpvplayer stt partial " + clean);
                if (sttPartialIdx >= 0 && sttPartialIdx < lrcLineViews.size()) {
                    lrcLineViews.get(sttPartialIdx).setText(clean);
                } else {
                    TextView tv = sttAppendLine(clean);
                    sttPartialIdx = lrcLineViews.size() - 1;
                    sttSentenceStartMs = sttCurrentPosMs();
                    tv.setText(clean);
                }
                sttHighlightLine(sttPartialIdx);
                sttScrollToLine(sttPartialIdx);
            }
        });
    }

    /** AI 纠错设置：从 spider_ui 读（key 只存手机本地，不写进代码）。 */
    private void loadSttAiPrefs() {
        try {
            SharedPreferences p = getSharedPreferences(SpiderTheme.PREFS, Context.MODE_PRIVATE);
            sttAiEnabled = p.getBoolean("stt_ai_enabled", false);
            sttAiBaseUrl = p.getString("stt_ai_base_url", "https://apihub.agnes-ai.com/v1");
            if (sttAiBaseUrl == null || sttAiBaseUrl.length() == 0) sttAiBaseUrl = "https://apihub.agnes-ai.com/v1";
            sttAiKey = p.getString("stt_ai_key", "");
            if (sttAiKey == null) sttAiKey = "";
            sttAiModel = p.getString("stt_ai_model", "agnes-3.0-flash");
            if (sttAiModel == null || sttAiModel.length() == 0) sttAiModel = "agnes-3.0-flash";
            moodRotateAll = p.getBoolean("mood_rotate_all", false);
        } catch (Throwable ignored) {}
    }

    private void saveSttAiPrefs() {
        try {
            SharedPreferences p = getSharedPreferences(SpiderTheme.PREFS, Context.MODE_PRIVATE);
            SharedPreferences.Editor e = p.edit();
            e.putBoolean("stt_ai_enabled", sttAiEnabled);
            e.putString("stt_ai_base_url", sttAiBaseUrl);
            e.putString("stt_ai_key", sttAiKey);
            e.putString("stt_ai_model", sttAiModel);
            e.putBoolean("mood_rotate_all", moodRotateAll);
            e.apply();
        } catch (Throwable ignored) {}
    }

    /** AI 纠错开关（⚙ 设置里切），存进 spider_ui，下次打开还在。 */
    private void setSttAiEnabled(boolean on) {
        sttAiEnabled = on;
        saveSttAiPrefs();
        if (on && (sttAiKey == null || sttAiKey.length() == 0)) {
            Toast.makeText(this, "AI纠错已开，先在“AI Key”里填 key", Toast.LENGTH_LONG).show();
        }
        SpiderLog.log("native mpvplayer stt ai enabled=" + on);
    }

    /** 轮换所有意境开关（⚙ 设置里切），存进 spider_ui，下次打开还在。
     * 开：清掉 AI 锁定，10 秒一个轮着看全部 10 种意境（AI 在跑的结果回来也不锁）；
     * 关：回到 AI 按歌词锁定（这首歌已经匹配过的直接重新锁上，没匹配过的重调一次）。 */
    private void setMoodRotateAll(boolean on) {
        moodRotateAll = on;
        saveSttAiPrefs();
        if (on) {
            if (lyricsBg != null) lyricsBg.clearLockedTheme();
            SpiderLog.log("native mpvplayer mood rotate all on");
        } else {
            if (moodMatchedTheme < 0) moodMatchKey = "";
            requestMoodMatch();
            SpiderLog.log("native mpvplayer mood rotate all off");
        }
    }

    /** 设置列表里 AI 地址显示短一点（只留 host，完整值点进去改）。 */
    private String shortAiBaseUrl() {
        String u = sttAiBaseUrl == null ? "" : sttAiBaseUrl;
        u = u.replace("https://", "").replace("http://", "");
        if (u.length() > 24) u = u.substring(0, 24) + "...";
        return u;
    }

    /** AI 设置输入框：0=地址，1=Key，2=模型。Key 不回显在设置列表里，只显示“已设置”。 */
    private void showSttAiInput(final int kind) {
        String title;
        String cur;
        if (kind == 0) { title = "AI地址"; cur = sttAiBaseUrl; }
        else if (kind == 1) { title = "AI Key"; cur = sttAiKey; }
        else { title = "AI模型"; cur = sttAiModel; }
        final EditText et = new EditText(this);
        et.setText(cur == null ? "" : cur);
        et.setSingleLine(true);
        et.setTextSize(14);
        int pad = dp(16);
        et.setPadding(pad, pad, pad, pad);
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(title);
        b.setView(et);
        b.setPositiveButton("保存", new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) {
                String v = et.getText() == null ? "" : et.getText().toString().trim();
                if (kind == 0) {
                    if (v.length() == 0) v = "https://apihub.agnes-ai.com/v1";
                    sttAiBaseUrl = v;
                } else if (kind == 1) {
                    sttAiKey = v;
                } else {
                    if (v.length() == 0) v = "agnes-3.0-flash";
                    sttAiModel = v;
                }
                saveSttAiPrefs();
                SpiderLog.log("native mpvplayer stt ai set kind=" + kind);
            }
        });
        b.setNegativeButton("取消", null);
        try { b.show(); } catch (Throwable e) { SpiderLog.log("native mpvplayer stt ai input fail " + e); }
    }

    /** STT 当前播放位置（毫秒）：Media3 读 exoPlayer，mpv 读 time-pos。 */
    private long sttCurrentPosMs() {
        try {
            if (isExoActive() && exoPlayer != null) {
                long ms = exoPlayer.getCurrentPosition();
                return ms > 0 ? ms : 0;
            }
            double s = propDouble("time-pos");
            return s > 0 ? (long) (s * 1000) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 毫秒 → SRT 时间戳 HH:MM:SS,mmm。 */
    private static String sttSrtTime(long ms) {
        if (ms < 0) ms = 0;
        long h = ms / 3600000;
        long m = (ms % 3600000) / 60000;
        long s = (ms % 60000) / 1000;
        long r = ms % 1000;
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, r);
    }

    /** AI 纠错：一句定稿后发给 Agnes（OpenAI 兼容接口）改错字，只改 SRT 条目，
     *  不动屏幕上已显示的那行——用户要求不要后台改输出。屏幕只显示原文一次。
     *  失败就留原文。 */
    /** 这句是不是以英文为主（英文广播识别结果）：字母多、汉字少。 */
    /** 英文识别结果转小写再上屏（全大写难读），中文不动。 */
    private static String sttLowerEnglish(String text) {
        if (text == null || !isMostlyEnglish(text)) return text;
        return text.toLowerCase(java.util.Locale.US);
    }

    private static boolean isMostlyEnglish(String text) {
        if (text == null) return false;
        int letters = 0, cjk = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) letters++;
            else if (c >= 0x4E00 && c <= 0x9FFF) cjk++;
        }
        return letters >= 8 && letters > cjk * 3;
    }

    /** 原文已即时上屏，这里只攒批：满 3 句或 12 秒到，整理成段落另起一行。 */
    private void sttAiQueue(String raw) {
        // google+ai-fix1: 谷歌先出，AI 修正后覆盖
        googleTranslateAsync(raw);
        if (sttAiEnabled && sttAiKey != null && sttAiKey.length() > 0) {
            sttAiBatch.add(raw);
            handler.removeCallbacks(sttAiFlushRunnable);
            if (sttAiBatch.size() >= 2) sttAiFlush();
            else handler.postDelayed(sttAiFlushRunnable, 6000);
        }
    }

    private void googleTranslateAsync(final String raw) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    boolean en = isMostlyEnglish(raw);
                    String sl = en ? "en" : "zh-CN";
                    String tl = en ? "zh-CN" : "en";
                    String url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl="
                            + sl + "&tl=" + tl + "&dt=t&q="
                            + java.net.URLEncoder.encode(raw, "UTF-8");
                    HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setConnectTimeout(5000);
                    conn.setReadTimeout(8000);
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                    InputStream in = conn.getInputStream();
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] tmp = new byte[8192];
                    int n;
                    while ((n = in.read(tmp)) > 0) buf.write(tmp, 0, n);
                    in.close();
                    conn.disconnect();
                    JSONArray arr = new JSONArray(new String(buf.toByteArray(), "UTF-8"));
                    JSONArray parts = arr.optJSONArray(0);
                    StringBuilder sb = new StringBuilder();
                    if (parts != null) {
                        for (int i = 0; i < parts.length(); i++) {
                            JSONArray seg = parts.optJSONArray(i);
                            if (seg != null) sb.append(seg.optString(0, ""));
                        }
                    }
                    final String out = sb.toString().trim();
                    if (out.length() == 0) return;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (sttTransView != null) {
                                sttTransView.setText("译：" + out);
                                sttTransView.setVisibility(View.VISIBLE);
                                sttTransView.scrollTo(0, 0);
                            }
                        }
                    });
                } catch (Throwable e) {
                    SpiderLog.log("native mpvplayer google translate fail " + e);
                }
            }
        }).start();
    }

    private void sttAiFlush() {
        handler.removeCallbacks(sttAiFlushRunnable);
        if (sttAiBatch.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (String t : sttAiBatch) {
            if (sb.length() > 0) sb.append(isMostlyEnglish(t) ? " " : "");
            sb.append(t);
        }
        sttAiBatch.clear();
        sttCorrectAsync(sb.toString());
    }

    private void sttCorrectAsync(final String raw) {
        final String baseUrl = sttAiBaseUrl;
        final String key = sttAiKey;
        final String model = sttAiModel;
        new Thread(new Runnable() {
            @Override public void run() {
                String fixed = null;
                HttpURLConnection conn = null;
                try {
                    String url = baseUrl;
                    if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
                    url = url + "/chat/completions";
                    JSONObject req = new JSONObject();
                    req.put("model", model);
                    req.put("temperature", 0.2);
                    JSONArray msgs = new JSONArray();
                    JSONObject sys = new JSONObject();
                    sys.put("role", "system");
                    boolean english = isMostlyEnglish(raw);
                    sys.put("content", english
                            ? "你是一个英译中助手。用户会给你一段英文语音识别转写的文字（小写、无标点，常丢字母、词粘连，数字里可能混入汉字如十y、九n八）。先按上下文在心里补回丢掉的字母和空格、把混入的汉字按英文数字理解，再翻译成自然的简体中文段落。人名、地名、公司名不确定时音译或保留原样，绝不要编造原文没有的具体名字、数字和主语。输出两行：第一行以 EN: 开头，是修正好拼写和标点的英文原文；第二行以 ZH: 开头，是简体中文译文。不要加任何其他解释。"
                            : "你是一个中译英助手。用户会给你一段中文语音识别转写的文字（可能无标点、有同音错字）。先修正错字、补上标点，再翻译成自然的英文。输出两行：第一行以 ZH: 开头，是修正好的中文；第二行以 EN: 开头，是英文译文。不要编造原文没有的具体名字、数字和主语，不要加任何其他解释。");
                    msgs.put(sys);
                    JSONObject usr = new JSONObject();
                    usr.put("role", "user");
                    String content = (english ? "待翻译：" : "待整理：") + raw;
                    usr.put("content", content);
                    msgs.put(usr);
                    req.put("messages", msgs);
                    byte[] body = req.toString().getBytes("UTF-8");
                    conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(15000);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setRequestProperty("Authorization", "Bearer " + key);
                    conn.setRequestProperty("Accept", "application/json");
                    OutputStream os = conn.getOutputStream();
                    try { os.write(body); } finally { try { os.close(); } catch (Throwable ignored) {} }
                    int code = conn.getResponseCode();
                    if (code == 200) {
                        InputStream in = conn.getInputStream();
                        ByteArrayOutputStream buf = new ByteArrayOutputStream();
                        byte[] tmp = new byte[8192];
                        int n;
                        while ((n = in.read(tmp)) > 0) buf.write(tmp, 0, n);
                        try { in.close(); } catch (Throwable ignored) {}
                        String resp = new String(buf.toByteArray(), "UTF-8");
                        JSONObject obj = new JSONObject(resp);
                        JSONArray choices = obj.optJSONArray("choices");
                        if (choices != null && choices.length() > 0) {
                            JSONObject ch0 = choices.optJSONObject(0);
                            if (ch0 != null) {
                                JSONObject msg = ch0.optJSONObject("message");
                                if (msg != null) {
                                    String c = msg.optString("content", "");
                                    if (c != null) {
                                        c = stripSttSpaces(c.trim());
                                        if (c.length() > 0) fixed = c;
                                    }
                                }
                            }
                        }
                    } else {
                        SpiderLog.log("native mpvplayer stt ai code=" + code);
                    }
                } catch (Throwable e) {
                    SpiderLog.log("native mpvplayer stt ai fail: " + e);
                } finally {
                    if (conn != null) { try { conn.disconnect(); } catch (Throwable ignored) {} }
                }
                if (fixed != null && fixed.length() > 0) {
                    final String out = fixed;
                    final boolean en = isMostlyEnglish(raw);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            // 整理结果另起一行追加，原文行不动、不回改。
                            if (!sttMode || lyricsOverlay == null
                                    || lyricsOverlay.getVisibility() != View.VISIBLE) return;
                            String para;
                            if (en && out.startsWith("EN:")) {
                                int zi = out.indexOf("\nZH:");
                                if (zi > 0) {
                                    para = "正：" + out.substring(3, zi).trim()
                                            + "\n译：" + out.substring(zi + 4).trim();
                                } else {
                                    para = "译：" + out;
                                }
                            } else if (!en && out.startsWith("ZH:")) {
                                int ei = out.indexOf("\nEN:");
                                if (ei > 0) {
                                    para = "正：" + out.substring(3, ei).trim()
                                            + "\n译：" + out.substring(ei + 4).trim();
                                } else {
                                    para = "译：" + out;
                                }
                            } else {
                                para = (en ? "译：" : "整理：") + out;
                            }
                            sttTranscript.add(para);
                            saveSttTxt(false);
                            // 译文只进底部固定区，不进原文列表、不打断原文滚动。
                            if (sttTransView != null) {
                                sttTransView.setText(para);
                                sttTransView.setVisibility(View.VISIBLE);
                            }
                            SpiderLog.log("native mpvplayer stt ai paragraph: " + out);
                            if (!sttRunning) saveSttTxt(false);
                        }
                    });
                }
            }
        }).start();
    }

    /** 识别记录自动存：一个电台/节目一个 txt（下载目录 stt_<名称>.txt），
     *  后面追加，不用人工导出。不要 SRT，声音没录下来时间戳没用。 */
    private String sttTxtName() {
        String base = (title != null && title.length() > 0) ? title : (epName != null ? epName : "");
        base = base.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (base.length() == 0) base = "未命名";
        if (base.length() > 60) base = base.substring(0, 60);
        return "stt_" + base + ".txt";
    }

    private android.net.Uri findSttTxt(String name) {
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID},
                    MediaStore.Downloads.DISPLAY_NAME + "=?", new String[]{name}, null);
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                return android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) {}
        }
        return null;
    }

    /** 把还没存的行追加进该电台的文件（停识别时、段落晚到时调）。 */
    private void saveSttTxt(boolean manual) {
        if (sttTranscript == null || sttTranscript.size() <= sttTranscriptSaved) return;
        StringBuilder sb = new StringBuilder();
        if (!sttFileHeaderWritten) {
            sb.append("\n--- ").append(new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm", java.util.Locale.US).format(new java.util.Date()))
              .append(" ---\n");
        }
        for (int i = sttTranscriptSaved; i < sttTranscript.size(); i++) {
            sb.append(sttTranscript.get(i)).append("\n");
        }
        String name = sttTxtName();
        boolean ok = false;
        try {
            android.net.Uri uri = findSttTxt(name);
            if (uri == null) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            }
            if (uri != null) {
                OutputStream out = getContentResolver().openOutputStream(uri, "wa");
                if (out != null) {
                    try { out.write(sb.toString().getBytes("UTF-8")); }
                    finally { try { out.close(); } catch (Throwable ignored) {} }
                    ok = true;
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer stt txt append fail: " + e);
        }
        if (ok) {
            sttTranscriptSaved = sttTranscript.size();
            sttFileHeaderWritten = true;
            SpiderLog.log("native mpvplayer stt txt appended " + name
                    + " lines=" + sttTranscript.size());
        }
    }

    /** 清除识别记录：列出下载目录里的 stt_*.txt 清单，点哪个删哪个，
     *  最后一项清除全部。 */
    private void showSttTxtClearDialog() {
        final ArrayList<String> names = new ArrayList<String>();
        final ArrayList<android.net.Uri> uris = new ArrayList<android.net.Uri>();
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID,
                            MediaStore.Downloads.DISPLAY_NAME,
                            MediaStore.Downloads.SIZE},
                    MediaStore.Downloads.DISPLAY_NAME + " LIKE ?",
                    new String[]{"stt_%.txt"}, MediaStore.Downloads.DISPLAY_NAME + " ASC");
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                long size = c.getLong(2);
                names.add(name + "  (" + Math.max(1, size / 1024) + "KB)");
                uris.add(android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, id));
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer stt txt list fail: " + e);
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) {}
        }
        if (names.isEmpty()) {
            Toast.makeText(this, "下载目录里没有识别记录", Toast.LENGTH_SHORT).show();
            return;
        }
        names.add("清除全部（" + uris.size() + " 个文件）");
        new AlertDialog.Builder(this)
                .setTitle("清除识别记录")
                .setItems(names.toArray(new String[names.size()]),
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                int deleted = 0;
                                if (which < uris.size()) {
                                    try { deleted = getContentResolver().delete(uris.get(which), null, null); }
                                    catch (Throwable ignored) {}
                                } else {
                                    for (android.net.Uri u : uris) {
                                        try { deleted += getContentResolver().delete(u, null, null); }
                                        catch (Throwable ignored) {}
                                    }
                                }
                                Toast.makeText(SpiderMpvPlayerActivity.this,
                                        "已清除 " + deleted + " 个识别记录文件",
                                        Toast.LENGTH_SHORT).show();
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Vosk 按词切分、字和字之间带空格（“扭打 饱和 的”），中文本来没空格，
     *  显示前去掉中文之间的空格；拉丁字母/数字之间的空格保留，免得英文单词粘连。 */
    private static String stripSttSpaces(String text) {
        if (text == null || text.indexOf(' ') < 0) return text;
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ') {
                char prev = i > 0 ? text.charAt(i - 1) : 0;
                char next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
                if (isSttCjk(prev) && isSttCjk(next)) continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static boolean isSttCjk(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF)   // CJK 统一汉字
                || (c >= 0x3400 && c <= 0x4DBF)   // CJK 扩展 A
                || (c >= 0x3000 && c <= 0x303F)   // CJK 标点
                || (c >= 0xFF00 && c <= 0xFFEF);  // 全角字符
    }

    /** STT：一句定稿。正在识别的那行定稿（变回默认样式），下一句再开新行。 */
    private void onSttFinal(final String text) {
        if (lyricsOverlay == null || lyricsOverlay.getVisibility() != View.VISIBLE) return;
        if (!sttMode || text == null || text.length() == 0) return;
        final String clean = sttLowerEnglish(stripSttSpaces(text));
        SpiderLog.log("native mpvplayer stt final " + clean);
        runOnUiThread(new Runnable() {
            @Override public void run() {
                int idx = -1;
                boolean hadPartial = sttPartialIdx >= 0 && sttPartialIdx < lrcLineViews.size();
                if (hadPartial) {
                    TextView tv = lrcLineViews.get(sttPartialIdx);
                    tv.setText(clean);
                    idx = sttPartialIdx;
                    sttPartialIdx = -1;
                } else {
                    sttAppendLine(clean);
                    idx = lrcLineViews.size() - 1;
                }
                sttLastPartial = "";
                sttHighlightLine(idx);
                sttScrollToLine(idx);
                // 记一句 SRT：开始=这句第一个 partial 到达时的位置，结束=定稿时的位置。
                // SenseVoice 只发 final（没有逐字 partial），没有 partial 行时
                // sttSentenceStartMs 是旧值。用引擎记的本句时长反推开始时间。
                long endMs = sttCurrentPosMs();
                long startMs = sttSentenceStartMs;
                if (!hadPartial && stt != null) {
                    long dur = stt.getLastSegmentDurationMs();
                    if (dur > 0) startMs = endMs - dur;
                }
                if (startMs < 0) startMs = 0;
                if (endMs < startMs) endMs = startMs;
                sttSrtEntries.add(new SttSrtEntry(startMs, endMs, clean, idx));
                // 原文已经即时上屏（英文小写也照出），AI 只在后面攒批整理成段落。
                sttTranscript.add(clean);
                saveSttTxt(false); // 即时追加进文件，不等退出
                sttAiQueue(clean);
            }
        });
    }

    /** STT：像 buildLrcList 那样加一行，返回 TextView。 */
    private TextView sttAppendLine(String text) {
        float density = getResources().getDisplayMetrics().density;
        int lineH = (int) (LRC_LINE_H_DP * density);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0x8CFFFFFF);
        tv.setTextSize(15);
        tv.setLineSpacing(0, 1.3f);
        tv.setPadding(0, (int) (6 * density), 0, (int) (6 * density));
        tv.setGravity(Gravity.START);
        // STT 是 transcript：按屏幕宽度自动换行，别锁死一行截掉（原来
        // setMaxLines(1)+省略号，长句只剩半句）。行高 WRAP_CONTENT，
        // 最短不低于一行高，短句还是 46dp 间距，长句自己长高。
        tv.setMinHeight(lineH);
        tv.setShadowLayer(4f, 0f, 2f, 0xE6000000);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lrcList.addView(tv, lp);
        if (lrcLineViews == null) lrcLineViews = new ArrayList<TextView>();
        lrcLineViews.add(tv);
        if (lrcTexts == null) lrcTexts = new ArrayList<String>();
        lrcTexts.add(text);
        return tv;
    }

    /** STT：高亮某一行（当前行），旧的当前行/上下行恢复默认。 */
    private void sttHighlightLine(int idx) {
        if (lrcLineViews == null) return;
        if (lrcCurIdx >= 0 && lrcCurIdx < lrcLineViews.size() && lrcCurIdx != idx) {
            resetLrcLine(lrcLineViews.get(lrcCurIdx));
            if (lrcCurIdx > 0) resetLrcLine(lrcLineViews.get(lrcCurIdx - 1));
            if (lrcCurIdx + 1 < lrcLineViews.size()) resetLrcLine(lrcLineViews.get(lrcCurIdx + 1));
        }
        lrcCurIdx = idx;
        if (idx < 0 || idx >= lrcLineViews.size()) return;
        setLrcLineActive(lrcLineViews.get(idx));
        if (idx > 0) setLrcLineNear(lrcLineViews.get(idx - 1));
        if (idx + 1 < lrcLineViews.size()) setLrcLineNear(lrcLineViews.get(idx + 1));
    }

    /** STT：平滑滚动，把第 idx 行送到滚动区 42% 的高度（和歌词一样）。
     *  行高不固定了（长句会换行长高），用该行实际位置算，不用 idx*行高。 */
    private void sttScrollToLine(final int idx) {
        if (lrcScroll == null) return;
        lrcScroll.post(new Runnable() {
            @Override public void run() {
                if (lrcScroll == null || lrcLineViews == null
                        || idx < 0 || idx >= lrcLineViews.size()) return;
                View v = lrcLineViews.get(idx);
                int viewH = lrcScroll.getHeight();
                int targetY = v.getTop() - (int) (viewH * 0.42) + v.getHeight() / 2;
                if (targetY < 0) targetY = 0;
                lrcScroll.smoothScrollTo(0, targetY);
            }
        });
    }

    /** 没歌词时用的古诗词：每行 4 秒，updateLyricsLine 里按时间取模循环。 */
    private void buildPoetryLyrics() {
        lrcIsPoetry = true;
        lrcTimes = new ArrayList<Long>();
        lrcTexts = new ArrayList<String>();
        for (int i = 0; i < POETRY_LINES.length; i++) {
            lrcTimes.add((long) i * POETRY_LINE_MS);
            lrcTexts.add(POETRY_LINES[i]);
        }
    }

    /** 藏歌词浮层，并把原来的小字幕恢复显示（视频画面本来就没关过字幕）。 */
    private void hideLyricsOverlay() {
        stopThemeRotate();
        // 切歌/切集：AI 意境锁定清掉（恢复轮换），这首歌的匹配也作废，
        // 等新歌词来了再重新匹配。
        moodMatchKey = "";
        moodMatchedTheme = -1;
        if (lyricsBg != null) lyricsBg.clearLockedTheme();
        sttStop();
        sttMode = false;
        if (sttTransView != null) sttTransView.setVisibility(View.GONE);
        applyVideoAspect();
        lrcIsPoetry = false;
        randomBgForEp = "";
        if (lyricsOverlay != null) lyricsOverlay.setVisibility(View.GONE);
        if (lyricsBg != null) {
            lyricsBg.setVisibility(View.GONE);
            lyricsBg.setCoverBitmap(null);
        }
        lrcCurIdx = -1;
        setSmallSubtitlesVisible(true);
    }

    /**
     * 背景封面：有封面时拿 ivCover 里的图模糊/压暗铺满（没有就用渐变+粒子兜底）。
     * 封面是 PosterLoader 异步下载的，这里每次轮询都看一眼：拿到了就换上，
     * 拿不到就继续用渐变，绝不因为一张图失败就黑掉。只在浮层显示时调。
     */
    private void maybeSetBgCover() {
        // music-bg-fix1: 不再拿封面模糊铺满，清掉旧图只留动态渐变。
        if (lyricsBg != null && lyricsBg.getCoverBitmap() != null) {
            lyricsBg.setCoverBitmap(null);
        }
        if (true) return;
        if (lyricsBg == null || lyricsBg.getCoverBitmap() != null) return;
        if (posterUrl == null || posterUrl.length() == 0) return;
        Bitmap src = null;
        try {
            if (ivCover != null && ivCover.getDrawable() instanceof BitmapDrawable) {
                src = ((BitmapDrawable) ivCover.getDrawable()).getBitmap();
            }
        } catch (Throwable ignored) {}
        if (src == null || src.isRecycled()) return;
        Bitmap blurred = blurBitmap(src);
        if (blurred != null) lyricsBg.setCoverBitmap(blurred);
    }

    /**
     * 动态背景图：每首歌从 picsum.photos 拉一张不同的图（seed 按集+时间，
     * 每次访问都不同），模糊+压暗后铺满当背景。换集才重拉；同一首歌
     * 只拉一次（randomBgFetching 防重复）；失败（超时/无网/解码失败）
     * 就留着封面/渐变兜底，不弹错、不黑屏。下载在后台线程，图到了
     * 回 UI 线程换上；中途换集了就把旧图丢掉。
     */
    private void fetchRandomBg() {
        // music-bg-fix1: 不再拉 picsum 随机图，动态渐变+意境粒子就是背景。
        SpiderLog.log("music-bg-fix1 gradient only, no cover/random image");
        if (lyricsBg != null && lyricsBg.getCoverBitmap() != null) {
            lyricsBg.setCoverBitmap(null);
        }
        if (true) return;
        if (lyricsBg == null) return;
        final String epKey = (epUrl != null && epUrl.length() > 0) ? epUrl
                : (currentPlayUrl != null ? currentPlayUrl : "");
        if (epKey.length() == 0) return;
        if (epKey.equals(randomBgForEp) || randomBgFetching) return;
        randomBgFetching = true;
        randomBgForEp = epKey;
        final String seed = "wm" + System.currentTimeMillis() + Math.abs(epKey.hashCode());
        new Thread(new Runnable() {
            @Override public void run() {
                Bitmap blurred = null;
                HttpURLConnection conn = null;
                InputStream in = null;
                try {
                    URL u = new URL("https://picsum.photos/seed/" + seed + "/1280/720");
                    conn = (HttpURLConnection) u.openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(10000);
                    conn.setInstanceFollowRedirects(true);
                    conn.connect();
                    if (conn.getResponseCode() == 200) {
                        in = conn.getInputStream();
                        // 先读成字节再解码：decodeStream 直读网络流在个别机型上会失败。
                        ByteArrayOutputStream buf = new ByteArrayOutputStream();
                        byte[] tmp = new byte[8192];
                        int n;
                        while ((n = in.read(tmp)) > 0) buf.write(tmp, 0, n);
                        byte[] data = buf.toByteArray();
                        Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                        if (bmp != null) {
                            blurred = blurBitmap(bmp);
                            bmp.recycle();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    try { if (in != null) in.close(); } catch (Throwable ignored) {}
                    if (conn != null) conn.disconnect();
                }
                final Bitmap result = blurred;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        randomBgFetching = false;
                        if (result == null) {
                            SpiderLog.log("native mpvplayer random bg fail");
                            return;
                        }
                        if (destroyed || lyricsBg == null) {
                            result.recycle();
                            return;
                        }
                        String curKey = (epUrl != null && epUrl.length() > 0) ? epUrl
                                : (currentPlayUrl != null ? currentPlayUrl : "");
                        if (!epKey.equals(curKey)
                                || lyricsOverlay == null
                                || lyricsOverlay.getVisibility() != View.VISIBLE) {
                            result.recycle();
                            return;
                        }
                        lyricsBg.setCoverBitmap(result);
                        SpiderLog.log("native mpvplayer random bg ok seed=" + seed);
                    }
                });
            }
        }).start();
    }

    /** 意境轮换起/停（浮层显示时每 10 秒换一个意境，藏起来就停）。 */
    private void startThemeRotate() {
        handler.removeCallbacks(themeRotateRunnable);
        handler.postDelayed(themeRotateRunnable, THEME_ROTATE_MS);
    }

    private void stopThemeRotate() {
        handler.removeCallbacks(themeRotateRunnable);
    }

    /** AI 按歌词挑意境：一首歌只调一次。歌词截前 800 字发给 Agnes，
     * 让它从 10 种意境里选一个最贴合歌词情感的，只返回意境名；回来
     * 解析出索引就锁定背景，整首歌不再轮换。失败、没 Key、没歌词时
     * 什么都不做，保持 10 秒轮换。AI 纠错开关不管这个，只看 Key 有没有。
     * 切歌后旧结果回来会丢掉（moodMatchKey 对不上）。 */
    private void requestMoodMatch() {
        if (lyricsBg == null) return;
        if (moodRotateAll) return; // 轮换所有意境开着：不调 AI、不锁定
        final String key = sttAiKey == null ? "" : sttAiKey;
        if (key.length() == 0) return; // 没设 Key 就不调，保持轮换
        if (lrcTexts == null || lrcTexts.size() == 0) return;
        final String epKey = (epUrl != null && epUrl.length() > 0) ? epUrl
                : (currentPlayUrl != null ? currentPlayUrl : "");
        if (epKey.length() == 0) return;
        if (epKey.equals(moodMatchKey)) {
            // 这首歌已经匹配过了：挑中了就重新锁上（比如 STT 关掉回来），
            // 没挑中（AI 在跑或失败了）就不再调。
            if (moodMatchedTheme >= 0) lyricsBg.setLockedTheme(moodMatchedTheme);
            return;
        }
        moodMatchKey = epKey;
        moodMatchedTheme = -1;
        // 拼歌词文本：前 800 字，别把整首发过去。
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lrcTexts.size() && sb.length() < 800; i++) {
            String line = lrcTexts.get(i);
            if (line == null) continue;
            line = line.trim();
            if (line.length() == 0) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        final String lyrics = sb.toString();
        if (lyrics.length() == 0) return;
        final String baseUrl = sttAiBaseUrl;
        final String model = sttAiModel;
        new Thread(new Runnable() {
            @Override public void run() {
                String picked = null;
                HttpURLConnection conn = null;
                try {
                    String url = baseUrl;
                    if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
                    url = url + "/chat/completions";
                    JSONObject req = new JSONObject();
                    req.put("model", model);
                    req.put("temperature", 0.2);
                    JSONArray msgs = new JSONArray();
                    JSONObject sys = new JSONObject();
                    sys.put("role", "system");
                    sys.put("content", "你是一个音乐意境匹配助手。下面是一首歌的歌词，请从以下 10 种意境中选一个最贴合歌词情感的，只输出意境名，不要加任何解释或多余文字：秋叶细雨、海洋、飞鸟暮空、荷塘、水波潋滟、雪夜、落日、星空、竹林、草原。");
                    msgs.put(sys);
                    JSONObject usr = new JSONObject();
                    usr.put("role", "user");
                    usr.put("content", "歌词：\n" + lyrics);
                    msgs.put(usr);
                    req.put("messages", msgs);
                    byte[] body = req.toString().getBytes("UTF-8");
                    conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(15000);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setRequestProperty("Authorization", "Bearer " + key);
                    conn.setRequestProperty("Accept", "application/json");
                    OutputStream os = conn.getOutputStream();
                    try { os.write(body); } finally { try { os.close(); } catch (Throwable ignored) {} }
                    int code = conn.getResponseCode();
                    if (code == 200) {
                        InputStream in = conn.getInputStream();
                        ByteArrayOutputStream buf = new ByteArrayOutputStream();
                        byte[] tmp = new byte[8192];
                        int n;
                        while ((n = in.read(tmp)) > 0) buf.write(tmp, 0, n);
                        try { in.close(); } catch (Throwable ignored) {}
                        String resp = new String(buf.toByteArray(), "UTF-8");
                        JSONObject obj = new JSONObject(resp);
                        JSONArray choices = obj.optJSONArray("choices");
                        if (choices != null && choices.length() > 0) {
                            JSONObject ch0 = choices.optJSONObject(0);
                            if (ch0 != null) {
                                JSONObject msg = ch0.optJSONObject("message");
                                if (msg != null) {
                                    String c = msg.optString("content", "");
                                    if (c != null) picked = c.trim();
                                }
                            }
                        }
                    } else {
                        SpiderLog.log("native mpvplayer mood ai code=" + code);
                    }
                } catch (Throwable e) {
                    SpiderLog.log("native mpvplayer mood ai fail: " + e);
                } finally {
                    if (conn != null) { try { conn.disconnect(); } catch (Throwable ignored) {} }
                }
                if (picked == null || picked.length() == 0) return;
                // 容错：AI 可能带标点或多余字，用 contains 匹配意境名。
                int idx = -1;
                for (int i = 0; i < LyricsBgView.THEME_NAMES.length; i++) {
                    if (picked.contains(LyricsBgView.THEME_NAMES[i])) { idx = i; break; }
                }
                if (idx < 0) {
                    SpiderLog.log("native mpvplayer mood ai nomatch: " + picked);
                    return;
                }
                moodMatchedTheme = idx;
                final int themeIdx = idx;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        // 还是这首歌才锁（切歌后旧结果丢掉），浮层还显示才锁。
                        // 轮换所有意境开着也不锁（AI 在跑时用户开了轮换）。
                        if (!epKey.equals(moodMatchKey)) return;
                        if (moodRotateAll) return;
                        if (lyricsBg == null || lyricsOverlay == null
                                || lyricsOverlay.getVisibility() != View.VISIBLE) return;
                        lyricsBg.setLockedTheme(themeIdx);
                        SpiderLog.log("native mpvplayer mood locked theme=" + themeIdx
                                + " (" + LyricsBgView.THEME_NAMES[themeIdx] + ")");
                    }
                });
            }
        }).start();
    }

    /**
     * 歌词背景虚化：走 AmbientColor.blurredBackground 强虚化（fix2 与详情页
     * 头部共用一条路径：缩 14px + 3 遍盒式模糊 + 压暗降饱和，封面上的字
     * 融成氛围色块，歌词大字压在上面可读）。原 32px 缩图放大同详情页
     * 一样字形残留、像素块明显。
     */
    private static Bitmap blurBitmap(Bitmap src) {
        return AmbientColor.blurredBackground(src, true);
    }

    /**
     * 歌词浮层显示时关掉原来的小字幕，免得一大一小两行歌词重影：
     * mpv 关 sub-visibility，Media3 藏 PlayerView 自带的字幕 View。
     * 浮层隐藏时再打开。没有字幕轨时开关本身无害。
     */
    private void setSmallSubtitlesVisible(boolean visible) {
        try {
            if (!isExoActive() && mpv != null) {
                mpv.command(new String[]{"set", "sub-visibility",
                        visible ? "yes" : "no"});
            }
        } catch (Throwable ignored) {}
        try {
            if (exoPlayerView != null && exoPlayerView.getSubtitleView() != null) {
                exoPlayerView.getSubtitleView().setVisibility(
                        visible ? View.VISIBLE : View.GONE);
            }
        } catch (Throwable ignored) {}
    }

    /** 解析 [mm:ss.xx] / [mm:ss.xxx]（也容忍无小数），失败返回 -1。 */
    private static long parseLrcStampMs(String inside) {
        try {
            int colon = inside.indexOf(':');
            if (colon <= 0) return -1;
            int min = Integer.parseInt(inside.substring(0, colon).trim());
            double sec = Double.parseDouble(inside.substring(colon + 1).trim());
            if (sec < 0 || sec >= 60) return -1;
            return min * 60000L + (long) (sec * 1000);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 解析 lrc 文本（[mm:ss.xx] 行）成时间/文本两列，按时间排好序。 */
    private void parseLrcLines(String lrc) {
        lrcTimes = new ArrayList<Long>();
        lrcTexts = new ArrayList<String>();
        if (lrc == null) return;
        String[] rows = lrc.split("\n");
        for (int i = 0; i < rows.length; i++) {
            String line = rows[i] == null ? "" : rows[i].trim();
            if (line.length() == 0) continue;
            // 抠开头的 [..] 时间戳；一行多个的都认（和 lrcToSrt 一样拆成多条），
            // 不是时间戳的 [..]（如 [ti:]）整行跳过。
            int pos = 0;
            ArrayList<Long> stamps = new ArrayList<Long>();
            boolean ok = true;
            while (pos < line.length() && line.charAt(pos) == '[') {
                int close = line.indexOf(']', pos);
                if (close < 0) { ok = false; break; }
                long ms = parseLrcStampMs(line.substring(pos + 1, close));
                if (ms < 0) { ok = false; break; }
                stamps.add(Long.valueOf(ms));
                pos = close + 1;
            }
            if (!ok || stamps.isEmpty()) continue;
            String text = line.substring(pos).trim();
            if (text.length() == 0) continue;
            for (int si = 0; si < stamps.size(); si++) {
                lrcTimes.add(stamps.get(si));
                lrcTexts.add(text);
            }
        }
        // 源里的行一般已按时间排好，防万一再排一次（插入排序，两列一起换）。
        for (int i = 1; i < lrcTimes.size(); i++) {
            long t = lrcTimes.get(i);
            String tx = lrcTexts.get(i);
            int j = i - 1;
            while (j >= 0 && lrcTimes.get(j) > t) {
                lrcTimes.set(j + 1, lrcTimes.get(j));
                lrcTexts.set(j + 1, lrcTexts.get(j));
                j--;
            }
            lrcTimes.set(j + 1, t);
            lrcTexts.set(j + 1, tx);
        }
    }

    /**
     * 按音乐播放器的样子建歌词列表：全部歌词行排成一列，每行 46dp 高、
     * 16sp、暗灰、居中、单行省略、暗影；当前行切行时再加亮/放大/光晕。
     * 建完先滚到顶，等 updateProgress 算出当前行再滚到 42% 高度。
     */
    private void buildLrcList() {
        if (lrcList == null) return;
        lrcList.removeAllViews();
        if (lrcLineViews == null) lrcLineViews = new ArrayList<TextView>();
        lrcLineViews.clear();
        if (lrcTexts == null) return;
        float density = getResources().getDisplayMetrics().density;
        int lineH = (int) (LRC_LINE_H_DP * density);
        for (int i = 0; i < lrcTexts.size(); i++) {
            TextView tv = new TextView(this);
            tv.setText(lrcTexts.get(i));
            tv.setTextColor(0x8CFFFFFF);
            tv.setTextSize(16);
            tv.setGravity(Gravity.CENTER);
            tv.setMaxLines(1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setShadowLayer(4f, 0f, 2f, 0xE6000000);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, lineH);
            lrcList.addView(tv, lp);
            lrcLineViews.add(tv);
        }
        if (lrcScroll != null) lrcScroll.scrollTo(0, 0);
    }

    /** 歌词行恢复成默认（暗灰、不加粗、不放大、暗影）。 */
    private void resetLrcLine(TextView tv) {
        if (tv == null) return;
        // STT 模式是逐句 transcript，旧行也要能看清，别调太暗（原来 55%
        // 在花的背景上看不清，用户只看得到当前行和上一行）；歌词模式才用
        // 55% 的淡出。当前行是 100% 白+加粗+1.3 倍+粉光，仍最显眼。
        tv.setTextColor(sttMode ? 0xD9FFFFFF : 0x8CFFFFFF);
        tv.setTypeface(null, Typeface.NORMAL);
        tv.setShadowLayer(4f, 0f, 2f, 0xE6000000);
        tv.animate().scaleX(1f).scaleY(1f).setDuration(300).start();
    }

    /** 歌词行设成当前行（白、加粗、放大 1.3、粉色光晕）。 */
    private void setLrcLineActive(TextView tv) {
        if (tv == null) return;
        tv.setTextColor(0xFFFFFFFF);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setShadowLayer(16f, 0f, 0f, 0xCCFF2D87);
        // STT 字幕别放大：1.3 倍的字宽会超出屏幕（换行也兜不住，字从两边被切掉）；
        // 白+加粗+粉光已经够显眼了。歌词才用卡拉 OK 放大。
        float s = sttMode ? 1.0f : 1.3f;
        tv.animate().scaleX(s).scaleY(s).setDuration(300).start();
    }

    /** 歌词行设成上一行/下一行（稍亮、稍大 1.02）。 */
    private void setLrcLineNear(TextView tv) {
        if (tv == null) return;
        tv.setTextColor(0xD9FFFFFF);
        tv.setTypeface(null, Typeface.NORMAL);
        tv.setShadowLayer(4f, 0f, 2f, 0xE6000000);
        tv.animate().scaleX(1.02f).scaleY(1.02f).setDuration(300).start();
    }

    /**
     * 每 500ms 进度轮询里跟一句：按当前秒数找到歌词行，行变了才换高亮——
     * 旧的当前行/上下行恢复默认，新的当前行白+加粗+放大 1.3+粉色光晕，
     * 上下行稍亮稍大，列表平滑滚动把当前行送到 42% 高度（音乐播放器同款）。
     * 播到第一行之前不亮任何行，滚到顶。
     */
    private void updateLyricsLine(double posSec) {
        if (lyricsOverlay == null
                || lyricsOverlay.getVisibility() != View.VISIBLE) return;
        // 语音转文字模式：行高亮由识别回调（sttHighlightLine）管，不走时间算行。
        // 不拦的话，它会用上一首歌残留的 lrcTimes 算出行号，把 lrcCurIdx 写成
        // STT 列表里不存在的下标，下一次重置“上一行”就 IndexOutOfBounds 闪退。
        if (sttMode) return;
        if (lrcTimes == null || lrcTimes.size() == 0) return;
        int idx;
        if (lrcIsPoetry) {
            // 古诗词：每行 4 秒，到末尾回到开头循环。
            idx = (lrcTexts == null || lrcTexts.size() == 0) ? -1
                    : (int) ((posSec * 1000) / POETRY_LINE_MS) % lrcTexts.size();
        } else {
            long posMs = (long) (posSec * 1000);
            idx = -1;
            for (int i = 0; i < lrcTimes.size(); i++) {
                if (lrcTimes.get(i) <= posMs) idx = i;
                else break;
            }
        }
        if (idx == lrcCurIdx) return;
        final boolean wrapped = lrcIsPoetry && idx >= 0 && idx < lrcCurIdx;
        // 先把旧的当前行/上下行恢复成默认（新当前行下面会再设，不怕重复）。
        if (lrcCurIdx >= 0 && lrcLineViews != null) {
            if (lrcCurIdx < lrcLineViews.size()) resetLrcLine(lrcLineViews.get(lrcCurIdx));
            if (lrcCurIdx > 0 && lrcCurIdx - 1 < lrcLineViews.size()) resetLrcLine(lrcLineViews.get(lrcCurIdx - 1));
            if (lrcCurIdx + 1 < lrcLineViews.size()) resetLrcLine(lrcLineViews.get(lrcCurIdx + 1));
        }
        lrcCurIdx = idx;
        if (idx < 0 || lrcLineViews == null || idx >= lrcLineViews.size()) {
            if (lrcScroll != null) lrcScroll.smoothScrollTo(0, 0);
            return;
        }
        // 音乐播放器的高亮：当前行白+加粗+放大 1.3+粉色光晕，上下行稍亮稍大。
        setLrcLineActive(lrcLineViews.get(idx));
        if (idx > 0) setLrcLineNear(lrcLineViews.get(idx - 1));
        if (idx + 1 < lrcLineViews.size()) setLrcLineNear(lrcLineViews.get(idx + 1));
        // 平滑滚动，把当前行送到滚动区 42% 的高度（和音乐播放器一样）。
        // 古诗词循环回卷时直接跳到顶，不做长距离回滚动画。
        if (lrcScroll != null) {
            final int targetIdx = idx;
            lrcScroll.post(new Runnable() {
                @Override public void run() {
                    if (lrcScroll == null) return;
                    float density = getResources().getDisplayMetrics().density;
                    int lineH = (int) (LRC_LINE_H_DP * density);
                    int viewH = lrcScroll.getHeight();
                    int targetY = (int) (targetIdx * lineH - viewH * 0.42 + lineH / 2);
                    if (targetY < 0) targetY = 0;
                    if (wrapped) lrcScroll.scrollTo(0, targetY);
                    else lrcScroll.smoothScrollTo(0, targetY);
                }
            });
        }
    }

    /**
     * 动态背景（纯音频+歌词时才显示）：深色竖向渐变 + 漂浮光斑（bokeh）
     * + 每 10 秒轮换一个意境模板：0 秋叶细雨（树叶+雨丝）、1 海洋（气泡
     * + 波浪）、2 飞鸟暮空（飞鸟+云）、3 荷塘（涟漪+荷叶）、4 水波潋滟
     * （微光波纹+涟漪）。约 30fps 刷新；动画只在 View 可见时跑
     * （onVisibilityChanged 起/停），有视频画面时不显示、不耗电。
     * 背景够暗、粒子透明度低，歌词大字压在上面依然清晰。
     */
    private static class LyricsBgView extends View {
        // 光斑颜色（柔和的金/粉/青/紫）。
        private static final int[] GLOW_COLORS = {
                0xFFFFD166, 0xFFFF5C8A, 0xFF4ECDC4, 0xFF9B7EDE
        };
        private static final int SPOT_COUNT = 22;
        // 树叶颜色（秋天的橙/黄/绿/红）。
        private static final int[] LEAF_COLORS = {
                0xFFFF9E4F, 0xFFFFD166, 0xFF7FB069, 0xFFE15554
        };
        private static final int LEAF_COUNT = 10;
        private static final int RAIN_COUNT = 40;
        private static final long FRAME_MS = 33; // 约 30fps，树叶雨滴才顺滑

        // 意境模板：0 秋叶细雨、1 海洋、2 飞鸟暮空、3 荷塘、4 水波潋滟、
        // 5 雪夜、6 落日、7 星空、8 竹林、9 草原。
        // 每种有自己的渐变色（上/中/下）+ 粒子，光斑通用。
        public static final int THEME_COUNT = 10;
        // AI 意境匹配用的名字（和 THEME_GRADIENTS 一一对应，顺序不能乱）：
        // 歌词发给 AI，让它从这 10 个里只返回一个意境名，回来按名字找索引。
        public static final String[] THEME_NAMES = {
                "秋叶细雨", "海洋", "飞鸟暮空", "荷塘", "水波潋滟",
                "雪夜", "落日", "星空", "竹林", "草原"
        };
        private static final int[][] THEME_GRADIENTS = {
                {0xFF141526, 0xFF1E1B33, 0xFF0B0B14}, // 秋叶细雨
                {0xFF0A2A5C, 0xFF14508C, 0xFF061224}, // 海洋
                {0xFF2E3A67, 0xFFC96F4A, 0xFF191423}, // 飞鸟暮空
                {0xFF14382E, 0xFF2D6A4F, 0xFF08170F}, // 荷塘
                {0xFF0B1D33, 0xFF14486B, 0xFF050A14}, // 水波潋滟
                {0xFF0A1226, 0xFF1B2A4A, 0xFF05070F}, // 雪夜
                {0xFF2E1A2E, 0xFFC96F4A, 0xFF120A08}, // 落日
                {0xFF0B0B26, 0xFF1E1B4B, 0xFF03030A}, // 星空
                {0xFF0E2B1A, 0xFF1F5138, 0xFF050D07}, // 竹林
                {0xFF274E5C, 0xFF5B8C6B, 0xFF0C1A12}, // 草原
        };
        private int theme = 0;
        // 锁定意境：-1 = 不锁定，10 秒轮换；>=0 = 锁定在该意境，轮换跳过。
        // AI 按歌词挑中一个意境后调 setLockedTheme 锁定；切歌/切集时清掉。
        private int lockedTheme = -1;

        public int getTheme() {
            return theme;
        }

        public void setTheme(int t) {
            int nt = ((t % THEME_COUNT) + THEME_COUNT) % THEME_COUNT;
            if (nt == theme) return;
            theme = nt;
            updateGradient();
            invalidate();
        }

        public void nextTheme() {
            if (lockedTheme >= 0) return; // 锁定了就不轮换
            setTheme(theme + 1);
        }

        /** 锁定到指定意境（AI 按歌词挑中的），背景固定在它身上，不再轮换。 */
        public void setLockedTheme(int t) {
            int nt = ((t % THEME_COUNT) + THEME_COUNT) % THEME_COUNT;
            lockedTheme = nt;
            setTheme(nt);
        }

        /** 解锁，恢复 10 秒轮换。 */
        public void clearLockedTheme() {
            lockedTheme = -1;
        }

        public boolean isThemeLocked() {
            return lockedTheme >= 0;
        }

        private void updateGradient() {
            int h = getHeight();
            if (h <= 0) return;
            int[] g = THEME_GRADIENTS[theme];
            gradPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{g[0], g[1], g[2]},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        }

        private final float density;
        private final Paint gradPaint = new Paint();
        private final Paint coverPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint birdPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cloudPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lotusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint flowerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path wavePath = new Path();
        private final Bitmap glowBitmap;
        private final Paint[] glowPaints = new Paint[GLOW_COLORS.length];
        private final Paint leafPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF tmpRect = new RectF();
        // 树叶：归一化位置/大小/下落速度/摇摆/旋转/颜色（构造时随机一次）。
        private final float[] leafX = new float[LEAF_COUNT];
        private final float[] leafY = new float[LEAF_COUNT];
        private final float[] leafSize = new float[LEAF_COUNT]; // 长半轴，dp
        private final float[] leafVy = new float[LEAF_COUNT]; // 下落速度，/秒
        private final float[] leafSway = new float[LEAF_COUNT]; // 横向摇摆幅度，dp
        private final float[] leafFreq = new float[LEAF_COUNT]; // 摇摆频率，Hz
        private final float[] leafPhase = new float[LEAF_COUNT];
        private final float[] leafRot = new float[LEAF_COUNT]; // 旋转速度，度/秒
        private final float[] leafRot0 = new float[LEAF_COUNT]; // 初始角度，度
        private final int[] leafColor = new int[LEAF_COUNT];
        // 雨丝：归一化位置/长度/下落速度/透明度（构造时随机一次）。
        private final float[] rainX = new float[RAIN_COUNT];
        private final float[] rainY = new float[RAIN_COUNT];
        private final float[] rainLen = new float[RAIN_COUNT]; // 长度，dp
        private final float[] rainVy = new float[RAIN_COUNT]; // 下落速度，/秒
        private final float[] rainAlpha = new float[RAIN_COUNT];
        // 海洋：气泡（上浮）+ 波浪线。
        private static final int BUBBLE_COUNT = 15;
        private final float[] bubX = new float[BUBBLE_COUNT];
        private final float[] bubY = new float[BUBBLE_COUNT];
        private final float[] bubR = new float[BUBBLE_COUNT]; // 半径，dp
        private final float[] bubVy = new float[BUBBLE_COUNT]; // 上浮速度，/秒
        private final float[] bubSway = new float[BUBBLE_COUNT];
        private final float[] bubPhase = new float[BUBBLE_COUNT];
        // 飞鸟：鸟（横飞 + 翅膀扇动）+ 云（慢漂）。
        private static final int BIRD_COUNT = 5;
        private final float[] birdX = new float[BIRD_COUNT];
        private final float[] birdY = new float[BIRD_COUNT];
        private final float[] birdSpeed = new float[BIRD_COUNT]; // 横飞速度，/秒
        private final float[] birdSize = new float[BIRD_COUNT]; // 半翼展，dp
        private final float[] birdFlap = new float[BIRD_COUNT]; // 扇动频率，Hz
        private final float[] birdPhase = new float[BIRD_COUNT];
        private static final int CLOUD_COUNT = 4;
        private final float[] cloudX = new float[CLOUD_COUNT];
        private final float[] cloudY = new float[CLOUD_COUNT];
        private final float[] cloudR = new float[CLOUD_COUNT]; // 半径，dp
        private final float[] cloudSpeed = new float[CLOUD_COUNT];
        // 荷塘/水波：涟漪（扩散圆环）+ 荷叶（漂浮椭圆）。
        private static final int RIPPLE_COUNT = 6;
        private final float[] ripX = new float[RIPPLE_COUNT];
        private final float[] ripY = new float[RIPPLE_COUNT];
        private final float[] ripMaxR = new float[RIPPLE_COUNT]; // 最大半径，dp
        private final float[] ripSpeed = new float[RIPPLE_COUNT]; // 扩散速度，/秒
        private final float[] ripPhase = new float[RIPPLE_COUNT];
        private static final int LOTUS_COUNT = 5;
        private final float[] lotX = new float[LOTUS_COUNT];
        private final float[] lotY = new float[LOTUS_COUNT];
        private final float[] lotR = new float[LOTUS_COUNT]; // 半径，dp
        private final float[] lotSway = new float[LOTUS_COUNT];
        private final float[] lotPhase = new float[LOTUS_COUNT];
        // 雪夜：雪花（慢飘 + 横向摇摆，白点）。
        private static final int SNOW_COUNT = 36;
        private final float[] snowX = new float[SNOW_COUNT];
        private final float[] snowY = new float[SNOW_COUNT];
        private final float[] snowR = new float[SNOW_COUNT]; // 半径，dp
        private final float[] snowVy = new float[SNOW_COUNT]; // 下落速度，/秒
        private final float[] snowSway = new float[SNOW_COUNT];
        private final float[] snowPhase = new float[SNOW_COUNT];
        // 星空：星星（闪烁，透明度按正弦呼吸）。
        private static final int STAR_COUNT = 40;
        private final float[] starX = new float[STAR_COUNT];
        private final float[] starY = new float[STAR_COUNT];
        private final float[] starR = new float[STAR_COUNT]; // 半径，dp
        private final float[] starPhase = new float[STAR_COUNT];
        // 竹林：竹竿（竖线，顶端随风摇摆）+ 竹叶（顶端小椭圆）。
        private static final int BAMBOO_COUNT = 7;
        private final float[] bamX = new float[BAMBOO_COUNT];
        private final float[] bamH = new float[BAMBOO_COUNT]; // 高度占屏高比
        private final float[] bamSway = new float[BAMBOO_COUNT]; // 顶端摇摆幅度，dp
        private final float[] bamPhase = new float[BAMBOO_COUNT];
        private final float[] bamW = new float[BAMBOO_COUNT]; // 竿粗，dp
        private final Paint snowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bambooPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sunPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // 背景封面（已模糊+压暗过的图；没有时为 null，只画渐变+粒子）。
        private Bitmap coverBitmap;
        // 换图时的淡入：新图先画在旧图上面，800ms 内从透明淡到不透明，
        // 淡完旧图 recycle、新图接班。第一张图直接上，不淡入。
        private Bitmap nextCoverBitmap;
        private long coverFadeStartMs = 0;
        private static final long COVER_FADE_MS = 800;

        /** 设背景封面（已模糊+压暗过的图；传 null 回到纯渐变）。
         * 第一张直接上；换图时新图 800ms 淡入，淡完旧图 recycle。
         * 传 null 时两张都清掉。 */
        public void setCoverBitmap(Bitmap bmp) {
            if (bmp == null) {
                if (nextCoverBitmap != null) {
                    try { nextCoverBitmap.recycle(); } catch (Throwable ignored) {}
                    nextCoverBitmap = null;
                }
                if (coverBitmap != null) {
                    try { coverBitmap.recycle(); } catch (Throwable ignored) {}
                    coverBitmap = null;
                }
                coverFadeStartMs = 0;
                invalidate();
                return;
            }
            if (coverBitmap == null || coverBitmap.isRecycled()) {
                coverBitmap = bmp;
                nextCoverBitmap = null;
                coverFadeStartMs = 0;
                invalidate();
                return;
            }
            if (nextCoverBitmap != null && nextCoverBitmap != bmp) {
                try { nextCoverBitmap.recycle(); } catch (Throwable ignored) {}
            }
            nextCoverBitmap = bmp;
            coverFadeStartMs = SystemClock.uptimeMillis();
            invalidate();
        }

        /** 把一张封面图 CENTER_CROP 铺满（coverPaint 的 alpha 由调用方定）。 */
        private void drawCoverCenterCrop(Canvas canvas, Bitmap bmp, int w, int h) {
            float scale = Math.max((float) w / bmp.getWidth(),
                    (float) h / bmp.getHeight());
            float dw = bmp.getWidth() * scale;
            float dh = bmp.getHeight() * scale;
            tmpRect.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f);
            canvas.drawBitmap(bmp, null, tmpRect, coverPaint);
        }

        public Bitmap getCoverBitmap() {
            return coverBitmap;
        }
        // 每颗光斑：归一化位置/半径/速度/摇摆/颜色/透明度（构造时随机一次）。
        private final float[] spotX = new float[SPOT_COUNT];
        private final float[] spotY = new float[SPOT_COUNT];
        private final float[] spotR = new float[SPOT_COUNT]; // 半径，dp
        private final float[] spotVy = new float[SPOT_COUNT]; // 上漂速度，/秒
        private final float[] spotSway = new float[SPOT_COUNT]; // 横向摇摆幅度，dp
        private final float[] spotFreq = new float[SPOT_COUNT]; // 摇摆频率，Hz
        private final float[] spotPhase = new float[SPOT_COUNT];
        private final int[] spotColor = new int[SPOT_COUNT];
        private final float[] spotAlpha = new float[SPOT_COUNT];
        private long startMs = 0;
        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                invalidate();
                postDelayed(this, FRAME_MS);
            }
        };

        public LyricsBgView(Context context) {
            super(context);
            density = context.getResources().getDisplayMetrics().density;
            java.util.Random rnd = new java.util.Random();
            for (int i = 0; i < SPOT_COUNT; i++) {
                spotX[i] = rnd.nextFloat();
                spotY[i] = rnd.nextFloat();
                spotR[i] = (18 + rnd.nextFloat() * 52) * density; // 18~70dp
                spotVy[i] = 0.004f + rnd.nextFloat() * 0.008f; // 0.004~0.012/秒
                spotSway[i] = (8 + rnd.nextFloat() * 14) * density;
                spotFreq[i] = 0.05f + rnd.nextFloat() * 0.10f;
                spotPhase[i] = rnd.nextFloat() * (float) (Math.PI * 2);
                spotColor[i] = rnd.nextInt(GLOW_COLORS.length);
                spotAlpha[i] = 0.10f + rnd.nextFloat() * 0.20f; // 0.10~0.30
            }
            glowBitmap = makeGlowBitmap();
            for (int i = 0; i < GLOW_COLORS.length; i++) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                p.setColorFilter(new PorterDuffColorFilter(
                        GLOW_COLORS[i], PorterDuff.Mode.SRC_IN));
                glowPaints[i] = p;
            }
            for (int i = 0; i < LEAF_COUNT; i++) {
                leafX[i] = rnd.nextFloat();
                leafY[i] = rnd.nextFloat();
                leafSize[i] = (7 + rnd.nextFloat() * 9) * density; // 7~16dp
                leafVy[i] = 0.02f + rnd.nextFloat() * 0.03f; // 0.02~0.05/秒
                leafSway[i] = (10 + rnd.nextFloat() * 20) * density;
                leafFreq[i] = 0.2f + rnd.nextFloat() * 0.4f;
                leafPhase[i] = rnd.nextFloat() * (float) (Math.PI * 2);
                leafRot[i] = (rnd.nextFloat() - 0.5f) * 120f; // -60~60度/秒
                leafRot0[i] = rnd.nextFloat() * 360f;
                leafColor[i] = LEAF_COLORS[rnd.nextInt(LEAF_COLORS.length)];
            }
            rainPaint.setStyle(Paint.Style.STROKE);
            rainPaint.setStrokeWidth(2 * density);
            rainPaint.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < RAIN_COUNT; i++) {
                rainX[i] = rnd.nextFloat();
                rainY[i] = rnd.nextFloat();
                rainLen[i] = (12 + rnd.nextFloat() * 14) * density; // 12~26dp
                rainVy[i] = 0.35f + rnd.nextFloat() * 0.35f; // 0.35~0.70/秒
                rainAlpha[i] = 0.15f + rnd.nextFloat() * 0.25f; // 0.15~0.40
            }
            bubblePaint.setStyle(Paint.Style.STROKE);
            bubblePaint.setStrokeWidth(2 * density);
            for (int i = 0; i < BUBBLE_COUNT; i++) {
                bubX[i] = rnd.nextFloat();
                bubY[i] = rnd.nextFloat();
                bubR[i] = (4 + rnd.nextFloat() * 8) * density; // 4~12dp
                bubVy[i] = 0.02f + rnd.nextFloat() * 0.03f; // 0.02~0.05/秒
                bubSway[i] = (6 + rnd.nextFloat() * 10) * density;
                bubPhase[i] = rnd.nextFloat() * (float) (Math.PI * 2);
            }
            wavePaint.setStyle(Paint.Style.STROKE);
            wavePaint.setStrokeWidth(2 * density);
            birdPaint.setStyle(Paint.Style.STROKE);
            birdPaint.setStrokeWidth(2.5f * density);
            birdPaint.setStrokeCap(Paint.Cap.ROUND);
            birdPaint.setColor(0xFFE8E8E8);
            for (int i = 0; i < BIRD_COUNT; i++) {
                birdX[i] = rnd.nextFloat();
                birdY[i] = 0.12f + rnd.nextFloat() * 0.35f;
                birdSpeed[i] = 0.02f + rnd.nextFloat() * 0.03f; // 0.02~0.05/秒
                birdSize[i] = (10 + rnd.nextFloat() * 8) * density; // 10~18dp
                birdFlap[i] = 2f + rnd.nextFloat() * 2f; // 2~4Hz
                birdPhase[i] = rnd.nextFloat() * (float) (Math.PI * 2);
            }
            for (int i = 0; i < CLOUD_COUNT; i++) {
                cloudX[i] = rnd.nextFloat();
                cloudY[i] = 0.08f + rnd.nextFloat() * 0.25f;
                cloudR[i] = (20 + rnd.nextFloat() * 20) * density; // 20~40dp
                cloudSpeed[i] = 0.005f + rnd.nextFloat() * 0.01f;
            }
            ripplePaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStrokeWidth(2 * density);
            for (int i = 0; i < RIPPLE_COUNT; i++) {
                ripX[i] = 0.15f + rnd.nextFloat() * 0.7f;
                ripY[i] = 0.3f + rnd.nextFloat() * 0.6f;
                ripMaxR[i] = (30 + rnd.nextFloat() * 30) * density; // 30~60dp
                ripSpeed[i] = 0.2f + rnd.nextFloat() * 0.15f;
                ripPhase[i] = rnd.nextFloat();
            }
            for (int i = 0; i < LOTUS_COUNT; i++) {
                lotX[i] = 0.1f + rnd.nextFloat() * 0.8f;
                lotY[i] = 0.6f + rnd.nextFloat() * 0.35f;
                lotR[i] = (14 + rnd.nextFloat() * 10) * density; // 14~24dp
                lotSway[i] = (8 + rnd.nextFloat() * 12) * density;
                lotPhase[i] = rnd.nextFloat() * (float) (Math.PI * 2);
            }
            snowPaint.setColor(0xFFFFFFFF);
            for (int i = 0; i < SNOW_COUNT; i++) {
                snowX[i] = rnd.nextFloat();
                snowY[i] = rnd.nextFloat();
                snowR[i] = (2 + rnd.nextFloat() * 3) * density; // 2~5dp
                snowVy[i] = 0.03f + rnd.nextFloat() * 0.05f; // 0.03~0.08/秒
                snowSway[i] = (6 + rnd.nextFloat() * 12) * density;
                snowPhase[i] = rnd.nextFloat() * (float) (Math.PI * 2);
            }
            starPaint.setColor(0xFFFFFFFF);
            for (int i = 0; i < STAR_COUNT; i++) {
                starX[i] = rnd.nextFloat();
                starY[i] = rnd.nextFloat() * 0.7f; // 星星在上 70%
                starR[i] = (1 + rnd.nextFloat() * 1.5f) * density; // 1~2.5dp
                starPhase[i] = rnd.nextFloat() * (float) (Math.PI * 2);
            }
            bambooPaint.setStyle(Paint.Style.STROKE);
            bambooPaint.setStrokeCap(Paint.Cap.ROUND);
            bambooPaint.setColor(0xFF4C9A6A);
            for (int i = 0; i < BAMBOO_COUNT; i++) {
                bamX[i] = 0.06f + i * (0.88f / (BAMBOO_COUNT - 1))
                        + (rnd.nextFloat() - 0.5f) * 0.05f;
                bamH[i] = 0.5f + rnd.nextFloat() * 0.35f; // 0.5~0.85 屏高
                bamSway[i] = (6 + rnd.nextFloat() * 10) * density;
                bamPhase[i] = rnd.nextFloat() * (float) (Math.PI * 2);
                bamW[i] = (3 + rnd.nextFloat() * 2) * density; // 3~5dp
            }
            sunPaint.setColor(0xFFFF9E4F);
        }

        /** 白色径向辉光图（128px，中心亮、四周透明），光斑共用、着色后画。 */
        private static Bitmap makeGlowBitmap() {
            int s = 128;
            Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new RadialGradient(s / 2f, s / 2f, s / 2f,
                    0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawCircle(s / 2f, s / 2f, s / 2f, p);
            return b;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            updateGradient();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            // music-bg-fix1: 只画动态渐变（不透明）+光斑/意境粒子，
            // 封面/随机图一律不画，哪怕还有旧 bitmap 没清掉。
            gradPaint.setAlpha(255);
            canvas.drawRect(0, 0, w, h, gradPaint);
            float t = (SystemClock.uptimeMillis() - startMs) / 1000f;
            for (int i = 0; i < SPOT_COUNT; i++) {
                // 上漂，到顶后回到下面；横向正弦摇摆；透明度轻微呼吸。
                float y = (spotY[i] - spotVy[i] * t) % 1.0f;
                if (y < 0) y += 1.0f;
                float x = spotX[i] + (spotSway[i] / w)
                        * (float) Math.sin(spotFreq[i] * t * (float) (Math.PI * 2) + spotPhase[i]);
                float a = spotAlpha[i]
                        * (0.75f + 0.25f * (float) Math.sin(t * 0.7f + spotPhase[i]));
                float px = x * w;
                float py = y * h;
                float r = spotR[i];
                Paint p = glowPaints[spotColor[i]];
                p.setAlpha((int) (a * 255));
                tmpRect.set(px - r, py - r, px + r, py + r);
                canvas.drawBitmap(glowBitmap, null, tmpRect, p);
            }
            // 意境粒子：秋叶细雨是树叶+雨丝，其余意境各有自己的画法。
            if (theme == 0) {
                // 树叶：慢慢飘落，落到底回到上面；横向摇摆 + 自转；画成 2:1 的
                // 旋转椭圆，小尺寸下就是一片叶子。
                for (int i = 0; i < LEAF_COUNT; i++) {
                    float y = (leafY[i] + leafVy[i] * t) % 1.0f;
                    float x = leafX[i] + (leafSway[i] / w)
                            * (float) Math.sin(leafFreq[i] * t * (float) (Math.PI * 2) + leafPhase[i]);
                    float px = x * w;
                    float py = y * h;
                    float a = leafRot0[i] + leafRot[i] * t;
                    float rx = leafSize[i];
                    float ry = leafSize[i] * 0.5f;
                    leafPaint.setColor(leafColor[i]);
                    leafPaint.setAlpha(200);
                    canvas.save();
                    canvas.translate(px, py);
                    canvas.rotate(a);
                    canvas.drawOval(-rx, -ry, rx, ry, leafPaint);
                    canvas.restore();
                }
                // 雨丝：斜着快速下落，落到底回到上面；半透明细线。
                rainPaint.setColor(0xFFBFD9FF);
                for (int i = 0; i < RAIN_COUNT; i++) {
                    float y = (rainY[i] + rainVy[i] * t) % 1.0f;
                    float px = rainX[i] * w;
                    float py = y * h;
                    float len = rainLen[i];
                    rainPaint.setAlpha((int) (rainAlpha[i] * 255));
                    canvas.drawLine(px, py, px - len * 0.18f, py + len, rainPaint);
                }
            } else if (theme == 1) {
                drawOcean(canvas, w, h, t);
            } else if (theme == 2) {
                drawBirds(canvas, w, h, t);
            } else if (theme == 3) {
                drawPond(canvas, w, h, t);
            } else if (theme == 4) {
                drawRipple(canvas, w, h, t);
            } else if (theme == 5) {
                drawSnow(canvas, w, h, t);
            } else if (theme == 6) {
                drawSunset(canvas, w, h, t);
            } else if (theme == 7) {
                drawStars(canvas, w, h, t);
            } else if (theme == 8) {
                drawBamboo(canvas, w, h, t);
            } else if (theme == 9) {
                drawGrass(canvas, w, h, t);
            } else {
                drawRipple(canvas, w, h, t);
            }
        }

        /** 海洋：气泡上浮 + 三条波浪线在底部起伏。 */
        private void drawOcean(Canvas canvas, int w, int h, float t) {
            for (int i = 0; i < BUBBLE_COUNT; i++) {
                float y = (bubY[i] - bubVy[i] * t) % 1.0f;
                if (y < 0) y += 1.0f;
                float x = bubX[i] + (bubSway[i] / w)
                        * (float) Math.sin(t * 0.8f + bubPhase[i]);
                bubblePaint.setAlpha(110);
                canvas.drawCircle(x * w, y * h, bubR[i], bubblePaint);
            }
            wavePaint.setColor(0xFF7FB3D5);
            wavePaint.setAlpha(90);
            for (int k = 0; k < 3; k++) {
                float baseY = h * (0.72f + k * 0.09f);
                float amp = (5 + k * 2) * density;
                drawSineWave(canvas, w, baseY, amp, 2f + k, t * 0.6f + k * 1.3f);
            }
        }

        /** 飞鸟暮空：鸟横飞（翅膀扇动）+ 云慢漂。 */
        private void drawBirds(Canvas canvas, int w, int h, float t) {
            cloudPaint.setColor(0xFFFFFFFF);
            for (int i = 0; i < CLOUD_COUNT; i++) {
                float x = (cloudX[i] + cloudSpeed[i] * t) % 1.15f;
                if (x > 1.1f) x -= 1.15f;
                float cx = x * w;
                float cy = cloudY[i] * h;
                float r = cloudR[i];
                cloudPaint.setAlpha(36);
                canvas.drawCircle(cx, cy, r, cloudPaint);
                canvas.drawCircle(cx + r * 0.8f, cy + r * 0.25f, r * 0.7f, cloudPaint);
                canvas.drawCircle(cx - r * 0.8f, cy + r * 0.25f, r * 0.7f, cloudPaint);
            }
            birdPaint.setAlpha(220);
            for (int i = 0; i < BIRD_COUNT; i++) {
                float x = (birdX[i] + birdSpeed[i] * t) % 1.15f;
                if (x > 1.1f) x -= 1.15f;
                float px = x * w;
                float py = birdY[i] * h;
                float s = birdSize[i];
                float flap = (float) Math.sin(birdFlap[i] * t * (float) (Math.PI * 2) + birdPhase[i]);
                float wing = s * (0.35f + 0.4f * flap);
                canvas.drawLine(px - s, py - wing, px, py, birdPaint);
                canvas.drawLine(px, py, px + s, py - wing, birdPaint);
            }
        }

        /** 荷塘：涟漪扩散 + 荷叶漂浮（前两片叶上各有一朵小荷花）。 */
        private void drawPond(Canvas canvas, int w, int h, float t) {
            drawRipples(canvas, w, h, t, 0xFF9FD8B4);
            for (int i = 0; i < LOTUS_COUNT; i++) {
                float x = lotX[i] + (lotSway[i] / w)
                        * (float) Math.sin(t * 0.4f + lotPhase[i]);
                float px = x * w;
                float py = lotY[i] * h;
                float r = lotR[i];
                lotusPaint.setColor(0xFF2D6A4F);
                lotusPaint.setAlpha(220);
                canvas.drawOval(px - r, py - r * 0.45f, px + r, py + r * 0.45f, lotusPaint);
                if (i < 2) {
                    flowerPaint.setColor(0xFFFF8FAB);
                    flowerPaint.setAlpha(230);
                    for (int k = 0; k < 5; k++) {
                        float ang = (float) (k * Math.PI * 2 / 5);
                        canvas.drawCircle(px + (float) Math.cos(ang) * r * 0.4f,
                                py - r * 0.5f + (float) Math.sin(ang) * r * 0.25f,
                                r * 0.22f, flowerPaint);
                    }
                    flowerPaint.setColor(0xFFFFD166);
                    canvas.drawCircle(px, py - r * 0.5f, r * 0.18f, flowerPaint);
                }
            }
        }

        /** 水波潋滟：几条微光正弦线闪烁 + 涟漪。 */
        private void drawRipple(Canvas canvas, int w, int h, float t) {
            wavePaint.setColor(0xFF8FD0E8);
            for (int k = 0; k < 5; k++) {
                float baseY = h * (0.2f + k * 0.15f);
                float amp = (4 + k) * density;
                float a = 50 + 40 * (float) Math.sin(t * 0.9f + k * 1.7f);
                wavePaint.setAlpha((int) a);
                drawSineWave(canvas, w, baseY, amp, 1.5f + k * 0.6f, t * 0.5f + k);
            }
            drawRipples(canvas, w, h, t, 0xFF8FD0E8);
        }

        /** 雪夜：雪花慢飘（下落 + 横向摇摆），白点半透明。 */
        private void drawSnow(Canvas canvas, int w, int h, float t) {
            for (int i = 0; i < SNOW_COUNT; i++) {
                float y = (snowY[i] + snowVy[i] * t) % 1.0f;
                float x = snowX[i] + (snowSway[i] / w)
                        * (float) Math.sin(t * 0.6f + snowPhase[i]);
                snowPaint.setAlpha(140 + (int) (60 * Math.sin(t + snowPhase[i])));
                canvas.drawCircle(x * w, y * h, snowR[i], snowPaint);
            }
        }

        /** 落日：低处一个落日圆盘（三层同心圆晕开）+ 底部两条暖色霞光正弦线。 */
        private void drawSunset(Canvas canvas, int w, int h, float t) {
            float cx = w * 0.5f;
            float cy = h * 0.62f;
            float r = Math.min(w, h) * 0.16f;
            // 金色辉光先铺一层（复用光斑的辉光图），再画三层圆盘。
            Paint gp = glowPaints[0];
            gp.setAlpha(70);
            tmpRect.set(cx - r * 2.2f, cy - r * 2.2f, cx + r * 2.2f, cy + r * 2.2f);
            canvas.drawBitmap(glowBitmap, null, tmpRect, gp);
            sunPaint.setColor(0xFFFF9E4F);
            sunPaint.setAlpha(60);
            canvas.drawCircle(cx, cy, r * 1.6f, sunPaint);
            sunPaint.setAlpha(140);
            canvas.drawCircle(cx, cy, r * 1.25f, sunPaint);
            sunPaint.setColor(0xFFFFD166);
            sunPaint.setAlpha(230);
            canvas.drawCircle(cx, cy, r, sunPaint);
            wavePaint.setColor(0xFFFFB37A);
            for (int k = 0; k < 2; k++) {
                float baseY = h * (0.78f + k * 0.08f);
                wavePaint.setAlpha(70 - k * 20);
                drawSineWave(canvas, w, baseY, 4 * density, 2f + k, t * 0.4f + k * 2f);
            }
        }

        /** 星空：星星闪烁（透明度正弦呼吸）+ 每 7 秒一颗流星斜划 1 秒。 */
        private void drawStars(Canvas canvas, int w, int h, float t) {
            for (int i = 0; i < STAR_COUNT; i++) {
                float a = 0.55f + 0.45f * (float) Math.sin(t * 1.5f + starPhase[i]);
                starPaint.setAlpha((int) (a * 255));
                canvas.drawCircle(starX[i] * w, starY[i] * h, starR[i], starPaint);
            }
            float cycle = t % 7f;
            if (cycle < 1f) {
                // 流星从右上往左下划，头亮尾淡，1 秒划完。
                float p = cycle; // 0~1
                float sx = w * (0.85f - p * 0.5f);
                float sy = h * (0.08f + p * 0.25f);
                float len = w * 0.09f;
                birdPaint.setColor(0xFFFFFFFF);
                birdPaint.setAlpha((int) ((1 - p) * 220));
                canvas.drawLine(sx, sy, sx + len, sy - len * 0.4f, birdPaint);
            }
        }

        /** 竹林：竹竿竖立（顶端随风摇摆）+ 顶端几片竹叶。 */
        private void drawBamboo(Canvas canvas, int w, int h, float t) {
            for (int i = 0; i < BAMBOO_COUNT; i++) {
                float bx = bamX[i] * w;
                float topY = h * (1f - bamH[i]);
                float sway = bamSway[i] * (float) Math.sin(t * 0.7f + bamPhase[i]);
                bambooPaint.setStrokeWidth(bamW[i]);
                bambooPaint.setAlpha(200);
                canvas.drawLine(bx, h, bx + sway, topY, bambooPaint);
                // 顶端两片叶：小椭圆，跟着顶端一起摆。
                leafPaint.setColor(0xFF7FB069);
                leafPaint.setAlpha(210);
                float lx = bx + sway;
                float ly = topY;
                float lr = 9 * density;
                canvas.save();
                canvas.translate(lx, ly);
                canvas.rotate(-35);
                canvas.drawOval(-lr, -lr * 0.4f, lr, lr * 0.4f, leafPaint);
                canvas.restore();
                canvas.save();
                canvas.translate(lx, ly + 8 * density);
                canvas.rotate(25);
                canvas.drawOval(-lr * 0.8f, -lr * 0.32f, lr * 0.8f, lr * 0.32f, leafPaint);
                canvas.restore();
            }
        }

        /** 草原：底部几条绿色正弦线起伏（草浪）+ 云慢漂（复用飞鸟的云）。 */
        private void drawGrass(Canvas canvas, int w, int h, float t) {
            cloudPaint.setColor(0xFFFFFFFF);
            for (int i = 0; i < CLOUD_COUNT; i++) {
                float x = (cloudX[i] + cloudSpeed[i] * t) % 1.15f;
                if (x > 1.1f) x -= 1.15f;
                float cx = x * w;
                float cy = cloudY[i] * h;
                float r = cloudR[i];
                cloudPaint.setAlpha(30);
                canvas.drawCircle(cx, cy, r, cloudPaint);
                canvas.drawCircle(cx + r * 0.8f, cy + r * 0.25f, r * 0.7f, cloudPaint);
                canvas.drawCircle(cx - r * 0.8f, cy + r * 0.25f, r * 0.7f, cloudPaint);
            }
            wavePaint.setColor(0xFF7FB069);
            for (int k = 0; k < 4; k++) {
                float baseY = h * (0.68f + k * 0.09f);
                float amp = (5 + k * 2) * density;
                wavePaint.setAlpha(90 - k * 12);
                drawSineWave(canvas, w, baseY, amp, 2f + k * 0.5f, t * 0.8f + k * 1.5f);
            }
        }

        /** 涟漪：从固定点扩散的圆环，扩到最大后回到原点、透明度渐隐。 */
        private void drawRipples(Canvas canvas, int w, int h, float t, int color) {
            ripplePaint.setColor(color);
            for (int i = 0; i < RIPPLE_COUNT; i++) {
                float progress = (t * ripSpeed[i] + ripPhase[i]) % 1.0f;
                float radius = progress * ripMaxR[i];
                ripplePaint.setAlpha((int) ((1 - progress) * 110));
                canvas.drawCircle(ripX[i] * w, ripY[i] * h, radius, ripplePaint);
            }
        }

        /** 一条横向正弦波线（波浪/水波用）。 */
        private void drawSineWave(Canvas canvas, int w, float baseY, float amp, float freq, float phase) {
            wavePath.reset();
            for (int x = 0; x <= w; x += 8) {
                float y = baseY + amp * (float) Math.sin((x / (float) w) * freq * (float) (Math.PI * 2) + phase);
                if (x == 0) wavePath.moveTo(x, y);
                else wavePath.lineTo(x, y);
            }
            canvas.drawPath(wavePath, wavePaint);
        }

        private void startAnim() {
            startMs = SystemClock.uptimeMillis();
            removeCallbacks(ticker);
            post(ticker);
        }

        private void stopAnim() {
            removeCallbacks(ticker);
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility == View.VISIBLE) startAnim();
            else stopAnim();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (getVisibility() == View.VISIBLE) startAnim();
        }

        @Override
        protected void onDetachedFromWindow() {
            stopAnim();
            super.onDetachedFromWindow();
        }
    }

    /** 下一集：同源下一集，没有就提示；切集走 playEpisode。 */
    private void playNext() {
        if (eps == null || eps.size() == 0) {
            if (!bgMode) Toast.makeText(this, "没有选集列表", Toast.LENGTH_SHORT).show();
            else SpiderLog.log("player-bg-next-fix1 no eps in bg, stop");
            return;
        }
        if (epIndex + 1 >= eps.size()) {
            if (!bgMode) {
                Toast.makeText(this, "已经是最后一集", Toast.LENGTH_SHORT).show();
            } else {
                SpiderLog.log("player-bg-next-fix1 last ep in bg, stop");
                updateBgNotification("已播完最后一集");
            }
            return;
        }
        SpiderLog.log("player-bg-next-fix1 playNext bgMode=" + bgMode
                + " from=" + epIndex + " to=" + (epIndex + 1));
        playEpisode(epIndex + 1);
    }

    /** 跳到指定集：和 playNext 同一条路（换集 → 重新取播放地址 → 播）。
     *  预取命中：要切的集正好是刚预取好的下一集，直接用缓存的地址，
     *  照常走 playCandidateUrl（直链直接播、parse==1 该嗅探还嗅探），秒播。 */
    private void playEpisode(int index) {
        if (resolving) return;
        if (eps == null || eps.size() == 0) {
            Toast.makeText(this, "没有选集列表", Toast.LENGTH_SHORT).show();
            return;
        }
        if (index < 0 || index >= eps.size()) {
            Toast.makeText(this, "没有这一集", Toast.LENGTH_SHORT).show();
            return;
        }
        if (index == epIndex && fileLoaded) {
            // 点的就是正在播的这集，不用重播
            return;
        }
        SpiderHelper.Episode ep = eps.get(index);
        if (ep == null || ep.url == null || ep.url.length() == 0) {
            Toast.makeText(this, "这一集没有地址", Toast.LENGTH_SHORT).show();
            return;
        }
        epName = ep.name == null ? "" : ep.name;
        epIndex = index;
        // fix58：换集了，中继失败标志清零（上一集的中继失败不影响这集）。
        relayBypass = false;
        updateTitle();
        renderEpsGrid();
        SpiderLog.log("native mpvplayer jump idx=" + index + " ep=" + epName);
        {
            duojuSwitchStartMs = System.currentTimeMillis();
            duojuResolveDoneMs = 0;
            duojuPrepareMs = 0;
        }
        if (bgMode) updateBgNotification("正在后台播放，点此回到播放");
        // ole-fix1: prefetched-hit path disabled; signed urls go
        // stale between prefetch and switch. Always fresh resolve.
        // duoju-switch-fix1: 多聚本地后端地址不会过期，预取命中直接用，
        // 省一次 playerContent 解析。
        if (prefetchedEpIndex == index
                && prefetchedPlayInfo != null
                && prefetchedPlayInfo.url != null
                && prefetchedPlayInfo.url.length() > 0
                && isLocalPlayUrl(prefetchedPlayInfo.url)) {
            // preload-general-fix1: 只本地/无签名地址复用预取;
            // 签名地址仍切集重解析, 防过期烧毁。
            SpiderHelper.PlayInfo info = prefetchedPlayInfo;
            prefetchedEpIndex = -1;
            prefetchedPlayInfo = null;
            duojuResolveDoneMs = System.currentTimeMillis();
            playHeaders = info.headers == null
                    ? new HashMap<String, String>() : info.headers;
            currentPlayFormat = info.format == null ? "" : info.format;
            epUrl = ep.url;
            lastPlayInfo = info;
            SpiderLog.log("switch-timing prefetched-hit site=" + siteKey + " ep=" + index);
            playCandidateUrl(info.url, info.parse);
            final int prefetchIdx2 = epIndex;
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (destroyed || isFinishing()
                            || epIndex != prefetchIdx2) return;
                    prefetchNextEpisode();
                    updateHeadWindow();
                }
            }, 0);
            return;
        }
        // 换到别的集了，旧的预取作废。
        prefetchedEpIndex = -1;
        prefetchedPlayInfo = null;
        resolveEpisode(ep.url, index);
    }

    // ---------------------------------------------------------------------------------------------
    // 失败 / 换播放器选择框（四个选项都是一组，标题和事后是否关本页不同）
    // ---------------------------------------------------------------------------------------------

    /** 失败时弹一次：内置播放 / 网页播放 / 外部播放器 / 知道了。选完关本页。 */
    private void showFailDialog(final String reason) {
        // player-bg-next-fix1：后台不能弹框（Activity 已 stopped，弹框
        // 会抛 BadToken 或卡住切集）。后台失败自动跳下一集，最多跳
        // 3 集；还不行就停并更新通知，回前台再处理。
        if (bgMode) {
            SpiderLog.log("player-bg-next-fix1 bg fail skip=" + bgSkipCount
                    + " reason=" + reason);
            hideSpinner();
            resolving = false;
            if (bgSkipCount < 3 && eps != null && epIndex + 1 < eps.size()) {
                bgSkipCount++;
                playEpisode(epIndex + 1);
            } else {
                updateBgNotification("后台播放失败，点此回到播放");
            }
            return;
        }
        hideSpinner();
        // fail-toast-fix1: 播不了只提示，不弹选择窗口
        SpiderLog.log("fail-toast-fix1 reason=" + reason);
        Toast.makeText(this, "不能播放", Toast.LENGTH_SHORT).show();
    }

    /**
     * 第 9 期 fix1：视频信息框（TVBox 式）。现场从 MPV 属性读：分辨率、
     * 编码、格式、帧率、硬解、音频编码、声道、采样率、码率、时长、链接。
     * 每个读数都走 prop()/propDouble()（自带 try/catch，读不到是 "?" 或 -1），
     * 弹框不暂停播放；信息按钮属于控制条，小窗时跟着控制条一起藏。
     */
    private void showVideoInfoDialog() {
        if (infoDialogShown || destroyed || isFinishing()) return;
        infoDialogShown = true;
        // playinfo-fix1：字段按当前引擎现取。以前全读 mpv 属性，Media3
        // 播放时 mpv 没加载，编码/格式/帧率/硬解/码率全是问号；现在
        // Media3 读 ExoPlayer 选中轨道的 Format，mpv 读 mpv 属性，
        // 取不到显示 — 不留问号。弹窗每次打开现取，切清晰度后自动更新。
        // playinfo-fix3：弹窗按实际引擎查，不加 fileLoaded 门控（轨道
        // 就绪比 STATE_READY 早）；标记与实况对不上时按另一引擎兜底
        // 读一次并打日志，不再标一个引擎查另一个引擎的空属性。
        boolean exo = exoEngineActive && exoPlayer != null;
        Format vFmt = selectedTrackFormat(C.TRACK_TYPE_VIDEO);
        Format aFmt = selectedTrackFormat(C.TRACK_TYPE_AUDIO);
        String mpvCodec = prop("video-codec");
        boolean mpvHas = mpvCodec != null && mpvCodec.length() > 0
                && !"?".equals(mpvCodec);
        if (exo && vFmt == null && aFmt == null && mpvHas) {
            SpiderLog.log("playinfo-fix3 marked media3 but tracks empty,"
                    + " fallback read mpv");
            exo = false;
        } else if (!exo && !mpvHas && (vFmt != null || aFmt != null)) {
            SpiderLog.log("playinfo-fix3 marked mpv but props empty,"
                    + " fallback read media3");
            exo = true;
        }
        SpiderLog.log("playinfo-fix3 actualEngine=" + (exo ? "media3" : "mpv")
                + " exoEngineActive=" + exoEngineActive
                + " fileLoaded=" + fileLoaded);
        if (!exo) {
            vFmt = null;
            aFmt = null;
        }
        String res = "\u2014";
        String vCodec = "\u2014";
        String container = "\u2014";
        String fpsStr = "\u2014";
        String hwdec = "\u2014";
        String aCodec = "\u2014";
        String channels = "\u2014";
        String sampleRate = "\u2014";
        String vBitrate = "\u2014";
        String aBitrate = "\u2014";
        String vBitrateSrc = "none";
        double dur = -1;
        if (exo) {
            if (vFmt != null) {
                if (vFmt.width > 0 && vFmt.height > 0) {
                    res = vFmt.width + " \u00d7 " + vFmt.height;
                }
                vCodec = friendlyCodec(vFmt.codecs, vFmt.sampleMimeType);
                container = friendlyContainer(vFmt.containerMimeType);
                if (vFmt.frameRate > 0) {
                    fpsStr = String.valueOf(Math.round(vFmt.frameRate * 100.0) / 100.0);
                }
                int br = formatBitrate(vFmt);
                if (br > 0) {
                    vBitrate = fmtBitrate(br);
                    vBitrateSrc = "format";
                }
            }
            if ("\u2014".equals(res) && videoW > 0 && videoH > 0) {
                res = videoW + " \u00d7 " + videoH;
            }
            if ("\u2014".equals(container)) {
                container = friendlyContainer(currentPlayFormat);
            }
            if ("\u2014".equals(container)) {
                container = friendlyContainer(manifestMimeType(
                        currentLoadUrl == null ? currentPlayUrl : currentLoadUrl));
            }
            hwdec = decoderKind(exoVideoDecoder);
            if (aFmt != null) {
                aCodec = friendlyCodec(aFmt.codecs, aFmt.sampleMimeType);
                if (aFmt.channelCount > 0) channels = String.valueOf(aFmt.channelCount);
                if (aFmt.sampleRate > 0) sampleRate = aFmt.sampleRate + " Hz";
                int br = formatBitrate(aFmt);
                if (br > 0) aBitrate = fmtBitrate(br);
            }
            try {
                long dms = exoPlayer.getDuration();
                if (dms > 0) dur = dms / 1000.0;
            } catch (Throwable ignored) {
            }
        } else {
            String w = prop("video-params/w");
            String h = prop("video-params/h");
            if (!"?".equals(w) && !"?".equals(h)) res = w + " \u00d7 " + h;
            if ("\u2014".equals(res) && videoW > 0 && videoH > 0) {
                res = videoW + " \u00d7 " + videoH;
            }
            vCodec = dashIfUnknown(friendlyCodec(prop("video-codec"), null));
            String fileFmt = prop("file-format");
            String pixFmt = prop("video-format");
            container = dashIfUnknown("?".equals(fileFmt) ? pixFmt
                    : ("?".equals(pixFmt) ? fileFmt : fileFmt + " (" + pixFmt + ")"));
            double fps = propDouble("container-fps");
            if (fps < 0) fps = propDouble("estimated-vf-fps");
            if (fps >= 0) fpsStr = String.valueOf(Math.round(fps * 100.0) / 100.0);
            String hw = prop("hwdec-current");
            if (!"?".equals(hw)) {
                hwdec = ("no".equals(hw) || hw.length() == 0)
                        ? "\u8f6f\u89e3" : "\u786c\u89e3 (" + hw + ")";
            }
            aCodec = dashIfUnknown(friendlyCodec(prop("audio-codec"), null));
            channels = dashIfUnknown(prop("audio-params/channel-count"));
            String sr = prop("audio-params/samplerate");
            if (!"?".equals(sr)) sampleRate = sr + " Hz";
            double vbr = propDouble("video-bitrate");
            if (vbr >= 0) {
                vBitrate = fmtBitrate(vbr);
                vBitrateSrc = "mpv";
            }
            double abr = propDouble("audio-bitrate");
            if (abr >= 0) aBitrate = fmtBitrate(abr);
            dur = propDouble("duration");
            if (dur < 0) dur = propDouble("length");
            // playinfo-fix2：track-list 兜底。DASH 清单落文件给 mpv 时
            // video-codec/audio-params 等属性偶有读不到，选中轨道的
            // codec/demux-* 字段补上；原始属性打日志判别。
            String trackJson = prop("track-list");
            try {
                if (trackJson != null && !"?".equals(trackJson)) {
                    JSONArray arr = new JSONArray(trackJson);
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null || !o.optBoolean("selected")) continue;
                        String type = o.optString("type");
                        String codec = o.optString("codec");
                        double demuxBr = o.optDouble("demux-bitrate", -1);
                        if ("video".equals(type)) {
                            if ("\u2014".equals(vCodec) && codec.length() > 0) {
                                vCodec = friendlyCodec(codec, null);
                            }
                            if ("\u2014".equals(res)) {
                                int dw = o.optInt("demux-w", 0);
                                int dh = o.optInt("demux-h", 0);
                                if (dw > 0 && dh > 0) res = dw + " \u00d7 " + dh;
                            }
                            if ("\u2014".equals(fpsStr)) {
                                double dfps = o.optDouble("demux-fps", -1);
                                if (dfps > 0) {
                                    fpsStr = String.valueOf(
                                            Math.round(dfps * 100.0) / 100.0);
                                }
                            }
                            if ("\u2014".equals(vBitrate) && demuxBr > 0) {
                                vBitrate = fmtBitrate(demuxBr);
                                vBitrateSrc = "track-list";
                            }
                        } else if ("audio".equals(type)) {
                            if ("\u2014".equals(aCodec) && codec.length() > 0) {
                                aCodec = friendlyCodec(codec, null);
                            }
                            if ("\u2014".equals(channels)) {
                                int ch = o.optInt("demux-channel-count", 0);
                                if (ch > 0) channels = String.valueOf(ch);
                            }
                            if ("\u2014".equals(sampleRate)) {
                                int sr2 = o.optInt("demux-samplerate", 0);
                                if (sr2 > 0) sampleRate = sr2 + " Hz";
                            }
                            if ("\u2014".equals(aBitrate) && demuxBr > 0) {
                                aBitrate = fmtBitrate(demuxBr);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            SpiderLog.log("playinfo-fix2 engine=mpv raw vcodec=" + prop("video-codec")
                    + " acodec=" + prop("audio-codec")
                    + " fileFormat=" + prop("file-format")
                    + " hwdec=" + prop("hwdec-current")
                    + " fps=" + prop("container-fps")
                    + " vbr=" + prop("video-bitrate")
                    + " abr=" + prop("audio-bitrate")
                    + " dur=" + prop("duration")
                    + " trackListLen=" + (trackJson == null ? -1 : trackJson.length()));
        }
        if (dur < 0 && lastDuration > 0) dur = lastDuration;
        String durStr = dur < 0 ? "\u2014" : (dur == 0 ? "\u76f4\u64ad" : fmtTime(dur));
        SpiderLog.log("playinfo-fix1 engine=" + (exo ? "media3" : "mpv")
                + " vCodec=" + vCodec + " container=" + container
                + " vBitrate=" + vBitrate + " src=" + vBitrateSrc
                + " hwdec=" + hwdec);
        final String fullUrl = currentPlayUrl == null ? "" : currentPlayUrl;
        String url = fullUrl;
        if (url.length() > 300) url = url.substring(0, 300) + "\u2026";
        StringBuilder sb = new StringBuilder();
        sb.append("\u6807\u9898\uff1a").append(title.length() > 0 ? title : "\u2014").append("\n");
        sb.append("\u5267\u96c6\uff1a").append(epName.length() > 0 ? epName : "\u2014").append("\n");
        sb.append("\u7ad9\u70b9\uff1a").append(siteName.length() > 0 ? siteName : (siteKey.length() > 0 ? siteKey : "\u2014")).append("\n"); // source-name-fix1
        sb.append("\u7ebf\u8def\uff1a").append(flag.length() > 0 ? flag : "\u2014").append("\n");
        sb.append("\u64ad\u653e\u65b9\u5f0f\uff1a").append(sniffed ? "\u55c5\u63a2" : "\u76f4\u94fe").append("\n");
        sb.append("\u64ad\u653e\u5668\uff1a").append(exo ? "Media3" : "mpv").append("\n");
        sb.append("\u5206\u8fa8\u7387\uff1a").append(res).append("\n");
        sb.append("\u89c6\u9891\u7f16\u7801\uff1a").append(vCodec).append("\n");
        sb.append("\u89c6\u9891\u683c\u5f0f\uff1a").append(container).append("\n");
        sb.append("\u5e27\u7387\uff1a").append(fpsStr).append("\n");
        sb.append("\u786c\u89e3\uff1a").append(hwdec).append("\n");
        sb.append("\u97f3\u9891\u7f16\u7801\uff1a").append(aCodec).append("\n");
        sb.append("\u58f0\u9053\uff1a").append(channels).append("\n");
        sb.append("\u91c7\u6837\u7387\uff1a").append(sampleRate).append("\n");
        sb.append("\u89c6\u9891\u7801\u7387\uff1a").append(vBitrate).append("\n");
        sb.append("\u97f3\u9891\u7801\u7387\uff1a").append(aBitrate).append("\n");
        sb.append("\u65f6\u957f\uff1a").append(durStr).append("\n");
        // 播放头：直链和嗅探都走 playHeaders；敏感头（Cookie 等）打码
        // 显示，只露键名和长度，复制全部同样打码。
        sb.append("\u64ad\u653e\u5934\uff1a");
        if (playHeaders == null || playHeaders.isEmpty()) {
            sb.append("\u65e0\n");
        } else {
            sb.append("\n");
            for (Map.Entry<String, String> e : playHeaders.entrySet()) {
                sb.append("  ").append(e.getKey()).append(": ")
                        .append(maskHeaderValue(e.getKey(), e.getValue())).append("\n");
            }
        }
        // 中继时实际交给播放器的地址跟源地址不一样，单独列出来。
        if (relayActive && currentLoadUrl != null && currentLoadUrl.length() > 0
                && !currentLoadUrl.equals(fullUrl)) {
            sb.append("\u52a0\u8f7d\u5730\u5740\uff1a").append(currentLoadUrl).append("\n");
        }
        sb.append("\u94fe\u63a5\uff1a").append(url.length() == 0 ? "\u2014" : url);
        final String infoText = sb.toString();
        SpiderLog.log("native mpvplayer info dialog");
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("视频信息");
        b.setMessage(infoText);
        b.setPositiveButton("知道了", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                // 只关框，不动播放。
            }
        });
        // 复制完整链接（显示截断到 300 字，复制的是完整地址）。
        b.setNeutralButton("复制链接", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                copyTextToClipboard("播放链接", fullUrl);
            }
        });
        // 复制整份信息（标题/剧集/头/链接全带上）。
        b.setNegativeButton("复制全部", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                copyTextToClipboard("视频信息", infoText);
            }
        });
        b.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                infoDialogShown = false;
            }
        });
        try {
            b.show();
        } catch (Throwable e) {
            infoDialogShown = false;
            SpiderLog.log("native mpvplayer fail info dialog show " + e);
        }
    }


    /** playinfo-fix1：ExoPlayer 当前选中轨道的 Format，取不到 null。 */
    private Format selectedTrackFormat(int type) {
        try {
            if (exoPlayer == null) return null;
            for (Tracks.Group g : exoPlayer.getCurrentTracks().getGroups()) {
                if (g.getType() != type || !g.isSelected()) continue;
                for (int i = 0; i < g.length; i++) {
                    if (g.isTrackSelected(i)) return g.getTrackFormat(i);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** playinfo-fix1：Format 码率，bitrate/average/peak 依次取，都没有 -1。 */
    private static int formatBitrate(Format f) {
        if (f == null) return -1;
        if (f.bitrate > 0) return f.bitrate;
        if (f.averageBitrate > 0) return f.averageBitrate;
        if (f.peakBitrate > 0) return f.peakBitrate;
        return -1;
    }

    /** playinfo-fix1：编码友好名（avc1→H.264 等），认不出回原值，空回 —。 */
    private static String friendlyCodec(String codecs, String sampleMimeType) {
        String c = codecs == null ? "" : codecs.trim().toLowerCase(Locale.US);
        if (c.length() == 0 || "?".equals(c)) {
            c = sampleMimeType == null ? "" : sampleMimeType.trim().toLowerCase(Locale.US);
        }
        if (c.length() == 0 || "?".equals(c)) return "\u2014";
        if (c.startsWith("avc") || c.contains("/avc")) return "H.264";
        if (c.startsWith("hev") || c.startsWith("hvc") || c.contains("hevc")) return "H.265/HEVC";
        if (c.startsWith("av01") || c.contains("av01")) return "AV1";
        if (c.startsWith("vp09") || c.contains("vp9")) return "VP9";
        if (c.startsWith("vp8")) return "VP8";
        if (c.startsWith("mp4a") || c.contains("/mp4a") || c.contains("aac")) return "AAC";
        if (c.contains("opus")) return "Opus";
        if (c.contains("flac")) return "FLAC";
        if (c.contains("mpeg") && c.contains("audio")) return "MP3";
        if (c.startsWith("ac-3") || c.contains("/ac3")) return "AC-3";
        if (c.startsWith("ec-3") || c.contains("/eac3")) return "E-AC-3";
        if (c.contains("vorbis")) return "Vorbis";
        String orig = codecs == null || codecs.trim().length() == 0
                ? sampleMimeType : codecs;
        return orig == null ? "\u2014" : orig.trim();
    }

    /** playinfo-fix1：容器友好名（dash→DASH、mpegurl→HLS 等），空回 —。 */
    private static String friendlyContainer(String mime) {
        if (mime == null) return "\u2014";
        String m = mime.trim().toLowerCase(Locale.US);
        if (m.length() == 0 || "?".equals(m)) return "\u2014";
        if (m.contains("dash")) return "DASH";
        if (m.contains("mpegurl") || m.contains("m3u8")) return "HLS";
        if (m.contains("matroska")) return "MKV";
        if (m.contains("webm")) return "WebM";
        if (m.contains("flv")) return "FLV";
        if (m.contains("mp4")) return "MP4";
        if (m.contains("mpeg")) return "MPEG";
        return mime.trim();
    }

    /** playinfo-fix1：解码器名判硬解/软解，空回 —。 */
    private static String decoderKind(String decoder) {
        if (decoder == null || decoder.trim().length() == 0) return "\u2014";
        String d = decoder.trim();
        String low = d.toLowerCase(Locale.US);
        boolean soft = low.contains("google") || low.contains("ffmpeg")
                || low.contains("software") || low.startsWith("omx.google")
                || low.contains("c2.android");
        return (soft ? "\u8f6f\u89e3 (" : "\u786c\u89e3 (") + d + ")";
    }

    /** playinfo-fix1：mpv prop 的 "?" 转 —。 */
    private static String dashIfUnknown(String v) {
        return v == null || "?".equals(v) || v.trim().length() == 0 ? "\u2014" : v;
    }

    /** playinfo-fix1：敏感播放头打码，只露键名和长度。 */
    private static String maskHeaderValue(String key, String value) {
        if (value == null) return "";
        String k = key == null ? "" : key.toLowerCase(Locale.US);
        if (k.contains("cookie") || k.contains("authorization")
                || k.contains("token") || k.contains("auth")) {
            return "\u2022\u2022\u2022\u2022 (\u5df2\u6253\u7801, \u957f\u5ea6 "
                    + value.length() + ")";
        }
        return value;
    }

    /** 复制文本到剪贴板（链接/整份信息共用），复制完 Toast 提示。 */
    private void copyTextToClipboard(String label, String text) {
        try {
            if (text == null || text.length() == 0) {
                Toast.makeText(this, "没有可复制的内容", Toast.LENGTH_SHORT).show();
                return;
            }
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text));
            Toast.makeText(this, "已复制" + label, Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            Toast.makeText(this, "复制失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 码率（bps）→ kbps/Mbps 友好显示，读不到显示 —。 */
    private static String fmtBitrate(double bps) {
        if (bps < 0 || Double.isNaN(bps) || bps == 0) return "\u2014";
        if (bps >= 1000000) {
            return (Math.round(bps / 10000.0) / 100.0) + " Mbps";
        }
        return Math.round(bps / 1000.0) + " kbps";
    }

    // ---------------------------------------------------------------------------------------------
    // 第 10 期：⚙ 设置弹窗（清晰度 / 声道 / 倍速 / 下一集 / 查看信息 / 换播放器 / 后台播放）
    // ---------------------------------------------------------------------------------------------

    /** MPV 里的一条音轨（track-list 里 type=audio 的项）。 */
    private static class AudioTrack {
        int id;
        String label;
    }

    /** ⚙ 设置弹窗：每次点开时动态生成条目（带当前值）；不暂停播放。 */

    // fongmi-panel-fix1: 原始 TVBox 式播放设置面板（分组按钮）。
    private void showFongmiPanel() {
        try {
            ScrollView sv = new ScrollView(this);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(16), dp(10), dp(16), dp(14));
            android.graphics.drawable.GradientDrawable sheet =
                    new android.graphics.drawable.GradientDrawable();
            sheet.setColor(0xFFF7F7FA);
            sheet.setCornerRadii(new float[]{dp(24), dp(24), dp(24), dp(24), 0, 0, 0, 0});
            col.setBackground(sheet);
            sv.addView(col);
            final AlertDialog[] dlg = new AlertDialog[1];
            // 倍速
            addPanelGroup(col, "倍速");
            final TextView speedVal = new TextView(this);
            speedVal.setText(SPEED_LABELS[speedIdx]);
            speedVal.setTextColor(0xFF1E88E5);
            speedVal.setTextSize(13);
            col.addView(speedVal);
            android.widget.SeekBar speedBar = new android.widget.SeekBar(this);
            speedBar.setMax(SPEED_LABELS.length - 1);
            speedBar.setProgress(speedIdx);
            speedBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(android.widget.SeekBar bar,
                        int progress, boolean fromUser) {
                    speedVal.setText(SPEED_LABELS[progress]);
                    if (fromUser) setSpeed(progress);
                }
                @Override public void onStartTrackingTouch(android.widget.SeekBar bar) {}
                @Override public void onStopTrackingTouch(android.widget.SeekBar bar) {}
            });
            col.addView(speedBar);
            // 缩放
            addPanelGroup(col, "缩放");
            LinearLayout scaleRow = panelRow(col);
            String[] scales = {"原始", "16:9", "4:3", "填充", "裁剪"};
            for (int i = 0; i < scales.length; i++) {
                final int m = i;
                addChip(scaleRow, scales[i], i == scaleMode, new View.OnClickListener() {
                    @Override public void onClick(View v) { applyScaleMode(m); dlg[0].dismiss(); }
                });
            }
            // 播放（照原图：EXO 点了切换 mpv/Media3）
            addPanelGroup(col, "播放");
            LinearLayout playRow = panelRow(col);
            addChip(playRow, "EXO", isExoActive(), new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); switchEngine(); }
            });
            addChip(playRow, "硬解", false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        if (mpv != null) mpv.command(new String[]{"cycle", "hwdec"});
                    } catch (Throwable ignored) {}
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            "硬解已切换", Toast.LENGTH_SHORT).show();
                    dlg[0].dismiss();
                }
            });
            int introSec = getSharedPreferences("spider_ui", MODE_PRIVATE)
                    .getInt("skip_intro_" + siteKey, 0);
            int outroSec = getSharedPreferences("spider_ui", MODE_PRIVATE)
                    .getInt("skip_outro_" + siteKey, 0);
            addChip(playRow, introSec > 0 ? fmtTime(introSec) : "片头", introSec > 0, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); markSkipPoint(true); }
            });
            addChip(playRow, outroSec > 0 ? fmtTime(outroSec) : "片尾", outroSec > 0, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); markSkipPoint(false); }
            });
            // 轨道
            addPanelGroup(col, "轨道");
            LinearLayout trackRow = panelRow(col);
            addChip(trackRow, "字幕", false, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); showSubtitleDialog(); }
            });
            addChip(trackRow, "音轨", false, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); showAudioDialog(); }
            });
            addChip(trackRow, "视轨", false, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); showQualityDialog(); }
            });
            // 屏显
            addPanelGroup(col, "屏显");
            LinearLayout osdRow = panelRow(col);
            addChip(osdRow, "时间", false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            new java.text.SimpleDateFormat("HH:mm")
                                    .format(new java.util.Date()),
                            Toast.LENGTH_SHORT).show();
                    dlg[0].dismiss();
                }
            });
            addChip(osdRow, "网速", false, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); showVideoInfoDialog(); }
            });
            addChip(osdRow, "进度", bottomBar != null && bottomBar.getVisibility() == View.VISIBLE,
                    new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (bottomBar != null) bottomBar.setVisibility(
                            bottomBar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                    dlg[0].dismiss();
                }
            });
            addChip(osdRow, "迷你", false, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); enterPip(); }
            });
            addChip(osdRow, "标题", topBar != null && topBar.getVisibility() == View.VISIBLE,
                    new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (topBar != null) topBar.setVisibility(
                            topBar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                    dlg[0].dismiss();
                }
            });
            // 其它
            addPanelGroup(col, "其它");
            LinearLayout otherRow = panelRow(col);
            addChip(otherRow, "弹幕", false, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            "暂无弹幕源", Toast.LENGTH_SHORT).show();
                    dlg[0].dismiss();
                }
            });
            addChip(otherRow, "循环", loopPlay, new View.OnClickListener() {
                @Override public void onClick(View v) { setLoopPlay(!loopPlay); dlg[0].dismiss(); }
            });
            addChip(otherRow, "定时", sleepMinutes > 0, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); showSleepDialog(); }
            });
            // bg-info-fix1: 后台播放 + 播放头/链接快捷入口
            addChip(otherRow, "后台", bgMode, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); startBackground(); }
            });
            addChip(otherRow, "信息", false, new View.OnClickListener() {
                @Override public void onClick(View v) { dlg[0].dismiss(); showVideoInfoDialog(); }
            });
            addChip(otherRow, "实时字幕", sttEnabled, new View.OnClickListener() {
                @Override public void onClick(View v) { setSttEnabled(!sttEnabled); dlg[0].dismiss(); }
            });
            if (isAudioOnly()) {
                addPanelGroup(col, "音频");
                LinearLayout audioRow = panelRow(col);
                addChip(audioRow, "音乐播放器", false, new View.OnClickListener() {
                    @Override public void onClick(View v) { dlg[0].dismiss(); enterMusicPlayer(); }
                });
                addChip(audioRow, "语音转文字" + (sttEnabled ? "开" : "关"), sttEnabled,
                        new View.OnClickListener() {
                    @Override public void onClick(View v) { setSttEnabled(!sttEnabled); dlg[0].dismiss(); }
                });
                addChip(audioRow, "AI纠错" + (sttAiEnabled ? "开" : "关"), sttAiEnabled,
                        new View.OnClickListener() {
                    @Override public void onClick(View v) { setSttAiEnabled(!sttAiEnabled); dlg[0].dismiss(); }
                });
                addChip(audioRow, "轮换意境" + (moodRotateAll ? "开" : "关"), moodRotateAll,
                        new View.OnClickListener() {
                    @Override public void onClick(View v) { setMoodRotateAll(!moodRotateAll); dlg[0].dismiss(); }
                });
            }
            AlertDialog.Builder b = new AlertDialog.Builder(this);
            b.setView(sv);
            b.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override public void onDismiss(DialogInterface d) { settingsShown = false; }
            });
            dlg[0] = b.show();
            // fongmi-panel-sheet-fix1: 底部全宽窗体，照原始截图贴底弹出。
            try {
                android.view.Window win = dlg[0].getWindow();
                if (win != null) {
                    win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
                    android.view.WindowManager.LayoutParams lp = win.getAttributes();
                    lp.width = android.view.WindowManager.LayoutParams.MATCH_PARENT;
                    lp.height = android.view.WindowManager.LayoutParams.WRAP_CONTENT;
                    lp.gravity = Gravity.BOTTOM;
                    win.setAttributes(lp);
                }
            } catch (Throwable ignored) {}
        } catch (Throwable e) {
            settingsShown = false;
            SpiderLog.log("fongmi-panel-fix1 fail " + e);
        }
    }

    private void addPanelGroup(LinearLayout col, String title) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(16);
        t.setTextColor(0xFF111111);
        t.setPadding(0, dp(10), 0, dp(6));
        col.addView(t);
    }

    private LinearLayout panelRow(LinearLayout col) {
        android.widget.HorizontalScrollView hsv =
                new android.widget.HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(row);
        col.addView(hsv);
        return row;
    }

    private void addChip(LinearLayout row, String text, boolean on,
                         View.OnClickListener click) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextSize(13);
        btn.setTextColor(on ? 0xFF1E88E5 : 0xFF222222);
        android.graphics.drawable.GradientDrawable chipBg =
                new android.graphics.drawable.GradientDrawable();
        chipBg.setColor(0xFFFFFFFF);
        chipBg.setCornerRadius(dp(12));
        chipBg.setStroke(dp(1), on ? 0xFF1E88E5 : 0xFF9E9E9E);
        btn.setBackground(chipBg);
        btn.setPadding(0, 0, 0, 0);
        btn.setMinHeight(0);
        btn.setMinWidth(0);
        btn.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(72), dp(38));
        lp.setMargins(0, 0, dp(10), dp(4));
        btn.setLayoutParams(lp);
        btn.setOnClickListener(click);
        row.addView(btn);
    }

    private void seekToSec(double sec) {
        try {
            if (isExoActive() && exoPlayer != null) {
                exoPlayer.seekTo((long) (sec * 1000));
            } else if (mpv != null) {
                mpv.command(new String[]{"seek", String.valueOf(sec), "absolute"});
            }
        } catch (Throwable ignored) {}
    }


    private void loadSubsOverlay(final String url) {
        synchronized (subsCueTimes) { subsCueTimes.clear(); subsCueTexts.clear(); }
        if (subsOverlayView != null) subsOverlayView.setVisibility(View.GONE);
        handler.removeCallbacks(subsTick);
        if (url == null || !url.startsWith("http")) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                            new java.net.URL(url).openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(15000);
                    java.io.BufferedReader br = new java.io.BufferedReader(
                            new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line).append("\n");
                    br.close();
                    parseSubsCues(sb.toString());
                    SpiderLog.log("subs-overlay-fix1 cues=" + subsCueTexts.size());
                    handler.post(subsTick);
                } catch (Throwable e) {
                    SpiderLog.log("subs-overlay-fix1 fail " + e);
                }
            }
        }).start();
    }

    private void parseSubsCues(String text) {
        java.util.regex.Pattern pat = java.util.regex.Pattern.compile(
                "(\\d+):(\\d+):(\\d+)[.,](\\d+)\\s*-->\\s*(\\d+):(\\d+):(\\d+)[.,](\\d+)");
        String[] blocks = text.split("\n\n+");
        synchronized (subsCueTimes) {
            subsCueTimes.clear(); subsCueTexts.clear();
            for (String block : blocks) {
                java.util.regex.Matcher m = pat.matcher(block);
                if (!m.find()) continue;
                long start = cueMs(m, 1);
                long end = cueMs(m, 5);
                String body = block.substring(m.end()).trim()
                        .replaceAll("<[^>]+>", "").trim();
                if (body.length() == 0) continue;
                subsCueTimes.add(new long[]{start, end});
                subsCueTexts.add(body);
            }
        }
    }

    private static long cueMs(java.util.regex.Matcher m, int g) {
        return ((Long.parseLong(m.group(g)) * 60
                + Long.parseLong(m.group(g + 1))) * 60
                + Long.parseLong(m.group(g + 2))) * 1000
                + Long.parseLong((m.group(g + 3) + "000").substring(0, 3));
    }

    private void updateSubsOverlay() {
        if (subsOverlayView == null || !subsOverlayOn) return;
        long pos = sttCurrentPosMs();
        String found = null;
        synchronized (subsCueTimes) {
            for (int i = 0; i < subsCueTimes.size(); i++) {
                long[] t = subsCueTimes.get(i);
                if (pos >= t[0] && pos <= t[1]) { found = subsCueTexts.get(i); break; }
                if (t[0] > pos) break;
            }
        }
        if (found == null) {
            subsOverlayView.setVisibility(View.GONE);
        } else {
            subsOverlayView.setText(found);
            subsOverlayView.setVisibility(View.VISIBLE);
        }
    }


    private float subsTextSize() {
        return getSharedPreferences("wm_subs", MODE_PRIVATE)
                .getFloat("size", 14f);
    }

    private int subsBottomDp() {
        return getSharedPreferences("wm_subs", MODE_PRIVATE)
                .getInt("bottom", 6);
    }

    private void applySubsStyle() {
        if (subsOverlayView == null) return;
        subsOverlayView.setTextSize(subsTextSize());
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams)
                subsOverlayView.getLayoutParams();
        lp.bottomMargin = (int) (subsBottomDp()
                * getResources().getDisplayMetrics().density);
        subsOverlayView.setLayoutParams(lp);
    }

    private void showSubsSizeDialog() {
        final android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(24);
        bar.setProgress((int) (subsTextSize() - 10));
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int v, boolean u) {
                getSharedPreferences("wm_subs", MODE_PRIVATE).edit()
                        .putFloat("size", 10 + v).apply();
                applySubsStyle();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) {}
        });
        new AlertDialog.Builder(this).setTitle("字幕大小")
                .setView(bar).setPositiveButton("确定", null).show();
    }

    private void showSubsPosDialog() {
        final android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(200);
        bar.setProgress(subsBottomDp());
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int v, boolean u) {
                getSharedPreferences("wm_subs", MODE_PRIVATE).edit()
                        .putInt("bottom", v).apply();
                applySubsStyle();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) {}
        });
        new AlertDialog.Builder(this).setTitle("字幕位置（离底）")
                .setView(bar).setPositiveButton("确定", null).show();
    }

    private void showSubtitleDialog() {
        // subs-picker-fix1: 列出 play JSON 的全部字幕，自己选
        final java.util.ArrayList<String> names = new java.util.ArrayList<String>();
        names.add("显示字幕");
        names.add("隐藏字幕");
        names.add("字幕大小");
        names.add("字幕位置");
        for (int i = 0; i < currentSubsNames.size(); i++) {
            String mark = currentSubsUrls.get(i).equals(currentSubsUrl) ? "● " : "";
            names.add(mark + currentSubsNames.get(i));
        }
        new AlertDialog.Builder(this).setTitle("字幕")
                .setItems(names.toArray(new String[0]),
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 2) { showSubsSizeDialog(); return; }
                        if (which == 3) { showSubsPosDialog(); return; }
                        if (which >= 4) {
                            int idx = which - 4;
                            currentSubsUrl = currentSubsUrls.get(idx);
                            subsOverlayOn = true;
                            loadSubsOverlay(currentSubsUrl);
                            SpiderLog.log("subs-picker-fix1 pick="
                                    + currentSubsNames.get(idx));
                            Toast.makeText(SpiderMpvPlayerActivity.this,
                                    "字幕：" + currentSubsNames.get(idx),
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        boolean show = which == 0;
                        subsOverlayOn = show;
                        if (!show && subsOverlayView != null) {
                            subsOverlayView.setVisibility(View.GONE);
                        }
                        try {
                            if (mpv != null) mpv.command(new String[]{
                                    "set", "sub-visibility", show ? "yes" : "no"});
                        } catch (Throwable ignored) {}
                        try {
                            if (exoPlayer != null) {
                                exoPlayer.setTrackSelectionParameters(
                                        exoPlayer.getTrackSelectionParameters()
                                                .buildUpon()
                                                .setTrackTypeDisabled(
                                                        androidx.media3.common.C.TRACK_TYPE_TEXT,
                                                        !show)
                                                .build());
                            }
                        } catch (Throwable ignored) {}
                    }
                }).show();
    }

    private void applyScaleMode(int mode) {
        scaleMode = mode;
        try {
            if (exoPlayerView != null) {
                int rm = mode == 3 ? androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                        : mode == 4 ? androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        : androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT;
                exoPlayerView.setResizeMode(rm);
            }
        } catch (Throwable ignored) {}
        try {
            if (mpv != null) {
                String aspect = mode == 1 ? "16:9" : mode == 2 ? "4:3" : "-1";
                mpv.command(new String[]{"set", "video-aspect-override", aspect});
                mpv.command(new String[]{"set", "panscan", mode == 4 ? "1.0" : "0.0"});
            }
        } catch (Throwable ignored) {}
        Toast.makeText(this, "缩放已切换", Toast.LENGTH_SHORT).show();
    }

    private void setLoopPlay(boolean on) {
        loopPlay = on;
        try {
            if (exoPlayer != null) exoPlayer.setRepeatMode(
                    on ? androidx.media3.common.Player.REPEAT_MODE_ONE
                       : androidx.media3.common.Player.REPEAT_MODE_OFF);
        } catch (Throwable ignored) {}
        try {
            if (mpv != null) mpv.command(new String[]{"set", "loop-file", on ? "inf" : "no"});
        } catch (Throwable ignored) {}
        Toast.makeText(this, "循环" + (on ? "开" : "关"), Toast.LENGTH_SHORT).show();
    }

    private void showSleepDialog() {
        final String[] names = {"关闭", "15分钟", "30分钟", "45分钟", "60分钟", "90分钟"};
        final int[] mins = {0, 15, 30, 45, 60, 90};
        new AlertDialog.Builder(this).setTitle("定时关闭")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        sleepMinutes = mins[which];
                        if (sleepRunnable != null) handler.removeCallbacks(sleepRunnable);
                        if (sleepMinutes > 0) {
                            sleepRunnable = new Runnable() {
                                @Override public void run() {
                                    try {
                                        if (exoPlayer != null) exoPlayer.pause();
                                    } catch (Throwable ignored) {}
                                    try {
                                        if (mpv != null) mpv.setPropertyBoolean("pause", true);
                                    } catch (Throwable ignored) {}
                                    paused = true;
                                }
                            };
                            handler.postDelayed(sleepRunnable, sleepMinutes * 60L * 1000L);
                        }
                        Toast.makeText(SpiderMpvPlayerActivity.this,
                                sleepMinutes > 0 ? sleepMinutes + "分钟后暂停" : "定时已关闭",
                                Toast.LENGTH_SHORT).show();
                    }
                }).show();
    }

    // skip-mark-fix1: 片头/片尾点一下把当前位置定为跳过点，
    // 下一集自动按这个位置起播/结束。
    private void markSkipPoint(boolean intro) {
        double pos;
        double dur;
        if (isExoActive() && exoPlayer != null) {
            pos = exoPlayer.getCurrentPosition() / 1000.0;
            long durMs = exoPlayer.getDuration();
            dur = durMs == C.TIME_UNSET ? -1 : durMs / 1000.0;
        } else if (mpv != null) {
            pos = propDouble("time-pos");
            dur = propDouble("duration");
        } else {
            return;
        }
        if (intro) {
            int sec = (int) Math.max(0, pos);
            getSharedPreferences("spider_ui", MODE_PRIVATE).edit()
                    .putInt("skip_intro_" + siteKey, sec).apply();
            Toast.makeText(this, "片头定在 " + fmtTime(sec)
                    + "，下一集自动跳过", Toast.LENGTH_SHORT).show();
        } else {
            if (dur <= 0) {
                Toast.makeText(this, "直播没有片尾", Toast.LENGTH_SHORT).show();
                return;
            }
            int sec = (int) Math.max(0, dur - pos);
            getSharedPreferences("spider_ui", MODE_PRIVATE).edit()
                    .putInt("skip_outro_" + siteKey, sec).apply();
            Toast.makeText(this, "片尾定在结束前 " + fmtTime(sec)
                    + "，下一集自动结束", Toast.LENGTH_SHORT).show();
        }
    }

    private void showSettingsDialog() {
        if (settingsShown || destroyed || isFinishing()) return;
        settingsShown = true;
        showFongmiPanel();
        if (true) return;
        String quality = "仅一个";
        java.util.ArrayList<Integer> exoHeights = exoVideoHeights();
        if (exoHeights.size() > 1) {
            int cur = SpiderPlayerPrefs.recalledQualityHeight(this);
            quality = (cur > 0 && exoHeights.contains(cur) ? cur
                    : (videoH > 0 ? videoH : exoHeights.get(0))) + "P";
        } else if (qualityLines != null && qualityLines.size() > 1) {
            SpiderHelper.PlayLine ln = (qualityIdx >= 0 && qualityIdx < qualityLines.size())
                    ? qualityLines.get(qualityIdx) : null;
            quality = (ln != null && ln.label != null && ln.label.length() > 0) ? ln.label : "多音质";
        } else if (sources != null && !sources.isEmpty()) {
            // player-lines-fix2：单线路也显示线路名（油管 YouTube直连），
            // 不再落到“仅一个”看着像无线路。
            quality = flag != null && flag.trim().length() > 0
                    ? flag.trim() : "多线路";
        }
        String audio = currentAudioTrackName();
        // fix71：纯音频时多一项“进入音乐播放器”（放最后，前面 7 项下标不动）。
        final boolean showMusic = isAudioOnly();
        ArrayList<String> itemList = new ArrayList<String>();
        itemList.add("清晰度：" + quality);
        itemList.add("声道：" + audio);
        itemList.add("倍速：" + SPEED_LABELS[speedIdx]);
        itemList.add("下一集");
        itemList.add("查看信息");
        itemList.add("换播放器");
        itemList.add("后台播放");
        if (showMusic) itemList.add("进入音乐播放器");
        // 语音转文字只在纯音频时出现（听书/音乐）：开=实时识别滚字幕，关=回歌词/古诗词。
        if (showMusic) itemList.add("语音转文字：" + (sttEnabled ? "开" : "关"));
        // AI 纠错 + SRT 导出（同属 STT，只在纯音频时出现）。
        if (showMusic) itemList.add("AI纠错：" + (sttAiEnabled ? "开" : "关"));
        if (showMusic) itemList.add("AI地址：" + shortAiBaseUrl());
        if (showMusic) itemList.add("AI Key：" + (sttAiKey != null && sttAiKey.length() > 0 ? "已设置" : "未设置"));
        if (showMusic) itemList.add("AI模型：" + sttAiModel);
        if (showMusic) itemList.add("清除识别记录");
        // 轮换所有意境（只在纯音频时出现）：开 = 10 秒一个轮着看全部 10 种意境，
        // 不走 AI 锁定；关 = 回到 AI 按歌词锁定。放最后，前面下标不动。
        if (showMusic) itemList.add("轮换所有意境：" + (moodRotateAll ? "开" : "关"));
        final String[] items = itemList.toArray(new String[itemList.size()]);
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("播放设置");
        b.setItems(items, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                if (which == 0) {
                    showQualityDialog();
                } else if (which == 1) {
                    showAudioDialog();
                } else if (which == 2) {
                    showSpeedDialog();
                } else if (which == 3) {
                    playNext();
                } else if (which == 4) {
                    showVideoInfoDialog();
                } else if (which == 5) {
                    showSwitchDialog();
                } else if (which == 6) {
                    startBackground();
                } else if (which == 7 && showMusic) {
                    enterMusicPlayer();
                } else if (which == 8 && showMusic) {
                    setSttEnabled(!sttEnabled);
                } else if (which == 9 && showMusic) {
                    setSttAiEnabled(!sttAiEnabled);
                } else if (which == 10 && showMusic) {
                    showSttAiInput(0);
                } else if (which == 11 && showMusic) {
                    showSttAiInput(1);
                } else if (which == 12 && showMusic) {
                    showSttAiInput(2);
                } else if (which == 13 && showMusic) {
                    showSttTxtClearDialog();
                } else if (which == 14 && showMusic) {
                    setMoodRotateAll(!moodRotateAll);
                }
            }
        });
        b.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                settingsShown = false;
            }
        });
        try {
            b.show();
        } catch (Throwable e) {
            settingsShown = false;
            SpiderLog.log("native mpvplayer fail settings dialog show " + e);
        }
    }

    // fix71：纯音频（没有视频轨）。videoW/videoH 是 FILE_LOADED 时读的
    // video-params/w、h，音频文件读不到就是 0；fileLoaded 保证是当前这集的。
    private boolean isAudioOnly() {
        // 影视起播瞬间 videoW/H 还没报上来（0），只看尺寸会误判纯音频、
        // 把识别启动起来；有视频轨就不是纯音频。
        return fileLoaded && videoW <= 0 && videoH <= 0 && !hasVideoTrack();
    }

    /** Media3 当前有没有视频轨（尺寸还没出来时也能判断是影视）。 */
    private boolean hasVideoTrack() {
        if (videoW > 0 && videoH > 0) return true;
        try {
            if (exoPlayer == null) return false;
            Tracks tracks = exoPlayer.getCurrentTracks();
            if (tracks == null) return false;
            for (int i = 0; i < tracks.getGroups().size(); i++) {
                if (tracks.getGroups().get(i).getType() == C.TRACK_TYPE_VIDEO) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // fix71：进入音乐播放器。只在纯音频时出现在 ⚙ 里。取当前歌的信息
    // （歌名、封面、源地址、lrc 原文），直接调 MusicUiManager.open()；
    // 不经过 8084 桥（已在 App 内）。播放列表只传当前这一首——其它集没有
    // 直链，对话框切歌时又不认 playlist 项自带的直链（走 requireMedia，
    // 宿主里基本失败），传完整歌单也没用，上一首/下一首可能失败。
    // 顺序：先确认前台 Activity（open() 在它为 null 时静默 return）、
    // 再复用桥的 MusicUiManager 实例（绝不另 new 第二个，否则叠两层
    // 对话框）、再停 MPV（对话框自己会播这首歌，双声不行）、最后打开
    // 对话框。open 抛错时把 MPV 恢复（别留静默）。对话框关掉后 MPV
    // 不自动续播（paused 保持 true，onResume 只恢复 pausedByLifecycle）。
    private void enterMusicPlayer() {
        String url = (currentPlayUrl != null && currentPlayUrl.length() > 0)
                ? currentPlayUrl
                : ((currentLoadUrl != null && currentLoadUrl.length() > 0)
                        ? currentLoadUrl : playUrl);
        if (url == null || url.length() == 0) {
            Toast.makeText(this, "没有可播的地址", Toast.LENGTH_SHORT).show();
            return;
        }
        String songTitle = (epName != null && epName.length() > 0) ? epName : title;
        if (songTitle == null) songTitle = "";
        String cover = posterUrl != null ? posterUrl : "";
        String lrc = stripLrcTags(currentLrc);
        if (SpiderDialogBridge.getForegroundActivity() == null) {
            SpiderLog.log("native mpvplayer enter music player fail: no foreground activity");
            Toast.makeText(this, "音乐播放器打不开：前台 Activity 为空", Toast.LENGTH_SHORT).show();
            return;
        }
        MusicUiManager mgr = MusicBridgeServer.getMusicUiManager();
        if (mgr == null) {
            SpiderLog.log("native mpvplayer enter music player fail: MusicUiManager not initialized");
            Toast.makeText(this, "音乐播放器未初始化", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean pausedHere = false;
        try {
            if (isExoActive() && !paused) {
                paused = true;
                exoPlayer.setPlayWhenReady(false);
                updatePlayBtn();
                pausedHere = true;
            } else if (mpv != null && fileLoaded && !paused) {
                paused = true;
                mpv.setPropertyBoolean("pause", true);
                updatePlayBtn();
                pausedHere = true;
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail pause for music player " + e);
        }
        // 切歌解析：把本详情页的解析能力交给音乐播放器。否则切歌时 requireMedia
        // 找不到 MediaProvider，只能走 127.0.0.1:1988（本机根本没这个服务）和网易 API，
        // kw:/qs_ 这类集地址解析不出来，切歌就失败。每次进播放器都重新设一次，
        // 换了源/详情页也不用旧的解析器。只抓 siteKey/flag 和 Application Context，
        // 不持有 Activity（requireMedia 在后台线程调，Activity 可能已经销毁）。
        final String resolveSiteKey = siteKey;
        final String resolveFlag = flag;
        final Context appCtx = getApplicationContext();
        mgr.setMediaProvider(new MusicUiManager.MediaProvider() {
            @Override
            public String[] fetchMedia(String epUrl) {
                try {
                    if (epUrl == null || epUrl.length() == 0) return new String[]{"", ""};
                    SiteApi api = SpiderHelper.getApi(appCtx);
                    if (api == null) {
                        SpiderLog.log("native music fetchMedia fail: SiteApi null ep=" + epUrl);
                        return new String[]{"", ""};
                    }
                    String json = api.playerContent(resolveSiteKey, resolveFlag, epUrl, "[]");
                    SpiderHelper.PlayInfo info = parsePlayCompat(json);
                    if (info == null || info.url == null || info.url.length() == 0) {
                        SpiderLog.log("native music fetchMedia empty ep=" + epUrl);
                        return new String[]{"", ""};
                    }
                    // 歌词是标准 LRC 文本（[mm:ss.xx]），和播放器 parseLRC 要的格式一致；
                    // 汽水/落雪的 lrc 带 <ms,dur> 逐字标签，先去掉，和当前这首的处理一样。
                    String lrcOut = (info.lrc == null) ? "" : stripLrcTags(info.lrc);
                    SpiderLog.log("native music fetchMedia ok ep=" + epUrl
                            + " urlLen=" + info.url.length() + " lrcLen=" + lrcOut.length()
                            + " parse=" + info.parse);
                    // fix79：切歌后这首的头（Referer/User-Agent）也换新，
                    // 否则拦截还是拿上一首的头去拉新 URL。
                    try { mgr.setAudioHeaders(info.url, info.headers); } catch (Throwable ignored) {}
                    return new String[]{info.url, lrcOut};
                } catch (Throwable t) {
                    SpiderLog.log("native music fetchMedia fail: " + t);
                    return new String[]{"", ""};
                }
            }
        });
        try {
            // 歌单 = 详情页全部分集，不只当前一首；否则播放器里只有 1 首，没法切歌。
            // 每项的 url/id 是集地址（kw:/qs_ 这类标识），切歌时 requireMedia 拿它
            // 走上面这个 MediaProvider 解析出直链 + 歌词，不是直接播这个地址。
            JSONArray playlist = new JSONArray();
            int startIdx = 0;
            if (eps != null && !eps.isEmpty()) {
                for (int i = 0; i < eps.size(); i++) {
                    SpiderHelper.Episode ep = eps.get(i);
                    if (ep == null || ep.url == null || ep.url.length() == 0) continue;
                    JSONObject item = new JSONObject();
                    item.put("title", ep.name != null ? ep.name : "");
                    item.put("cover", cover);
                    item.put("url", ep.url);
                    item.put("id", ep.url);
                    if (i == epIndex) startIdx = playlist.length();
                    playlist.put(item);
                }
            }
            if (playlist.length() == 0) {
                // 没有分集列表时退回原来只传当前一首
                JSONObject item = new JSONObject();
                item.put("title", songTitle);
                item.put("cover", cover);
                item.put("url", url);
                item.put("lrc", lrc);
                playlist.put(item);
                startIdx = 0;
            }
            // fix79：进播放器先把当前这首的直链 + 头（Referer/User-Agent）
            // 交给播放器，<audio> 拉流时拦截器拿这个头去拉 CDN。
            try { mgr.setAudioHeaders(url, playHeaders); } catch (Throwable ignored) {}
            mgr.open(songTitle, cover, url, lrc, playlist, startIdx);
            SpiderLog.log("native mpvplayer enter music player title=" + songTitle
                    + " playlist=" + playlist.length() + " start=" + startIdx);
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail enter music player " + e);
            Toast.makeText(this, "进音乐播放器失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            if (pausedHere) {
                try {
                    paused = false;
                    if (isExoActive()) {
                        exoPlayer.setPlayWhenReady(true);
                    } else if (mpv != null) {
                        mpv.setPropertyBoolean("pause", false);
                    }
                    updatePlayBtn();
                } catch (Throwable ignored) {}
            }
        }
    }

    // fix71：去掉 lrc 里的 <...> 逐字标签（汽水/落雪的 lrc 带 <ms,dur>，
    // 对话框会原样显示尖括号）。只去尖括号标签，不动时间戳和歌词文本。
    private static String stripLrcTags(String lrc) {
        if (lrc == null) return "";
        return lrc.replaceAll("<[^>]*>", "");
    }

    /** bili-quality-fix1：media3 当前视频轨道的高度档位（降序去重）。
     *  DASH 清单里有几个高度就几个档；非 media3 或轨道没就绪返回空。 */
    private java.util.ArrayList<Integer> exoVideoHeights() {
        java.util.TreeSet<Integer> set = new java.util.TreeSet<Integer>(
                java.util.Collections.reverseOrder());
        try {
            // quality-menu-fix1：不看 fileLoaded。轨道在 STATE_READY 之前
            // 就已就绪，fileLoaded 门控会让起播前打开的 ⚙ 只剩源线路一项，
            // 看着像只有一个分辨率（日志 heights 多档却列一档）。
            if (exoEngineActive && exoPlayer != null) {
                for (Tracks.Group g : exoPlayer.getCurrentTracks().getGroups()) {
                    if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
                    for (int i = 0; i < g.length; i++) {
                        int h = g.getTrackFormat(i).height;
                        if (h > 0) set.add(h);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (!set.isEmpty()) {
            cachedExoHeights = new java.util.ArrayList<Integer>(set);
            return new java.util.ArrayList<Integer>(set);
        }
        // 现读为空（轨道还没回来）时用 onTracksChanged 缓存的档位；
        // mpv 引擎不借用缓存，避免列出切不了的档。
        if (exoEngineActive && cachedExoHeights != null) {
            return new java.util.ArrayList<Integer>(cachedExoHeights);
        }
        return new java.util.ArrayList<Integer>();
    }

    /** bili-quality-fix1：按高度切 media3 视频轨道（TrackSelectionOverride，
     *  不重解析、不丢进度，和 FongMi 的轨道菜单同路）。找不到该高度不动。 */
    private void applyExoQualityHeight(int height) {
        try {
            if (exoPlayer == null) return;
            for (Tracks.Group g : exoPlayer.getCurrentTracks().getGroups()) {
                if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
                for (int i = 0; i < g.length; i++) {
                    if (g.getTrackFormat(i).height == height) {
                        TrackGroup group = g.getMediaTrackGroup();
                        exoPlayer.setTrackSelectionParameters(
                                exoPlayer.getTrackSelectionParameters().buildUpon()
                                        .setOverrideForType(new TrackSelectionOverride(group, i))
                                        .build());
                        SpiderLog.log("bili-quality-fix1 apply height=" + height);
                        return;
                    }
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("bili-quality-fix1 apply height fail " + e);
        }
    }

    /** 清晰度 = 换线路：本集的音质线路（有就放前面）+ 全部 sources（from），当前打勾；
     *  选音质线路直接换 URL 播（不重新解析），选源线路走原来的 switchLine（换源重解析同一集）。
     *  两维同时存在时打勾只标音质线路那一维（源线路当前是哪条，下面详情区的“线路”行里看得到）。 */
    private void showQualityDialog() {
        final boolean hasQuality = qualityLines != null && qualityLines.size() > 1;
        // player-lines-fix2：单线路也列进清晰度弹窗（当前打勾），
        // 油管只有 YouTube直连 一条时也能看到线路名。
        final boolean hasSources = sources != null && !sources.isEmpty();
        // bili-quality-fix1：media3 视频轨道多高度时，清晰度先列轨道档位
        // （480P/720P/1080P，点选切轨道保进度），再列音质线路与源线路。
        final java.util.ArrayList<Integer> heights = exoVideoHeights();
        final boolean hasHeights = heights.size() > 1;
        // bili-quality-fix2：哔哩档位在 ep id acceptQuality 里，清单只有
        // 一档、url 数组也没多档时，列 ep 的全部档位名供点选重解析。
        final java.util.ArrayList<Integer> qnValues = epQnValues(epUrl);
        final boolean hasQn = qnValues.size() > 1 && !hasQuality;
        final java.util.ArrayList<String> qnLabels = epQnLabels(epUrl, qnValues);
        if (!hasQuality && !hasSources && !hasHeights && !hasQn) {
            Toast.makeText(this, "只有一个清晰度", Toast.LENGTH_SHORT).show();
            return;
        }
        final int hCount = hasHeights ? heights.size() : 0;
        final int nCount = hasQn ? qnValues.size() : 0;
        final int qCount = hasQuality ? qualityLines.size() : 0;
        final ArrayList<String> namesList = new ArrayList<String>();
        if (hasHeights) {
            for (int i = 0; i < heights.size(); i++) {
                namesList.add(heights.get(i) + "P");
            }
        }
        if (hasQn) {
            namesList.addAll(qnLabels);
        }
        if (hasQuality) {
            for (int i = 0; i < qualityLines.size(); i++) {
                SpiderHelper.PlayLine ln = qualityLines.get(i);
                String label = (ln == null || ln.label == null) ? "" : ln.label;
                namesList.add(label.length() > 0 ? label : ("线路" + (i + 1)));
            }
        }
        if (hasSources) {
            for (int i = 0; i < sources.size(); i++) {
                SpiderHelper.Source s = sources.get(i);
                String lineName = (s == null || s.from == null)
                        ? "" : s.from.trim();
                if (lineName.length() == 0) {
                    lineName = (i == srcIdx && flag != null
                            && flag.trim().length() > 0)
                            ? flag.trim() : ("线路" + (i + 1));
                }
                namesList.add(lineName);
            }
        }
        final String[] names = namesList.toArray(new String[0]);
        SpiderLog.log("quality-menu-fix1 heights=" + heights
                + " qn=" + qnValues.size()
                + " qualityLines=" + (qualityLines == null ? 0 : qualityLines.size())
                + " sources=" + (sources == null ? 0 : sources.size())
                + " listed=" + namesList.size() + " videoH=" + videoH
                + " fileLoaded=" + fileLoaded);
        int checked = -1;
        if (hasHeights) {
            int cur = SpiderPlayerPrefs.recalledQualityHeight(this);
            int at = videoH > 0 ? heights.indexOf(videoH) : -1;
            checked = at >= 0 ? at : heights.indexOf(cur);
        } else if (hasQn) {
            int at = qnValues.indexOf(currentQn);
            checked = hCount + (at >= 0 ? at : 0);
        } else if (hasQuality) {
            checked = hCount + ((qualityIdx >= 0 && qualityIdx < qCount) ? qualityIdx : -1);
        } else if (hasSources) {
            checked = hCount + nCount + qCount
                    + ((srcIdx >= 0 && srcIdx < sources.size()) ? srcIdx : -1);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("清晰度");
        b.setSingleChoiceItems(names, checked, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                if (which < hCount) {
                    int h = heights.get(which);
                    SpiderPlayerPrefs.rememberQualityHeight(
                            SpiderMpvPlayerActivity.this, h);
                    applyExoQualityHeight(h);
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            "清晰度 " + h + "P", Toast.LENGTH_SHORT).show();
                } else if (which < hCount + nCount) {
                    int at = which - hCount;
                    switchQn(qnValues.get(at), qnLabels.get(at));
                } else if (which < hCount + nCount + qCount) {
                    switchQualityLine(which - hCount - nCount);
                } else {
                    switchLine(which - hCount - nCount - qCount);
                }
            }
        });
        try {
            b.show();
        } catch (Throwable ignored) {
        }
    }

    /** 声道：列出 MPV track-list 里的 audio 轨道，当前 aid 打勾；选一个就 set aid。 */
    @UnstableApi
    private void showAudioDialog() {
        // Media3：用系统自带的轨道选择框（声道都在里面，按轨道类型分）。
        if (isExoActive()) {
            try {
                new TrackSelectionDialogBuilder(this, "声道", exoPlayer, C.TRACK_TYPE_AUDIO)
                        .build().show();
            } catch (Throwable e) {
                Toast.makeText(this, "声道选择打不开", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        final ArrayList<AudioTrack> tracks = listAudioTracks();
        if (tracks.size() <= 1) {
            Toast.makeText(this, "只有一个声道", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[tracks.size()];
        int checked = 0;
        int aid = currentAid();
        for (int i = 0; i < tracks.size(); i++) {
            labels[i] = tracks.get(i).label;
            if (tracks.get(i).id == aid) checked = i;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("声道");
        b.setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                AudioTrack t = tracks.get(which);
                try {
                    mpv.command(new String[]{"set", "aid", String.valueOf(t.id)});
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            "声道：" + t.label, Toast.LENGTH_SHORT).show();
                    SpiderLog.log("native mpvplayer aid=" + t.id + " " + t.label);
                } catch (Throwable e) {
                    Toast.makeText(SpiderMpvPlayerActivity.this,
                            "切换声道失败", Toast.LENGTH_SHORT).show();
                }
            }
        });
        try {
            b.show();
        } catch (Throwable ignored) {
        }
    }

    /** 倍速：单选 0.5–2.0。 */
    private void showSpeedDialog() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("倍速");
        b.setSingleChoiceItems(SPEED_LABELS, speedIdx, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                setSpeed(which);
            }
        });
        try {
            b.show();
        } catch (Throwable ignored) {
        }
    }

    /** 当前 MPV 音轨 id（aid 属性；读不到或 auto 就记 -1）。 */
    private int currentAid() {
        try {
            String v = prop("aid");
            return Integer.parseInt(v);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 当前音轨的名字（声道条目用）；只有一条或读不到就显示“仅一个声道”。 */
    private String currentAudioTrackName() {
        if (isExoActive()) {
            try {
                int audioGroups = 0;
                Tracks tracks = exoPlayer.getCurrentTracks();
                for (int i = 0; i < tracks.getGroups().size(); i++) {
                    if (tracks.getGroups().get(i).getType() == C.TRACK_TYPE_AUDIO) {
                        audioGroups++;
                    }
                }
                if (audioGroups > 1) return "多声道";
            } catch (Throwable ignored) {
            }
            return "仅一个声道";
        }
        ArrayList<AudioTrack> tracks = listAudioTracks();
        if (tracks.size() <= 1) return "仅一个声道";
        int aid = currentAid();
        for (AudioTrack t : tracks) {
            if (t.id == aid) return t.label;
        }
        return tracks.get(0).label;
    }

    /** 从 MPV track-list（JSON）里取全部 audio 轨道：名字取 title → lang → codec。 */
    private ArrayList<AudioTrack> listAudioTracks() {
        ArrayList<AudioTrack> out = new ArrayList<AudioTrack>();
        try {
            String json = prop("track-list");
            if (json == null || json.length() == 0 || "?".equals(json)) return out;
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (!"audio".equals(o.optString("type"))) continue;
                int id = o.optInt("id", -1);
                if (id < 0) continue;
                String label = o.optString("title");
                if (label == null || label.length() == 0) label = o.optString("lang");
                if (label == null || label.length() == 0) label = o.optString("codec");
                if (label == null || label.length() == 0) label = "声道 " + id;
                AudioTrack t = new AudioTrack();
                t.id = id;
                t.label = label;
                out.add(t);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 「换播放器」按钮：直接弹选择框，不带错误内容；选完不关本页（返回还能继续看 MPV）。 */
    private void showSwitchDialog() {
        if (resolving) return;
        showPlayerChoiceDialog("换个播放器试试", "当前这一集换个播放器打开。", false);
    }

    private void showPlayerChoiceDialog(final String title, final String message,
            final boolean finishAfter) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (dialogShown || destroyed || isFinishing()) return;
                dialogShown = true;
                SpiderLog.log("native mpvplayer choice dialog: " + title);
                AlertDialog.Builder b = new AlertDialog.Builder(SpiderMpvPlayerActivity.this);
                b.setTitle(title);
                b.setMessage(message);
                // 第 7 期 fix8：列表式选项在用户手机上疑似点不到，改成三个
                // 显式按钮；每个按钮、取消、关闭都打日志，下轮能分清“框没弹”
                // 还是“弹了点了没反应”。
                b.setPositiveButton("内置播放", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        SpiderLog.log("native mpvplayer choice pick=内置播放");
                        openBuiltinPlayer(finishAfter);
                    }
                });
                b.setNeutralButton("网页播放", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        SpiderLog.log("native mpvplayer choice pick=网页播放");
                        openWebPlayer(finishAfter);
                    }
                });
                b.setNegativeButton("外部播放器", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        SpiderLog.log("native mpvplayer choice pick=外部播放器");
                        openExternal(finishAfter);
                    }
                });
                // 返回键 = 知道了：和以前点“知道了”一样，关本页。
                b.setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        SpiderLog.log("native mpvplayer choice cancelled");
                        finish();
                    }
                });
                b.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        SpiderLog.log("native mpvplayer choice dismissed");
                        dialogShown = false;
                        // 返回键关掉框：按钮恢复可用（解析失败时本页还在）。
                        if (!destroyed && !isFinishing()) setButtonsEnabled(true);
                    }
                });
                try {
                    b.show();
                } catch (Throwable e) {
                    dialogShown = false;
                    SpiderLog.log("native mpvplayer fail dialog show " + e);
                }
            }
        });
    }

    /** 回老播放器：有源信息就新起一页；老播放页跳过来的直接地址没有源信息，直接关本页回去。 */
    private void openBuiltinPlayer(boolean finishAfter) {
        if (siteKey == null || siteKey.length() == 0
                || epUrl == null || epUrl.length() == 0) {
            finish();
            return;
        }
        try {
            Intent in = new Intent(this, SpiderPlayerActivity.class);
            in.putExtra("siteKey", siteKey);
            in.putExtra("siteName", siteName); // source-name-fix1
            in.putExtra("flag", flag);
            in.putExtra("epUrl", epUrl);
            in.putExtra("title", title);
            in.putExtra("epName", epName);
            in.putExtra("payloadToken", PlayerPayloadHolder.set(eps, sources)); // parcel-fix1
            in.putExtra("epIndex", epIndex);
            startActivity(in);
            if (finishAfter) finish();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开内置播放：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void openWebPlayer(boolean finishAfter) {
        if (currentPlayUrl == null || currentPlayUrl.length() == 0) {
            Toast.makeText(this, "没有可播放的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent in = new Intent(this, SpiderWebPlayerActivity.class);
            in.putExtra("playUrl", currentPlayUrl);
            startActivity(in);
            if (finishAfter) finish();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开网页播放：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void openExternal(boolean finishAfter) {
        if (currentPlayUrl == null || currentPlayUrl.length() == 0) {
            Toast.makeText(this, "没有可打开的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent in = new Intent(Intent.ACTION_VIEW, Uri.parse(currentPlayUrl));
            startActivity(in);
            if (finishAfter) finish();
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "没有能打开这个链接的应用", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开外部播放器：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 第 8 期：TVBox 式控制界面（顶部条 + 底部进度/按钮、点画面显隐、倍速、全屏、后台）
    // ---------------------------------------------------------------------------------------------

    /** 第 10 期：内嵌图标样式——透明背景、无按钮边框、白字、左右留 8dp 触摸边距。 */
    private TextView makeIcon(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(20);
        tv.setTextColor(0xFFFFFFFF);
        tv.setBackgroundColor(0x00000000);
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(dp(36));
        tv.setPadding(dp(8), dp(4), dp(8), dp(4));
        return tv;
    }

    /**
     * player-title-fix1：片名必须常显。旧逻辑顶栏有集名就只显示集名
     * （电影常是“正片/HD”，片名被顶掉），且顶栏随控制条 4 秒自动隐藏，
     * 下方信息区又没有片名行——播放页等于没有电影名字。
     * 现在：顶栏同行“片名 · 集名”；视频下方常显片名行 + 集名次行。
     * 本页是影视播放页，片名来自详情页传的 title extra（vod_name），
     * 与嗅探页（Media3PlayerActivity 自有标题）互不串。
     */
    private void updateTitle() {
        String film = title == null ? "" : title.trim();
        String ep = epName == null ? "" : epName.trim();
        boolean showEp = ep.length() > 0 && !ep.equals(film);
        if (tvTitle != null) {
            String t = film.length() > 0
                    ? (showEp ? film + " · " + ep : film)
                    : ep;
            tvTitle.setText(t);
        }
        if (tvFilmTitle != null) {
            tvFilmTitle.setText(film.length() > 0 ? film : ep);
            tvFilmTitle.setVisibility(
                    film.length() > 0 || ep.length() > 0 ? View.VISIBLE : View.GONE);
        }
        if (tvFilmEp != null) {
            // source-name-fix1: 集名次行带源名和线路，播放页一眼看出哪个源
            StringBuilder sub = new StringBuilder();
            if (showEp) sub.append(ep);
            String src = siteName == null ? "" : siteName.trim();
            String line = flag == null ? "" : flag.trim();
            if (src.length() > 0) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(src);
            }
            if (line.length() > 0 && !line.equals(src)) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(line);
            }
            tvFilmEp.setText(sub.toString());
            tvFilmEp.setVisibility(sub.length() > 0 ? View.VISIBLE : View.GONE);
        }
        String logKey = film + "|" + ep;
        if (!logKey.equals(lastTitleLog)) {
            lastTitleLog = logKey;
            SpiderLog.log("player-title-fix1 film=[" + film + "] ep=[" + ep
                    + "] src=title-extra");
        }
    }

    /** 播放/暂停图标跟着 paused 状态变；暂停时画面中央显示大 ▶，播起来就藏。 */
    private void updatePlayBtn() {
        if (icPlay != null) icPlay.setText(paused ? "▶" : "❚❚");
        if (icCenterPlay != null) icCenterPlay.setText(paused ? "▶" : "❚❚");
        if (tvCenterPlay != null) {
            tvCenterPlay.setVisibility(paused && fileLoaded ? View.VISIBLE : View.GONE);
        }
    }

    /** 读保存的比例档位（越界就回自动）。 */
    private int loadAspectMode() {
        try {
            SharedPreferences p = getSharedPreferences(SpiderTheme.PREFS,
                    Context.MODE_PRIVATE);
            int m = p.getInt("mpv_aspect_mode", ASPECT_AUTO);
            if (m < ASPECT_AUTO || m > ASPECT_FILL) m = ASPECT_AUTO;
            return m;
        } catch (Throwable ignored) {
            return ASPECT_AUTO;
        }
    }

    /** 比例按钮：自动 → 4:3 → 16:9 → 全框 → 自动；档位记下来，下次进播放页还用它。 */
    private void cycleAspectMode() {
        aspectMode = (aspectMode + 1) % ASPECT_LABELS.length;
        try {
            getSharedPreferences(SpiderTheme.PREFS, Context.MODE_PRIVATE)
                    .edit().putInt("mpv_aspect_mode", aspectMode).apply();
        } catch (Throwable ignored) {
        }
        updateAspectBtn();
        applyAspectMode();
        layoutSurfaceToVideoAspect();
        Toast.makeText(this, "比例：" + ASPECT_LABELS[aspectMode],
                Toast.LENGTH_SHORT).show();
        SpiderLog.log("native mpvplayer aspect mode=" + ASPECT_LABELS[aspectMode]);
    }

    private void updateAspectBtn() {
        if (icAspect != null) icAspect.setText(ASPECT_LABELS[aspectMode]);
    }

    /**
     * 把当前档位同时推给 MPV 和 surface 布局（两处必须一致，不然 MPV 按一个
     * 比例画、surface 按另一个比例摆，画面还是错）：
     * 自动 = video-aspect 恢复默认(-1) + keepaspect=yes，surface 按视频原始比例；
     * 4:3 / 16:9 = video-aspect 强制 + keepaspect=yes，surface 按强制比例；
     * 全框 = keepaspect=no，surface 铺满 videoBox，视频拉满窗口。
     * 运行中改用 `set` 命令（和换声道同一路）；建 MPV 时用 setOptionString。
     */
    private void applyAspectMode() {
        if (SpiderPlayerPrefs.isMedia3(this)) {
            // Media3：PlayerView 只有 FIT（保比例）和 FILL（拉满）两档；
            // 强制 4:3/16:9 在 PlayerView 里没有对应项，先按 FIT 显示（不变形）。
            try {
                if (exoPlayerView != null) {
                    exoPlayerView.setResizeMode(aspectMode == ASPECT_FILL
                            ? AspectRatioFrameLayout.RESIZE_MODE_FILL
                            : AspectRatioFrameLayout.RESIZE_MODE_FIT);
                }
            } catch (Throwable e) {
                SpiderLog.log("native mpvplayer fail set aspect media3 " + e);
            }
            return;
        }
        if (mpv == null) return;
        try {
            if (aspectMode == ASPECT_FILL) {
                mpv.command(new String[]{"set", "keepaspect", "no"});
            } else {
                mpv.command(new String[]{"set", "keepaspect", "yes"});
                if (aspectMode == ASPECT_4_3) {
                    mpv.command(new String[]{"set", "video-aspect", "4:3"});
                } else if (aspectMode == ASPECT_16_9) {
                    mpv.command(new String[]{"set", "video-aspect", "16:9"});
                } else {
                    mpv.command(new String[]{"set", "video-aspect", "-1"});
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail set aspect " + e);
        }
    }

    /** 建 MPV 时就按保存的档位设选项（setOptionString 只能在 init 之前调）。 */
    private void applyAspectModeAtInit() {
        if (mpv == null) return;
        try {
            if (aspectMode == ASPECT_FILL) {
                mpv.setOptionString("keepaspect", "no");
            } else if (aspectMode == ASPECT_4_3) {
                mpv.setOptionString("video-aspect", "4:3");
            } else if (aspectMode == ASPECT_16_9) {
                mpv.setOptionString("video-aspect", "16:9");
            }
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail set aspect at init " + e);
        }
    }

    /** 显示全部控制条，并重新计时 4 秒自动隐藏。 */
    private void showControls() {
        // fix12：小窗里绝不能把控制条恢复出来——FILE_LOADED 回调（开播瞬间）
        // 也调这里，解析时进小窗、文件后加载会把顶栏/底栏顶回小窗画面上。
        if (isPipNow()) return;
        controlsVisible = true;
        if (topBar != null) topBar.setVisibility(View.VISIBLE);
        if (bottomBar != null) bottomBar.setVisibility(View.VISIBLE);
        if (centerBar != null) centerBar.setVisibility(View.VISIBLE);
        updateResolutionLabel();
        scheduleAutoHide();
    }

    /** 隐藏全部控制条。 */
    private void hideControls() {
        controlsVisible = false;
        if (topBar != null) topBar.setVisibility(View.GONE);
        if (bottomBar != null) bottomBar.setVisibility(View.GONE);
        if (centerBar != null) centerBar.setVisibility(View.GONE);
    }

    /** 点画面切换控制条显/隐（TVBox 做法）；小窗里不切换。 */
    private void toggleControls() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode()) {
            return;
        }
        if (controlsVisible) {
            handler.removeCallbacks(hideControlsRunnable);
            hideControls();
        } else {
            showControls();
        }
    }

    /** 无操作 4 秒后自动隐藏控制条。 */
    private void scheduleAutoHide() {
        handler.removeCallbacks(hideControlsRunnable);
        handler.postDelayed(hideControlsRunnable, 4000);
    }

    /** 每 500ms 轮询一次进度（time-pos / duration，都是秒）。 */
    private void updateProgress() {
        if (!fileLoaded) return;
        if (seekBar == null) return;
        double pos;
        double dur;
        if (isExoActive()) {
            long posMs = exoPlayer.getCurrentPosition();
            long durMs = exoPlayer.getDuration();
            pos = posMs / 1000.0;
            dur = (durMs == C.TIME_UNSET) ? -1 : durMs / 1000.0;
        } else {
            if (mpv == null) return;
            pos = propDouble("time-pos");
            dur = propDouble("duration");
        }
        if (dur > 0) lastDuration = dur;
        // fongmi-panel-fix1: 片头/片尾自动跳过
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences("spider_ui", MODE_PRIVATE);
            int introSec = sp.getInt("skip_intro_" + siteKey, 0);
            int outroSec = sp.getInt("skip_outro_" + siteKey, 0);
            if (introSec > 0 && pos > 0 && pos < introSec) {
                seekToSec(introSec);
            } else if (outroSec > 0 && dur > outroSec + 5
                    && pos > dur - outroSec) {
                playNext();
            }
        } catch (Throwable ignored) {}
        if (dur > 0) {
            seekBar.setEnabled(true);
            if (!seekDragging) {
                seekBar.setProgress((int) (pos / dur * 1000));
            }
            if (tvCur != null) tvCur.setText(fmtTime(pos));
            if (tvTotal != null) tvTotal.setText(fmtTime(dur));
        } else {
            // 直播流没有总时长，不让拖
            seekBar.setEnabled(false);
            if (tvCur != null) tvCur.setText(fmtTime(pos));
            if (tvTotal != null) tvTotal.setText("直播");
        }
        updateLyricsLine(pos);
        // 封面是异步下载的，轮询里看一眼：到了就模糊铺满，没到继续用渐变。
        maybeSetBgCover();
    }

    /** 读一个 MPV double 属性，失败或 null 就记 -1。 */
    private double propDouble(String name) {
        try {
            if (mpv == null) return -1;
            Double v = mpv.getPropertyDouble(name);
            return v == null ? -1 : v.doubleValue();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 秒数 → mm:ss，超 1 小时用 hh:mm:ss。 */
    private static String fmtTime(double seconds) {
        if (seconds < 0 || Double.isNaN(seconds)) seconds = 0;
        int s = (int) seconds;
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int sec = s % 60;
        if (h > 0) return h + ":" + pad2(m) + ":" + pad2(sec);
        return pad2(m) + ":" + pad2(sec);
    }

    private static String pad2(int v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    /** 倍速循环：0.5 → 0.75 → 1.0 → 1.25 → 1.5 → 2.0 → 回 0.5（设置弹窗里单选也走 setSpeed）。 */
    private void cycleSpeed() {
        if (mpv == null || !fileLoaded) {
            Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
            return;
        }
        setSpeed((speedIdx + 1) % SPEEDS.length);
    }

    private void updateResolutionLabel() {
        if (tvResolution == null) return;
        int w = videoW, h = videoH;
        if ((w <= 0 || h <= 0) && mpv != null && !isExoActive()) {
            try {
                w = mpv.getPropertyInt("dwidth");
                h = mpv.getPropertyInt("dheight");
            } catch (Throwable ignored) {
            }
        }
        tvResolution.setText(w > 0 && h > 0 ? w + "x" + h : "");
    }

    private void applySpeedValue(double v) {
        try {
            if (isExoActive()) exoPlayer.setPlaybackSpeed((float) v);
            else if (mpv != null) mpv.setPropertyDouble("speed", v);
        } catch (Throwable ignored) {
        }
    }

    /** 设倍速（设置弹窗单选、cycleSpeed 都走这里）。 */
    private void setSpeed(int idx) {
        if (!fileLoaded) {
            Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
            return;
        }
        if (idx < 0 || idx >= SPEEDS.length) return;
        speedIdx = idx;
        double v = SPEEDS[speedIdx];
        if (isExoActive()) {
            try {
                exoPlayer.setPlaybackSpeed((float) v);
            } catch (Throwable e) {
                Toast.makeText(this, "倍速设置失败", Toast.LENGTH_SHORT).show();
                return;
            }
        } else {
            if (mpv == null) {
                Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                mpv.setPropertyDouble("speed", v);
            } catch (Throwable e) {
                Toast.makeText(this, "倍速设置失败", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        Toast.makeText(this, "倍速 " + SPEED_LABELS[speedIdx], Toast.LENGTH_SHORT).show();
        SpiderLog.log("native mpvplayer speed=" + SPEED_LABELS[speedIdx]);
    }

    /** 全屏按钮：第 9 期智能判断——宽视频旋转横屏放大，竖视频不旋转直接放大铺满。 */
    private void toggleFullscreen() {
        if (fullscreenMode != 0) {
            exitFullscreen();
            return;
        }
        if (videoW > 0 && videoH > 0 && videoH >= videoW) {
            // 竖视频：不旋转，竖屏直接放大
            fullscreenMode = 2;
            SpiderLog.log("native mpvplayer fullscreen mode=portrait-fill w=" + videoW
                    + " h=" + videoH);
        } else {
            // 宽视频（或还没拿到尺寸，默认按宽视频处理）：旋转横屏
            fullscreenMode = 1;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            SpiderLog.log("native mpvplayer fullscreen mode=landscape w=" + videoW
                    + " h=" + videoH);
        }
        applyFullscreenLayout();
    }

    /** 退出全屏：回竖屏、显示详情区和状态栏。 */
    private void exitFullscreen() {
        fullscreenMode = 0;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        applyFullscreenLayout();
        SpiderLog.log("native mpvplayer fullscreen off");
    }

    /** 按 fullscreenMode 同步状态栏、导航栏、详情区、视频窗口尺寸。 */
    private void applyFullscreenLayout() {
        if (fullscreenMode == 0) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                getWindow().setStatusBarColor(0xFF000000);
            }
            // fix11：小窗时 onConfigurationChanged 也会走进来（manifest 声明了
            // orientation|screenSize，进小窗就是一次尺寸变化），之前这里无条件
            // 把详情区和控制条重新显示，会把小窗里的画面顶掉/盖住；小窗里保持
            // 隐藏，出小窗时由 onPictureInPictureModeChanged 恢复。fits 的恢复
            // 本来就有 !inPip 保护，这里把三行一起包进来。
            // fix12：不用光看 inPip 标志位——进小窗时 onConfigurationChanged
            // 可能比 onPictureInPictureModeChanged 先到，那时标志位还是旧的
            // false；isPipNow() 再问一次系统实时状态，两边都看才保险。
            if (!isPipNow()) {
                // fix1：退全屏恢复 fitsSystemWindows，让状态栏那块内边距回来
                //（小窗里不恢复，全屏时也不抢，小窗退出时再处理）。
                setFitsSystemWindowsAll(true);
                if (detailScroll != null && !sttEnabled) detailScroll.setVisibility(View.VISIBLE);
                showControls();
            }
        } else {
            // 第 10 期：真正沉浸式全屏——藏状态栏和导航栏，播放器占满整个界面。
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            if (detailScroll != null) detailScroll.setVisibility(View.GONE);
            // fix1：关掉 fitsSystemWindows——onCreate 里设的 true 会让根布局
            // 在顶部按状态栏高度留内边距，videoBox 再怎么 MATCH_PARENT 也顶不满；
            // 再把顶栏/底栏立刻藏掉，不等 4 秒自动隐藏。
            setFitsSystemWindowsAll(false);
            hideControls();
        }
        applyVideoAspect();
    }

    /** fix1：根布局和视频窗口的 fitsSystemWindows 一起开关，并立即生效。
     * 第 11 期 fix10：全屏压扁 + 小窗无画面的根因在这里——onCreate 里
     * fits=true 时，系统把状态栏/导航栏高度以 padding 形式加在了 root（和
     * videoBox）上；只关开关不改 padding，padding 会一直留着不消失：
     * 全屏里 videoBox 上下各被顶掉一截（用户截图：2400x1080 的屏，videoBox
     * 只剩中间 674px 高一条，上下露出主题绿底；视频本身比例是对的，是窗
     * 口没铺满）；小窗里窗口本身才几百 px 高，几百 px 的 padding 一扣
     * videoBox 直接归零、画面全没。fix5 加过一次清 padding，后来在
     * fix6~fix9 的增量覆盖里丢了（现在的代码里已经没有清 padding 的行），
     * 这里补回来：关开关时把两处的 padding 一起清零（它俩本来就没设计
     * padding），开回来时 requestApplyInsets 让系统重新加上。 */
    private void setFitsSystemWindowsAll(boolean fits) {
        if (root != null) root.setFitsSystemWindows(fits);
        if (videoBox != null) videoBox.setFitsSystemWindows(fits);
        if (!fits) {
            if (root != null) root.setPadding(0, 0, 0, 0);
            if (videoBox != null) videoBox.setPadding(0, 0, 0, 0);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            if (root != null) root.requestApplyInsets();
        }
        if (root != null) root.requestLayout();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 竖屏放大模式下用户物理转横屏：改走横屏全屏；横屏全屏时转回竖屏是退出全屏
        // 的 setRequestedOrientation(PORTRAIT) 触发的，mode 已是 0，直接同步布局。
        if (fullscreenMode == 2
                && newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            fullscreenMode = 1;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            SpiderLog.log("native mpvplayer fullscreen mode=landscape (rotated) w="
                    + videoW + " h=" + videoH);
        }
        applyFullscreenLayout();
        SpiderLog.log("native mpvplayer configChanged orient=" + newConfig.orientation);
    }

    /** 小窗判断：标志位 + 系统实时状态一起看——进小窗时 onConfigurationChanged
     * 可能比 onPictureInPictureModeChanged 先到，那时标志位还是旧的 false，
     * 只看标志位会在小窗里把详情区/控制条恢复出来顶掉画面。 */
    private boolean isPipNow() {
        if (inPip) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                return isInPictureInPictureMode();
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 小窗诊断行：窗口尺寸、videoBox 尺寸、surfaceView 尺寸、surface 实际
     * 帧尺寸、inPip、视频尺寸、当前比例档位。用户说还是一半时贴这一行，
     * 一眼看出窗口/videoBox/surface 三层里哪一层没跟上。 */
    private void logPipDiag(String tag) {
        try {
            int winW = 0;
            int winH = 0;
            if (getWindow() != null && getWindow().getDecorView() != null) {
                winW = getWindow().getDecorView().getWidth();
                winH = getWindow().getDecorView().getHeight();
            }
            int boxW = videoBox == null ? -1 : videoBox.getWidth();
            int boxH = videoBox == null ? -1 : videoBox.getHeight();
            int svW = surfaceView == null ? -1 : surfaceView.getWidth();
            int svH = surfaceView == null ? -1 : surfaceView.getHeight();
            String frame = "?";
            if (holder != null) {
                android.graphics.Rect r = holder.getSurfaceFrame();
                if (r != null) frame = r.width() + "x" + r.height();
            }
            SpiderLog.log("native mpvplayer pip diag " + tag
                    + " inPip=" + inPip
                    + " win=" + winW + "x" + winH
                    + " box=" + boxW + "x" + boxH
                    + " surfView=" + svW + "x" + svH
                    + " surfFrame=" + frame
                    + " video=" + videoW + "x" + videoH
                    + " aspect=" + ASPECT_LABELS[aspectMode]);
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix15：小窗一半的真修。fix14 日志钉死：小窗稳定后窗口/videoBox/
     * SurfaceView/surface 帧四层全跟上（760x324），布局层没问题——是 MPV
     * 的 VO 还拿着挂 surface 时的旧尺寸（1080x600）在画，画进已缩小的
     * buffer 里被裁掉，只剩大约下半截。官方做法（mpv-android 的
     * BaseMPVView.surfaceChanged）：surface 尺寸一变就
     * setPropertyString("android-surface-size", "WxH")，让 VO 按新尺寸
     * 重算 viewport。已验过：libmpv 1.4.0 的 arm64 libmpv.so 里有这个
     * 选项（strings 命中 1 处），MPVLib 有 setPropertyString。只在小窗
     * 里调；不 detach、不 attach、不 loadfile（fix12 证明 detach/
     * attach 会把画面弄死）。
     */
    private void setMpvSurfaceSize(int w, int h) {
        if (mpv == null || w <= 0 || h <= 0) return;
        try {
            mpv.setPropertyString("android-surface-size", w + "x" + h);
            SpiderLog.log("native mpvplayer pip surface-size set " + w + "x" + h);
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail set surface-size " + e);
        }
    }

    /**
     * fix19：小窗一半的真修（调研结论，见 APPLY_PHASE11_FIX19.md）。
     * fix15 设 android-surface-size 没用、fix16/17 的 vid 切换没用，
     * 原因都在 mpv 0.42.0 源码里钉死了：
     * - android-surface-size 只在 android_reconfig() 里读，设属性理论上
     *   应触发 VOCTRL_EXTERNAL_RESIZE，但对已建好的 VO 实测不生效；而且
     *   android_reconfig 从不重建 EGL surface（只在 VO 初始化时建一次），
     *   所以即使 reconfig 跑了也换不掉已建好的 surface 尺寸。
     * - vid 切 no/on 根本不重建 VO（player/video.c 的 reinit 只在
     *   video_out 为 NULL 时才建新 VO；uninit 只拆解码器/滤镜链，注释写
     *   明不释放 VO；同尺寸参数跳过 vo_reconfig2）——视频回来还是老尺寸，
     *   这就是“视频在但一半”。vid 切换就此作废。
     * 真正能强制 VO 重算的运行时调用是切 `vo` 属性：`vo` 选项带
     * UPDATE_VO 标志，处理器调 uninit_video_out（vo_destroy，
     * video_out=NULL），随后 reinit_video_chain 建全新 VO；新 VO 的
     * android_init 把 buffer 几何重置为窗口当前尺寸并新建对应尺寸的
     * EGL surface，选项缓存从核心配置继承已设好的 android-surface-size。
     * 这正是官方 mpv-android 在 surface 销毁/重建时做的事（surfaceDestroyed：
     * vo=null + detach；surfaceCreated：attach + 恢复 vo）——小窗里
     * surface 只改尺寸不销毁，所以那个循环从不触发；这里用 vo 切换模拟
     * 它，但全程不 detach、不 attach surface（fix12 证明那会把画面弄死）。
     * 顺序关键：先设 android-surface-size（调用点已做），再切 vo。
     * 代价：VO + 解码器完整重建，画面黑约 1-3 秒，音频链不动。
     * 全程不 detach、不 attach surface。
     */
    private void switchVoForPip(int w, int h) {
        if (mpv == null || w <= 0 || h <= 0) return;
        String setBack = "?";
        String dw = "?";
        String dh = "?";
        try {
            setBack = mpv.getPropertyString("android-surface-size");
            if (setBack == null) setBack = "?";
        } catch (Throwable ignored) {
            setBack = "fail";
        }
        try {
            dw = String.valueOf(mpv.getPropertyInt("dwidth"));
        } catch (Throwable ignored) {
            dw = "fail";
        }
        try {
            dh = String.valueOf(mpv.getPropertyInt("dheight"));
        } catch (Throwable ignored) {
            dh = "fail";
        }
        SpiderLog.log("native mpvplayer pip surface-size check set=" + setBack
                + " dw=" + dw + " dh=" + dh + " want=" + w + "x" + h);
        int dwInt = -1;
        int dhInt = -1;
        try {
            dwInt = Integer.parseInt(dw);
        } catch (Throwable ignored) {
        }
        try {
            dhInt = Integer.parseInt(dh);
        } catch (Throwable ignored) {
        }
        // 读不到 VO 尺寸就不猜，不切换；VO 已跟上也不用切换。
        if (dwInt < 0 || dhInt < 0) return;
        if (dwInt == w && dhInt == h) return;
        // 每种尺寸只做一次，两次尝试至少隔 800ms（窗口动画里连调不刷屏）。
        if (w == lastVoSwitchW && h == lastVoSwitchH) return;
        long now = System.currentTimeMillis();
        if (now - lastVoSwitchAtMs < 800) return;
        // 纯音频没有视频轨时不碰 vo，只记一行。
        if (!fileLoaded || videoW <= 0 || videoH <= 0) {
            SpiderLog.log("native mpvplayer pip vo switch skipped no video track");
            return;
        }
        lastVoSwitchW = w;
        lastVoSwitchH = h;
        lastVoSwitchAtMs = now;
        // 切 vo 之前先记下当前 vo 值，恢复时按原值开（一般是 gpu；读不到就回落到 gpu）。
        final String voSaved;
        String voCur = null;
        try {
            voCur = mpv.getPropertyString("vo");
        } catch (Throwable ignored) {
        }
        if (voCur != null && voCur.length() > 0) {
            voSaved = voCur;
        } else {
            voSaved = "gpu";
        }
        try {
            mpv.setPropertyString("vo", "null");
            SpiderLog.log("native mpvplayer pip vo switch off vo=" + voSaved);
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail vo switch off " + e);
            return;
        }
        // 等 300ms 让 VO 拆干净：先读一次确认 VO 已销毁（dw/dh 应为 null），
        // 再把 vo 设回原值建新 VO；新 VO 按小窗尺寸建 EGL surface。1200ms 后
        // 再读一次验证新 VO 是不是跟上了小窗尺寸。
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (mpv == null || destroyed) return;
                String cdw = "?";
                String cdh = "?";
                try {
                    cdw = String.valueOf(mpv.getPropertyInt("dwidth"));
                } catch (Throwable ignored) {
                    cdw = "fail";
                }
                try {
                    cdh = String.valueOf(mpv.getPropertyInt("dheight"));
                } catch (Throwable ignored) {
                    cdh = "fail";
                }
                SpiderLog.log("native mpvplayer pip vo switch confirmed off dw=" + cdw + " dh=" + cdh);
                try {
                    mpv.setPropertyString("vo", voSaved);
                    SpiderLog.log("native mpvplayer pip vo switch on vo=" + voSaved);
                } catch (Throwable e) {
                    SpiderLog.log("native mpvplayer fail vo switch on " + e);
                    return;
                }
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (mpv == null || destroyed) return;
                        // 只在还处在小窗里时验证；出了小窗就不用了。
                        if (!isPipNow()) return;
                        String setBack2 = "?";
                        String dw2 = "?";
                        String dh2 = "?";
                        try {
                            setBack2 = mpv.getPropertyString("android-surface-size");
                            if (setBack2 == null) setBack2 = "?";
                        } catch (Throwable ignored) {
                            setBack2 = "fail";
                        }
                        try {
                            dw2 = String.valueOf(mpv.getPropertyInt("dwidth"));
                        } catch (Throwable ignored) {
                            dw2 = "fail";
                        }
                        try {
                            dh2 = String.valueOf(mpv.getPropertyInt("dheight"));
                        } catch (Throwable ignored) {
                            dh2 = "fail";
                        }
                        SpiderLog.log("native mpvplayer pip vo switch check set=" + setBack2
                                + " dw=" + dw2 + " dh=" + dh2 + " want=" + w + "x" + h);
                    }
                }, 1200);
            }
        }, 300);
    }

    // fix13：fix12 的 detach/attach 重挂已整段删掉——实测它把 MPV 的画面
    // 彻底弄死（进小窗后画面不动、只有声音，退出小窗回正常界面也不恢复），
    // 所以回滚到 fix11 的行为（小窗画面可能还是一半，但画面是动的、退出
    // 小窗画面正常）。小窗一半问题下轮凭 logPipDiag("enter") 的日志再查，
    // 不再动 surface。

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode,
            Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        inPip = isInPictureInPictureMode;
        if (isInPictureInPictureMode) {
            // fix19：进小窗重置 vo 切换记录，允许本次小窗会话做一次切换。
            lastVoSwitchW = -1;
            lastVoSwitchH = -1;
            lastVoSwitchAtMs = 0;
            // 小窗只留画面：控制条和下面详情区全藏，视频铺满
            if (topBar != null) topBar.setVisibility(View.GONE);
            if (bottomBar != null) bottomBar.setVisibility(View.GONE);
            if (detailScroll != null) detailScroll.setVisibility(View.GONE);
            SpiderLog.log("native mpvplayer pip parent=" + (videoBox == null ? "null" : String.valueOf(videoBox.getParent() == root)));
            if (root != null && videoBox != null && videoBox.getParent() == root) {
                savedVideoBoxLp = videoBox.getLayoutParams();
                root.removeView(videoBox);
                FrameLayout pipRoot = new FrameLayout(this);
                pipRoot.setBackgroundColor(0xFF000000);
                pipRoot.addView(videoBox, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                setContentView(pipRoot);
                SpiderLog.log("native mpvplayer pip reparent videoBox");
            }
            // fix1：小窗里同样关掉 fitsSystemWindows，不然顶部留一截空条。
            setFitsSystemWindowsAll(false);
            applyVideoAspect();
            logPipDiag("enter");
            // 进小窗时窗口尺寸是系统随后才改的，applyVideoAspect 里
            // videoBox.post() 的回调可能跑在重布局之前、拿到旧尺寸；500ms 后
            // 按最终尺寸再算一次 View 布局。fix13：这里原来还约一次
            // detach/attach 重挂，实测会把画面弄死，已删掉，只留重算布局。
            if (videoBox != null) {
                videoBox.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        layoutSurfaceToVideoAspect();
                        // fix14：只加诊断，不改行为——窗口尺寸稳定后的数，
                        // 凭这行 win/box/surfView/surfFrame 下轮定是哪一层
                        // 没跟上窗口。
                        logPipDiag("settled");
                        // fix15：窗口稳定后把当前 surface 尺寸告诉 MPV，让
                        // VO 按新尺寸重算 viewport；只在还处在小窗里时做。
                        // fix19：设完立刻读回验证，VO 没跟上就切 vo 重建 VO。
                        if (isPipNow() && surfaceView != null) {
                            int sw = surfaceView.getWidth();
                            int sh = surfaceView.getHeight();
                            setMpvSurfaceSize(sw, sh);
                            switchVoForPip(sw, sh);
                        }
                    }
                }, 500);
            }
        } else {
            // fix16（B）：点小窗 X 关闭时系统可能直接 finish 掉 Activity，
            // 这里立刻销毁 MPV，别等 onStop/onDestroy，免得声音继续播。
            SpiderLog.log("native mpvplayer pip exit finishing=" + isFinishing());
            if (pipViaFullscreen && !isFinishing()) {
                pipViaFullscreen = false;
                exitFullscreen();
            }
            if (root != null && videoBox != null && videoBox.getParent() != root) {
                ((android.view.ViewGroup) videoBox.getParent()).removeView(videoBox);
                root.addView(videoBox, 0, savedVideoBoxLp != null ? savedVideoBoxLp
                        : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, defaultVideoHeight()));
                setContentView(root);
                SpiderLog.log("native mpvplayer pip restore videoBox");
            }
            if (stoppedInPip && !bgMode) {
                stoppedInPip = false;
                try { if (exoPlayer != null) exoPlayer.setPlayWhenReady(false); } catch (Throwable ignored) {}
                try { if (mpv != null) mpv.setPropertyBoolean("pause", true); } catch (Throwable ignored) {}
                paused = true;
                SpiderLog.log("native mpvplayer pip closed paused");
            }
            if (isFinishing()) {
                destroyMpv();
            }
            // 出小窗：详情区和控制条按正常状态恢复
            if (detailScroll != null && fullscreenMode == 0 && !sttEnabled) {
                detailScroll.setVisibility(View.VISIBLE);
            }
            // fix1：不在全屏时才恢复 fitsSystemWindows；全屏时保持 false，别抢。
            if (fullscreenMode == 0) {
                setFitsSystemWindowsAll(true);
            }
            applyVideoAspect();
            showControls();
        }
        SpiderLog.log("native mpvplayer pip=" + isInPictureInPictureMode);
    }

    /**
     * 后台播放（第 8 期）：MPV 实例留在 Activity 里继续播，只把应用切到后台
     *（moveTaskToBack），onPause 里 bgMode 为真时不暂停；回来时清掉 bgMode。
     * 注意：老播放页是把地址交给 SpiderPlaybackService 的 MediaPlayer 重播，
     * MPV 的流交不过去——这里不走 Service，只留本页实例继续播；通知栏只做
     * 一个“点此回到播放”的常驻通知（不用 Service 的播放/暂停动作）。
     */
    private void startBackground() {
        if (!fileLoaded || (mpv == null && exoPlayer == null)) {
            Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
            return;
        }
        if (bgMode) {
            Toast.makeText(this, "已经在后台播放了", Toast.LENGTH_SHORT).show();
            return;
        }
        bgMode = true;
        bgSkipCount = 0;
        startBgKeepAlive();
        showBgNotification();
        moveTaskToBack(true);
        Toast.makeText(this, "已切后台播放，从最近任务回来继续看", Toast.LENGTH_LONG).show();
        SpiderLog.log("native mpvplayer background on");
    }

    /** player-bg-next-fix1：后台保活——前台 Service 防进程被冻结/回收，
     *  WakeLock 防息屏 CPU 睡死，EOF 回调和下一集解析才能跑完。 */
    private void startBgKeepAlive() {
        try {
            Intent in = new Intent(this, SpiderBgKeepAliveService.class);
            in.putExtra("title", title == null ? "" : title);
            in.putExtra("ep", epName == null ? "" : epName);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(in);
            } else {
                startService(in);
            }
        } catch (Throwable e) {
            SpiderLog.log("player-bg-next-fix1 keepalive start fail " + e);
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && (bgWakeLock == null || !bgWakeLock.isHeld())) {
                bgWakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "webmonkey:bg-next");
                bgWakeLock.setReferenceCounted(false);
                bgWakeLock.acquire(4 * 60 * 60 * 1000L);
            }
        } catch (Throwable e) {
            SpiderLog.log("player-bg-next-fix1 wakelock fail " + e);
        }
        SpiderLog.log("player-bg-next-fix1 keepalive on");
    }

    private void stopBgKeepAlive() {
        try {
            stopService(new Intent(this, SpiderBgKeepAliveService.class));
        } catch (Throwable ignored) {
        }
        try {
            if (bgWakeLock != null && bgWakeLock.isHeld()) bgWakeLock.release();
        } catch (Throwable ignored) {
        }
        bgWakeLock = null;
    }

    /** 后台切集/播完/失败时更新通知集名（保活 Service 在跑就发 intent 刷新）。 */
    private void updateBgNotification(String text) {
        try {
            Intent in = new Intent(this, SpiderBgKeepAliveService.class);
            in.putExtra("title", title == null ? "" : title);
            in.putExtra("ep", epName == null ? "" : epName);
            in.putExtra("text", text == null ? "" : text);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(in);
            } else {
                startService(in);
            }
            SpiderLog.log("player-bg-next-fix1 notif ep=" + epName);
        } catch (Throwable e) {
            SpiderLog.log("player-bg-next-fix1 notif fail " + e);
            showBgNotification();
        }
    }

    /** 后台通知：点此回到播放（照搬 SpiderPlaybackService 的渠道写法，Activity 直接发）。 */
    private void showBgNotification() {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(BG_CHANNEL_ID) == null) {
                    NotificationChannel ch = new NotificationChannel(BG_CHANNEL_ID,
                            "影视后台播放", NotificationManager.IMPORTANCE_LOW);
                    ch.setDescription("蜘蛛播放器后台播放，点此回到播放");
                    nm.createNotificationChannel(ch);
                }
            }
            Intent in = new Intent(this, SpiderMpvPlayerActivity.class);
            in.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(this, 0, in, flags);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                b = new Notification.Builder(this, BG_CHANNEL_ID);
            } else {
                b = new Notification.Builder(this);
            }
            String t = epName != null && epName.length() > 0 ? epName : title;
            b.setContentTitle(t != null && t.length() > 0 ? t : "影视后台播放");
            b.setContentText("正在后台播放，点此回到播放");
            b.setSmallIcon(android.R.drawable.ic_media_play);
            b.setContentIntent(pi);
            b.setOngoing(true);
            nm.notify(BG_NOTIF_ID, b.build());
        } catch (Throwable ignored) {
        }
    }

    private void cancelBgNotification() {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(BG_NOTIF_ID);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        try {
            if (mpv != null) mpv.attachSurface(holder.getSurface());
        } catch (Throwable e) {
            SpiderLog.log("native mpvplayer fail attachSurface " + e);
        }
        maybeStart();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        // 第 11 期 fix10：surface 尺寸变了（转屏/进出全屏小窗后的重布局），按当前
        // videoBox 尺寸重算一次——applyVideoAspect() 里 videoBox.post() 的回调
        // 可能跑在重布局之前、拿到旧尺寸，这里是第二道保险；尺寸没变时
        // layoutSurfaceToVideoAspect() 内部直接返回，不会死循环。
        layoutSurfaceToVideoAspect();
        // fix13：这里原来在小窗时约一次 detach/attach 重挂，实测会把画面
        // 弄死，已删掉；只留重算 View 布局（fix10 的第二道保险）。
        // fix14：只加诊断，不改行为——小窗里 surface 尺寸一变就记一次，
        // 只在尺寸真的变了时打，窗口动画里连调多次不刷屏。
        if (isPipNow() && (width != lastPipSurfaceW || height != lastPipSurfaceH)) {
            lastPipSurfaceW = width;
            lastPipSurfaceH = height;
            logPipDiag("surfaceChanged");
            // fix15：surface 尺寸一变就把新尺寸告诉 MPV（官方做法，见
            // setMpvSurfaceSize），让 VO 按新尺寸重算 viewport。
            // fix19：设完立刻读回验证，VO 没跟上就切 vo 重建 VO。
            setMpvSurfaceSize(width, height);
            switchVoForPip(width, height);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        try {
            if (mpv != null) mpv.detachSurface();
        } catch (Throwable ignored) {
        }
    }

    // bg-home-fix1: 按系统四方键/主页离开时自动后台播放
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // a=lz 打开插件窗体不算切后台：暂停等回来，不进后台播放。
        if (openingPlugin) return;
        if (fileLoaded && !paused && !bgMode && !isFinishing()) {
            SpiderLog.log("bg-home-fix1 user leave -> background");
            startBackground();
        }
    }

    protected void onPause() {
        super.onPause();
        recordPlayHistory(); // play-history-fix1
        // fix16（B）：先记一次回调时的真实状态，下轮日志定“关小窗后声音
        // 还在播”到底是哪条路漏了暂停（onPause 早退 / 没走到 onStop）。
        boolean inPipPause = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                inPipPause = isInPictureInPictureMode();
            } catch (Throwable ignored) {
            }
        }
        SpiderLog.log("native mpvplayer onPause inPip=" + inPipPause + " bgMode=" + bgMode);
        // 第 7 期 fix8：进小窗也会触发 onPause，小窗里要继续播（照搬老播放页）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode()) {
            SpiderLog.log("native mpvplayer onPause in PiP, keep playing");
            return;
        }
        // 第 8 期：后台模式也一样——切后台时 onPause 触发，但不要暂停。
        if (bgMode) {
            SpiderLog.log("native mpvplayer onPause in bgMode, keep playing");
            return;
        }
        if (fileLoaded && !paused) {
            if (isExoActive()) {
                try {
                    exoPlayer.setPlayWhenReady(false);
                    pausedByLifecycle = true;
                } catch (Throwable ignored) {
                }
            } else if (mpv != null) {
                try {
                    mpv.setPropertyBoolean("pause", true);
                    pausedByLifecycle = true;
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * fix16（B）：点小窗 X 关闭时，onPause 跑在 isInPictureInPictureMode()
     * 还是 true 的时候，它的“小窗里继续播”早退会跳过暂停；Activity 随后
     * 被停掉/退后台却没 pause 也没销毁，声音就一直播到整个应用被关。
     * onStop 是最后一道关：不在小窗、不是后台模式时，在这里补暂停；
     * finishing 时直接销毁 MPV。后台模式（bgMode）和小窗里不暂停，
     * 正常退出小窗（回前台）也不经过 onStop，不影响正常播放。
     */
    @Override
    protected void onStop() {
        super.onStop();
        boolean inPipStop = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                inPipStop = isInPictureInPictureMode();
            } catch (Throwable ignored) {
            }
        }
        SpiderLog.log("native mpvplayer onStop inPip=" + inPipStop
                + " bgMode=" + bgMode + " finishing=" + isFinishing());
        if (inPipStop) stoppedInPip = true;
        if (isFinishing()) {
            destroyMpv();
            return;
        }
        if (!inPipStop && !bgMode && fileLoaded && !paused) {
            if (isExoActive()) {
                try {
                    exoPlayer.setPlayWhenReady(false);
                    pausedByLifecycle = true;
                    SpiderLog.log("native mpvplayer onStop paused media3");
                } catch (Throwable ignored) {
                }
            } else if (mpv != null) {
                try {
                    mpv.setPropertyBoolean("pause", true);
                    pausedByLifecycle = true;
                    SpiderLog.log("native mpvplayer onStop paused");
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        openingPlugin = false;
        // 第 8 期：从后台回来，清掉后台模式、撤掉通知。
        if (bgMode) {
            bgMode = false;
            stopBgKeepAlive();
            cancelBgNotification();
            // 回前台同步后台期间切到的集（标题/选集高亮/按钮）。
            updateTitle();
            renderEpsGrid();
            updatePlayBtn();
            SpiderLog.log("player-bg-next-fix1 background off, resumed ep="
                    + epName + " idx=" + epIndex);
        }
        if (pausedByLifecycle && !DlnaCast.isCasting()) {
            if (isExoActive()) {
                try {
                    exoPlayer.setPlayWhenReady(true);
                    pausedByLifecycle = false;
                    paused = false;
                    updatePlayBtn();
                } catch (Throwable ignored) {
                }
            } else if (mpv != null) {
                try {
                    mpv.setPropertyBoolean("pause", false);
                    pausedByLifecycle = false;
                    paused = false;
                    updatePlayBtn();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // 预见性返回（Android 13+）：新系统默认开启后系统不再分发
    // onBackPressed，只调注册的 OnBackInvokedCallback，没注册就直接
    // finish。API 33+ 注册回调、旧系统走 onBackPressed，两条路统一进
    // handleBackPressed（照影视主页 SpiderHomeActivity 已验证模式）。
    // Manifest 里本 Activity 已声明 enableOnBackInvokedCallback=true。
    private void registerBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return;
        backCallback = new OnBackInvokedCallback() {
            @Override
            public void onBackInvoked() {
                if (!handleBackPressed()) finish();
            }
        };
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
    }

    private OnBackInvokedCallback backCallback = null;

    @Override
    public void onBackPressed() {
        if (!handleBackPressed()) super.onBackPressed();
    }

    private boolean handleBackPressed() {
        // 第 9 期：全屏时返回键先退全屏（TVBox 做法），再按一次才退出。
        if (fullscreenMode != 0) {
            exitFullscreen();
            return true;
        }
        destroyMpv();
        return false;
    }

    /** 销毁 MPV 实例（只能在主线程调，不能在观察者回调里调）。 */
    private void destroyMpv() {
        if (destroyed) return;
        destroyed = true;
        if (mpv != null) {
            try {
                if (observer != null) mpv.removeObserver(observer);
            } catch (Throwable ignored) {
            }
            try {
                mpv.detachSurface();
            } catch (Throwable ignored) {
            }
            try {
                mpv.destroy();
            } catch (Throwable ignored) {
            }
            mpv = null;
        }
    }

    @Override
    protected void onDestroy() {
        recordPlayHistory(); // play-history-fix1
        if (backCallback != null && Build.VERSION.SDK_INT >= 33) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            } catch (Throwable ignored) {
            }
            backCallback = null;
        }
        DlnaCast.stopQuietly();
        // fix16（B）：记一次销毁时的 finishing，下轮日志定回调顺序。
        SpiderLog.log("native mpvplayer onDestroy finishing=" + isFinishing());
        // sniff-cdrm-js: stop page forwarding + unmute the page.
        if (cdrmJs) {
            try { com.github.warren_bank.webmonkey.CdrmMseStream.stop(); }
            catch (Throwable ignored) {}
        }
        // fix58：退出播放，停掉无用的预取线程，清掉本集的中继登记。
        try {
            SpiderEpisodePrefetch.cancelAll();
        } catch (Throwable ignored) {
        }
        try {
            SpiderEpisodePrefetch.unregisterRelay(siteKey, epUrl);
        } catch (Throwable ignored) {
        }
        // 第 8 期：进度轮询和自动隐藏的 Handler 必须在这里撤掉，不许泄漏。
        handler.removeCallbacks(progressUpdater);
        handler.removeCallbacks(historyRecorder); // play-history-fix1
        handler.removeCallbacks(hideControlsRunnable);
        handler.removeCallbacks(themeRotateRunnable);
        // 语音转文字：先把记录存进文件，再停识别、释放模型。
        try { sttAiFlush(); saveSttTxt(false); } catch (Throwable ignored) {}
        try {
            if (stt != null) stt.release();
        } catch (Throwable ignored) {
        }
        stt = null;
        sttRunning = false;
        stopBgKeepAlive();
        cancelBgNotification();
        destroySniffer();
        releaseExoPlayer();
        destroyMpv();
        SpiderLog.log("native mpvplayer onDestroy destroyMpv called");
        super.onDestroy();
    }
}

