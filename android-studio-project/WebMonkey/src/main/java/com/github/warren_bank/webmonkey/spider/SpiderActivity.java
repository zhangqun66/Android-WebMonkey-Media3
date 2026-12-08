package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/**
 * SpiderActivity：第 3 期 Spider 界面的宿主。
 *
 * 就是一个全屏 WebView，加载 assets/spider-ui/index.html（单文件 SPA），
 * 通过 SpiderBridge（window.SpiderBridge）调 SiteApi。
 * 用原生 android.app.Activity（WebMonkey 没有 AndroidX，不用 AppCompat）。
 * 视频全屏：WebChromeClient 的 onShowCustomView / onHideCustomView。
 * 返回键：先退视频全屏，再退 WebView 历史，最后才关 Activity。
 */
public class SpiderActivity extends Activity {

    private WebView webView;
    private FrameLayout fullscreenContainer;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;

    private OnBackInvokedCallback backCallback = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        SpiderLog.init(this);
        SpiderLog.log("SpiderActivity onCreate");
        registerBackCallback();

        // 状态栏：宿主浏览器是全屏主题，默认会让内容顶到状态栏下面去；
        // 这里把全屏/透过状态栏的旗子都清掉，内容从状态栏下面开始排。
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);

        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(webView);

        fullscreenContainer = new FrameLayout(this);
        fullscreenContainer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fullscreenContainer.setVisibility(View.GONE);
        root.addView(fullscreenContainer);

        setContentView(root);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        webView.addJavascriptInterface(new SpiderBridge(this), "SpiderBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                SpiderLog.log("SpiderActivity page loaded: " + url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // 资产页内部导航不拦截；万一有外链，交给系统处理。
                if (url != null && url.startsWith("file://")) return false;
                return false;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                fullscreenContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                fullscreenContainer.setVisibility(View.VISIBLE);
                webView.setVisibility(View.GONE);
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                fullscreenContainer.removeView(customView);
                fullscreenContainer.setVisibility(View.GONE);
                customView = null;
                webView.setVisibility(View.VISIBLE);
                if (customViewCallback != null) customViewCallback.onCustomViewHidden();
                customViewCallback = null;
            }
        });

        webView.loadUrl("file:///android_asset/spider-ui/index.html");
    }

    // 预见性返回（Android 13+）：新系统默认开启后系统不再分发
    // onBackPressed，只调注册的 OnBackInvokedCallback，没注册就直接
    // finish。API 33+ 注册回调、旧系统走 onBackPressed，两条路统一进
    // handleBackPressed（照影视主页 SpiderHomeActivity 已验证模式）。
    // Manifest 里本 Activity 已声明 enableOnBackInvokedCallback=true。
    private void registerBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return;
        backCallback = new OnBackInvokedCallback() {
            @Override
            public void onBackInvoked() {
                if (!handleBackPressed()) finish();
            }
        };
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
    }

    @Override
    public void onBackPressed() {
        if (!handleBackPressed()) super.onBackPressed();
    }

    private boolean handleBackPressed() {
        if (customView != null) {
            // 正在全屏播视频：先退全屏
            if (webView.getWebChromeClient() instanceof WebChromeClient) {
                ((WebChromeClient) webView.getWebChromeClient()).onHideCustomView();
            }
            return true;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    @Override
    protected void onDestroy() {
        if (backCallback != null && Build.VERSION.SDK_INT >= 33) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            } catch (Throwable ignored) {
            }
            backCallback = null;
        }
        if (webView != null) {
            webView.removeJavascriptInterface("SpiderBridge");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
