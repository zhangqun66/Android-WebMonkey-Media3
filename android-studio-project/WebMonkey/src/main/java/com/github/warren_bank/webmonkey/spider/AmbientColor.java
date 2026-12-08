package com.github.warren_bank.webmonkey.spider;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;

import java.util.HashMap;
import java.util.Map;

/**
 * AmbientColor：海报主色调计算（详情页/播放页氛围背景用，设计定稿 2026-12-08）。
 *
 * 不引 Palette 库（androidx 依赖，为取一个色不值得，且 swatch 选择不可控），
 * 自算色相直方图，结果可预期、可调参：
 *   1. 海报缩到 32x32 采样；
 *   2. 过滤近黑（V<0.08）/近白（V>0.92）/低饱和（S<0.12）像素，
 *      免得黑边白字灰雾把主色冲淡；
 *   3. 24 个色相桶直方图，权重 = S*(0.35+0.65V)，越鲜艳越亮权重越高——
 *      氛围色由图里最「有颜色」的部分决定，而不是被大面积暗部平均成灰褐色；
 *   4. 取权重最高的桶及左右相邻桶，像素按权重平均得主色；
 *   5. 渐变两端由主色派生：保留色相，饱和度钳制 0.38~0.62（防太艳），
 *      顶色明度 V=0.31，底色饱和度 +0.06（封顶 0.68）、明度 V=0.145。
 *      明度封顶同时保证白字对比足够。
 * chip/选集格底色 = 顶色向白混合约 12%，描边混合约 32%，
 * 控件跟着氛围色走但始终比背景亮一档。
 *
 * 结果按海报 URL 内存缓存（几十条足够），重进详情页直接用、不淡入。
 * compute 在调用线程跑（32x32 采样毫秒级），调用方放后台线程即可。
 */
public class AmbientColor {

    public static final int TOP = 0;
    public static final int BOTTOM = 1;
    public static final int CHIP_BG = 2;
    public static final int CHIP_STROKE = 3;

    private static final Map<String, int[]> CACHE = new HashMap<String, int[]>();

    public static int[] getCached(String url) {
        if (url == null || url.length() == 0) return null;
        synchronized (CACHE) {
            return CACHE.get(url);
        }
    }

    public static void putCached(String url, int[] colors) {
        if (url == null || url.length() == 0 || colors == null) return;
        synchronized (CACHE) {
            if (CACHE.size() > 64) CACHE.clear();
            CACHE.put(url, colors);
        }
    }

