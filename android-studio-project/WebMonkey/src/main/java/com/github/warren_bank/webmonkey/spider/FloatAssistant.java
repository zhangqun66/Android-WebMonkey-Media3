package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class FloatAssistant extends Spider {

    public static boolean enableSearchCrawl = true;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** 宿主（WmFcHost），可为空 */
    private static volatile WmFcHost sHost;

    public static void attach(WmFcHost host) {
        sHost = host;
        enableSearchCrawl = true;
        currentSelectedSiteKey = "";
    }

    public static String currentSelectedTypeId = "";
    public static String currentSelectedSiteKey = "";
    public static String currentSelectedTypeName = "";
    private static String globalSaveDir = "/storage/emulated/0/lz/wj/直播";

    private static final List<ClassData> globalClassDataList = new ArrayList<>();
    private static ArrayAdapter<String> globalSpinnerAdapter;
    private static Runnable refreshCategoriesRunnable = null;

    private static volatile boolean isCrawling = false;
    private static volatile boolean stopCrawling = false;
    private static ExecutorService crawlerExecutor;
    private static final int THREAD_COUNT = 5;

    // ============================================================
    // 词库裂变
    // ============================================================
    private static final String[] PL_FISSION_SUFFIXES = {
        "", "全集", "经典", "4K", "合集", "高清", "1080P", "大结局", "官方", "热播",
        "国语", "完结", "连续剧", "怀旧", "精选", "超清", "完整版", "正版", "电视剧", "大全"
    };

    private static String getFissionKeywordByPage(String baseKeyword, int page) {
        int index = page - 1;
        if (index < 0) index = 0;
        if (index < PL_FISSION_SUFFIXES.length) {
            String suffix = PL_FISSION_SUFFIXES[index];
            return suffix.isEmpty() ? baseKeyword : baseKeyword + " " + suffix;
        }
        int yearOffset = index - PL_FISSION_SUFFIXES.length;
        return baseKeyword + " " + (2024 - yearOffset);
    }

    // 移植版：只要宿主已 attach 就启用爬取，不再走 sojar 的 Dybj 鉴权。
    public static void checkAuth(String extend) {
        enableSearchCrawl = (sHost != null);
    }

    @Override
    public void init(Context context, String extend) throws Exception {
        super.init(context, extend);
        checkAuth(extend);
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        return "{\"class\":[{\"type_id\":\"1\",\"type_name\":\"🚀 辅助工具\"}]}";
    }

    public static void updateCurrentSite(String siteKey) {
        currentSelectedSiteKey = siteKey;
        currentSelectedTypeId = "";
        currentSelectedTypeName = "";
        globalClassDataList.clear();
        if (globalSpinnerAdapter != null) {
            mainHandler.post(() -> {
                globalSpinnerAdapter.clear();
                globalSpinnerAdapter.notifyDataSetChanged();
            });
        }
        if (refreshCategoriesRunnable != null) {
            mainHandler.post(refreshCategoriesRunnable);
        }
    }

    // ============================================================
    // 内容判空
    // ============================================================
    private static JSONArray tryGetClassArray(String json) {
        if (TextUtils.isEmpty(json)) return null;
        try {
            JSONArray arr = new JSONObject(json).optJSONArray("class");
            if (arr != null && arr.length() > 0) return arr;
        } catch (Throwable ignored) {}
        return null;
    }

    private static JSONArray tryGetListArray(String json) {
        if (TextUtils.isEmpty(json)) return null;
        try {
            String t = json.trim();
            if (t.startsWith("[")) {
                JSONArray arr = new JSONArray(t);
                return arr.length() > 0 ? arr : null;
            }
            JSONArray arr = new JSONObject(t).optJSONArray("list");
            if (arr != null && arr.length() > 0) return arr;
        } catch (Throwable ignored) {}
        return null;
    }

    private static JSONObject tryGetDetailObj(String json) {
        if (TextUtils.isEmpty(json)) return null;
        try {
            JSONArray list = new JSONObject(json).optJSONArray("list");
            if (list != null && list.length() > 0) return list.getJSONObject(0);
        } catch (Throwable ignored) {}
        return null;
    }

    // ============================================================
    // 通用工具
    // ============================================================
    private static String getEffectiveSiteKey(String explicitKey) {
        if (!TextUtils.isEmpty(explicitKey)) return explicitKey;
        if (!TextUtils.isEmpty(currentSelectedSiteKey)) return currentSelectedSiteKey;
        if (sHost != null) {
            try {
                String k = sHost.fcCurrentSourceKey();
                if (!TextUtils.isEmpty(k)) return k;
            } catch (Throwable ignored) {}
        }
        return "";
    }

    public static GradientDrawable makeRoundBg(int radius, int fillColor, int strokeWidth, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(radius);
        g.setColor(fillColor);
        if (strokeWidth > 0 && strokeColor != 0) g.setStroke(strokeWidth, strokeColor);
        return g;
    }

    private static int dp(Context context, float dpVal) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dpVal, context.getResources().getDisplayMetrics());
    }

    private static TextView makeBtn(Context c, String text, int bgColor, int radius) {
        TextView btn = new TextView(c);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(13);
        btn.setGravity(Gravity.CENTER);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setBackground(makeRoundBg(dp(c, radius), bgColor, 0, 0));
        btn.setPadding(dp(c, 14), dp(c, 6), dp(c, 14), dp(c, 6));
        return btn;
    }

    private static EditText createNumInput(Context c, String defVal) {
        EditText et = new EditText(c);
        et.setText(defVal);
        et.setTextColor(Color.WHITE);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setGravity(Gravity.CENTER);
        et.setBackground(makeRoundBg(dp(c, 8), Color.argb(60, 40, 70, 130), dp(c, 1), Color.argb(120, 90, 150, 220)));
        et.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 54), -2);
        lp.leftMargin = dp(c, 6);
        et.setLayoutParams(lp);
        return et;
    }

    // ============================================================
    // 目录选择弹窗
    // ============================================================
    public interface FolderSelectCallback { void onSelected(String path); }

    private static void showFolderChooserDialog(final Activity act, final FolderSelectCallback callback) {
        final Dialog dialog = new Dialog(act);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        int screenW = act.getResources().getDisplayMetrics().widthPixels;
        int screenH = act.getResources().getDisplayMetrics().heightPixels;

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(act, 16), dp(act, 14), dp(act, 16), dp(act, 14));
        root.setBackground(makeRoundBg(dp(act, 16), Color.argb(250, 20, 32, 60), dp(act, 1), Color.argb(160, 100, 160, 240)));

        TextView title = new TextView(act);
        title.setText("📁 选择保存目录");
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        final TextView curPathTv = new TextView(act);
        curPathTv.setText(globalSaveDir);
        curPathTv.setTextColor(Color.parseColor("#40FFB0"));
        curPathTv.setTextSize(12);
        curPathTv.setPadding(0, dp(act, 6), 0, dp(act, 6));
        curPathTv.setSingleLine(true);
        curPathTv.setEllipsize(TextUtils.TruncateAt.START);
        root.addView(curPathTv);

        LinearLayout quickRow = new LinearLayout(act);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setPadding(0, 0, 0, dp(act, 8));

        String[] qNames = {"📥 下载目录", "🎬 影视目录", "🏠 根目录"};
        String[] qPaths = {"/storage/emulated/0/Download", "/storage/emulated/0/Movies", "/storage/emulated/0"};
        final String[] curPathHolder = new String[]{globalSaveDir};
        final LinearLayout listContainer = new LinearLayout(act);
        listContainer.setOrientation(LinearLayout.VERTICAL);

        final Runnable[] refreshList = new Runnable[1];
        refreshList[0] = () -> {
            listContainer.removeAllViews();
            File curDir = new File(curPathHolder[0]);
            curPathTv.setText(curDir.getAbsolutePath());

            if (curDir.getParentFile() != null && curDir.getParentFile().canRead() && !"/storage/emulated".equals(curDir.getAbsolutePath())) {
                TextView upBtn = new TextView(act);
                upBtn.setText("⬆️ [返回上一级目录]");
                upBtn.setTextColor(Color.parseColor("#90CAF9"));
                upBtn.setTextSize(13);
                upBtn.setPadding(dp(act, 12), dp(act, 8), dp(act, 12), dp(act, 8));
                upBtn.setFocusable(true);
                upBtn.setClickable(true);
                upBtn.setBackground(makeRoundBg(dp(act, 8), Color.argb(60, 30, 60, 120), 1, Color.argb(80, 100, 160, 240)));
                upBtn.setOnClickListener(v -> { curPathHolder[0] = curDir.getParentFile().getAbsolutePath(); refreshList[0].run(); });
                upBtn.setOnFocusChangeListener((v, hasFocus) -> upBtn.setBackground(makeRoundBg(dp(act, 8),
                        hasFocus ? Color.argb(180, 30, 136, 229) : Color.argb(60, 30, 60, 120), 1, hasFocus ? Color.WHITE : Color.argb(80, 100, 160, 240))));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = dp(act, 4);
                listContainer.addView(upBtn, lp);
            }

            File[] subs = curDir.listFiles(File::isDirectory);
            if (subs != null && subs.length > 0) {
                Arrays.sort(subs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                for (final File sub : subs) {
                    if (sub.getName().startsWith(".")) continue;
                    TextView folderTv = new TextView(act);
                    folderTv.setText("📁 " + sub.getName());
                    folderTv.setTextColor(Color.WHITE);
                    folderTv.setTextSize(13);
                    folderTv.setPadding(dp(act, 12), dp(act, 8), dp(act, 12), dp(act, 8));
                    folderTv.setFocusable(true);
                    folderTv.setClickable(true);
                    folderTv.setBackground(makeRoundBg(dp(act, 8), Color.argb(40, 255, 255, 255), 1, Color.argb(60, 150, 180, 240)));
                    folderTv.setOnClickListener(v -> { curPathHolder[0] = sub.getAbsolutePath(); refreshList[0].run(); });
                    folderTv.setOnFocusChangeListener((v, hasFocus) -> folderTv.setBackground(makeRoundBg(dp(act, 8),
                            hasFocus ? Color.argb(180, 30, 136, 229) : Color.argb(40, 255, 255, 255), 1, hasFocus ? Color.WHITE : Color.argb(60, 150, 180, 240))));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                    lp.bottomMargin = dp(act, 4);
                    listContainer.addView(folderTv, lp);
                }
            } else {
                TextView empty = new TextView(act);
                empty.setText("（此目录下无可见子文件夹）");
                empty.setTextColor(Color.GRAY);
                empty.setTextSize(12);
                empty.setPadding(dp(act, 12), dp(act, 8), dp(act, 12), dp(act, 8));
                listContainer.addView(empty);
            }
        };

        for (int i = 0; i < qNames.length; i++) {
            final String p = qPaths[i];
            TextView qBtn = new TextView(act);
            qBtn.setText(qNames[i]);
            qBtn.setTextSize(12);
            qBtn.setTextColor(Color.WHITE);
            qBtn.setPadding(dp(act, 10), dp(act, 4), dp(act, 10), dp(act, 4));
            qBtn.setFocusable(true);
            qBtn.setClickable(true);
            qBtn.setBackground(makeRoundBg(dp(act, 12), Color.argb(70, 30, 136, 229), 1, Color.argb(120, 100, 180, 255)));
            qBtn.setOnClickListener(v -> { curPathHolder[0] = p; refreshList[0].run(); });
            LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(-2, -2);
            qLp.rightMargin = dp(act, 6);
            quickRow.addView(qBtn, qLp);
        }
        root.addView(quickRow);

        ScrollView scroll = new ScrollView(act);
        scroll.addView(listContainer);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, (int) (screenH * 0.45f));
        scrollLp.topMargin = dp(act, 4);
        scrollLp.bottomMargin = dp(act, 10);
        root.addView(scroll, scrollLp);

        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);

        TextView cancelBtn = new TextView(act);
        cancelBtn.setText("取消");
        cancelBtn.setTextColor(Color.argb(200, 255, 255, 255));
        cancelBtn.setTextSize(13);
        cancelBtn.setPadding(dp(act, 16), dp(act, 6), dp(act, 16), dp(act, 6));
        cancelBtn.setFocusable(true);
        cancelBtn.setClickable(true);
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        btnRow.addView(cancelBtn);

        TextView okBtn = makeBtn(act, "✅ 确定使用此目录", Color.parseColor("#1E88E5"), 14);
        okBtn.setOnClickListener(v -> {
            globalSaveDir = curPathHolder[0];
            callback.onSelected(globalSaveDir);
            dialog.dismiss();
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(-2, -2);
        okLp.leftMargin = dp(act, 10);
        btnRow.addView(okBtn, okLp);

        root.addView(btnRow);
        dialog.setContentView(root);
        if (dialog.getWindow() != null) dialog.getWindow().setLayout((int) (screenW * 0.85f), -2);

        refreshList[0].run();
        dialog.show();
    }

    // ============================================================
    // 占位
    // ============================================================
    public static View buildExtractPage(final Activity activity, final String targetSiteKey) {
        View v = new View(activity);
        v.setVisibility(View.GONE);
        return v;
    }

    public static View buildListPage(final Activity activity, final String targetSiteKey) {
        View v = new View(activity);
        v.setVisibility(View.GONE);
        return v;
    }

    // ============================================================
    // Page 1: 分类爬取
    // ============================================================
    public static View buildCrawlPage(final Activity activity, final String targetSiteKey) {
        LinearLayout page1 = new LinearLayout(activity);
        page1.setOrientation(LinearLayout.VERTICAL);
        page1.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));

        ScrollView rootScroll = new ScrollView(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        rootScroll.addView(content);
        page1.addView(rootScroll);

        // 目标分类
        LinearLayout typeRow = new LinearLayout(activity);
        typeRow.setOrientation(LinearLayout.HORIZONTAL);
        typeRow.setGravity(Gravity.CENTER_VERTICAL);
        typeRow.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        typeRow.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));

        TextView typeLabel = new TextView(activity);
        typeLabel.setText("目标分类:");
        typeLabel.setTextColor(Color.WHITE);
        typeLabel.setTextSize(13);
        typeRow.addView(typeLabel);

        final Spinner typeSpinner = new Spinner(activity);
        LinearLayout.LayoutParams spinnerLp = new LinearLayout.LayoutParams(0, -2, 1);
        spinnerLp.leftMargin = dp(activity, 8);
        typeRow.addView(typeSpinner, spinnerLp);

        TextView refreshCateBtn = makeBtn(activity, "🔄", Color.argb(80, 0, 180, 120), 8);
        refreshCateBtn.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(-2, -2);
        refLp.leftMargin = dp(activity, 6);
        typeRow.addView(refreshCateBtn, refLp);
        content.addView(typeRow);

        globalSpinnerAdapter = new ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item) {
            @Override public View getView(int pos, View cv, ViewGroup p) {
                View v = super.getView(pos, cv, p);
                if (v instanceof TextView) { ((TextView) v).setTextColor(Color.WHITE); ((TextView) v).setTextSize(13); }
                return v;
            }
            @Override public View getDropDownView(int pos, View cv, ViewGroup p) {
                View v = super.getDropDownView(pos, cv, p);
                v.setBackgroundColor(Color.parseColor("#1A2644"));
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(Color.WHITE);
                    ((TextView) v).setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
                }
                return v;
            }
        };
        globalSpinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        typeSpinner.setAdapter(globalSpinnerAdapter);

        if (!globalClassDataList.isEmpty()) {
            List<String> typeNames = new ArrayList<>();
            for (ClassData cd : globalClassDataList) typeNames.add(cd.name + " [" + cd.id + "]");
            globalSpinnerAdapter.addAll(typeNames);
            globalSpinnerAdapter.notifyDataSetChanged();
        }

        // 页码范围
        LinearLayout pageRangeRow = new LinearLayout(activity);
        pageRangeRow.setOrientation(LinearLayout.HORIZONTAL);
        pageRangeRow.setGravity(Gravity.CENTER_VERTICAL);
        pageRangeRow.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        pageRangeRow.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.topMargin = dp(activity, 6);
        content.addView(pageRangeRow, rowLp);

        TextView startLabel = new TextView(activity);
        startLabel.setText("从");
        startLabel.setTextColor(Color.WHITE);
        startLabel.setTextSize(13);
        pageRangeRow.addView(startLabel);

        final EditText startPageInput = createNumInput(activity, "1");
        pageRangeRow.addView(startPageInput);

        TextView endLabel = new TextView(activity);
        endLabel.setText("页 到");
        endLabel.setTextColor(Color.WHITE);
        endLabel.setTextSize(13);
        endLabel.setPadding(dp(activity, 6), 0, 0, 0);
        pageRangeRow.addView(endLabel);

        final EditText endPageInput = createNumInput(activity, "10");
        pageRangeRow.addView(endPageInput);

        TextView pageUnit = new TextView(activity);
        pageUnit.setText("页");
        pageUnit.setTextColor(Color.WHITE);
        pageUnit.setTextSize(13);
        pageUnit.setPadding(dp(activity, 4), 0, 0, 0);
        pageRangeRow.addView(pageUnit);

        // 保存目录
        LinearLayout dirRow = new LinearLayout(activity);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        dirRow.setGravity(Gravity.CENTER_VERTICAL);
        dirRow.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        dirRow.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        LinearLayout.LayoutParams dirRowLp = new LinearLayout.LayoutParams(-1, -2);
        dirRowLp.topMargin = dp(activity, 6);
        content.addView(dirRow, dirRowLp);

        TextView dirLabel = new TextView(activity);
        dirLabel.setText("保存目录:");
        dirLabel.setTextColor(Color.WHITE);
        dirLabel.setTextSize(13);
        dirRow.addView(dirLabel);

        final TextView dirPathDisplay = new TextView(activity);
        dirPathDisplay.setText(globalSaveDir);
        dirPathDisplay.setTextColor(Color.parseColor("#40FFB0"));
        dirPathDisplay.setTextSize(12);
        dirPathDisplay.setSingleLine(true);
        dirPathDisplay.setEllipsize(TextUtils.TruncateAt.START);
        LinearLayout.LayoutParams pathLp = new LinearLayout.LayoutParams(0, -2, 1);
        pathLp.leftMargin = dp(activity, 8);
        dirRow.addView(dirPathDisplay, pathLp);

        TextView selectDirBtn = makeBtn(activity, "📁 选择目录", Color.argb(100, 30, 136, 229), 12);
        selectDirBtn.setOnClickListener(v -> showFolderChooserDialog(activity, selectedPath -> dirPathDisplay.setText(selectedPath)));
        dirRow.addView(selectDirBtn);

        // 文件名
        LinearLayout fileRow = new LinearLayout(activity);
        fileRow.setOrientation(LinearLayout.HORIZONTAL);
        fileRow.setGravity(Gravity.CENTER_VERTICAL);
        fileRow.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        fileRow.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        LinearLayout.LayoutParams fileRowLp = new LinearLayout.LayoutParams(-1, -2);
        fileRowLp.topMargin = dp(activity, 6);
        content.addView(fileRow, fileRowLp);

        TextView fileLabel = new TextView(activity);
        fileLabel.setText("文件名:");
        fileLabel.setTextColor(Color.WHITE);
        fileLabel.setTextSize(13);
        fileRow.addView(fileLabel);

        final EditText fileNameInput = new EditText(activity);
        fileNameInput.setHint("不填则按分类自动命名");
        fileNameInput.setHintTextColor(Color.argb(120, 200, 220, 255));
        fileNameInput.setTextColor(Color.WHITE);
        fileNameInput.setTextSize(12);
        fileNameInput.setSingleLine(true);
        fileNameInput.setBackground(makeRoundBg(dp(activity, 8), Color.argb(60, 40, 70, 130), dp(activity, 1), Color.argb(120, 90, 150, 220)));
        fileNameInput.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        LinearLayout.LayoutParams fileInputLp = new LinearLayout.LayoutParams(0, -2, 1);
        fileInputLp.leftMargin = dp(activity, 8);
        fileRow.addView(fileNameInput, fileInputLp);

        TextView txtExt = new TextView(activity);
        txtExt.setText(".m3u");
        txtExt.setTextColor(Color.parseColor("#40FFB0"));
        txtExt.setTextSize(13);
        txtExt.setPadding(dp(activity, 4), 0, 0, 0);
        fileRow.addView(txtExt);

        // 按钮行
        LinearLayout ctrlRow = new LinearLayout(activity);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ctrlRowLp = new LinearLayout.LayoutParams(-1, -2);
        ctrlRowLp.topMargin = dp(activity, 10);
        content.addView(ctrlRow, ctrlRowLp);

        final TextView startCrawlBtn = makeBtn(activity, isCrawling ? "⏹️ 停止爬取" : "▶ 开始爬取",
                isCrawling ? Color.parseColor("#E53935") : Color.parseColor("#1E88E5"), 16);
        ctrlRow.addView(startCrawlBtn);

        final TextView p1StatusInfo = new TextView(activity);
        p1StatusInfo.setTextColor(Color.argb(230, 200, 220, 255));
        p1StatusInfo.setTextSize(12);
        p1StatusInfo.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));
        p1StatusInfo.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(80, 100, 160, 240)));
        LinearLayout.LayoutParams p1StatusLp = new LinearLayout.LayoutParams(-1, -2);
        p1StatusLp.topMargin = dp(activity, 8);
        p1StatusInfo.setText("就绪。选择下拉框分类后即可爬取。");
        content.addView(p1StatusInfo, p1StatusLp);

        final Runnable loadCategoriesAction = () -> {
            final String siteKey = getEffectiveSiteKey(targetSiteKey);
            p1StatusInfo.setText("正在加载站点 [" + siteKey + "] 的分类...");
            fetchClassesAsync(siteKey, (dataList, dbg) -> {
                globalClassDataList.clear();
                globalClassDataList.addAll(dataList);
                if (globalSpinnerAdapter != null) {
                    List<String> typeNames = new ArrayList<>();
                    for (ClassData cd : dataList) typeNames.add(cd.name + " [" + cd.id + "]");
                    globalSpinnerAdapter.clear();
                    globalSpinnerAdapter.addAll(typeNames);
                    globalSpinnerAdapter.notifyDataSetChanged();
                }
                if (dataList.isEmpty()) {
                    p1StatusInfo.setText("⚠️ 未探测到分类  [debug: " + dbg + "]");
                } else {
                    p1StatusInfo.setText("已加载 " + dataList.size() + " 个分类  [debug: " + dbg + "]");
                }
            });
        };

        refreshCategoriesRunnable = loadCategoriesAction;
        refreshCateBtn.setOnClickListener(v -> loadCategoriesAction.run());
        loadCategoriesAction.run();

        startCrawlBtn.setOnClickListener(v -> {
            if (isCrawling) {
                stopCrawling = true;
                startCrawlBtn.setText("▶ 开始爬取");
                startCrawlBtn.setBackground(makeRoundBg(dp(activity, 16), Color.parseColor("#1E88E5"), 0, 0));
                p1StatusInfo.setText("正在停止中...");
                return;
            }

            final String siteKey = getEffectiveSiteKey(targetSiteKey);

            int selectedPos = typeSpinner.getSelectedItemPosition();
            if (selectedPos < 0 || selectedPos >= globalClassDataList.size()) {
                Toast.makeText(activity, "请在下拉框中选择要爬取的分类！", Toast.LENGTH_SHORT).show();
                return;
            }

            final ClassData selectedClass = globalClassDataList.get(selectedPos);
            final String targetTypeId = selectedClass.id;
            final String targetTypeName = selectedClass.name;

            String startStr = startPageInput.getText().toString().trim();
            String endStr = endPageInput.getText().toString().trim();
            if (startStr.isEmpty() || endStr.isEmpty()) return;

            final int startPage = Integer.parseInt(startStr);
            final int endPage = Integer.parseInt(endStr);
            if (startPage > endPage) {
                Toast.makeText(activity, "起始页不能大于结束页", Toast.LENGTH_SHORT).show();
                return;
            }

            String dirPath = dirPathDisplay.getText().toString().trim();
            if (dirPath.isEmpty()) return;
            final File dir = new File(dirPath);
            if (!dir.exists() && !dir.mkdirs()) {
                Toast.makeText(activity, "创建目录失败，请检查写入权限", Toast.LENGTH_SHORT).show();
                return;
            }

            String fileName = fileNameInput.getText().toString().trim();
            if (fileName.isEmpty()) fileName = targetTypeName + "_爬取";
            final String fullFileName = fileName + ".m3u";

            isCrawling = true;
            stopCrawling = false;
            startCrawlBtn.setText("⏹️ 停止爬取");
            startCrawlBtn.setBackground(makeRoundBg(dp(activity, 16), Color.parseColor("#E53935"), 0, 0));

            new Thread(() -> {
                try {
                    mainHandler.post(() -> p1StatusInfo.setText("开始获取分类 [" + targetTypeName + "] 数据..."));

                    boolean isPlMode = targetTypeId.toUpperCase().contains("PL")
                            || targetTypeName.toUpperCase().contains("PL");

                    if (isPlMode) {
                        mainHandler.post(() -> p1StatusInfo.setText("⚡ 启动 PL 播单多梯队扫荡..."));

                        String basePlKey = targetTypeId;
                        if (!basePlKey.toUpperCase().startsWith("PL")) {
                            basePlKey = "PL" + targetTypeName.replace("PL", "").trim();
                        }

                        List<VodItem> allPlItems = new ArrayList<>();
                        Set<String> seenPlIds = new HashSet<>();

                        for (int page = startPage; page <= endPage && !stopCrawling; page++) {
                            final int curPage = page;
                            final String realPlQuery = getFissionKeywordByPage(basePlKey, curPage);
                            mainHandler.post(() -> p1StatusInfo.setText("正在执行第 " + curPage + " / " + endPage + " 梯队: [" + realPlQuery + "] (已搜集 " + allPlItems.size() + " 部)..."));

                            List<VodItem> searchItems = fetchVodItemsFromSearch(siteKey, realPlQuery, "1");
                            if (searchItems != null && !searchItems.isEmpty()) {
                                for (VodItem item : searchItems) {
                                    if (item.id.contains("PL@@@") || item.id.startsWith("PL") || item.id.startsWith("pl")) {
                                        String cleanId = item.id.contains("PL@@@") ? item.id.substring(item.id.indexOf("PL@@@") + 5).trim() : item.id.trim();
                                        if (!seenPlIds.contains(cleanId)) {
                                            seenPlIds.add(cleanId);
                                            allPlItems.add(item);
                                        }
                                    }
                                }
                            }

                            if (curPage == 1) {
                                List<VodItem> catItems = fetchVodItemsFromCategory(siteKey, targetTypeId, "1");
                                if (catItems != null && !catItems.isEmpty()) {
                                    for (VodItem item : catItems) {
                                        if (item.id.contains("PL@@@") || item.id.startsWith("PL") || item.id.startsWith("pl")) {
                                            String cleanId = item.id.contains("PL@@@") ? item.id.substring(item.id.indexOf("PL@@@") + 5).trim() : item.id.trim();
                                            if (!seenPlIds.contains(cleanId)) {
                                                seenPlIds.add(cleanId);
                                                allPlItems.add(item);
                                            }
                                        }
                                    }
                                }
                            }

                            try { Thread.sleep(200); } catch (Exception ignored) {}
                        }

                        if (stopCrawling) {
                            finishCrawl(p1StatusInfo, startCrawlBtn, "⏹️ 用户已中止爬取", activity);
                            return;
                        }

                        File outFile = new File(dir, fullFileName);
                        int savedCount = writeM3UFile(outFile, targetTypeName, allPlItems);
                        finishCrawl(p1StatusInfo, startCrawlBtn, "✅ 爬取成功！全部 " + savedCount + " 部纯正播单已保存至 " + outFile.getAbsolutePath(), activity);
                        return;
                    }

                    List<VodItem> collectedVodList = new ArrayList<>();
                    Set<String> seenIds = new HashSet<>();

                    for (int page = startPage; page <= endPage && !stopCrawling; page++) {
                        final int curPage = page;
                        mainHandler.post(() -> p1StatusInfo.setText("正在获取第 " + curPage + " / " + endPage + " 页 (已搜集 " + collectedVodList.size() + " 条)..."));

                        List<VodItem> pageItems = fetchVodItemsFromCategory(siteKey, targetTypeId, String.valueOf(page));
                        if (pageItems != null && !pageItems.isEmpty()) {
                            for (VodItem item : pageItems) {
                                if (item != null && !TextUtils.isEmpty(item.id)) {
                                    if (!seenIds.contains(item.id)) {
                                        seenIds.add(item.id);
                                        collectedVodList.add(item);
                                    }
                                }
                            }
                        }
                        try { Thread.sleep(200); } catch (Exception ignored) {}
                    }

                    if (stopCrawling) {
                        finishCrawl(p1StatusInfo, startCrawlBtn, "⏹️ 用户已中止爬取", activity);
                        return;
                    }

                    final int totalCollected = collectedVodList.size();
                    if (totalCollected == 0) {
                        finishCrawl(p1StatusInfo, startCrawlBtn, "⚠️ 未抓取到有效数据，请检查该分类内容", activity);
                        return;
                    }

                    if (!collectedVodList.isEmpty()) {
                        String firstId = collectedVodList.get(0).id;
                        if (firstId.contains("PL@@@") || firstId.startsWith("PL") || firstId.startsWith("pl")) {
                            File outFile = new File(dir, fullFileName);
                            int savedCount = writeM3UFile(outFile, targetTypeName, collectedVodList);
                            finishCrawl(p1StatusInfo, startCrawlBtn, "✅ PL播单爬取完成！共导出 " + savedCount + " 部纯正播单至 " + outFile.getAbsolutePath(), activity);
                            return;
                        }
                    }

                    mainHandler.post(() -> p1StatusInfo.setText("共扫描到 " + totalCollected + " 部视频，开始并发解析剧集详情..."));

                    crawlerExecutor = Executors.newFixedThreadPool(THREAD_COUNT);
                    final AtomicInteger completed = new AtomicInteger(0);
                    final AtomicInteger failed = new AtomicInteger(0);
                    final List<VideoDetail> detailsBuffer = new ArrayList<>();

                    for (VodItem item : collectedVodList) {
                        if (stopCrawling) break;
                        crawlerExecutor.submit(() -> {
                            if (stopCrawling) return;
                            VideoDetail detail = fetchVideoDetail(siteKey, item.id);
                            if (detail != null) {
                                synchronized (detailsBuffer) { detailsBuffer.add(detail); }
                            } else {
                                failed.incrementAndGet();
                            }
                            int done = completed.incrementAndGet();
                            if (done % 5 == 0 || done == totalCollected) {
                                mainHandler.post(() -> p1StatusInfo.setText("解析剧集进度: " + done + "/" + totalCollected + " (失败:" + failed.get() + ")"));
                            }
                        });
                    }

                    crawlerExecutor.shutdown();
                    crawlerExecutor.awaitTermination(1, TimeUnit.HOURS);

                    if (stopCrawling) {
                        finishCrawl(p1StatusInfo, startCrawlBtn, "⏹️ 用户已中止爬取", activity);
                        return;
                    }

                    mainHandler.post(() -> p1StatusInfo.setText("正在写入 M3U 播放列表..."));
                    File outFile = new File(dir, fullFileName);
                    writeDetailsToM3U(outFile, siteKey, targetTypeName, detailsBuffer);

                    finishCrawl(p1StatusInfo, startCrawlBtn, "✅ 爬取成功！共导出 " + detailsBuffer.size() + " 部剧集至 " + outFile.getAbsolutePath(), activity);
                } catch (Exception e) {
                    finishCrawl(p1StatusInfo, startCrawlBtn, "❌ 出错: " + e.getMessage(), activity);
                }
            }).start();
        });

        return page1;
    }

    // ============================================================
    // Page 2: 搜索爬取
    // ============================================================
    public static View buildSearchCrawlPage(final Activity activity, final String targetSiteKey) {
        if (!enableSearchCrawl) {
            View empty = new View(activity);
            empty.setVisibility(View.GONE);
            return empty;
        }

        LinearLayout page2 = new LinearLayout(activity);
        page2.setOrientation(LinearLayout.VERTICAL);
        page2.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));

        ScrollView rootScroll = new ScrollView(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        rootScroll.addView(content);
        page2.addView(rootScroll);

        LinearLayout keywordRow = new LinearLayout(activity);
        keywordRow.setOrientation(LinearLayout.HORIZONTAL);
        keywordRow.setGravity(Gravity.CENTER_VERTICAL);
        keywordRow.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        keywordRow.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));

        TextView keywordLabel = new TextView(activity);
        keywordLabel.setText("查询词:");
        keywordLabel.setTextColor(Color.WHITE);
        keywordLabel.setTextSize(13);
        keywordRow.addView(keywordLabel);

        final EditText keywordInput = new EditText(activity);
        keywordInput.setHint("输入关键词(频道请加PD前缀，如: PD华策影视)");
        keywordInput.setHintTextColor(Color.argb(120, 200, 220, 255));
        keywordInput.setTextColor(Color.WHITE);
        keywordInput.setTextSize(12);
        keywordInput.setSingleLine(true);
        keywordInput.setBackground(makeRoundBg(dp(activity, 8), Color.argb(60, 40, 70, 130), dp(activity, 1), Color.argb(120, 90, 150, 220)));
        keywordInput.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        LinearLayout.LayoutParams keywordInputLp = new LinearLayout.LayoutParams(0, -2, 1);
        keywordInputLp.leftMargin = dp(activity, 8);
        keywordRow.addView(keywordInput, keywordInputLp);
        content.addView(keywordRow);

        LinearLayout modeRow = new LinearLayout(activity);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);
        modeRow.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        modeRow.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        LinearLayout.LayoutParams modeRowLp = new LinearLayout.LayoutParams(-1, -2);
        modeRowLp.topMargin = dp(activity, 6);
        content.addView(modeRow, modeRowLp);

        TextView modeLabel = new TextView(activity);
        modeLabel.setText("抓取模式:");
        modeLabel.setTextColor(Color.WHITE);
        modeLabel.setTextSize(13);
        modeRow.addView(modeLabel);

        final Spinner modeSpinner = new Spinner(activity);
        String[] modes = new String[]{
            "🛸 .m3u (PD频道裂变深挖 - 频道词自动裂变+挖空合集)",
            "🚀 .m3u (纯词库裂变 - 全网播单多梯队扫荡)",
            "🎬 .m3u (剧集详情 - 一剧一组，逐集列出+海报)"
        };
        ArrayAdapter<String> modeAdapter = new ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item, modes) {
            @Override public View getView(int pos, View cv, ViewGroup p) {
                View v = super.getView(pos, cv, p);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(Color.parseColor("#40FFB0"));
                    ((TextView) v).setTextSize(13);
                    ((TextView) v).setTypeface(Typeface.DEFAULT_BOLD);
                }
                return v;
            }
            @Override public View getDropDownView(int pos, View cv, ViewGroup p) {
                View v = super.getDropDownView(pos, cv, p);
                v.setBackgroundColor(Color.parseColor("#1A2644"));
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(Color.WHITE);
                    ((TextView) v).setTextSize(13);
                    ((TextView) v).setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12));
                }
                return v;
            }
        };
        modeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        modeSpinner.setAdapter(modeAdapter);
        modeSpinner.setSelection(0);
        LinearLayout.LayoutParams modeSpLp = new LinearLayout.LayoutParams(0, -2, 1);
        modeSpLp.leftMargin = dp(activity, 8);
        modeRow.addView(modeSpinner, modeSpLp);

        LinearLayout pageRangeRow4 = new LinearLayout(activity);
        pageRangeRow4.setOrientation(LinearLayout.HORIZONTAL);
        pageRangeRow4.setGravity(Gravity.CENTER_VERTICAL);
        pageRangeRow4.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        pageRangeRow4.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        LinearLayout.LayoutParams rowLp4 = new LinearLayout.LayoutParams(-1, -2);
        rowLp4.topMargin = dp(activity, 6);
        content.addView(pageRangeRow4, rowLp4);

        TextView startLabel4 = new TextView(activity);
        startLabel4.setText("从");
        startLabel4.setTextColor(Color.WHITE);
        startLabel4.setTextSize(13);
        pageRangeRow4.addView(startLabel4);

        final EditText startPageInput4 = createNumInput(activity, "1");
        pageRangeRow4.addView(startPageInput4);

        TextView endLabel4 = new TextView(activity);
        endLabel4.setText("页 到");
        endLabel4.setTextColor(Color.WHITE);
        endLabel4.setTextSize(13);
        endLabel4.setPadding(dp(activity, 6), 0, 0, 0);
        pageRangeRow4.addView(endLabel4);

        final EditText endPageInput4 = createNumInput(activity, "10");
        pageRangeRow4.addView(endPageInput4);

        TextView pageUnit4 = new TextView(activity);
        pageUnit4.setText("页");
        pageUnit4.setTextColor(Color.WHITE);
        pageUnit4.setTextSize(13);
        pageUnit4.setPadding(dp(activity, 4), 0, 0, 0);
        pageRangeRow4.addView(pageUnit4);

        LinearLayout dirRow4 = new LinearLayout(activity);
        dirRow4.setOrientation(LinearLayout.HORIZONTAL);
        dirRow4.setGravity(Gravity.CENTER_VERTICAL);
        dirRow4.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        dirRow4.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        LinearLayout.LayoutParams dirRowLp4 = new LinearLayout.LayoutParams(-1, -2);
        dirRowLp4.topMargin = dp(activity, 6);
        content.addView(dirRow4, dirRowLp4);

        TextView dirLabel4 = new TextView(activity);
        dirLabel4.setText("保存目录:");
        dirLabel4.setTextColor(Color.WHITE);
        dirLabel4.setTextSize(13);
        dirRow4.addView(dirLabel4);

        final TextView dirPathDisplay4 = new TextView(activity);
        dirPathDisplay4.setText(globalSaveDir);
        dirPathDisplay4.setTextColor(Color.parseColor("#40FFB0"));
        dirPathDisplay4.setTextSize(12);
        dirPathDisplay4.setSingleLine(true);
        dirPathDisplay4.setEllipsize(TextUtils.TruncateAt.START);
        LinearLayout.LayoutParams pathLp4 = new LinearLayout.LayoutParams(0, -2, 1);
        pathLp4.leftMargin = dp(activity, 8);
        dirRow4.addView(dirPathDisplay4, pathLp4);

        TextView selectDirBtn4 = makeBtn(activity, "📁 选择目录", Color.argb(100, 30, 136, 229), 12);
        selectDirBtn4.setOnClickListener(v -> showFolderChooserDialog(activity, selectedPath -> dirPathDisplay4.setText(selectedPath)));
        dirRow4.addView(selectDirBtn4);

        LinearLayout fileRow4 = new LinearLayout(activity);
        fileRow4.setOrientation(LinearLayout.HORIZONTAL);
        fileRow4.setGravity(Gravity.CENTER_VERTICAL);
        fileRow4.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(100, 100, 160, 240)));
        fileRow4.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        LinearLayout.LayoutParams fileRowLp4 = new LinearLayout.LayoutParams(-1, -2);
        fileRowLp4.topMargin = dp(activity, 6);
        content.addView(fileRow4, fileRowLp4);

        TextView fileLabel4 = new TextView(activity);
        fileLabel4.setText("文件名:");
        fileLabel4.setTextColor(Color.WHITE);
        fileLabel4.setTextSize(13);
        fileRow4.addView(fileLabel4);

        final EditText fileNameInput4 = new EditText(activity);
        fileNameInput4.setHint("不填则按关键词/频道自动命名");
        fileNameInput4.setHintTextColor(Color.argb(120, 200, 220, 255));
        fileNameInput4.setTextColor(Color.WHITE);
        fileNameInput4.setTextSize(12);
        fileNameInput4.setSingleLine(true);
        fileNameInput4.setBackground(makeRoundBg(dp(activity, 8), Color.argb(60, 40, 70, 130), dp(activity, 1), Color.argb(120, 90, 150, 220)));
        fileNameInput4.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        LinearLayout.LayoutParams fileInputLp4 = new LinearLayout.LayoutParams(0, -2, 1);
        fileInputLp4.leftMargin = dp(activity, 8);
        fileRow4.addView(fileNameInput4, fileInputLp4);

        final TextView extPreviewTv = new TextView(activity);
        extPreviewTv.setText(".m3u");
        extPreviewTv.setTextColor(Color.parseColor("#40FFB0"));
        extPreviewTv.setTextSize(13);
        extPreviewTv.setPadding(dp(activity, 6), 0, 0, 0);
        fileRow4.addView(extPreviewTv);

        LinearLayout ctrlRow4 = new LinearLayout(activity);
        ctrlRow4.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow4.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ctrlRowLp4 = new LinearLayout.LayoutParams(-1, -2);
        ctrlRowLp4.topMargin = dp(activity, 10);
        content.addView(ctrlRow4, ctrlRowLp4);

        final TextView startCrawlBtn4 = makeBtn(activity, isCrawling ? "⏹️ 停止搜索爬取" : "▶ 开始搜索爬取",
                isCrawling ? Color.parseColor("#E53935") : Color.parseColor("#1E88E5"), 16);
        ctrlRow4.addView(startCrawlBtn4);

        final TextView p4StatusInfo = new TextView(activity);
        p4StatusInfo.setTextColor(Color.argb(230, 200, 220, 255));
        p4StatusInfo.setTextSize(12);
        p4StatusInfo.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));
        p4StatusInfo.setBackground(makeRoundBg(dp(activity, 10), Color.argb(60, 20, 35, 70), dp(activity, 1), Color.argb(80, 100, 160, 240)));
        LinearLayout.LayoutParams p4StatusLp = new LinearLayout.LayoutParams(-1, -2);
        p4StatusLp.topMargin = dp(activity, 8);
        p4StatusInfo.setText("就绪。输入 [PD+频道名] 可全自动挖空该频道全部播单。");
        content.addView(p4StatusInfo, p4StatusLp);

        startCrawlBtn4.setOnClickListener(v -> {
            if (isCrawling) {
                stopCrawling = true;
                startCrawlBtn4.setText("▶ 开始搜索爬取");
                startCrawlBtn4.setBackground(makeRoundBg(dp(activity, 16), Color.parseColor("#1E88E5"), 0, 0));
                p4StatusInfo.setText("正在停止中...");
                return;
            }

            final String siteKey = getEffectiveSiteKey(targetSiteKey);

            final String rawKeyword = keywordInput.getText().toString().trim();
            if (rawKeyword.isEmpty()) {
                Toast.makeText(activity, "请输入查询词", Toast.LENGTH_SHORT).show();
                return;
            }

            String dirPath = dirPathDisplay4.getText().toString().trim();
            if (dirPath.isEmpty()) return;
            final File dir = new File(dirPath);
            if (!dir.exists() && !dir.mkdirs()) {
                Toast.makeText(activity, "创建目录失败，请检查写入权限", Toast.LENGTH_SHORT).show();
                return;
            }

            isCrawling = true;
            stopCrawling = false;
            startCrawlBtn4.setText("⏹️ 停止搜索爬取");
            startCrawlBtn4.setBackground(makeRoundBg(dp(activity, 16), Color.parseColor("#E53935"), 0, 0));

            new Thread(() -> {
                try {
                    if (rawKeyword.toUpperCase().startsWith("PD")) {
                        String tempChKeyword = rawKeyword.substring(2).trim();
                        if (tempChKeyword.startsWith("_")) {
                            tempChKeyword = tempChKeyword.substring(1).trim();
                        }
                        final String targetChKeyword = tempChKeyword;

                        if (targetChKeyword.isEmpty()) {
                            finishCrawl(p4StatusInfo, startCrawlBtn4, "⚠️ 请在PD后输入要抓取的频道名称", activity);
                            return;
                        }

                        mainHandler.post(() -> p4StatusInfo.setText("🎯 命中PD直通通道！正在搜索匹配频道: [" + targetChKeyword + "]..."));

                        List<VodItem> chSearchList = fetchVodItemsFromSearch(siteKey, "PD" + targetChKeyword, "1");
                        VodItem matchedChannel = null;

                        if (chSearchList != null && !chSearchList.isEmpty()) {
                            for (VodItem item : chSearchList) {
                                if (item.id.startsWith("PD@@@") || item.id.startsWith("UC")) {
                                    if (item.name.toLowerCase().contains(targetChKeyword.toLowerCase())) {
                                        matchedChannel = item;
                                        break;
                                    }
                                    if (matchedChannel == null) matchedChannel = item;
                                }
                            }
                        }

                        if (matchedChannel == null) {
                            finishCrawl(p4StatusInfo, startCrawlBtn4, "❌ 未检索到与 [" + targetChKeyword + "] 相关的频道", activity);
                            return;
                        }

                        final String channelId = matchedChannel.id.replace("PD@@@", "").trim();
                        final String channelName = matchedChannel.name;
                        mainHandler.post(() -> p4StatusInfo.setText("✅ 已锁定频道: [" + channelName + "]，开始全量抓取其所有播单..."));

                        List<VodItem> channelAllPlaylists = new ArrayList<>();
                        Set<String> seenPlIds = new HashSet<>();
                        int plPage = 1;
                        int emptyStreak = 0;
                        final int MAX_SAFETY_PAGE = 200;

                        while (!stopCrawling && plPage <= MAX_SAFETY_PAGE) {
                            final int curPlPage = plPage;
                            final int currentCount = channelAllPlaylists.size();
                            mainHandler.post(() -> p4StatusInfo.setText("正在抓取 [" + channelName + "] 第 " + curPlPage + " 页 (已搜集 " + currentCount + " 部)..."));

                            List<VodItem> pls = fetchVodItemsFromCategory(siteKey, "zp@@@" + channelId, String.valueOf(curPlPage));
                            if (pls == null || pls.isEmpty()) {
                                emptyStreak++;
                                if (emptyStreak >= 2) break;
                            } else {
                                emptyStreak = 0;
                                int addedInPage = 0;
                                for (VodItem pl : pls) {
                                    if (pl.id.contains("PL@@@") || pl.id.startsWith("PL") || pl.id.startsWith("pl")) {
                                        String cleanPlId = pl.id.contains("PL@@@") ? pl.id.substring(pl.id.indexOf("PL@@@") + 5).trim() : pl.id.trim();
                                        if (!seenPlIds.contains(cleanPlId)) {
                                            seenPlIds.add(cleanPlId);
                                            channelAllPlaylists.add(new VodItem(pl.id, channelName + " - " + pl.name, pl.pic, pl.remarks));
                                            addedInPage++;
                                        }
                                    }
                                }
                                if (addedInPage == 0) {
                                    emptyStreak++;
                                    if (emptyStreak >= 2) break;
                                }
                            }
                            plPage++;
                            try { Thread.sleep(120); } catch (Exception ignored) {}
                        }

                        if (stopCrawling) {
                            finishCrawl(p4StatusInfo, startCrawlBtn4, "⏹️ 用户已中止爬取", activity);
                            return;
                        }

                        if (channelAllPlaylists.isEmpty()) {
                            finishCrawl(p4StatusInfo, startCrawlBtn4, "⚠️ 该频道 [" + channelName + "] 无公开播放列表", activity);
                            return;
                        }

                        String customName = fileNameInput4.getText().toString().trim();
                        String finalName = customName.isEmpty() ? (channelName + "_全量播单") : customName;
                        File outFile = new File(dir, finalName + ".m3u");

                        int validCount = writeM3UFile(outFile, channelName, channelAllPlaylists);
                        finishCrawl(p4StatusInfo, startCrawlBtn4, "🎉 抓取成功！频道 [" + channelName + "] 的 " + validCount + " 部播单已全部导出至 " + outFile.getAbsolutePath(), activity);
                        return;
                    }

                    final String cleanKeyword = rawKeyword.trim();

                    String startStr = startPageInput4.getText().toString().trim();
                    String endStr = endPageInput4.getText().toString().trim();
                    if (startStr.isEmpty() || endStr.isEmpty()) return;

                    final int startPage = Integer.parseInt(startStr);
                    final int endPage = Integer.parseInt(endStr);
                    if (startPage > endPage) {
                        finishCrawl(p4StatusInfo, startCrawlBtn4, "⚠️ 起始页不能大于结束页", activity);
                        return;
                    }

                    final int crawlMode = modeSpinner.getSelectedItemPosition();

                    String fileName = fileNameInput4.getText().toString().trim();
                    if (fileName.isEmpty()) {
                        if (crawlMode == 0) fileName = cleanKeyword + "_频道裂变合集";
                        else if (crawlMode == 1) fileName = cleanKeyword + "_全网裂变播单";
                        else fileName = cleanKeyword + "_搜索剧集";
                    }
                    final String fullFileName = fileName + ".m3u";

                    if (crawlMode == 0) {
                        String[] chFissions = new String[]{"", "剧场", "影视", "专区", "大剧院", "经典", "全集", "电视剧", "官方", "精选"};
                        List<VodItem> channelList = new ArrayList<>();

                        for (int page = startPage; page <= endPage && !stopCrawling; page++) {
                            final int curPage = page;
                            String suffix = (curPage - 1 < chFissions.length) ? chFissions[curPage - 1] : ("专区" + (curPage - chFissions.length));
                            final String currentChSearchKey = "PD" + cleanKeyword + suffix;

                            mainHandler.post(() -> p4StatusInfo.setText("正在搜集频道第 " + curPage + " 梯队: [" + currentChSearchKey + "]..."));

                            List<VodItem> items = fetchVodItemsFromSearch(siteKey, currentChSearchKey, "1");
                            if (items != null && !items.isEmpty()) {
                                for (VodItem item : items) {
                                    if (item.id.startsWith("PD@@@") || item.id.startsWith("UC")) {
                                        channelList.add(item);
                                    }
                                }
                            }
                            try { Thread.sleep(200); } catch (Exception ignored) {}
                        }

                        if (stopCrawling) {
                            finishCrawl(p4StatusInfo, startCrawlBtn4, "⏹️ 用户已中止爬取", activity);
                            return;
                        }

                        Map<String, VodItem> uniqueChannels = new LinkedHashMap<>();
                        for (VodItem ch : channelList) {
                            String cleanCId = ch.id.replace("PD@@@", "").trim();
                            if (!uniqueChannels.containsKey(cleanCId)) uniqueChannels.put(cleanCId, ch);
                        }

                        if (uniqueChannels.isEmpty()) {
                            finishCrawl(p4StatusInfo, startCrawlBtn4, "⚠️ 未检索到专区频道", activity);
                            return;
                        }

                        List<VodItem> allPlaylists = new ArrayList<>();
                        int chIdx = 0;
                        for (Map.Entry<String, VodItem> entry : uniqueChannels.entrySet()) {
                            if (stopCrawling) break;
                            chIdx++;
                            final int curChIdx = chIdx;
                            final String cId = entry.getKey();
                            final String cName = entry.getValue().name;

                            int channelFoundCount = 0;
                            int emptyStreak = 0;

                            for (int plPage = 1; plPage <= 30 && !stopCrawling; plPage++) {
                                final int curPlPage = plPage;
                                final int curTotal = channelFoundCount;
                                mainHandler.post(() -> p4StatusInfo.setText("深挖 (" + curChIdx + "/" + uniqueChannels.size() + ") [" + cName + "] 第 " + curPlPage + " 页 (已获 " + curTotal + " 部)..."));

                                List<VodItem> pls = fetchVodItemsFromCategory(siteKey, "zp@@@" + cId, String.valueOf(plPage));
                                if (pls == null || pls.isEmpty()) break;

                                int addedInThisPage = 0;
                                for (VodItem pl : pls) {
                                    if (pl.id.contains("PL@@@") || pl.id.startsWith("PL") || pl.id.startsWith("pl")) {
                                        allPlaylists.add(new VodItem(pl.id, cName + " - " + pl.name, pl.pic, pl.remarks));
                                        addedInThisPage++;
                                        channelFoundCount++;
                                    }
                                }

                                if (addedInThisPage == 0) {
                                    emptyStreak++;
                                    if (emptyStreak >= 2) break;
                                } else {
                                    emptyStreak = 0;
                                }
                                try { Thread.sleep(120); } catch (Exception ignored) {}
                            }
                        }

                        if (stopCrawling) {
                            finishCrawl(p4StatusInfo, startCrawlBtn4, "⏹️ 用户已中止爬取", activity);
                            return;
                        }

                        File outFile = new File(dir, fullFileName);
                        int validCount = writeM3UFile(outFile, cleanKeyword, allPlaylists);
                        finishCrawl(p4StatusInfo, startCrawlBtn4, "✅ PD频道裂变完成！保存 " + validCount + " 部播单至 " + outFile.getAbsolutePath(), activity);
                        return;
                    }

                    if (crawlMode == 1) {
                        List<VodItem> allVodItems = new ArrayList<>();
                        for (int page = startPage; page <= endPage && !stopCrawling; page++) {
                            final int curPage = page;
                            final String realQuery = getFissionKeywordByPage(cleanKeyword, curPage);
                            mainHandler.post(() -> p4StatusInfo.setText("正在裂变抓取第 " + curPage + " 梯队: [" + realQuery + "]..."));

                            List<VodItem> pageItems = fetchVodItemsFromSearch(siteKey, realQuery, "1");
                            if (pageItems != null && !pageItems.isEmpty()) {
                                for (VodItem item : pageItems) {
                                    if (item.id.contains("PL@@@") || item.id.startsWith("PL") || item.id.startsWith("pl")) {
                                        allVodItems.add(item);
                                    }
                                }
                            }
                            try { Thread.sleep(200); } catch (Exception ignored) {}
                        }

                        if (stopCrawling) {
                            finishCrawl(p4StatusInfo, startCrawlBtn4, "⏹️ 用户已中止爬取", activity);
                            return;
                        }

                        File outFile = new File(dir, fullFileName);
                        int savedCount = writeM3UFile(outFile, cleanKeyword, allVodItems);
                        finishCrawl(p4StatusInfo, startCrawlBtn4, "✅ 全网裂变完成！保存 " + savedCount + " 部播单至 " + outFile.getAbsolutePath(), activity);
                        return;
                    }

                    List<VodItem> searchVodList = new ArrayList<>();
                    Set<String> seenSearchIds = new HashSet<>();
                    for (int page = startPage; page <= endPage && !stopCrawling; page++) {
                        final int curPage = page;
                        mainHandler.post(() -> p4StatusInfo.setText("搜索获取第 " + curPage + " 页 (已搜集 " + searchVodList.size() + " 部)..."));
                        List<VodItem> pageItems = fetchVodItemsFromSearch(siteKey, cleanKeyword, String.valueOf(page));
                        if (pageItems == null || pageItems.isEmpty()) break;
                        for (VodItem item : pageItems) {
                            if (!seenSearchIds.contains(item.id)) {
                                seenSearchIds.add(item.id);
                                searchVodList.add(item);
                            }
                        }
                        try { Thread.sleep(150); } catch (Exception ignored) {}
                    }

                    if (stopCrawling) {
                        finishCrawl(p4StatusInfo, startCrawlBtn4, "⏹️ 用户已中止爬取", activity);
                        return;
                    }

                    final int totalVods = searchVodList.size();
                    mainHandler.post(() -> p4StatusInfo.setText("搜索完成共 " + totalVods + " 部，开始并发获取详情..."));

                    crawlerExecutor = Executors.newFixedThreadPool(THREAD_COUNT);
                    final AtomicInteger completed = new AtomicInteger(0);
                    final AtomicInteger failed = new AtomicInteger(0);
                    final List<VideoDetail> detailsBuffer = new ArrayList<>();

                    for (VodItem item : searchVodList) {
                        if (stopCrawling) break;
                        crawlerExecutor.submit(() -> {
                            if (stopCrawling) return;
                            VideoDetail detail = fetchVideoDetail(siteKey, item.id);
                            if (detail != null) {
                                synchronized (detailsBuffer) { detailsBuffer.add(detail); }
                            } else {
                                failed.incrementAndGet();
                            }
                            int done = completed.incrementAndGet();
                            if (done % 5 == 0 || done == totalVods) {
                                mainHandler.post(() -> p4StatusInfo.setText("进度: " + done + "/" + totalVods + " (失败:" + failed.get() + ")"));
                            }
                        });
                    }

                    crawlerExecutor.shutdown();
                    crawlerExecutor.awaitTermination(1, TimeUnit.HOURS);

                    if (stopCrawling) {
                        finishCrawl(p4StatusInfo, startCrawlBtn4, "⏹️ 用户已中止爬取", activity);
                        return;
                    }

                    File outFile = new File(dir, fullFileName);
                    writeDetailsToM3U(outFile, siteKey, "搜索-" + cleanKeyword, detailsBuffer);
                    finishCrawl(p4StatusInfo, startCrawlBtn4, "✅ M3U剧集爬取完成！共保存 " + detailsBuffer.size() + " 部视频至 " + outFile.getAbsolutePath(), activity);

                } catch (Exception e) {
                    finishCrawl(p4StatusInfo, startCrawlBtn4, "❌ 出错: " + e.getMessage(), activity);
                }
            }).start();
        });

        return page2;
    }

    private static void finishCrawl(final TextView statusView, final TextView btn, final String msg, final Activity activity) {
        isCrawling = false;
        stopCrawling = false;
        mainHandler.post(() -> {
            if (statusView != null) statusView.setText(msg);
            if (btn != null) {
                btn.setText(btn.getText().toString().contains("搜索") ? "▶ 开始搜索爬取" : "▶ 开始爬取");
                btn.setBackground(makeRoundBg(dp(activity, 16), Color.parseColor("#1E88E5"), 0, 0));
            }
        });
    }

    // ============================================================
    // M3U 写入
    // ============================================================
    private static int writeM3UFile(File outFile, String groupName, List<VodItem> items) throws Exception {
        BufferedWriter writer = new BufferedWriter(new FileWriter(outFile, false));
        writer.write("#EXTM3U\n");

        Set<String> seenPlIds = new HashSet<>();
        int validPlaylistCount = 0;

        for (VodItem item : items) {
            String rawId = item.id;
            if (rawId == null) continue;
            if (!rawId.contains("PL@@@") && !rawId.startsWith("PL") && !rawId.startsWith("pl")) continue;

            String plId = rawId;
            if (rawId.contains("PL@@@")) {
                plId = rawId.substring(rawId.indexOf("PL@@@") + 5).trim();
            } else {
                plId = rawId.trim();
            }

            if (TextUtils.isEmpty(plId)) continue;
            if (seenPlIds.contains(plId)) continue;
            seenPlIds.add(plId);

            String playUrl = "https://www.youtube.com/playlist?list=" + plId;
            String groupTitle = (item.name == null ? groupName : item.name).replace("\"", "'");
            String channelTitle = !TextUtils.isEmpty(item.remarks) ? item.remarks : groupTitle;
            String logo = item.pic == null ? "" : item.pic;

            writer.write("#EXTINF:-1 tvg-logo=\"" + logo + "\" group-title=\"" + groupTitle + "\"," + channelTitle + "\n");
            writer.write(playUrl + "\n");

            validPlaylistCount++;
        }

        writer.flush();
        writer.close();
        return validPlaylistCount;
    }

    private static void writeDetailsToM3U(File outFile, String siteName, String categoryName, List<VideoDetail> detailsBuffer) throws Exception {
        BufferedWriter writer = new BufferedWriter(new FileWriter(outFile, false));
        writer.write("#EXTM3U\n");

        for (VideoDetail detail : detailsBuffer) {
            if (detail == null || TextUtils.isEmpty(detail.playUrl)) continue;

            String pic = TextUtils.isEmpty(detail.pic) ? "" : detail.pic;
            String realDramaName = TextUtils.isEmpty(detail.name) ? "未知剧集" : detail.name.replace("\"", "'").trim();

            if (detail.playUrl.contains("#")) {
                String groupTitle = realDramaName;
                String[] episodes = detail.playUrl.split("#");
                for (int i = 0; i < episodes.length; i++) {
                    String ep = episodes[i].trim();
                    if (ep.isEmpty()) continue;
                    String epTitle;
                    String epUrl;
                    if (ep.contains("$")) {
                        String[] parts = ep.split("\\$", 2);
                        epTitle = parts[0].trim();
                        epUrl = parts[1].trim();
                    } else {
                        epTitle = "第" + (i + 1) + "集";
                        epUrl = ep;
                    }
                    if (epTitle.isEmpty()) epTitle = "第" + (i + 1) + "集";
                    // 移植版：分集地址不是直链（解析型源给的是分集 id）时，
                    // 调 playerContent 解析成真正的播放地址再写进 m3u；
                    // 解析失败就保留原值（至少不断爬取）。
                    epUrl = resolveEpUrl(detail.flag, epUrl);

                    writer.write("#EXTINF:-1 tvg-logo=\"" + pic + "\" group-title=\"" + groupTitle + "\"," + epTitle + "\n");
                    writer.write(epUrl + "\n");
                }
            } else {
                String groupTitle = realDramaName;
                String epTitle = realDramaName;
                String url = extractUrlWithoutPrefix(detail.playUrl).trim();
                url = resolveEpUrl(detail.flag, url);

                writer.write("#EXTINF:-1 tvg-logo=\"" + pic + "\" group-title=\"" + groupTitle + "\"," + epTitle + "\n");
                writer.write(url + "\n");
            }
        }

        writer.flush();
        writer.close();
    }

    // ============================================================
    // 数据获取（host 优先 + 内容判空兜底）
    // ============================================================
    private interface ClassesCallback {
        void onResult(List<ClassData> data, String debug);
    }

    private static void fetchClassesAsync(String siteKey, ClassesCallback callback) {
        new Thread(() -> {
            List<ClassData> result = new ArrayList<>();
            JSONArray arr = null;
            StringBuilder dbg = new StringBuilder();

            // ① host
            if (sHost == null) {
                dbg.append("sHost=null;");
            } else {
                try {
                    String j = sHost.fcHome();
                    dbg.append("host=").append(j == null ? "null" : j.length() + "b").append(";");
                    arr = tryGetClassArray(j);
                    if (arr == null) dbg.append("host无class;");
                } catch (Throwable t) {
                    dbg.append("host异常:").append(t.getMessage()).append(";");
                }
            }

            // 移植版：sojar 的 ② Dybj spider / ③ Dybj 网关兜底已删，只走宿主。
            if (arr != null) {
                try {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject cls = arr.getJSONObject(i);
                        result.add(new ClassData(cls.optString("type_id"), cls.optString("type_name")));
                    }
                } catch (Throwable ignored) {}
            }

            Map<String, ClassData> unique = new LinkedHashMap<>();
            for (ClassData cd : result) if (!unique.containsKey(cd.id)) unique.put(cd.id, cd);
            final List<ClassData> deduped = new ArrayList<>(unique.values());
            final String dbgStr = dbg.toString();
            mainHandler.post(() -> callback.onResult(deduped, dbgStr));
        }).start();
    }

    private static String fetchSinglePage(String siteKey, String typeId, String page) {
        // ① host（移植版：sojar 的 ② Dybj spider / ③ Dybj 网关兜底已删）
        if (sHost != null) {
            try {
                String j = sHost.fcCategory(typeId, page);
                if (tryGetListArray(j) != null) return j;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static List<VodItem> fetchVodItemsFromCategory(String siteKey, String typeId, String page) {
        List<VodItem> items = new ArrayList<>();
        try {
            String json = fetchSinglePage(siteKey, typeId, page);
            if (json == null) return items;
            JSONArray list = tryGetListArray(json);
            if (list == null) return items;
            for (int i = 0; i < list.length(); i++) {
                JSONObject obj = list.getJSONObject(i);
                String id = obj.optString("vod_id");
                if (id.isEmpty()) id = obj.optString("id");
                String name = obj.optString("vod_name");
                if (name.isEmpty()) name = obj.optString("name");
                String pic = obj.optString("vod_pic");
                if (pic.isEmpty()) pic = obj.optString("pic");
                String remarks = obj.optString("vod_remarks");
                if (remarks.isEmpty()) remarks = obj.optString("remarks");
                if (!id.isEmpty()) items.add(new VodItem(id, name, pic, remarks));
            }
        } catch (Throwable ignored) {}
        return items;
    }

    private static List<VodItem> fetchVodItemsFromSearch(String siteKey, String keyword, String page) {
        List<VodItem> items = new ArrayList<>();
        JSONArray list = null;

        // ① host（移植版：sojar 的 ② Dybj spider / ③ Dybj 网关兜底已删）
        if (sHost != null) {
            try {
                int pg = 1;
                try { pg = Integer.parseInt(page); } catch (Throwable ignored) {}
                String j = (pg <= 1) ? sHost.fcSearch(keyword) : sHost.fcSearchPage(keyword, pg);
                list = tryGetListArray(j);
            } catch (Throwable ignored) {}
        }

        if (list != null) {
            try {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject obj = list.getJSONObject(i);
                    String id = obj.optString("vod_id");
                    if (id.isEmpty()) id = obj.optString("id");
                    String name = obj.optString("vod_name");
                    if (name.isEmpty()) name = obj.optString("name");
                    String pic = obj.optString("vod_pic");
                    if (pic.isEmpty()) pic = obj.optString("pic");
                    String remarks = obj.optString("vod_remarks");
                    if (remarks.isEmpty()) remarks = obj.optString("remarks");
                    if (!id.isEmpty()) items.add(new VodItem(id, name, pic, remarks));
                }
            } catch (Throwable ignored) {}
        }
        return items;
    }

    private static VideoDetail fetchVideoDetail(String siteKey, String vodId) {
        JSONObject detail = null;

        // ① host（移植版：sojar 的 ② Dybj spider / ③ Dybj 网关兜底已删）
        if (sHost != null) {
            try {
                String j = sHost.fcDetail(vodId);
                detail = tryGetDetailObj(j);
            } catch (Throwable ignored) {}
        }

        if (detail != null) {
            try {
                String name = detail.optString("vod_name");
                if (name.isEmpty()) name = detail.optString("name");
                String rawPlayUrl = detail.optString("vod_play_url");
                if (rawPlayUrl.isEmpty()) rawPlayUrl = detail.optString("play_url");
                String pic = detail.optString("vod_pic");
                if (pic.isEmpty()) pic = detail.optString("pic");
                if (name != null && rawPlayUrl != null && !rawPlayUrl.isEmpty()) {
                    return new VideoDetail(name, selectBestPlayUrl(rawPlayUrl),
                            pic, selectBestPlayFlag(detail, rawPlayUrl));
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    // 移植版：取选中那路播放源对应的线路名（vod_play_from 里和 vod_play_url
    // 按 $$$ 一一对应），写 m3u 时非直链的分集就用它去调 playerContent 解析。
    // 拿不到就返回 ""，解析时用空线路名。
    private static String selectBestPlayFlag(JSONObject detail, String rawPlayUrl) {
        try {
            String playFrom = detail.optString("vod_play_from");
            if (playFrom.isEmpty()) playFrom = detail.optString("play_from");
            if (playFrom.isEmpty()) return "";
            String[] sources = rawPlayUrl.split("\\$\\$\\$");
            String[] flags = playFrom.split("\\$\\$\\$");
            if (sources.length <= 1) return flags.length > 0 ? flags[0].trim() : "";
            int best = 0;
            for (int i = 0; i < sources.length; i++) {
                if (sources[i].contains(".m3u8")) { best = i; break; }
            }
            return best < flags.length ? flags[best].trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String selectBestPlayUrl(String rawPlayUrl) {
        if (rawPlayUrl == null || rawPlayUrl.isEmpty()) return rawPlayUrl;
        String[] sources = rawPlayUrl.split("\\$\\$\\$");
        if (sources.length == 1) return rawPlayUrl;
        for (String src : sources) {
            if (src.contains(".m3u8")) return src;
        }
        return sources[0];
    }

    private static String extractUrlWithoutPrefix(String playUrl) {
        if (playUrl.contains("$")) {
            String[] parts = playUrl.split("\\$", 2);
            if (parts.length == 2) return parts[1];
        }
        return playUrl;
    }

    // 移植版：分集地址已经是直链（http 开头）就直接用；否则是解析型源的
    // 分集 id，调宿主的 playerContent 解析成播放地址。写 m3u 是后台线程，
    // 在这里等网络没问题；解析失败返回原值，不让整部剧断掉。
    private static String resolveEpUrl(String flag, String epUrl) {
        if (epUrl == null || epUrl.isEmpty()) return epUrl;
        String u = epUrl.trim();
        if (u.startsWith("http://") || u.startsWith("https://")) return u;
        if (sHost == null) return epUrl;
        try {
            String resolved = sHost.fcPlayUrl(flag == null ? "" : flag, u);
            if (resolved != null && !resolved.trim().isEmpty()) return resolved.trim();
        } catch (Throwable ignored) {}
        return epUrl;
    }

    // ============================================================
    // 实体类
    // ============================================================
    public static class ClassData {
        public String id, name;
        public ClassData(String i, String n) { id = i; name = n; }
    }

    private static class VideoDetail {
        String name;
        String playUrl;
        String pic;
        String flag; // 播放线路名（vod_play_from 里选中那路），供写 m3u 解析分集用
        VideoDetail(String n, String p, String pic) {
            this(n, p, pic, "");
        }
        VideoDetail(String n, String p, String pic, String flag) {
            this.name = n;
            this.playUrl = p;
            this.pic = pic;
            this.flag = flag == null ? "" : flag;
        }
    }

    public static class VodItem {
        public String id, name, pic, remarks;
        public VodItem(String i, String n, String p, String r) { id = i; name = n; pic = p; remarks = r; }
    }
}