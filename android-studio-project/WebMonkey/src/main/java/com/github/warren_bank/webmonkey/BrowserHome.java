package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Environment;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;

/**
 * browser-home-fix1: 浏览器主页（荷塘背景 + 毛玻璃质感卡片（半透明深绿+细描边））。
 * home-icons3-fix1: 图标行只留影视/阅读/设置，书签/历史移到下面浏览器组；诗句点刷新；
 * 统计卡播放历史/收藏书签/插件；底栏悬浮胶囊。
 * 背景内置荷塘图，Download/lz/bg.jpg 优先。
 */
public final class BrowserHome {

    public interface Callbacks {
        void onSpider();
        void onReading();
        void onBookmarks();
        void onHistory();
        void onSettings();
        void onSearch(String input);
        void onScan();
        void onPlayHistory();
        void onVpmPlugins(); // 影视插件 .vpm
        void onWebPlugins(); // 浏览器网页插件
        void onHome();
        void onTabs();
        void onMenu(View anchor);
        int bookmarkCount();
        int historyCount();
        int playHistoryCount();
        int vpmPluginCount();
        int webPluginCount();
        int tabCount();
    }

    // home-bg-poem-fix1: 诗词跟随背景意境，每组点按同组轮换；下标与 BG_NAMES 对齐
    private static final String[][][] POEM_GROUPS = {
        { // 荷塘
            {"接天莲叶无穷碧，映日荷花别样红。", "杨万里"},
            {"此花此叶常相映，翠减红衰愁杀人。", "李商隐"},
            {"荷叶罗裙一色裁，芙蓉向脸两边开。", "王昌龄"},
            {"小荷才露尖尖角，早有蜻蜓立上头。", "杨万里"},
            {"江南可采莲，莲叶何田田。", "汉乐府"},
            {"水面清圆，一一风荷举。", "周邦彦"},
        },
        { // 海景
            {"海上生明月，天涯共此时。", "张九龄"},
            {"春江潮水连海平，海上明月共潮生。", "张若虚"},
            {"长风破浪会有时，直挂云帆济沧海。", "李白"},
            {"日月之行，若出其中；星汉灿烂，若出其里。", "曹操"},
            {"海内存知己，天涯若比邻。", "王勃"},
            {"百川东到海，何时复西归。", "汉乐府"},
        },
        { // 雪景
            {"忽如一夜春风来，千树万树梨花开。", "岑参"},
            {"孤舟蓑笠翁，独钓寒江雪。", "柳宗元"},
            {"柴门闻犬吠，风雪夜归人。", "刘长卿"},
            {"欲将轻骑逐，大雪满弓刀。", "卢纶"},
            {"晚来天欲雪，能饮一杯无。", "白居易"},
            {"遥知不是雪，为有暗香来。", "王安石"},
        },
        { // 山林
            {"空山新雨后，天气晚来秋。", "王维"},
            {"明月松间照，清泉石上流。", "王维"},
            {"采菊东篱下，悠然见南山。", "陶渊明"},
            {"远上寒山石径斜，白云生处有人家。", "杜牧"},
            {"青山遮不住，毕竟东流去。", "辛弃疾"},
            {"会当凌绝顶，一览众山小。", "杜甫"},
        },
        { // 沙漠
            {"大漠孤烟直，长河落日圆。", "王维"},
            {"黄沙百战穿金甲，不破楼兰终不还。", "王昌龄"},
            {"羌笛何须怨杨柳，春风不度玉门关。", "王之涣"},
            {"劝君更尽一杯酒，西出阳关无故人。", "王维"},
            {"大漠风尘日色昏，红旗半卷出辕门。", "王昌龄"},
            {"瀚海阑干百丈冰，愁云惨淡万里凝。", "岑参"},
        },
    };
    // 自定义背景：通用意境
    private static final String[][] CUSTOM_POEMS = {
        {"山重水复疑无路，柳暗花明又一村。", "陆游"},
        {"落霞与孤鹜齐飞，秋水共长天一色。", "王勃"},
        {"明月几时有？把酒问青天。", "苏轼"},
        {"行到水穷处，坐看云起时。", "王维"},
        {"不畏浮云遮望眼，自缘身在最高层。", "王安石"},
        {"欲穷千里目，更上一层楼。", "王之涣"},
    };

