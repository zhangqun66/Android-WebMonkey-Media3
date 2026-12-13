package com.github.warren_bank.webmonkey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

/**
 * browser-render-fix10: 浏览器前台保活服务。
 * 日志证据：avail 约 3GB、lowMemory=false，trim 时
 * importance=400（缓存级）后渲染进程 gone；干净 profile
 * 仍 gone 排除 profile 损坏。浏览器打开期间以前台服务
 * 身份跑着，防进程被系统降级回收渲染进程；浏览器关闭
 * （onDestroy）即停，不常驻后台。只保活，不碰页面逻辑。
 */
public class BrowserKeepAliveService extends Service {

  private static final String CHANNEL_ID = "browser_keepalive";
  private static final int NOTIF_ID = 1002;

  public static void start(Context context) {
    try {
      Intent intent = new Intent(context, BrowserKeepAliveService.class);
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent);
      } else {
        context.startService(intent);
      }
    } catch (Throwable e) {
      SpiderLog.logSync("browser-render-fix10 keepalive startFail err=" + e);
    }
  }

  public static void stop(Context context) {
    try {
      context.stopService(new Intent(context, BrowserKeepAliveService.class));
    } catch (Throwable ignored) {}
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    NotificationManager nm =
        (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      NotificationChannel channel = new NotificationChannel(
          CHANNEL_ID, "浏览器保活", NotificationManager.IMPORTANCE_LOW);
      channel.setDescription("浏览器打开期间防页面被系统回收");
      nm.createNotificationChannel(channel);
    }
    Notification notification;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      notification = new Notification.Builder(this, CHANNEL_ID)
          .setSmallIcon(android.R.drawable.ic_dialog_info)
          .setContentTitle("lzweb 浏览器")
          .setContentText("页面保活中，关闭浏览器即停止")
          .setOngoing(true)
          .build();
    } else {
      notification = new Notification.Builder(this)
          .setSmallIcon(android.R.drawable.ic_dialog_info)
          .setContentTitle("lzweb 浏览器")
          .setContentText("页面保活中，关闭浏览器即停止")
          .setOngoing(true)
          .build();
    }
    try {
      if (Build.VERSION.SDK_INT >= 29) {
        startForeground(NOTIF_ID, notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
      } else {
        startForeground(NOTIF_ID, notification);
      }
      SpiderLog.logSync("browser-render-fix10 keepalive foreground=true");
    } catch (Throwable e) {
      SpiderLog.logSync("browser-render-fix10 keepalive foreground=false err=" + e);
      stopSelf();
    }
    return START_NOT_STICKY;
  }

  @Override
  public void onDestroy() {
    try { stopForeground(true); } catch (Throwable ignored) {}
    super.onDestroy();
  }
}
