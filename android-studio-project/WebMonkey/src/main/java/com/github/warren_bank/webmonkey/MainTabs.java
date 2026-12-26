package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.github.warren_bank.webmonkey.reading.ReadingHomeActivity;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;
import com.github.warren_bank.webmonkey.spider.SpiderHomeActivity;

/**
 * MainTabs：三个主页面（浏览 / 影视 / 阅读）共用的顶部标签栏。
 *
 * 点一下切页面，当前页的标签用主色加粗高亮。切换用
 * CLEAR_TOP|SINGLE_TOP：目标页已在返回栈里就提到前面，不重建；
 * 点当前页什么也不做。三个页面各放一份，样式由各页自己传颜色，
 * 所以换主题时要调 styleTabBar 重新上色。
 */
public class MainTabs {
    // tabs-order-fix1: 影视第一，阅读第二，浏览最后
    public static final int TAB_SPIDER = 0;
    public static final int TAB_READING = 1;
    public static final int TAB_BROWSE = 2;

    private static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** notop-home-fix1: 顶部三段（影视/阅读/浏览）已去掉，
     * 主页面（荷塘主页）就是总入口选分类。保留空栏占位让各页
     * 原有 addView/styleTabBar 调用不用改，高度为 0 不占空间。
     * 回主页靠各页的 ⌂ 按钮和系统返回键。 */
    public static LinearLayout buildTabBar(Activity act, int currentTab,
            int bg, int text, int textSub, int accent, int border) {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setVisibility(View.GONE);
        bar.setTag(currentTab);
        return bar;
    }

    private static int mix(int a, int b, float t) {
        int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /** 给已建好的标签栏重新上色（换主题时调）。 */
    public static void styleTabBar(LinearLayout bar, int currentTab,
            int bg, int text, int textSub, int accent, int border) {
        if (bar == null || bar.getChildCount() < 2) return;
        // 现代模式：胶囊分段，颜色随公共主题设置（SpiderTheme）：
        // 顶栏渐变 topBg -> accent 混合，选中 accent 药丸。
        SpiderTheme theme = SpiderTheme.load(bar.getContext());
        bar.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{theme.topBg | 0xFF000000, mix(theme.topBg, theme.accent, 0.55f)}));
        bar.setTag(currentTab);
        if (bar.getChildCount() < 2) return;
        View rowV = bar.getChildAt(0);
        if (!(rowV instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) rowV;
        GradientDrawable seg = new GradientDrawable();
        seg.setColor((theme.text & 0x00FFFFFF) | 0x28000000);
        seg.setCornerRadius(dp((Activity) bar.getContext(), 24));
        row.setBackground(seg);
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (!(c instanceof LinearLayout)) continue;
            LinearLayout cell = (LinearLayout) c;
            if (cell.getChildCount() < 2) continue;
            View tvV = cell.getChildAt(0);
            if (!(tvV instanceof TextView)) continue;
            TextView tv = (TextView) tvV;
            boolean cur = (i == currentTab);
            tv.setTextColor(cur ? theme.accentText : theme.textSub);
            tv.getPaint().setFakeBoldText(cur);
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(cur ? theme.accent : Color.TRANSPARENT);
            pill.setCornerRadius(dp((Activity) bar.getContext(), 20));
            tv.setBackground(pill);
            cell.getChildAt(1).setBackgroundColor(0);
        }
        View div = bar.getChildAt(1);
        if (div != null) div.setBackgroundColor(Color.TRANSPARENT);
    }

    /** 点标签切页面。目标已在栈里就提到前面，不重建；点当前页不做事。 */
    public static void switchTab(Activity act, int tab) {
        Class<?> cls;
        if (tab == TAB_SPIDER) cls = SpiderHomeActivity.class;
        else if (tab == TAB_READING) cls = ReadingHomeActivity.class;
        else cls = BrowserActivity.class;
        Intent in = new Intent(act, cls);
        in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        act.startActivity(in);
    }
}
