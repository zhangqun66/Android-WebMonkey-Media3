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
    // Media3 播放器的后台播放开关（浏览器视频和蜘蛛视频共用）：开着时按 Home、
    // 锁屏、切到别的 App，声音继续播，通知栏点一下回到播放器。默认关。
    private static final String KEY_BACKGROUND_PLAY = "background_play";

    private SpiderPlayerPrefs() {}

    public static boolean isBackgroundPlay(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getBoolean(KEY_BACKGROUND_PLAY, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setBackgroundPlay(Context context, boolean enabled) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putBoolean(KEY_BACKGROUND_PLAY, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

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

    // 线路记忆：同一站点同一影片记住上次选的线路名（from），下次进详情/
    // 播放页默认走它。键 = siteKey + vodId（没有 vodId 时调用方传片名）。
    private static String lineKey(String siteKey, String vodKey) {
        return "line|" + (siteKey == null ? "" : siteKey) + "|"
                + (vodKey == null ? "" : vodKey);
    }

    public static void rememberLine(Context context, String siteKey,
                                    String vodKey, String flag) {
        if (flag == null || flag.length() == 0) return;
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(lineKey(siteKey, vodKey), flag).apply();
        } catch (Throwable ignored) {
        }
    }

    public static String recalledLine(Context context, String siteKey, String vodKey) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String flag = prefs.getString(lineKey(siteKey, vodKey), "");
            return flag == null ? "" : flag;
        } catch (Throwable ignored) {
            return "";
        }
    }

    // bili-quality-fix1：记住用户选的清晰度高度（DASH 轨道切换），
    // 下次进播放页轨道就绪时自动套上；0 = 没选过，走播放器自适应。
    public static void rememberQualityHeight(Context context, int height) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putInt("quality_height", height).apply();
        } catch (Throwable ignored) {
        }
    }

    public static int recalledQualityHeight(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getInt("quality_height", 0);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    // bili-quality-fix2：记住用户选的哔哩清晰度 qn（ep id acceptQuality
    // 里的一档），下次解析时把该档排到 ep id 首位默认播；0 = 没选过。
    public static void rememberQualityQn(Context context, int qn) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putInt("quality_qn", qn).apply();
        } catch (Throwable ignored) {
        }
    }

    public static int recalledQualityQn(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getInt("quality_qn", 0);
        } catch (Throwable ignored) {
            return 0;
        }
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
