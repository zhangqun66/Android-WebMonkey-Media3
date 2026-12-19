package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.github.warren_bank.webmonkey.reading.ReadingHomeActivity;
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

    /** 建一个标签栏（竖向：上面一行三个标签，下面一条 1dp 分割线）。 */
    public static LinearLayout buildTabBar(Activity act, int currentTab,
            int bg, int text, int textSub, int accent, int border) {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(bg);
        bar.setTag(currentTab);
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = new String[]{"影视", "阅读", "浏览"};
        for (int i = 0; i < 3; i++) {
            final int tab = i;
            // 每格竖向：文字 + 2dp accent 指示条（第十三批美化，
            // 当前标签才亮；文字上下 padding 12/10 + 指示条 2，
            // 总高跟原来 12/12 一致）。
            LinearLayout cell = new LinearLayout(act);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView tv = new TextView(act);
            tv.setText(names[i]);
            tv.setTextSize(15);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(act, 12), 0, dp(act, 10));
            cell.addView(tv);
            View indicator = new View(act);
            indicator.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(act, 2)));
            cell.addView(indicator);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    switchTab(act, tab);
                }
            });
            row.addView(cell);
        }
        bar.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        View div = new View(act);
        div.setBackgroundColor(border);
        bar.addView(div, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
        styleTabBar(bar, currentTab, bg, text, textSub, accent, border);
        return bar;
    }

    /** 给已建好的标签栏重新上色（换主题时调）。 */
    public static void styleTabBar(LinearLayout bar, int currentTab,
            int bg, int text, int textSub, int accent, int border) {
        if (bar == null) return;
        bar.setBackgroundColor(bg);
        bar.setTag(currentTab);
        if (bar.getChildCount() < 2) return;
        View rowV = bar.getChildAt(0);
        if (!(rowV instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) rowV;
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (!(c instanceof LinearLayout)) continue;
            LinearLayout cell = (LinearLayout) c;
            if (cell.getChildCount() < 2) continue;
            View tvV = cell.getChildAt(0);
            if (!(tvV instanceof TextView)) continue;
            TextView tv = (TextView) tvV;
            boolean cur = (i == currentTab);
            tv.setTextColor(cur ? accent : textSub);
            tv.getPaint().setFakeBoldText(cur);
            // 当前标签下 2dp accent 指示条，非当前透明。
            cell.getChildAt(1).setBackgroundColor(cur ? accent : 0);
        }
        View div = bar.getChildAt(1);
        if (div != null) div.setBackgroundColor(border);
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
