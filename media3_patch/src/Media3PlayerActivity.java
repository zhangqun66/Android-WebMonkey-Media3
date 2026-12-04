package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import java.util.HashMap;
import java.util.Map;

public class Media3PlayerActivity extends Activity {
  public static final String EXTRA_URL = "media3.url";
  public static final String EXTRA_REFERER = "media3.referer";
  public static final String EXTRA_USER_AGENT = "media3.user_agent";
  public static final String EXTRA_COOKIE = "media3.cookie";

  private ExoPlayer player;

  @Override
  protected void onCreate(@Nullable Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    getWindow().getDecorView().setSystemUiVisibility(
      View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    );

    String url = getIntent().getStringExtra(EXTRA_URL);
    if (url == null || url.trim().isEmpty()) { finish(); return; }

    PlayerView view = new PlayerView(this);
    view.setUseController(true);
    view.setResizeMode(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT);
    setContentView(view, new FrameLayout.LayoutParams(
      FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

    Map<String, String> headers = new HashMap<>();
    putHeader(headers, "User-Agent", getIntent().getStringExtra(EXTRA_USER_AGENT));
    putHeader(headers, "Referer", getIntent().getStringExtra(EXTRA_REFERER));
    putHeader(headers, "Cookie", getIntent().getStringExtra(EXTRA_COOKIE));

    DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
      .setAllowCrossProtocolRedirects(true)
      .setUserAgent(headers.containsKey("User-Agent") ? headers.get("User-Agent") : "Mozilla/5.0");
    if (!headers.isEmpty()) httpFactory.setDefaultRequestProperties(headers);

    player = new ExoPlayer.Builder(this)
      .setMediaSourceFactory(new DefaultMediaSourceFactory(httpFactory))
      .build();
    view.setPlayer(player);
    player.addListener(new Player.Listener() {
      @Override public void onPlayerError(PlaybackException error) {
        Toast.makeText(Media3PlayerActivity.this,
          "Media3 播放失败：" + error.getErrorCodeName(), Toast.LENGTH_LONG).show();
      }
    });
    player.setMediaItem(MediaItem.fromUri(Uri.parse(url)));
    player.prepare();
    player.play();
  }

  private static void putHeader(Map<String, String> headers, String name, String value) {
    if (value != null && !value.trim().isEmpty()) headers.put(name, value);
  }

  @Override protected void onStop() {
    super.onStop();
    releasePlayer();
  }

  @Override protected void onDestroy() {
    releasePlayer();
    super.onDestroy();
  }

  private void releasePlayer() {
    if (player != null) { player.release(); player = null; }
  }
}
