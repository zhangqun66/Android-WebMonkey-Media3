package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 蜘蛛播放页的播放器选择：Media3（默认）/ mpv（可选）。
 * 存在 SharedPreferences 里，换集、换源、重启都保留上次的选择。
 * 默认 Media3：系统自带 ExoPlayer，启动快、省电、占包小；
 * mpv 是备选，Media3 播不了的地址（比如要嗅探的 parse=1、特殊协议）
 * 可以切到 mpv 再试。
 */
public final class SpiderPlayerPrefs {

    public static final String ENGINE_MEDIA3 = "media3";
    public static final String ENGINE_MPV = "mpv";

    private static final String PREFS_NAME = "spider_player";
    private static final String KEY_ENGINE = "engine";

    private SpiderPlayerPrefs() {}

    public static String getEngine(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String engine = prefs.getString(KEY_ENGINE, ENGINE_MEDIA3);
            if (ENGINE_MPV.equals(engine)) return ENGINE_MPV;
            return ENGINE_MEDIA3;
        } catch (Throwable ignored) {
            return ENGINE_MEDIA3;
        }
    }

    public static boolean isMedia3(Context context) {
        return ENGINE_MEDIA3.equals(getEngine(context));
    }

    public static void setEngine(Context context, String engine) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(KEY_ENGINE,
                    ENGINE_MPV.equals(engine) ? ENGINE_MPV : ENGINE_MEDIA3).apply();
        } catch (Throwable ignored) {
        }
    }
}
