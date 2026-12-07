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
    public static final int RADIUS_GLASS = 20;     // 玻璃卡片圆角比普通卡片大
    /** 玻璃底：白 55% 透明（浅色玻璃，透出底下的浅薄荷渐变）。 */
    public static int glassCardColor() { return 0x8CFFFFFF; }
    /** 玻璃顶高光：白 85% 透明，渐变上端。 */
    public static int glassHiColor() { return 0xD9FFFFFF; }
    /** 玻璃描边：纯白亮边。 */
    public static int glassBorderColor() { return 0xFFFFFFFF; }

    /** 页面底：玻璃开时是柔和竖渐变（顶部往 BG 里掺 22% 主色，到底部回到 BG），
     *  关时就是原来的纯色 BG。玻璃卡片是半透明的，只有底下有渐变可透，
     *  卡片上下颜色不一样，才看得出是毛玻璃；纯色底透不出东西。 */
    public static android.graphics.drawable.Drawable pageBackground(Context ctx) {
        if (!GLASS) return new android.graphics.drawable.ColorDrawable(BG);
        return new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{mixColor(BG, ACCENT, 0.22f), BG});
    }

    /** 两色按比例混（f 是 tint 占的份，0~1）。 */
    private static int mixColor(int base, int tint, float f) {
        int r = Math.round(((base >> 16) & 0xFF) * (1 - f) + ((tint >> 16) & 0xFF) * f);
        int g = Math.round(((base >> 8) & 0xFF) * (1 - f) + ((tint >> 8) & 0xFF) * f);
        int b = Math.round((base & 0xFF) * (1 - f) + (tint & 0xFF) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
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
