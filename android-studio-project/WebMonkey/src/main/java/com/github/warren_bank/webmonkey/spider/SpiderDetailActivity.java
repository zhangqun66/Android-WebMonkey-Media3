package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.R;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * SpiderDetailActivity：影视详情页（2026-12-08 B2 版式定稿）。
 *
 * 头部大图直显（TMDB 命中用高清剧照、没命中用分类列表海报图直显，
 * 不虚化——用户 2026-12-08 纠正）+ 渐变遮罩溶入下半页（下半页背景是海报主色调
 * 算出的渐变，AmbientColor；浅色主题不整页染色、保持主题底），左下清晰
 * 居中标题 + meta chip（备注/年份/地区）+ 导演/演员，整宽「播放」
 * 按钮播默认线路第一集。详情页是纯影片信息页（用户 2026-12-08 定）：
 * 剧照轮播 → 标题/pill → 播放 → 简介 → 演职员 → 相关推荐，不放线路/
 * 选集；线路和集数都在播放页里选（播放页下方已有线路 chips、选集横排
 * + 带搜索全集抽屉，音乐模式在播放页按歌名选曲）。数据层照常解析
 * 线路/集数随 openPlayer 带过去，openPlayer 另带主色四色给播放页
 * 延续氛围。
 */
public class SpiderDetailActivity extends Activity {

    private String siteKey;
    private String siteName = ""; // source-name-fix1
    private String vodId;
    private String vodName;
    private String vodPic;
    private int resumeEpIndex = -1;
    private long resumePosMs = 0;
    private String resumeFlag;
    // play-history-fix2: 续播先按集地址、再集名、最后集号匹配
    private String resumeEpName;
    private String resumeEpUrl;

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

    // TMDB 增强（原生复刻第一批）：命中后头部背景换高清剧照、meta 加
    // 评分/类型 chip、简介空时用 TMDB overview 兜底；没命中/无 key/
    // 无网时头部大图直接用分类列表传来的海报图直显（不虚化，整宽
    // 铺图+渐变遮罩羽化，TMDB 中间页方式，不高清也直接用——用户
    // 2026-12-08 纠正），小卡保留，不空白、不用占位图。
    private TmdbClient.Info tmdbInfo;
    private boolean tmdbBackdropShown = false;
    private boolean vodDescEmpty = true;

