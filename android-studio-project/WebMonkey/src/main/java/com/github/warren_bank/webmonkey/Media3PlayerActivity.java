package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderPlayerPrefs;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.TrackSelectionDialogBuilder;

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
  private PlayerView playerView;
  private TextView statusView;
  private GestureDetector gestureDetector;

  private String mediaUrl;
  private String mimeType;
  private long startPositionMs;
  private int resizeMode = RESIZE_FIT;
  private boolean wasPlayingBeforeError;

  // 从蜘蛛播放页交过来时为 true（带了 siteKey + epUrl），右上角出现“用 mpv 播放”。
  private boolean fromSpider = false;
  private Button btnMpv;
  private Button btnQuality;

  // 全屏状态：默认 false = 原始比例（FIT），不拉伸。点控制条的全屏按钮后
  // 才进智能全屏：按视频宽高比横屏或竖屏 + 铺满（FILL）。
  private boolean isFullscreen = false;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);

    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    getWindow().setFlags(
      WindowManager.LayoutParams.FLAG_FULLSCREEN,
      WindowManager.LayoutParams.FLAG_FULLSCREEN
    );
    applyImmersiveMode();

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

    if (savedInstanceState != null) {
      startPositionMs = Math.max(startPositionMs, savedInstanceState.getLong(STATE_POSITION, 0L));
      resizeMode = savedInstanceState.getInt(STATE_RESIZE, RESIZE_FIT);
    }

    buildUi();
  }

  private void applyImmersiveMode() {
    getWindow().getDecorView().setSystemUiVisibility(
      View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_FULLSCREEN
        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    );
  }

  private void buildUi() {
    FrameLayout root = new FrameLayout(this);
    root.setBackgroundColor(Color.BLACK);

    playerView = new PlayerView(this);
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
    root.addView(playerView);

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
    root.addView(statusView, statusParams);
    statusView.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        retry();
      }
    });

    // 蜘蛛播放页交过来的才显示“用 mpv 播放”：Media3 播不了就切 mpv 再试。
    // 浏览器视频没有集信息，切不了 mpv，不显示。
    if (fromSpider) {
      btnMpv = new Button(this);
      btnMpv.setText("用 mpv 播放");
      btnMpv.setTextSize(13f);
      btnMpv.setTextColor(Color.WHITE);
      btnMpv.setBackgroundColor(0xCC000000);
      btnMpv.setPadding(24, 12, 24, 12);
      FrameLayout.LayoutParams mpvParams = new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.TOP | Gravity.END
      );
      mpvParams.topMargin = 48;
      mpvParams.rightMargin = 24;
      root.addView(btnMpv, mpvParams);
      btnMpv.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          switchToMpv();
        }
      });
    }

    // “画质”按钮：点开选分辨率 / 声道 / 字幕。左上角，什么时候都在。
    // 单个 MP4 只有一个音视频轨时，里面只有倍速可调；多码率 HLS/DASH
    // 才有多个分辨率，多个音轨才有声道可选——这是片源决定的，不是播放器藏起来了。
    btnQuality = new Button(this);
    btnQuality.setText("画质");
    btnQuality.setTextSize(13f);
    btnQuality.setTextColor(Color.WHITE);
    btnQuality.setBackgroundColor(0xCC000000);
    btnQuality.setPadding(24, 12, 24, 12);
    FrameLayout.LayoutParams qualityParams = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT,
      Gravity.TOP | Gravity.START
    );
    qualityParams.topMargin = 48;
    qualityParams.leftMargin = 24;
    root.addView(btnQuality, qualityParams);
    btnQuality.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        showTrackMenu();
      }
    });

    setContentView(root);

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

  private void cycleResizeMode() {
    if (resizeMode == RESIZE_FIT) {
      resizeMode = RESIZE_FILL;
    } else if (resizeMode == RESIZE_FILL) {
      resizeMode = RESIZE_ZOOM;
    } else {
      resizeMode = RESIZE_FIT;
    }
    playerView.setResizeMode(resizeMode);

    String label;
    if (resizeMode == RESIZE_FILL) {
      label = "铺满";
    } else if (resizeMode == RESIZE_ZOOM) {
      label = "裁剪放大";
    } else {
      label = "适应";
    }
    Toast.makeText(this, "画面：" + label, Toast.LENGTH_SHORT).show();
  }

  /**
   * 智能全屏切换（控制条右下角的全屏按钮）。
   * 参数是按钮传过来的目标状态：true = 要进全屏，false = 要退出。
   * 进全屏：先看视频本身的宽高比——宽的横屏、高的竖屏（短剧竖屏就竖着全屏），
   * 再把画面改成铺满（FILL）。出全屏：回到原始比例（FIT），方向交回传感器。
   * 默认就是原始比例，不点全屏永远不拉伸。
   */
  private void setFullscreen(boolean fullscreen) {
    isFullscreen = fullscreen;
    if (isFullscreen) {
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
      Toast.makeText(this, "全屏", Toast.LENGTH_SHORT).show();
    } else {
      resizeMode = RESIZE_FIT;
      playerView.setResizeMode(RESIZE_FIT);
      setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
      Toast.makeText(this, "原始比例", Toast.LENGTH_SHORT).show();
    }
    try {
      playerView.setFullscreenButtonState(isFullscreen);
    } catch (Throwable ignored) {
    }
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
    if (!fromSpider) return;
    SpiderPlayerPrefs.setEngine(this, SpiderPlayerPrefs.ENGINE_MPV);
    try {
      Intent in = new Intent(this,
              com.github.warren_bank.webmonkey.spider.SpiderMpvPlayerActivity.class);
      Intent src = getIntent();
      putStr(in, src, EXTRA_SPIDER_SITEKEY);
      putStr(in, src, EXTRA_SPIDER_FLAG);
      putStr(in, src, EXTRA_SPIDER_EPURL);
      putStr(in, src, EXTRA_SPIDER_TITLE);
      putStr(in, src, EXTRA_SPIDER_EPNAME);
      putStr(in, src, EXTRA_POSTER, "poster");
      putInt(in, src, EXTRA_SPIDER_EPINDEX);
      putInt(in, src, EXTRA_SPIDER_SRCIDX);
      putStr(in, src, EXTRA_SPIDER_VODCONTENT);
      putStr(in, src, EXTRA_SPIDER_VODAREA);
      putStr(in, src, EXTRA_SPIDER_VODACTOR);
      putStr(in, src, EXTRA_SPIDER_VODYEAR);
      putStr(in, src, EXTRA_SPIDER_VODDIRECTOR);
      if (src.hasExtra(EXTRA_SPIDER_EPS)) {
        in.putExtra(EXTRA_SPIDER_EPS, src.getSerializableExtra(EXTRA_SPIDER_EPS));
      }
      if (src.hasExtra(EXTRA_SPIDER_SOURCES)) {
        in.putExtra(EXTRA_SPIDER_SOURCES, src.getSerializableExtra(EXTRA_SPIDER_SOURCES));
      }
      startActivity(in);
      finish();
    } catch (Throwable e) {
      Log.w(TAG, "switch to mpv failed: " + e.getMessage());
      Toast.makeText(this, "切 mpv 失败", Toast.LENGTH_SHORT).show();
    }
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
    if (player != null) return;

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

    player = new ExoPlayer.Builder(this)
      .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
      .build();

    player.setAudioAttributes(AudioAttributes.DEFAULT, true);
    player.setPlayWhenReady(true);

    player.addListener(new Player.Listener() {
      @Override
      public void onPlaybackStateChanged(int state) {
        if (state == Player.STATE_READY) {
          hideStatus();
        }
      }

      @Override
      public void onPlayerError(PlaybackException error) {
        wasPlayingBeforeError = player != null && player.getPlayWhenReady();
        Log.w(TAG, "playback error: " + error.getErrorCodeName() + " " + error.getMessage());
        showStatus("播放失败：" + error.getErrorCodeName() + "\n点一下重试，按返回键退出");
      }
    });

    playerView.setPlayer(player);

    MediaItem item = buildMediaItem();
    player.setMediaItem(item, startPositionMs);
    player.prepare();
    player.play();
  }

  private MediaItem buildMediaItem() {
    MediaItem.Builder builder = new MediaItem.Builder().setUri(mediaUrl);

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
      player.setPlayWhenReady(true);
    } catch (Exception e) {
      Log.w(TAG, "retry failed: " + e.getMessage());
    }
  }

  @Override
  protected void onStart() {
    super.onStart();
    applyImmersiveMode();
    initPlayer();
  }

  @Override
  protected void onResume() {
    super.onResume();
    applyImmersiveMode();
  }

  @Override
  protected void onStop() {
    super.onStop();
    releasePlayer();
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
  }

  @Override
  protected void onDestroy() {
    releasePlayer();
    super.onDestroy();
  }
}
