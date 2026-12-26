package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.Rational;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import com.github.warren_bank.webmonkey.spider.SpiderHelper;
import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderPlayerPrefs;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Tracks;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.TrackSelectionDialogBuilder;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Default video player: Media3 / ExoPlayer.
 *
 * Receives a media URL (plus the page URL, User-Agent and cookies of the originating
 * WebView) and plays it full screen. Playback is handed over from the WebView by the
 * injected script, so http(s) media never goes through the WebView's built-in player.
 */
@UnstableApi
public class Media3PlayerActivity extends Activity {

  private static final String TAG = "Media3Player";

  public static final String EXTRA_URL            = "media3.url";
  public static final String EXTRA_REFERER        = "media3.referer";
  public static final String EXTRA_USER_AGENT     = "media3.user_agent";
  public static final String EXTRA_COOKIE         = "media3.cookie";
  public static final String EXTRA_TITLE          = "media3.title";
  public static final String EXTRA_POSTER         = "media3.poster";
  public static final String EXTRA_MIME           = "media3.mime";
  public static final String EXTRA_SUBTITLE       = "media3.subtitle";
  public static final String EXTRA_POSITION       = "media3.position";
  public static final String EXTRA_DURATION       = "media3.duration";
  public static final String EXTRA_DESC           = "media3.desc";
  public static final String EXTRA_SOURCE         = "media3.source";
  // sniff-eps-display-fix1: sniff-list snapshot rows for 分集 display
  public static final String EXTRA_EP_URLS        = "media3.ep_urls";
  public static final String EXTRA_EP_TITLES      = "media3.ep_titles";
  public static final String EXTRA_EP_DESCS       = "media3.ep_descs";
  public static final String EXTRA_EP_SOURCES     = "media3.ep_sources";
  public static final String EXTRA_EP_POSTERS     = "media3.ep_posters";
  public static final String EXTRA_EP_DURS        = "media3.ep_durs";
  public static final String EXTRA_EP_INDEX       = "media3.ep_index";
  // sniff-album-fix6: tile message id for placeholder album rows
  public static final String EXTRA_EP_MIDS        = "media3.ep_mids";

  // 蜘蛛播放页交过来时带的集信息（和 SpiderMpvPlayerActivity 收的 key 同名），
  // 用来在“用 mpv 播放”时原样交回去。不是从蜘蛛来的就没有这些 extra。
  public static final String EXTRA_SPIDER_SITEKEY    = "siteKey";
  public static final String EXTRA_SPIDER_FLAG        = "flag";
  public static final String EXTRA_SPIDER_EPURL       = "epUrl";
  public static final String EXTRA_SPIDER_TITLE       = "title";
  public static final String EXTRA_SPIDER_EPNAME      = "epName";
  public static final String EXTRA_SPIDER_EPS         = "eps";
  public static final String EXTRA_SPIDER_EPINDEX     = "epIndex";
  public static final String EXTRA_SPIDER_SOURCES     = "sources";
  public static final String EXTRA_SPIDER_SRCIDX      = "srcIdx";
  public static final String EXTRA_SPIDER_VODCONTENT  = "vodContent";
  public static final String EXTRA_SPIDER_VODAREA     = "vodArea";
  public static final String EXTRA_SPIDER_VODACTOR    = "vodActor";
  public static final String EXTRA_SPIDER_VODYEAR     = "vodYear";
  public static final String EXTRA_SPIDER_VODDIRECTOR = "vodDirector";

  private static final String STATE_POSITION      = "media3.state.position";
  private static final String STATE_RESIZE        = "media3.state.resize";

  private static final int RESIZE_FIT  = AspectRatioFrameLayout.RESIZE_MODE_FIT;
  private static final int RESIZE_FILL = AspectRatioFrameLayout.RESIZE_MODE_FILL;
  private static final int RESIZE_ZOOM = AspectRatioFrameLayout.RESIZE_MODE_ZOOM;

  private ExoPlayer player;
  // home-sound-fix1: 主页显示时暂停嗅探播放器
  private static java.lang.ref.WeakReference<Media3PlayerActivity> sInstance;
  public static void pauseForHome() {
    Media3PlayerActivity a = sInstance == null ? null : sInstance.get();
    if (a == null) {
      com.github.warren_bank.webmonkey.spider.SpiderLog.log(
          "home-sound-fix1 media3 player none");
      return;
    }
    a.runOnUiThread(new Runnable() { @Override public void run() {
      boolean playing = false;
      try { playing = a.player != null && a.player.isPlaying(); } catch (Throwable ignored) {}
      try { if (a.player != null) a.player.setPlayWhenReady(false); } catch (Throwable ignored) {}
      Media3BackgroundService.stop(a);
      com.github.warren_bank.webmonkey.spider.SpiderLog.log(
          "home-sound-fix1 media3 paused wasPlaying=" + playing);
    }});
  }
  private PlayerView playerView;
  private TextView statusView;
  private GestureDetector gestureDetector;

  private String mediaUrl;
  private String mimeType;
  private long startPositionMs;
  // sniff-fit-default-fix1: 默认自适应（FIT 完整画面），
  // 不用裁剪；高窗口一出来就高保留。
  private int resizeMode = RESIZE_FIT;
  private boolean wasPlayingBeforeError;
  // sniff-live-greenfix: hw decoder green/mosaic on sniffed live HLS
  // (mid-GOP start, slow segments) -> retry once preferring software.
  private boolean preferSoftwareDecoder = false;
  private boolean decoderRetried = false;
  private int tgRetryCount = 0; // tg-takeover-fix2
  // sniff-live-mpvfallback: three-stage ladder for sniffed live HLS --
  // software decoder (softfix default) -> hardware decoder -> mpv page.
  // The soft decoder died with ERROR_CODE_UNSPECIFIED on CCTV live and
  // the page just sat on the failure status; never stop there again.
  private boolean hardwareFallback = false;
  private boolean mpvFallbackDone = false;
  // sniff-live-videofix: audio plays but no picture (hw decoder black
  // screen with no error, or video track never selected). Watch for
  // the first rendered frame; on timeout retry software once.
  private boolean firstFrameRendered = false;
  private boolean videoWatchdogArmed = false;
  private final Handler videoHandler = new Handler(Looper.getMainLooper());
  private final Runnable videoWatchdog = new Runnable() {
    @Override
    public void run() {
      videoWatchdogArmed = false;
      if (firstFrameRendered || player == null) return;
      if (!player.isPlaying()) return;
      boolean hasVideo = false;
      try {
        Tracks tracks = player.getCurrentTracks();
        for (Tracks.Group group : tracks.getGroups()) {
          if (group.getType() == C.TRACK_TYPE_VIDEO && group.isSelected()) {
            hasVideo = true;
            break;
          }
        }
      } catch (Throwable ignored) {
      }
      SpiderLog.log("sniff-live-videofix no first frame hasVideo=" + hasVideo
          + " soft=" + preferSoftwareDecoder);
      if (!decoderRetried) {
        decoderRetried = true;
        // sniff-live-mpvfallback: flip to the other decoder once
        // (HLS starts software, so this is the hardware retry).
        preferSoftwareDecoder = !preferSoftwareDecoder;
        hardwareFallback = !preferSoftwareDecoder;
        firstFrameRendered = false;
        if (isHlsUrl(mediaUrl)) startPositionMs = 0L;
        SpiderLog.log("sniff-live-mpvfallback no frame, retry soft="
            + preferSoftwareDecoder);
        releasePlayer();
        initPlayer();
      } else if (isHlsUrl(mediaUrl)) {
        switchToMpvFallback("no first frame");
      } else {
        showStatus("有声音没画面：软解也未出画\n点一下重试，按返回键退出");
      }
    }
  };

  // 从蜘蛛播放页交过来时为 true（带了 siteKey + epUrl），右上角出现“用 mpv 播放”。
  private boolean fromSpider = false;
  // sniff-cdrm-webonly: CCTV CDRM scrambled HLS, web player only.
  // sniff-cdrm-udrm: stays true while probing / on probe failure so
  // the scrambled URL never reaches a native player; cleared only
  // after mediaUrl is swapped to a verified udrm playlist.
  private boolean cdrmWebOnly = false;
  private volatile boolean cdrmUdrmCancelled = false;
  // sniff-cdrm-js: descrambled audio fMP4 proxy URL for mpv audio-add.
  private String cdrmAudioUrl = null;

  // 全屏状态：默认 false = 原始比例（FIT），不拉伸。点控制条的全屏按钮后
  // 才进智能全屏：按视频宽高比横屏或竖屏 + 铺满（FILL）。
  private boolean isFullscreen = false;
  // sniff-back-fix1: predictive-back callback + dedupe stamp so
  // callback / onBackPressed / virtual KEYCODE_BACK for one press
  // are handled exactly once.
  private OnBackInvokedCallback backCallback = null;
  private long lastBackHandledAt = 0L;

  // 播放页布局：上面是视频窗口（videoContainer），下面是信息区
  //（infoArea：标题 + 功能按钮行）。默认视频只占一个窗口（按视频比例
  // 算高度，最高不超过屏高的 72%），点全屏才铺满整个屏。
  private FrameLayout videoContainer;
  private LinearLayout infoArea;
  private ScrollView infoScroll;
  private TextView titleView;
  private TextView btnPip;      // ❐ 小窗（并进现有控制条，对齐影视页）
  private TextView btnSettings; // ⚙ 设置（并进现有控制条，其余功能都在弹窗里）
  private TextView btnAspect;   // 比例快捷图标（同影视页控制条末尾）
  private TextView btnFullscreen; // ⛶ 全屏（自有按钮，不依赖 exo_fullscreen 是否可见）
  private TextView btnCast; // dlna-cast-fix1 投屏（控制条可见，不藏菜单）
  private TextView infoLineView; // 分辨率/时长/引擎一行
  private float playbackSpeed = 1.0f;
  private boolean inPip = false;

  // 蜘蛛播放页的详情和选集（只在 fromSpider 时有）：详情是标题下面那两行
  //（年份/地区/演员/导演 + 简介），选集是横向滚动的一排集按钮，点一下换集。
  private TextView metaView;
  private TextView descView;
  private LinearLayout epsSection;
  private TextView epsTitle;
  private HorizontalScrollView epsScroll;
  private LinearLayout epsRow;
  private ArrayList<SpiderHelper.Episode> epsList;
  // sniff-eps-display-fix1: sniffed 分集 display rows
  // [url,title,desc,source,durMs,poster], snapshot at launch only
  private ArrayList<String[]> sniffEps;
  private int sniffEpIndex = -1;
  private boolean sniffAutoNextDone = false;
  private boolean pauseForCast = false; // dlna-cast-next-fix1
  private TextView sniffIntroView;
  private LinearLayout sniffEpsRowView;
  // sniff-eps-sort-fix1: 分集顺序/逆序 display + auto-next
  // direction, persisted across launches.
  private boolean sniffEpsReverse = false;
  private Button sniffEpsSortBtn;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    sInstance = new java.lang.ref.WeakReference<Media3PlayerActivity>(this);
    registerBackCallback();

    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    // 注意：这里不再强制全屏沉浸。播放页默认是“窗口模式”（视频在上面的
    // 窗口里，下面是标题和功能按钮），状态栏正常显示；点全屏才进沉浸全屏。
    // 清单里的主题也从 Fullscreen 改成了 NoTitleBar。

    mediaUrl = getIntent().getStringExtra(EXTRA_URL);
    if (mediaUrl == null || mediaUrl.trim().isEmpty()) {
      finish();
      return;
    }
    mediaUrl = mediaUrl.trim();
    mimeType = normalizeMimeType(getIntent().getStringExtra(EXTRA_MIME));
    startPositionMs = Math.max(0L, getIntent().getLongExtra(EXTRA_POSITION, 0L));