    // 剧照轮播（原页 Swiper loop+autoplay 4000 的原生实现）：双层
    // ImageView 交叉淡入，手指横滑切换 + 指示点，触摸暂停自动轮播。
    private final List<String> backdropUrls = new ArrayList<String>();
    private int backdropIdx = 0;
    private int backdropToken = 0;
    private boolean resumed = false;
    private final Handler carouselHandler = new Handler(Looper.getMainLooper());
    private final Runnable carouselRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !resumed || backdropUrls.size() <= 1) return;
            showBackdrop((backdropIdx + 1) % backdropUrls.size(), true);
            scheduleCarousel();
        }
    };

    private View rootLayout;
    private GlowBackgroundView glowBg;
    private View ambientBg;
    private ImageView ivBgPoster;
    private ImageView ivBgBackdrop;
    private View bgScrim;
    private ImageButton btnBack;
    private View header;
    private TextView tvNavTitle;
    private TextView tvTitle;
    private TextView tvSubTitle;
    private LinearLayout dotsRow;
    private LinearLayout metaRow;
    private TextView tvDirector;
    private TextView tvActor;
    private LinearLayout btnPlay;
    private ImageView ivPlayIcon;
    private TextView tvPlayText;
    private LinearLayout descSection;
    private View barDesc;
    private TextView tvDescTitle;
    private LinearLayout descCard;
    private TextView tvDesc;
    private Button btnDescToggle;
    private LinearLayout castSection;
    private View barCast;
    private TextView tvCastTitle;
    private LinearLayout castRow;
    private LinearLayout recSection;
    private View barRec;
    private TextView tvRecTitle;
    private LinearLayout recGrid;
    private ProgressBar progress;
    private LinearLayout errorBox;
    private TextView tvError;
    private Button btnRetry;
    private View directOverlay;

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
        siteName = in.getStringExtra("siteName"); // source-name-fix1
        vodId = in.getStringExtra("vodId");
        vodName = in.getStringExtra("vodName");
        vodPic = in.getStringExtra("vodPic");
        // play-history-fix1: 历史续播（集号/位置/线路）
        resumeEpIndex = in.getIntExtra("resumeEpIndex", -1);
        resumePosMs = in.getLongExtra("resumePosMs", 0);
        resumeFlag = in.getStringExtra("resumeFlag");
        resumeEpName = in.getStringExtra("resumeEpName");
        resumeEpUrl = in.getStringExtra("resumeEpUrl");
        if (siteKey == null) siteKey = "";
        if (siteName == null) siteName = PlayHistory.fallbackName(siteKey); // source-name-fix1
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
        ivBgBackdrop = (ImageView) findViewById(R.id.iv_bg_backdrop);
        bgScrim = findViewById(R.id.bg_scrim);
        header = findViewById(R.id.header);
        btnBack = (ImageButton) findViewById(R.id.btn_back);
        tvNavTitle = (TextView) findViewById(R.id.tv_nav_title);
        tvTitle = (TextView) findViewById(R.id.tv_title);
        tvSubTitle = (TextView) findViewById(R.id.tv_sub_title);
        dotsRow = (LinearLayout) findViewById(R.id.dots_row);
        metaRow = (LinearLayout) findViewById(R.id.meta_row);
        tvDirector = (TextView) findViewById(R.id.tv_director);
        tvActor = (TextView) findViewById(R.id.tv_actor);
        btnPlay = (LinearLayout) findViewById(R.id.btn_play);
        ivPlayIcon = (ImageView) findViewById(R.id.iv_play_icon);
        tvPlayText = (TextView) findViewById(R.id.tv_play_text);
        descSection = (LinearLayout) findViewById(R.id.desc_section);
        barDesc = findViewById(R.id.bar_desc);
        tvDescTitle = (TextView) findViewById(R.id.tv_desc_title);
        descCard = (LinearLayout) findViewById(R.id.desc_card);
        tvDesc = (TextView) findViewById(R.id.tv_desc);
        btnDescToggle = (Button) findViewById(R.id.btn_desc_toggle);
        castSection = (LinearLayout) findViewById(R.id.cast_section);
        barCast = findViewById(R.id.bar_cast);
        tvCastTitle = (TextView) findViewById(R.id.tv_cast_title);
        castRow = (LinearLayout) findViewById(R.id.cast_row);
        recSection = (LinearLayout) findViewById(R.id.rec_section);
        barRec = findViewById(R.id.bar_rec);
        tvRecTitle = (TextView) findViewById(R.id.tv_rec_title);
        recGrid = (LinearLayout) findViewById(R.id.rec_grid);
        progress = (ProgressBar) findViewById(R.id.progress);
        errorBox = (LinearLayout) findViewById(R.id.error_box);
        tvError = (TextView) findViewById(R.id.tv_error);
        btnRetry = (Button) findViewById(R.id.btn_retry);

        applyTheme();
        // direct-play-fix3: 直接播放不露详情页，黑屏转圈等线路。
        if (!isMusicMode && com.github.warren_bank.webmonkey.settings.SettingsUtils.isDirectPlaySkipTmdb(this)) {
            FrameLayout overlay = new FrameLayout(this);
            overlay.setBackgroundColor(0xFF000000);
            ProgressBar spinner = new ProgressBar(this);
            overlay.addView(spinner, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER));
            TextView tvWait = new TextView(this);
            tvWait.setText(vodName);
            tvWait.setTextColor(0xFFFFFFFF);
            tvWait.setTextSize(15);
            FrameLayout.LayoutParams waitLp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER);
            waitLp.topMargin = dp(72);
            overlay.addView(tvWait, waitLp);
            directOverlay = overlay;
            getWindow().addContentView(overlay, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }

        // 先把列表页带来的名字和海报画出来，详情到了再补全
        tvTitle.setText(vodName);
        tvNavTitle.setText(vodName);
        loadPoster(vodPic);
        installCarouselTouch();

        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sources.isEmpty() || srcIdx >= sources.size()
                        || sources.get(srcIdx).eps == null
                        || sources.get(srcIdx).eps.isEmpty()) {
                    Toast.makeText(SpiderDetailActivity.this,
                            "没有可播放的线路", Toast.LENGTH_SHORT).show();
                    return;
                }
                SpiderHelper.Source src = sources.get(srcIdx);
                // music-start-fix1: 从点的那首起播，不是第一首
                int startIdx = 0;
                if (isMusicMode) {
                    for (int i = 0; i < src.eps.size(); i++) {
                        if (vodId.equals(src.eps.get(i).url)) {
                            startIdx = i; break;
                        }
                    }
                }
                openPlayer(src, src.eps.get(startIdx), startIdx);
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
        btnRetry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isMusicMode) renderMusic(); else loadDetail();
            }
        });

        if (isMusicMode) renderMusic(); else loadDetail();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        scheduleCarousel();
    }

    @Override
    protected void onPause() {
        resumed = false;
        carouselHandler.removeCallbacks(carouselRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        carouselHandler.removeCallbacks(carouselRunnable);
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
        tvNavTitle.setTextColor(theme.isDark() ? 0xFFFFFFFF : theme.text);
        tvTitle.setTextColor(theme.isDark() ? 0xFFFFFFFF : theme.text);
        tvSubTitle.setTextColor(theme.isDark() ? 0xCCFFFFFF : theme.textSub);
        // 主播放按钮：整宽 accent 胶囊，图标+「播放」横排整体居中
        // （fix2：原 compound drawable 贴按钮左边缘、文字单独居中，看着散）
        // 原页播放按钮是横向渐变（#00a884→#00d2f0）；这里用主题 accent
        // 深一档 → accent 的渐变，跟 11 主题走
        GradientDrawable playBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] { AmbientColor.blend(theme.accent, 0xFF000000, 0.25f),
                        theme.accent });
        playBg.setCornerRadius(dp(24));
        btnPlay.setBackground(playBg);
        btnPlay.setForeground(SpiderTheme.ripple(this, false));
        ivPlayIcon.setColorFilter(theme.accentText);
        tvPlayText.setTextColor(theme.accentText);
        barDesc.setBackgroundColor(theme.accent);
        barCast.setBackgroundColor(theme.accent);
        barRec.setBackgroundColor(theme.accent);
        tvDescTitle.setTextColor(theme.text);
        tvCastTitle.setTextColor(theme.text);
        tvRecTitle.setTextColor(theme.text);
        // 简介毛玻璃卡（原页 rgba(0,0,0,0.32)+描边+圆角12）
        descCard.setBackground(SpiderTheme.roundedStroke(this,
                theme.isDark() ? 0x52000000 : theme.card,
                theme.isDark() ? 0x14FFFFFF : theme.border, 12));
        tvDesc.setTextColor(theme.textSub);
        btnDescToggle.setTextColor(theme.accent);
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
                // 直显大图可能很亮，顶部压暗保返回键可读（浅色主题也压一点）
                new int[] { theme.isDark() ? 0x66000000 : 0x33000000,
                        0x00000000, AmbientColor.withAlpha(end, 0xCC), end });
        scrim.setGradientCenter(0.5f, 0.5f);
        bgScrim.setBackground(scrim);
    }

    /**
     * 海报加载：小卡清晰图 + 头部大图直显 + 主色计算一次到位。
     * 头部不虚化（用户 2026-12-08 纠正）：列表海报图直接整宽铺头部
     * （centerCrop + 渐变遮罩羽化溶入下半页，TMDB 中间页方式），
     * 不高清也直接用；TMDB 命中后高清剧照在上层淡入替换。
     * 按 720px 宽解码（默认 360 拉满头部太糊，源图有就多拿一点）。
     */
    private void loadPoster(final String url) {
        if (url == null || url.length() == 0) return;
        if (url.equals(posterUrlShown)) return;
        posterUrlShown = url;
        int[] cached = AmbientColor.getCached(url);
        if (cached != null) applyAmbient(cached, false);
        PosterLoader.loadBitmap(url, 720, new PosterLoader.BitmapCallback() {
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
                            // 头部大图直显列表海报（不虚化）。TMDB 剧照
                            // 轮播已上时列表图不盖回去。
                            if (!tmdbBackdropShown) {
                                ivBgPoster.setImageBitmap(bmp);
                                ivBgPoster.setVisibility(View.VISIBLE);
                            }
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
        if (vod != null) renderMeta(vod);
    }

    private void updatePlayEnabled() {
        boolean has = !sources.isEmpty() && srcIdx < sources.size()
                && sources.get(srcIdx).eps != null && !sources.get(srcIdx).eps.isEmpty();
        // 没线路时也保持可点，点了给明确提示（不静默没反应）
        btnPlay.setEnabled(true);
        btnPlay.setAlpha(has ? 1f : 0.5f);
    }

    /** 音乐模式：不调 detailContent，分集直接用搜索整份列表（每首歌一集，
     * url=vod_id）。播到哪集时播放页再按 vod_id 调 playerContent 解析，
     * 和平常音乐播放一样懒解析，不提前全解析。 */
    private void renderMusic() {
        progress.setVisibility(View.GONE);
        errorBox.setVisibility(View.GONE);
        descSection.setVisibility(View.GONE);
        castSection.setVisibility(View.GONE);
        recSection.setVisibility(View.GONE);
        tvSubTitle.setVisibility(View.GONE);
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
        // 详情页不放选曲列表：点播放进播放页，歌名在播放页选集区选
        updatePlayEnabled();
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
                    // play-history-fix2: 历史续播时详情可能被截断
                    // （如红果只回 5 集 v1_ id，完整是 142 集），集数
                    // 不够保存的集号且按地址/集名也匹配不到时，隔 1 秒
                    // 重拉一次详情再续播，避免钳到错集播 v1_ 吃 400。
                    SpiderHelper.Vod parsed = SpiderHelper.parseDetail(json);
                    if (resumeEpIndex >= 0 && parsed != null
                            && findResume(SpiderHelper.splitSources(
                                    parsed.vod_play_from, parsed.vod_play_url)) == null
                            && maxEpCount(SpiderHelper.splitSources(
                                    parsed.vod_play_from, parsed.vod_play_url))
                                    <= resumeEpIndex) {
                        SpiderLog.log("play-history-fix2 detail short, retry in 1s"
                                + " resumeEp=" + resumeEpIndex);
                        try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                        String json2 = api.detailContent(siteKey, vodId);
                        SpiderHelper.Vod parsed2 = SpiderHelper.parseDetail(json2);
                        if (parsed2 != null) {
                            int before = maxEpCount(SpiderHelper.splitSources(
                                    parsed.vod_play_from, parsed.vod_play_url));
                            int after = maxEpCount(SpiderHelper.splitSources(
                                    parsed2.vod_play_from, parsed2.vod_play_url));
                            SpiderLog.log("play-history-fix2 detail retry eps "
                                    + before + "->" + after);
                            if (after > before
                                    || findResume(SpiderHelper.splitSources(
                                            parsed2.vod_play_from,
                                            parsed2.vod_play_url)) != null) {
                                parsed = parsed2;
                                err = api.getLastError();
                            }
                        }
                    }
                    final String errFinal = err;
                    final SpiderHelper.Vod v = parsed;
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

    private static int maxEpCount(List<SpiderHelper.Source> srcs) {
        int max = 0;
        if (srcs != null) {
            for (SpiderHelper.Source s : srcs) {
                if (s != null && s.eps != null) max = Math.max(max, s.eps.size());
            }
        }
        return max;
    }

    /**
     * play-history-fix2: 续播匹配。先集地址、再集名、最后集号；
     * 每档先找保存的线路，再找其它线路。集号只在范围内用，绝不钳制
     * 到最后一集（截断详情钳制就会播错集）。匹配不到返回 null。
     * 返回 {srcIdx, epIdx, how}，how: 0=地址 1=集名 2=集号。
     */
    private int[] findResume(List<SpiderHelper.Source> srcs) {
        if (srcs == null || srcs.isEmpty() || resumeEpIndex < 0) return null;
        for (int how = 0; how < 3; how++) {
            if (how == 0 && (resumeEpUrl == null || resumeEpUrl.length() == 0)) continue;
            if (how == 1 && (resumeEpName == null || resumeEpName.length() == 0)) continue;
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < srcs.size(); i++) {
                    SpiderHelper.Source s = srcs.get(i);
                    if (s == null || s.eps == null || s.eps.isEmpty()) continue;
                    boolean flagMatch = resumeFlag != null
                            && resumeFlag.length() > 0 && resumeFlag.equals(s.from);
                    if (pass == 0 && resumeFlag != null
                            && resumeFlag.length() > 0 && !flagMatch) continue;
                    if (pass == 1 && flagMatch) continue;
                    if (how == 2) {
                        if (resumeEpIndex < s.eps.size()) {
                            return new int[]{i, resumeEpIndex, how};
                        }
                        continue;
                    }
                    for (int j = 0; j < s.eps.size(); j++) {
                        SpiderHelper.Episode ep = s.eps.get(j);
                        if (ep == null) continue;
                        if (how == 0 && resumeEpUrl.equals(ep.url)) {
                            return new int[]{i, j, how};
                        }
                        if (how == 1 && resumeEpName.equals(ep.name)) {
                            return new int[]{i, j, how};
                        }
                    }
                }
            }
        }
        return null;
    }

    private void postError(String msg) {
        tvError.setText(msg);
        if (directOverlay != null) directOverlay.setVisibility(View.GONE);
        errorBox.setVisibility(View.VISIBLE);
    }

    private void render(SpiderHelper.Vod v) {
        vod = v;
        tvTitle.setText(v.vod_name);
        tvNavTitle.setText(v.vod_name);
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
            vodDescEmpty = false;
            descSection.setVisibility(View.VISIBLE);
            // 第 11 期 fix11：简介先去 HTML 标签再显示（有些站给的是
            // "<p>&nbsp;一个虔诚的…</p>"，直接显示会把标签原样露出来）。
            SpannableStringBuilder desc = new SpannableStringBuilder();
            appendLinkSegs(desc, SpiderHelper.stripHtml(v.vod_content));
            tvDesc.setText(desc);
            tvDesc.setMovementMethod(LinkMovementMethod.getInstance());
            tvDesc.setHighlightColor(0x00000000);
            tvDesc.setMaxLines(3);
            descExpanded = false;
            btnDescToggle.setText("展开简介");
        } else {
            vodDescEmpty = true;
            descSection.setVisibility(View.GONE);
        }

        sources = SpiderHelper.splitSources(v.vod_play_from, v.vod_play_url);
        srcIdx = 0;
        // player-lines-fix1：上次选的线路作默认，点播放直接走它；
        // 线路名对不上（源改名/线路没了）就回第一条。
        String recalled = SpiderPlayerPrefs.recalledLine(this, siteKey,
                vodId.length() > 0 ? vodId : vodName);
        if (recalled.length() > 0) {
            for (int i = 0; i < sources.size(); i++) {
                SpiderHelper.Source s = sources.get(i);
                if (s != null && recalled.equals(s.from)
                        && s.eps != null && !s.eps.isEmpty()) {
                    srcIdx = i;
                    break;
                }
            }
        }
        SpiderLog.log("player-lines-fix1 detail sources=" + sources.size()
                + " srcIdx=" + srcIdx + " recalled=" + recalled);
        updatePlayEnabled();
        // play-history-fix2: 从历史进来按地址/集名/集号匹配续播；
        // 详情仍截断匹配不到就不自动播错集，停在详情页让用户选。
        if (resumeEpIndex >= 0 && !sources.isEmpty()) {
            int[] hit = findResume(sources);
            if (hit != null) {
                SpiderHelper.Source rs = sources.get(hit[0]);
                srcIdx = hit[0];
                SpiderLog.log("play-history-fix2 detail resume ep=" + hit[1]
                        + " how=" + hit[2] + " posMs=" + resumePosMs
                        + " flag=" + rs.from);
                openPlayer(rs, rs.eps.get(hit[1]), hit[1]);
                finish();
                return;
            }
            SpiderLog.log("play-history-fix2 resume no match, show detail"
                    + " resumeEp=" + resumeEpIndex
                    + " maxEps=" + maxEpCount(sources));
        }
        // direct-play-fix1: 设置开了直接播放就跳过 TMDB，线路一到进播放页。
        if (!isMusicMode && resumeEpIndex < 0
                && com.github.warren_bank.webmonkey.settings.SettingsUtils.isDirectPlaySkipTmdb(this)
                && !sources.isEmpty() && srcIdx < sources.size()
                && sources.get(srcIdx).eps != null
                && !sources.get(srcIdx).eps.isEmpty()) {
            SpiderLog.log("direct-play-fix2 skip tmdb open player finish detail");
            openPlayer(sources.get(srcIdx), sources.get(srcIdx).eps.get(0), 0);
            // 详情页不留栈：播放页退出直接回分类列表。
            finish();
            return;
        }
        // ole-fix1: detail prefetch OFF. It ran playerContent for
        // ep0+ep1 and warmed the m3u8 before the player opened;
        // signed/one-time CDN urls (ole/guazi) were consumed or
        // rotated by that warm fetch, then the player reused the
        // 30s-cached url and ate 403/EOF. TVBox resolves once, at
        // play time. Playback first, no detail prefetch.

        // TMDB 增强：后台查，命中才动背景/meta/简介；无 key/无网/没
        // 匹配回调 null，头部保持列表海报直显+小卡（不虚化）。
        // 音乐模式不查（歌名查 TMDB 没意义）。
        if (!isMusicMode && (resumeEpIndex >= 0
                || !com.github.warren_bank.webmonkey.settings.SettingsUtils.isDirectPlaySkipTmdb(this))) {
            TmdbClient.fetch(this, v.vod_name, v.vod_year,
                    new TmdbClient.Callback() {
                @Override
                public void onInfo(TmdbClient.Info info) {
                    if (destroyed || isFinishing() || info == null) return;
                    applyTmdb(info);
                }
            });
        }
    }

    /**
     * TMDB 命中：头部背景换高清剧照直显（独立上层淡入盖住列表图，
     * 轻遮罩沿用 updateScrim 的渐变）、meta 重刷带评分/类型、
     * 简介空时用 overview 兜底。
     * 主色渐变沿用列表海报算出的（不重算，免得下半页颜色跳变；
     * 海报没算出主色时才用剧照补算）。线路/选集/播放全不动。
     */
    private void applyTmdb(final TmdbClient.Info info) {
        tmdbInfo = info;
        // 原名副标题（原页 hero-sub-title；与标题相同就不重复显示）
        if (info.originalTitle != null && info.originalTitle.length() > 0
                && !info.originalTitle.equals(info.title)
                && (vod == null || !info.originalTitle.equals(vod.vod_name))) {
            tvSubTitle.setText(info.originalTitle);
            tvSubTitle.setVisibility(View.VISIBLE);
        }
        if (vod != null) renderMeta(vod);
        renderCast(info);
        renderRecommendations(info);
        if (vodDescEmpty && info.overview != null && info.overview.length() > 0) {
            descSection.setVisibility(View.VISIBLE);
            tvDesc.setText(info.overview);
            tvDesc.setMaxLines(3);
            descExpanded = false;
            btnDescToggle.setText("展开简介");
        }
        // 列表海报为空时头部大图用 TMDB 海报兜底（有列表图先直显列表图，
        // 剧照轮播到了再淡入替换）
        if ((posterUrlShown == null || posterUrlShown.length() == 0)
                && info.posterUrl.length() > 0) {
            loadPoster(info.posterUrl);
        }
        // 剧照轮播：backdrops 多图（原页 Swiper），一张也没有就保持列表图
        List<String> urls = new ArrayList<String>();
        if (info.backdrops != null) urls.addAll(info.backdrops);
        if (urls.isEmpty() && info.backdropUrl.length() > 0) urls.add(info.backdropUrl);
        if (!urls.isEmpty()) setupCarousel(urls);
    }

    // ---------- 剧照轮播（原页 Swiper loop + autoplay 4000 原生实现） ----------

    private void setupCarousel(List<String> urls) {
        backdropUrls.clear();
        backdropUrls.addAll(urls);
        backdropIdx = 0;
        buildDots();
        showBackdrop(0, true);
        scheduleCarousel();
    }

    private void scheduleCarousel() {
        carouselHandler.removeCallbacks(carouselRunnable);
        if (resumed && !destroyed && backdropUrls.size() > 1) {
            carouselHandler.postDelayed(carouselRunnable, 4000);
        }
    }

    /** 显示第 idx 张剧照：上层淡入盖住下层，淡入完把图落到下层，
     * 上层收起等下一张；相邻张预加载进缓存。token 防乱序回调盖图。 */
    private void showBackdrop(final int idx, final boolean animate) {
        if (idx < 0 || idx >= backdropUrls.size()) return;
        backdropIdx = idx;
        updateDots();
        final int token = ++backdropToken;
        final String url = backdropUrls.get(idx);
        // 剧照按 1080px 宽解码（默认 360 拉满屏会糊，高清就白拿了）
        PosterLoader.loadBitmap(url, 1080, new PosterLoader.BitmapCallback() {
            @Override
            public void onBitmap(final Bitmap bmp) {
                if (bmp == null) return;
                // 海报主色没算出来时用剧照补算（回调线程算，不堵主线程）
                final int[] colors = ambientColors == null
                        ? AmbientColor.compute(bmp) : null;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing()) return;
                        if (token != backdropToken) return;
                        try {
                            tmdbBackdropShown = true;
                            if (animate && ivBgPoster.getVisibility() == View.VISIBLE) {
                                ivBgBackdrop.setImageBitmap(bmp);
                                ivBgBackdrop.setVisibility(View.VISIBLE);
                                ivBgBackdrop.setAlpha(0f);
                                ivBgBackdrop.animate().alpha(1f).setDuration(350)
                                        .withEndAction(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    ivBgPoster.setImageBitmap(bmp);
                                                    ivBgPoster.setVisibility(View.VISIBLE);
                                                    ivBgBackdrop.setVisibility(View.GONE);
                                                    ivBgBackdrop.setAlpha(1f);
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                        }).start();
                            } else {
                                ivBgPoster.setImageBitmap(bmp);
                                ivBgPoster.setVisibility(View.VISIBLE);
                                ivBgBackdrop.setVisibility(View.GONE);
                            }
                        } catch (Throwable ignored) {
                        }
                        if (colors != null) applyAmbient(colors, true);
                    }
                });
            }
        });
        // 预加载相邻张（只暖缓存，回调什么都不做）
        if (backdropUrls.size() > 1) {
            PosterLoader.BitmapCallback noop = new PosterLoader.BitmapCallback() {
                @Override
                public void onBitmap(Bitmap bmp) {
                }
            };
            PosterLoader.loadBitmap(
                    backdropUrls.get((idx + 1) % backdropUrls.size()), 1080, noop);
            PosterLoader.loadBitmap(backdropUrls.get(
                    (idx - 1 + backdropUrls.size()) % backdropUrls.size()), 1080, noop);
        }
    }

    private void buildDots() {
        dotsRow.removeAllViews();
        if (backdropUrls.size() <= 1) {
            dotsRow.setVisibility(View.GONE);
            return;
        }
        dotsRow.setVisibility(View.VISIBLE);
        for (int i = 0; i < backdropUrls.size(); i++) {
            View dot = new View(this);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(0xFFFFFFFF);
            dot.setBackground(d);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(6), dp(6));
            if (i > 0) lp.leftMargin = dp(6);
            dot.setLayoutParams(lp);
            dotsRow.addView(dot);
        }
        updateDots();
    }

    private void updateDots() {
        for (int i = 0; i < dotsRow.getChildCount(); i++) {
            dotsRow.getChildAt(i).setAlpha(i == backdropIdx ? 1f : 0.35f);
        }
    }

    /** 头部横滑切图：横向主导才接管（竖滚照常交给 ScrollView），
     * 滑够 48dp 松手切换，触摸期间暂停自动轮播。返回键是子控件，
     * 自己的触摸不走这里；播放按钮在头部下方，不受影响。 */
    private void installCarouselTouch() {
        header.setOnTouchListener(new View.OnTouchListener() {
            private float downX = 0f;
            private float downY = 0f;
            private boolean swiping = false;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (backdropUrls.size() <= 1) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        swiping = false;
                        carouselHandler.removeCallbacks(carouselRunnable);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = event.getX() - downX;
                        float dy = event.getY() - downY;
                        if (!swiping && Math.abs(dx) > dp(24)
                                && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                            swiping = true;
                            if (v.getParent() != null) {
                                v.getParent().requestDisallowInterceptTouchEvent(true);
                            }
                        }
                        return swiping;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float dx = event.getX() - downX;
                        if (swiping && Math.abs(dx) > dp(48)) {
                            int next = dx < 0
                                    ? (backdropIdx + 1) % backdropUrls.size()
                                    : (backdropIdx - 1 + backdropUrls.size())
                                            % backdropUrls.size();
                            showBackdrop(next, true);
                        }
                        swiping = false;
                        scheduleCarousel();
                        return true;
                    }
                    default:
                        return swiping;
                }
            }
        });
    }

    // ---------- 演职员 / 相关推荐（原页构成，简介之后） ----------

    /** 演职人员横滑：70dp 卡 + 54dp 圆头像 + 姓名 + 角色（原页数值）。
     * 头像没图时露首字占位。无数据整区隐藏。 */
    private void renderCast(TmdbClient.Info info) {
        castRow.removeAllViews();
        if (info.cast == null || info.cast.isEmpty()) {
            castSection.setVisibility(View.GONE);
            return;
        }
        castSection.setVisibility(View.VISIBLE);
        for (int i = 0; i < info.cast.size(); i++) {
            TmdbClient.Cast c = info.cast.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            FrameLayout avatarBox = new FrameLayout(this);
            TextView tvInit = new TextView(this);
            tvInit.setText(c.name.length() > 0 ? String.valueOf(c.name.charAt(0)) : "?");
            tvInit.setTextSize(20);
            tvInit.setTypeface(null, android.graphics.Typeface.BOLD);
            tvInit.setGravity(Gravity.CENTER);
            tvInit.setTextColor(theme.textSub);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(theme.isDark() ? 0x1AFFFFFF : theme.pillBg);
            circle.setStroke(Math.max(1, dp(2)),
                    theme.isDark() ? 0x38FFFFFF : theme.border);
            tvInit.setBackground(circle);
            avatarBox.addView(tvInit, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            ImageView avatar = new ImageView(this);
            avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatar.setClipToOutline(true);
            GradientDrawable avatarBg = new GradientDrawable();
            avatarBg.setShape(GradientDrawable.OVAL);
            avatarBg.setColor(theme.isDark() ? 0x1AFFFFFF : theme.pillBg);
            avatar.setBackground(avatarBg);
            avatarBox.addView(avatar, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams avatarLp =
                    new LinearLayout.LayoutParams(dp(54), dp(54));
            avatarLp.bottomMargin = dp(6);
            card.addView(avatarBox, avatarLp);
            PosterLoader.loadInto(avatar, c.profileUrl);
            TextView tvName = new TextView(this);
            tvName.setText(c.name);
            tvName.setTextSize(11.5f);
            tvName.setTextColor(theme.text);
            tvName.setGravity(Gravity.CENTER);
            tvName.setSingleLine(true);
            tvName.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(tvName, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            TextView tvRole = new TextView(this);
            tvRole.setText(c.character.length() > 0 ? c.character : "演员");
            tvRole.setTextSize(10);
            tvRole.setTextColor(theme.textSub);
            tvRole.setGravity(Gravity.CENTER);
            tvRole.setSingleLine(true);
            tvRole.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(tvRole, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    dp(70), LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.leftMargin = dp(14);
            card.setLayoutParams(lp);
            castRow.addView(card);
        }
    }

    /** 相关推荐 3 列网格（原页 rec-grid-3 gap12，海报 2:3 圆角8）：
     * 海报 + 片名 + 评分。点击用片名回影视主页在当前源搜索
     * （SpiderHomeActivity 的 searchKeyword 入口），搜到就能进详情播；
     * 推荐本身没有源线路，不能直接播。无数据整区隐藏。 */
    private void renderRecommendations(TmdbClient.Info info) {
        recGrid.removeAllViews();
        if (info.recommendations == null || info.recommendations.isEmpty()) {
            recSection.setVisibility(View.GONE);
            return;
        }
        recSection.setVisibility(View.VISIBLE);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int cellW = (screenW - dp(32) - dp(24)) / 3;
        int posterH = cellW * 3 / 2;
        LinearLayout row = null;
        for (int i = 0; i < info.recommendations.size(); i++) {
            final TmdbClient.Recommendation rec = info.recommendations.get(i);
            if (i % 3 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                if (i > 0) rowLp.topMargin = dp(12);
                row.setLayoutParams(rowLp);
                recGrid.addView(row);
            }
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            FrameLayout posterBox = new FrameLayout(this);
            TextView tvInit = new TextView(this);
            tvInit.setText(rec.title.length() > 0
                    ? String.valueOf(rec.title.charAt(0)) : "?");
            tvInit.setTextSize(28);
            tvInit.setTypeface(null, android.graphics.Typeface.BOLD);
            tvInit.setGravity(Gravity.CENTER);
            tvInit.setTextColor(theme.textSub);
            tvInit.setBackground(SpiderTheme.roundedStroke(this,
                    theme.isDark() ? 0x33000000 : theme.card,
                    theme.isDark() ? 0x26FFFFFF : theme.border, 8));
            posterBox.addView(tvInit, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            ImageView poster = new ImageView(this);
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            poster.setClipToOutline(true);
            poster.setBackground(SpiderTheme.roundedStroke(this,
                    theme.isDark() ? 0x33000000 : theme.card,
                    theme.isDark() ? 0x26FFFFFF : theme.border, 8));
            posterBox.addView(poster, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams posterLp =
                    new LinearLayout.LayoutParams(cellW, posterH);
            posterLp.bottomMargin = dp(6);
            card.addView(posterBox, posterLp);
            PosterLoader.loadInto(poster, rec.posterUrl);
            TextView tvName = new TextView(this);
            tvName.setText(rec.title);
            tvName.setTextSize(12);
            tvName.setTextColor(theme.text);
            tvName.setGravity(Gravity.CENTER);
            tvName.setSingleLine(true);
            tvName.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(tvName, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            if (rec.rating > 0) {
                TextView tvRating = new TextView(this);
                tvRating.setText("★ " + String.format(java.util.Locale.US,
                        "%.1f", rec.rating));
                tvRating.setTextSize(11);
                tvRating.setTextColor(theme.accent);
                tvRating.setGravity(Gravity.CENTER);
                card.addView(tvRating, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            card.setForeground(SpiderTheme.ripple(this, false));
            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Intent in = new Intent(SpiderDetailActivity.this,
                            SpiderHomeActivity.class);
                    in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    in.putExtra("searchKeyword", rec.title);
                    startActivity(in);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    cellW, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i % 3 > 0) lp.leftMargin = dp(12);
            card.setLayoutParams(lp);
            row.addView(card);
        }
    }

    /** meta chip 化：备注 accent 高亮（更到哪了最该醒目），年份/地区普通 chip；
     * 导演/演员两行降噪（标签弱、人名亮）。TMDB 命中时最前面加 ★ 评分
     * 高亮 chip，年份优先 TMDB 的（源站年份常缺/乱），后面跟类型 chip
     * （前两个类型拼一个 chip，免得一行堆太满；整行可横滑）。 */
    private void renderMeta(SpiderHelper.Vod v) {
        metaRow.removeAllViews();
        if (tmdbInfo != null && tmdbInfo.rating > 0) {
            addMetaChip("★ " + String.format(java.util.Locale.US, "%.1f",
                    tmdbInfo.rating), true);
        }
        addMetaChip(v.vod_remarks, true);
        String year = tmdbInfo != null && tmdbInfo.year.length() > 0
                ? tmdbInfo.year : v.vod_year;
        addMetaChip(year, false);
        addMetaChip(v.vod_area, false);
        if (tmdbInfo != null && !tmdbInfo.genres.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < tmdbInfo.genres.size() && i < 2; i++) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(tmdbInfo.genres.get(i));
            }
            addMetaChip(sb.toString(), false);
        }
        int metaVis = metaRow.getChildCount() > 0 ? View.VISIBLE : View.GONE;
        metaRow.setVisibility(metaVis);
        // meta_row 外层是横滑容器，一起显隐，免得没 chip 时留一条空距
        if (metaRow.getParent() instanceof View) {
            ((View) metaRow.getParent()).setVisibility(metaVis);
        }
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
        chip.setPadding(dp(12), dp(4), dp(12), dp(4));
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
        if (metaRow.getChildCount() > 0) lp.leftMargin = dp(8);
        chip.setLayoutParams(lp);
        metaRow.addView(chip);
    }

    private void setPeopleLine(TextView tv, String label, String val) {
        if (val == null || val.trim().length() == 0) {
            tv.setVisibility(View.GONE);
            return;
        }
        int labelColor = theme.isDark() ? 0x99FFFFFF : theme.textSub;
        int valueColor = theme.isDark() ? 0xE6FFFFFF : theme.text;
        SpannableStringBuilder ss = new SpannableStringBuilder();
        ss.append(label).append("  ");
        ss.setSpan(new ForegroundColorSpan(labelColor), 0, label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int valueStart = ss.length();
        appendLinkSegs(ss, val.trim());
        ss.setSpan(new ForegroundColorSpan(valueColor), valueStart, ss.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tv.setText(ss);
        tv.setMovementMethod(LinkMovementMethod.getInstance());
        tv.setHighlightColor(0x00000000);
        tv.setVisibility(View.VISIBLE);
    }

    /** vod-link-fix1：TVBox a=cr 跳转链接只显示名字、名字可点，
     * 点击以 id 为 tid 打开分类列表（如 UP 主空间稿件）。 */
    private void appendLinkSegs(SpannableStringBuilder ss, String val) {
        int links = 0;
        for (final SpiderHelper.LinkSeg seg : SpiderHelper.parseLinkSegs(val)) {
            int start = ss.length();
            ss.append(seg.text);
            if ((seg.typeId != null && seg.typeId.length() > 0)
                    || (seg.action != null && seg.action.length() > 0)) {
                links++;
                ss.setSpan(new ClickableSpan() {
                    @Override
                    public void onClick(View widget) {
                        SpiderHelper.handleLink(SpiderDetailActivity.this, seg,
                                siteKey, siteName);
                    }

                    @Override
                    public void updateDrawState(TextPaint ds) {
                        ds.setColor(theme.accent);
                        ds.setUnderlineText(true);
                    }
                }, start, ss.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (links > 0) SpiderLog.log("vod-link-fix1 detail links=" + links);
    }

    private void openVodLink(String tid, String name) {
        SpiderLog.log("vod-link-fix1 open tid=" + tid + " name=" + name);
        Intent in = new Intent(this, SpiderHomeActivity.class);
        in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        in.putExtra("openTid", tid);
        in.putExtra("openTidName", name);
        startActivity(in);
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
        in.putExtra("siteName", siteName); // source-name-fix1
        in.putExtra("flag", src.from);
        in.putExtra("epUrl", ep.url);
        in.putExtra("title", vod == null ? vodName : vod.vod_name);
        in.putExtra("epName", ep.name);
        // parcel-fix1: eps/sources 走静态 holder，Intent 只带 token，
        // 防大合集 TransactionTooLargeException 崩溃。
        long payloadToken = PlayerPayloadHolder.set(
                new ArrayList<SpiderHelper.Episode>(src.eps),
                new ArrayList<SpiderHelper.Source>(sources));
        in.putExtra("payloadToken", payloadToken);
        in.putExtra("epIndex", epIndex);
        // 第 9 期：下面详情区要用的数据（线路列表、简介、地区、演员、年份、导演）。
        in.putExtra("srcIdx", srcIdx);
        in.putExtra("vodId", vodId);
        if (resumePosMs > 0) in.putExtra("resumePosMs", resumePosMs); // play-history-fix1
        in.putExtra("vodContent", capStr(vod == null ? null : vod.vod_content, 8000)); // parcel-fix1
        in.putExtra("vodArea", vod == null || vod.vod_area == null ? "" : vod.vod_area);
        in.putExtra("vodActor", vod == null || vod.vod_actor == null ? "" : vod.vod_actor);
        in.putExtra("vodYear", vod == null || vod.vod_year == null ? "" : vod.vod_year);
        in.putExtra("vodDirector", vod == null || vod.vod_director == null ? "" : vod.vod_director);
        in.putExtra("vodPlayFrom", vod == null || vod.vod_play_from == null ? "" : vod.vod_play_from);
        in.putExtra("vodTag", vod == null || vod.vod_tag == null ? "" : vod.vod_tag);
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

    // parcel-fix1: Intent 里的长文本截断，防 parcel 超限。
    private static String capStr(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
