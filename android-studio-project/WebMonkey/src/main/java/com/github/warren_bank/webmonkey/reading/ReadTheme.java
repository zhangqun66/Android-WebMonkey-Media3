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
    public static final int RADIUS_GLASS = 24;     // 玻璃卡片圆角比普通卡片大
    /** 玻璃顶：纯白不透明——顶部一道亮边，原图的玻璃就是顶上最亮，像光打在玻璃上。 */
    public static int glassGlossColor() { return 0xFFFFFFFF; }
    /** 玻璃上段：暖白 91% 透明（#FFF6EC），亮边往下过渡。 */
    public static int glassHiColor() { return 0xE8FFF6EC; }
    /** 玻璃中段：暖白 82% 透明（#FFF2E6），整张卡的主色，暖奶白。 */
    public static int glassCardColor() { return 0xD2FFF2E6; }
    /** 玻璃下端：暖白 78% 透明（#FFEBDC），底部略深一点，光从上往下打的感觉。 */
    public static int glassLowColor() { return 0xC8FFEBDC; }
    /** 玻璃描边：纯白亮边。 */
    public static int glassBorderColor() { return 0xFFFFFFFF; }

    /** 页面底：玻璃开时是斜渐变，直接从原图背景取的色（淡粉紫 -> 灰紫 -> 暖灰 -> 淡紫灰），
     *  关时就是原来的纯色 BG。原图的底是偏冷的灰紫调，卡片是偏暖的奶白，
     *  冷底衬暖卡，玻璃感才出来；之前底色太白，卡片透不出颜色。 */
    public static android.graphics.drawable.Drawable pageBackground(Context ctx) {
        if (!GLASS) return new android.graphics.drawable.ColorDrawable(BG);
        return new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFEEE3E9, 0xFFE2DCDF, 0xFFDCD1CF, 0xFFD6CDD2});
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
