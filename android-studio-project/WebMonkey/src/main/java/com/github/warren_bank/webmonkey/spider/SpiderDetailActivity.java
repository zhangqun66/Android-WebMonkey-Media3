package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * SpiderDetailActivity：影视详情页（2026-12-08 B2 版式定稿）。
 *
 * 海报模糊全背景顶部约 55% + 渐变遮罩溶入下半页（下半页背景是海报主色调
 * 算出的渐变，AmbientColor；浅色主题不整页染色、保持主题底），左下清晰
 * 小海报卡 + 标题 + meta chip（备注/年份/地区）+ 导演/演员，整宽「播放」
 * 按钮播当前线路第一集，顺序信息 → 线路 → 选集 → 简介。选集单行横滑
 * 等宽格 + 右侧固定虚线「更多」开全集抽屉；音乐模式歌名长，选集保留
 * 整行列表。数据解析、预取、openPlayer 参数和之前一样，只换版式与背景，
 * openPlayer 另带主色四色给播放页延续氛围。
 */
public class SpiderDetailActivity extends Activity {

    private String siteKey;
    private String vodId;
    private String vodName;
    private String vodPic;

    private SpiderHelper.Vod vod;
    private List<SpiderHelper.Source> sources = new ArrayList<SpiderHelper.Source>();
    private int srcIdx = 0;
    private boolean descExpanded = false;
    /** 音乐模式：进详情的视频带 vod_music="1" 时为真，分集用整份搜索列表
     *（musicList），不调 detailContent；播到哪集播放页再按 vod_id 解析。 */
    private boolean isMusicMode = false;
    private ArrayList<SpiderHelper.Vod> musicList;
    private SpiderTheme theme;
    private boolean destroyed = false;

    // 主色氛围：ambientColors 算出后存着（传播放页用）；ambientOn 只在
    // 深色主题为真（浅色主题不整页染色）。
    private int[] ambientColors;
    private boolean ambientOn = false;
    private String posterUrlShown = "";

    private View rootLayout;
    private GlowBackgroundView glowBg;
    private View ambientBg;
    private ImageView ivBgPoster;
    private View bgScrim;
    private ImageButton btnBack;
    private View posterCard;
    private ImageView ivPoster;
    private TextView tvInitial;
    private TextView tvTitle;
    private LinearLayout metaRow;
    private TextView tvDirector;
    private TextView tvActor;
    private Button btnPlay;
    private LinearLayout srcSection;
    private View barSrc;
    private TextView tvSrcTitle;
    private TextView tvSrcCount;
    private LinearLayout srcRow;
    private LinearLayout epsSection;
    private View barEps;
    private TextView tvEpsTitle;
    private TextView tvEpsCount;
    private LinearLayout epsBar;
    private LinearLayout epsRow;
    private TextView btnEpsMore;
    private LinearLayout epsList;
    private LinearLayout descSection;
    private View barDesc;
    private TextView tvDescTitle;
    private TextView tvDesc;
    private Button btnDescToggle;
    private ProgressBar progress;
    private LinearLayout errorBox;
    private TextView tvError;
    private Button btnRetry;

    // 主色晚到时只重刷背景，不重建控件：记下 chip/格子引用。
    private final List<TextView> srcChips = new ArrayList<TextView>();
    private final List<View> epCells = new ArrayList<View>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        SpiderLog.init(this);

