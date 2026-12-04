package com.github.warren_bank.webmonkey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Media3 播放器的后台保活服务：只负责两件事——
 * 1) 以前台服务身份跑着，让系统别杀掉正在后台播声音的进程；
 * 2) 在通知栏挂一条“正在后台播放”，点一下回到播放器。
 *
 * 播放器本身还在 Media3PlayerActivity 里（不在 Service 里），所以
 * Service 不碰任何播放逻辑：Activity 退到后台时不释放播放器，回来时
 * 停掉 Service、把画面重新挂回去；Activity 真正退出（按返回、划掉）
 * 时释放播放器并停掉 Service。
 *
 * 用系统自带的 Notification.Builder（minSdk 26，够用了，不引 androidx.core）。
 * 清单里已经有 FOREGROUND_SERVICE / FOREGROUND_SERVICE_MEDIA_PLAYBACK 权限。
 */
public class Media3BackgroundService extends Service {

  private static final String TAG = "Media3BgService";
  private static final String CHANNEL_ID = "media3_background";
  private static final int NOTIF_ID = 1001;

  /** 启动：把播放页的 intent 原样带过来（url、标题、Referer 等），通知点一下能用它恢复。 */
  public static void start(Context context, Intent srcIntent) {
    try {
      Intent intent = new Intent(context, Media3BackgroundService.class);
      if (srcIntent != null) intent.putExtras(srcIntent);
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent);
      } else {
        context.startService(intent);
      }
    } catch (Throwable e) {
      Log.w(TAG, "start foreground service failed: " + e.getMessage());
    }
  }

  public static void stop(Context context) {
    try {
      context.stopService(new Intent(context, Media3BackgroundService.class));
    } catch (Throwable ignored) {
    }
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    String title = null;
    if (intent != null) title = intent.getStringExtra(Media3PlayerActivity.EXTRA_TITLE);
    if (title == null || title.isEmpty()) title = "正在后台播放";

    NotificationManager nm =
        (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      NotificationChannel channel = new NotificationChannel(
          CHANNEL_ID, "后台播放", NotificationManager.IMPORTANCE_LOW);
      channel.setDescription("视频在后台继续播放时的通知，点一下回到播放器");
      nm.createNotificationChannel(channel);
    }

    // 点通知回到播放器：播放页还在就把它提到前面；已经被系统回收了，
    // 就用带过来的 url 等信息重新打开同一集。
    Intent back = new Intent(this, Media3PlayerActivity.class);
    back.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
    if (intent != null) back.putExtras(intent);
    int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
    }
    PendingIntent contentIntent =
        PendingIntent.getActivity(this, 0, back, pendingFlags);

    Notification notification;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      notification = new Notification.Builder(this, CHANNEL_ID)
          .setSmallIcon(android.R.drawable.ic_media_play)
          .setContentTitle(title)
          .setContentText("正在后台播放，点击返回播放器")
          .setContentIntent(contentIntent)
          .setOngoing(true)
          .build();
    } else {
      notification = new Notification.Builder(this)
          .setSmallIcon(android.R.drawable.ic_media_play)
          .setContentTitle(title)
          .setContentText("正在后台播放，点击返回播放器")
          .setContentIntent(contentIntent)
          .setOngoing(true)
          .build();
    }

    try {
      startForeground(NOTIF_ID, notification);
    } catch (Throwable e) {
      Log.w(TAG, "startForeground failed: " + e.getMessage());
      stopSelf();
    }
    // 不粘性：进程真被杀了也不用重启 Service（播放器已经没了，通知没意义）。
    return START_NOT_STICKY;
  }

  @Override
  public void onDestroy() {
    try {
      stopForeground(true);
    } catch (Throwable ignored) {
    }
    super.onDestroy();
  }
}
