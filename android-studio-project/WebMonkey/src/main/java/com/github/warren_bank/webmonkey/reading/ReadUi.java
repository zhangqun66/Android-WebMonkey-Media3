package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.WindowInsets;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

/**
 * ReadUi：阅读页面的通用 UI 小工具，Java 8、无 lambda、无 AndroidX。
 *
 * 避开系统状态栏：App 的 targetSdk 是 35，Android 15 起强制 edge-to-edge，
 * 状态栏会盖在内容上面。阅读页之前只留了 12dp 顶边距，标题/按钮会被
 * 状态栏（时间、电量那一行，通常 24~28dp，刘海屏更高）盖住。
 *
 * 做法：先按系统资源里的 status_bar_height 预留一截顶边距（兜底，
 * 大部分手机都准）；再挂一个 WindowInsets 监听，系统真正报上来的
 * 状态栏高度到了就按那个高度重新算一遍，不会叠加两次。
 * 底部导航栏也一样：按 navigation_bar_height 预留底边距，再挂 WindowInsets
 * 监听按系统真正报的底部高度重算。原来只留了顶部，底部的菜单/最后一行正文
 * 会被三键导航栏或手势条盖住。
 */
public class ReadUi {
    public static int statusBarHeight(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return ctx.getResources().getDimensionPixelSize(id);
        } catch (Throwable t) {
            SpiderLog.log("native reading statusbar height fail err=" + t);
        }
        // 拿不到就按 24dp 估
        return Math.round(24 * ctx.getResources().getDisplayMetrics().density);
    }

    public static int navigationBarHeight(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (id > 0) return ctx.getResources().getDimensionPixelSize(id);
        } catch (Throwable t) {
            SpiderLog.log("native reading navbar height fail err=" + t);
        }
        // 拿不到就按 48dp 估
        return Math.round(48 * ctx.getResources().getDisplayMetrics().density);
    }

    /** 在 setContentView(root) 之前调：给 root 顶部留出状态栏高度、底部留出导航栏高度。 */
    public static void avoidStatusBar(Activity activity, final View root) {
        final int baseTop = root.getPaddingTop();
        final int baseLeft = root.getPaddingLeft();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();
        final int sb = statusBarHeight(activity);
        final int nb = navigationBarHeight(activity);
        SpiderLog.log("native reading statusbar height=" + sb + " navbar=" + nb + " baseTop=" + baseTop);
        root.setPadding(baseLeft, baseTop + sb, baseRight, baseBottom + nb);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                if (top > 0 || bottom > 0) {
                    v.setPadding(baseLeft, baseTop + (top > 0 ? top : sb),
                            baseRight, baseBottom + (bottom > 0 ? bottom : nb));
                }
                return insets;
            }
        });
    }

    // ==========================================
    //      统一浅色暖纸主题的通用组件（书架 / 搜索 / 详情 / 书源 / 发现共用）
    // ==========================================

    public static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static android.graphics.drawable.GradientDrawable rounded(Context ctx, int color, int radiusDp) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    public static android.graphics.drawable.GradientDrawable roundedStroke(Context ctx, int color, int strokeColor, int radiusDp) {
        android.graphics.drawable.GradientDrawable d = rounded(ctx, color, radiusDp);
        d.setStroke(dp(ctx, 1), strokeColor);
        return d;
    }

    /** 玻璃卡片底：顶部纯白亮边 + 往下暖奶白渐深 + 亮色描边 + 24dp 圆角。
     *  之前整张一个色太平，看着像实心暖卡；原图的玻璃是顶上最亮、越往下越暖，
     *  光感就靠这道竖渐变（setColors 带位置：亮边只占顶部 12%）。 */
    public static android.graphics.drawable.Drawable glassCardBackground(Context ctx) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setOrientation(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM);
        d.setColors(
                new int[]{ReadTheme.glassGlossColor(), ReadTheme.glassHiColor(),
                        ReadTheme.glassCardColor(), ReadTheme.glassLowColor()},
                new float[]{0f, 0.12f, 0.55f, 1f});
        d.setCornerRadius(dp(ctx, ReadTheme.RADIUS_GLASS));
        d.setStroke(dp(ctx, 1), ReadTheme.glassBorderColor());
        return d;
    }

    /** 玻璃卡片的柔和投影：玻璃开时把卡片浮起来（8dp），关时贴底。
     *  没投影卡片是平贴在底上的，有投影才有厚度。ListView 的行复用，
     *  关的时候要显式清 0，不然复用的行还带着投影。 */
    public static void cardShadow(android.view.View v, Context ctx) {
        try {
            if (v == null) return;
            v.setElevation(ReadTheme.GLASS ? dp(ctx, 10) : 0);
        } catch (Throwable ignored) {}
    }

    /** 卡片底：玻璃开时是玻璃卡片，关时是原来的实色卡片。 */
    public static android.graphics.drawable.Drawable cardBackground(Context ctx) {
        if (ReadTheme.GLASS) return glassCardBackground(ctx);
        return roundedStroke(ctx, ReadTheme.CARD, ReadTheme.BORDER, ReadTheme.RADIUS_CARD);
    }

    /** 输入框底：玻璃开时跟着变玻璃，关时是原来的实色。 */
    public static android.graphics.drawable.Drawable inputBackground(Context ctx) {
        if (ReadTheme.GLASS) return glassCardBackground(ctx);
        return roundedStroke(ctx, ReadTheme.INPUT_BG, ReadTheme.BORDER, ReadTheme.RADIUS_INPUT);
    }

    /** 主按钮：主色底 + 白字 + 20dp 胶囊圆角，高 48dp。
     *  玻璃开时改成玻璃钮：半透明白底 + 深字。实心主色太抢眼，
     *  在玻璃页里跟奶白卡片格格不入，按钮一多整个页面就花了。 */
    public static android.widget.Button primaryButton(Context ctx, String text) {
        android.widget.Button b = new android.widget.Button(ctx);
        b.setText(text);
        b.setTextSize(ReadTheme.SIZE_BUTTON);
        b.setAllCaps(false);
        b.setMinHeight(dp(ctx, 48));
        if (ReadTheme.GLASS) {
            b.setTextColor(ReadTheme.TEXT);
            b.setBackgroundDrawable(glassCardBackground(ctx));
        } else {
            b.setTextColor(ReadTheme.ACCENT_TEXT);
            b.setBackgroundDrawable(rounded(ctx, ReadTheme.ACCENT, ReadTheme.RADIUS_BUTTON));
        }
        return b;
    }

    /** 次按钮：白底 + 主色描边 + 主色字 + 20dp 胶囊圆角，高 48dp。 */
    public static android.widget.Button secondaryButton(Context ctx, String text) {
        android.widget.Button b = new android.widget.Button(ctx);
        b.setText(text);
        b.setTextSize(ReadTheme.SIZE_BUTTON);
        b.setTextColor(ReadTheme.ACCENT);
        b.setAllCaps(false);
        b.setMinHeight(dp(ctx, 48));
        b.setBackgroundDrawable(roundedStroke(ctx, ReadTheme.CARD, ReadTheme.ACCENT, ReadTheme.RADIUS_BUTTON));
        return b;
    }

    /** 文字按钮：无底 + 主色字（返回、取消这类）。 */
    public static android.widget.Button ghostButton(Context ctx, String text) {
        android.widget.Button b = new android.widget.Button(ctx);
        b.setText(text);
        b.setTextSize(ReadTheme.SIZE_BUTTON);
        b.setTextColor(ReadTheme.ACCENT);
        b.setAllCaps(false);
        b.setMinHeight(dp(ctx, 48));
        b.setBackgroundDrawable(rounded(ctx, 0x00000000, ReadTheme.RADIUS_BUTTON));
        return b;
    }

    /** 分组头：13sp 加粗暖灰小标题。 */
    public static android.widget.TextView sectionHeader(Context ctx, String text) {
        android.widget.TextView tv = new android.widget.TextView(ctx);
        tv.setText(text);
        tv.setTextSize(ReadTheme.SIZE_SECTION);
        tv.setTextColor(ReadTheme.TEXT_SUB);
        tv.getPaint().setFakeBoldText(true);
        return tv;
    }

    /** 空状态：居中大标题 + 灰字提示。调用方按数据有无切换它和列表的显隐。 */
    public static android.widget.LinearLayout emptyView(Context ctx, String title, String hint) {
        android.widget.LinearLayout v = new android.widget.LinearLayout(ctx);
        v.setOrientation(android.widget.LinearLayout.VERTICAL);
        v.setGravity(android.view.Gravity.CENTER);
        v.setPadding(dp(ctx, 24), dp(ctx, 48), dp(ctx, 24), dp(ctx, 48));
        android.widget.TextView t = new android.widget.TextView(ctx);
        t.setText(title);
        t.setTextSize(16);
        t.setTextColor(ReadTheme.TEXT);
        t.getPaint().setFakeBoldText(true);
        t.setGravity(android.view.Gravity.CENTER);
        v.addView(t);
        if (hint != null && hint.length() > 0) {
            android.widget.TextView h = new android.widget.TextView(ctx);
            h.setText(hint);
            h.setTextSize(ReadTheme.SIZE_SUB);
            h.setTextColor(ReadTheme.TEXT_SUB);
            h.setGravity(android.view.Gravity.CENTER);
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(ctx, 8), 0, 0);
            h.setLayoutParams(lp);
            v.addView(h);
        }
        return v;
    }

    /** 卡片列表：透明分割线 + 8dp 间距，行与行之间留出卡片缝。 */
    public static void styleCardList(android.widget.ListView listView, Context ctx) {
        listView.setDivider(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        listView.setDividerHeight(dp(ctx, 8));
        listView.setPadding(0, dp(ctx, 4), 0, dp(ctx, 8));
        listView.setClipToPadding(false);
    }

    /** 圆角对话框：系统 AlertDialog 默认是方角，弹出来后把窗口底换成白底 16dp 圆角。
     *  玻璃开时换成玻璃卡片（半透明 + 亮边 + 大圆角）。 */
    public static void roundDialogWindow(android.app.Dialog dialog, Context ctx) {
        try {
            if (dialog != null && dialog.getWindow() != null) {
                // 描边不能省：CARD（0xFF141416）和页面底 BG（0xFF080808）几乎
                // 一个色，没描边窗体边缘就融进背景里，整个弹窗“隐形”。
                dialog.getWindow().setBackgroundDrawable(
                        ReadTheme.GLASS ? glassCardBackground(ctx)
                                : roundedStroke(ctx, ReadTheme.CARD, ReadTheme.BORDER, 16));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 带圆角窗体的列表菜单（长按菜单用）：标题 + 选项，点选项回调。 */
    public static android.app.Dialog showItemDialog(android.app.Activity act, String title, String[] items,
            android.content.DialogInterface.OnClickListener listener) {
        // 标题和选项的字色必须自己定白字：系统 AlertDialog 的字色跟 App 主题走，
        // 浅色主题下是深字，配上深色窗体（CARD 近黑）就看不见了——这就是书架
        // 长按菜单“隐形”的原因：窗体在、字在，就是深字压深底，一个字都看不清。
        android.widget.TextView titleView = new android.widget.TextView(act);
        titleView.setText(title);
        titleView.setTextColor(ReadTheme.TEXT);
        titleView.setTextSize(18);
        int pad = dp(act, 16);
        titleView.setPadding(pad, pad, pad, pad);
        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<String>(act,
                android.R.layout.simple_list_item_1, items) {
            @Override
            public android.view.View getView(int position, android.view.View convertView,
                    android.view.ViewGroup parent) {
                android.view.View v = super.getView(position, convertView, parent);
                if (v instanceof android.widget.TextView) {
                    ((android.widget.TextView) v).setTextColor(ReadTheme.TEXT);
                }
                return v;
            }
        };
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(act)
                .setCustomTitle(titleView)
                .setAdapter(adapter, listener)
                .create();
        dlg.show();
        roundDialogWindow(dlg, act);
        return dlg;
    }
}
