package com.github.warren_bank.webmonkey.spider;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * player-bg-next-fix1：影视后台播放保活前台 Service。
 * 播放器实例仍留在 SpiderMpvPlayerActivity（mpv/media3 交不过来），
 * 这里只负责让进程保持前台优先级 + 常驻通知显示当前集，
 * 免得切后台/息屏后进程被冻结，一集播完 EOF 回调和下一集
 * 解析跑不起来、不能连续下一集。回前台 Activity 会 stop 它。
 */
public class SpiderBgKeepAliveService extends Service {

    private static final int NOTIF_ID = 1002;
    private static final String CHANNEL_ID = "spider_playback";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String title = intent == null ? "" : intent.getStringExtra("title");
        String ep = intent == null ? "" : intent.getStringExtra("ep");
        String text = intent == null ? "" : intent.getStringExtra("text");
        if (title == null) title = "";
        if (ep == null) ep = "";
        if (text == null || text.length() == 0) text = "正在后台播放，点此回到播放";
        try {
            Notification n = buildNotification(title, ep, text);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
            SpiderLog.log("player-bg-next-fix1 keepalive foreground ep=" + ep);
        } catch (Throwable e) {
            SpiderLog.log("player-bg-next-fix1 keepalive fail " + e);
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String title, String ep, String text) {
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "影视后台播放", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("蜘蛛播放器后台播放，点此回到播放");
            nm.createNotificationChannel(ch);
        }
        Intent in = new Intent(this, SpiderMpvPlayerActivity.class);
        in.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, in, flags);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        String t = ep.length() > 0 ? ep : title;
        if (title.length() > 0 && ep.length() > 0) t = title + " · " + ep;
        b.setContentTitle(t.length() > 0 ? t : "影视后台播放");
        b.setContentText(text);
        b.setSmallIcon(android.R.drawable.ic_media_play);
        b.setContentIntent(pi);
        b.setOngoing(true);
        return b.build();
    }
}