    // 蜘蛛播放页交过来的才带 siteKey + epUrl，浏览器视频没有这两项。
    String spiderSiteKey = getIntent().getStringExtra(EXTRA_SPIDER_SITEKEY);
    String spiderEpUrl = getIntent().getStringExtra(EXTRA_SPIDER_EPURL);
    fromSpider = spiderSiteKey != null && !spiderSiteKey.isEmpty()
            && spiderEpUrl != null && !spiderEpUrl.isEmpty();
    sniffEps = parseSniffEps(getIntent());
    sniffEpIndex = getIntent().getIntExtra(EXTRA_EP_INDEX, -1);
    if (sniffEpIndex < -1 || sniffEpIndex >= sniffEps.size()) sniffEpIndex = -1;
    if (!fromSpider && sniffEps.size() > 1) {
      SpiderLog.log("sniff-eps-display-fix1 episodes=" + sniffEps.size()
              + " index=" + sniffEpIndex);
    }

    // sniff-fit-default-fix1: remembered choice via v2 key;
    // the old crop default was never a user choice, so it
    // is ignored once and the default is 适应 (FIT).
    resizeMode = getSharedPreferences("media3_sniff",
            android.content.Context.MODE_PRIVATE)
        .getInt("resize_mode_v2", RESIZE_FIT);
    if (savedInstanceState != null) {
      startPositionMs = Math.max(startPositionMs, savedInstanceState.getLong(STATE_POSITION, 0L));
      resizeMode = savedInstanceState.getInt(STATE_RESIZE, resizeMode);
    }

    // sniff-cdrm-webonly: CCTV cdrm HLS segments are scrambled by
    // CCTV's own CDRM (no EXT-X-KEY in the playlist; the web player
    // descrambles in page JS/WASM). Native media3/mpv only render
    // green mosaic on it, so the cdrm URL itself must never reach
    // a native player.
    // sniff-cdrm-udrm: the same official liveHtml5 response also
    // lists an unscrambled udrm variant (hls1/hls4 udrmld<channel>
    // vs hls2 cdrmld<channel>), just on a different CDN host/path
    // (cpud/ldncctvcpud vs wbcd/ldncctvwbcd). Probe constructed
    // udrm candidates in the background first; a verified playlist
    // plays natively via the sniffed-HLS direct-mpv path below,
    // and only total probe failure goes back to the web page.
    if (!fromSpider && isCdrmUrl(mediaUrl)) {
      // sniff-cdrm-udrm-fix1: webonly2 sent every cdrm sniff
      // straight back to the page and the udrm probe below was
      // never called, so CCTV live could not play natively at
      // all. Probe the unscrambled udrm variant first; only
      // total probe failure goes back to the web page.
      cdrmWebOnly = true;
      buildUi();
      showStatus("央视加密流，正在截取网页解扰后的流…");
      SpiderLog.log("sniff-cdrm-mse-fix6 intercept mse stream");
      startCdrmJs();
      return;
    }

