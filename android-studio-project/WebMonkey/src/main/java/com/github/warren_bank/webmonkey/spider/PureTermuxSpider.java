package com.github.warren_bank.webmonkey.spider;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public class PureTermuxSpider extends Spider {
    public static PureTermuxSpider sInstance;
    private Context mContext;
    private Handler uiHandler = new Handler(Looper.getMainLooper());
    private static boolean isDialogShowing = false;
    private Dialog currentMainDialog;

    private static final String TTYD_URL = "http://127.0.0.1:7681";
    private WebView terminalWebView;
    private int terminalFontSize = 20;

    private Class<?> pythonClass;
    private Object pythonInstance;
    private Method getModuleMethod;
    private Class<?> pyObjectClass;
    private Method callAttrMethod;
    private boolean isPythonReady = false;

    private static class TermSession {
        Map<String, Object> data;
        ScrollView scrollView;
        TextView consoleView;
        TextView tabButton;

        TermSession(Map<String, Object> map) { this.data = map; }
        String getName() { return (String) data.get("name"); }
        void setName(String n) { data.put("name", n); }
        StringBuffer getLogCache() { return (StringBuffer) data.get("logCache"); }
        void setProcess(Process p) { data.put("process", p); }
    }

    private List<TermSession> sessions = new ArrayList<>();
    private int activeSessionIndex = -1;
    private static List<String> localCmdHistory = new ArrayList<>();

    private FrameLayout localTerminalContainer;
    private LinearLayout localTabContainer;
    private TextView localCmdPreviewText;
    private LinearLayout localConfigGroup;

    private String defaultRootDir = "/storage/emulated/0/lz/py/sy/";
    private String defaultScript = "123TV.py";

    private static class NameValueItem {
        String id, name, extra;
        NameValueItem(String id, String name) { this.id = id; this.name = name; }
        NameValueItem(String id, String name, String extra) { this.id = id; this.name = name; this.extra = extra; }
    }

    private List<NameValueItem> cachedCategories = new ArrayList<>();
    private List<NameValueItem> cachedVods = new ArrayList<>();
    private List<NameValueItem> cachedEpisodes = new ArrayList<>();

    private String currentTypeId = "";
    private String currentVodId = "";
    private String currentPlayUrl = "";
    private String currentSearchWd = "";

    private TextView categoryBtnRef, vodPickerBtnRef, episodePickerBtnRef;
    private EditText pageNumberInputRef, rootDirInputRef, scriptInputRef;

    @Override
    public void init(Context context, String extend) {
        sInstance = this;
        this.mContext = context;
        try { super.init(context, extend); } catch (Exception ignored) {}
        loadLocalHistory(context);
        restoreGlobalSessions();

        try {
            initPythonEnv(context);
            isPythonReady = true;
        } catch (Exception e) {
            isPythonReady = false;
        }

        uiHandler.postDelayed(this::openDialogSafely, 500);
    }

    private String getSingleFolderResult() {
        try {
            JSONObject result = new JSONObject();
            result.put("page", 1);
            result.put("pagecount", 1);
            result.put("limit", 1);
            result.put("total", 1);

            JSONArray list = new JSONArray();
            JSONObject item = new JSONObject();
            item.put("vod_id", "open_termux_panel");
            item.put("vod_name", "⚡ 打开 Termux 超级控制台 (点击唤起)");
            item.put("vod_pic", "https://img.icons8.com/fluent/300/console.png");
            item.put("vod_remarks", "终端 / 脚本 / 托管");
            item.put("vod_tag", "folder");
            list.put(item);

            result.put("list", list);
            return result.toString();
        } catch (Exception e) {
            return "{\"page\":1,\"pagecount\":1,\"limit\":1,\"total\":0,\"list\":[]}";
        }
    }

    @Override
    public String homeContent(boolean filter) {
        openDialogSafely();
        try {
            JSONObject res = new JSONObject();
            JSONArray classes = new JSONArray();
            JSONObject cls = new JSONObject();
            cls.put("type_id", "termux_main");
            cls.put("type_name", "Termux控制台");
            classes.put(cls);
            res.put("class", classes);
            return res.toString();
        } catch (Exception e) {
            return "{\"class\":[{\"type_id\":\"termux_main\",\"type_name\":\"Termux控制台\"}]}";
        }
    }

    @Override
    public String homeVideoContent() {
        return "{\"page\":1,\"pagecount\":0,\"limit\":0,\"total\":0,\"list\":[]}";
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        openDialogSafely();
        return getSingleFolderResult();
    }

    @Override
    public String detailContent(List<String> ids) {
        openDialogSafely();
        try {
            JSONObject res = new JSONObject();
            JSONArray list = new JSONArray();
            JSONObject vod = new JSONObject();
            vod.put("vod_id", "open_termux_panel");
            vod.put("vod_name", "⚡ Termux 超级控制台");
            vod.put("vod_play_from", "控制中心");
            vod.put("vod_play_url", "唤起控制中心$call");
            vod.put("vod_tag", "folder");
            list.put(vod);
            res.put("list", list);
            return res.toString();
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public String searchContent(String key, boolean quick) {
        openDialogSafely();
        return getSingleFolderResult();
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        openDialogSafely();
        return "{\"parse\":0,\"url\":\"\"}";
    }

    // 替代 sojar 的 Init.getActivity()（Init 是 sojar 1191 行的大杂烩，只为
    // 这两个调用不值得搬）：用反射找当前前台 Activity；找不到返回 null。
    private static Activity getCurrentActivity() {
        try {
            Class<?> cls = Class.forName("android.app.ActivityThread");
            Object thread = cls.getMethod("currentActivityThread").invoke(null);
            Field f = cls.getDeclaredField("mActivities");
            f.setAccessible(true);
            Map map = (Map) f.get(thread);
            if (map != null) {
                for (Object obj : map.values()) {
                    Class<?> cls2 = obj.getClass();
                    Field pausedF = cls2.getDeclaredField("paused");
                    pausedF.setAccessible(true);
                    if (!pausedF.getBoolean(obj)) {
                        Field actF = cls2.getDeclaredField("activity");
                        actF.setAccessible(true);
                        Activity a = (Activity) actF.get(obj);
                        if (a != null && !a.isFinishing()) return a;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void openDialogSafely() {
        uiHandler.post(() -> {
            Activity activity = getCurrentActivity();
            if (activity != null && !activity.isFinishing()) {
                if (currentMainDialog != null && currentMainDialog.isShowing()) {
                    return;
                }
                isDialogShowing = true;
                showUnifiedControlDialog(activity);
            }
        });
    }

    @SuppressWarnings("unchecked")
    private void restoreGlobalSessions() {
        Object obj = System.getProperties().get("termux_spider_global_sessions");
        List<Map<String, Object>> globalList;
        if (obj instanceof List) {
            globalList = (List<Map<String, Object>>) obj;
        } else {
            globalList = new ArrayList<>();
            System.getProperties().put("termux_spider_global_sessions", globalList);
        }
        sessions.clear();
        for (Map<String, Object> map : globalList) sessions.add(new TermSession(map));
        Object indexObj = System.getProperties().get("termux_spider_active_index");
        if (indexObj instanceof Integer) activeSessionIndex = (Integer) indexObj;
    }

    private void saveActiveIndex() {
        System.getProperties().put("termux_spider_active_index", activeSessionIndex);
    }

    private void loadLocalHistory(Context context) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences("termux_geek_prefs", Context.MODE_PRIVATE);
        String historyJson = prefs.getString("cmd_history", "[]");
        localCmdHistory.clear();
        try {
            JSONArray arr = new JSONArray(historyJson);
            for (int i = 0; i < arr.length(); i++) localCmdHistory.add(arr.getString(i));
        } catch (Exception ignored) {}
    }

    private void saveLocalHistory(Context context) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences("termux_geek_prefs", Context.MODE_PRIVATE);
        JSONArray arr = new JSONArray();
        for (String cmd : localCmdHistory) arr.put(cmd);
        prefs.edit().putString("cmd_history", arr.toString()).apply();
    }

    private void closeUnifiedDialog() {
        isDialogShowing = false;
        if (terminalWebView != null) {
            terminalWebView.loadUrl("about:blank");
            terminalWebView.destroy();
            terminalWebView = null;
        }
        for (TermSession s : sessions) {
            s.scrollView = null;
            s.consoleView = null;
            s.tabButton = null;
            s.data.remove("updater");
        }
        localTerminalContainer = null;
        localTabContainer = null;
        saveActiveIndex();
        if (currentMainDialog != null && currentMainDialog.isShowing()) {
            currentMainDialog.dismiss();
            currentMainDialog = null;
        }
    }

    private void showUnifiedControlDialog(Activity activity) {
        LinearLayout rootLayout = new LinearLayout(activity);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));

        GradientDrawable cardBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.argb(250, 18, 28, 52), Color.argb(250, 26, 42, 75)});
        cardBg.setCornerRadius(dp(activity, 14));
        cardBg.setStroke(dp(activity, 1), Color.argb(180, 100, 160, 240));
        rootLayout.setBackground(cardBg);

        LinearLayout headerLayout = new LinearLayout(activity);
        headerLayout.setOrientation(LinearLayout.HORIZONTAL);
        headerLayout.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(activity, 8);
        headerLayout.setLayoutParams(headerLp);

        HorizontalScrollView tabScroll = new HorizontalScrollView(activity);
        tabScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabGroup = new LinearLayout(activity);
        tabGroup.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(tabGroup);

        TextView tab1 = createDybjTabHeader(activity, "⚙️ 脚本调试");
        TextView tab2 = createDybjTabHeader(activity, "🚀 服务托管");
        TextView tab3 = createDybjTabHeader(activity, "🖥️ 实时终端");

        tabGroup.addView(tab1);
        tabGroup.addView(tab2);
        tabGroup.addView(tab3);
        headerLayout.addView(tabScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView closeBtn = new TextView(activity);
        closeBtn.setText("✕");
        closeBtn.setTextColor(Color.argb(220, 255, 160, 160));
        closeBtn.setTextSize(18);
        closeBtn.setTypeface(null, Typeface.BOLD);
        closeBtn.setPadding(dp(activity, 10), 0, dp(activity, 4), 0);
        closeBtn.setFocusable(true);
        headerLayout.addView(closeBtn);
        rootLayout.addView(headerLayout);

        FrameLayout contentContainer = new FrameLayout(activity);
        contentContainer.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        LinearLayout view1_geek = buildGeekScriptTabView(activity);
        View view2_services = TermuxServiceDashboard.buildDashboardView(activity);
        LinearLayout view3_ttyd = buildTtydTerminalTabView(activity);

        contentContainer.addView(view1_geek);
        contentContainer.addView(view2_services);
        contentContainer.addView(view3_ttyd);
        rootLayout.addView(contentContainer);

        Runnable updateTabStyle = () -> {
            updateDybjTab(tab1, view1_geek.getVisibility() == View.VISIBLE, activity);
            updateDybjTab(tab2, view2_services.getVisibility() == View.VISIBLE, activity);
            updateDybjTab(tab3, view3_ttyd.getVisibility() == View.VISIBLE, activity);
        };

        view1_geek.setVisibility(View.VISIBLE);
        view2_services.setVisibility(View.GONE);
        view3_ttyd.setVisibility(View.GONE);
        updateTabStyle.run();

        tab1.setOnClickListener(v -> {
            view1_geek.setVisibility(View.VISIBLE);
            view2_services.setVisibility(View.GONE);
            view3_ttyd.setVisibility(View.GONE);
            updateTabStyle.run();
        });

        tab2.setOnClickListener(v -> {
            view1_geek.setVisibility(View.GONE);
            view2_services.setVisibility(View.VISIBLE);
            view3_ttyd.setVisibility(View.GONE);
            updateTabStyle.run();
        });

        tab3.setOnClickListener(v -> {
            view1_geek.setVisibility(View.GONE);
            view2_services.setVisibility(View.GONE);
            view3_ttyd.setVisibility(View.VISIBLE);
            updateTabStyle.run();
            if (terminalWebView != null) terminalWebView.requestFocus();
        });

        currentMainDialog = new Dialog(activity);
        currentMainDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int cardW = (int) (screenW * 0.94f);

        FrameLayout marginWrapper = new FrameLayout(activity);
        FrameLayout.LayoutParams wrapLp = new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        wrapLp.topMargin = dp(activity, 14);
        wrapLp.bottomMargin = dp(activity, 14);
        marginWrapper.addView(rootLayout, wrapLp);

        currentMainDialog.setContentView(marginWrapper, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        currentMainDialog.setCancelable(false);

        if (currentMainDialog.getWindow() != null) {
            currentMainDialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.argb(85, 0, 0, 15)));
            currentMainDialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            currentMainDialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        currentMainDialog.show();

        closeBtn.setOnClickListener(v -> closeUnifiedDialog());
    }

    private TextView createDybjTabHeader(Activity activity, String title) {
        TextView tv = new TextView(activity);
        tv.setText(title);
        tv.setTextSize(13);
        tv.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        tv.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(activity, 6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void updateDybjTab(TextView btn, boolean active, Activity activity) {
        if (active) {
            btn.setTextColor(Color.parseColor("#40FFB0"));
            btn.setBackground(makeRoundBg(dp(14), Color.argb(120, 30, 136, 229), dp(activity, 1), Color.argb(80, 150, 180, 255)));
        } else {
            btn.setTextColor(Color.argb(200, 200, 220, 255));
            btn.setBackground(makeRoundBg(dp(14), Color.argb(40, 255, 255, 255), dp(activity, 1), Color.argb(80, 150, 180, 255)));
        }
    }

    // =========================================================================
    //              TAB 3: ttyd interactive terminal
    // =========================================================================
    public void sendTerminalKey(String data) {
        if (terminalWebView == null) return;
        String escaped = JSONObject.quote(data);
        String js = "javascript:(function() {" +
                "   var d = " + escaped + ";" +
                "   if (window.term) {" +
                "       if (window.term._core && window.term._core.coreService) {" +
                "           window.term._core.coreService.triggerDataEvent(d);" +
                "       } else if (typeof window.term.paste === 'function') {" +
                "           window.term.paste(d);" +
                "       }" +
                "       window.term.scrollToBottom && window.term.scrollToBottom();" +
                "   }" +
                "})();";
        terminalWebView.loadUrl(js);
    }

    public static void sendCommandToTerminal(String cmd) {
        if (sInstance != null && sInstance.terminalWebView != null) {
            sInstance.uiHandler.post(() -> {
                sInstance.sendTerminalKey(cmd + "\r");
            });
        }
    }

    private void applyTerminalFontSize(int size) {
        this.terminalFontSize = size;
        if (terminalWebView != null) {
            String js = "javascript:(function() {" +
                    "   if (window.term) {" +
                    "       window.term.options.fontSize = " + size + ";" +
                    "       window.term.fit && window.term.fit();" +
                    "       window.dispatchEvent(new Event('resize'));" +
                    "   }" +
                    "})();";
            terminalWebView.loadUrl(js);
        }
    }

    private void forceShowKeyboard(Activity activity) {
        if (terminalWebView != null) {
            terminalWebView.requestFocus();
            String js = "javascript:(function() {" +
                    "   var ta = document.querySelector('.xterm-helper-textarea');" +
                    "   if (ta) { ta.focus(); } else if (window.term) { window.term.focus(); }" +
                    "   window.scrollTo(0, 0);" +
                    "})();";
            terminalWebView.loadUrl(js);

            terminalWebView.postDelayed(() -> {
                try {
                    InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
                } catch (Exception ignored) {}
            }, 100);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private LinearLayout buildTtydTerminalTabView(Activity activity) {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout toolbar = new LinearLayout(activity);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(activity, 4);
        toolbar.setLayoutParams(tbLp);

        TextView titleTv = new TextView(activity);
        titleTv.setText("● ttyd 终端 (7681)");
        titleTv.setTextColor(Color.parseColor("#40FFB0"));
        titleTv.setTextSize(11);
        titleTv.setTypeface(Typeface.MONOSPACE);

        TextView fontDecBtn = createDybjActionBtn(activity, "A-", "#90CAF9");
        TextView fontIncBtn = createDybjActionBtn(activity, "A+", "#40FFB0");
        TextView kbBtn = createDybjActionBtn(activity, "⌨ 键盘", "#40FFB0");
        TextView reloadBtn = createDybjActionBtn(activity, "↻ 重连", "#29B6F6");

        toolbar.addView(titleTv);
        toolbar.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1.0f));
        toolbar.addView(fontDecBtn);
        toolbar.addView(fontIncBtn);
        toolbar.addView(kbBtn);
        toolbar.addView(reloadBtn);
        layout.addView(toolbar);

        terminalWebView = new WebView(activity);
        terminalWebView.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        terminalWebView.setBackgroundColor(Color.parseColor("#0B111E"));

        WebSettings settings = terminalWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);

        settings.setUseWideViewPort(false);
        settings.setLoadWithOverviewMode(false);
        settings.setSupportZoom(false);
        settings.setTextZoom(100);

        terminalWebView.setFocusable(true);
        terminalWebView.setFocusableInTouchMode(true);
        terminalWebView.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) v.requestFocus();
            return false;
        });

        terminalWebView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (bottom != oldBottom) {
                terminalWebView.postDelayed(() -> {
                    String js = "javascript:(function() {" +
                            "   if (window.term) {" +
                            "       window.term.fit && window.term.fit();" +
                            "       window.term.scrollToBottom && window.term.scrollToBottom();" +
                            "   }" +
                            "   window.scrollTo(0, 0);" +
                            "})();";
                    terminalWebView.loadUrl(js);
                }, 120);
            }
        });

        terminalWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                view.loadUrl(url);
                return true;
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                applyTerminalFontSize(terminalFontSize);
            }
            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                Toast.makeText(activity, "未检测到 ttyd，请在 Termux 启动 7681", Toast.LENGTH_SHORT).show();
            }
        });
        terminalWebView.setWebChromeClient(new WebChromeClient());
        terminalWebView.loadUrl(TTYD_URL);
        layout.addView(terminalWebView);

        LinearLayout quickInputBar = new LinearLayout(activity);
        quickInputBar.setOrientation(LinearLayout.HORIZONTAL);
        quickInputBar.setGravity(Gravity.CENTER_VERTICAL);
        quickInputBar.setPadding(0, dp(activity, 4), 0, dp(activity, 4));

        EditText termInputEt = new EditText(activity);
        termInputEt.setHint("直接在此输入指令敲回车...");
        termInputEt.setHintTextColor(Color.argb(120, 160, 190, 230));
        termInputEt.setTextColor(Color.WHITE);
        termInputEt.setTextSize(11);
        termInputEt.setTypeface(Typeface.MONOSPACE);
        termInputEt.setBackground(makeRoundBg(dp(6), Color.argb(100, 20, 32, 55), dp(activity, 1), Color.argb(100, 70, 110, 180)));
        termInputEt.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        termInputEt.setSingleLine(true);
        quickInputBar.addView(termInputEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        Button sendBtn = new Button(activity);
        sendBtn.setText("发送↵");
        sendBtn.setTextColor(Color.WHITE);
        sendBtn.setTextSize(11);
        sendBtn.setBackground(makeRoundBg(dp(6), Color.parseColor("#1E88E5"), 0, 0));
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(activity, 54), dp(activity, 28));
        sendLp.leftMargin = dp(activity, 4);
        quickInputBar.addView(sendBtn, sendLp);
        layout.addView(quickInputBar);

        sendBtn.setOnClickListener(v -> {
            String txt = termInputEt.getText().toString();
            sendTerminalKey(txt + "\r");
            termInputEt.setText("");
        });

        HorizontalScrollView keyScrollView = new HorizontalScrollView(activity);
        LinearLayout.LayoutParams keyScrollLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        keyScrollView.setLayoutParams(keyScrollLp);
        keyScrollView.setHorizontalScrollBarEnabled(false);
        keyScrollView.setFillViewport(true);

        LinearLayout keyBar = new LinearLayout(activity);
        keyBar.setOrientation(LinearLayout.HORIZONTAL);
        keyBar.setGravity(Gravity.CENTER_VERTICAL);
        keyBar.setBackground(makeRoundBg(dp(8), Color.argb(120, 20, 32, 55), dp(activity, 1), Color.argb(100, 70, 110, 180)));
        keyBar.setPadding(dp(activity, 4), dp(activity, 3), dp(activity, 4), dp(activity, 3));

        addTermKey(keyBar, activity, "ESC", "\u001b", "#FF8A80");
        addTermKey(keyBar, activity, "TAB", "\t", "#40FFB0");
        addTermKey(keyBar, activity, "Ctrl+C", "\u0003", "#FF5252");
        addTermKey(keyBar, activity, "Ctrl+D", "\u0004", "#FFD740");
        addTermKey(keyBar, activity, "Ctrl+Z", "\u001a", "#90CAF9");
        addTermKey(keyBar, activity, "Ctrl+L", "\u000c", "#90CAF9");
        addTermKey(keyBar, activity, "↑", "\u001b[A", "#64B5F6");
        addTermKey(keyBar, activity, "↓", "\u001b[B", "#64B5F6");
        addTermKey(keyBar, activity, "←", "\u001b[D", "#81D4FA");
        addTermKey(keyBar, activity, "→", "\u001b[C", "#81D4FA");
        addTermKey(keyBar, activity, "~", "~", "#FFFFFF");
        addTermKey(keyBar, activity, "/", "/", "#FFFFFF");
        addTermKey(keyBar, activity, "-", "-", "#FFFFFF");
        addTermKey(keyBar, activity, "|", "|", "#FFFFFF");

        keyScrollView.addView(keyBar);
        layout.addView(keyScrollView);

        fontIncBtn.setOnClickListener(v -> {
            terminalFontSize += 2;
            applyTerminalFontSize(terminalFontSize);
        });
        fontDecBtn.setOnClickListener(v -> {
            if (terminalFontSize > 12) {
                terminalFontSize -= 2;
                applyTerminalFontSize(terminalFontSize);
            }
        });
        kbBtn.setOnClickListener(v -> forceShowKeyboard(activity));
        reloadBtn.setOnClickListener(v -> {
            if (terminalWebView != null) terminalWebView.loadUrl(TTYD_URL);
        });

        return layout;
    }

    private TextView createDybjActionBtn(Activity activity, String text, String textColor) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(Color.parseColor(textColor));
        tv.setTextSize(11);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(makeRoundBg(dp(8), Color.argb(80, 40, 70, 130), dp(activity, 1), Color.argb(120, 90, 150, 220)));
        tv.setPadding(dp(activity, 8), dp(activity, 3), dp(activity, 8), dp(activity, 3));
        tv.setFocusable(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(activity, 4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void addTermKey(LinearLayout parent, Activity activity, String text, String sendCode, String colorHex) {
        TextView keyTv = new TextView(activity);
        keyTv.setText(text);
        keyTv.setTextColor(Color.parseColor(colorHex));
        keyTv.setTextSize(11);
        keyTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        keyTv.setGravity(Gravity.CENTER);
        keyTv.setBackground(makeRoundBg(dp(6), Color.argb(80, 30, 50, 90), dp(activity, 1), Color.argb(120, 70, 120, 190)));
        keyTv.setPadding(dp(activity, 10), dp(activity, 5), dp(activity, 10), dp(activity, 5));
        keyTv.setFocusable(false);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(activity, 4);
        keyTv.setLayoutParams(lp);
        keyTv.setOnClickListener(v -> sendTerminalKey(sendCode));
        parent.addView(keyTv);
    }

    // =========================================================================
    //              TAB 1: Local script debugging
    // =========================================================================
    private LinearLayout buildGeekScriptTabView(Activity activity) {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout subHeader = new LinearLayout(activity);
        subHeader.setOrientation(LinearLayout.HORIZONTAL);
        subHeader.setGravity(Gravity.CENTER_VERTICAL);
        subHeader.setPadding(0, 0, 0, dp(activity, 6));

        TextView pyBadge = new TextView(activity);

        int targetSdk = activity.getApplicationInfo().targetSdkVersion;
        boolean binSdkOk = targetSdk <= 28;
        String binSdkHint = " (运行二进制文件需要壳子SDK≤28，当前=" + targetSdk
                + (binSdkOk ? "，满足)" : "，>28 可能失败)");

        String pyStatus = isPythonReady ? "● Python环境 就绪" : "○ Python环境 未装载";
        if (isPythonReady) {
            pyStatus += binSdkHint;
        }
        pyBadge.setText(pyStatus);
        pyBadge.setTextColor(Color.parseColor(isPythonReady ? "#40FFB0" : "#FF5252"));
        pyBadge.setTextSize(11);
        subHeader.addView(pyBadge);
        layout.addView(subHeader);

        localConfigGroup = new LinearLayout(activity);
        localConfigGroup.setOrientation(LinearLayout.VERTICAL);

        LinearLayout pathBox = new LinearLayout(activity);
        pathBox.setOrientation(LinearLayout.HORIZONTAL);
        pathBox.setGravity(Gravity.CENTER_VERTICAL);
        pathBox.setBackground(makeRoundBg(dp(10), Color.argb(60, 40, 70, 130), dp(activity, 1), Color.argb(120, 90, 150, 220)));
        pathBox.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 10), dp(activity, 6));

        rootDirInputRef = new EditText(activity);
        rootDirInputRef.setText(defaultRootDir);
        rootDirInputRef.setTextColor(Color.WHITE);
        rootDirInputRef.setHintTextColor(Color.argb(100, 160, 190, 230));
        rootDirInputRef.setTextSize(12);
        rootDirInputRef.setBackgroundColor(Color.TRANSPARENT);
        rootDirInputRef.setSingleLine(true);
        pathBox.addView(rootDirInputRef, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView dirBrowseBtn = new TextView(activity);
        dirBrowseBtn.setText("📁 选目录");
        dirBrowseBtn.setTextColor(Color.parseColor("#40FFB0"));
        dirBrowseBtn.setTextSize(12);
        dirBrowseBtn.setPadding(dp(activity, 6), 0, 0, 0);
        pathBox.addView(dirBrowseBtn);

        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.bottomMargin = dp(activity, 6);
        localConfigGroup.addView(pathBox, pbLp);

        LinearLayout scriptBox = new LinearLayout(activity);
        scriptBox.setOrientation(LinearLayout.HORIZONTAL);
        scriptBox.setGravity(Gravity.CENTER_VERTICAL);
        scriptBox.setBackground(makeRoundBg(dp(10), Color.argb(60, 40, 70, 130), dp(activity, 1), Color.argb(120, 90, 150, 220)));
        scriptBox.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 10), dp(activity, 6));

        scriptInputRef = new EditText(activity);
        scriptInputRef.setText(defaultScript);
        scriptInputRef.setTextColor(Color.WHITE);
        scriptInputRef.setHintTextColor(Color.argb(100, 160, 190, 230));
        scriptInputRef.setTextSize(12);
        scriptInputRef.setBackgroundColor(Color.TRANSPARENT);
        scriptInputRef.setSingleLine(true);
        scriptBox.addView(scriptInputRef, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView fileBrowseBtn = new TextView(activity);
        fileBrowseBtn.setText("📄 选文件");
        fileBrowseBtn.setTextColor(Color.parseColor("#40FFB0"));
        fileBrowseBtn.setTextSize(12);
        fileBrowseBtn.setPadding(dp(activity, 6), 0, 0, 0);
        scriptBox.addView(fileBrowseBtn);
        localConfigGroup.addView(scriptBox, pbLp);

        HorizontalScrollView pipelineScroll = new HorizontalScrollView(activity);
        pipelineScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams pipeScrollLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pipeScrollLp.bottomMargin = dp(activity, 6);
        pipelineScroll.setLayoutParams(pipeScrollLp);

        LinearLayout pipelineBar = new LinearLayout(activity);
        pipelineBar.setOrientation(LinearLayout.HORIZONTAL);
        pipelineBar.setGravity(Gravity.CENTER_VERTICAL);

        categoryBtnRef = createDybjPipelineBtn(activity, "🏷️ 分类: 全部 ▼", "#40FFB0");
        pipelineBar.addView(categoryBtnRef);

        TextView pgLabel = new TextView(activity);
        pgLabel.setText("页数:");
        pgLabel.setTextColor(Color.argb(200, 200, 220, 255));
        pgLabel.setTextSize(11);
        pgLabel.setPadding(dp(activity, 6), 0, dp(activity, 3), 0);
        pipelineBar.addView(pgLabel);

        pageNumberInputRef = new EditText(activity);
        pageNumberInputRef.setText("1");
        pageNumberInputRef.setTextColor(Color.parseColor("#40FFB0"));
        pageNumberInputRef.setTextSize(12);
        pageNumberInputRef.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pageNumberInputRef.setGravity(Gravity.CENTER);
        pageNumberInputRef.setBackground(makeRoundBg(dp(6), Color.argb(60, 40, 70, 130), dp(activity, 1), Color.argb(120, 90, 150, 220)));
        pageNumberInputRef.setPadding(dp(activity, 6), dp(activity, 4), dp(activity, 6), dp(activity, 4));
        pageNumberInputRef.setSingleLine(true);
        pipelineBar.addView(pageNumberInputRef, new LinearLayout.LayoutParams(dp(activity, 40), ViewGroup.LayoutParams.WRAP_CONTENT));

        vodPickerBtnRef = createDybjPipelineBtn(activity, "🎬 选影片: 未选 ▼", "#64B5F6");
        pipelineBar.addView(vodPickerBtnRef);

        episodePickerBtnRef = createDybjPipelineBtn(activity, "▶️ 选集(play): 未选 ▼", "#FFB74D");
        pipelineBar.addView(episodePickerBtnRef);

        TextView searchBtn = createDybjPipelineBtn(activity, "🔍 搜索词", "#BA68C8");
        pipelineBar.addView(searchBtn);

        TextView resetParamBtn = createDybjPipelineBtn(activity, "↺ 重置", "#FF5252");
        pipelineBar.addView(resetParamBtn);

        pipelineScroll.addView(pipelineBar);
        localConfigGroup.addView(pipelineScroll);

        localCmdPreviewText = new TextView(activity);
        localCmdPreviewText.setBackground(makeRoundBg(dp(6), Color.argb(140, 12, 18, 32), dp(activity, 1), Color.argb(80, 60, 90, 150)));
        localCmdPreviewText.setTextColor(Color.parseColor("#80D8FF"));
        localCmdPreviewText.setTypeface(Typeface.MONOSPACE);
        localCmdPreviewText.setTextSize(11);
        localCmdPreviewText.setPadding(dp(activity, 8), dp(activity, 6), dp(activity, 8), dp(activity, 6));
        localConfigGroup.addView(localCmdPreviewText, pbLp);

        dirBrowseBtn.setOnClickListener(v -> showFilePicker(activity, rootDirInputRef, scriptInputRef, false));
        fileBrowseBtn.setOnClickListener(v -> showFilePicker(activity, rootDirInputRef, scriptInputRef, true));

        categoryBtnRef.setOnClickListener(v -> showCategoryPickerDialog(activity));
        vodPickerBtnRef.setOnClickListener(v -> showVodPickerDialog(activity));
        episodePickerBtnRef.setOnClickListener(v -> showEpisodePickerDialog(activity));
        searchBtn.setOnClickListener(v -> showSearchWordInputDialog(activity));
        resetParamBtn.setOnClickListener(v -> resetAllPipelineParameters());

        layout.addView(localConfigGroup);

        LinearLayout sessionBar = new LinearLayout(activity);
        sessionBar.setOrientation(LinearLayout.HORIZONTAL);
        sessionBar.setGravity(Gravity.CENTER_VERTICAL);
        sessionBar.setPadding(0, 0, 0, dp(activity, 6));

        HorizontalScrollView tabScroll = new HorizontalScrollView(activity);
        tabScroll.setHorizontalScrollBarEnabled(false);
        localTabContainer = new LinearLayout(activity);
        localTabContainer.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(localTabContainer);
        sessionBar.addView(tabScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView copyBtn = new TextView(activity);
        copyBtn.setText("📋复制");
        copyBtn.setTextColor(Color.argb(220, 130, 220, 255));
        copyBtn.setTextSize(12);
        copyBtn.setPadding(dp(activity, 6), 0, dp(activity, 6), 0);
        copyBtn.setOnClickListener(v -> {
            if (activeSessionIndex >= 0 && activeSessionIndex < sessions.size()) {
                TermSession s = sessions.get(activeSessionIndex);
                String text = s.getLogCache().toString();
                if (text == null || text.trim().isEmpty()) {
                    Toast.makeText(activity, "当前窗口暂无内容", Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("termux_log", text));
                        Toast.makeText(activity, "✅ 已复制 " + text.length() + " 字符到剪贴板", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                    Toast.makeText(activity, "复制失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });

        TextView clearBtn = new TextView(activity);
        clearBtn.setText("🗑️清空");
        clearBtn.setTextColor(Color.argb(200, 200, 220, 255));
        clearBtn.setTextSize(12);
        clearBtn.setPadding(dp(activity, 6), 0, dp(activity, 6), 0);
        clearBtn.setOnClickListener(v -> {
            if (activeSessionIndex >= 0 && activeSessionIndex < sessions.size()) {
                TermSession s = sessions.get(activeSessionIndex);
                s.getLogCache().setLength(0);
                if (s.consoleView != null) s.consoleView.setText("");
            }
        });

        TextView closeTabBtn = new TextView(activity);
        closeTabBtn.setText("❌销毁页");
        closeTabBtn.setTextColor(Color.argb(220, 255, 160, 160));
        closeTabBtn.setTextSize(12);
        closeTabBtn.setPadding(dp(activity, 6), 0, dp(activity, 6), 0);
        closeTabBtn.setOnClickListener(v -> closeCurrentSession(activity));

        TextView forceKillBtn = new TextView(activity);
        forceKillBtn.setText("☠️强杀重启");
        forceKillBtn.setTextColor(Color.parseColor("#FF5252"));
        forceKillBtn.setTextSize(12);
        forceKillBtn.setTypeface(null, Typeface.BOLD);
        forceKillBtn.setPadding(dp(activity, 6), 0, 0, 0);
        forceKillBtn.setOnClickListener(v -> {
            new AlertDialog.Builder(activity)
                .setTitle("☠️ 强杀重启")
                .setMessage("将杀死所有终端的二进制进程与 Python 端口服务，然后重启 App。\n\n确定要继续吗？")
                .setPositiveButton("确定强杀", (d, w) -> forceRestartApp(activity))
                .setNegativeButton("取消", null)
                .show();
        });

        sessionBar.addView(copyBtn);
        sessionBar.addView(clearBtn);
        sessionBar.addView(closeTabBtn);
        sessionBar.addView(forceKillBtn);
        layout.addView(sessionBar);

        localTerminalContainer = new FrameLayout(activity);
        layout.addView(localTerminalContainer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        LinearLayout bottomActionBar = new LinearLayout(activity);
        bottomActionBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomActionBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 40));
        barLp.topMargin = dp(activity, 6);
        bottomActionBar.setLayoutParams(barLp);

        Button runBtn = new Button(activity);
        runBtn.setText("▶ 在当前窗口执行任务");
        runBtn.setTextColor(Color.WHITE);
        runBtn.setTextSize(14);
        runBtn.setTypeface(null, Typeface.BOLD);
        runBtn.setAllCaps(false);
        runBtn.setBackground(makeDybjGradientBtn(dp(18)));
        LinearLayout.LayoutParams runLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f);
        runLp.rightMargin = dp(activity, 8);
        bottomActionBar.addView(runBtn, runLp);

        Button bottomCloseBtn = new Button(activity);
        bottomCloseBtn.setText("✕ 关闭");
        bottomCloseBtn.setTextColor(Color.WHITE);
        bottomCloseBtn.setTextSize(14);
        bottomCloseBtn.setTypeface(null, Typeface.BOLD);
        bottomCloseBtn.setAllCaps(false);
        bottomCloseBtn.setBackground(makeRoundBg(dp(18), Color.argb(220, 211, 47, 47), 0, 0));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(activity, 78), ViewGroup.LayoutParams.MATCH_PARENT);
        bottomActionBar.addView(bottomCloseBtn, closeLp);

        layout.addView(bottomActionBar);

        bottomCloseBtn.setOnClickListener(v -> closeUnifiedDialog());

        TextWatcher autoUpdateWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updateDynamicCommandPreview(); }
        };
        rootDirInputRef.addTextChangedListener(autoUpdateWatcher);
        scriptInputRef.addTextChangedListener(autoUpdateWatcher);
        pageNumberInputRef.addTextChangedListener(autoUpdateWatcher);

        updateDynamicCommandPreview();

        if (sessions.isEmpty()) {
            createNewSession(activity, "会话 1");
        } else {
            for (int i = 0; i < sessions.size(); i++) {
                rebindSessionViews(activity, sessions.get(i), i);
            }
            renderTabs(activity);
            if (activeSessionIndex < 0 || activeSessionIndex >= sessions.size()) activeSessionIndex = 0;
            switchSession(activeSessionIndex, activity);
        }

        runBtn.setOnClickListener(v -> {
            if (sessions.isEmpty() || activeSessionIndex < 0) return;
            TermSession activeObj = sessions.get(activeSessionIndex);
            forceScrollToBottom(activeObj.scrollView, activeObj.consoleView);

            String cmdToRun = buildFinalCommandString();
            String path = rootDirInputRef.getText().toString().trim();
            if (!path.endsWith("/")) path += "/";
            executeLocalCommand(cmdToRun, path, activeSessionIndex);
        });

        return layout;
    }

    private void forceScrollToBottom(ScrollView sv, TextView tv) {
        if (sv == null) return;
        sv.post(() -> sv.fullScroll(ScrollView.FOCUS_DOWN));
        sv.postDelayed(() -> sv.fullScroll(ScrollView.FOCUS_DOWN), 80);
    }

    private TextView createDybjPipelineBtn(Activity activity, String text, String textColor) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(Color.parseColor(textColor));
        tv.setTextSize(11);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setBackground(makeRoundBg(dp(14), Color.argb(90, 50, 90, 170), dp(activity, 1), Color.argb(140, 100, 160, 240)));
        tv.setPadding(dp(activity, 10), dp(activity, 5), dp(activity, 10), dp(activity, 5));
        tv.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(activity, 6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private String buildFinalCommandString() {
        if (rootDirInputRef == null || scriptInputRef == null) return "";
        String path = rootDirInputRef.getText().toString().trim();
        if (!path.endsWith("/")) path += "/";
        String scriptStr = scriptInputRef.getText().toString().trim();

        StringBuilder cmd = new StringBuilder();
        if (scriptStr.endsWith(".py")) {
            cmd.append("python ").append(path).append(scriptStr);
        } else {
            cmd.append(path).append(scriptStr);
        }

        if (!currentPlayUrl.isEmpty()) {
            cmd.append(" play=\"").append(currentPlayUrl).append("\"");
        } else if (!currentVodId.isEmpty()) {
            cmd.append(" ids=").append(currentVodId);
        } else if (!currentTypeId.isEmpty()) {
            cmd.append(" t=").append(currentTypeId);
            String pg = (pageNumberInputRef != null) ? pageNumberInputRef.getText().toString().trim() : "1";
            if (pg.isEmpty()) pg = "1";
            cmd.append(" pg=").append(pg);
        } else if (!currentSearchWd.isEmpty()) {
            cmd.append(" wd=").append(currentSearchWd);
            String pg = (pageNumberInputRef != null) ? pageNumberInputRef.getText().toString().trim() : "1";
            if (pg.isEmpty()) pg = "1";
            cmd.append(" pg=").append(pg);
        }
        return cmd.toString();
    }

    private void updateDynamicCommandPreview() {
        if (localCmdPreviewText != null) {
            localCmdPreviewText.setText("$ " + buildFinalCommandString());
        }
    }

    private void resetAllPipelineParameters() {
        currentTypeId = "";
        currentVodId = "";
        currentPlayUrl = "";
        currentSearchWd = "";
        if (categoryBtnRef != null) categoryBtnRef.setText("🏷️ 分类: 全部 ▼");
        if (vodPickerBtnRef != null) vodPickerBtnRef.setText("🎬 影片: 未选 ▼");
        if (episodePickerBtnRef != null) episodePickerBtnRef.setText("▶️ 选集(play): 未选 ▼");
        updateDynamicCommandPreview();
    }

    private void showCategoryPickerDialog(Activity activity) {
        if (cachedCategories.isEmpty()) {
            Toast.makeText(activity, "分类列表为空，请先执行一次默认home", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] display = new String[cachedCategories.size() + 1];
        display[0] = "🚫 取消选中 (清除分类)";
        for (int i = 0; i < cachedCategories.size(); i++) {
            display[i + 1] = cachedCategories.get(i).name + " (t=" + cachedCategories.get(i).id + ")";
        }
        new AlertDialog.Builder(activity)
            .setTitle("选择分类 (执行 categoryContent)")
            .setItems(display, (d, which) -> {
                currentVodId = "";
                currentPlayUrl = "";
                currentSearchWd = "";
                if (which == 0) {
                    currentTypeId = "";
                    categoryBtnRef.setText("🏷️ 分类: 全部 ▼");
                } else {
                    NameValueItem chosen = cachedCategories.get(which - 1);
                    currentTypeId = chosen.id;
                    categoryBtnRef.setText("🏷️ " + chosen.name + " (" + chosen.id + ") ▼");
                }
                updateDynamicCommandPreview();
            }).show();
    }

    private void showVodPickerDialog(Activity activity) {
        if (cachedVods.isEmpty()) {
            Toast.makeText(activity, "影片列表为空，请先执行一次分类或搜索", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] display = new String[cachedVods.size() + 1];
        display[0] = "🚫 取消选中 (清除影片)";
        for (int i = 0; i < cachedVods.size(); i++) {
            display[i + 1] = cachedVods.get(i).name + " [id: " + cachedVods.get(i).id + "]";
        }
        new AlertDialog.Builder(activity)
            .setTitle("选择要查看详情的影片 (执行 detailContent)")
            .setItems(display, (d, which) -> {
                currentPlayUrl = "";
                if (which == 0) {
                    currentVodId = "";
                    vodPickerBtnRef.setText("🎬 影片: 未选 ▼");
                } else {
                    NameValueItem chosen = cachedVods.get(which - 1);
                    currentVodId = chosen.id;
                    vodPickerBtnRef.setText("🎬 " + chosen.name + " ▼");
                }
                updateDynamicCommandPreview();
            }).show();
    }

    private void showEpisodePickerDialog(Activity activity) {
        List<String> options = new ArrayList<>();
        options.add("🚫 取消选中 (清除 play 参数)");
        options.add("✏️ 手动输入播放链接 / play 参数...");
        for (NameValueItem ep : cachedEpisodes) {
            options.add(ep.name);
        }

        new AlertDialog.Builder(activity)
            .setTitle("播放参数 (执行 playerContent)")
            .setItems(options.toArray(new String[0]), (d, which) -> {
                if (which == 0) {
                    currentPlayUrl = "";
                    episodePickerBtnRef.setText("▶️ 选集(play): 未选 ▼");
                    updateDynamicCommandPreview();
                } else if (which == 1) {
                    EditText input = new EditText(activity);
                    input.setHint("如: 默认$$$https://... 或 纯视频链接");
                    new AlertDialog.Builder(activity)
                        .setTitle("输入 play 播放参数 (flag$$$url)")
                        .setView(input)
                        .setPositiveButton("确定", (d2, w2) -> {
                            String manualUrl = input.getText().toString().trim();
                            if (!manualUrl.isEmpty()) {
                                currentPlayUrl = manualUrl;
                                episodePickerBtnRef.setText("▶️ play: 手动链接 ▼");
                                updateDynamicCommandPreview();
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
                } else {
                    NameValueItem chosen = cachedEpisodes.get(which - 2);
                    currentPlayUrl = chosen.extra + "$$$" + chosen.id;
                    episodePickerBtnRef.setText("▶️ " + chosen.name + " ▼");
                    updateDynamicCommandPreview();
                }
            }).show();
    }

    private void showSearchWordInputDialog(Activity activity) {
        EditText input = new EditText(activity);
        input.setHint("输入搜索关键字，如: 阿凡达");
        new AlertDialog.Builder(activity)
            .setTitle("调试搜索 (执行 searchContent)")
            .setView(input)
            .setPositiveButton("确定", (d, w) -> {
                String wd = input.getText().toString().trim();
                if (!wd.isEmpty()) {
                    currentSearchWd = wd;
                    currentTypeId = "";
                    currentVodId = "";
                    currentPlayUrl = "";
                    updateDynamicCommandPreview();
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void renderTabs(Activity activity) {
        if (localTabContainer == null) return;
        localTabContainer.removeAllViews();
        for (int i = 0; i < sessions.size(); i++) {
            TermSession s = sessions.get(i);
            localTabContainer.addView(s.tabButton);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) s.tabButton.getLayoutParams();
            params.rightMargin = dp(activity, 4);
            s.tabButton.setLayoutParams(params);
        }

        TextView addBtn = new TextView(activity);
        addBtn.setText(" +终端");
        addBtn.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        addBtn.setTextSize(11);
        addBtn.setTextColor(Color.parseColor("#40FFB0"));
        addBtn.setBackground(makeRoundBg(dp(6), Color.argb(80, 30, 70, 130), dp(activity, 1), Color.argb(120, 60, 140, 230)));
        addBtn.setOnClickListener(v -> createNewSession(activity, "终端 " + (sessions.size() + 1)));
        localTabContainer.addView(addBtn);
    }

    private void switchSession(int index, Activity activity) {
        activeSessionIndex = index;
        for (int i = 0; i < sessions.size(); i++) {
            TermSession s = sessions.get(i);
            if (i == index) {
                if (s.scrollView != null) s.scrollView.setVisibility(View.VISIBLE);
                if (s.tabButton != null) s.tabButton.setBackground(makeRoundBg(dp(6), Color.argb(160, 30, 136, 229), dp(activity, 1), Color.WHITE));
            } else {
                if (s.scrollView != null) s.scrollView.setVisibility(View.GONE);
                if (s.tabButton != null) s.tabButton.setBackground(makeRoundBg(dp(6), Color.argb(60, 40, 70, 130), dp(activity, 1), Color.argb(80, 90, 150, 220)));
            }
        }
    }

    private void rebindSessionViews(Activity activity, TermSession session, int index) {
        session.scrollView = new ScrollView(activity);
        FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        session.scrollView.setLayoutParams(svLp);
        session.scrollView.setBackground(makeRoundBg(dp(8), Color.argb(200, 11, 17, 30), dp(activity, 1), Color.argb(120, 50, 80, 140)));
        session.scrollView.setFillViewport(true);
        session.scrollView.setVerticalScrollBarEnabled(true);

        session.consoleView = new TextView(activity);
        session.consoleView.setLayoutParams(new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        session.consoleView.setTextColor(Color.parseColor("#40FFB0"));
        session.consoleView.setTextSize(12);
        session.consoleView.setTypeface(Typeface.MONOSPACE);
        session.consoleView.setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 10), dp(activity, 10));
        session.consoleView.setText(session.getLogCache().toString());
        session.scrollView.addView(session.consoleView);

        session.tabButton = new TextView(activity);
        session.tabButton.setText(session.getName());
        session.tabButton.setPadding(dp(activity, 8), dp(activity, 4), dp(activity, 8), dp(activity, 4));
        session.tabButton.setTextSize(11);
        session.tabButton.setTextColor(Color.WHITE);
        session.tabButton.setOnClickListener(v -> switchSession(index, activity));

        if (localTerminalContainer != null) {
            localTerminalContainer.addView(session.scrollView);
        }

        ConcurrentLinkedQueue<String> queue = new ConcurrentLinkedQueue<>();
        session.data.put("queue", queue);

        Runnable updater = () -> {
            if (session.consoleView == null) return;
            boolean appended = false;
            String chunk;
            while ((chunk = queue.poll()) != null) {
                String[] lines = chunk.split("\r?\n");
                for (String line : lines) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("__AUTO_CLASSES__:")) {
                        applyClassesJson(activity, trimmed.substring(17).trim());
                    } else if (trimmed.startsWith("__AUTO_VODS__:")) {
                        applyVodsJson(activity, trimmed.substring(14).trim());
                    } else if (trimmed.startsWith("__AUTO_EPISODES__:")) {
                        applyEpisodesJson(activity, trimmed.substring(18).trim());
                    } else if (trimmed.startsWith("__AUTO_PORT__:")) {
                        try {
                            int port = Integer.parseInt(trimmed.substring(14).trim());
                            @SuppressWarnings("unchecked")
                            List<Integer> ports = (List<Integer>) session.data.get("listening_ports");
                            if (ports == null) {
                                ports = new ArrayList<>();
                                session.data.put("listening_ports", ports);
                            }
                            if (!ports.contains(port)) {
                                ports.add(port);
                                session.consoleView.append("[系统] 已记录监听端口: " + port + "\n");
                                appended = true;
                            }
                        } catch (Exception ignored) {}
                    } else {
                        session.consoleView.append(line);
                        session.consoleView.append("\n");
                        appended = true;
                    }
                }
            }
            if (appended) {
                forceScrollToBottom(session.scrollView, session.consoleView);
            }
        };
        session.data.put("updater", updater);
    }

    private void applyClassesJson(Activity activity, String jsonStr) {
        uiHandler.post(() -> {
            try {
                JSONArray arr = new JSONArray(jsonStr);
                if (arr.length() == 0) return;
                cachedCategories.clear();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    cachedCategories.add(new NameValueItem(obj.optString("type_id"), obj.optString("type_name")));
                }
                if (categoryBtnRef != null) {
                    categoryBtnRef.setText("🏷️ 分类 (" + cachedCategories.size() + "个) ▼");
                }
                Toast.makeText(activity, "🎉 成功解析 " + cachedCategories.size() + " 个分类！", Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {}
        });
    }

    private void applyVodsJson(Activity activity, String jsonStr) {
        uiHandler.post(() -> {
            try {
                JSONArray arr = new JSONArray(jsonStr);
                if (arr.length() == 0) return;
                cachedVods.clear();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    cachedVods.add(new NameValueItem(obj.optString("id"), obj.optString("name")));
                }
                if (vodPickerBtnRef != null) {
                    vodPickerBtnRef.setText("🎬 选影片 (" + cachedVods.size() + "部) ▼");
                }
                Toast.makeText(activity, "🎬 已截获 " + cachedVods.size() + " 部影片，可点击上方选择！", Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {}
        });
    }

    private void applyEpisodesJson(Activity activity, String jsonStr) {
        uiHandler.post(() -> {
            try {
                JSONArray arr = new JSONArray(jsonStr);
                if (arr.length() == 0) return;
                cachedEpisodes.clear();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    cachedEpisodes.add(new NameValueItem(obj.optString("url"), obj.optString("name"), obj.optString("flag")));
                }
                if (episodePickerBtnRef != null) {
                    episodePickerBtnRef.setText("▶️ 选集 (" + cachedEpisodes.size() + "集) ▼");
                }
                Toast.makeText(activity, "▶️ 已截获 " + cachedEpisodes.size() + " 集，可点击选集测试播放！", Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {}
        });
    }

    @SuppressWarnings("unchecked")
    private void createNewSession(Activity activity, String title) {
        Map<String, Object> map = new ConcurrentHashMap<>();
        map.put("name", title);
        StringBuffer logCache = new StringBuffer();
        logCache.append("会话已就绪 [").append(title).append("]。\n");
        map.put("logCache", logCache);

        List<Map<String, Object>> globalList = (List<Map<String, Object>>) System.getProperties().get("termux_spider_global_sessions");
        if (globalList != null) globalList.add(map);

        TermSession session = new TermSession(map);
        sessions.add(session);
        int index = sessions.size() - 1;

        rebindSessionViews(activity, session, index);
        renderTabs(activity);
        switchSession(index, activity);
    }
// =========================================================================
    //   Destroy current session (仅针对当前页销毁，严禁触碰其他终端页)
    // =========================================================================
    private void closeCurrentSession(Activity activity) {
        if (activeSessionIndex < 0 || activeSessionIndex >= sessions.size()) return;
        TermSession session = sessions.get(activeSessionIndex);

        // 1) 停止当前页的日志更新
        AtomicBoolean isRunning = (AtomicBoolean) session.data.get("python_running");
        if (isRunning != null) isRunning.set(false);

        // 2) 触发当前会话专属 Python 终止函数（精准关闭当前页线程与网络连接）
        tryCancelPython(session);

        // 3) 只杀死绑定在当前页上的独立子进程树
        killProcessTree(session);

        // 4) 只强关当前页记录端口对应的 socket FD，不碰其他页
        try { closeSessionSocketFdsByPorts(session); } catch (Throwable ignored) {}

        // 5) 只查杀监听在当前页端口上的外部独立进程
        try { killProcessesByPorts(session); } catch (Throwable ignored) {}

        // 6) 清理当前页专属上下文引用
        session.data.remove("queue");
        session.data.remove("updater");
        session.data.remove("py_globals_dict");
        session.data.remove("py_builtins");
        session.data.remove("py_queue_name");
        session.data.remove("python_running");
        session.data.remove("python_thread");
        session.data.remove("session_id");
        session.data.remove("listening_ports");

        // 7) 从全局列表注销当前页
        Object obj = System.getProperties().get("termux_spider_global_sessions");
        if (obj instanceof List) {
            try { ((List<?>) obj).remove(session.data); } catch (Exception ignored) {}
        }

        // 8) 移除当前页视图并切换到临近标签
        if (session.scrollView != null && localTerminalContainer != null) {
            localTerminalContainer.removeView(session.scrollView);
        }
        sessions.remove(activeSessionIndex);

        if (sessions.isEmpty()) {
            createNewSession(activity, "终端 1");
        } else {
            int nextIndex = activeSessionIndex >= sessions.size() ? sessions.size() - 1 : activeSessionIndex;
            renderTabs(activity);
            switchSession(nextIndex, activity);
        }
    }

    private void forceRestartApp(Activity activity) {
        List<TermSession> snapshot = new ArrayList<>(sessions);
        for (TermSession s : snapshot) {
            try { tryCancelPython(s); } catch (Throwable ignored) {}
            try { killProcessTree(s); } catch (Throwable ignored) {}
            try { closeSessionSocketFdsByPorts(s); } catch (Throwable ignored) {}
            try { killProcessesByPorts(s); } catch (Throwable ignored) {}
            AtomicBoolean r = (AtomicBoolean) s.data.get("python_running");
            if (r != null) r.set(false);
        }

        try { killAllAppDescendants(); } catch (Throwable ignored) {}

        new Thread(() -> {
            try { Thread.sleep(600); } catch (InterruptedException ignored) {}
            try {
                android.os.Process.killProcess(android.os.Process.myPid());
            } catch (Throwable ignored) {}
            System.exit(0);
        }).start();

        try {
            Toast.makeText(activity, "☠️ 正在强杀重启...", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {}
    }

    /**
     * 核心改进：只关闭属于当前 Session 所记录监听端口的套接字 FD！
     * 不进行全局盲目扫描，绝对不误关其他终端页或 WebView / OkHttp 的套接字。
     */
    private int closeSessionSocketFdsByPorts(TermSession session) {
        if (session == null || session.data == null) return 0;
        Object po = session.data.get("listening_ports");
        if (!(po instanceof List) || ((List<?>) po).isEmpty()) return 0;

        List<?> ports = (List<?>) po;
        Set<Long> targetInodes = new HashSet<>();

        // 检索本会话端口对应的 socket inode
        for (Object pObj : ports) {
            if (!(pObj instanceof Integer)) continue;
            int port = (Integer) pObj;
            String portHex = String.format("%04X", port);

            for (String path : new String[]{"/proc/net/tcp", "/proc/net/tcp6"}) {
                BufferedReader br = null;
                try {
                    br = new BufferedReader(new FileReader(path));
                    String line;
                    br.readLine();
                    while ((line = br.readLine()) != null) {
                        String[] parts = line.trim().split("\\s+");
                        if (parts.length < 10) continue;
                        String state = parts[3];
                        if (!"0A".equalsIgnoreCase(state)) continue;
                        String localAddr = parts[1];
                        int colon = localAddr.lastIndexOf(':');
                        if (colon < 0) continue;
                        String p = localAddr.substring(colon + 1).toUpperCase();
                        if (p.endsWith(portHex)) {
                            try { targetInodes.add(Long.parseLong(parts[9])); } catch (Exception ignored) {}
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (br != null) try { br.close(); } catch (Exception ignored) {}
                }
            }
        }

        if (targetInodes.isEmpty()) return 0;

        int closed = 0;
        File fdDir = new File("/proc/" + android.os.Process.myPid() + "/fd");
        File[] fds = fdDir.listFiles();
        if (fds == null) return 0;

        for (File fdFile : fds) {
            int fdInt;
            try { fdInt = Integer.parseInt(fdFile.getName()); } catch (Exception e) { continue; }
            if (fdInt < 3) continue;

            String link = readSymlink(fdFile.getAbsolutePath());
            if (link == null || !link.startsWith("socket:[")) continue;
            int end = link.indexOf(']');
            if (end < 0) continue;

            try {
                long inode = Long.parseLong(link.substring(8, end));
                // 只有完全命中本会话的端口 inode 才允许强关
                if (targetInodes.contains(inode)) {
                    if (closeFdNative(fdInt)) {
                        closed++;
                    }
                }
            } catch (Exception ignored) {}
        }
        return closed;
    }

    private boolean closeFdNative(int fdInt) {
        try {
            FileDescriptor fdesc = new FileDescriptor();
            Field fld = FileDescriptor.class.getDeclaredField("descriptor");
            fld.setAccessible(true);
            fld.setInt(fdesc, fdInt);

            Os.close(fdesc);
            return true;
        } catch (Throwable ignored) {}

        try {
            FileDescriptor fdesc = new FileDescriptor();
            Method setInt = FileDescriptor.class.getDeclaredMethod("setInt$", int.class);
            setInt.setAccessible(true);
            setInt.invoke(fdesc, fdInt);

            Os.close(fdesc);
            return true;
        } catch (Throwable ignored) {}

        return false;
    }

    // =========================================================================
    //   Process tree kill (外部命令体系)
    // =========================================================================
    private void killProcessTree(TermSession session) {
        if (session == null || session.data == null) return;

        Object pidObj = session.data.get("pid");
        if (pidObj instanceof Integer) {
            int pid = (Integer) pidObj;
            if (pid > 0) {
                killDescendants(pid);
                try {
                    Runtime.getRuntime().exec(new String[]{"kill", "-9", String.valueOf(pid)});
                } catch (Exception ignored) {}
            }
        }

        Process p = (Process) session.data.get("process");
        if (p != null) {
            try { p.destroyForcibly(); } catch (Exception ignored) {}
        }

        session.data.remove("process");
        session.data.remove("pid");
    }

    private void killDescendants(int pid) {
        try {
            File taskDir = new File("/proc/" + pid + "/task");
            File[] tasks = taskDir.listFiles();
            if (tasks == null) return;

            for (File task : tasks) {
                File childrenFile = new File(task, "children");
                if (!childrenFile.exists()) continue;

                BufferedReader br = null;
                try {
                    br = new BufferedReader(new FileReader(childrenFile));
                    String line = br.readLine();
                    if (line == null || line.trim().isEmpty()) continue;
                    for (String cp : line.trim().split("\\s+")) {
                        try {
                            int cpid = Integer.parseInt(cp);
                            killDescendants(cpid);
                            try {
                                Runtime.getRuntime().exec(new String[]{"kill", "-9", String.valueOf(cpid)});
                            } catch (Exception ignored) {}
                        } catch (NumberFormatException ignored) {}
                    }
                } finally {
                    if (br != null) try { br.close(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
    }

    private int killAllAppDescendants() {
        int myPid = android.os.Process.myPid();
        Map<Integer, Integer> pidToPpid = new HashMap<>();
        File proc = new File("/proc");
        File[] pidDirs = proc.listFiles();
        if (pidDirs == null) return 0;

        for (File pidDir : pidDirs) {
            if (!pidDir.isDirectory()) continue;
            int pid;
            try { pid = Integer.parseInt(pidDir.getName()); } catch (Exception e) { continue; }
            if (pid <= 1 || pid == myPid) continue;
            int ppid = readPpid(pid);
            if (ppid > 0) pidToPpid.put(pid, ppid);
        }

        List<Integer> descendants = new ArrayList<>();
        List<Integer> queue = new ArrayList<>();
        queue.add(myPid);
        while (!queue.isEmpty()) {
            int cur = queue.remove(0);
            for (Map.Entry<Integer, Integer> e : pidToPpid.entrySet()) {
                if (e.getValue() == cur && e.getKey() != myPid && !descendants.contains(e.getKey())) {
                    descendants.add(e.getKey());
                    queue.add(e.getKey());
                }
            }
        }

        int killed = 0;
        for (int i = descendants.size() - 1; i >= 0; i--) {
            int pid = descendants.get(i);
            try {
                Runtime.getRuntime().exec(new String[]{"kill", "-9", String.valueOf(pid)});
                killed++;
            } catch (Exception ignored) {}
        }
        return killed;
    }

    private int readPpid(int pid) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/" + pid + "/status"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("PPid:")) {
                    return Integer.parseInt(line.substring(5).trim());
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        return -1;
    }

    private void killProcessesByPorts(TermSession session) {
        if (session == null || session.data == null) return;
        Object po = session.data.get("listening_ports");
        if (!(po instanceof List)) return;
        int myPid = android.os.Process.myPid();
        for (Object o : (List<?>) po) {
            if (!(o instanceof Integer)) continue;
            int port = (Integer) o;
            if (port <= 0) continue;
            List<Integer> pids = findPidsByPort(port);
            for (int pid : pids) {
                if (pid == myPid || pid <= 1) continue;
                try {
                    killDescendants(pid);
                    Runtime.getRuntime().exec(new String[]{"kill", "-9", String.valueOf(pid)});
                } catch (Exception ignored) {}
            }
        }
        session.data.remove("listening_ports");
    }

    private List<Integer> findPidsByPort(int port) {
        List<Integer> result = new ArrayList<>();
        if (port <= 0) return result;

        Set<Long> targetInodes = new HashSet<>();
        String portHex = String.format("%04X", port);

        for (String path : new String[]{"/proc/net/tcp", "/proc/net/tcp6"}) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new FileReader(path));
                String line;
                br.readLine();
                while ((line = br.readLine()) != null) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length < 10) continue;
                    String state = parts[3];
                    if (!"0A".equalsIgnoreCase(state)) continue;
                    String localAddr = parts[1];
                    int colon = localAddr.lastIndexOf(':');
                    if (colon < 0) continue;
                    String p = localAddr.substring(colon + 1).toUpperCase();
                    if (p.endsWith(portHex)) {
                        try { targetInodes.add(Long.parseLong(parts[9])); } catch (Exception ignored) {}
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (br != null) try { br.close(); } catch (Exception ignored) {}
            }
        }

        if (targetInodes.isEmpty()) return result;

        File proc = new File("/proc");
        File[] pidDirs = proc.listFiles();
        if (pidDirs == null) return result;

        for (File pidDir : pidDirs) {
            if (!pidDir.isDirectory()) continue;
            int pid;
            try { pid = Integer.parseInt(pidDir.getName()); } catch (Exception e) { continue; }
            File fdDir = new File(pidDir, "fd");
            File[] fds = fdDir.listFiles();
            if (fds == null) continue;
            for (File fd : fds) {
                String link = readSymlink(fd.getAbsolutePath());
                if (link == null || !link.startsWith("socket:[")) continue;
                int end = link.indexOf(']');
                if (end < 0) continue;
                try {
                    long inode = Long.parseLong(link.substring(8, end));
                    if (targetInodes.contains(inode)) {
                        if (!result.contains(pid)) result.add(pid);
                        break;
                    }
                } catch (Exception ignored) {}
            }
        }
        return result;
    }

    private String readSymlink(String path) {
        try {
            return Os.readlink(path);
        } catch (Throwable e) {
            return null;
        }
    }

    private int getPid(Process p) {
        if (p == null) return -1;
        try {
            Method m = p.getClass().getMethod("pid");
            Object r = m.invoke(p);
            if (r instanceof Integer) return (Integer) r;
            if (r instanceof Long) return (int) (long) (Long) r;
        } catch (Exception ignored) {}
        try {
            Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            Object r = f.get(p);
            if (r instanceof Integer) return (Integer) r;
        } catch (Exception ignored) {}
        return -1;
    }

    private void tryCancelPython(TermSession session) {
        if (session == null || session.data == null) return;
        Object globalsDict = session.data.get("py_globals_dict");
        Object builtins = session.data.get("py_builtins");

        if (globalsDict != null && builtins != null) {
            try {
                String cancelExec =
                    "try:\n" +
                    "    if '__java_cancel_script__' in globals():\n" +
                    "        __java_cancel_script__()\n" +
                    "except Exception: pass\n";
                safeCallAttr(builtins, "exec", cancelExec, globalsDict);
            } catch (Exception ignored) {}
        }

        // 双保险：Java 端同时对当前页所有记录的端口进行 TCP 敲门唤醒
        Object po = session.data.get("listening_ports");
        if (po instanceof List) {
            List<?> ports = new ArrayList<>((List<?>) po);
            for (Object pObj : ports) {
                if (pObj instanceof Integer) {
                    final int port = (Integer) pObj;
                    new Thread(() -> {
                        try {
                            Socket s = new Socket();
                            s.connect(new InetSocketAddress("127.0.0.1", port), 120);
                            s.close();
                        } catch (Throwable ignored) {}
                    }).start();
                }
            }
        }

        // 中断 Java 端当前页的执行线程
        Thread pyThread = (Thread) session.data.get("python_thread");
        if (pyThread != null && pyThread.isAlive()) {
            try { pyThread.interrupt(); } catch (Throwable ignored) {}
        }
    }

    @SuppressWarnings("unchecked")
    private void appendLogToSession(TermSession session, String msg) {
        if (session == null) return;
        StringBuffer logCache = session.getLogCache();
        logCache.append(msg);
        if (!msg.endsWith("\n")) logCache.append("\n");

        ConcurrentLinkedQueue<String> queue = (ConcurrentLinkedQueue<String>) session.data.get("queue");
        if (queue != null) queue.add(msg);

        Runnable updater = (Runnable) session.data.get("updater");
        if (updater != null) uiHandler.post(updater);
    }

    private void executeLocalCommand(String cmd, String currentWorkDir, int sessionIndex) {
        if (!cmd.trim().isEmpty() && !localCmdHistory.contains(cmd.trim())) {
            localCmdHistory.add(cmd.trim());
            saveLocalHistory(mContext);
        }

        TermSession currentSession = sessions.get(sessionIndex);
        String shortName = cmd.length() > 12 ? cmd.substring(0, 12) + "..." : cmd;
        currentSession.setName(shortName);

        uiHandler.post(() -> {
            if (currentSession.tabButton != null) currentSession.tabButton.setText(shortName);
        });

        appendLogToSession(currentSession, "\n$ " + cmd);
        String[] parts = cmd.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) return;

        String cmdType = parts[0];
        if ("python".equals(cmdType)) {
            if (parts.length < 2) {
                appendLogToSession(currentSession, "❌ [错误] 请指定 Python 文件。");
                return;
            }
            String filePath = parts[1];
            File file = new File(filePath);
            if (!file.exists()) {
                appendLogToSession(currentSession, "❌ [错误] 文件不存在: " + filePath);
                return;
            }
            if (!isPythonReady) {
                appendLogToSession(currentSession, "❌ [错误] Python 环境未就绪。");
                return;
            }
            String[] args = new String[parts.length - 1];
            System.arraycopy(parts, 1, args, 0, parts.length - 1);
            new Thread(() -> runPythonScript(filePath, args, currentSession)).start();
            return;
        }

        String binaryPath = cmdType;
        if (binaryPath.startsWith("./")) binaryPath = currentWorkDir + binaryPath.substring(2);
        else if (!binaryPath.startsWith("/")) binaryPath = currentWorkDir + binaryPath;

        File file = new File(binaryPath);
        final String runPath = binaryPath;
        if (!file.exists()) {
            new Thread(() -> runSystemOrBinaryProcess(parts, currentWorkDir, false, cmdType, currentSession)).start();
        } else {
            new Thread(() -> runSystemOrBinaryProcess(parts, currentWorkDir, true, runPath, currentSession)).start();
        }
    }

    private void runSystemOrBinaryProcess(String[] cmdArgs, String workDir, boolean needsCopy, String absolutePath, TermSession session) {
        try {
            if (needsCopy) {
                File originalFile = new File(absolutePath);
                if (mContext == null) return;
                File internalDir = new File(mContext.getFilesDir(), "bin_tmp");
                if (!internalDir.exists()) internalDir.mkdirs();

                File internalFile = new File(internalDir, originalFile.getName());
                InputStream in = new FileInputStream(originalFile);
                OutputStream out = new FileOutputStream(internalFile);
                byte[] buf = new byte[8192];
                int len;
                while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
                in.close();
                out.close();

                internalFile.setExecutable(true, false);
                cmdArgs[0] = internalFile.getAbsolutePath();
                appendLogToSession(session, "▶ 已提权并挂载底层权限: " + originalFile.getName());
            }

            List<String> wrapCmd = new ArrayList<>();
            wrapCmd.add("sh");
            wrapCmd.add("-c");
            wrapCmd.add("exec \"$@\"");
            wrapCmd.add("sh");
            wrapCmd.addAll(Arrays.asList(cmdArgs));

            ProcessBuilder pb = new ProcessBuilder(wrapCmd);
            pb.directory(new File(workDir));
            pb.redirectErrorStream(true);
            Process process = pb.start();
            session.setProcess(process);

            int pid = getPid(process);
            if (pid > 0) {
                session.data.put("pid", pid);
                appendLogToSession(session, "▶ [PID " + pid + "] 进程已启动，销毁页时将递归杀整个进程树");
            }

            BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
            String line;
            while ((line = reader.readLine()) != null) appendLogToSession(session, line);

            int exitCode = process.waitFor();
            appendLogToSession(session, "\n✅ [系统] 进程退出，退出码: " + exitCode);

            session.data.remove("process");
            session.data.remove("pid");
        } catch (Exception e) {
            appendLogToSession(session, "❌ [执行报错]: " + e.getMessage());
        }
    }

// =========================================================================
    //   Python execution: 按 Session-ID 严格隔离线程、Socket 与端口
    // =========================================================================
    private void runPythonScript(String filePath, String[] args, TermSession session) {
        ConcurrentLinkedQueue<String> pythonOutputQueue = new ConcurrentLinkedQueue<>();
        AtomicBoolean isRunning = new AtomicBoolean(true);
        session.data.put("python_running", isRunning);
        session.data.put("python_thread", Thread.currentThread());

        final String sessId = "sess_" + System.identityHashCode(session.data);
        session.data.put("session_id", sessId);

        new Thread(() -> {
            while (isRunning.get() || !pythonOutputQueue.isEmpty()) {
                StringBuilder batch = new StringBuilder();
                String text;
                while ((text = pythonOutputQueue.poll()) != null) batch.append(text);
                if (batch.length() > 0) appendLogToSession(session, batch.toString());
                else {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                }
            }
        }).start();

        try {
            Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
            Object globalsDict = safeCallAttr(builtins, "dict");
            String queueName = "java_output_queue_" + sessId;
            safeCallAttr(globalsDict, "__setitem__", queueName, pythonOutputQueue);

            session.data.put("py_builtins", builtins);
            session.data.put("py_globals_dict", globalsDict);
            session.data.put("py_queue_name", queueName);

            StringBuilder argvList = new StringBuilder("[");
            for (int i = 0; i < args.length; i++) {
                argvList.append("'").append(args[i].replace("\\", "\\\\").replace("'", "\\'")).append("'");
                if (i < args.length - 1) argvList.append(", ");
            }
            argvList.append("]");

            // 注入带严格会话隔离的 Python 代码
            String pyWrapperCode =
                "import sys, os, importlib.util, traceback, json\n" +
                "import threading as _java_th\n" +
                "import socket as _java_sk\n" +
                "import ctypes as _java_ct\n" +
                "\n" +
                "# 初始化全局多会话隔离管理器\n" +
                "if not hasattr(_java_th, '_term_sessions'):\n" +
                "    _java_th._term_sessions = {}\n" +
                "    _java_th._thread_map = {}\n" +
                "    _orig_th_start = _java_th.Thread.start\n" +
                "    def _patched_th_start(self, *a, **kw):\n" +
                "        p_tid = _java_th.get_ident()\n" +
                "        s_id = _java_th._thread_map.get(p_tid)\n" +
                "        res = _orig_th_start(self, *a, **kw)\n" +
                "        if s_id and self.ident:\n" +
                "            _java_th._thread_map[self.ident] = s_id\n" +
                "            if s_id in _java_th._term_sessions:\n" +
                "                _java_th._term_sessions[s_id]['threads'].add(self.ident)\n" +
                "        return res\n" +
                "    _java_th.Thread.start = _patched_th_start\n" +
                "\n" +
                "    _orig_sk_init = _java_sk.socket.__init__\n" +
                "    def _patched_sk_init(self, *a, **kw):\n" +
                "        _orig_sk_init(self, *a, **kw)\n" +
                "        cur_tid = _java_th.get_ident()\n" +
                "        s_id = _java_th._thread_map.get(cur_tid)\n" +
                "        if s_id and s_id in _java_th._term_sessions:\n" +
                "            _java_th._term_sessions[s_id]['sockets'].append(self)\n" +
                "    _java_sk.socket.__init__ = _patched_sk_init\n" +
                "\n" +
                "    _orig_sk_bind = _java_sk.socket.bind\n" +
                "    def _patched_sk_bind(self, addr):\n" +
                "        _orig_sk_bind(self, addr)\n" +
                "        try:\n" +
                "            cur_tid = _java_th.get_ident()\n" +
                "            s_id = _java_th._thread_map.get(cur_tid)\n" +
                "            if isinstance(addr, tuple) and len(addr) >= 2:\n" +
                "                p = addr[1]\n" +
                "                if isinstance(p, int) and p > 0 and s_id:\n" +
                "                    s_info = _java_th._term_sessions.get(s_id)\n" +
                "                    if s_info:\n" +
                "                        s_info['ports'].add(p)\n" +
                "                        s_info['q'].add('__AUTO_PORT__:' + str(p) + '\\n')\n" +
                "        except: pass\n" +
                "    _java_sk.socket.bind = _patched_sk_bind\n" +
                "\n" +
                "    _orig_sk_accept = _java_sk.socket.accept\n" +
                "    def _patched_sk_accept(self):\n" +
                "        cur_tid = _java_th.get_ident()\n" +
                "        s_id = _java_th._thread_map.get(cur_tid)\n" +
                "        s_info = _java_th._term_sessions.get(s_id) if s_id else None\n" +
                "        if s_info and s_info['cancel_event'].is_set():\n" +
                "            raise OSError('__java_cancelled__')\n" +
                "        conn, addr = _orig_sk_accept(self)\n" +
                "        if s_info and s_info['cancel_event'].is_set():\n" +
                "            try: conn.close()\n" +
                "            except: pass\n" +
                "            raise OSError('__java_cancelled__')\n" +
                "        if s_info: s_info['sockets'].append(conn)\n" +
                "        return conn, addr\n" +
                "    _java_sk.socket.accept = _patched_sk_accept\n" +
                "\n" +
                "# 登记当前会话专属上下文\n" +
                "_cur_sess_id = '" + sessId + "'\n" +
                "_cur_ident = _java_th.get_ident()\n" +
                "_java_th._thread_map[_cur_ident] = _cur_sess_id\n" +
                "_sess_event = _java_th.Event()\n" +
                "_java_th._term_sessions[_cur_sess_id] = {\n" +
                "    'cancel_event': _sess_event,\n" +
                "    'sockets': [],\n" +
                "    'ports': set(),\n" +
                "    'threads': {_cur_ident},\n" +
                "    'q': " + queueName + "\n" +
                "}\n" +
                "\n" +
                "def __java_cancel_script__():\n" +
                "    s_info = _java_th._term_sessions.get(_cur_sess_id)\n" +
                "    if not s_info: return True\n" +
                "    s_info['cancel_event'].set()\n" +
                "    # 1. 只回环敲门本会话占用的端口\n" +
                "    for _port in list(s_info['ports']):\n" +
                "        try:\n" +
                "            _s = _java_sk.socket(_java_sk.AF_INET, _java_sk.SOCK_STREAM)\n" +
                "            _s.settimeout(0.1)\n" +
                "            _s.connect(('127.0.0.1', _port))\n" +
                "            _s.close()\n" +
                "        except: pass\n" +
                "    # 2. 只关闭本会话持有的 socket\n" +
                "    for _s in list(s_info['sockets']):\n" +
                "        try: _s.shutdown(_java_sk.SHUT_RDWR)\n" +
                "        except: pass\n" +
                "        try: _s.close()\n" +
                "        except: pass\n" +
                "    s_info['sockets'].clear()\n" +
                "    # 3. 只向本会话创建的线程投递中断，绝不影响其他标签页线程\n" +
                "    for _tid in list(s_info['threads']):\n" +
                "        if _tid == _java_th.get_ident(): continue\n" +
                "        try:\n" +
                "            _java_ct.pythonapi.PyThreadState_SetAsyncExc(\n" +
                "                _java_ct.c_long(_tid),\n" +
                "                _java_ct.py_object(SystemExit))\n" +
                "        except: pass\n" +
                "    _java_th._term_sessions.pop(_cur_sess_id, None)\n" +
                "    return True\n" +
                "\n" +
                "globals()['__java_cancel_script__'] = __java_cancel_script__\n" +
                "globals()['__java_cancel_event__'] = _sess_event\n" +
                "sys.argv = " + argvList.toString() + "\n" +
                "class UIRedirector:\n" +
                "    def write(self, text):\n" +
                "        if text: " + queueName + ".add(text)\n" +
                "    def flush(self): pass\n" +
                "ui_redirector = UIRedirector()\n" +
                "sys.stdout = ui_redirector\n" +
                "sys.stderr = ui_redirector\n" +
                "def safe_print(*args):\n" +
                "    " + queueName + ".add(' '.join(map(str, args)) + '\\n')\n" +
                "try:\n" +
                "    file_path = '" + filePath + "'\n" +
                "    dir_path = os.path.dirname(file_path)\n" +
                "    parent_path = os.path.dirname(dir_path)\n" +
                "    os.chdir(dir_path)\n" +
                "    if dir_path not in sys.path: sys.path.insert(0, dir_path)\n" +
                "    if parent_path not in sys.path: sys.path.insert(0, parent_path)\n" +
                "    spec = importlib.util.spec_from_file_location('__main__', file_path)\n" +
                "    loaded_module = importlib.util.module_from_spec(spec)\n" +
                "    loaded_module.__file__ = file_path\n" +
                "    loaded_module.__java_cancel_event__ = _sess_event\n" +
                "    loaded_module.__java_cancel_script__ = __java_cancel_script__\n" +
                "    sys.modules['__main__'] = loaded_module\n" +
                "    spec.loader.exec_module(loaded_module)\n" +
                "    if hasattr(loaded_module, 'Spider') and isinstance(getattr(loaded_module, 'Spider'), type):\n" +
                "        SpiderClass = getattr(loaded_module, 'Spider')\n" +
                "        safe_print('\\n🤖 [智能探测] TVBox 爬虫路由激活，正在执行生命周期...')\n" +
                "        try:\n" +
                "            spider = SpiderClass()\n" +
                "            spider.init('')\n" +
                "            args_dict = {}\n" +
                "            for arg in sys.argv[1:]:\n" +
                "                if '=' in arg:\n" +
                "                    k, v = arg.split('=', 1)\n" +
                "                    args_dict[k] = v.strip('\"').strip(\"'\")\n" +
                "            def print_json(data):\n" +
                "                try: safe_print(json.dumps(data, ensure_ascii=False, indent=2))\n" +
                "                except: safe_print(str(data))\n" +
                "            def extract_vods(res):\n" +
                "                try:\n" +
                "                    if isinstance(res, str): res = json.loads(res)\n" +
                "                    if isinstance(res, dict) and 'list' in res:\n" +
                "                        v_list = [{'id': str(x.get('vod_id','')), 'name': str(x.get('vod_name',''))} for x in res['list'] if 'vod_id' in x]\n" +
                "                        if v_list:\n" +
                "                            " + queueName + ".add('\\n__AUTO_VODS__:' + json.dumps(v_list) + '\\n')\n" +
                "                except: pass\n" +
                "            if not args_dict:\n" +
                "                safe_print('\\n--- 1. 执行 homeContent ---')\n" +
                "                hc = spider.homeContent(True)\n" +
                "                print_json(hc)\n" +
                "                try:\n" +
                "                    h_obj = json.loads(hc) if isinstance(hc, str) else hc\n" +
                "                    if isinstance(h_obj, dict) and 'class' in h_obj:\n" +
                "                        " + queueName + ".add('\\n__AUTO_CLASSES__:' + json.dumps(h_obj['class']) + '\\n')\n" +
                "                except: pass\n" +
                "                extract_vods(hc)\n" +
                "            elif 'play' in args_dict:\n" +
                "                play_val = args_dict['play']\n" +
                "                flag = '默认Flag'\n" +
                "                play_id = play_val\n" +
                "                if '$$$' in play_val:\n" +
                "                    flag, play_id = play_val.split('$$$', 1)\n" +
                "                safe_print(f'\\n--- 4. 执行 playerContent: flag={flag}, id={play_id} ---')\n" +
                "                res = spider.playerContent(flag, play_id, [])\n" +
                "                print_json(res)\n" +
                "            elif 'ids' in args_dict:\n" +
                "                ids_val = args_dict['ids']\n" +
                "                safe_print(f'\\n--- 3. 执行 detailContent: ids={ids_val} ---')\n" +
                "                res = spider.detailContent([ids_val])\n" +
                "                print_json(res)\n" +
                "                try:\n" +
                "                    d_obj = json.loads(res) if isinstance(res, str) else res\n" +
                "                    d_list = d_obj.get('list', []) if isinstance(d_obj, dict) else (d_obj if isinstance(d_obj, list) else [])\n" +
                "                    if len(d_list) > 0:\n" +
                "                        item = d_list[0]\n" +
                "                        p_from = str(item.get('vod_play_from', '默认')).split('$$$')\n" +
                "                        p_url = str(item.get('vod_play_url', '')).split('$$$')\n" +
                "                        ep_list = []\n" +
                "                        for f_i, flag_name in enumerate(p_from):\n" +
                "                            if f_i < len(p_url):\n" +
                "                                for ep_item in p_url[f_i].split('#'):\n" +
                "                                    if not ep_item.strip(): continue\n" +
                "                                    if '$' in ep_item:\n" +
                "                                        ep_n, ep_u = ep_item.split('$', 1)\n" +
                "                                    else: ep_n, ep_u = ep_item, ep_item\n" +
                "                                    ep_list.append({'flag': flag_name, 'name': f'[{flag_name}] {ep_n}', 'url': ep_u})\n" +
                "                        if ep_list:\n" +
                "                            " + queueName + ".add('\\n__AUTO_EPISODES__:' + json.dumps(ep_list) + '\\n')\n" +
                "                except: pass\n" +
                "            elif 'wd' in args_dict:\n" +
                "                safe_print(f'\\n--- 搜索执行 searchContent: wd={args_dict[\"wd\"]} ---')\n" +
                "                try: res = spider.searchContent(args_dict['wd'], False, str(args_dict.get('pg', '1')))\n" +
                "                except: res = spider.searchContent(args_dict['wd'], False)\n" +
                "                print_json(res)\n" +
                "                extract_vods(res)\n" +
                "            elif 't' in args_dict:\n" +
                "                safe_print(f'\\n--- 2. 执行 categoryContent: t={args_dict[\"t\"]}, pg={args_dict.get(\"pg\", \"1\")} ---')\n" +
                "                res = spider.categoryContent(args_dict['t'], str(args_dict.get('pg', '1')), False, {})\n" +
                "                print_json(res)\n" +
                "                extract_vods(res)\n" +
                "            safe_print('\\n✅ 当前生命周期调试执行完毕！')\n" +
                "        except Exception:\n" +
                "            " + queueName + ".add(traceback.format_exc())\n" +
                "    else:\n" +
                "        safe_print('ℹ️ 普通脚本运行完毕。')\n" +
                "except KeyboardInterrupt:\n" +
                "    safe_print('\\n⛔ [已中断] 脚本被当前窗口销毁操作终止。')\n" +
                "except OSError as _e:\n" +
                "    if '__java_cancelled__' in str(_e):\n" +
                "        safe_print('\\n⛔ [已中断] 当前窗口服务端口被释放，正常退出。')\n" +
                "    else:\n" +
                "        " + queueName + ".add('\\n❌ OSError: ' + str(_e) + '\\n' + traceback.format_exc())\n" +
                "except SystemExit as e:\n" +
                "    try:\n" +
                "        if getattr(e, 'code', None): safe_print(f'\\n[脚本结束] 退出码: {e.code}')\n" +
                "    except: pass\n" +
                "except Exception:\n" +
                "    " + queueName + ".add('\\n❌ 脚本语法错误或导入失败:\\n' + traceback.format_exc())\n";

            safeCallAttr(builtins, "exec", pyWrapperCode, globalsDict);
            appendLogToSession(session, "\n✅ [系统] 脚本环境运行结束。");
            uiHandler.post(() -> forceScrollToBottom(session.scrollView, session.consoleView));
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (!cause.toString().contains("SystemExit")
                    && !cause.toString().contains("KeyboardInterrupt")) {
                appendLogToSession(session, "❌ [执行报错] " + cause.toString());
            }
        } finally {
            isRunning.set(false);
            session.data.remove("python_running");
        }
    }

    private void initPythonEnv(Context context) throws Exception {
        pythonClass = Class.forName("com.chaquo.python.Python");
        Method isStartedMethod = pythonClass.getMethod("isStarted");
        boolean isStarted = (boolean) isStartedMethod.invoke(null);
        if (!isStarted) {
            Class<?> androidPlatformClass = Class.forName("com.chaquo.python.android.AndroidPlatform");
            Constructor<?> constructor = androidPlatformClass.getConstructor(Context.class);
            Object platform = constructor.newInstance(context);
            Class<?> pythonPlatformClass = Class.forName("com.chaquo.python.PythonPlatform");
            Method startMethod = pythonClass.getMethod("start", pythonPlatformClass);
            startMethod.invoke(null, platform);
        }
        Method getInstance = pythonClass.getMethod("getInstance");
        pythonInstance = getInstance.invoke(null);
        pyObjectClass = Class.forName("com.chaquo.python.PyObject");
        getModuleMethod = pythonClass.getMethod("getModule", String.class);
        callAttrMethod = pyObjectClass.getMethod("callAttr", String.class, Object[].class);
    }

    private Object safeCallAttr(Object targetPyObj, String funcName, Object... args) throws Exception {
        if (targetPyObj == null) return null;
        Object[] finalArgs = (args == null) ? new Object[0] : args;
        return callAttrMethod.invoke(targetPyObj, funcName, finalArgs);
    }

    private void showFilePicker(Activity activity, EditText dirInput, EditText fileInput, boolean selectFile) {
        String currentPath = dirInput.getText().toString().trim();
        File initialDir = new File(currentPath);
        if (!initialDir.exists() || !initialDir.isDirectory()) initialDir = new File("/storage/emulated/0/");

        final File[] currentDir = {initialDir};
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(makeRoundBg(dp(12), Color.argb(240, 20, 32, 55), dp(activity, 1), Color.argb(120, 60, 110, 180)));
        root.setPadding(dp(activity, 14), dp(activity, 14), dp(activity, 14), dp(activity, 14));

        TextView titleView = new TextView(activity);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(13);
        titleView.setPadding(0, 0, 0, dp(activity, 10));
        root.addView(titleView);

        ScrollView scrollView = new ScrollView(activity);
        LinearLayout listLayout = new LinearLayout(activity);
        listLayout.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(listLayout);
        root.addView(scrollView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
            .setView(root)
            .setNegativeButton("取消", null);

        if (!selectFile) {
            builder.setPositiveButton("✅ 确认选择此目录", (d, w) -> {
                String selected = currentDir[0].getAbsolutePath();
                if (!selected.endsWith("/")) selected += "/";
                dirInput.setText(selected);
            });
        }
        AlertDialog dialog = builder.create();

        Runnable refreshList = new Runnable() {
            @Override
            public void run() {
                titleView.setText("当前: " + currentDir[0].getAbsolutePath() + (selectFile ? "\n(点击要选中的文件)" : ""));
                listLayout.removeAllViews();

                if (currentDir[0].getParent() != null) {
                    TextView upItem = new TextView(activity);
                    upItem.setText("📁 .. (返回上级)");
                    upItem.setPadding(0, dp(activity, 12), 0, dp(activity, 12));
                    upItem.setTextColor(Color.parseColor("#FFD54F"));
                    upItem.setTextSize(14);
                    upItem.setOnClickListener(v -> {
                        currentDir[0] = currentDir[0].getParentFile();
                        this.run();
                    });
                    listLayout.addView(upItem);
                }

                File[] files = currentDir[0].listFiles();
                if (files != null) {
                    Arrays.sort(files, (f1, f2) -> {
                        if (f1.isDirectory() && !f2.isDirectory()) return -1;
                        if (!f1.isDirectory() && f2.isDirectory()) return 1;
                        return f1.getName().compareToIgnoreCase(f2.getName());
                    });
                    for (File f : files) {
                        if (!selectFile && !f.isDirectory()) continue;
                        TextView item = new TextView(activity);
                        boolean isDir = f.isDirectory();
                        item.setText((isDir ? "📁 " : "📄 ") + f.getName());
                        item.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
                        item.setTextColor(Color.parseColor(isDir ? "#40FFB0" : "#E0E0E0"));
                        item.setTextSize(14);
                        item.setOnClickListener(v -> {
                            if (isDir) {
                                currentDir[0] = f;
                                this.run();
                            } else if (selectFile) {
                                String selectedDir = currentDir[0].getAbsolutePath();
                                if (!selectedDir.endsWith("/")) selectedDir += "/";
                                dirInput.setText(selectedDir);
                                fileInput.setText(f.getName());
                                dialog.dismiss();
                            }
                        });
                        listLayout.addView(item);
                    }
                }
            }
        };
        refreshList.run();
        dialog.show();
    }

    private static GradientDrawable makeRoundBg(int radius, int fillColor, int strokeWidth, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(radius);
        g.setColor(fillColor);
        if (strokeWidth > 0 && strokeColor != 0) g.setStroke(strokeWidth, strokeColor);
        return g;
    }

    private static GradientDrawable makeDybjGradientBtn(int radius) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.parseColor("#1E88E5"), Color.parseColor("#29B6F6")});
        g.setCornerRadius(radius);
        return g;
    }

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static int dp(int v) {
        return (int) (v * 2.0f + 0.5f);
    }

    public static void launchPanel(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;

        synchronized (PureTermuxSpider.class) {
            if (sInstance == null) {
                PureTermuxSpider inst = new PureTermuxSpider();
                Context ctx = activity.getApplicationContext();
                inst.mContext = ctx;
                try { inst.loadLocalHistory(ctx); }   catch (Throwable ignored) {}
                try { inst.restoreGlobalSessions(); } catch (Throwable ignored) {}
                try {
                    inst.initPythonEnv(ctx);
                    inst.isPythonReady = true;
                } catch (Throwable e) {
                    inst.isPythonReady = false;
                }
                sInstance = inst;
            }
        }

        final PureTermuxSpider inst = sInstance;
        inst.uiHandler.post(() -> {
            try {
                if (inst.currentMainDialog != null && inst.currentMainDialog.isShowing()) return;
                isDialogShowing = true;
                inst.showUnifiedControlDialog(activity);
            } catch (Throwable ignored) {}
        });
    }
}   