    /** 算主色渐变四色 {顶, 底, chip底, chip描边}；图无效/无有效像素返回 null。 */
    public static int[] compute(Bitmap bmp) {
        try {
            if (bmp == null || bmp.isRecycled()) return null;
            Bitmap small = Bitmap.createScaledBitmap(bmp, 32, 32, true);
            if (small == null) return null;
            int[] px = new int[32 * 32];
            small.getPixels(px, 0, 32, 0, 0, 32, 32);
            if (small != bmp) small.recycle();

            double[] sumW = new double[24];
            double[] sumR = new double[24];
            double[] sumG = new double[24];
            double[] sumB = new double[24];
            float[] hsv = new float[3];
            int valid = 0;
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                if (Color.alpha(c) < 128) continue;
                Color.colorToHSV(c, hsv);
                float s = hsv[1];
                float v = hsv[2];
                if (v < 0.08f || v > 0.92f || s < 0.12f) continue;
                int bucket = (int) (hsv[0] / 15f) % 24;
                double w = s * (0.35 + 0.65 * v);
                sumW[bucket] += w;
                sumR[bucket] += w * Color.red(c);
                sumG[bucket] += w * Color.green(c);
                sumB[bucket] += w * Color.blue(c);
                valid++;
            }
            if (valid == 0) return null;

            int main = 0;
            for (int i = 1; i < 24; i++) {
                if (sumW[i] > sumW[main]) main = i;
            }
            double w = 0, r = 0, g = 0, b = 0;
            for (int d = -1; d <= 1; d++) {
                int idx = (main + d + 24) % 24;
                w += sumW[idx];
                r += sumR[idx];
                g += sumG[idx];
                b += sumB[idx];
            }
            if (w <= 0) return null;
            int mainColor = Color.rgb((int) Math.round(r / w),
                    (int) Math.round(g / w), (int) Math.round(b / w));
            Color.colorToHSV(mainColor, hsv);
            float hue = hsv[0];
            float sat = clamp(hsv[1], 0.38f, 0.62f);
            int top = Color.HSVToColor(new float[] { hue, sat, 0.31f });
            int bottom = Color.HSVToColor(new float[] {
                    hue, Math.min(sat + 0.06f, 0.68f), 0.145f });
            int chipBg = blend(top, 0xFFFFFFFF, 0.12f);
            int chipStroke = blend(top, 0xFFFFFFFF, 0.32f);
            return new int[] { top, bottom, chipBg, chipStroke };
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 两色混合：frac=0 全 a，frac=1 全 b（alpha 取 a 的）。 */
    public static int blend(int a, int b, float frac) {
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * frac);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * frac);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * frac);
        return Color.argb(Color.alpha(a), r, g, bl);
    }

    public static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    /** 上下渐变 Drawable（氛围背景用）。 */
    public static GradientDrawable gradient(int top, int bottom) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { top, bottom });
    }

    /**
     * 海报氛围背景强虚化（详情页头部/播放页歌词背景共用，fix2 2026-12-08）。
     * 上一版只缩到 28px 宽放大，海报上的白色书法标题字形还在，被放大成
     * 巨型像素块。这一版四招叠加，字形/人脸彻底融成氛围色块：
     *   1. 缩到 14px 宽（高按比例，钳制 8~20），细节先没大半；
     *   2. 小图上 3 遍半径 3 的盒式模糊（图小，纯 Java 毫秒级），
     *      残余笔画边缘全化开；
     *   3. 压暗 + 降饱和（深色主题亮度 x0.68、饱和 -35%；浅色 x0.88/-25%），
     *      白标题块压下去，背景只留氛围色；
     *   4. 双线性放大回 196px 宽再交给 ImageView 拉满，放大链全程平滑，
     *      不出马赛克块。
     * 调用线程跑（后台），失败返回 null，调用方回落主题背景。
     */
    public static Bitmap blurredBackground(Bitmap src, boolean darkTheme) {
        try {
            if (src == null || src.isRecycled()) return null;
            int sw = src.getWidth();
            int sh = src.getHeight();
            if (sw <= 0 || sh <= 0) return null;
            int w = 14;
            int h = Math.max(8, Math.min(20, Math.round(14f * sh / sw)));
            Bitmap small = Bitmap.createScaledBitmap(src, w, h, true);
            if (small == null) return null;
            int[] px = new int[w * h];
            small.getPixels(px, 0, w, 0, 0, w, h);
            if (small != src) small.recycle();
            for (int pass = 0; pass < 3; pass++) {
                px = boxBlur(px, w, h, 3);
            }
            float dim = darkTheme ? 0.68f : 0.88f;
            float desat = darkTheme ? 0.35f : 0.25f;
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                int r = Color.red(c);
                int g = Color.green(c);
                int b = Color.blue(c);
                int gray = (r * 30 + g * 59 + b * 11) / 100;
                r = Math.round((r + (gray - r) * desat) * dim);
                g = Math.round((g + (gray - g) * desat) * dim);
                b = Math.round((b + (gray - b) * desat) * dim);
                px[i] = Color.rgb(clamp255(r), clamp255(g), clamp255(b));
            }
            Bitmap tiny = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            Bitmap big = Bitmap.createScaledBitmap(tiny, 196,
                    Math.max(1, Math.round(196f * h / w)), true);
            if (big != tiny) tiny.recycle();
            return big;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    /** 一遍可分离盒式模糊（横+竖），边缘钳制不缩边。 */
    private static int[] boxBlur(int[] px, int w, int h, int radius) {
        int[] tmp = new int[px.length];
        int[] out = new int[px.length];
        int span = radius * 2 + 1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0;
                for (int k = -radius; k <= radius; k++) {
                    int sx = Math.max(0, Math.min(w - 1, x + k));
                    int c = px[y * w + sx];
                    r += Color.red(c);
                    g += Color.green(c);
                    b += Color.blue(c);
                }
                tmp[y * w + x] = Color.rgb(r / span, g / span, b / span);
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0;
                for (int k = -radius; k <= radius; k++) {
                    int sy = Math.max(0, Math.min(h - 1, y + k));
                    int c = tmp[sy * w + x];
                    r += Color.red(c);
                    g += Color.green(c);
                    b += Color.blue(c);
                }
                out[y * w + x] = Color.rgb(r / span, g / span, b / span);
            }
        }
        return out;
    }
}