        theme = SpiderTheme.load(this);

        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(theme.topBg);
            getWindow().setNavigationBarColor(theme.bg);
        }

        Intent in = getIntent();
        siteKey = in.getStringExtra("siteKey");
        vodId = in.getStringExtra("vodId");
        vodName = in.getStringExtra("vodName");
        vodPic = in.getStringExtra("vodPic");
        if (siteKey == null) siteKey = "";
        if (vodId == null) vodId = "";
        if (vodName == null) vodName = "";
        // 音乐模式：Intent 带 vodMusic="1" + 整份搜索列表；列表没拿到就回退普通详情。
        isMusicMode = "1".equals(in.getStringExtra("vodMusic"));
        if (isMusicMode) {
            try {
                musicList = (ArrayList<SpiderHelper.Vod>) in.getSerializableExtra("musicList");
            } catch (Throwable ignored) {
                musicList = null;
            }
            if (musicList == null || musicList.isEmpty()) isMusicMode = false;
        }
        SpiderLog.log("native detail onCreate id=" + vodId + " music=" + isMusicMode);

        setContentView(R.layout.activity_spider_detail);

        rootLayout = findViewById(R.id.root_layout);
        glowBg = (GlowBackgroundView) findViewById(R.id.glow_bg);
        ambientBg = findViewById(R.id.ambient_bg);
        ivBgPoster = (ImageView) findViewById(R.id.iv_bg_poster);
        bgScrim = findViewById(R.id.bg_scrim);
        btnBack = (ImageButton) findViewById(R.id.btn_back);
        posterCard = findViewById(R.id.poster_card);
        ivPoster = (ImageView) findViewById(R.id.iv_poster);
        tvInitial = (TextView) findViewById(R.id.tv_initial);
        tvTitle = (TextView) findViewById(R.id.tv_title);
        metaRow = (LinearLayout) findViewById(R.id.meta_row);
        tvDirector = (TextView) findViewById(R.id.tv_director);
        tvActor = (TextView) findViewById(R.id.tv_actor);
        btnPlay = (Button) findViewById(R.id.btn_play);
        srcSection = (LinearLayout) findViewById(R.id.src_section);
        barSrc = findViewById(R.id.bar_src);
        tvSrcTitle = (TextView) findViewById(R.id.tv_src_title);
        tvSrcCount = (TextView) findViewById(R.id.tv_src_count);
        srcRow = (LinearLayout) findViewById(R.id.src_row);
        epsSection = (LinearLayout) findViewById(R.id.eps_section);
        barEps = findViewById(R.id.bar_eps);
        tvEpsTitle = (TextView) findViewById(R.id.tv_eps_title);
        tvEpsCount = (TextView) findViewById(R.id.tv_eps_count);
        epsBar = (LinearLayout) findViewById(R.id.eps_bar);
        epsRow = (LinearLayout) findViewById(R.id.eps_row);
        btnEpsMore = (TextView) findViewById(R.id.btn_eps_more);
        epsList = (LinearLayout) findViewById(R.id.eps_list);
        descSection = (LinearLayout) findViewById(R.id.desc_section);
        barDesc = findViewById(R.id.bar_desc);
        tvDescTitle = (TextView) findViewById(R.id.tv_desc_title);
        tvDesc = (TextView) findViewById(R.id.tv_desc);
        btnDescToggle = (Button) findViewById(R.id.btn_desc_toggle);
        progress = (ProgressBar) findViewById(R.id.progress);
        errorBox = (LinearLayout) findViewById(R.id.error_box);
        tvError = (TextView) findViewById(R.id.tv_error);
        btnRetry = (Button) findViewById(R.id.btn_retry);

        applyTheme();

        // 先把列表页带来的名字和海报画出来，详情到了再补全
        tvTitle.setText(vodName);
        tvInitial.setText(vodName.length() > 0 ? String.valueOf(vodName.charAt(0)) : "?");
        loadPoster(vodPic);

        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sources.isEmpty() || srcIdx >= sources.size()) return;
                SpiderHelper.Source src = sources.get(srcIdx);
                if (src.eps == null || src.eps.isEmpty()) return;
                openPlayer(src, src.eps.get(0), 0);
            }
        });
        btnDescToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                descExpanded = !descExpanded;
                tvDesc.setMaxLines(descExpanded ? Integer.MAX_VALUE : 3);
                btnDescToggle.setText(descExpanded ? "收起简介" : "展开简介");
            }
        });
        btnEpsMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sources.isEmpty() || srcIdx >= sources.size()) return;
                final SpiderHelper.Source src = sources.get(srcIdx);
                SpiderSheet.showEpisodesSheet(SpiderDetailActivity.this, theme, src.eps, -1,
                        new SpiderSheet.EpisodeListener() {
                    @Override
                    public void onEpisodeSelected(int index) {
                        if (index >= 0 && index < src.eps.size()) {
                            openPlayer(src, src.eps.get(index), index);
                        }
                    }
                });
            }
        });
        btnRetry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isMusicMode) renderMusic(); else loadDetail();
            }
        });

        if (isMusicMode) renderMusic(); else loadDetail();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }

    private void applyTheme() {
        rootLayout.setBackgroundColor(theme.bg);
        glowBg.setTheme(theme);
        updateScrim();
        // 返回键：半透明圆形底 + 线性图标，压图可读
        GradientDrawable backBg = new GradientDrawable();
        backBg.setShape(GradientDrawable.OVAL);
        backBg.setColor(theme.isDark() ? 0x66000000 : 0x66FFFFFF);
        btnBack.setBackground(backBg);
        btnBack.setColorFilter(theme.isDark() ? 0xFFFFFFFF : theme.text);
        btnBack.setForeground(SpiderTheme.ripple(this, true));
        // 小海报卡：圆角描边，图片按背景轮廓裁圆角
        posterCard.setBackground(SpiderTheme.roundedStroke(this, theme.card,
                theme.isDark() ? 0x66FFFFFF : theme.border, 12));
        posterCard.setClipToOutline(true);
        ivPoster.setClipToOutline(true);
        tvTitle.setTextColor(theme.isDark() ? 0xFFFFFFFF : theme.text);
        // 主播放按钮：整宽 accent 胶囊 + 播放图标，文案就「播放」
        btnPlay.setBackground(SpiderTheme.rounded(this, theme.accent, 26));
        btnPlay.setTextColor(theme.accentText);
        btnPlay.setForeground(SpiderTheme.ripple(this, false));
        try {
            Drawable play = getDrawable(R.drawable.ic_detail_play);
            if (play != null) {
                play = play.mutate();
                play.setTint(theme.accentText);
                btnPlay.setCompoundDrawablesWithIntrinsicBounds(play, null, null, null);
                btnPlay.setCompoundDrawablePadding(dp(6));
            }
        } catch (Throwable ignored) {
        }
        barSrc.setBackgroundColor(theme.accent);
        barEps.setBackgroundColor(theme.accent);
        barDesc.setBackgroundColor(theme.accent);
        tvSrcTitle.setTextColor(theme.text);
        tvEpsTitle.setTextColor(theme.text);
        tvDescTitle.setTextColor(theme.text);
        tvSrcCount.setTextColor(theme.textSub);
        tvEpsCount.setTextColor(theme.textSub);
        tvDesc.setTextColor(theme.textSub);
        btnDescToggle.setTextColor(theme.accent);
        btnEpsMore.setTextColor(theme.accent);
        btnEpsMore.setBackground(moreCellBg());
        btnEpsMore.setForeground(SpiderTheme.ripple(this, false));
        btnRetry.setBackground(SpiderTheme.btnNormal(this, theme));
        btnRetry.setTextColor(theme.text);
        updatePlayEnabled();
    }

    /** 头部遮罩：顶部轻压保返回键可读，中部放开露图，下部溶入下半页背景色。 */
    private void updateScrim() {
        int end;
        if (ambientOn && ambientColors != null) {
            // 溶入点约在屏高 55% 处，取渐变在该高度的色值，无接缝
            end = AmbientColor.blend(ambientColors[AmbientColor.TOP],
                    ambientColors[AmbientColor.BOTTOM], 0.55f);
        } else {
            end = theme.bg;
        }
        GradientDrawable scrim = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { theme.isDark() ? 0x59000000 : 0x00000000,
                        0x00000000, AmbientColor.withAlpha(end, 0xCC), end });
        scrim.setGradientCenter(0.5f, 0.5f);
        bgScrim.setBackground(scrim);
    }

    /** 「更多」格：虚线描边，底色跟氛围/主题走。 */
    private GradientDrawable moreCellBg() {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(ambientOn && ambientColors != null
                ? ambientColors[AmbientColor.CHIP_BG] : theme.pillBg);
        d.setCornerRadius(dp(12));
        d.setStroke(Math.max(1, dp(1)), theme.accent, dp(4), dp(3));
        return d;
    }

    /** 未选 chip/格子底：氛围开时用主色派生色，否则主题 pillBg+border。 */
    private GradientDrawable chipOffBg(int radiusDp) {
        if (ambientOn && ambientColors != null) {
            return SpiderTheme.roundedStroke(this, ambientColors[AmbientColor.CHIP_BG],
                    ambientColors[AmbientColor.CHIP_STROKE], radiusDp);
        }
        return SpiderTheme.roundedStroke(this, theme.pillBg, theme.border, radiusDp);
    }

    /**
     * 海报加载：小卡清晰图 + 头部模糊背景 + 主色计算一次到位。
     * 模糊不用库：缩到 28px 宽再放大，像素块糊成色块过渡，低清图反而看不出来。
     */
    private void loadPoster(final String url) {
        if (url == null || url.length() == 0) return;
        if (url.equals(posterUrlShown)) return;
        posterUrlShown = url;
        int[] cached = AmbientColor.getCached(url);
        if (cached != null) applyAmbient(cached, false);
        PosterLoader.loadBitmap(url, new PosterLoader.BitmapCallback() {
            @Override
            public void onBitmap(final Bitmap bmp) {
                if (bmp == null) return;
                // 主色在回调线程（下载线程池/调用线程）算，不堵主线程
                final int[] colors = AmbientColor.getCached(url) != null
                        ? null : AmbientColor.compute(bmp);
                if (colors != null) AmbientColor.putCached(url, colors);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing()) return;
                        if (!url.equals(posterUrlShown)) return;
                        try {
                            ivPoster.setImageBitmap(bmp);
                            ivPoster.setVisibility(View.VISIBLE);
                            int bw = 28;
                            int bh = Math.max(1, Math.round(28f * bmp.getHeight()
                                    / Math.max(1, bmp.getWidth())));
                            Bitmap blur = Bitmap.createScaledBitmap(bmp, bw, bh, true);
                            ivBgPoster.setImageBitmap(blur);
                            ivBgPoster.setVisibility(View.VISIBLE);
                        } catch (Throwable ignored) {
                        }
                        if (colors != null) applyAmbient(colors, true);
                    }
                });
            }
        });
    }

    /** 主色到了：深色主题整页渐变淡入 + 重刷 chip/格子底；浅色只存着传播放页。 */
    private void applyAmbient(int[] colors, boolean animate) {
        ambientColors = colors;
        if (!theme.isDark()) return;
        ambientOn = true;
        ambientBg.setBackground(AmbientColor.gradient(
                colors[AmbientColor.TOP], colors[AmbientColor.BOTTOM]));
        if (animate) {
            ambientBg.setAlpha(0f);
            ambientBg.animate().alpha(1f).setDuration(250).start();
        } else {
            ambientBg.setAlpha(1f);
        }
        updateScrim();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(colors[AmbientColor.BOTTOM]);
            getWindow().setNavigationBarColor(colors[AmbientColor.BOTTOM]);
        }
        btnEpsMore.setBackground(moreCellBg());
        repaintChipsAndCells();
        if (vod != null) renderMeta(vod);
    }

    /** 只换背景色，不重建控件（不触发预取、不丢滚动位置）。 */
    private void repaintChipsAndCells() {
        for (int i = 0; i < srcChips.size(); i++) {
            setChipOn(srcChips.get(i), i == srcIdx);
        }
        for (int i = 0; i < epCells.size(); i++) {
            epCells.get(i).setBackground(epCellBg(i == 0));
        }
    }

    private GradientDrawable epCellBg(boolean first) {
        if (first) {
            int fill = ambientOn && ambientColors != null
                    ? ambientColors[AmbientColor.CHIP_BG] : theme.pillBg;
            return SpiderTheme.roundedStroke(this, fill, theme.accent, 12);
        }
        return chipOffBg(12);
    }

    private void updatePlayEnabled() {
        boolean has = !sources.isEmpty() && srcIdx < sources.size()
                && sources.get(srcIdx).eps != null && !sources.get(srcIdx).eps.isEmpty();
        btnPlay.setEnabled(has);
        btnPlay.setAlpha(has ? 1f : 0.5f);
    }

    /** 音乐模式：不调 detailContent，分集直接用搜索整份列表（每首歌一集，
     * url=vod_id）。播到哪集时播放页再按 vod_id 调 playerContent 解析，
     * 和平常音乐播放一样懒解析，不提前全解析。 */
    private void renderMusic() {
        progress.setVisibility(View.GONE);
        errorBox.setVisibility(View.GONE);
        descSection.setVisibility(View.GONE);
        metaRow.removeAllViews();
        tvDirector.setVisibility(View.GONE);
        tvActor.setVisibility(View.GONE);
        // 详情页/播放页要用的 vod：只填 Intent 带来的 id/名/图即可
        vod = new SpiderHelper.Vod();
        vod.vod_id = vodId;
        vod.vod_name = vodName;
        vod.vod_pic = vodPic;
        vod.vod_music = "1";
        SpiderHelper.Source src = new SpiderHelper.Source();
        src.from = "音乐";
        for (SpiderHelper.Vod mv : musicList) {
            if (mv == null) continue;
            SpiderHelper.Episode ep = new SpiderHelper.Episode();
            ep.name = mv.vod_name == null ? "" : mv.vod_name;
            ep.url = mv.vod_id == null ? "" : mv.vod_id;
            if (ep.url.length() == 0) continue;
            src.eps.add(ep);
        }
        sources.clear();
        sources.add(src);
        srcIdx = 0;
        renderSrcTabs();
        renderEps(0);
        SpiderLog.log("native detail music mode eps=" + src.eps.size());
    }

    private void loadDetail() {
        progress.setVisibility(View.VISIBLE);
        errorBox.setVisibility(View.GONE);
        SpiderLog.log("native detail loadDetail start id=" + vodId);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SiteApi api = SpiderHelper.getApi(SpiderDetailActivity.this);
                    if (api == null) {
                        postError("SiteApi 拿不到");
                        return;
                    }
                    String json = api.detailContent(siteKey, vodId);
                    String err = api.getLastError();
                    // 冷启动恢复的详情页可能先拿到 verify 建的内置 3 站 SiteApi
                    //（线路还没应用），这时 detailContent 报 "site not found"。
                    // 强制重拉一次当前线路（重建共用 SiteApi）再重试一次；
                    // 重试还失败就按原样报错，不循环。
                    if ((json == null || "{}".equals(json.trim()))
                            && err != null && err.contains("site not found")) {
                        SpiderLog.log("native detail site not found, forcing line re-apply and retry site=" + siteKey);
                        SpiderLine.applyLineForced(SpiderDetailActivity.this);
                        api = SpiderHelper.getApi(SpiderDetailActivity.this);
                        if (api != null) {
                            json = api.detailContent(siteKey, vodId);
                            err = api.getLastError();
                        }
                    }
                    final String errFinal = err;
                    final SpiderHelper.Vod v = SpiderHelper.parseDetail(json);
                    SpiderLog.log("native detail detailContent done hasVod=" + (v != null) + " err=" + errFinal);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            progress.setVisibility(View.GONE);
                            if (v == null) {
                                postError("详情为空" + (errFinal.length() > 0 ? "\n" + errFinal : ""));
                                return;
                            }
                            render(v);
                        }
                    });
                } catch (final Throwable e) {
                    SpiderLog.log("native detail loadDetail fail: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            progress.setVisibility(View.GONE);
                            postError("加载失败：" + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private void postError(String msg) {
        tvError.setText(msg);
        errorBox.setVisibility(View.VISIBLE);
    }

    private void render(SpiderHelper.Vod v) {
        vod = v;
        tvTitle.setText(v.vod_name);
        tvInitial.setText(v.vod_name != null && v.vod_name.length() > 0
                ? String.valueOf(v.vod_name.charAt(0)) : "?");
        // 有些源的 detailContent 取图取空了（4KVM 播放页海报是懒加载，
        // 源读 src 先拿到 data: 占位，vod_pic 就是空的），这时别拿空去盖掉
        // 列表带来的海报，留着列表那张；播放页的封面也跟着用这张。
        if ((v.vod_pic == null || v.vod_pic.length() == 0)
                && vodPic != null && vodPic.length() > 0) {
            v.vod_pic = vodPic;
        }
        loadPoster(v.vod_pic);
        renderMeta(v);

        if (v.vod_content != null && v.vod_content.length() > 0) {
            descSection.setVisibility(View.VISIBLE);
            // 第 11 期 fix11：简介先去 HTML 标签再显示（有些站给的是
            // "<p>&nbsp;一个虔诚的…</p>"，直接显示会把标签原样露出来）。
            tvDesc.setText(SpiderHelper.stripHtml(v.vod_content));
            tvDesc.setMaxLines(3);
            descExpanded = false;
            btnDescToggle.setText("展开简介");
        } else {
            descSection.setVisibility(View.GONE);
        }

        sources = SpiderHelper.splitSources(v.vod_play_from, v.vod_play_url);
        srcIdx = 0;
        renderSrcTabs();
        renderEps(0);
    }

    /** meta chip 化：备注 accent 高亮（更到哪了最该醒目），年份/地区普通 chip；
     * 导演/演员两行降噪（标签弱、人名亮）。 */
    private void renderMeta(SpiderHelper.Vod v) {
        metaRow.removeAllViews();
        addMetaChip(v.vod_remarks, true);
        addMetaChip(v.vod_year, false);
        addMetaChip(v.vod_area, false);
        metaRow.setVisibility(metaRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        setPeopleLine(tvDirector, "导演", v.vod_director);
        setPeopleLine(tvActor, "演员", v.vod_actor);
    }

    private void addMetaChip(String text, boolean highlight) {
        if (text == null || text.trim().length() == 0) return;
        TextView chip = new TextView(this);
        chip.setText(text.trim());
        chip.setTextSize(12);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setMaxWidth(dp(150));
        chip.setPadding(dp(10), dp(4), dp(10), dp(4));
        if (highlight) {
            chip.setBackground(SpiderTheme.roundedStroke(this,
                    AmbientColor.withAlpha(theme.accent, 0x2E), theme.accent, 12));
            chip.setTextColor(theme.accent);
        } else if (theme.isDark()) {
            chip.setBackground(SpiderTheme.roundedStroke(this, 0x40000000, 0x40FFFFFF, 12));
            chip.setTextColor(0xE6FFFFFF);
        } else {
            chip.setBackground(SpiderTheme.roundedStroke(this, theme.pillBg, theme.border, 12));
            chip.setTextColor(theme.textSub);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (metaRow.getChildCount() > 0) lp.leftMargin = dp(6);
        chip.setLayoutParams(lp);
        metaRow.addView(chip);
    }

    private void setPeopleLine(TextView tv, String label, String val) {
        if (val == null || val.trim().length() == 0) {
            tv.setVisibility(View.GONE);
            return;
        }
        String text = label + "  " + val.trim();
        SpannableString ss = new SpannableString(text);
        int labelColor = theme.isDark() ? 0x99FFFFFF : theme.textSub;
        int valueColor = theme.isDark() ? 0xE6FFFFFF : theme.text;
        ss.setSpan(new ForegroundColorSpan(labelColor), 0, label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new ForegroundColorSpan(valueColor), label.length(), text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tv.setText(ss);
        tv.setVisibility(View.VISIBLE);
    }

    /**
     * 线路区：分区头 + chips 横滑，选中 accent 底 + ✓；单源也显示一个选中
     * chip（不再有重复的当前线路 tag 和 ⚡）。没有线路整区隐藏。
     */
    private void renderSrcTabs() {
        srcRow.removeAllViews();
        srcChips.clear();
        if (sources.isEmpty()) {
            srcSection.setVisibility(View.GONE);
            updatePlayEnabled();
            return;
        }
        srcSection.setVisibility(View.VISIBLE);
        tvSrcCount.setText(sources.size() > 1
                ? sources.size() + " 条 · 点选切换" : "1 条");
        for (int i = 0; i < sources.size(); i++) {
            final int idx = i;
            final TextView chip = new TextView(this);
            chip.setText((idx == srcIdx ? "✓ " : "") + sources.get(i).from);
            chip.setTextSize(13);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(dp(37));
            chip.setPadding(dp(14), dp(6), dp(14), dp(6));
            chip.setSingleLine(true);
            chip.setForeground(SpiderTheme.ripple(this, false));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            setChipOn(chip, idx == srcIdx);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (idx == srcIdx) return;
                    srcIdx = idx;
                    renderSrcTabs();
                    renderEps(idx);
                }
            });
            srcRow.addView(chip);
            srcChips.add(chip);
        }
        updatePlayEnabled();
    }

    private void setChipOn(TextView chip, boolean on) {
        chip.setBackground(on ? SpiderTheme.rounded(this, theme.accent, 19) : chipOffBg(19));
        chip.setTextColor(on ? theme.accentText : theme.text);
    }

    /**
     * 选集：单行横滑等宽格 62x48（大集号 + 小集名），第 1 格 accent 描边
     * 呼应主播放按钮；右侧固定虚线「更多」开全集抽屉。音乐模式歌名长，
     * 保留整行列表。没有剧集整区隐藏。
     */
    private void renderEps(final int idx) {
        epsRow.removeAllViews();
        epsList.removeAllViews();
        epCells.clear();
        if (sources.isEmpty() || idx >= sources.size()
                || sources.get(idx).eps == null || sources.get(idx).eps.isEmpty()) {
            epsSection.setVisibility(View.GONE);
            updatePlayEnabled();
            return;
        }
        final SpiderHelper.Source src = sources.get(idx);
        epsSection.setVisibility(View.VISIBLE);
        tvEpsCount.setText("共 " + src.eps.size() + " 集");
        if (isMusicMode) {
            epsBar.setVisibility(View.GONE);
            epsList.setVisibility(View.VISIBLE);
            for (int i = 0; i < src.eps.size(); i++) {
                final SpiderHelper.Episode ep = src.eps.get(i);
                final int epIndex = i;
                TextView row = new TextView(this);
                row.setText(ep.name);
                row.setTextSize(14);
                row.setTextColor(theme.text);
                row.setSingleLine(true);
                row.setEllipsize(TextUtils.TruncateAt.END);
                row.setPadding(dp(14), dp(12), dp(14), dp(12));
                row.setBackground(epCellBg(i == 0));
                row.setForeground(SpiderTheme.ripple(this, false));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(8);
                row.setLayoutParams(lp);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openPlayer(src, ep, epIndex);
                    }
                });
                epsList.addView(row);
                epCells.add(row);
            }
        } else {
            epsBar.setVisibility(View.VISIBLE);
            epsList.setVisibility(View.GONE);
            for (int i = 0; i < src.eps.size(); i++) {
                final SpiderHelper.Episode ep = src.eps.get(i);
                final int epIndex = i;
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                cell.setBackground(epCellBg(i == 0));
                cell.setForeground(SpiderTheme.ripple(this, false));
                TextView tvNum = new TextView(this);
                tvNum.setText(episodeNumber(ep.name, i));
                tvNum.setTextSize(15);
                tvNum.setTextColor(theme.text);
                tvNum.setGravity(Gravity.CENTER);
                tvNum.setSingleLine(true);
                cell.addView(tvNum, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                String sub = episodeSubName(ep.name, i);
                if (sub.length() > 0) {
                    TextView tvSub = new TextView(this);
                    tvSub.setText(sub);
                    tvSub.setTextSize(10);
                    tvSub.setTextColor(theme.textSub);
                    tvSub.setGravity(Gravity.CENTER);
                    tvSub.setSingleLine(true);
                    tvSub.setEllipsize(TextUtils.TruncateAt.END);
                    tvSub.setPadding(dp(4), 0, dp(4), 0);
                    cell.addView(tvSub, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(62), dp(48));
                if (i > 0) lp.leftMargin = dp(8);
                cell.setLayoutParams(lp);
                cell.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openPlayer(src, ep, epIndex);
                    }
                });
                epsRow.addView(cell);
                epCells.add(cell);
            }
        }
        updatePlayEnabled();
        // fix58：详情页刚打开还没播，只预取第 1 集和第 2 集的头部（下标 0、1），
        // 点开就立刻起播；再往后的集等进了播放页、窗口滑过去再说。
        // 换线路切到别的源时也一样（只预取这个源的前两集）。
        // 音乐模式不预取：分集按 vod_id 懒解析，播到哪集解析哪集。
        if (!isMusicMode) {
            try {
                SpiderEpisodePrefetch.prefetchDetailHeads(this, siteKey, src.from, src.eps);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 格子大字：集名里能抽出数字就用数字（“第12集”→12），抽不出用序号。 */
    private String episodeNumber(String name, int index) {
        String digits = extractDigits(name);
        return digits.length() > 0 ? digits : String.valueOf(index + 1);
    }

    /** 格子小字：集名本身就是“第X集/纯数字”时不重复显示，其余（综艺日期等）显示集名。 */
    private String episodeSubName(String name, int index) {
        if (name == null) return "";
        String n = name.trim();
        if (n.length() == 0) return "";
        String digits = extractDigits(n);
        if (digits.length() > 0 && n.replace(digits, "").replace("第", "")
                .replace("集", "").replace("话", "").replace("期", "").trim().length() == 0) {
            return "";
        }
        return n;
    }

    private String extractDigits(String name) {
        if (name == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            } else if (sb.length() > 0) {
                break;
            }
        }
        return sb.toString();
    }

    /** 进播放页：默认用 Media3 播（SpiderMpvPlayerActivity 解析完直链就交给
     * Media3PlayerActivity，parse==1 要嗅探的才留给 mpv；播放页顶部条可以切
     * 换引擎）。整条源的剧集列表 + 当前集下标一起传过去（下一集功能需要）。
     * 主色四色一起传，播放页下方背景延续同一氛围（没算出来就不传，播放页
     * 自己按海报算或回落主题）。 */
    private void openPlayer(SpiderHelper.Source src, SpiderHelper.Episode ep, int epIndex) {
        SpiderLog.log("native detail openPlayer flag=" + src.from + " ep=" + ep.name + " idx=" + epIndex);
        Intent in = new Intent(this, SpiderMpvPlayerActivity.class);
        in.putExtra("siteKey", siteKey);
        in.putExtra("flag", src.from);
        in.putExtra("epUrl", ep.url);
        in.putExtra("title", vod == null ? vodName : vod.vod_name);
        in.putExtra("epName", ep.name);
        in.putExtra("eps", new ArrayList<SpiderHelper.Episode>(src.eps));
        in.putExtra("epIndex", epIndex);
        // 第 9 期：下面详情区要用的数据（线路列表、简介、地区、演员、年份、导演）。
        in.putExtra("sources", new ArrayList<SpiderHelper.Source>(sources));
        in.putExtra("srcIdx", srcIdx);
        in.putExtra("vodContent", vod == null || vod.vod_content == null ? "" : vod.vod_content);
        in.putExtra("vodArea", vod == null || vod.vod_area == null ? "" : vod.vod_area);
        in.putExtra("vodActor", vod == null || vod.vod_actor == null ? "" : vod.vod_actor);
        in.putExtra("vodYear", vod == null || vod.vod_year == null ? "" : vod.vod_year);
        in.putExtra("vodDirector", vod == null || vod.vod_director == null ? "" : vod.vod_director);
        in.putExtra("vodPlayFrom", vod == null || vod.vod_play_from == null ? "" : vod.vod_play_from);
        // 第 11 期 fix9：纯音频播放时播放页显示封面（vod_pic；没有就传空，播放页保持黑屏）。
        in.putExtra("poster", vod == null || vod.vod_pic == null ? "" : vod.vod_pic);
        if (ambientColors != null) {
            in.putExtra("ambientTop", ambientColors[AmbientColor.TOP]);
            in.putExtra("ambientBottom", ambientColors[AmbientColor.BOTTOM]);
            in.putExtra("ambientChipBg", ambientColors[AmbientColor.CHIP_BG]);
            in.putExtra("ambientChipStroke", ambientColors[AmbientColor.CHIP_STROKE]);
        }
        startActivity(in);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
