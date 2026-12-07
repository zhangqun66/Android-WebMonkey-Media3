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

    /** 页面底：原来的纯色 BG（玻璃已删）。 */
    public static android.graphics.drawable.Drawable pageBackground(Context ctx) {
        return new android.graphics.drawable.ColorDrawable(BG);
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
