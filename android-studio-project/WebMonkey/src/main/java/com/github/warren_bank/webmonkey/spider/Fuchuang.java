package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Fuchuang {

    private static final String SP = "fc_cache";
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newCachedThreadPool();
    private static final String[] TAB_TITLES = {"🔍 源内搜索", "🕷️ 数据爬取", "🔎 搜索爬取", "🖥️ 终端"};
    private static final int MAX_CACHED = 300;

    private static final long FC_A0 = 0x7B737272L;
    private static final int  FC_X1 = 0x5A;
    private static final int  FC_X2 = 0x10;

    private static volatile boolean sEnabled = false;
    private static int sFabX = -1, sFabY = -1, sCurTab = 0;

    private static WindowManager sWm;
    private static Context sAppCtx;
    private static View sFabView, sPanelView;
    private static boolean sFabViaWm = false, sPanelViaWm = false;
    private static volatile boolean sWatching = false;
    private static volatile Activity sLastAct;
    private static View sActiveOverlay;

    private static volatile boolean sCrawlAuthed = false;
    private static volatile boolean sPermPrompted = false;

    // ★ 当前浮球"借"给的容器
    private static volatile ViewGroup sFabBorrowedParent = null;

    // ★★★ 核心新增：钉住的全屏 Dialog root 及其所属 Activity
    // 只要 Dialog 没有 dismiss，sPinnedRoot 就非空；每次 onActivityResumed 时，
    // 若 sPinnedOwner == 当前 Activity，说明"当前顶层是 Dialog"，浮球必须挂 Dialog 上；
    // 否则挂当前 Activity。
    private static volatile ViewGroup sPinnedRoot = null;
    private static volatile WeakReference<Activity> sPinnedOwnerRef = new WeakReference<>(null);

    private static final View[] sPages = new View[4];
    private static final TextView[] sTabViews = new TextView[4];

    private static TextView sTypeBtn, sSrcBtn;
    private static String sGroupsJson = "";
    private static String sPickedType = "host";
    private static String sPickedKey = "";
    private static String sPickedName = "";

    private static LinearLayout sResultBox1, sCatBox;
    private static HorizontalScrollView sCatScroll;
    private static TextView sStatus1;
    private static EditText sInput1;
    private static String sLastKw = "", sStatusStr = "";
    private static boolean sIsCatMode = false;
    private static String sCatTid = "", sCatTitle = "";
    private static int sCatNextPage = 1;
    private static final List<String[]> sItems1 = new ArrayList<>();
    private static boolean sAutoLoading = false;

    private static WmFcHost sHost;
    public static void attach(WmFcHost h) {
        sHost = h;
        try { FloatAssistant.attach(h); } catch (Throwable ignored) {}
    }
    public static boolean isEnabled() { return sEnabled; }

    // ============================================================
    // 初始化
    // ============================================================
    public static void init(Context ctx) {
        if (ctx == null) return;
        sAppCtx = ctx.getApplicationContext();
        try { sWm = (WindowManager) sAppCtx.getSystemService(Context.WINDOW_SERVICE); }
        catch (Throwable ignored) {}
        try { FloatAssistant.checkAuth(null); } catch (Throwable ignored) {}
        try {
            SharedPreferences sp = sAppCtx.getSharedPreferences(SP, Context.MODE_PRIVATE);
            sEnabled = sp.getBoolean("en", false);
            sFabX = sp.getInt("fx", -1);
            sFabY = sp.getInt("fy", -1);
            sLastKw = sp.getString("kw", "");
            sStatusStr = sp.getString("st", "");
            sIsCatMode = sp.getBoolean("icm", false);
            sCatTid = sp.getString("ctid", "");
            sCatTitle = sp.getString("ctitle", "");
            sCatNextPage = sp.getInt("cnext", 1);
            sCurTab = sp.getInt("tab", 0);
            sPickedType = sp.getString("ptype", "host");
            sPickedKey = sp.getString("pkey", "");
            sPickedName = sp.getString("pname", "");
            sItems1.clear();
            String js = sp.getString("items", "");
            if (!TextUtils.isEmpty(js)) {
                JSONArray arr = new JSONArray(js);
                for (int i = 0; i < arr.length(); i++) {
                    JSONArray it = arr.optJSONArray(i);
                    if (it == null) continue;
                    String[] r = new String[it.length()];
                    for (int j = 0; j < it.length(); j++) r[j] = it.optString(j, "");
                    sItems1.add(r);
                }
            }
        } catch (Throwable ignored) {}
        if (sEnabled) UI.postDelayed(() -> show(sLastAct), 500);
    }

    // ============================================================
    // 对外 API
    // ============================================================
    public static void toggle(Activity act) {
        if (act != null) sLastAct = act;
        sEnabled = !sEnabled;
        if (sAppCtx != null) persist(sAppCtx);
        SpiderLog.log("fc toggle enabled=" + sEnabled);
        if (sEnabled) show(act); else hide();
    }

    public static void show(Activity act) {
        if (act != null && !act.isFinishing()) sLastAct = act;
        if (!sEnabled) return;
        UI.post(() -> {
            try { ensureFabMounted(); startWatchdog(); } catch (Throwable ignored) {}
        });
    }

    public static void hide() {
        UI.post(Fuchuang::closeFloat);
    }

    // ★★★ 关键改动：把"当前顶层是谁"的判断做进去
    public static void onActivityResumed(Activity act) {
        if (act == null || act.isFinishing() || !sEnabled) return;
        sLastAct = act;
        UI.post(() -> {
            try {
                // 有系统悬浮窗权限，走 WM overlay，不受 Activity 切换影响
                if (sFabView != null && sFabViaWm && sFabView.isAttachedToWindow()) {
                    startWatchdog();
                    return;
                }

                // ★ 核心：pinned Dialog 存在且属于当前 Activity → 顶层是 Dialog，挂 Dialog
                Activity pinnedOwner = sPinnedOwnerRef.get();
                ViewGroup pinned = sPinnedRoot;
                if (pinned != null && pinnedOwner == act && pinned.isAttachedToWindow()) {
                    if (sFabBorrowedParent != pinned || sFabView == null || !sFabView.isAttachedToWindow()) {
                        unmountFab();
                        sFabBorrowedParent = null;
                        addFabToRoot(pinned);
                    }
                    startWatchdog();
                    return;
                }

                // 否则：顶层是当前 Activity，挂它自己的 DecorView
                ViewGroup target = null;
                try { target = (ViewGroup) act.getWindow().getDecorView(); } catch (Throwable ignored) {}
                if (target == null) {
                    ensureFabMounted();
                    startWatchdog();
                    return;
                }
                if (sFabBorrowedParent == target && sFabView != null && sFabView.isAttachedToWindow()) {
                    startWatchdog();
                    return;
                }
                attachFabToActivityInternal(act);
                startWatchdog();
            } catch (Throwable ignored) {}
        });
    }

    // ★★★ 新接口：钉住某个全屏 Dialog 的 window
    public static void pinRoot(Window window, Activity ownerAct) {
        if (!sEnabled || window == null) return;
        UI.post(() -> {
            try {
                View decor = window.getDecorView();
                if (!(decor instanceof ViewGroup)) return;
                ViewGroup root = (ViewGroup) decor;
                sPinnedRoot = root;
                sPinnedOwnerRef = new WeakReference<>(ownerAct);
                // 立刻把浮球搬过来
                if (sFabBorrowedParent != root || sFabView == null || !sFabView.isAttachedToWindow()) {
                    unmountFab();
                    sFabBorrowedParent = null;
                    addFabToRoot(root);
                }
            } catch (Throwable ignored) {}
        });
    }

    // ★★★ 新接口：取消钉住，浮球回到默认挂载（当前 Activity 的 DecorView）
    public static void unpinRoot() {
        if (!sEnabled) return;
        UI.post(() -> {
            try {
                sPinnedRoot = null;
                sPinnedOwnerRef = new WeakReference<>(null);
                Activity act = sLastAct;
                if (act != null && !act.isFinishing()) {
                    attachFabToActivityInternal(act);
                } else {
                    ensureFabMounted();
                }
            } catch (Throwable ignored) {}
        });
    }

    // 兼容旧接口
    public static void attachFabToWindow(Window window) {
        Activity a = sLastAct;
        pinRoot(window, a);
    }
    public static void attachFabToActivity(Activity act) {
        if (!sEnabled || act == null || act.isFinishing()) return;
        UI.post(() -> {
            try { attachFabToActivityInternal(act); } catch (Throwable ignored) {}
        });
    }
    public static void detachFabFromWindow() {
        unpinRoot();
    }

    private static void attachFabToActivityInternal(Activity act) {
        try {
            if (act == null || act.isFinishing()) return;
            ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
            if (root == null) return;
            if (sFabBorrowedParent == root && sFabView != null && sFabView.isAttachedToWindow()) return;
            unmountFab();
            sFabBorrowedParent = null;
            addFabToRoot(root);
        } catch (Throwable ignored) {}
    }

    private static void addFabToRoot(ViewGroup root) {
        TextView fab = createFabView();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                dp(52), dp(52), Gravity.TOP | Gravity.START);
        DisplayMetrics dm = sAppCtx.getResources().getDisplayMetrics();
        int fx = sFabX < 0 ? dm.widthPixels - dp(52) - dp(14) : sFabX;
        int fy = sFabY < 0 ? dm.heightPixels * 2 / 5 : sFabY;
        lp.leftMargin = fx;
        lp.topMargin = fy;
        root.addView(fab, lp);
        sFabView = fab;
        sFabViaWm = false;
        sFabBorrowedParent = root;
    }

    // ============================================================
    // 统一关闭流程
    // ============================================================
    private static void closeFloat() {
        sEnabled = false;
        if (sAppCtx != null) persist(sAppCtx);
        stopWatchdog();
        dismissPanel();
        dismissPicker();
        unmountFab();
    }

    // ============================================================
    // 看门狗
    // ============================================================
    private static final Runnable WATCHDOG = new Runnable() {
        @Override public void run() {
            try {
                if (!sEnabled) { sWatching = false; return; }

                ViewGroup pinned = sPinnedRoot;
                Activity pinnedOwner = sPinnedOwnerRef.get();
                Activity top = sLastAct;

                // 如果 pinned Dialog 属于当前 Activity 且仍 attached → 确保浮球在 Dialog 上
                if (pinned != null && pinnedOwner == top && pinned.isAttachedToWindow()) {
                    if (sFabBorrowedParent != pinned || sFabView == null || !sFabView.isAttachedToWindow()) {
                        unmountFab();
                        sFabBorrowedParent = null;
                        addFabToRoot(pinned);
                    }
                } else if (sFabBorrowedParent != null) {
                    if (sFabView == null || !sFabView.isAttachedToWindow()) {
                        sFabBorrowedParent = null;
                        sFabView = null;
                        ensureFabMounted();
                    }
                } else if (sFabView == null || !sFabView.isAttachedToWindow()) {
                    unmountFab();
                    ensureFabMounted();
                }
                if (sPanelView != null && !sPanelView.isAttachedToWindow()) sPanelView = null;
            } catch (Throwable ignored) {}
            if (sEnabled) UI.postDelayed(this, 500);
        }
    };

    private static void startWatchdog() {
        if (sWatching) return;
        sWatching = true;
        UI.removeCallbacks(WATCHDOG);
        UI.post(WATCHDOG);
    }
    private static void stopWatchdog() {
        sWatching = false;
        UI.removeCallbacks(WATCHDOG);
    }

    // ============================================================
    // 悬浮球挂载
    // ============================================================
    private static void ensureFabMounted() {
        if (!sEnabled) return;
        // 诊断：先记一行，看看挂载有没有被走到、为什么提前返回。
        // sFabView 已挂在别的 Activity 的 DecorView 上时，isAttachedToWindow
        // 仍可能为 true，但当前页看不到球——这种情况要强制重挂。
        Activity act = sLastAct;
        ViewGroup curRoot = null;
        try {
            if (act != null && !act.isFinishing()) curRoot = (ViewGroup) act.getWindow().getDecorView();
        } catch (Throwable ignored) {}
        SpiderLog.log("fc mount try borrowed=" + (sFabBorrowedParent != null)
                + " fabAttached=" + (sFabView != null && sFabView.isAttachedToWindow())
                + " fabParentIsCur=" + (sFabView != null && sFabView.getParent() == curRoot)
                + " act=" + (act == null ? "null" : act.getClass().getSimpleName()));
        if (sFabBorrowedParent != null) return;
        if (sFabView != null && sFabView.isAttachedToWindow()
                && sFabView.getParent() == curRoot) return;
        // 球挂在旧页面上或根本没挂：先卸掉，再重新挂到当前页。
        if (sFabView != null) {
            try { unmountFab(); } catch (Throwable ignored) {}
            sFabView = null;
        }
        mountFab();
        SpiderLog.log("fc mount fab=" + (sFabView != null && sFabView.isAttachedToWindow())
                + " viaWm=" + sFabViaWm + " x=" + sFabX + " y=" + sFabY);
    }

    private static void mountFab() {
        if (sAppCtx == null) return;
        // 优先 pinned Dialog
        ViewGroup pinned = sPinnedRoot;
        Activity pinnedOwner = sPinnedOwnerRef.get();
        if (pinned != null && pinnedOwner == sLastAct && pinned.isAttachedToWindow()) {
            addFabToRoot(pinned);
            return;
        }
        // 系统级 overlay
        if (canUseOverlay(sAppCtx) && sWm != null) {
            try { mountFabViaWm(); return; } catch (Throwable ignored) {}
        }
        // 挂当前 Activity DecorView
        Activity act = sLastAct;
        if (act != null && !act.isFinishing()) {
            ViewGroup root = null;
            try { root = (ViewGroup) act.getWindow().getDecorView(); } catch (Throwable ignored) {}
            if (root != null) {
                addFabToRoot(root);
                return;
            }
            mountFabToDecor(act);
        }
    }

    private static boolean canUseOverlay(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        try { return Settings.canDrawOverlays(ctx); } catch (Throwable ignored) {}
        return false;
    }

    private static void mountFabViaWm() {
        TextView fab = createFabView();
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                dp(52), dp(52), type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        DisplayMetrics dm = sAppCtx.getResources().getDisplayMetrics();
        if (sFabX < 0) sFabX = dm.widthPixels - dp(52) - dp(14);
        if (sFabY < 0) sFabY = dm.heightPixels * 2 / 5;
        lp.x = sFabX; lp.y = sFabY;
        sWm.addView(fab, lp);
        sFabView = fab; sFabViaWm = true;
    }

    private static void mountFabToDecor(Activity act) {
        try {
            ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
            for (int i = 0; i < root.getChildCount(); i++) {
                View c = root.getChildAt(i);
                if (c.getTag() != null && "fc_fab".equals(c.getTag())) return;
            }
            TextView fab = createFabView();
            fab.setTag("fc_fab");
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    dp(52), dp(52), Gravity.TOP | Gravity.START);
            DisplayMetrics dm = act.getResources().getDisplayMetrics();
            if (sFabX < 0) sFabX = dm.widthPixels - dp(52) - dp(14);
            if (sFabY < 0) sFabY = dm.heightPixels * 2 / 5;
            lp.leftMargin = sFabX; lp.topMargin = sFabY;
            root.addView(fab, lp);
            sFabView = fab; sFabViaWm = false;
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("unchecked")
    private static void unmountFab() {
        View fab = sFabView;
        sFabView = null;
        if (fab == null) { sFabViaWm = false; return; }
        if (sFabViaWm && sWm != null) {
            try { sWm.removeViewImmediate(fab); } catch (Throwable ignored) {}
        }
        try {
            ViewParent p = fab.getParent();
            if (p instanceof ViewGroup) ((ViewGroup) p).removeView(fab);
        } catch (Throwable ignored) {}
        try {
            Class<?> wmgClass = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgClass.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field viewsField = wmgClass.getDeclaredField("mViews");
            viewsField.setAccessible(true);
            List<View> views = (List<View>) viewsField.get(wmg);
            if (views != null) {
                for (View v : views) {
                    if (v instanceof ViewGroup) {
                        ViewGroup vg = (ViewGroup) v;
                        for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                            if (vg.getChildAt(i) == fab) {
                                try { vg.removeViewAt(i); } catch (Throwable ignored) {}
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        sFabViaWm = false;
    }

    private static TextView createFabView() {
        final TextView fab = new TextView(sAppCtx);
        fab.setText("🔍"); fab.setTextSize(20);
        fab.setGravity(Gravity.CENTER);
        fab.setClickable(true); fab.setFocusable(true);
        fab.setElevation(dp(10));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#1565C0"), Color.parseColor("#0D8ECF")});
        bg.setShape(GradientDrawable.OVAL);
        bg.setStroke(dp(2), Color.argb(200, 100, 220, 255));
        fab.setBackground(bg);
        fab.setOnClickListener(v -> showPanel());

        fab.setOnTouchListener(new View.OnTouchListener() {
            float dX, dY; int sL, sT; boolean moved, fired; Runnable lr;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: {
                        dX = e.getRawX(); dY = e.getRawY();
                        try {
                            if (sFabViaWm) {
                                WindowManager.LayoutParams wp = (WindowManager.LayoutParams) v.getLayoutParams();
                                sL = wp.x; sT = wp.y;
                            } else {
                                FrameLayout.LayoutParams fp = (FrameLayout.LayoutParams) v.getLayoutParams();
                                sL = fp.leftMargin; sT = fp.topMargin;
                            }
                        } catch (Throwable ignored) {}
                        moved = false; fired = false;
                        lr = () -> {
                            if (!moved && !fired) {
                                fired = true;
                                closeFloat();
                                toast("已关闭搜索浮窗");
                            }
                        };
                        v.postDelayed(lr, 800);
                        break;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getRawX() - dX, dy = e.getRawY() - dY;
                        if (Math.abs(dx) > 14 || Math.abs(dy) > 14) {
                            moved = true;
                            if (lr != null) v.removeCallbacks(lr);
                        }
                        if (!moved) break;
                        try {
                            if (sFabViaWm && sWm != null) {
                                WindowManager.LayoutParams wp = (WindowManager.LayoutParams) v.getLayoutParams();
                                DisplayMetrics dm = sAppCtx.getResources().getDisplayMetrics();
                                wp.x = clamp(sL + (int) dx, 0, Math.max(0, dm.widthPixels - v.getWidth()));
                                wp.y = clamp(sT + (int) dy, 0, Math.max(0, dm.heightPixels - v.getHeight()));
                                sWm.updateViewLayout(v, wp);
                            } else {
                                ViewGroup p = (ViewGroup) v.getParent();
                                FrameLayout.LayoutParams fp = (FrameLayout.LayoutParams) v.getLayoutParams();
                                fp.leftMargin = clamp(sL + (int) dx, 0, Math.max(0, p.getWidth() - v.getWidth()));
                                fp.topMargin = clamp(sT + (int) dy, 0, Math.max(0, p.getHeight() - v.getHeight()));
                                p.updateViewLayout(v, fp);
                            }
                        } catch (Throwable ignored) {}
                        break;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        if (lr != null) v.removeCallbacks(lr);
                        if (fired) break;
                        if (moved) {
                            try {
                                if (sFabViaWm) {
                                    WindowManager.LayoutParams wp = (WindowManager.LayoutParams) v.getLayoutParams();
                                    sFabX = wp.x; sFabY = wp.y;
                                } else {
                                    FrameLayout.LayoutParams fp = (FrameLayout.LayoutParams) v.getLayoutParams();
                                    sFabX = fp.leftMargin; sFabY = fp.topMargin;
                                }
                                if (sAppCtx != null) persist(sAppCtx);
                            } catch (Throwable ignored) {}
                        } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                            v.performClick();
                        }
                        break;
                    }
                }
                return true;
            }
        });
        return fab;
    }

    // ============================================================
    // 面板
    // ============================================================
    private static void showPanel() {
        UI.post(() -> {
            try {
                dismissPanel(); dismissPicker();
                View view = buildPanelView();
                if (view == null) return;

                if (canUseOverlay(sAppCtx) && sWm != null) {
                    try {
                        int type = Build.VERSION.SDK_INT >= 26
                                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                                : WindowManager.LayoutParams.TYPE_PHONE;
                        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                                WindowManager.LayoutParams.MATCH_PARENT,
                                WindowManager.LayoutParams.MATCH_PARENT, type,
                                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                        | WindowManager.LayoutParams.FLAG_DIM_BEHIND
                                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                                PixelFormat.TRANSLUCENT);
                        lp.gravity = Gravity.TOP | Gravity.START;
                        lp.dimAmount = 0.4f;
                        sWm.addView(view, lp);
                        sPanelView = view; sPanelViaWm = true;
                        return;
                    } catch (Throwable ignored) {}
                }
                if (sFabBorrowedParent != null) {
                    try {
                        sFabBorrowedParent.addView(view, new ViewGroup.LayoutParams(-1, -1));
                        sPanelView = view; sPanelViaWm = false;
                        return;
                    } catch (Throwable ignored) {}
                }
                Activity act = sLastAct;
                if (act == null || act.isFinishing()) return;
                ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
                root.addView(view, new ViewGroup.LayoutParams(-1, -1));
                sPanelView = view; sPanelViaWm = false;
            } catch (Throwable ignored) {}
        });
    }

    private static void dismissPanel() {
        try {
            if (sPanelView != null) {
                if (sPanelViaWm && sWm != null) {
                    try { sWm.removeViewImmediate(sPanelView); } catch (Throwable ignored) {}
                } else {
                    ViewParent p = sPanelView.getParent();
                    if (p instanceof ViewGroup) try { ((ViewGroup) p).removeView(sPanelView); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        sPanelView = null; sPanelViaWm = false;
        sResultBox1 = null; sCatBox = null; sCatScroll = null;
        sStatus1 = null; sInput1 = null;
        sTypeBtn = null; sSrcBtn = null;
        sAutoLoading = false;
        sCrawlAuthed = false;
    }

    private static View buildPanelView() {
        if (sCurTab == 2 && !sCrawlAuthed) sCurTab = 0;

        int sw = sAppCtx.getResources().getDisplayMetrics().widthPixels;
        int sh = sAppCtx.getResources().getDisplayMetrics().heightPixels;

        FrameLayout panel = new FrameLayout(sAppCtx);
        panel.setBackgroundColor(Color.argb(90, 0, 0, 20));
        panel.setClickable(true);
        panel.setOnClickListener(v -> dismissPanel());

        LinearLayout card = new LinearLayout(sAppCtx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable cb = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.argb(250, 22, 32, 55), Color.argb(250, 35, 52, 88)});
        cb.setCornerRadius(dp(18));
        cb.setStroke(dp(1), Color.argb(180, 100, 160, 240));
        card.setBackground(cb);
        card.setClickable(true);
        card.setOnClickListener(v -> {});

        sTypeBtn = new TextView(sAppCtx);
        sTypeBtn.setText("📺 宿主 ▼");
        sTypeBtn.setTextSize(13);
        sTypeBtn.setTextColor(Color.parseColor("#90CAF9"));
        sTypeBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        sTypeBtn.setBackground(round(dp(12), Color.argb(60, 25, 70, 140),
                dp(1), Color.argb(140, 90, 160, 230)));
        sTypeBtn.setSingleLine(true);
        sTypeBtn.setOnClickListener(v -> showTypePicker());

        sSrcBtn = new TextView(sAppCtx);
        sSrcBtn.setText("选择源 ▼");
        sSrcBtn.setTextSize(13);
        sSrcBtn.setTextColor(Color.parseColor("#FFD58A"));
        sSrcBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        sSrcBtn.setBackground(round(dp(12), Color.argb(60, 90, 70, 25),
                dp(1), Color.argb(140, 220, 180, 90)));
        sSrcBtn.setSingleLine(true);
        sSrcBtn.setMaxWidth(dp(130));
        sSrcBtn.setEllipsize(TextUtils.TruncateAt.END);
        sSrcBtn.setOnClickListener(v -> showSrcPicker());

        TextView refreshBtn = new TextView(sAppCtx);
        refreshBtn.setText("🌐");
        refreshBtn.setTextSize(16);
        refreshBtn.setTextColor(Color.parseColor("#90CAF9"));
        refreshBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        refreshBtn.setBackground(round(dp(12), Color.argb(60, 25, 70, 140),
                dp(1), Color.argb(140, 90, 160, 230)));
        refreshBtn.setOnClickListener(v -> {
            if (TextUtils.isEmpty(sPickedKey)) { toast("请先选择源"); return; }
            hostSwitchSourceOne(sPickedType, sPickedKey, sPickedName);
            onSourceSwitched();
            toast("已切换到【" + sPickedName + "】");
        });

        TextView close = new TextView(sAppCtx);
        close.setText("✕");
        close.setTextColor(Color.argb(220, 255, 160, 160));
        close.setTextSize(18);
        close.setPadding(dp(8), 0, 0, 0);
        close.setOnClickListener(v -> dismissPanel());

        LinearLayout header = new LinearLayout(sAppCtx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(sTypeBtn, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, -2, 1f);
        sbLp.leftMargin = dp(6);
        header.addView(sSrcBtn, sbLp);
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(-2, -2);
        rbLp.leftMargin = dp(6);
        header.addView(refreshBtn, rbLp);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(-2, -2);
        cbLp.leftMargin = dp(6);
        header.addView(close, cbLp);
        card.addView(header);

        HorizontalScrollView tabScroll = new HorizontalScrollView(sAppCtx);
        tabScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabBar = new LinearLayout(sAppCtx);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(tabBar);
        for (int i = 0; i < TAB_TITLES.length; i++) {
            final int idx = i;
            TextView tab = new TextView(sAppCtx);
            tab.setText(TAB_TITLES[i]);
            // 2026-12-05：四个页签必须一屏全显示——页签条横滑在浮窗面板里
            // 滑不动（顶栏也一样），第四个“🖥️ 终端”会被挡在屏外看不到。
            // 字 13→12、左右内边距 14→8、间距 6→4，四个刚好挤进一屏。
            tab.setTextSize(12);
            tab.setPadding(dp(8), dp(7), dp(8), dp(7));
            tab.setClickable(true);
            tab.setOnClickListener(v -> switchTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(4);
            tabBar.addView(tab, lp);
            sTabViews[i] = tab;
        }
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(-1, -2);
        tabLp.topMargin = dp(10);
        card.addView(tabScroll, tabLp);

        try { FloatAssistant.attach(sHost); } catch (Throwable ignored) {}
        String currentKey = hostCurrentKey();
        try { FloatAssistant.updateCurrentSite(currentKey); } catch (Throwable ignored) {}

        FrameLayout ctn = new FrameLayout(sAppCtx);
        sPages[0] = buildSearchPage();
        try {
            sPages[1] = FloatAssistant.buildCrawlPage(sLastAct, currentKey);
        } catch (Throwable t) {
            sPages[1] = buildErrorPage("数据爬取加载失败：" + t.getMessage());
        }
        try {
            sPages[2] = FloatAssistant.buildSearchCrawlPage(sLastAct, currentKey);
        } catch (Throwable t) {
            sPages[2] = buildErrorPage("搜索爬取加载失败：" + t.getMessage());
        }
        // 终端页：三页全在 PureTermuxSpider 里（脚本调试/服务托管/实时终端），
        // 这里只放一个入口按钮，点它打开终端面板（全屏对话框盖在浮窗面板上）。
        sPages[3] = buildTermuxPage();
        for (int i = 0; i < sPages.length; i++) {
            sPages[i].setVisibility(i == sCurTab ? View.VISIBLE : View.GONE);
            ctn.addView(sPages[i], new FrameLayout.LayoutParams(-1, -1));
        }
        LinearLayout.LayoutParams ctnLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        ctnLp.topMargin = dp(8);
        card.addView(ctn, ctnLp);

        panel.addView(card, new FrameLayout.LayoutParams(
                (int)(sw * 0.94f), (int)(sh * 0.88f), Gravity.CENTER));

        if (!sItems1.isEmpty()) {
            fillResultRows(sItems1, 0);
            if (sIsCatMode && sCatNextPage > 1 && !TextUtils.isEmpty(sCatTid))
                addLoadMore(sCatTitle, sCatNextPage);
        }
        if (sStatus1 != null)
            sStatus1.setText(TextUtils.isEmpty(sStatusStr)
                    ? "📌 当前源：" + curSourceName()
                    : sStatusStr);

        refreshTabStyles();
        loadCategories();
        preloadGroupsAndRestore();

        if (sInput1 != null) {
            sInput1.postDelayed(() -> {
                try {
                    sInput1.requestFocus();
                    InputMethodManager imm = (InputMethodManager)
                            sAppCtx.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(sInput1, InputMethodManager.SHOW_IMPLICIT);
                } catch (Throwable ignored) {}
            }, 150);
        }
        return panel;
    }

    private static View buildTermuxPage() {
        LinearLayout page = new LinearLayout(sAppCtx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        page.setPadding(dp(20), dp(20), dp(20), dp(20));
        TextView tv = new TextView(sAppCtx);
        tv.setText("🖥️ Termux 超级控制台\n\n脚本调试：应用内终端，跑 shell / Python、测源接口\n服务托管：服务列表、启停、端口、日志\n实时终端：连 ttyd（127.0.0.1:7681），要先在真 Termux 里跑起 ttyd");
        tv.setTextColor(Color.argb(220, 200, 220, 255));
        tv.setTextSize(14);
        tv.setGravity(Gravity.CENTER);
        page.addView(tv);
        Button btn = new Button(sAppCtx);
        btn.setText("打开终端");
        btn.setTextSize(15);
        btn.setTextColor(Color.WHITE);
        btn.setBackground(round(dp(12), Color.parseColor("#1E88E5"), 0, 0));
        btn.setPadding(dp(28), dp(10), dp(28), dp(10));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.topMargin = dp(18);
        bp.gravity = Gravity.CENTER;
        btn.setOnClickListener(v -> {
            try {
                Activity act = sLastAct;
                if (act != null && !act.isFinishing()) {
                    PureTermuxSpider.launchPanel(act);
                }
            } catch (Throwable ignored) {}
        });
        page.addView(btn, bp);
        return page;
    }

    private static View buildErrorPage(String msg) {
        LinearLayout page = new LinearLayout(sAppCtx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        TextView tv = new TextView(sAppCtx);
        tv.setText("❌ " + msg);
        tv.setTextColor(Color.argb(220, 255, 160, 160));
        tv.setTextSize(14);
        tv.setPadding(dp(20), dp(20), dp(20), dp(20));
        page.addView(tv);
        return page;
    }

    private static void preloadGroupsAndRestore() {
        WORKER.execute(() -> {
            String json = "";
            try { if (sHost != null) json = sHost.fcGroupedSources(); }
            catch (Throwable ignored) {}
            final String fj = json;
            UI.post(() -> {
                if (TextUtils.isEmpty(fj)) return;
                sGroupsJson = fj;
                try {
                    JSONObject root = new JSONObject(fj);
                    String curType = root.optString("currentType", "host");
                    String curKey = root.optString("currentKey", "");
                    String curName = root.optString("currentName", "");
                    if (TextUtils.isEmpty(sPickedKey)) {
                        sPickedType = curType;
                        sPickedKey = curKey;
                        sPickedName = TextUtils.isEmpty(curName) ? curKey : curName;
                    }
                    updateTypeBtnByCode(sPickedType);
                    if (sSrcBtn != null) {
                        sSrcBtn.setText((TextUtils.isEmpty(sPickedName) ? "选择源" : sPickedName) + " ▼");
                    }
                } catch (Throwable ignored) {}
            });
        });
    }

    private static String typeIcon(String code) {
        if ("py".equals(code)) return "🐍";
        if ("js".equals(code)) return "📜";
        if ("cj".equals(code)) return "🕸️";
        if ("xl".equals(code)) return "⚡";
        return "📺";
    }

    private static String typeShort(String code) {
        if ("py".equals(code)) return "Python";
        if ("js".equals(code)) return "JS";
        if ("cj".equals(code)) return "采集";
        if ("xl".equals(code)) return "额外";
        return "宿主";
    }

    private static void updateTypeBtnByCode(String code) {
        if (sTypeBtn == null) return;
        sTypeBtn.setText(typeIcon(code) + " " + typeShort(code) + " ▼");
    }

    private static void showTypePicker() {
        WORKER.execute(() -> {
            String json = sGroupsJson;
            if (TextUtils.isEmpty(json)) {
                try { if (sHost != null) json = sHost.fcGroupedSources(); }
                catch (Throwable ignored) {}
            }
            final String fj = json;
            UI.post(() -> {
                if (TextUtils.isEmpty(fj)) { toast("无可用源"); return; }
                sGroupsJson = fj;
                try {
                    JSONObject root = new JSONObject(fj);
                    JSONArray groups = root.optJSONArray("groups");
                    if (groups == null || groups.length() == 0) { toast("无可用源"); return; }
                    final List<String> codes = new ArrayList<>();
                    List<String> names = new ArrayList<>();
                    for (int i = 0; i < groups.length(); i++) {
                        JSONObject g = groups.getJSONObject(i);
                        String type = g.optString("type");
                        codes.add(type);
                        JSONArray sites = g.optJSONArray("sites");
                        int n = sites == null ? 0 : sites.length();
                        names.add(typeIcon(type) + " " + typeShort(type) + "  （" + n + " 个源）");
                    }
                    showSimplePicker("🔀 选择线路（源类型）", names, idx -> {
                        sPickedType = codes.get(idx);
                        updateTypeBtnByCode(sPickedType);
                        UI.postDelayed(Fuchuang::showSrcPicker, 200);
                    });
                } catch (Throwable ignored) {}
            });
        });
    }

    private static void showSrcPicker() {
        WORKER.execute(() -> {
            String json = sGroupsJson;
            if (TextUtils.isEmpty(json)) {
                try { if (sHost != null) json = sHost.fcGroupedSources(); }
                catch (Throwable ignored) {}
            }
            final String fj = json;
            UI.post(() -> {
                if (TextUtils.isEmpty(fj)) return;
                try {
                    JSONObject root = new JSONObject(fj);
                    JSONArray groups = root.optJSONArray("groups");
                    if (groups == null) return;
                    JSONArray sites = null;
                    for (int i = 0; i < groups.length(); i++) {
                        JSONObject g = groups.getJSONObject(i);
                        if (sPickedType.equals(g.optString("type"))) {
                            sites = g.optJSONArray("sites");
                            break;
                        }
                    }
                    if (sites == null || sites.length() == 0) { toast("该线路下没有源"); return; }
                    final List<String> keys = new ArrayList<>();
                    List<String> names = new ArrayList<>();
                    for (int i = 0; i < sites.length(); i++) {
                        JSONObject o = sites.getJSONObject(i);
                        keys.add(o.optString("key"));
                        names.add(o.optString("name", o.optString("key")));
                    }
                    String title = "📄 " + typeIcon(sPickedType) + " " + typeShort(sPickedType) + " · 选择源";
                    showSimplePicker(title, names, idx -> {
                        sPickedKey = keys.get(idx);
                        sPickedName = names.get(idx);
                        if (sSrcBtn != null) sSrcBtn.setText(sPickedName + " ▼");
                        if (sAppCtx != null) persistPick(sAppCtx);
                        hostSwitchSourceOne(sPickedType, sPickedKey, sPickedName);
                        onSourceSwitched();
                        toast("已切换到【" + sPickedName + "】");
                    });
                } catch (Throwable ignored) {}
            });
        });
    }

    private interface PickerCallback { void onPick(int idx); }

    private static void showSimplePicker(String title, List<String> items, PickerCallback cb) {
        UI.post(() -> {
            try {
                dismissPicker();
                View view = buildPickerView(title, items, cb);
                if (view == null) return;
                sActiveOverlay = view;
                mountOverlay(view, 0.55f);
            } catch (Throwable ignored) {}
        });
    }

    private static View buildPickerView(String title, List<String> items, final PickerCallback cb) {
        FrameLayout overlay = new FrameLayout(sAppCtx);
        overlay.setBackgroundColor(Color.argb(150, 0, 0, 0));
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> dismissPicker());

        LinearLayout card = new LinearLayout(sAppCtx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.argb(250, 22, 32, 55), Color.argb(250, 35, 52, 88)});
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.argb(180, 100, 160, 240));
        card.setBackground(bg);
        card.setClickable(true);
        card.setOnClickListener(v -> {});

        TextView t = new TextView(sAppCtx);
        t.setText(title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(t);

        ScrollView sv = new ScrollView(sAppCtx);
        LinearLayout list = new LinearLayout(sAppCtx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ViewGroup.LayoutParams(-1, -2));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        svLp.topMargin = dp(8);
        card.addView(sv, svLp);

        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            TextView row = new TextView(sAppCtx);
            row.setText(items.get(i));
            row.setTextColor(Color.WHITE);
            row.setTextSize(13);
            row.setPadding(dp(12), dp(11), dp(12), dp(11));
            row.setBackground(round(dp(10), Color.argb(60, 60, 90, 150),
                    dp(1), Color.argb(100, 120, 160, 220)));
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> {
                dismissPicker();
                if (cb != null) cb.onPick(idx);
            });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
            rLp.topMargin = dp(6);
            list.addView(row, rLp);
        }

        TextView cancel = new TextView(sAppCtx);
        cancel.setText("取消");
        cancel.setTextColor(Color.argb(220, 200, 200, 200));
        cancel.setTextSize(13);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(12), 0, dp(6));
        cancel.setOnClickListener(v -> dismissPicker());
        card.addView(cancel);

        overlay.addView(card, new FrameLayout.LayoutParams(
                (int)(sAppCtx.getResources().getDisplayMetrics().widthPixels * 0.82f),
                (int)(sAppCtx.getResources().getDisplayMetrics().heightPixels * 0.62f),
                Gravity.CENTER));
        return overlay;
    }

    private static void dismissPicker() {
        View v = sActiveOverlay;
        sActiveOverlay = null;
        if (v == null) return;
        try {
            ViewParent p = v.getParent();
            if (p instanceof ViewGroup) {
                ((ViewGroup) p).removeView(v);
            } else if (sWm != null) {
                try { sWm.removeViewImmediate(v); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static void onSourceSwitched() {
        sItems1.clear(); sStatusStr = "";
        sIsCatMode = false; sCatTid = ""; sCatTitle = ""; sCatNextPage = 1;
        if (sCatScroll != null) sCatScroll.setVisibility(View.VISIBLE);
        if (sResultBox1 != null) sResultBox1.removeAllViews();
        if (sCatBox != null) sCatBox.removeAllViews();
        setStatus1("✅ 已切换到【" + sPickedName + "】");
        if (sAppCtx != null) persistCache(sAppCtx);
        loadCategories();
    }

    private static void persistPick(Context c) {
        if (c == null) return;
        c.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                .putString("ptype", sPickedType)
                .putString("pkey", sPickedKey)
                .putString("pname", sPickedName).apply();
    }

    private static void switchTab(int idx) {
        if (idx == 2 && !sCrawlAuthed) {
            showPwdDialog(() -> doSwitchTab(2));
            return;
        }
        doSwitchTab(idx);
    }

    private static void doSwitchTab(int idx) {
        sCurTab = idx;
        if (sAppCtx != null) persist(sAppCtx);
        for (int i = 0; i < sPages.length; i++) {
            if (sPages[i] != null) sPages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }
        refreshTabStyles();
    }

    private static void refreshTabStyles() {
        for (int i = 0; i < sTabViews.length; i++) {
            TextView tab = sTabViews[i];
            if (tab == null) continue;
            boolean sel = i == sCurTab;
            tab.setTextColor(sel ? Color.parseColor("#40FFB0") : Color.argb(200, 200, 220, 255));
            tab.setBackground(round(dp(14),
                    sel ? Color.argb(120, 30, 136, 229) : Color.argb(40, 255, 255, 255),
                    dp(1), Color.argb(80, 150, 180, 255)));
        }
    }

    private static boolean fcVerify(CharSequence s) {
        if (s == null || s.length() != 4) return false;
        long blob = FC_A0;
        for (int i = 3; i >= 0; i--) {
            int enc = (int) (blob & 0xFF);
            blob >>= 8;
            int plain = ((enc - FC_X2) ^ FC_X1) & 0xFF;
            if (s.charAt(i) != plain) return false;
        }
        return true;
    }

    private static void showPwdDialog(final Runnable onOk) {
        UI.post(() -> {
            try {
                dismissPicker();
                View view = buildPwdView(onOk);
                if (view == null) return;
                sActiveOverlay = view;
                mountOverlay(view, 0.55f);
            } catch (Throwable ignored) {}
        });
    }

    private static View buildPwdView(final Runnable onOk) {
        FrameLayout overlay = new FrameLayout(sAppCtx);
        overlay.setBackgroundColor(Color.argb(150, 0, 0, 0));
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> dismissPicker());

        LinearLayout card = new LinearLayout(sAppCtx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(16));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.argb(250, 22, 32, 55), Color.argb(250, 35, 52, 88)});
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.argb(180, 100, 160, 240));
        card.setBackground(bg);
        card.setClickable(true);
        card.setOnClickListener(v -> {});

        TextView title = new TextView(sAppCtx);
        title.setText("🔒 搜索爬取");
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        TextView tip = new TextView(sAppCtx);
        tip.setText("该功能需要密码，请输入后继续");
        tip.setTextColor(Color.argb(200, 190, 210, 240));
        tip.setTextSize(12);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(-1, -2);
        tipLp.topMargin = dp(6);
        card.addView(tip, tipLp);

        final EditText pwd = new EditText(sAppCtx);
        pwd.setHint("请输入密码");
        pwd.setHintTextColor(Color.argb(120, 160, 190, 230));
        pwd.setTextColor(Color.WHITE);
        pwd.setTextSize(16);
        pwd.setSingleLine(true);
        pwd.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pwd.setImeOptions(EditorInfo.IME_ACTION_DONE);
        pwd.setPadding(dp(12), dp(9), dp(12), dp(9));
        pwd.setBackground(round(dp(12), Color.argb(60, 40, 70, 130),
                dp(1), Color.argb(120, 90, 150, 220)));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-1, -2);
        pLp.topMargin = dp(12);
        card.addView(pwd, pLp);

        final Runnable submit = () -> {
            String v = pwd.getText().toString().trim();
            if (fcVerify(v)) {
                sCrawlAuthed = true;
                dismissPicker();
                if (onOk != null) UI.post(onOk);
            } else {
                pwd.setText("");
                toast("❌ 密码错误，请重新输入");
            }
        };

        pwd.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { submit.run(); return true; }
            return false;
        });

        TextView cancel = new TextView(sAppCtx);
        cancel.setText("取消");
        cancel.setTextColor(Color.argb(220, 200, 200, 200));
        cancel.setTextSize(14);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(18), dp(11), dp(18), dp(11));
        cancel.setClickable(true); cancel.setFocusable(true);
        cancel.setBackground(round(dp(12), Color.argb(60, 90, 90, 110),
                dp(1), Color.argb(100, 160, 160, 180)));
        cancel.setOnClickListener(v -> dismissPicker());

        TextView ok = new TextView(sAppCtx);
        ok.setText("确定");
        ok.setTextColor(Color.WHITE);
        ok.setTextSize(14);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(dp(18), dp(11), dp(18), dp(11));
        ok.setClickable(true); ok.setFocusable(true);
        ok.setBackground(round2(dp(12),
                new int[]{Color.parseColor("#1E88E5"), Color.parseColor("#29B6F6")}, 0, 0));
        ok.setOnClickListener(v -> submit.run());

        LinearLayout btnRow = new LinearLayout(sAppCtx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
        bLp.leftMargin = dp(8);
        btnRow.addView(cancel);
        btnRow.addView(ok, bLp);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.topMargin = dp(16);
        card.addView(btnRow, rowLp);

        overlay.addView(card, new FrameLayout.LayoutParams(
                (int)(sAppCtx.getResources().getDisplayMetrics().widthPixels * 0.78f),
                -2, Gravity.CENTER));

        pwd.postDelayed(() -> {
            try {
                pwd.requestFocus();
                InputMethodManager imm = (InputMethodManager)
                        sAppCtx.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(pwd, InputMethodManager.SHOW_IMPLICIT);
            } catch (Throwable ignored) {}
        }, 200);

        return overlay;
    }

    private static void mountOverlay(View view, float dim) {
        if (view == null || sAppCtx == null) return;
        if (sFabBorrowedParent != null) {
            try {
                sFabBorrowedParent.addView(view, new ViewGroup.LayoutParams(-1, -1));
                return;
            } catch (Throwable ignored) {}
        }
        if (canUseOverlay(sAppCtx) && sWm != null) {
            try {
                int type = Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT, type,
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_DIM_BEHIND
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.dimAmount = dim;
                sWm.addView(view, lp);
                return;
            } catch (Throwable ignored) {}
        }
        Activity act = sLastAct;
        if (act == null || act.isFinishing()) return;
        try {
            ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
            root.addView(view, new ViewGroup.LayoutParams(-1, -1));
        } catch (Throwable ignored) {}
    }

    private static String hostCurrentKey() {
        if (sHost == null) return "";
        try { return sHost.fcCurrentSourceKey(); } catch (Throwable t) { return ""; }
    }
    private static String curSourceName() {
        if (sHost == null) return "";
        try { return sHost.fcCurrentSourceName(); } catch (Throwable t) { return ""; }
    }
    private static String hostSearch(String kw) {
        if (sHost == null) return "{\"list\":[]}";
        try { return sHost.fcSearch(kw); } catch (Throwable t) { return "{\"list\":[]}"; }
    }
    private static String hostHome() {
        if (sHost == null) return "{\"class\":[]}";
        try { return sHost.fcHome(); } catch (Throwable t) { return "{\"class\":[]}"; }
    }
    private static String hostCategory(String tid, String pg) {
        if (sHost == null) return "{\"list\":[]}";
        try { return sHost.fcCategory(tid, pg); } catch (Throwable t) { return "{\"list\":[]}"; }
    }
    private static void hostOpenDetail(String id, String name, String pic) {
        if (sHost == null) return;
        try {
            Activity act = sLastAct;
            if (act == null) return;
            sHost.fcOpenDetail(act, id, name, pic);
        } catch (Throwable ignored) {}
    }
    private static void hostSwitchSourceOne(String type, String key, String name) {
        if (sHost == null) return;
        try { sHost.fcSwitchSourceOne(type, key, name); } catch (Throwable ignored) {}
    }

    private static View buildSearchPage() {
        LinearLayout page = new LinearLayout(sAppCtx);
        page.setOrientation(LinearLayout.VERTICAL);

        sInput1 = new EditText(sAppCtx);
        sInput1.setText(sLastKw);
        sInput1.setSelection(sInput1.getText().length());
        sInput1.setHint("输入片名搜索…");
        sInput1.setHintTextColor(Color.argb(120, 160, 190, 230));
        sInput1.setTextColor(Color.WHITE);
        sInput1.setTextSize(14);
        sInput1.setSingleLine(true);
        sInput1.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        sInput1.setPadding(dp(12), dp(9), dp(12), dp(9));
        sInput1.setBackground(round(dp(12), Color.argb(60, 40, 70, 130),
                dp(1), Color.argb(120, 90, 150, 220)));

        TextView clearBtn = new TextView(sAppCtx);
        clearBtn.setText("🗑"); clearBtn.setTextSize(16);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        clearBtn.setBackground(round(dp(12), Color.argb(60, 120, 40, 40),
                dp(1), Color.argb(100, 200, 80, 80)));
        clearBtn.setOnClickListener(v -> clearCache());

        TextView okBtn = new TextView(sAppCtx);
        okBtn.setText("🔍 搜索"); okBtn.setTextColor(Color.WHITE);
        okBtn.setTextSize(14); okBtn.setGravity(Gravity.CENTER);
        okBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        okBtn.setBackground(round2(dp(12),
                new int[]{Color.parseColor("#1E88E5"), Color.parseColor("#29B6F6")}, 0, 0));
        okBtn.setOnClickListener(v -> doSearch());

        LinearLayout inputRow = new LinearLayout(sAppCtx);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.addView(sInput1, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(-2, -2);
        c1.leftMargin = dp(6);
        inputRow.addView(clearBtn, c1);
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(-2, -2);
        c2.leftMargin = dp(6);
        inputRow.addView(okBtn, c2);
        page.addView(inputRow);

        sInput1.setOnEditorActionListener((v, a, ev) -> {
            if (a == EditorInfo.IME_ACTION_SEARCH) { doSearch(); return true; }
            return false;
        });

        sCatBox = new LinearLayout(sAppCtx);
        sCatBox.setOrientation(LinearLayout.HORIZONTAL);
        sCatScroll = new HorizontalScrollView(sAppCtx);
        sCatScroll.setHorizontalScrollBarEnabled(false);
        sCatScroll.addView(sCatBox, new ViewGroup.LayoutParams(-2, -2));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(8);
        page.addView(sCatScroll, clp);

        sStatus1 = new TextView(sAppCtx);
        sStatus1.setTextSize(12);
        sStatus1.setTextColor(Color.argb(230, 200, 220, 255));
        sStatus1.setPadding(dp(4), dp(8), dp(4), dp(4));
        page.addView(sStatus1);

        sResultBox1 = new LinearLayout(sAppCtx);
        sResultBox1.setOrientation(LinearLayout.VERTICAL);
        ScrollView rs = new ScrollView(sAppCtx);
        rs.addView(sResultBox1, new ViewGroup.LayoutParams(-1, -2));
        rs.setOnScrollChangeListener((v, sx, sy, osx, osy) -> {
            if (sAutoLoading) return;
            if (v instanceof ScrollView) {
                ScrollView sv = (ScrollView) v;
                if (sv.getChildCount() == 0) return;
                int max = sv.getChildAt(0).getHeight() - sv.getHeight();
                if (max > 0 && sy >= max - dp(80)
                        && sResultBox1 != null && sResultBox1.getChildCount() > 0) {
                    View last = sResultBox1.getChildAt(sResultBox1.getChildCount() - 1);
                    if (last instanceof TextView
                            && ((TextView) last).getText().toString().contains("加载更多")) {
                        sAutoLoading = true;
                        last.performClick();
                    }
                }
            }
        });
        LinearLayout.LayoutParams rslp = new LinearLayout.LayoutParams(-1, 0, 1f);
        rslp.topMargin = dp(4);
        page.addView(rs, rslp);
        return page;
    }

    private static void clearCache() {
        sItems1.clear(); sStatusStr = ""; sLastKw = "";
        sIsCatMode = false; sCatTid = ""; sCatTitle = ""; sCatNextPage = 1;
        if (sInput1 != null) sInput1.setText("");
        if (sResultBox1 != null) sResultBox1.removeAllViews();
        if (sCatScroll != null) sCatScroll.setVisibility(View.VISIBLE);
        setStatus1("列表已清空");
        if (sAppCtx != null) persistCache(sAppCtx);
    }

    private static void doSearch() {
        if (sInput1 == null) return;
        final String kw = sInput1.getText().toString().trim();
        if (TextUtils.isEmpty(kw)) { setStatus1("⚠ 请输入关键字"); return; }
        sLastKw = kw;
        if (sAppCtx != null) persist(sAppCtx);
        hideIme(sInput1);

        sItems1.clear(); sIsCatMode = false;
        if (sCatScroll != null) sCatScroll.setVisibility(View.VISIBLE);
        if (sResultBox1 != null) sResultBox1.removeAllViews();
        setStatus1("🔎 正在搜索：“" + kw + "” …");

        WORKER.execute(() -> {
            List<String[]> list = null; String err = null;
            try { list = parseVodList(hostSearch(kw)); }
            catch (Throwable t) { err = t.getMessage(); }
            final List<String[]> r = list; final String e = err;
            UI.post(() -> {
                if (sPanelView == null) return;
                if (e != null) { setStatus1("❌ " + e); return; }
                if (r == null || r.isEmpty()) {
                    sStatusStr = "😅 没有搜到“" + kw + "”";
                    setStatus1(sStatusStr);
                    if (sAppCtx != null) persistCache(sAppCtx);
                    return;
                }
                sItems1.clear(); sItems1.addAll(r);
                sStatusStr = "✅ [" + curSourceName() + "] 共 " + r.size() + " 条";
                setStatus1(sStatusStr);
                if (sResultBox1 != null) sResultBox1.removeAllViews();
                fillResultRows(r, 0);
                if (sAppCtx != null) persistCache(sAppCtx);
            });
        });
    }

    private static void loadCategories() {
        WORKER.execute(() -> {
            List<String[]> cats = null;
            try { cats = parseClassList(hostHome()); }
            catch (Throwable ignored) {}
            final List<String[]> r = cats;
            UI.post(() -> {
                if (sPanelView == null) return;
                if (r == null || r.isEmpty()) {
                    if (sItems1.isEmpty()) setStatus1("直接输入片名搜索");
                    return;
                }
                if (sItems1.isEmpty())
                    setStatus1("📌 " + curSourceName() + "｜点分类或输入关键词");
                fillCatChips(r);
            });
        });
    }

    private static void fillCatChips(List<String[]> cats) {
        if (sCatBox == null) return;
        sCatBox.removeAllViews();
        for (final String[] c : cats) {
            TextView chip = new TextView(sAppCtx);
            chip.setText(c[1]);
            chip.setTextColor(Color.parseColor("#C0E0FF"));
            chip.setTextSize(13);
            chip.setPadding(dp(14), dp(8), dp(14), dp(8));
            chip.setClickable(true);
            chip.setBackground(round(dp(18), Color.argb(90, 50, 90, 170),
                    dp(1), Color.argb(140, 100, 160, 240)));
            chip.setOnClickListener(v -> loadCategory(c[0], c[1], 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(8);
            sCatBox.addView(chip, lp);
        }
    }

    private static void loadCategory(String tid, String title, int pg) {
        final String tname = TextUtils.isEmpty(title) ? tid : title;
        final int fPg = pg;
        if (sCatScroll != null) sCatScroll.setVisibility(View.VISIBLE);
        if (fPg == 1) {
            sItems1.clear(); sIsCatMode = true;
            sCatTid = tid; sCatTitle = tname; sCatNextPage = 2;
            if (sResultBox1 != null) sResultBox1.removeAllViews();
            setStatus1("📂 " + tname + " 加载中…");
        } else {
            setStatus1("📂 加载第 " + fPg + " 页…");
            if (sResultBox1 != null && sResultBox1.getChildCount() > 0)
                sResultBox1.removeViewAt(sResultBox1.getChildCount() - 1);
        }
        WORKER.execute(() -> {
            List<String[]> r = null; String err = null;
            try { r = parseVodList(hostCategory(tid, String.valueOf(fPg))); }
            catch (Throwable t) { err = t.getMessage(); }
            final List<String[]> res = r; final String e = err;
            UI.post(() -> {
                if (sPanelView == null) return;
                if (e != null) { setStatus1("❌ " + e); sAutoLoading = false; return; }
                if (res == null || res.isEmpty()) {
                    setStatus1(fPg == 1 ? "😅 没有内容" : "📋 没有更多了");
                    sAutoLoading = false;
                    return;
                }
                int start = fPg == 1 ? 0 : sItems1.size();
                sItems1.addAll(res);
                sIsCatMode = true;
                sCatTid = tid; sCatTitle = tname; sCatNextPage = fPg + 1;
                sStatusStr = "✅ [" + tname + "] 共 " + sItems1.size() + " 条 (第" + fPg + "页)";
                setStatus1(sStatusStr);
                fillResultRows(res, start);
                addLoadMore(tname, fPg + 1);
                if (sAppCtx != null) persistCache(sAppCtx);
                sAutoLoading = false;
            });
        });
    }

    private static void fillResultRows(List<String[]> items, int startIdx) {
        if (sResultBox1 == null) return;
        for (int i = 0; i < items.size(); i++)
            sResultBox1.addView(buildResultRow(items.get(i), startIdx + i + 1));
    }

    private static View buildResultRow(final String[] it, int index) {
        LinearLayout row = new LinearLayout(sAppCtx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setClickable(true); row.setFocusable(true);
        row.setBackground(round(dp(12), Color.argb(70, 50, 80, 140),
                dp(1), Color.argb(100, 120, 160, 220)));

        TextView name = new TextView(sAppCtx);
        name.setText(index + ". " + it[1]);
        name.setTextColor(Color.WHITE);
        name.setTextSize(15);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name);

        if (it.length > 2 && !TextUtils.isEmpty(it[2])) {
            TextView rem = new TextView(sAppCtx);
            rem.setText(it[2]);
            rem.setTextColor(Color.argb(200, 190, 210, 240));
            rem.setTextSize(12);
            rem.setSingleLine(true);
            rem.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            rl.topMargin = dp(3);
            row.addView(rem, rl);
        }

        row.setOnClickListener(v -> {
            hideIme(sInput1);
            if (it.length > 3 && "folder".equalsIgnoreCase(it[3])) {
                loadCategory(it[0], it[1], 1);
            } else {
                hostOpenDetail(it[0], it[1], it.length > 4 ? it[4] : null);
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    private static void addLoadMore(final String tname, final int next) {
        if (sResultBox1 == null) return;
        TextView lm = new TextView(sAppCtx);
        lm.setText("📖 加载更多（第 " + next + " 页）");
        lm.setTextColor(Color.parseColor("#90CAF9"));
        lm.setTextSize(14);
        lm.setGravity(Gravity.CENTER);
        lm.setPadding(0, dp(16), 0, dp(16));
        lm.setClickable(true); lm.setFocusable(true);
        lm.setBackground(round(dp(14), Color.argb(100, 40, 90, 180),
                dp(1), Color.argb(160, 120, 180, 255)));
        lm.setOnClickListener(v -> loadCategory(sCatTid, tname, next));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        sResultBox1.addView(lm, lp);
    }

    private static void setStatus1(String t) { sStatusStr = t; if (sStatus1 != null) sStatus1.setText(t); }

    private static void hideIme(View v) {
        try {
            if (sAppCtx == null || v == null) return;
            InputMethodManager imm = (InputMethodManager)
                    sAppCtx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Throwable ignored) {}
    }

    private static void toast(String msg) {
        UI.post(() -> {
            try { if (sAppCtx != null) Toast.makeText(sAppCtx, msg, Toast.LENGTH_SHORT).show(); }
            catch (Throwable ignored) {}
        });
    }

    private static void persist(Context c) {
        if (c == null) return;
        try {
            c.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                .putBoolean("en", sEnabled).putInt("fx", sFabX).putInt("fy", sFabY)
                .putString("kw", sLastKw).putInt("tab", sCurTab).apply();
        } catch (Throwable ignored) {}
    }

    private static void persistCache(Context c) {
        if (c == null) return;
        try {
            JSONArray arr = new JSONArray();
            synchronized (sItems1) {
                int from = Math.max(0, sItems1.size() - MAX_CACHED);
                for (int i = from; i < sItems1.size(); i++) {
                    String[] it = sItems1.get(i);
                    JSONArray a = new JSONArray();
                    for (String s : it) a.put(s == null ? "" : s);
                    arr.put(a);
                }
            }
            c.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                .putString("items", arr.toString())
                .putString("st", sStatusStr)
                .putBoolean("icm", sIsCatMode)
                .putString("ctid", sCatTid)
                .putString("ctitle", sCatTitle)
                .putInt("cnext", sCatNextPage).apply();
        } catch (Throwable ignored) {}
    }

    private static int dp(int v) {
        if (sAppCtx == null) return v * 3;
        return (int)(v * sAppCtx.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static int clamp(int v, int a, int b) { return Math.max(a, Math.min(b, v)); }

    private static GradientDrawable round(int r, int fill, int sw, int sc) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(r); g.setColor(fill);
        if (sw > 0) g.setStroke(sw, sc);
        return g;
    }

    private static GradientDrawable round2(int r, int[] colors, int sw, int sc) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
        g.setCornerRadius(r);
        if (sw > 0) g.setStroke(sw, sc);
        return g;
    }

    private static List<String[]> parseVodList(String json) {
        List<String[]> out = new ArrayList<>();
        if (TextUtils.isEmpty(json)) return out;
        try {
            JSONArray list = new JSONObject(json).optJSONArray("list");
            if (list == null) return out;
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("vod_id", "");
                if (TextUtils.isEmpty(id)) continue;
                out.add(new String[]{
                        id, o.optString("vod_name", id),
                        o.optString("vod_remarks", ""),
                        o.optString("vod_tag", ""),
                        o.optString("vod_pic", "")
                });
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static List<String[]> parseClassList(String json) {
        List<String[]> out = new ArrayList<>();
        if (TextUtils.isEmpty(json)) return out;
        try {
            JSONArray arr = new JSONObject(json).optJSONArray("class");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String tid = o.optString("type_id", "");
                if (TextUtils.isEmpty(tid)) continue;
                out.add(new String[]{tid, o.optString("type_name", tid)});
            }
        } catch (Throwable ignored) {}
        return out;
    }
}