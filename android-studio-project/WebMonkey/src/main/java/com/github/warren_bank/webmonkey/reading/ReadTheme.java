package com.github.warren_bank.webmonkey.reading;

import android.content.Context;

import com.github.warren_bank.webmonkey.spider.SpiderTheme;

/**
 * ReadTheme：阅读外围页的统一主题（书架 / 搜索 / 详情 / 书源 / 发现共用）。
 * 颜色、圆角、间距、字号全集中在这里，改一行全站生效。
 * 小说阅读器（NovelUiManager）有自己的设置，不走这套；旧版阅读器也不走。
 *
 * 主题统一：颜色不再写死，跟着影视侧 SpiderTheme 走——各阅读页在 onCreate
 *（Home / Detail 还在 onResume）里调 refresh(this) 刷进来；默认值仍是
 * oled 深色，refresh 之前先用这套，页面不会闪一下浅色。
 */
public final class ReadTheme {
    private ReadTheme() {}

    // ---- 颜色（跟 SpiderTheme 走，由 refresh() 刷进来；默认值 oled 深色）----
    public static int BG = 0xFF080808;          // 页面底：近黑
    public static int CARD = 0xFF141416;        // 卡片底：深灰
    public static int TEXT = 0xFFFFFFFF;        // 主字：白
    public static int TEXT_SUB = 0xFF9E9E9E;    // 次字：中灰
    public static int BORDER = 0xFF2A2A2E;      // 分割线 / 描边：深灰
    public static int ACCENT = 0xFF00E676;      // 主色：亮绿
    public static int ACCENT_TEXT = 0xFF000000; // 主色上的字：黑
    public static int INPUT_BG = 0xFF1E1E1E;    // 输入框底：深灰
    public static int COVER_PH = 0xFF1E1E1E;    // 封面占位：深灰

    // ---- 玻璃效果（开关存在 ReadStore，refresh 时读进来；默认关）----
    // 玻璃 = 浅色毛玻璃（跟用户发的图一样）：浅薄荷底 + 深字 + 白玻璃卡。
    // 开着整个外围页翻浅（书架 / 搜索 / 详情 / 书源 / 发现），
    // 关了就是原来的深色主题；看小说界面不走这套，不动。
    public static boolean GLASS = false;
    public static final int RADIUS_GLASS = 28;     // 玻璃卡片圆角比普通卡片大，原图的角更圆
    /** 玻璃渐变色（6 段，均分）：全是白，只变透明度——顶上纯白亮边，往下越来越透，
     *  底部只剩 30% 白，底色透出来就暗了，顶亮底暗才有明暗、才立体。
     *  之前整张卡一个透明度，平得像纸；真正的玻璃是上面亮、下面暗，有光影才有厚度。
     *  注意：不要用 setColors(colors, offsets)——那是 API 29 的方法，minSdk 26，
     *  构建 lint（abortOnError true）会报 NewApi 直接失败，低版本机器跑起来也会崩。 */
    public static int[] glassGradientColors() {
        return new int[]{0xFFFFFFFF, 0xCCFFFFFF, 0x99FFFFFF, 0x73FFFFFF, 0x59FFFFFF, 0x4DFFFFFF};
    }
    /** 玻璃描边：纯白亮边。 */
    public static int glassBorderColor() { return 0xFFFFFFFF; }