    private final Activity act;
    private final Callbacks cb;
    private int poemIndex;
    private TextView poemText;
    private TextView poemAuthor;
    private TextView statPlay;
    private TextView statVpm;
    private TextView statBookmark;
    private TextView statHistory;
    private TextView statWebPlugin;
    private TextView tabCountView;
    // home-bg-swipe-fix1: 上下滑换背景
    private static final String[] BG_FILES = {"browser-home-lotus.jpg","browser-home-sea.jpg","browser-home-snow.jpg","browser-home-forest.jpg","browser-home-desert.jpg"};
    private static final String[] BG_NAMES = {"荷塘","海景","雪景","山林","沙漠"};
    // home-bg-sea-azure-fix1: 海景换蔚蓝大海，顶部浅蓝天空压暗 25%->30% 保白字可读
    private static final int[] BG_DIM = {0x26000000,0x4D000000,0x59000000,0x33000000,0x4D000000};
    private ImageView bgView;
    private View dimView;
    private LinearLayout dotsView;
    private TextView bgNameView;
    private int bgIndex;
    private boolean hasCustomBg;

    private BrowserHome(Activity act, Callbacks cb) {
        this.act = act;
        this.cb = cb;
    }

    private int dp(int v) {
        return (int) (v * act.getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable glass(int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x590B2E22);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(Math.max(1, dp(1) / 2), 0x66FFFFFF);
        return g;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(act);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.getPaint().setFakeBoldText(bold);
        t.setShadowLayer(dp(2), 0, dp(1), 0x99000000);
        return t;
    }

    private File customBgFile() {
        return new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "lz/bg.jpg");
    }
    private Bitmap loadBackground(int idx) {
        // 自定义 bg.jpg 优先，占第一张（荷塘位），上下滑仍可换内置图，滑回第一张是自定义图
        if (idx == 0) {
            try {
                File custom = customBgFile();
                if (custom.isFile()) {
                    Bitmap b = BitmapFactory.decodeFile(custom.getAbsolutePath());
                    if (b != null) { hasCustomBg = true; return b; }
                }
            } catch (Throwable ignored) {}
        }
        try {
            InputStream in = act.getAssets().open(BG_FILES[idx]);
            Bitmap b = BitmapFactory.decodeStream(in);
            in.close();
            return b;
        } catch (Throwable ignored) {
            return null;
        }
    }
    private String[][] currentPoems() {
        if (bgIndex == 0 && hasCustomBg) return CUSTOM_POEMS;
        return POEM_GROUPS[bgIndex];
    }
    private void showPoem() {
        if (poemText == null || poemAuthor == null) return;
        String[][] poems = currentPoems();
        if (poemIndex < 0 || poemIndex >= poems.length) poemIndex = 0;
        poemText.setText(poems[poemIndex][0]);
        poemAuthor.setText(poems[poemIndex][1]);
    }
    private void applyBackground() {
        Bitmap bmp = loadBackground(bgIndex);
        if (bmp != null) bgView.setImageBitmap(bmp);
        else bgView.setBackgroundColor(0xFF14382E);
        if (dimView != null) dimView.setBackgroundColor(BG_DIM[bgIndex]);
        if (bgNameView != null) bgNameView.setText(bgIndex == 0 && hasCustomBg ? "自定义" : BG_NAMES[bgIndex]);
        if (dotsView != null) {
            for (int i = 0; i < dotsView.getChildCount(); i++) {
                TextView d = (TextView) dotsView.getChildAt(i);
                d.setTextColor(i == bgIndex ? 0xFF7CF2C8 : 0x66FFFFFF);
                d.setTextSize(i == bgIndex ? 11 : 8);
            }
        }
        try { act.getSharedPreferences("browser_home", Context.MODE_PRIVATE).edit().putInt("bg_index", bgIndex).apply(); } catch (Throwable ignored) {}
        poemIndex = 0;
        showPoem();
        android.util.Log.i("BrowserHome", "home-bg-poem-fix1 bg=" + (bgIndex == 0 && hasCustomBg ? "自定义" : BG_NAMES[bgIndex]) + " poem=" + currentPoems()[0][0]);
    }
    private void switchBackground(int delta) {
        bgIndex = (bgIndex + delta + BG_FILES.length) % BG_FILES.length;
        applyBackground();
    }
    // 上下滑拦截：竖直滑动超过阈值才拦截，不影响点击和搜索框
    private class SwipeRoot extends FrameLayout {
        private float downY; private boolean tracking;
        SwipeRoot(Context c) { super(c); }
        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downY = e.getY(); tracking = true; }
            else if (e.getActionMasked() == MotionEvent.ACTION_MOVE && tracking) {
                if (Math.abs(e.getY() - downY) > dp(70)) return true;
            }
            return false;
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP && tracking) {
                float dy = e.getY() - downY;
                if (dy < -dp(50)) switchBackground(1);       // 上滑下一张
                else if (dy > dp(50)) switchBackground(-1);  // 下滑上一张
                tracking = false;
                return true;
            }
            return true;
        }
    }

    public static View build(Activity act, Callbacks cb, BrowserHome[] holder) {
        BrowserHome home = new BrowserHome(act, cb);
        if (holder != null && holder.length > 0) holder[0] = home;
        return home.buildView();
    }

    public void refresh() {
        try {
            if (statPlay != null) statPlay.setText("播放历史：" + cb.playHistoryCount() + "   ›");
            if (statVpm != null) statVpm.setText("影视插件：" + cb.vpmPluginCount() + "   ›");
            if (statBookmark != null) statBookmark.setText("收藏书签：" + cb.bookmarkCount() + "   ›");
            if (statHistory != null) statHistory.setText("浏览历史：" + cb.historyCount() + "   ›");
            if (statWebPlugin != null) statWebPlugin.setText("网页插件：" + cb.webPluginCount() + "   ›");
            if (tabCountView != null) tabCountView.setText(String.valueOf(cb.tabCount()));
        } catch (Throwable ignored) {}
    }

    private View buildView() {
        SwipeRoot root = new SwipeRoot(act);
        root.setTag("browser-home-fix1");
        try { bgIndex = act.getSharedPreferences("browser_home", Context.MODE_PRIVATE).getInt("bg_index", 0); } catch (Throwable ignored) {}
        if (bgIndex < 0 || bgIndex >= BG_FILES.length) bgIndex = 0;

        bgView = new ImageView(act);
        bgView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(bgView, new FrameLayout.LayoutParams(-1, -1));

        dimView = new View(act);
        root.addView(dimView, new FrameLayout.LayoutParams(-1, -1));

        // home-fit-fix1: 不滑动，一屏放完；顶部不留空格行
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(22), dp(66), dp(22), dp(96)); // home-down-fix1: 整体下移约两行
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        TextView brand = text("lzweb", 34, Color.WHITE, true);
        brand.setGravity(Gravity.CENTER);
        col.addView(brand);
        TextView sub = text("浏览 · 影视 · 阅读", 13, 0xE6FFFFFF, false);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(2), 0, dp(16));
        col.addView(sub);

        // 搜索框
        LinearLayout searchRow = new LinearLayout(act);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setBackground(glass(28));
        searchRow.setPadding(dp(18), dp(4), dp(10), dp(4));
        final EditText input = new EditText(act);
        input.setHint("搜索或输入网址");
        input.setHintTextColor(0xB3FFFFFF);
        input.setTextColor(Color.WHITE);
        input.setTextSize(16);
        input.setSingleLine(true);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                cb.onSearch(v.getText().toString());
                return true;
            }
        });
        searchRow.addView(input, new LinearLayout.LayoutParams(0, dp(48), 1f));
        TextView scan = text("⌗", 24, Color.WHITE, false);
        scan.setGravity(Gravity.CENTER);
        scan.setPadding(dp(10), dp(6), dp(10), dp(6));
        scan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onScan(); }
        });
        searchRow.addView(scan);
        col.addView(searchRow);

        // 图标行
        LinearLayout icons = new LinearLayout(act);
        icons.setOrientation(LinearLayout.HORIZONTAL);
        icons.setPadding(0, dp(16), 0, dp(12));
        // home-icons3-fix1: 书签/历史放下面浏览器组，图标行只留三个
        String[] labels = {"影视", "阅读", "设置"};
        String[] glyphs = {"▶", "▤", "⚙"};
        int[] colors = {0xFF2FBF9B, 0xFF4A90D9, 0xFFF2789F};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            LinearLayout cell = new LinearLayout(act);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView circle = text(glyphs[i], 22, Color.WHITE, true);
            circle.setGravity(Gravity.CENTER);
            GradientDrawable cd = new GradientDrawable();
            cd.setShape(GradientDrawable.OVAL);
            cd.setColor(colors[i]);
            circle.setBackground(cd);
            cell.addView(circle, new LinearLayout.LayoutParams(dp(54), dp(54)));
            TextView label = text(labels[i], 13, Color.WHITE, false);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, dp(6), 0, 0);
            cell.addView(label);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (idx == 0) cb.onSpider();
                    else if (idx == 1) cb.onReading();
                    else cb.onSettings();
                }
            });
            icons.addView(cell, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        col.addView(icons);

        // 诗句：只要文字不要方框（notop-home-fix2）
        LinearLayout poemCard = new LinearLayout(act);
        poemCard.setOrientation(LinearLayout.VERTICAL);
        poemCard.setPadding(dp(4), dp(10), dp(4), dp(6));
        poemText = text(POEM_GROUPS[bgIndex][0][0], 17, Color.WHITE, false);
        poemAuthor = text(POEM_GROUPS[bgIndex][0][1], 13, 0xCCFFFFFF, false);
        poemAuthor.setGravity(Gravity.RIGHT);
        poemAuthor.setPadding(0, dp(10), 0, 0);
        poemCard.addView(poemText);
        poemCard.addView(poemAuthor);
        poemCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                poemIndex = (poemIndex + 1) % currentPoems().length;
                showPoem();
            }
        });
        col.addView(poemCard);

        // 统计卡 + 小图
        LinearLayout statsRow = new LinearLayout(act);
        statsRow.setOrientation(LinearLayout.HORIZONTAL);
        statsRow.setPadding(0, dp(8), 0, 0);
        LinearLayout stats = new LinearLayout(act);
        stats.setOrientation(LinearLayout.VERTICAL);
        // 统计只要文字不要方框（notop-home-fix2）
        stats.setPadding(dp(4), dp(4), dp(4), dp(4));
        // home-group-fix1: 分组标明归属，影视组/浏览器组，文字-only 无方框
        stats.addView(groupTitle("影视"));
        statPlay = statLine("播放历史：0", new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onPlayHistory(); }
        });
        statVpm = statLine("影视插件：0", new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onVpmPlugins(); }
        });
        stats.addView(statPlay);
        stats.addView(statVpm);
        // home-icons3-fix1: 浏览器组三行：收藏书签/浏览历史/网页插件
        stats.addView(groupTitle("浏览器"));
        statBookmark = statLine("收藏书签：0", new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onBookmarks(); }
        });
        statHistory = statLine("浏览历史：0", new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onHistory(); }
        });
        statWebPlugin = statLine("网页插件：0", new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onWebPlugins(); }
        });
        stats.addView(statBookmark);
        stats.addView(statHistory);
        stats.addView(statWebPlugin);
        statsRow.addView(stats, new LinearLayout.LayoutParams(-1, -2));

        col.addView(statsRow);

        // 底栏悬浮胶囊
        LinearLayout dock = new LinearLayout(act);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setBackground(glass(32));
        dock.setPadding(dp(14), dp(8), dp(14), dp(8));
        dock.setElevation(dp(6));
        TextView homeBtn = dockText("⌂", 22, 0xFF7CF2C8);
        homeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onHome(); }
        });
        dock.addView(homeBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView windowsBtn = dockText("▦", 20, Color.WHITE);
        windowsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onTabs(); }
        });
        dock.addView(windowsBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView pill = text("主页", 15, 0xFF0B2E22, true);
        pill.setGravity(Gravity.CENTER);
        GradientDrawable pillBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF9FF5D2, 0xFF5ED6A5});
        pillBg.setCornerRadius(dp(22));
        pill.setBackground(pillBg);
        pill.setPadding(dp(22), dp(9), dp(22), dp(9));
        dock.addView(pill);
        tabCountView = dockText("1", 15, Color.WHITE);
        GradientDrawable countBg = new GradientDrawable();
        countBg.setCornerRadius(dp(7));
        countBg.setStroke(Math.max(1, dp(1)), Color.WHITE);
        tabCountView.setBackground(countBg);
        tabCountView.setPadding(dp(7), dp(2), dp(7), dp(2));
        tabCountView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onTabs(); }
        });
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(-2, -2);
        countLp.leftMargin = dp(14);
        countLp.rightMargin = dp(6);
        dock.addView(tabCountView, countLp);
        final TextView menuBtn = dockText("⠿", 22, Color.WHITE);
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cb.onMenu(v); }
        });
        dock.addView(menuBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(-1, -2);
        dockLp.gravity = Gravity.BOTTOM;
        dockLp.leftMargin = dp(18);
        dockLp.rightMargin = dp(18);
        dockLp.bottomMargin = dp(18);
        root.addView(dock, dockLp);

        // 背景指示点（右侧竖排）+ 背景名，上下滑切换
        dotsView = new LinearLayout(act);
        dotsView.setOrientation(LinearLayout.VERTICAL);
        dotsView.setGravity(Gravity.CENTER_HORIZONTAL);
        for (int i = 0; i < BG_FILES.length; i++) {
            TextView d = text("●", 8, 0x66FFFFFF, false);
            d.setGravity(Gravity.CENTER);
            d.setPadding(dp(4), dp(3), dp(4), dp(3));
            final int idx = i;
            d.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { bgIndex = idx; applyBackground(); }
            });
            dotsView.addView(d);
        }
        FrameLayout.LayoutParams dotsLp = new FrameLayout.LayoutParams(-2, -2);
        dotsLp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        dotsLp.rightMargin = dp(6);
        root.addView(dotsView, dotsLp);
        bgNameView = text("", 12, 0xCCFFFFFF, false);
        FrameLayout.LayoutParams nameLp = new FrameLayout.LayoutParams(-2, -2);
        nameLp.gravity = Gravity.RIGHT | Gravity.BOTTOM;
        nameLp.rightMargin = dp(24);
        nameLp.bottomMargin = dp(92);
        root.addView(bgNameView, nameLp);
        applyBackground();

        refresh();
        return root;
    }

    private TextView groupTitle(String s) {
        TextView t = text(s, 13, 0xFF9FF5D2, true);
        t.setPadding(0, dp(10), 0, dp(2));
        return t;
    }

    private TextView statLine(String s, View.OnClickListener click) {
        // 缩进一层，和组标题分开
        TextView t = text(s + "   ›", 15, Color.WHITE, false);
        t.setPadding(dp(14), dp(6), 0, dp(6));
        t.setOnClickListener(click);
        return t;
    }

    private TextView dockText(String s, int sp, int color) {
        TextView t = text(s, sp, color, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(6), dp(6), dp(6));
        return t;
    }

}