    buildUi();
    // sniff-hls-directmpv: browser-sniffed HLS always goes
    // straight to mpv, no live/VOD verdict. Manifest probing
    // misjudged CCTV live (dur=2923 segs=731 endList=true) and
    // Media3 renders it green/mosaic; mpv plays it. Spider
    // handovers keep their own engine choice.
    if (!fromSpider && isHlsUrl(mediaUrl)) {
      SpiderLog.log("sniff-hls-directmpv sniffed hls direct to mpv");
      switchToMpvFallback("sniffed hls direct");
    }
  }

  private void applyImmersiveMode() {
    getWindow().setFlags(
      WindowManager.LayoutParams.FLAG_FULLSCREEN,
      WindowManager.LayoutParams.FLAG_FULLSCREEN
    );
    getWindow().getDecorView().setSystemUiVisibility(
      View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_FULLSCREEN
        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    );
  }

  /** 退出沉浸：清掉全屏标志，把状态栏和导航栏显示出来。 */
  private void exitImmersiveMode() {
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
    getWindow().getDecorView().setSystemUiVisibility(
      View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    );
  }

  /** 按当前状态摆系统栏：全屏就沉浸，窗口/小窗就正常显示状态栏。 */
  private void applyUiMode() {
    if (isFullscreen) {
      applyImmersiveMode();
    } else {
      exitImmersiveMode();
    }
  }

  private void buildUi() {
    // 根布局：竖向两段——上面视频窗口，下面信息区（标题 + 功能按钮）。
    // 不再是全屏独占的播放器：视频先待在原来的窗口里，点全屏才放大。
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.BLACK);

    // --- 上：视频窗口 ---
    videoContainer = new FrameLayout(this);
    videoContainer.setBackgroundColor(Color.BLACK);
    // sniff-window-crop-fix1: 一打开就是高窗口，初始布局直接定高，
    // 不等视频尺寸回调后再变大。
    int initialWindowH = defaultWindowHeight();
    videoContainer.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, initialWindowH));
    SpiderLog.log("sniff-window-crop-fix1 initial windowH=" + initialWindowH
        + " resize=fit-default");
    root.addView(videoContainer);

    // sniff-live-videofix2: inflate so app:surface_type="texture_view"
    // applies (media3 1.5.1 has no PlayerView.setSurfaceType()).
    playerView = (PlayerView) LayoutInflater.from(this)
      .inflate(R.layout.view_media3_player, videoContainer, false);
    playerView.setLayoutParams(new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT,
      ViewGroup.LayoutParams.MATCH_PARENT
    ));
    playerView.setUseController(true);
    playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING);
    playerView.setKeepContentOnPlayerReset(true);
    playerView.setResizeMode(resizeMode);
    playerView.setFocusable(true);
    // 控制条右下角的全屏按钮：点一下智能全屏（按视频横竖屏 + 铺满），
    // 再点一下回到原始比例。注意：这里要的是 FullscreenButtonClickListener，
    // 不是普通的 OnClickListener（传 OnClickListener 编译不过）。
    playerView.setFullscreenButtonClickListener(new PlayerView.FullscreenButtonClickListener() {
      @Override
      public void onFullscreenButtonClick(boolean isFullscreen) {
        setFullscreen(isFullscreen);
      }
    });
    videoContainer.addView(playerView);

    statusView = new TextView(this);
    statusView.setTextColor(Color.WHITE);
    statusView.setTextSize(15f);
    statusView.setGravity(Gravity.CENTER);
    statusView.setPadding(48, 48, 48, 48);
    statusView.setVisibility(View.GONE);
    FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT,
      ViewGroup.LayoutParams.WRAP_CONTENT,
      Gravity.CENTER
    );
    videoContainer.addView(statusView, statusParams);
    statusView.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        retry();
      }
    });

    // sniff-player-align-fix2: merge shortcut icons into the existing
    // PlayerView controller bottom bar (same row/order/style as spider
    // player: ... [⚙][fullscreen][❐][aspect]), visible in window mode
    // too, not a separate top overlay only seen in fullscreen. Rest
    // (quality/speed/background/info/mpv) stays in settings dialog.
    addControllerIcons();
    // controller may inflate after setPlayer; hide gear again then
    playerView.post(new Runnable() {
      @Override public void run() { hideExoSettings(); }
    });
    playerView.showController();

    // --- 下：信息区（标题 + 功能按钮行）---
    infoArea = new LinearLayout(this);
    infoArea.setOrientation(LinearLayout.VERTICAL);
    infoArea.setBackgroundColor(Color.BLACK);
    infoArea.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    // sniff-detail-ui-fix1: info area scrolls like spider detail page
    infoScroll = new ScrollView(this);
    infoScroll.setBackgroundColor(Color.BLACK);
    infoScroll.setFillViewport(true);
    infoScroll.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    infoScroll.addView(infoArea);
    root.addView(infoScroll);

    // sniff-no-poster-fix1: no poster image area (wastes space, often
    // missing); header is just big title + source/duration pill.
    String title = getIntent().getStringExtra(EXTRA_TITLE);
    if (title == null || title.isEmpty()) {
      try { title = Uri.parse(mediaUrl).getHost(); } catch (Throwable ignored) {}
      if (title == null || title.isEmpty()) title = mediaUrl;
    }
    LinearLayout header = new LinearLayout(this);
    header.setOrientation(LinearLayout.VERTICAL);
    header.setBackgroundColor(Color.BLACK);
    header.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    LinearLayout headerText = new LinearLayout(this);
    headerText.setOrientation(LinearLayout.VERTICAL);
    headerText.setPadding(dp(16), dp(12), dp(16), dp(14));
    headerText.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    titleView = new TextView(this);
    titleView.setText(title);
    titleView.setTextColor(Color.WHITE);
    titleView.setTextSize(21f);
    titleView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    titleView.setMaxLines(2);
    titleView.setEllipsize(TextUtils.TruncateAt.END);
    headerText.addView(titleView);
    String pillSrc = getIntent().getStringExtra(EXTRA_SOURCE);
    String pillRef = getIntent().getStringExtra(EXTRA_REFERER);
    String pillHost = "";
    try { pillHost = Uri.parse(pillRef == null || pillRef.isEmpty() ? mediaUrl : pillRef).getHost(); } catch (Throwable ignored) {}
    StringBuilder pill = new StringBuilder();
    if (pillSrc != null && !pillSrc.trim().isEmpty()) pill.append(pillSrc.trim());
    if (pillHost != null && !pillHost.isEmpty() && pill.indexOf(pillHost) < 0) {
      if (pill.length() > 0) pill.append("  ·  ");
      pill.append(pillHost);
    }
    long pillDur = getIntent().getLongExtra(EXTRA_DURATION, 0L);
    if (pillDur > 0) {
      if (pill.length() > 0) pill.append("  ·  ");
      pill.append(fmtDuration(pillDur));
    }
    if (pill.length() > 0) {
      TextView pillView = new TextView(this);
      pillView.setText(pill.toString());
      pillView.setTextColor(0xFFDDDDDD);
      pillView.setTextSize(12.5f);
      pillView.setPadding(dp(10), dp(4), dp(10), dp(4));
      GradientDrawable pillBg = new GradientDrawable();
      pillBg.setColor(0x66000000);
      pillBg.setCornerRadius(dp(12));
      pillBg.setStroke(1, 0x55FFFFFF);
      pillView.setBackground(pillBg);
      LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      pillLp.topMargin = dp(8);
      pillView.setLayoutParams(pillLp);
      headerText.addView(pillView);
    }
    header.addView(headerText);
    infoArea.addView(header);
    SpiderLog.log("sniff-no-poster-fix1 header titleLen=" + title.length());

    infoLineView = new TextView(this);
    infoLineView.setTextColor(0xFFBBBBBB);
    infoLineView.setTextSize(13f);
    infoLineView.setPadding(32, 4, 32, 12);
    infoLineView.setText("Media3 · 等待起播");
    infoArea.addView(infoLineView);

    // sniff-eps-display-fix1: 分集 row = sniff list snapshot as-is,
    // above intro. Display + tap-to-switch only; nothing here
    // feeds back into sniffing, direct launch or the relay.
    if (!fromSpider && sniffEps != null && sniffEps.size() > 1) {
      // sniff-eps-video-only-fix1: multi-video grid order is
      // the reverse of the real episode order, so the default
      // is now 逆序. One-time correction: the old eps_reverse
      // value (written under the wrong default) is ignored
      // once via the v2 key; toggling after this is remembered
      // as before.
      sniffEpsReverse = getSharedPreferences("media3_sniff",
              android.content.Context.MODE_PRIVATE)
          .getBoolean("eps_reverse_v2", true);
      LinearLayout epsHeadRow = new LinearLayout(this);
      epsHeadRow.setOrientation(LinearLayout.VERTICAL);
      epsHeadRow.setPadding(dp(16), dp(10), dp(16), dp(4));
      LinearLayout epsTitleRow = new LinearLayout(this);
      epsTitleRow.setOrientation(LinearLayout.HORIZONTAL);
      epsTitleRow.setGravity(Gravity.CENTER_VERTICAL);
      TextView epsHead = new TextView(this);
      epsHead.setText("分集 (" + sniffEps.size() + ")");
      epsHead.setTextColor(Color.WHITE);
      epsHead.setTextSize(15f);
      epsHead.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      epsTitleRow.addView(epsHead, new LinearLayout.LayoutParams(
          0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
      // sniff-eps-sort-fix1: 顺序/逆序 toggle. Only display
      // order and auto-next direction change; episode identity
      // (real index/tile mid) never moves, current stays blue.
      sniffEpsSortBtn = new Button(this);
      sniffEpsSortBtn.setText(sniffEpsReverse ? "逆序" : "顺序");
      sniffEpsSortBtn.setTextSize(13f);
      sniffEpsSortBtn.setAllCaps(false);
      sniffEpsSortBtn.setMinWidth(dp(64));
      sniffEpsSortBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
      sniffEpsSortBtn.setBackgroundColor(0xFF222222);
      sniffEpsSortBtn.setTextColor(Color.WHITE);
      sniffEpsSortBtn.setOnClickListener(new View.OnClickListener() {
        @Override public void onClick(View v) {
          sniffEpsReverse = !sniffEpsReverse;
          getSharedPreferences("media3_sniff",
                  android.content.Context.MODE_PRIVATE)
              .edit().putBoolean("eps_reverse_v2", sniffEpsReverse)
              .apply();
          sniffEpsSortBtn.setText(sniffEpsReverse ? "逆序" : "顺序");
          SpiderLog.log("sniff-eps-video-only-fix1 reverse="
                  + sniffEpsReverse + " index=" + sniffEpIndex);
          renderSniffEpsRow();
        }
      });
      epsTitleRow.addView(sniffEpsSortBtn);
      epsTitleRow.setPadding(0, 0, 0, dp(8));
      epsHeadRow.addView(epsTitleRow);
      HorizontalScrollView epsScrollView = new HorizontalScrollView(this);
      epsScrollView.setHorizontalScrollBarEnabled(false);
      LinearLayout row = new LinearLayout(this);
      row.setOrientation(LinearLayout.HORIZONTAL);
      sniffEpsRowView = row;
      renderSniffEpsRow();
      epsScrollView.addView(row, new ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT));
      epsHeadRow.addView(epsScrollView);
      infoArea.addView(epsHeadRow);
    }

    // sniff-detail-ui-fix1: intro card like spider detail synopsis
    if (!fromSpider) {
      TextView introHead = new TextView(this);
      introHead.setText("简介");
      introHead.setTextColor(Color.WHITE);
      introHead.setTextSize(15f);
      introHead.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      introHead.setPadding(dp(16), dp(14), dp(16), dp(6));
      infoArea.addView(introHead);
      String introDesc = getIntent().getStringExtra(EXTRA_DESC);
      // sniff-intro-eps-fix3: empty EXTRA_DESC but current 分集 row
      // carries the caption; show that instead of 暂无简介.
      if ((introDesc == null || introDesc.trim().isEmpty())
          && sniffEps != null && sniffEpIndex >= 0
          && sniffEpIndex < sniffEps.size()
          && sniffEps.get(sniffEpIndex).length > 2) {
        introDesc = sniffEps.get(sniffEpIndex)[2];
      }
      final TextView introView = new TextView(this);
      sniffIntroView = introView;
      introView.setText(introDesc != null && !introDesc.trim().isEmpty()
          ? introDesc.trim() : "暂无简介");
      introView.setTextColor(0xFFCCCCCC);
      introView.setTextSize(14f);
      introView.setLineSpacing(0f, 1.25f);
      introView.setMaxLines(6);
      introView.setEllipsize(TextUtils.TruncateAt.END);
      introView.setPadding(dp(14), dp(12), dp(14), dp(12));
      GradientDrawable cardBg = new GradientDrawable();
      cardBg.setColor(0xFF1A1A1A);
      cardBg.setCornerRadius(dp(12));
      cardBg.setStroke(1, 0xFF333333);
      introView.setBackground(cardBg);
      LinearLayout.LayoutParams introLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      introLp.setMargins(dp(16), 0, dp(16), dp(16));
      introView.setLayoutParams(introLp);
      introView.setOnClickListener(new View.OnClickListener() {
        @Override public void onClick(View v) {
          boolean folded = introView.getMaxLines() == 6;
          introView.setMaxLines(folded ? Integer.MAX_VALUE : 6);
          introView.setEllipsize(folded ? null : TextUtils.TruncateAt.END);
        }
      });
      infoArea.addView(introView);
      String srcName = getIntent().getStringExtra(EXTRA_SOURCE);
      SpiderLog.log("sniff-detail-ui-fix1 intro source=" + (srcName == null ? 0 : srcName.length())
          + " descLen=" + (introDesc == null ? 0 : introDesc.length())
          + " sniff-intro-eps-fix3 eps="
          + (sniffEps == null ? 0 : sniffEps.size()));
    }

    // --- 详情（只在蜘蛛播放页有）：年份/地区/演员/导演 + 简介 ---
    if (fromSpider) {
      String meta = buildMetaLine();
      if (meta != null && !meta.isEmpty()) {
        metaView = new TextView(this);
        metaView.setText(meta);
        metaView.setTextColor(0xFFBBBBBB);
        metaView.setTextSize(13f);
        metaView.setMaxLines(1);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        metaView.setPadding(32, 12, 32, 4);
        infoArea.addView(metaView);
      }
      String desc = getIntent().getStringExtra(EXTRA_SPIDER_VODCONTENT);
      if (desc != null && !desc.trim().isEmpty()) {
        descView = new TextView(this);
        descView.setText(desc.trim());
        descView.setTextColor(0xFF999999);
        descView.setTextSize(13f);
        descView.setMaxLines(3);
        descView.setEllipsize(TextUtils.TruncateAt.END);
        descView.setPadding(32, 4, 32, 8);
        infoArea.addView(descView);
      }
    }

    // --- 选集（只在蜘蛛播放页且有分集时有）：横向滚动的一排集按钮 ---
    if (fromSpider) {
      epsList = getSpiderEps();
      if (epsList != null && !epsList.isEmpty()) {
        epsSection = new LinearLayout(this);
        epsSection.setOrientation(LinearLayout.VERTICAL);
        epsSection.setPadding(32, 8, 32, 8);
        infoArea.addView(epsSection);

        epsTitle = new TextView(this);
        epsTitle.setText("选集 (" + epsList.size() + ")");
        epsTitle.setTextColor(Color.WHITE);
        epsTitle.setTextSize(14f);
        epsTitle.setPadding(0, 0, 0, 8);
        epsSection.addView(epsTitle);

        epsScroll = new HorizontalScrollView(this);
        epsScroll.setHorizontalScrollBarEnabled(false);
        epsRow = new LinearLayout(this);
        epsRow.setOrientation(LinearLayout.HORIZONTAL);
        epsScroll.addView(epsRow, new ViewGroup.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.WRAP_CONTENT));
        epsSection.addView(epsScroll);
        renderEpsRow();
      }
    }

    setContentView(root);

    // dlna-cast-next-fix1: fresh window woken by sniff after a
    // cast episode switch (auto or manual sim-click): push this
    // episode to the same TV without re-picking the device.
    if (DlnaCast.isCasting() && !DlnaCast.isCastingUrl(mediaUrl)) {
      String castTitle = getIntent().getStringExtra(EXTRA_TITLE);
      SpiderLog.log("dlna-cast-next-fix1 handover arrival epIndex="
              + sniffEpIndex + " title=[" + castTitle + "]");
      DlnaCast.pushNext(this, btnCast, mediaUrl, castTitle,
              castHooks().label(), castListener(), castHooks());
    }

    gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
      @Override
      public boolean onDoubleTap(MotionEvent e) {
        cycleResizeMode();
        return true;
      }
    });

    // returning false keeps every touch visible to PlayerView's own controller
    playerView.setOnTouchListener(new View.OnTouchListener() {
      @Override
      public boolean onTouch(View v, MotionEvent event) {
        gestureDetector.onTouchEvent(event);
        return false;
      }
    });

  }

  /** 控制条快捷图标样式：同影视页 makeIcon（透明底、白字、无按钮框）。 */
  private TextView makeControllerIcon(String text) {
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(20f);
    tv.setTextColor(Color.WHITE);
    tv.setBackgroundColor(0x00000000);
    tv.setGravity(Gravity.CENTER);
    tv.setMinWidth(dp(36));
    tv.setPadding(dp(8), dp(4), dp(8), dp(4));
    return tv;
  }

  private String aspectLabel() {
    return resizeMode == RESIZE_FILL ? "铺满"
        : resizeMode == RESIZE_ZOOM ? "裁剪" : "适应";
  }

  private int exoId(String name) {
    int id = getResources().getIdentifier(name, "id", "androidx.media3.ui");
    if (id <= 0) id = getResources().getIdentifier(name, "id", getPackageName());
    return id;
  }

  private void hideExoSettings() {
    try {
      int id = exoId("exo_settings");
      View gear = id > 0 ? playerView.findViewById(id) : null;
      if (gear != null) gear.setVisibility(View.GONE);
    } catch (Throwable ignored) {}
  }

  // dlna-cast-fix1: 投屏入口。当前地址（含 127.0.0.1 本地代理/TG
  // relay）由 DlnaCast 改写局域网 IP 透传；投屏中手机暂停，停止
  // 投屏按电视进度回手机续播。不动嗅探/分集/简介逻辑。
  private DlnaCast.Listener castListener() {
    return new DlnaCast.Listener() {
      @Override public long currentPositionMs() {
        try {
          return player != null ? Math.max(0L, player.getCurrentPosition()) : 0L;
        } catch (Throwable e) {
          return 0L;
        }
      }
      @Override public void onCastingStarted() {
        pauseForCast = true;
        try {
          if (player != null) player.pause();
        } catch (Throwable ignored) {}
        SpiderLog.log("dlna-cast-next-fix1 sniff player paused for cast epIndex="
                + sniffEpIndex + " urlHead="
                + (mediaUrl == null ? "" : mediaUrl.substring(0,
                        Math.min(60, mediaUrl.length()))));
      }
      @Override public void onCastingStopped(long positionMs) {
        pauseForCast = false;
        try {
          if (player != null) {
            if (positionMs > 0) player.seekTo(positionMs);
            player.play();
          }
        } catch (Throwable ignored) {}
        SpiderLog.log("dlna-cast-next-fix1 sniff player resume posMs=" + positionMs);
      }
    };
  }

  // dlna-cast-next-fix1: TV finished -> existing sniff auto-next
  // flow (sim-click next tile, sniff wakes fresh player, that
  // window pushNext to same TV). Manual tap same path.
  private DlnaCast.Hooks castHooks() {
    return new DlnaCast.Hooks() {
      @Override public boolean hasNext() {
        int next = sniffEpsReverse ? sniffEpIndex - 1 : sniffEpIndex + 1;
        return !fromSpider && sniffEps != null && sniffEpIndex >= 0
                && next >= 0 && next < sniffEps.size();
      }
      @Override public void playNextForCast() {
        int next = sniffEpsReverse ? sniffEpIndex - 1 : sniffEpIndex + 1;
        SpiderLog.log("dlna-cast-next-fix1 cast auto next from=" + sniffEpIndex
                + " to=" + next + " reverse=" + sniffEpsReverse);
        sniffAutoNextDone = false;
        playSniffEpisode(next);
      }
      @Override public String label() {
        String t = getIntent().getStringExtra(EXTRA_TITLE);
        return "第" + (sniffEpIndex + 1) + "集 " + (t == null ? "" : t);
      }
    };
  }

  private void showCastDialog() {
    String title = getIntent().getStringExtra(EXTRA_TITLE);
    DlnaCast.showCast(this, btnCast, mediaUrl, title,
            castListener(), castHooks());
  }

  /** 把 ⚙/❐/比例并进 PlayerView 现有底部控制条（全屏按钮两侧）。 */
  private void addControllerIcons() {
    btnSettings = makeControllerIcon("⚙");
    btnSettings.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) { showSettingsDialog(); }
    });
    // sniff-fullscreen-fix1: own fullscreen button. Log shows icons
    // always take fallback overlay row, which covers media3's
    // exo_fullscreen at bottom-right, so user sees no fullscreen
    // button at all. Same setFullscreen() the exo button calls.
    btnFullscreen = makeControllerIcon("⛶");
    btnFullscreen.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) { setFullscreen(!isFullscreen); }
    });
    btnPip = makeControllerIcon("❐");
    btnPip.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) { enterPip(); }
    });
    // dlna-cast-fix1: 可见投屏按钮，影视/嗅探共用本页控制条。
    btnCast = makeControllerIcon("投屏");
    btnCast.setTextSize(13f);
    DlnaCast.updateButton(btnCast);
    btnCast.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) { showCastDialog(); }
    });
    btnAspect = makeControllerIcon(aspectLabel());
    btnAspect.setTextSize(13f);
    btnAspect.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) { cycleResizeMode(); }
    });
    // sniff-gear-fix1: hide media3's own big settings gear
    // (exo_settings); only our spider-style icons stay. Ids live
    // in the media3 ui package, app package lookup missed them
    // (fallback overlay row overlapping the big gear).
    hideExoSettings();
    try {
      int barId = exoId("exo_bottom_bar");
      int fsId = exoId("exo_fullscreen");
      View barView = barId > 0 ? playerView.findViewById(barId) : null;
      if (barView == null) {
        // controller bar = parent row of fullscreen/settings/time
        String[] anchors = {"exo_fullscreen", "exo_settings", "exo_duration"};
        for (int a = 0; a < anchors.length && barView == null; a++) {
          int aid = exoId(anchors[a]);
          View av = aid > 0 ? playerView.findViewById(aid) : null;
          if (av != null && av.getParent() instanceof LinearLayout) {
            barView = (View) av.getParent();
          }
        }
      }
      if (barView instanceof LinearLayout) {
        LinearLayout bar = (LinearLayout) barView;
        int fsIndex = bar.getChildCount();
        for (int i = 0; i < bar.getChildCount(); i++) {
          if (bar.getChildAt(i).getId() == fsId) { fsIndex = i; break; }
        }
        bar.addView(btnSettings, fsIndex);
        bar.addView(btnCast, fsIndex + 1);
        bar.addView(btnPip, fsIndex + 3);
        bar.addView(btnAspect, fsIndex + 4);
        // sniff-fullscreen-fix1: merged bar keeps exo fullscreen;
        // force it visible (listener already set in buildUi).
        View fsView = fsId > 0 ? bar.findViewById(fsId) : null;
        if (fsView != null) fsView.setVisibility(View.VISIBLE);
        SpiderLog.log("sniff-fullscreen-fix1 icons merged, exo fullscreen visible=" + (fsView != null));
        return;
      }
    } catch (Throwable e) {
      SpiderLog.log("sniff-player-align-fix2 controller merge fail err=" + e);
    }
    // Fallback only if controller layout changes: bottom overlay row.
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
    row.addView(btnSettings);
    row.addView(btnCast);
    row.addView(btnFullscreen);
    row.addView(btnPip);
    row.addView(btnAspect);
    videoContainer.addView(row, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
    SpiderLog.log("sniff-fullscreen-fix1 icons fallback overlay row with own fullscreen");
  }

  /** 窗口高度：一出来就定死为屏宽 3/4（0.75 倍），上限屏高 42%，
   *  给下方标题/分集/简介留滚动空间。画面默认自适应完整显示。 */
  private int defaultWindowHeight() {
    int w = getResources().getDisplayMetrics().widthPixels;
    int h = getResources().getDisplayMetrics().heightPixels;
    int height = w * 3 / 4;
    int maxH = (int) (h * 0.42);
    if (maxH > 0 && height > maxH) height = maxH;
    return height;
  }

  /** 窗口高度固定：一出来多高就一直多高，视频尺寸回调不再改高度，
   *  避免先矮后高跳动。画面默认自适应（FIT）。 */
  private void updateVideoWindowHeight() {
    if (isFullscreen || inPip || videoContainer == null) return;
    int height = defaultWindowHeight();
    SpiderLog.log("sniff-window-crop-fix1 windowH=" + height + " fixed fit-default");
    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) videoContainer.getLayoutParams();
    lp.height = height;
    lp.weight = 0;
    videoContainer.setLayoutParams(lp);
  }


  private void toggleBackgroundPlay() {
    boolean on = !SpiderPlayerPrefs.isBackgroundPlay(this);
    SpiderPlayerPrefs.setBackgroundPlay(this, on);
    Toast.makeText(this,
        on ? "后台播放已开：按 Home 或锁屏，声音继续播" : "后台播放已关",
        Toast.LENGTH_SHORT).show();
  }

  /** 进小窗：按视频比例开画中画。失败就退回普通进小窗，再失败就提示。 */
  private void enterPip() {
    if (player == null) {
      Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
      return;
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      Toast.makeText(this, "系统不支持小窗", Toast.LENGTH_SHORT).show();
      return;
    }
    int vw = 16;
    int vh = 9;
    try {
      int w = player.getVideoSize().width;
      int h = player.getVideoSize().height;
      if (w > 0 && h > 0) {
        vw = w;
        vh = h;
      }
    } catch (Throwable ignored) {
    }
    try {
      PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
          .setAspectRatio(new Rational(vw, vh));
      if (videoContainer != null && videoContainer.getWidth() > 0) {
        Rect rect = new Rect();
        videoContainer.getGlobalVisibleRect(rect);
        if (!rect.isEmpty()) builder.setSourceRectHint(rect);
      }
      PictureInPictureParams params = builder.build();
      enterPictureInPictureMode(params);
    } catch (Throwable e) {
      try {
        enterPictureInPictureMode();
      } catch (Throwable ignored) {
        Toast.makeText(this, "进小窗失败", Toast.LENGTH_SHORT).show();
      }
    }
  }

  @Override
  public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode,
          Configuration newConfig) {
    super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
    inPip = isInPictureInPictureMode;
    if (isInPictureInPictureMode) {
      // 小窗里只留视频：信息区和浮动按钮都藏，控制条也藏，视频窗口铺满小窗。
      if (infoArea != null) (infoScroll != null ? infoScroll : infoArea).setVisibility(View.GONE);
      if (btnSettings != null) btnSettings.setVisibility(View.GONE);
      if (btnPip != null) btnPip.setVisibility(View.GONE);
      if (btnAspect != null) btnAspect.setVisibility(View.GONE);
      if (btnFullscreen != null) btnFullscreen.setVisibility(View.GONE);
      if (btnCast != null) btnCast.setVisibility(View.GONE);
      if (videoContainer != null) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) videoContainer.getLayoutParams();
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.weight = 1f;
        videoContainer.setLayoutParams(lp);
      }
      if (playerView != null) playerView.hideController();
      if (videoContainer != null) {
        videoContainer.postDelayed(new Runnable() {
          @Override public void run() {
            if (videoContainer != null) videoContainer.requestLayout();
            if (playerView != null) playerView.requestLayout();
          }
        }, 500);
      }
    } else {
      // 出小窗：按钮回来；全屏就保持全屏，窗口就恢复窗口高度和信息区。
      if (btnSettings != null) btnSettings.setVisibility(View.VISIBLE);
      if (btnPip != null) btnPip.setVisibility(View.VISIBLE);
      if (btnAspect != null) btnAspect.setVisibility(View.VISIBLE);
      if (btnFullscreen != null) btnFullscreen.setVisibility(View.VISIBLE);
      if (btnCast != null) btnCast.setVisibility(View.VISIBLE);
      if (isFullscreen) {
        if (infoArea != null) (infoScroll != null ? infoScroll : infoArea).setVisibility(View.GONE);
        if (videoContainer != null) {
          LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) videoContainer.getLayoutParams();
          lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
          lp.weight = 1f;
          videoContainer.setLayoutParams(lp);
        }
      } else {
        if (infoArea != null) (infoScroll != null ? infoScroll : infoArea).setVisibility(View.VISIBLE);
        updateVideoWindowHeight();
      }
    }
  }

  /** 倍速：0.5x ~ 2x，选完立即生效，按钮上显示当前倍速。 */
  private void showSpeedDialog() {
    if (player == null) {
      Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
      return;
    }
    final float[] speeds = new float[] { 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f };
    final String[] labels = new String[] { "0.5x", "0.75x", "1x", "1.25x", "1.5x", "2x" };
    int checked = 2; // 默认 1x
    for (int i = 0; i < speeds.length; i++) {
      if (Math.abs(speeds[i] - playbackSpeed) < 0.01f) {
        checked = i;
        break;
      }
    }
    new AlertDialog.Builder(this)
      .setTitle("倍速")
      .setSingleChoiceItems(labels, checked, new android.content.DialogInterface.OnClickListener() {
        @Override
        public void onClick(android.content.DialogInterface dialog, int which) {
          playbackSpeed = speeds[which];
          try {
            player.setPlaybackSpeed(playbackSpeed);
          } catch (Throwable ignored) {
          }
          dialog.dismiss();
        }
      })
      .show();
  }

  private void cycleResizeMode() {
    // sniff-fit-default-fix1: 默认适应，点按顺序
    // 适应 -> 裁剪 -> 铺满 -> 适应，选择记住。
    if (resizeMode == RESIZE_FIT) {
      resizeMode = RESIZE_ZOOM;
    } else if (resizeMode == RESIZE_ZOOM) {
      resizeMode = RESIZE_FILL;
    } else {
      resizeMode = RESIZE_FIT;
    }
    playerView.setResizeMode(resizeMode);
    getSharedPreferences("media3_sniff",
            android.content.Context.MODE_PRIVATE)
        .edit().putInt("resize_mode_v2", resizeMode).apply();

    String label;
    if (resizeMode == RESIZE_FILL) {
      label = "铺满";
    } else if (resizeMode == RESIZE_ZOOM) {
      label = "裁剪放大";
    } else {
      label = "适应";
    }
    if (btnAspect != null) btnAspect.setText(aspectLabel());
    Toast.makeText(this, "画面：" + label, Toast.LENGTH_SHORT).show();
  }

  /**
   * 智能全屏切换（控制条右下角的全屏按钮）。
   * 参数是按钮传过来的目标状态：true = 要进全屏，false = 要退出。
   * 进全屏：信息区藏起来，视频窗口铺满整个屏；先看视频本身的宽高比——
   * 宽的横屏、高的竖屏（短剧竖屏就竖着全屏），再把画面改成铺满（FILL）。
   * 出全屏：回到窗口（信息区回来，视频窗口按比例恢复高度，状态栏也回来）。
   * 默认高窗口 + 自适应（FIT）完整画面。
   */
  private void setFullscreen(boolean fullscreen) {
    isFullscreen = fullscreen;
    if (isFullscreen) {
      if (infoArea != null) (infoScroll != null ? infoScroll : infoArea).setVisibility(View.GONE);
      if (videoContainer != null) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) videoContainer.getLayoutParams();
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.weight = 1f;
        videoContainer.setLayoutParams(lp);
      }
      int vw = 0;
      int vh = 0;
      try {
        if (player != null) {
          vw = player.getVideoSize().width;
          vh = player.getVideoSize().height;
        }
      } catch (Throwable ignored) {
      }
      if (vw > 0 && vh > 0) {
        if (vw > vh) {
          setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else if (vh > vw) {
          setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        }
        // 正方形或拿不到尺寸就不转方向，只铺满。
      }
      resizeMode = RESIZE_FILL;
      playerView.setResizeMode(RESIZE_FILL);
      if (btnAspect != null) btnAspect.setText(aspectLabel());
      applyImmersiveMode();
      Toast.makeText(this, "全屏", Toast.LENGTH_SHORT).show();
    } else {
      if (infoArea != null) (infoScroll != null ? infoScroll : infoArea).setVisibility(View.VISIBLE);
      updateVideoWindowHeight();
      // sniff-fit-default-fix1: 退全屏回高窗口+记住的
      // 画面档位（默认适应），不强制裁剪。
      resizeMode = getSharedPreferences("media3_sniff",
              android.content.Context.MODE_PRIVATE)
          .getInt("resize_mode_v2", RESIZE_FIT);
      playerView.setResizeMode(resizeMode);
      if (btnAspect != null) btnAspect.setText(aspectLabel());
      setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
      exitImmersiveMode();
      Toast.makeText(this, "画面：" + aspectLabel(), Toast.LENGTH_SHORT).show();
    }
    try {
      playerView.setFullscreenButtonState(isFullscreen);
    } catch (Throwable ignored) {
    }
  }


  // sniff-player-ui-fix1：设置弹窗对齐影视页 ⚙（清晰度/倍速/比例/后台/小窗/信息/mpv）
  private void showSettingsDialog() {
    String aspect = resizeMode == RESIZE_FILL ? "铺满"
        : resizeMode == RESIZE_ZOOM ? "裁剪放大" : "适应";
    final String[] items = new String[] {
      "清晰度 / 音轨 / 字幕",
      "倍速（" + playbackSpeed + "x）",
      "画面比例（" + aspect + "）",
      "后台播放（" + (SpiderPlayerPrefs.isBackgroundPlay(this) ? "开" : "关") + "）",
      "小窗", "视频信息", "用 mpv 播放"
    };
    new AlertDialog.Builder(this)
      .setTitle("⚙ 设置")
      .setItems(items, new android.content.DialogInterface.OnClickListener() {
        @Override
        public void onClick(android.content.DialogInterface dialog, int which) {
          if (which == 0) showTrackMenu();
          else if (which == 1) showSpeedDialog();
          else if (which == 2) cycleResizeMode();
          else if (which == 3) toggleBackgroundPlay();
          else if (which == 4) enterPip();
          else if (which == 5) showVideoInfoDialog();
          else if (which == 6) switchToMpv();
        }
      })
      .show();
  }

  private String fmtDuration(long ms) {
    if (ms <= 0) return "—";
    long sec = ms / 1000;
    return String.format(java.util.Locale.US, "%d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
  }

  // sniff-player-ui-fix1：视频信息（引擎/分辨率/时长/进度/倍速/来源主机，不打签名地址）
  private void showVideoInfoDialog() {
    StringBuilder sb = new StringBuilder();
    sb.append("播放器：Media3\n");
    try {
      if (player != null) {
        int w = player.getVideoSize().width;
        int h = player.getVideoSize().height;
        sb.append("分辨率：").append(w > 0 ? (w + "x" + h) : "—").append("\n");
        sb.append("时长：").append(fmtDuration(player.getDuration())).append("\n");
        sb.append("进度：").append(fmtDuration(player.getCurrentPosition())).append("\n");
        sb.append("状态：").append(player.isPlaying() ? "播放中" : "暂停/缓冲").append("\n");
      }
    } catch (Throwable ignored) {
    }
    sb.append("倍速：").append(playbackSpeed).append("x\n");
    try {
      String host = Uri.parse(mediaUrl).getHost();
      sb.append("来源：").append(host == null ? "—" : host).append("\n");
    } catch (Throwable ignored) {
    }
    sb.append("地址长度：").append(mediaUrl == null ? 0 : mediaUrl.length());
    if (infoLineView != null) {
      try {
        int w = player == null ? 0 : player.getVideoSize().width;
        int h = player == null ? 0 : player.getVideoSize().height;
        infoLineView.setText("Media3 · " + (w > 0 ? (w + "x" + h) : "—")
            + " · " + fmtDuration(player == null ? 0 : player.getDuration()));
      } catch (Throwable ignored) {
      }
    }
    SpiderLog.log("sniff-player-ui-fix1 info dialog");
    new AlertDialog.Builder(this)
      .setTitle("视频信息")
      .setMessage(sb.toString())
      .setPositiveButton("确定", null)
      .show();
  }

  /** “画质”菜单：分辨率 / 声道 / 字幕，各开一个系统选轨对话框。 */
  private void showTrackMenu() {
    if (player == null) {
      Toast.makeText(this, "还没开始播", Toast.LENGTH_SHORT).show();
      return;
    }
    final String[] items = new String[] { "分辨率", "声道", "字幕" };
    final int[] types = new int[] { C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT };
    new AlertDialog.Builder(this)
      .setTitle("画质 / 声道 / 字幕")
      .setItems(items, new android.content.DialogInterface.OnClickListener() {
        @Override
        public void onClick(android.content.DialogInterface dialog, int which) {
          showTrackDialog(types[which], items[which]);
        }
      })
      .show();
  }

  /** 系统选轨对话框：有多个轨才有得选，只有一个轨时只显示当前那个。 */
  private void showTrackDialog(int trackType, String title) {
    try {
      TrackSelectionDialogBuilder builder =
          new TrackSelectionDialogBuilder(this, title, player, trackType);
      builder.build().show();
    } catch (Throwable e) {
      Log.w(TAG, "track dialog failed: " + e.getMessage());
      Toast.makeText(this, "打不开选轨", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 切到 mpv 播放：把选择记下来（以后默认走 mpv），把蜘蛛交过来的集信息
   * 原样交回 SpiderMpvPlayerActivity，让它重新解析、用 mpv 播同一集。
   * 只有从蜘蛛播放页交过来的才有这些信息，浏览器视频不会调到这里。
   */
  private void switchToMpv() {
    switchToMpvFallback("manual");
  }

  /**
   * sniff-live-mpvfallback: last stage of the ladder. Spider pages hand
   * the episode back for re-resolve; sniffed browser media goes to the
   * mpv page as a direct playUrl with the sniffed headers (UA/Referer/
   * Cookie) and forceMpv so it does not bounce back to Media3.
   */
  private void switchToMpvFallback(String reason) {
    if (cdrmWebOnly) return;
    if (mpvFallbackDone || isFinishing()) return;
    mpvFallbackDone = true;
    SpiderLog.log("sniff-live-mpvfallback switch to mpv reason=" + reason
        + " fromSpider=" + fromSpider);
    try {
      Intent in;
      if (fromSpider) {
        SpiderPlayerPrefs.setEngine(this, SpiderPlayerPrefs.ENGINE_MPV);
        in = buildMpvIntent(getSpiderEpIndex(), null, null);
      } else {
        in = new Intent(this,
            com.github.warren_bank.webmonkey.spider.SpiderMpvPlayerActivity.class);
        in.putExtra("playUrl", mediaUrl);
        in.putExtra("forceMpv", true);
        if (cdrmAudioUrl != null) {
          in.putExtra("audioUrl", cdrmAudioUrl);
          in.putExtra("cdrmJs", true);
        }
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (title != null) in.putExtra(EXTRA_SPIDER_TITLE, title);
        String ua = getIntent().getStringExtra(EXTRA_USER_AGENT);
        if (ua != null) in.putExtra("userAgent", ua);
        String ref = getIntent().getStringExtra(EXTRA_REFERER);
        if (ref != null) in.putExtra("referer", ref);
        String cookie = getIntent().getStringExtra(EXTRA_COOKIE);
        if (cookie != null) in.putExtra("cookie", cookie);
        String poster = getIntent().getStringExtra(EXTRA_POSTER);
        if (poster != null) in.putExtra("poster", poster);
      }
      Toast.makeText(this, "已切到 mpv 播放", Toast.LENGTH_SHORT).show();
      startActivity(in);
      finish();
    } catch (Throwable e) {
      mpvFallbackDone = false;
      Log.w(TAG, "switch to mpv failed: " + e.getMessage());
      Toast.makeText(this, "切 mpv 失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 选集里点了一集：交给 mpv 播放页去解析这一集。Media3 是默认引擎，
   * 解析完它会立刻交回 Media3 播这一集；当前这个 Media3 页直接关掉，
   * 按返回回到详情页，不会留一串旧的播放页。中间会闪一下 mpv 的加载页
   *（解析要几秒），这是解析本身要的时间，不是多余的跳转。
   */
  private void playSpiderEpisode(int index) {
    if (!fromSpider) return;
    if (epsList == null || index < 0 || index >= epsList.size()) return;
    SpiderHelper.Episode ep = epsList.get(index);
    if (ep == null || ep.url == null || ep.url.isEmpty()) return;
    if (index == getSpiderEpIndex()) return; // 点的就是正在播的这集
    try {
      Intent in = buildMpvIntent(index, ep.url, ep.name);
      startActivity(in);
      finish();
    } catch (Throwable e) {
      Log.w(TAG, "play episode failed: " + e.getMessage());
      Toast.makeText(this, "换集失败", Toast.LENGTH_SHORT).show();
    }
  }

  /**
   * 组一个去 mpv 播放页的 intent：把蜘蛛交过来的集信息原样交回去。
   * epUrlOverride / epNameOverride 不为空时换成新集的（选集用）；
   * 为空就用当前这集的（“用 mpv 播放”按钮用）。
   */
  private Intent buildMpvIntent(int epIndex, String epUrlOverride, String epNameOverride) {
    Intent in = new Intent(this,
            com.github.warren_bank.webmonkey.spider.SpiderMpvPlayerActivity.class);
    Intent src = getIntent();
    putStr(in, src, EXTRA_SPIDER_SITEKEY);
    putStr(in, src, EXTRA_SPIDER_FLAG);
    putStr(in, src, EXTRA_SPIDER_TITLE);
    putStr(in, src, EXTRA_POSTER, "poster");
    putInt(in, src, EXTRA_SPIDER_SRCIDX);
    putStr(in, src, EXTRA_SPIDER_VODCONTENT);
    putStr(in, src, EXTRA_SPIDER_VODAREA);
    putStr(in, src, EXTRA_SPIDER_VODACTOR);
    putStr(in, src, EXTRA_SPIDER_VODYEAR);
    putStr(in, src, EXTRA_SPIDER_VODDIRECTOR);
    if (epUrlOverride != null && !epUrlOverride.isEmpty()) {
      in.putExtra(EXTRA_SPIDER_EPURL, epUrlOverride);
    } else {
      putStr(in, src, EXTRA_SPIDER_EPURL);
    }
    if (epNameOverride != null) {
      in.putExtra(EXTRA_SPIDER_EPNAME, epNameOverride);
    } else {
      putStr(in, src, EXTRA_SPIDER_EPNAME);
    }
    in.putExtra(EXTRA_SPIDER_EPINDEX, epIndex);
    if (src.hasExtra(EXTRA_SPIDER_EPS)) {
      in.putExtra(EXTRA_SPIDER_EPS, src.getSerializableExtra(EXTRA_SPIDER_EPS));
    }
    if (src.hasExtra(EXTRA_SPIDER_SOURCES)) {
      in.putExtra(EXTRA_SPIDER_SOURCES, src.getSerializableExtra(EXTRA_SPIDER_SOURCES));
    }
    return in;
  }

  /** 当前正在播第几集（蜘蛛交过来的 epIndex，没有就是 0）。 */
  private int getSpiderEpIndex() {
    try {
      return getIntent().getIntExtra(EXTRA_SPIDER_EPINDEX, 0);
    } catch (Throwable ignored) {
      return 0;
    }
  }

  /** 蜘蛛交过来的分集列表（每集 name + url），没有就是 null。 */
  @SuppressWarnings("unchecked")
  private ArrayList<SpiderHelper.Episode> getSpiderEps() {
    try {
      Object o = getIntent().getSerializableExtra(EXTRA_SPIDER_EPS);
      if (o instanceof ArrayList) {
        return (ArrayList<SpiderHelper.Episode>) o;
      }
    } catch (Throwable ignored) {
    }
    return null;
  }

  /** 详情那行：年份 / 地区 / 演员 / 导演，有哪个显示哪个，空的跳过。 */
  private String buildMetaLine() {
    StringBuilder sb = new StringBuilder();
    appendMeta(sb, getIntent().getStringExtra(EXTRA_SPIDER_VODYEAR));
    appendMeta(sb, getIntent().getStringExtra(EXTRA_SPIDER_VODAREA));
    appendMeta(sb, getIntent().getStringExtra(EXTRA_SPIDER_VODACTOR));
    appendMeta(sb, getIntent().getStringExtra(EXTRA_SPIDER_VODDIRECTOR));
    return sb.toString();
  }

  private static void appendMeta(StringBuilder sb, String v) {
    if (v == null) return;
    v = v.trim();
    if (v.isEmpty()) return;
    if (sb.length() > 0) sb.append(" · ");
    sb.append(v);
  }

  // sniff-eps-display-fix1: parse 分集 snapshot extras into rows.
  private ArrayList<String[]> parseSniffEps(Intent in) {
    ArrayList<String[]> out = new ArrayList<String[]>();
    try {
      ArrayList<String> urls = in.getStringArrayListExtra(EXTRA_EP_URLS);
      if (urls == null) return out;
      ArrayList<String> titles = in.getStringArrayListExtra(EXTRA_EP_TITLES);
      ArrayList<String> descs = in.getStringArrayListExtra(EXTRA_EP_DESCS);
      ArrayList<String> sources = in.getStringArrayListExtra(EXTRA_EP_SOURCES);
      ArrayList<String> posters = in.getStringArrayListExtra(EXTRA_EP_POSTERS);
      ArrayList<String> mids = in.getStringArrayListExtra(EXTRA_EP_MIDS);
      long[] durs = in.getLongArrayExtra(EXTRA_EP_DURS);
      for (int i = 0; i < urls.size(); i++) {
        String u = urls.get(i);
        String mid = mids != null && i < mids.size() && mids.get(i) != null
                ? mids.get(i) : "";
        // sniff-album-fix6: placeholder album row has no address
        // yet, only its tile mid; keep it for 分集 display.
        if ((u == null || u.isEmpty()) && mid.isEmpty()) continue;
        if (u == null) u = "";
        out.add(new String[]{u,
            titles != null && i < titles.size() && titles.get(i) != null ? titles.get(i) : "",
            descs != null && i < descs.size() && descs.get(i) != null ? descs.get(i) : "",
            sources != null && i < sources.size() && sources.get(i) != null ? sources.get(i) : "",
            String.valueOf(durs != null && i < durs.length ? durs[i] : 0L),
            posters != null && i < posters.size() && posters.get(i) != null ? posters.get(i) : "",
            mid});
      }
    } catch (Throwable ignored) {}
    return out;
  }

  // sniff-eps-sort-fix1: render 分集 buttons in 顺序 or 逆序.
  // Buttons carry the real episode index, so tap identity and
  // current-episode blue follow the real episode either way.
  private void renderSniffEpsRow() {
    if (sniffEpsRowView == null || sniffEps == null) return;
    sniffEpsRowView.removeAllViews();
    for (int pos = 0; pos < sniffEps.size(); pos++) {
      final int idx = sniffEpsReverse
          ? sniffEps.size() - 1 - pos : pos;
      String name = sniffEps.get(idx)[1];
      if (name == null || name.trim().isEmpty())
        name = "视频" + (idx + 1);
      name = name.trim();
      if (name.length() > 14) name = name.substring(0, 14) + "…";
      Button b = new Button(this);
      b.setText((idx + 1) + ". " + name);
      b.setTextSize(13f);
      b.setAllCaps(false);
      b.setMinWidth(dp(56));
      b.setPadding(dp(10), dp(6), dp(10), dp(6));
      b.setMaxLines(1);
      b.setEllipsize(TextUtils.TruncateAt.END);
      b.setBackgroundColor(idx == sniffEpIndex
          ? 0xFF2E6BFF : 0xFF222222);
      b.setTextColor(Color.WHITE);
      b.setTag(Integer.valueOf(idx));
      b.setOnClickListener(new View.OnClickListener() {
        @Override public void onClick(View v) {
          playSniffEpisode(idx);
        }
      });
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT);
      if (pos > 0) lp.leftMargin = dp(8);
      sniffEpsRowView.addView(b, lp);
    }
  }

  // sniff-eps-display-fix1 + sniff-eps-simclick-fix1: tap a 分集
  // row with a tile mid simulate-clicks that tile in the page
  // and closes this window; sniff wakes a fresh player. Rows
  // without a tile mid (non-album) keep the in-place switch.
  private void playSniffEpisode(int index) {
    if (fromSpider || sniffEps == null) return;
    if (index < 0 || index >= sniffEps.size() || index == sniffEpIndex) return;
    String[] row = sniffEps.get(index);
    String raw = row[0];
    // sniff-eps-simclick-fix1: tapping 分集 follows the page
    // flow: simulate-click that video's tile in the page, close
    // this player window, and let sniff + direct launch wake a
    // fresh media3 player for the clicked video. Applies to
    // placeholder rows and real-address album rows alike (both
    // carry the tile mid now). Sniff logic itself untouched.
    // Click first, finish shortly after, so the page registers
    // the tap intent before this window goes away. If the page
    // is gone, keep this window and current playback.
    String tileMid = row.length > 6 ? row[6] : "";
    if (tileMid != null && !tileMid.isEmpty()) {
      // sniff-eps-flow-fix1: pass the whole meta tile set so the
      // page knows which meta/slot this switch belongs to.
      StringBuilder midsCsv = new StringBuilder();
      for (String[] r : sniffEps) {
        if (r.length > 6 && r[6] != null && !r[6].isEmpty()) {
          if (midsCsv.length() > 0) midsCsv.append(',');
          midsCsv.append(r[6]);
        }
      }
      if (TgStreamRelay.clickAlbumMid(tileMid, midsCsv.toString())) {
        // dlna-cast-next-fix1: casting survives window swap.
        if (DlnaCast.isCasting()) DlnaCast.expectHandover();
        Toast.makeText(this, "正在加载这一集…", Toast.LENGTH_SHORT).show();
        SpiderLog.log("sniff-eps-simclick-fix1 tap index=" + index
                + " sim click tile, close player");
        // sniff-viewer-switch-fix1: page now closes the old
        // viewer first and sim-clicks the tile ~450ms later,
        // so keep this window a bit longer for the tap intent
        // to register before finishing.
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
          @Override public void run() {
            if (!isFinishing()) finish();
          }
        }, 1300L);
      } else {
        Toast.makeText(this, "换集失败：网页已关闭，回网页重新点播",
                Toast.LENGTH_LONG).show();
      }
      return;
    }
    if (raw == null || raw.isEmpty()) {
      Toast.makeText(this, "换集失败：网页已关闭，回网页重新点播",
              Toast.LENGTH_LONG).show();
      return;
    }
    if (isCdrmUrl(raw)) {
      Toast.makeText(this, "央视加密流，只能在网页里播放", Toast.LENGTH_LONG).show();
      return;
    }
    String playUrl = raw;
    String referer = getIntent().getStringExtra(EXTRA_REFERER);
    if (raw.startsWith("blob:") || raw.contains("stream/")
            || TgStreamRelay.isTelegramPage(referer)) {
      playUrl = TgStreamRelay.registerFromActive(raw);
      if (playUrl == null) {
        Toast.makeText(this, "换集失败：网页已关闭，回网页重新点播",
                Toast.LENGTH_LONG).show();
        return;
      }
    } else if (!(raw.startsWith("http://") || raw.startsWith("https://"))) {
      Toast.makeText(this, "换集失败：地址不支持", Toast.LENGTH_SHORT).show();
      return;
    }
    sniffEpIndex = index;
    mediaUrl = playUrl;
    // dlna-cast-next-fix1: manual switch while casting pushes
    // the new episode to the same TV; phone playback below is
    // untouched, push success pauses it, failure keeps playing.
    if (DlnaCast.isCasting()) {
      String castTitle = row[1] != null && !row[1].trim().isEmpty()
              ? row[1].trim() : "视频" + (index + 1);
      DlnaCast.pushNext(this, btnCast, playUrl, castTitle,
              "第" + (index + 1) + "集 " + castTitle,
              castListener(), castHooks());
    }
    mimeType = null;
    decoderRetried = false;
    hardwareFallback = false;
    preferSoftwareDecoder = false;
    mpvFallbackDone = false;
    firstFrameRendered = false;
    tgRetryCount = 0;
    String newTitle = row[1] != null && !row[1].trim().isEmpty()
            ? row[1].trim() : "视频" + (index + 1);
    if (titleView != null) titleView.setText(newTitle);
    if (sniffIntroView != null) {
      sniffIntroView.setText(row[2] != null && !row[2].trim().isEmpty()
              ? row[2].trim() : "暂无简介");
      sniffIntroView.setMaxLines(6);
      sniffIntroView.setEllipsize(TextUtils.TruncateAt.END);
    }
    if (infoLineView != null) infoLineView.setText("Media3 · 等待起播");
    getIntent().putExtra(EXTRA_TITLE, newTitle);
    getIntent().putExtra(EXTRA_DESC, row[2]);
    getIntent().putExtra(EXTRA_SOURCE, row[3]);
    getIntent().putExtra(EXTRA_POSTER, row[5]);
    renderSniffEpsRow();
    SpiderLog.log("sniff-eps-display-fix1 switch index=" + index
            + " episodes=" + sniffEps.size());
    releasePlayer();
    startPositionMs = 0L;
    initPlayer();
  }

  /** 画选集那排按钮：当前集高亮（蓝底白字），别的集灰底白字；点一下换集。 */
  private void renderEpsRow() {
    if (epsRow == null || epsList == null || epsList.isEmpty()) return;
    epsRow.removeAllViews();
    final int cur = getSpiderEpIndex();
    for (int i = 0; i < epsList.size(); i++) {
      final int idx = i;
      SpiderHelper.Episode ep = epsList.get(i);
      Button b = new Button(this);
      b.setText(ep == null || ep.name == null ? "" : ep.name);
      b.setTextSize(13f);
      b.setAllCaps(false);
      b.setMinWidth(dp(56));
      b.setPadding(dp(10), dp(6), dp(10), dp(6));
      b.setMaxLines(1);
      b.setEllipsize(TextUtils.TruncateAt.END);
      boolean isCur = idx == cur;
      b.setBackgroundColor(isCur ? 0xFF2E6BFF : 0xFF222222);
      b.setTextColor(Color.WHITE);
      b.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          playSpiderEpisode(idx);
        }
      });
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT);
      if (i > 0) lp.leftMargin = dp(8);
      epsRow.addView(b, lp);
    }
    // 渲染完滚到当前集可见（只滚刚好让它可见，别滚过头）。
    if (cur >= 0 && cur < epsList.size() && epsScroll != null) {
      epsScroll.post(new Runnable() {
        @Override
        public void run() {
          View target = epsRow.getChildAt(cur);
          if (target == null) return;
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

  private int dp(int v) {
    return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
  }

  private static void putStr(Intent dst, Intent src, String key) {
    putStr(dst, src, key, key);
  }

  private static void putStr(Intent dst, Intent src, String srcKey, String dstKey) {
    String v = src.getStringExtra(srcKey);
    if (v != null) dst.putExtra(dstKey, v);
  }

  private static void putInt(Intent dst, Intent src, String key) {
    if (src.hasExtra(key)) dst.putExtra(key, src.getIntExtra(key, 0));
  }

  private void initPlayer() {
    if (player != null || cdrmWebOnly) return;
    // sniff-live-softfix: hw decoder renders first frame but mosaic on
    // this device for sniffed live HLS; default to software for HLS.
    if (isHlsUrl(mediaUrl) && !preferSoftwareDecoder && !hardwareFallback) {
      preferSoftwareDecoder = true;
      SpiderLog.log("sniff-live-softfix hls default software decoder");
    }

    Map<String, String> headers = buildHeaders();

    DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
      .setUserAgent(headers.containsKey("User-Agent")
        ? headers.get("User-Agent")
        : "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
      .setAllowCrossProtocolRedirects(true)
      .setConnectTimeoutMs(15000)
      .setReadTimeoutMs(20000);

    if (!headers.isEmpty()) {
      httpFactory.setDefaultRequestProperties(headers);
    }

    DefaultDataSource.Factory dataSourceFactory = new DefaultDataSource.Factory(this, httpFactory);

    // 软解兜底（和 TVBox 一样）：硬解建不出来时自动退回系统软解
    // （OMX.google.h264.decoder），还留在 Media3 里播。
    DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this);
    renderersFactory.setEnableDecoderFallback(true);
    if (preferSoftwareDecoder) {
      renderersFactory.setMediaCodecSelector(new MediaCodecSelector() {
        @Override
        public java.util.List<MediaCodecInfo> getDecoderInfos(String mimeType,
            boolean requiresSecureDecoder, boolean requiresTunnelingDecoder)
            throws MediaCodecUtil.DecoderQueryException {
          java.util.List<MediaCodecInfo> infos = MediaCodecUtil.getDecoderInfos(
              mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
          java.util.Collections.sort(infos, new java.util.Comparator<MediaCodecInfo>() {
            @Override
            public int compare(MediaCodecInfo a, MediaCodecInfo b) {
              if (a.hardwareAccelerated == b.hardwareAccelerated) return 0;
              return a.hardwareAccelerated ? 1 : -1;
            }
          });
          return infos;
        }
      });
    }
    // sniff-live-greenfix: sniffed live segments can take 15s; default
    // load control starts on a partial GOP and hw decoder shows green
    // mosaic. Hold more, start after 3s of media, resume at 6s.
    // tg-stream-fix2: TG relay chunks arrive slowly through the page
    // bridge; waiting for 5s of media before first frame on a 1.7GB
    // file meant no picture at all. Start on 1s, rebuffer at 2s.
    boolean tgRelay = mediaUrl != null && mediaUrl.contains("do=tgstream");
    DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
      .setBufferDurationsMs(tgRelay ? 30000 : 45000,
          tgRelay ? 90000 : 120000, tgRelay ? 500 : 5000,
          tgRelay ? 1500 : 10000)
      .setPrioritizeTimeOverSizeThresholds(true)
      .build();
    if (tgRelay) SpiderLog.log("tg-early-fix1 loadcontrol fast start");
    // sniff-live-videofix: never let adaptive selection settle on an
    // audio-only variant for slow sniffed live streams.
    DefaultTrackSelector trackSelector = new DefaultTrackSelector(this);
    trackSelector.setParameters(trackSelector.buildUponParameters()
      .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
      .setForceHighestSupportedBitrate(false)
      .build());
    player = new ExoPlayer.Builder(this)
      .setTrackSelector(trackSelector)
      .setLoadControl(loadControl)
      .setRenderersFactory(renderersFactory)
      .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
      .build();

    player.setAudioAttributes(AudioAttributes.DEFAULT, true);
    // dlna-cast-pause-fix1: casting (incl. handover new window)
    // phone stays paused, only TV plays.
    if (DlnaCast.isCasting()) pauseForCast = true;
    player.setPlayWhenReady(!pauseForCast);
    // 之前选过的倍速要带回来（播放器在 onStop 被释放过、onStart 又重建时）。
    if (playbackSpeed != 1.0f) {
      try {
        player.setPlaybackSpeed(playbackSpeed);
      } catch (Throwable ignored) {
      }
    }

    player.addListener(new Player.Listener() {
      @Override
      public void onPlaybackStateChanged(int state) {
        // sniff-eps-flow-fix1: auto-next follows the same user
        // flow as tapping 分集: sim-click next tile, sniff it,
        // wake media3. No next episode = stop. Once only.
        // sniff-eps-sort-fix1: auto-next follows sort direction
        // (逆序 = previous real index), same sim-click flow.
        int sniffNext = sniffEpsReverse
            ? sniffEpIndex - 1 : sniffEpIndex + 1;
        if (state == Player.STATE_ENDED && !fromSpider
            && sniffEps != null && sniffEpIndex >= 0
            && sniffNext >= 0 && sniffNext < sniffEps.size()
            && !sniffAutoNextDone) {
          sniffAutoNextDone = true;
          SpiderLog.log("sniff-eps-flow-fix1 auto next index="
                  + sniffNext + " sniff-eps-sort-fix1 reverse="
                  + sniffEpsReverse);
          playSniffEpisode(sniffNext);
          return;
        }
        if (state == Player.STATE_READY) {
          hideStatus();
          armVideoWatchdog();
        }
      }

      @Override
      public void onRenderedFirstFrame() {
        if (tgRelay && !firstFrameRendered) TgStreamRelay.onFirstFrame(mediaUrl);
        firstFrameRendered = true;
        tgRetryCount = 0;
        videoHandler.removeCallbacks(videoWatchdog);
        videoWatchdogArmed = false;
        try {
          VideoSize vs = player != null ? player.getVideoSize() : null;
          SpiderLog.log("sniff-live-videofix first frame "
              + (vs != null ? vs.width + "x" + vs.height : "?")
              + " soft=" + preferSoftwareDecoder);
        } catch (Throwable ignored) {
        }
      }

      @Override
      public void onTracksChanged(Tracks tracks) {
        try {
          for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() == C.TRACK_TYPE_VIDEO) {
              SpiderLog.log("sniff-live-videofix video track selected="
                  + group.isSelected() + " supported=" + group.isSupported());
            }
          }
        } catch (Throwable ignored) {
        }
      }

      @Override
      public void onVideoSizeChanged(VideoSize videoSize) {
        // 窗口高度固定不随视频尺寸变（sniff-window-crop-fix1），这里只保持定高。
        updateVideoWindowHeight();
      }

      @Override
      public void onPlayerError(PlaybackException error) {
        wasPlayingBeforeError = player != null && player.getPlayWhenReady();
        int errCode = error.errorCode;
        // tg-takeover-fix2: relay first chunk not ready yet answers
        // 503 -> BAD_HTTP_STATUS. That is transient while the TG
        // service worker warms up; retry in place a few times
        // instead of parking on the failure screen.
        if (mediaUrl != null && mediaUrl.contains("do=tgstream")
            && (errCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                || errCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                || errCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                || errCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
            && tgRetryCount < 5) {
          tgRetryCount++;
          SpiderLog.log("tg-takeover-fix2 player retry " + tgRetryCount
                  + "/5 err=" + error.getErrorCodeName());
          showStatus("正在接管视频，重试 " + tgRetryCount + "/5…");
          videoHandler.postDelayed(new Runnable() {
            @Override public void run() {
              try {
                if (player == null) return;
                player.setMediaItem(buildMediaItem(), startPositionMs);
                player.prepare();
                if (pauseForCast || DlnaCast.isCasting()) player.pause();
                else player.play();
              } catch (Throwable ignored) {}
            }
          }, 2000L);
          return;
        }
        boolean decoderError =
            errCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                || errCode == PlaybackException.ERROR_CODE_DECODING_FAILED
                || errCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED;
        // sniff-live-mpvfallback: sniffed live HLS climbs the ladder on
        // ANY error (soft decoder died as ERROR_CODE_UNSPECIFIED):
        // software -> hardware -> mpv page, never park on the status.
        if (isHlsUrl(mediaUrl) || decoderError) {
          if (!decoderRetried) {
            decoderRetried = true;
            preferSoftwareDecoder = !preferSoftwareDecoder;
            hardwareFallback = !preferSoftwareDecoder;
            firstFrameRendered = false;
            if (isHlsUrl(mediaUrl)) startPositionMs = 0L;
            SpiderLog.log("sniff-live-mpvfallback error "
                + error.getErrorCodeName() + ", retry soft="
                + preferSoftwareDecoder);
            releasePlayer();
            initPlayer();
            return;
          }
          if (isHlsUrl(mediaUrl)) {
            SpiderLog.log("sniff-live-mpvfallback error "
                + error.getErrorCodeName() + " after decoder retry");
            switchToMpvFallback(error.getErrorCodeName());
            return;
          }
        }
        Log.w(TAG, "playback error: " + error.getErrorCodeName() + " " + error.getMessage());
        showStatus("播放失败：" + error.getErrorCodeName() + "\n点一下重试，按返回键退出");
      }
    });

    playerView.setPlayer(player);

    MediaItem item = buildMediaItem();
    player.setMediaItem(item, startPositionMs);
    player.prepare();
    if (pauseForCast || DlnaCast.isCasting()) {
      pauseForCast = true;
      player.pause();
      SpiderLog.log("dlna-cast-pause-fix1 sniff init phone paused epIndex="
              + sniffEpIndex);
    } else {
      player.play();
    }
  }

  private void armVideoWatchdog() {
    if (firstFrameRendered || videoWatchdogArmed) return;
    videoWatchdogArmed = true;
    videoHandler.removeCallbacks(videoWatchdog);
    videoHandler.postDelayed(videoWatchdog, 8000);
  }

  private MediaItem buildMediaItem() {
    MediaItem.Builder builder = new MediaItem.Builder().setUri(mediaUrl);
    // sniff-live-greenfix: live HLS start behind the live edge so the
    // first segments are complete and begin at a keyframe, instead of
    // joining mid-GOP at the edge (green screen / mosaic).
    if (isHlsUrl(mediaUrl)) {
      builder.setLiveConfiguration(new MediaItem.LiveConfiguration.Builder()
          .setTargetOffsetMs(30000)
          .setMinOffsetMs(20000)
          .setMaxOffsetMs(60000)
          .setMinPlaybackSpeed(0.95f)
          .setMaxPlaybackSpeed(1.05f)
          .build());
      SpiderLog.log("sniff-live-softfix live hls targetOffset=30000");
    }

    if (mimeType != null) {
      try {
        builder.setMimeType(mimeType);
      } catch (Exception ignored) {}
    }

    String poster = getIntent().getStringExtra(EXTRA_POSTER);
    if (poster != null && poster.startsWith("http")) {
      try {
        builder.setMediaMetadata(new androidx.media3.common.MediaMetadata.Builder()
          .setTitle(getIntent().getStringExtra(EXTRA_TITLE))
          .setArtworkUri(Uri.parse(poster))
          .build());
      } catch (Exception ignored) {}
    } else {
      String title = getIntent().getStringExtra(EXTRA_TITLE);
      if (title != null && !title.isEmpty()) {
        try {
          builder.setMediaMetadata(new androidx.media3.common.MediaMetadata.Builder()
            .setTitle(title)
            .build());
        } catch (Exception ignored) {}
      }
    }

    String subtitle = getIntent().getStringExtra(EXTRA_SUBTITLE);
    // 字幕可以是 http(s) 地址，也可以是本地 SRT 文件（file://，蜘蛛把内联 lrc
    // 转成的临时文件就是这种）。ExoPlayer 两种都认。
    if (subtitle != null && (subtitle.startsWith("http") || subtitle.startsWith("file://"))) {
      MediaItem.SubtitleConfiguration sub = new MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle))
        .setMimeType(MimeTypes.APPLICATION_SUBRIP)
        .setLanguage(Locale.getDefault().getLanguage())
        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build();
      builder.setSubtitleConfigurations(java.util.Collections.singletonList(sub));
    }

    return builder.build();
  }

  // sniff-cdrm-webonly: CCTV CDRM variant names its streams
  // cdrmld<channel>_1_<quality> (official API also lists the
  // udrmld unscrambled variant under a different CDN). Match the
  // path only, so a query string cannot trigger this.
  // sniff-cdrm-js: start page forwarding + local proxy, then hand
  // mpv the descrambled fMP4 proxy streams. Any failure goes back
  // to the web page, which always plays.
  private void startCdrmJs() {
    try {
      com.github.warren_bank.webmonkey.spider.SpiderProxyServer.start(null);
      int port = com.github.warren_bank.webmonkey.spider.SpiderProxyServer.getPort();
      if (port <= 0 || !CdrmMseStream.startForwarding()) {
        throw new IllegalStateException("proxy port=" + port);
      }
      String base = "http://127.0.0.1:" + port + "/proxy?do=cdrm&track=";
      cdrmAudioUrl = base + "audio";
      mediaUrl = base + "video";
      cdrmWebOnly = false;
      SpiderLog.log("sniff-cdrm-js native play via proxy port=" + port);
      switchToMpvFallback("cdrm js descramble");
    } catch (Throwable e) {
      SpiderLog.log("sniff-cdrm-js start fail " + e);
      CdrmMseStream.stop();
      Toast.makeText(this, "央视加密流，只能在网页里播放", Toast.LENGTH_LONG).show();
      finish();
    }
  }

  private static boolean isCdrmUrl(String url) {
    if (url == null) return false;
    String lower = url.toLowerCase(Locale.US);
    int cut = lower.indexOf('?');
    String path = cut < 0 ? lower : lower.substring(0, cut);
    return path.contains("cdrmld") || path.contains("/cdrm");
  }

  // sniff-cdrm-udrm: build udrm candidates from a cdrm URL. Only
  // the pre-query part (scheme/host/path) is rewritten; the signed
  // query is kept verbatim. Ordered most-likely first: full CDN
  // swap (wbcd to cpud, ldncctvwbcd to ldncctvcpud, cdrmld to
  // udrmld), then same-host, then partial swaps, then a generic
  // cdrm to udrm for the "/cdrm" shape. Deduped, original excluded,
  // anything still naming cdrmld excluded.
  private static ArrayList<String> buildCdrmUdrmCandidates(String url) {
    ArrayList<String> out = new ArrayList<>();
    if (url == null) return out;
    int cut = url.indexOf('?');
    String head = cut < 0 ? url : url.substring(0, cut);
    String query = cut < 0 ? "" : url.substring(cut);
    String full = head.replace("ldncctvwbcd", "ldncctvcpud")
        .replace("wbcd", "cpud").replace("cdrmld", "udrmld");
    addCdrmCandidate(out, full + query, url);
    addCdrmCandidate(out, head.replace("cdrmld", "udrmld") + query, url);
    addCdrmCandidate(out, head.replace("wbcd", "cpud")
        .replace("cdrmld", "udrmld") + query, url);
    addCdrmCandidate(out, head.replace("ldncctvwbcd", "ldncctvcpud")
        .replace("cdrmld", "udrmld") + query, url);
    addCdrmCandidate(out, full.replace("cdrm", "udrm") + query, url);
    addCdrmCandidate(out, head.replace("cdrm", "udrm") + query, url);
    return out;
  }

  private static void addCdrmCandidate(ArrayList<String> out,
      String candidate, String original) {
    if (candidate == null || candidate.equals(original)) return;
    String lower = candidate.toLowerCase(Locale.US);
    int cut = lower.indexOf('?');
    String path = cut < 0 ? lower : lower.substring(0, cut);
    if (path.contains("cdrmld")) return;
    if (!out.contains(candidate)) out.add(candidate);
  }

  // sniff-cdrm-udrm: probe candidates off the UI thread with the
  // sniffed UA/Referer/Cookie. Logs carry candidate index and
  // status only, never the signed URL.
  private void probeCdrmUdrm() {
    final ArrayList<String> candidates = buildCdrmUdrmCandidates(mediaUrl);
    final Map<String, String> headers = buildHeaders();
    SpiderLog.log("sniff-cdrm-udrm probe start candidates="
        + candidates.size());
    Thread t = new Thread(new Runnable() {
      @Override
      public void run() {
        String hit = null;
        int hitIndex = -1;
        for (int i = 0; i < candidates.size(); i++) {
          if (cdrmUdrmCancelled) return;
          if (probeCdrmCandidate(candidates.get(i), headers, i)) {
            hit = candidates.get(i);
            hitIndex = i;
            break;
          }
        }
        final String found = hit;
        final int foundIndex = hitIndex;
        runOnUiThread(new Runnable() {
          @Override
          public void run() {
            if (cdrmUdrmCancelled || isFinishing()) return;
            if (found != null) {
              SpiderLog.log("sniff-cdrm-udrm hit candidate=" + foundIndex
                  + " native play");
              mediaUrl = found;
              cdrmWebOnly = false;
              hideStatus();
              // sniff-cdrm-udrm-fix2: udrm is plain H.264 HLS.
              // mpv soft-decode path gave audio with no picture
              // on device (DR failed), so play it in Media3
              // instead of the sniffed-HLS direct-mpv path.
              SpiderLog.log("sniff-cdrm-udrm-fix2 media3 play udrm");
              initPlayer();
            } else {
              SpiderLog.log("sniff-cdrm-udrm all candidates failed,"
                  + " back to page");
              Toast.makeText(Media3PlayerActivity.this,
                  "央视加密流，只能在网页里播放",
                  Toast.LENGTH_LONG).show();
              finish();
            }
          }
        });
      }
    });
    t.setDaemon(true);
    t.start();
  }

  // sniff-cdrm-udrm: one candidate counts only on HTTP 200 with a
  // real playlist body carrying segments (or a variant list) and
  // no cdrmld segment names left in it.
  private boolean probeCdrmCandidate(String candidate,
      Map<String, String> headers, int index) {
    HttpURLConnection conn = null;
    try {
      conn = (HttpURLConnection) new URL(candidate).openConnection();
      conn.setConnectTimeout(4000);
      conn.setReadTimeout(4000);
      conn.setInstanceFollowRedirects(true);
      for (Map.Entry<String, String> e : headers.entrySet()) {
        conn.setRequestProperty(e.getKey(), e.getValue());
      }
      conn.setRequestProperty("Accept", "*/*");
      int code = conn.getResponseCode();
      boolean ok = false;
      if (code == 200) {
        String body = readCdrmPlaylist(conn.getInputStream());
        String lower = body.toLowerCase(Locale.US);
        boolean hasSegments = lower.contains("#extinf")
            || lower.contains("#ext-x-stream-inf")
            || lower.contains(".ts") || lower.contains(".m4s");
        ok = lower.contains("#extm3u") && hasSegments
            && !lower.contains("cdrmld");
        SpiderLog.log("sniff-cdrm-udrm candidate=" + index + " code="
            + code + " playlist=" + ok + " bytes=" + body.length());
      } else {
        SpiderLog.log("sniff-cdrm-udrm candidate=" + index + " code="
            + code);
      }
      return ok;
    } catch (Throwable e) {
      SpiderLog.log("sniff-cdrm-udrm candidate=" + index + " error="
          + e.getClass().getSimpleName());
      return false;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  private static String readCdrmPlaylist(InputStream in) throws Exception {
    StringBuilder sb = new StringBuilder();
    BufferedReader reader = new BufferedReader(
        new InputStreamReader(in, "UTF-8"));
    try {
      char[] buf = new char[4096];
      int n;
      while ((n = reader.read(buf)) > 0 && sb.length() < 65536) {
        sb.append(buf, 0, n);
      }
    } finally {
      try { reader.close(); } catch (Throwable ignored) {}
    }
    return sb.toString();
  }

  private static boolean isHlsUrl(String url) {
    if (url == null) return false;
    String lower = url.toLowerCase(Locale.US);
    int cut = lower.indexOf('?');
    String path = cut < 0 ? lower : lower.substring(0, cut);
    return path.endsWith(".m3u8") || path.contains("/m3u8/");
  }

  private Map<String, String> buildHeaders() {
    Map<String, String> headers = new HashMap<>();

    String ua = getIntent().getStringExtra(EXTRA_USER_AGENT);
    String referer = getIntent().getStringExtra(EXTRA_REFERER);
    String cookie = getIntent().getStringExtra(EXTRA_COOKIE);

    putHeader(headers, "User-Agent", ua);
    putHeader(headers, "Referer", referer);
    putHeader(headers, "Cookie", cookie);

    if (referer != null && !referer.isEmpty()) {
      try {
        Uri uri = Uri.parse(referer);
        if (uri.getScheme() != null && uri.getAuthority() != null) {
          putHeader(headers, "Origin", uri.getScheme() + "://" + uri.getAuthority());
        }
      } catch (Exception ignored) {}
    }

    return headers;
  }

  private static void putHeader(Map<String, String> headers, String name, String value) {
    if (value != null && !value.trim().isEmpty()) {
      headers.put(name, value.trim());
    }
  }

  private static String normalizeMimeType(String mime) {
    if (mime == null) return null;
    String value = mime.trim();
    if (value.isEmpty()) return null;
    if (!value.startsWith("video/")) return null;
    if (value.contains("flv")) return null;
    return value;
  }

  private void showStatus(String message) {
    if (statusView == null) return;
    statusView.setText(message);
    statusView.setVisibility(View.VISIBLE);
  }

  private void hideStatus() {
    if (statusView == null) return;
    statusView.setVisibility(View.GONE);
  }

  private void retry() {
    hideStatus();
    if (player == null) {
      initPlayer();
      return;
    }
    try {
      player.prepare();
      player.setPlayWhenReady(!(pauseForCast || DlnaCast.isCasting()));
    } catch (Exception e) {
      Log.w(TAG, "retry failed: " + e.getMessage());
    }
  }

  @Override
  protected void onStart() {
    super.onStart();
    applyUiMode();
    // 从后台回来：先停掉保活服务；播放器还在就把画面重新挂回去，
    // 不在了才重新建（比如之前没开后台播放，onStop 时已经释放了）。
    Media3BackgroundService.stop(this);
    if (player != null) {
      playerView.setPlayer(player);
    } else {
      initPlayer();
    }
    if (pauseForCast && player != null) {
      try { player.pause(); } catch (Throwable ignored) {}
    }
  }


  // sniff-back-fix1: system back, two layers only.
  // Fullscreen (max window): back exits fullscreen to the
  // original tall window, playback keeps going, media3 stays.
  // Original window: back closes media3 AND closes the original
  // web player page (viewer back to channel list). Closing the
  // viewer cuts the relay stream, but playback has ended here,
  // so it is cleanup only. Predictive back (API 33+ callback),
  // onBackPressed and the virtual three-button KEYCODE_BACK all
  // funnel into handleBackPressed with a 250ms dedupe window
  // (same proven pattern as SpiderHomeActivity search-back-fix3).
  private void registerBackCallback() {
    if (Build.VERSION.SDK_INT < 33 || backCallback != null) return;
    backCallback = new OnBackInvokedCallback() {
      @Override public void onBackInvoked() {
        handleBackPressed();
      }
    };
    try {
      getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
          OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
    } catch (Throwable ignored) {
      backCallback = null;
    }
  }

  private void handleBackPressed() {
    long now = System.currentTimeMillis();
    if (now - lastBackHandledAt < 250L) {
      SpiderLog.log("sniff-back-fix1 dedup");
      return;
    }
    lastBackHandledAt = now;
    if (isFullscreen) {
      SpiderLog.log("sniff-back-fix1 fullscreen back to window");
      setFullscreen(false);
      return;
    }
    SpiderLog.log("sniff-back-fix1 window back close player and viewer");
    TgStreamRelay.closeViewerOnExit(mediaUrl);
    finish();
  }

  @Override
  public void onBackPressed() {
    handleBackPressed();
  }

  @Override
  public boolean dispatchKeyEvent(KeyEvent event) {
    if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
      if (event.getAction() == KeyEvent.ACTION_UP
          && event.getRepeatCount() == 0) {
        handleBackPressed();
      }
      return true;
    }
    return super.dispatchKeyEvent(event);
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (backCallback == null) registerBackCallback();
    applyUiMode();
  }

  @Override
  protected void onPause() {
    super.onPause();
    // 退到后台（按 Home、锁屏、切 App）：开了后台播放、不是在退出、
    // 不是小窗、正在播，就起前台服务保活，让声音继续播。
    // 注意要在 onPause 起（这时还在前台），onStop 再起就可能被系统拦。
    if (SpiderPlayerPrefs.isBackgroundPlay(this) && !isFinishing()
        && !inPip && player != null) {
      try {
        if (player.isPlaying()) Media3BackgroundService.start(this, getIntent());
      } catch (Throwable ignored) {
      }
    }
  }

  @Override
  protected void onStop() {
    super.onStop();
    // 开了后台播放就不释放，让它在后台继续播；没开就和以前一样释放。
    if (SpiderPlayerPrefs.isBackgroundPlay(this) && !isFinishing() && player != null) {
      return;
    }
    releasePlayer();
  }

  @Override
  public void onConfigurationChanged(Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    // 转屏后屏幕宽变了，窗口高度按新宽度重算（全屏/小窗不管）。
    updateVideoWindowHeight();
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    if (player != null) {
      startPositionMs = player.getCurrentPosition();
    }
    outState.putLong(STATE_POSITION, startPositionMs);
    outState.putInt(STATE_RESIZE, resizeMode);
  }

  private void releasePlayer() {
    videoHandler.removeCallbacks(videoWatchdog);
    videoWatchdogArmed = false;
    if (player != null) {
      try {
        startPositionMs = player.getCurrentPosition();
      } catch (Exception ignored) {}
      try {
        player.setPlayWhenReady(false);
      } catch (Exception ignored) {}
      player.release();
      player = null;
    }
    if (playerView != null) {
      playerView.setPlayer(null);
    }
    // 播放器都释放了，后台保活也没意义了，一起停掉。
    Media3BackgroundService.stop(this);
  }

  @Override
  protected void onDestroy() {
    if (backCallback != null && Build.VERSION.SDK_INT >= 33) {
      try {
        getOnBackInvokedDispatcher()
            .unregisterOnBackInvokedCallback(backCallback);
      } catch (Throwable ignored) {
      }
      backCallback = null;
    }
    cdrmUdrmCancelled = true;
    DlnaCast.stopQuietly();
    releasePlayer();
    super.onDestroy();
  }
}