    /** 页面底：玻璃开时是位图底（白底 + 淡粉淡紫柔光斑，像一张模糊的照片），关时就是原来的纯色 BG。
     *  磨砂玻璃要的是背景模糊：底本身是一张柔和的淡彩图（白 / 淡粉 / 淡紫交融），
     *  卡片半透明盖在上面，底色透出来又被卡片柔化，才是磨砂感。
     *  位图按屏尺寸只画一次，缓存起来。 */
    private static android.graphics.Bitmap glassBgBitmap = null;
    private static int glassBgW = 0, glassBgH = 0;
    public static android.graphics.drawable.Drawable pageBackground(Context ctx) {
        if (!GLASS) return new android.graphics.drawable.ColorDrawable(BG);
        android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int w = dm.widthPixels, h = dm.heightPixels;
        if (glassBgBitmap == null || glassBgW != w || glassBgH != h) {
            glassBgBitmap = renderGlassBackground(w, h);
            glassBgW = w; glassBgH = h;
        }
        return new android.graphics.drawable.BitmapDrawable(ctx.getResources(), glassBgBitmap);
    }
    /** 画玻璃底：白底打底，再叠八团淡彩柔光斑（淡粉 / 淡紫 / 蜜桃 / 淡蓝），
     *  每团都是径向渐变、边缘淡出到透明，互相交叠，像一张模糊的照片。
     *  LinearGradient / RadialGradient 带位置的构造器都是 API 1 就有的方法，
     *  跟 GradientDrawable.setColors 带位置（API 29）不是一回事，放心用。 */
    private static android.graphics.Bitmap renderGlassBackground(int w, int h) {
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(
                w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        c.drawColor(0xFFFFFFFF);
        drawGlassBlob(c, w * 0.20f, h * 0.08f, w * 0.43f, 0x6EF8D8E8);
        drawGlassBlob(c, w * 0.80f, h * 0.12f, w * 0.40f, 0x64E0D8F8);
        drawGlassBlob(c, w * 0.50f, h * 0.25f, w * 0.45f, 0x5AF8E0C8);
        drawGlassBlob(c, w * 0.15f, h * 0.45f, w * 0.43f, 0x5AD8E8F0);
        drawGlassBlob(c, w * 0.85f, h * 0.50f, w * 0.40f, 0x5FF0D0E0);
        drawGlassBlob(c, w * 0.35f, h * 0.70f, w * 0.45f, 0x5AE8DCF8);
        drawGlassBlob(c, w * 0.80f, h * 0.85f, w * 0.43f, 0x55D0E0F0);
        drawGlassBlob(c, w * 0.25f, h * 0.92f, w * 0.38f, 0x50F8DCD8);
        return bm;
    }
    /** 一团柔光斑：中心是暖色（带透明度），边缘淡出到透明。 */
    private static void drawGlassBlob(android.graphics.Canvas c, float cx, float cy, float r, int color) {
        android.graphics.Paint p = new android.graphics.Paint();
        p.setShader(new android.graphics.RadialGradient(cx, cy, r,
                new int[]{color, 0x00000000}, new float[]{0f, 1f},
                android.graphics.Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, p);
    }

    /** 从当前 SpiderTheme 复制颜色进来（各阅读页 onCreate / onResume 时调）。 */
    public static void refresh(Context ctx) {
        SpiderTheme t = SpiderTheme.load(ctx);
        BG = t.bg;
        CARD = t.card;
        TEXT = t.text;
        TEXT_SUB = t.textSub;
        BORDER = t.border;
        ACCENT = t.accent;
        ACCENT_TEXT = t.accentText;
        INPUT_BG = t.inputBg;
        COVER_PH = t.card;
        GLASS = ReadStore.isGlassEffect(ctx);
        if (GLASS) {
            // 浅色玻璃整套：浅薄荷底 + 深字 + 白卡（主色跟影视走不动，
            // 薄荷绿按钮 + 黑字在浅底上正好）。
            BG = 0xFFEAF6F1;        // 浅薄荷底（渐变到底是它，顶部再掺主色）
            CARD = 0xFFFFFFFF;      // 次按钮底：白
            TEXT = 0xFF1A1A1A;      // 主字：近黑
            TEXT_SUB = 0xFF5A6B64;  // 次字：深灰绿
            BORDER = 0xFFC4DAD0;    // 描边：浅绿灰
            INPUT_BG = 0xFFFFFFFF;  // 输入框底：白（玻璃时走玻璃卡片）
            COVER_PH = 0xFFE2E2E2;  // 封面占位：浅灰
        }
    }

    // ---- 圆角（dp）----
    public static final int RADIUS_CARD = 12;
    public static final int RADIUS_BUTTON = 20;
    public static final int RADIUS_INPUT = 10;
    public static final int RADIUS_CHIP = 16;
    public static final int RADIUS_COVER = 6;

    // ---- 间距（dp）----
    public static final int PAD_PAGE = 16;
    public static final int PAD_CARD = 12;
    public static final int GAP = 8;
    public static final int GAP_LARGE = 12;

    // ---- 字号（sp）----
    public static final int SIZE_TITLE = 20;
    public static final int SIZE_BOOK = 16;
    public static final int SIZE_SUB = 13;
    public static final int SIZE_HINT = 12;
    public static final int SIZE_BUTTON = 14;
    public static final int SIZE_SECTION = 13;
}
