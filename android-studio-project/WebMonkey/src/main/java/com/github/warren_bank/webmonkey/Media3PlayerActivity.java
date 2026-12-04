package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.content.Intent;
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
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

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
    if (subtitle != null && subtitle.startsWith("http")) {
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
