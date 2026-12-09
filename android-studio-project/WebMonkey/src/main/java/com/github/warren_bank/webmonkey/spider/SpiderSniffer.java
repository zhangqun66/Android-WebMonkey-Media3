package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.settings.WebViewSettingsMgr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * SpiderSniffer：第 7 期 fix7，内置 WebView 嗅探器。
 *
 * 背景：playerContent 返回 parse==1 时，spider 认为这个地址“需要经过解析
 * 才能播”（要走 TVBox 的解析接口 jx），我们应用里根本没有解析服务，
 * fix6 遇到 parse==1 就直接跳过、弹“MPV 播不了”。用户改了方向：
 * 遇到 parse==1，先启动内部 WebView 加载这个解析页，嗅探出里面真正的
 * 媒体地址，再交给 MPV 播。
 *
 * 做法：建一个 1x1 挂在窗口里的 WebView（fix43 起，对标 TVBox
 * PlayActivity.configWebViewSys：addContentView 1x1 + setBlockNetworkImage(true)——
 * TVBox 就是这么播 4kvm 的；fix34 的“原版脱离窗口”是对不上 takagen99/Box 源码的
 * 误读，那份源码里根本没有 ParseJob/CustomWebView，PlayActivity 的 WebView 是
 * 1x1 挂在窗口上的。之前 1x1 挂布局还走不完，是因为图片没禁——4kvm 一页 20 多张
 * 海报全在抢，解析器被饿死；TVBox 默认禁图，解析器才能走完）。
 * 用解析页的 header 当初始请求头加载解析页；WebViewClient 的
 * shouldInterceptRequest（两个签名都重写）和 shouldOverrideUrlLoading
 * 拦截其中的媒体地址，只取第一个；45 秒没嗅到就超时。所有回调都在主线程回。
 *
 * 注意：有些解析页是 JS 发请求取 JSON 再拼出地址的，网络层嗅不到那种，
 * 超时后走失败选择框——这是已知限制，见 APPLY 文档。
 *
 * fix8：shouldInterceptRequest（API 21+ 版）顺手把浏览器发请求时的 header
 *（Referer、User-Agent）也抓下来，-13 重试时合并进 MPV 的 header 再试一次。
 * fix32：start() 里记构建指纹（native sniffer start v32）、onPageFinished
 * 开头记日志；驱动注入改两路（onPageFinished + start 后 3 秒），触发改成
 * 等 episodeManagerInstance 就绪再做一次；探针改由 start() 调度（6 秒/14 秒）。
 * fix33：对标原版 CustomWebView——广告/统计域名直接返回空响应（不下载，
 * 不拖 load 事件），补齐原版漏掉的 WebSettings + 第三方 Cookie；
 * 超时 20 秒 → 45 秒、驱动 12 次 → 30 次、探针加 30 秒第三次、
 * logUrl 上限 40 条 → 60 条。指纹日志保持 "native sniffer start v32" 不变。
 * fix34：WebView 改成脱离窗口（Application context 创建，不加进布局，
 * 对标原版 ParseJob.startWeb）；指纹改成 "native sniffer start v34"；
 * 补原版的 onReceivedSslError（证书有问题也继续）。
 * Java 8、无 lambda、无 androidx。
 */
public class SpiderSniffer {

    /** 嗅探结果回调（都在主线程回）。 */
    public interface Listener {
        /** 嗅到第一个媒体地址。requestHeaders 是浏览器发请求时的 header。 */
        void onFound(String url, Map<String, String> requestHeaders);

        /** 45 秒内没嗅到。 */
        void onTimeout();
    }

    private static final long TIMEOUT_MS = 45000;

    private final Activity activity;
    private final FrameLayout parent;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private WebView webView;
    private Runnable timeoutTask;
    private boolean done = false;
    private boolean destroyed = false;
    // fix27 诊断：记下前 60 个拦截到的请求地址，看播放页到底发了什么
    //（只记前 60 条，避免日志爆炸；命中媒体地址时 checkHit 另行处理）。
    private int logCount = 0;
    // fix31 诊断：抓页面 console（Alpine 报错、未处理的 Promise 拒绝
    // 如 WASM 加载失败都会出现在这里），只记前 30 条，避免日志爆炸。
    private int consoleCount = 0;
    // fix32 诊断：start() 后约 6 秒、约 14 秒和约 30 秒各跑一次状态探针
    //（fix31 是挂在 onPageFinished 后的 4 秒/12 秒；但装机日志里探针一行
    // 都没有，onPageFinished 本身可能根本没触发，所以改由 start() 调度）。
    private Runnable probeTask6s;
    private Runnable probeTask14s;
    private Runnable probeTask30s;
    private boolean probesScheduled = false;
    // fix56：defer 脚本手动注入只做一次（6 秒探针触发后 14/30 秒探针不再重复注）。
    private boolean deferInjected = false;
    // fix58：注入完手动踢一脚自动加载也只做一次（14 秒探针触发后 30 秒探针不再重复踢）。
    private boolean loadKicked = false;
    // v56 提速：注入和踢一脚不再等 6/14 秒探针，改成快轮询。
    // fastInjectTask：start 后 1 秒起、每 1 秒查一次注入条件（Alpine 未定义
    // 且 body 已出），一满足就注；注完即停。6/14/30 秒探针仍在，只做兜底。
    private Runnable fastInjectTask;
    private boolean fastInjectStopped = false;
    // fastKickTask：注入链走完后、每 0.5 秒查一次 em，找到就踢；最多 20 次
    //（10 秒），探针还会兜底。
    private Runnable fastKickTask;
    private int fastKickTries = 0;
    // fix32：loadUrl 后约 3 秒再注入一次驱动（onPageFinished 之外的第二通道）。
    private Runnable driverTask;
    // fix42 验证弹窗；sniffUrl 是本次解析页地址（Cookie 桥和日志用）。
    // sniff-verify-fix1：弹窗可重复弹（过验后又出挑战），最多 3 次防死循环；
    // 整页挑战类弹窗期间轮询标记，消失自动收窗继续嗅探。
    private boolean verifyDialogShown = false;
    private int verifyDialogCount = 0;
    private String verifyMarker = "";
    private Runnable verifyPollTask;
    private Runnable verifyCapTask;
    private int verifyGoneCount = 0;
    private AlertDialog verifyDialog;
    private String sniffUrl = "";

    /** 记一条嗅探到的请求地址（最多前 60 条）。 */
    private synchronized void logUrl(String url) {
        if (logCount >= 60) return;
        logCount++;
        SpiderLog.log("native sniffer url " + logCount + " " + url);
    }

    /** 记一条页面 console 消息（最多前 30 条）。 */
    private synchronized void logConsole(String level, String message) {
        if (consoleCount >= 30) return;
        consoleCount++;
        SpiderLog.log("native sniffer console " + level + ": " + message);
    }

    public SpiderSniffer(Activity activity, FrameLayout parent, Listener listener) {
        this.activity = activity;
        this.parent = parent;
        this.listener = listener;
    }

    /**
     * 判断一个地址本身是不是媒体地址：去掉 ? 查询串和 # 锚点后再看后缀。
     * （这样 ".m3u8?xxx" 这种带参地址也能认出来。）
     * fix26：4kvm 的 m3u8 地址不以 .m3u8 结尾，是 /m3u8/ 路径段
     * （如 https://oss.douyinbit.com/m3u8/xxx），播放页 JS 里就是用
     * e.includes('/m3u8/') 来认的；只看后缀嗅不到，补一个包含判断。
     */
    public static boolean isMediaUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        int h = lower.indexOf('#');
        if (h >= 0) lower = lower.substring(0, h);
        return lower.endsWith(".m3u8") || lower.endsWith(".mp4") || lower.endsWith(".flv")
                || lower.endsWith(".mkv") || lower.endsWith(".mov")
                || lower.contains("/m3u8/");
    }

    /**
     * fix33：内置广告/统计域名表（对标原版 TVBox CustomWebView.isAd——
     * 原版查线路配置里的 ads 列表，宿主侧没有那份列表，改用内置常见表；
     * 视频地址不可能来自这些域名）。host 等于表项或以 "." + 表项结尾都算命中。
     */
    private static final String[] AD_HOSTS = {
            "googletagmanager.com",
            "googletagservices.com",
            "google-analytics.com",
            "analytics.google.com",
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "connect.facebook.net",
            "facebook.net",
            "hotjar.com",
            "hm.baidu.com",
            "umeng.com",
            "cnzz.com"
    };

    /** fix33：host 是不是广告/统计域名（小写比较，不用正则）。 */
    private static boolean isAdHost(String host) {
        if (host == null || host.length() == 0) return false;
        String lower = host.toLowerCase();
        for (int i = 0; i < AD_HOSTS.length; i++) {
            String ad = AD_HOSTS[i];
            if (lower.equals(ad) || lower.endsWith("." + ad)) return true;
        }
        return false;
    }

    /**
     * fix33：广告/统计请求直接返回的空响应（对标原版 shouldInterceptRequest
     * 里 isAd(host) 就 return empty）——这些资源实打实下载会拖住 load 事件，
     * 页面永远走不完。失败时返回 null（等于不拦截，让请求正常走）。
     */
    private static WebResourceResponse emptyResponse() {
        try {
            return new WebResourceResponse("text/plain", "utf-8",
                    new ByteArrayInputStream("".getBytes()));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // fix54：4 个同步播放器脚本（hls.js 58 行、artplayer.js 59 行、
    // danmaku 61 行、artplayer-ads 63 行）在嗅探 WebView 里下不完，
    // 解析器卡在 head、body 出不来，而且是不确定的（v43 运气好过了，
    // v45 又卡了）。直接回桩，不让解析器等网络：桩只定义页面要认的
    // 全局变量，让解析立刻往下走、defer 脚本跑起来发 /video/play。
    // 嗅探只要 m3u8 地址，页面自己的播放器跑不跑无所谓。
    private static boolean isPlayerScript(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        int cut = lower.indexOf('?');
        if (cut < 0) cut = lower.indexOf('#');
        String path = (cut < 0) ? lower : lower.substring(0, cut);
        if (!path.endsWith(".js")) return false;
        int slash = path.lastIndexOf('/');
        String name = (slash < 0) ? path : path.substring(slash + 1);
        return name.startsWith("hls.min") || name.equals("hls.js")
                || name.startsWith("artplayer")
                || name.contains("danmaku");
    }

    private static String stubJsFor(String url) {
        if (url == null) return "/* stub */";
        String lower = url.toLowerCase();
        if (lower.contains("hls")) {
            // v38 的桩：Hls.isSupported() 返回 false，页面走原生 HLS
            //（video.src = m3u8），m3u8 照样被请求、照样嗅得到。
            return "window.Hls={isSupported:function(){return false;},"
                    + "Events:{},ErrorTypes:{},ErrorDetails:{}};";
        }
        if (lower.contains("artplayer") && !lower.contains("danmaku")
                && !lower.contains("ads")) {
            // v54：桩 Artplayer 必须真的把地址加载出来，否则 m3u8 永远
            // 不会被请求。v53 证明 /video/play 回了 200（没 401），但
            // buildQualitySettings/buildNextEpisodeControl 调
            // this.player.controls.add 时崩了（桩没有 controls），而且
            // 就算不崩，桩也不加载 url。新桩：
            // (1) 建一个真的 <video> 插进 .video-player（找不到就挂 body），
            //     构造器拿到 options.url 就设 video.src 并 load()——m3u8
            //     马上被请求，嗅探直接抓到；switchUrl(url) 同理，返回已
            //     resolve 的 Promise（switchQuality 调它 .then(...)）。
            // (2) 补上 app.ultra 摸到的属性，不然一路抛错：controls/layers
            //     （add/remove 空操作）、loading{show}、notice{show}、
            //     on/once 空操作、currentTime/paused、video（真元素）、
            //     destroy（停掉 video）。不走 customType.m3u8（它要
            //     canPlayType('application/vnd.apple.mpegurl') 为真才设 src，
            //     这台 WebView 未必认）——直接设 src 最稳。play 不调真播放，
            //     只要 src 被请求出来就行。
            return "window.Artplayer=function(o){"
                    + "o=o||{};"
                    + "var v=document.createElement('video');"
                    + "v.setAttribute('playsinline','');v.muted=true;"
                    + "v.preload='auto';"
                    + "v.style.width='1px';v.style.height='1px';"
                    + "var c=null;try{c=document.querySelector(o.container||'.video-player');}catch(e){}"
                    + "if(c){c.appendChild(v);}else if(document.body){document.body.appendChild(v);}"
                    + "this.video=v;"
                    + "this.controls={add:function(){},remove:function(){}};"
                    + "this.layers={add:function(){},remove:function(){}};"
                    + "this.loading={show:false};"
                    + "this.notice={show:''};"
                    + "this.on=function(){};this.once=function(){};"
                    + "this.play=function(){};this.pause=function(){};"
                    + "this.destroy=function(){try{v.pause();v.removeAttribute('src');v.load();}catch(e){}};"
                    + "this.currentTime=0;this.paused=true;"
                    + "this.switchUrl=function(u){try{if(u){v.src=u;v.load();try{fetch(u,{mode:'no-cors'}).catch(function(){});}catch(e){}}}catch(e){}return Promise.resolve();};"
                    + "this.url=o.url||'';"
                    + "try{if(o.url){v.src=o.url;v.load();try{fetch(o.url,{mode:'no-cors'}).catch(function(){});}catch(e){}}}catch(e){}"
                    + "};";
        }
        // danmaku / artplayer-ads 插件：不能是空桩——app.ultra 创建播放器时
        // 直接调 artplayerPluginDanmaku({...})（没 typeof 保护），空桩会抛
        // ReferenceError，播放器建不起来，/video/play 回来了也没人把 m3u8
        // 挂上去（v52 日志：url 13 发出去了，接着就是这条报错，然后没下文）。
        // ads 那边有 typeof 保护，缺了也没事，但顺手也给一个，免得以后哪条
        // 路径直接调。返回一个最小插件对象，嗅探的桩 Artplayer 根本不用它。
        if (lower.contains("danmaku")) {
            return "window.artplayerPluginDanmaku=function(){"
                    + "return{name:'danmaku'};};";
        }
        return "window.artplayerPluginAds=function(){"
                + "return{name:'ads'};};";
    }

    private static WebResourceResponse stubResponse(String url) {
        try {
            return new WebResourceResponse("text/javascript", "utf-8",
                    new ByteArrayInputStream(
                            stubJsFor(url).getBytes("UTF-8")));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // fix55：defer 脚本（app.ultra.min.js、alpine.js、resume-play.js）
    // 也在 WebView 里下不下来。v46 证明解析通了，但 6/14/30 秒探针
    // alpine 还是 undefined——defer 脚本跟同步脚本一个毛病。
    // 这 3 个不能回桩（app.ultra 里就是 episodeManager 和 loadPlayUrl，
    // 桩了就没人调 /video/play），只能帮它下：OkHttp 同步取 10 秒，
    // 取到了把字节还给 WebView，取不到返回 null 让 WebView 照常走。
    // comments/lazy-load/wasm 不动，只认这 3 个文件名。
    private static final OkHttpClient httpClient =
            new OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build();

    private static boolean isDeferScript(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        int cut = lower.indexOf('?');
        if (cut < 0) cut = lower.indexOf('#');
        String path = (cut < 0) ? lower : lower.substring(0, cut);
        if (!path.endsWith(".js")) return false;
        int slash = path.lastIndexOf('/');
        String name = (slash < 0) ? path : path.substring(slash + 1);
        return name.contains("app.ultra")
                || name.startsWith("alpine")
                || name.startsWith("resume-play");
    }

    // fix56：OkHttp 取脚本正文（给手动注入用），取不到返回 null。
    private static String fetchJsString(String url) {
        try {
            Request req = new Request.Builder().url(url).build();
            Response resp = httpClient.newCall(req).execute();
            try {
                if (resp == null || !resp.isSuccessful()) return null;
                ResponseBody body = resp.body();
                if (body == null) return null;
                return body.string();
            } finally {
                if (resp != null) resp.close();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    // fix56：defer 脚本在被盖住的 WebView 里不执行（v47 证明：OkHttp
    // 取到了、字节也还了，Alpine 还是 undefined）。解析器跑完靠的是
    // 同步脚本和桩，defer 脚本在解析完之后才跑，那会儿页面被当成
    // 不可见，JS 被节流。所以不等浏览器跑 defer 了，解析一完就
    // 自己用 evaluateJavascript 按顺序打进去：app.ultra -> alpine ->
    // resume-play（跟 HTML 里 defer 的顺序一致）。后台线程取，UI
    // 线程按顺序注（回调链保证顺序），只注一次。
    // fix59：注入 app.ultra 之前，先把 #wasm-cfg 的 data-js/data-bg
    // 改成绝对地址。v50 的 30 秒探针钉死了：loadPlayUrl 里的动态
    // import('/static/wasm/nbmovie_wasm.426511b7.js') 失败，
    // "The base URL is about:blank because import() is called from a
    // CORS-cross-origin script"——evaluateJavascript 打进去的脚本
    // base URL 是 about:blank，相对路径的 import 解析不出来。
    // 这个路径不是写在 app.ultra 源码里的（源码里只有一处回退值），
    // 是运行时从 #wasm-cfg 的 dataset 读出来的，所以改源码没用，
    // 得改 DOM 上的属性。绝对地址不需要 base URL 就能引。
    // data-bg 也一起改（传给 WASM loader 的 module_or_path）。
    private static final String WASM_CFG_FIX_JS =
            "(function(){try{"
            + "var c=document.getElementById('wasm-cfg');"
            + "if(!c)return 'wasm-cfg:missing';"
            + "var js=c.dataset.js,bg=c.dataset.bg;"
            + "if(js&&js.indexOf('/static/wasm/')===0)"
            + "c.dataset.js='https://www.4kvm.net'+js;"
            + "if(bg&&bg.indexOf('/static/wasm/')===0)"
            + "c.dataset.bg='https://www.4kvm.net'+bg;"
            + "return 'wasm-cfg:js='+c.dataset.js+' bg='+c.dataset.bg;"
            + "}catch(e){return 'wasm-cfg:err:'+e;}})()";

    // v56 提速：注入条件快查——Alpine 未定义且 body 已出（或 readyState 已到
    // interactive/complete），就返回 "yes"。和探针里触发注入的条件一致，
    // 只是不记整条探针日志，1 秒查一次，注到就停。
    private static final String INJECT_CHECK_JS =
            "(function(){try{"
            + "if(typeof window.Alpine!=='undefined')return 'no';"
            + "var r=document.readyState;"
            + "if(r==='interactive'||r==='complete'||!!document.body)return 'yes';"
            + "return 'no';}catch(e){return 'no';}})()";

    /** v56 提速：start 后 1 秒起、每 1 秒查一次注入条件，满足立刻注，不等 6 秒探针。 */
    private void startFastInjectPoll() {
        fastInjectStopped = false;
        fastInjectTask = new Runnable() {
            @Override
            public void run() {
                if (destroyed || done || fastInjectStopped) return;
                if (deferInjected) { fastInjectStopped = true; return; }
                final WebView wv = webView;
                if (wv == null) return;
                try {
                    wv.evaluateJavascript(INJECT_CHECK_JS, new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (destroyed || done || fastInjectStopped) return;
                            if (deferInjected) { fastInjectStopped = true; return; }
                            if (value != null && value.contains("yes")) {
                                fastInjectStopped = true;
                                injectDeferScripts();
                            } else {
                                handler.postDelayed(fastInjectTask, 1000);
                            }
                        }
                    });
                } catch (Throwable ignored) {
                    handler.postDelayed(fastInjectTask, 1000);
                }
            }
        };
        handler.postDelayed(fastInjectTask, 1000);
    }

    private void injectDeferScripts() {
        if (destroyed || done) return;
        synchronized (this) {
            if (deferInjected) return;
            deferInjected = true;
        }
        SpiderLog.log("native sniffer inject defer start");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String appJs = fetchJsString(
                        "https://www.4kvm.net/static/js/dist/app.ultra.min.eaab2535.js");
                final String alpineJs = fetchJsString(
                        "https://www.4kvm.net/static/js/alpine.7b69e646.js");
                final String resumeJs = fetchJsString(
                        "https://www.4kvm.net/static/js/resume-play.4fc780f1.js");
                SpiderLog.log("native sniffer inject fetched app="
                        + (appJs == null ? 0 : appJs.length())
                        + " alpine=" + (alpineJs == null ? 0 : alpineJs.length())
                        + " resume=" + (resumeJs == null ? 0 : resumeJs.length()));
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        // fix59：先改 wasm-cfg 的路径（见 WASM_CFG_FIX_JS），
                        // 等改完的回调里再按顺序注 app.ultra -> alpine ->
                        // resume-play（evaluateJavascript 是异步的，不等回调
                        // 就注，loadPlayUrl 可能读到没改完的相对路径）。
                        final WebView wv = webView;
                        if (wv == null) return;
                        try {
                            wv.evaluateJavascript(WASM_CFG_FIX_JS,
                                    new ValueCallback<String>() {
                                        @Override
                                        public void onReceiveValue(String v) {
                                            try {
                                                SpiderLog.log("native sniffer " + v);
                                            } catch (Throwable ignored) {
                                            }
                                            injectOne(appJs, "app.ultra", new Runnable() {
                                                @Override
                                                public void run() {
                                                    injectOne(alpineJs, "alpine", new Runnable() {
                                                        @Override
                                                        public void run() {
                                                            injectOne(resumeJs, "resume-play", new Runnable() { @Override public void run() { startFastKickPoll(); } });
                                                        }
                                                    });
                                                }
                                            });
                                        }
                                    });
                        } catch (Throwable ignored) {
                            injectOne(appJs, "app.ultra", new Runnable() {
                                @Override
                                public void run() {
                                    injectOne(alpineJs, "alpine", new Runnable() {
                                        @Override
                                        public void run() {
                                            injectOne(resumeJs, "resume-play", new Runnable() { @Override public void run() { startFastKickPoll(); } });
                                        }
                                    });
                                }
                            });
                        }
                    }
                });
            }
        }).start();
    }

    private void injectOne(final String js, final String name,
            final Runnable next) {
        if (destroyed || done) {
            if (next != null) next.run();
            return;
        }
        final WebView wv = webView;
        if (wv == null || js == null || js.length() == 0) {
            SpiderLog.log("native sniffer inject skip " + name);
            if (next != null) next.run();
            return;
        }
        try {
            wv.evaluateJavascript(js, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    SpiderLog.log("native sniffer inject done " + name);
                    // 注完立刻查一次 Alpine 起没起来（注完 app.ultra 还没有，
                    // 注完 alpine 才有；evaluateJavascript 是异步的，结果在
                    // 回调里记，不能同步取）。
                    try {
                        wv.evaluateJavascript("typeof window.Alpine",
                                new ValueCallback<String>() {
                                    @Override
                                    public void onReceiveValue(String v) {
                                        SpiderLog.log("native sniffer inject "
                                                + "alpine=" + v + " after " + name);
                                    }
                                });
                    } catch (Throwable ignored) {
                    }
                    if (next != null) next.run();
                }
            });
        } catch (Throwable ignored) {
            if (next != null) next.run();
        }
    }

    // fix58：注入完手动踢一脚自动加载。v49 证明注入成功了（Alpine 是
    // object，em/ap 都是 true，页面 JS 也在跑），但 /video/play 一次
    // 没发。app.ultra 里 init() 是靠 $nextTick 再调 autoLoadCurrentEpisode，
    // 手动注入的时机可能错过了那个 $nextTick，自动加载没跑起来。
    // 所以注入完、em 有了、videos 还是 0 时，直接调一次
    // autoLoadCurrentEpisode()，顺便把 currentLine/currentEpisode 和
    // 链接找没找到记进日志（好定位是选择器问题还是 loadPlayUrl 内部问题）。
    private static final String KICK_JS =
            "(function(){try{"
            + "var em=window.episodeManagerInstance;"
            + "if(!em)return 'kick:no-em';"
            + "var info='line='+em.currentLine+' ep='+em.currentEpisode;"
            + "var sel='a[data-line=\"'+em.currentLine+'\"][data-episode=\"'+em.currentEpisode+'\"]';"
            + "var a=document.querySelector(sel);"
            + "info+=' link='+!!a;"
            + "if(a)info+=' dataid='+a.getAttribute('dataid');"
            + "if(typeof em.autoLoadCurrentEpisode==='function'){"
            + "em.autoLoadCurrentEpisode();info+=' called';"
            + "}else{info+=' no-autoload';}"
            + "return 'kick:'+info;"
            + "}catch(e){return 'kick:err:'+e;}})()";

    // v56 提速：踢一脚条件快查——em 有了且 videos 还是 0，就返回 "yes"。
    // 和探针里触发 kick 的条件一致，只是不记整条探针日志。
    private static final String KICK_CHECK_JS =
            "(function(){try{"
            + "var em=window.episodeManagerInstance;"
            + "if(!em)return 'no';"
            + "if(document.querySelectorAll('video').length!==0)return 'no';"
            + "return 'yes';}catch(e){return 'no';}})()";

    /** v56 提速：注入链走完后、每 0.5 秒查一次 em，找到立刻踢，不等 14 秒探针。最多查 20 次。 */
    private void startFastKickPoll() {
        fastKickTries = 0;
        fastKickTask = new Runnable() {
            @Override
            public void run() {
                if (destroyed || done) return;
                if (loadKicked) return;
                if (fastKickTries >= 20) return;
                fastKickTries++;
                final WebView wv = webView;
                if (wv == null) return;
                try {
                    wv.evaluateJavascript(KICK_CHECK_JS, new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (destroyed || done || loadKicked) return;
                            if (value != null && value.contains("yes")) {
                                kickEpisodeLoad();
                            } else if (fastKickTries < 20) {
                                handler.postDelayed(fastKickTask, 500);
                            }
                        }
                    });
                } catch (Throwable ignored) {
                    if (fastKickTries < 20) handler.postDelayed(fastKickTask, 500);
                }
            }
        };
        handler.postDelayed(fastKickTask, 500);
    }

    private void kickEpisodeLoad() {
        if (destroyed || done) return;
        synchronized (this) {
            if (loadKicked) return;
            loadKicked = true;
        }
        final WebView wv = webView;
        if (wv == null) return;
        try {
            wv.evaluateJavascript(KICK_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    try {
                        SpiderLog.log("native sniffer " + value);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 开始嗅探：必须在主线程调。 */
    public void start(final String url, final Map<String, String> headers) {
        if (destroyed || done) return;
        // fix42：记下本次解析页地址（Cookie 桥和日志用）；验证弹窗每轮只弹一次。
        sniffUrl = url == null ? "" : url;
        verifyDialogShown = false;
        verifyDialogCount = 0;
        verifyMarker = "";
        try {
            // fix44：WebView 改用 Activity context 创建——对标 TVBox
            // PlayActivity 的 new MyWebView(mContext)。fix34 的 Application
            // context 也是那份错误“原版”注释带来的；Application context 建的
            // WebView 挂进 Activity 布局后，渲染器可能把它当后台页节流，解析
            // 走不完（v35 挂窗口 + 禁图后资源 3 秒下完、解析照样卡死）。Activity
            // context 跟 TVBox 一致。销毁走 cleanupWebView()，不泄漏。
            webView = new WebView(activity);
            // fix50：设置逐项照抄 TVBox PlayActivity.configWebViewSys（takagen99/Box，
            // 258a5fe），不再零敲碎打。之前漏的/不一样的都补齐：focus、文件访问、
            // SupportMultipleWindows、编码、背景黑、SupportZoom(false)、
            // JavaScriptCanOpenWindowsAutomatically(true)、CacheMode 默认。
            // UA 用 WebView 默认原样，不再洗 `; wv`（TVBox 就是原样）。
            webView.setFocusable(false);
            webView.setFocusableInTouchMode(false);
            webView.clearFocus();
            webView.setOverScrollMode(android.view.View.OVER_SCROLL_ALWAYS);
            WebSettings settings = webView.getSettings();
            settings.setNeedInitialFocus(false);
            settings.setAllowContentAccess(true);
            settings.setAllowFileAccess(true);
            settings.setAllowUniversalAccessFromFileURLs(true);
            settings.setAllowFileAccessFromFileURLs(true);
            settings.setDatabaseEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setJavaScriptEnabled(true);
            settings.setMediaPlaybackRequiresUserGesture(false);
            settings.setBlockNetworkImage(true);
            settings.setUseWideViewPort(true);
            settings.setJavaScriptCanOpenWindowsAutomatically(true);
            settings.setSupportMultipleWindows(false);
            settings.setLoadWithOverviewMode(true);
            settings.setBuiltInZoomControls(true);
            settings.setSupportZoom(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            settings.setCacheMode(WebSettings.LOAD_DEFAULT);
            settings.setDefaultTextEncodingName("utf-8");
            settings.setUserAgentString(webView.getSettings().getUserAgentString());
            webView.setBackgroundColor(android.graphics.Color.BLACK);
            webView.setWebViewClient(new WebViewClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view,
                        WebResourceRequest request) {
                    if (request != null && request.getUrl() != null) {
                        // fix50：跟 TVBox 一样，脚本不再拦截——hls 桩和 OkHttp 取
                        // 都拿掉，放行让 WebView 自己下。TVBox 的 checkIsVideo 只拦
                        // 广告/已找到的视频，其余一律返回 null。
                        // fix33：广告/统计域名直接返回空响应（对标原版 isAd），
                        // 不下载、不记 logUrl、不进 checkHit。host 为空也拦
                        //（原版 TextUtils.isEmpty(host) 同样返回空响应）。
                        String host = null;
                        try {
                            host = request.getUrl().getHost();
                        } catch (Throwable ignored) {
                        }
                        if (host == null || host.length() == 0 || isAdHost(host)) {
                            SpiderLog.log("native sniffer blocked " + host);
                            return emptyResponse();
                        }
                        // fix54：同步播放器脚本回桩（见 stubResponse），不等网络下它。
                        try {
                            if (isPlayerScript(request.getUrl().toString())) {
                                SpiderLog.log("native sniffer stub "
                                        + request.getUrl().toString());
                                return stubResponse(request.getUrl().toString());
                            }
                        } catch (Throwable ignored) {
                        }
                        // fix56：defer 脚本改回空响应——v47 证明 OkHttp 取了、
                        // 字节还了，defer 还是不执行（被盖住的页面 JS 被节流）。
                        // 空响应让 WebView 不等它下载，真正的 JS 由
                        // injectDeferScripts() 在解析完后手动打进去。
                        try {
                            if (isDeferScript(request.getUrl().toString())) {
                                SpiderLog.log("native sniffer defer empty "
                                        + request.getUrl().toString());
                                return new WebResourceResponse("text/javascript",
                                        "utf-8", new ByteArrayInputStream(
                                                "".getBytes("UTF-8")));
                            }
                        } catch (Throwable ignored) {
                        }
                        // 第 7 期 fix8：把浏览器发请求时的 header 也抓下来
                        //（里面有 Referer、User-Agent），-13 重试时合并进 MPV 的 header。
                        Map<String, String> rh = null;
                        try {
                            rh = request.getRequestHeaders();
                        } catch (Throwable ignored) {
                        }
                        if (rh == null) rh = new HashMap<String, String>();
                        logUrl(request.getUrl().toString());
                        checkHit(request.getUrl().toString(), rh);
                    }
                    // 只记录、不拦截：返回 null 让请求正常走。
                    return null;
                }

                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                    // fix54：同上，同步播放器脚本回桩（老版 WebView 调这个签名）。
                    try {
                        if (isPlayerScript(url)) {
                            SpiderLog.log("native sniffer stub " + url);
                            return stubResponse(url);
                        }
                    } catch (Throwable ignored) {
                    }
                    // fix56：同上，defer 脚本回空响应（老版 WebView 调这个签名），
                    // 真正的 JS 由 injectDeferScripts() 手动打进去。
                    try {
                        if (isDeferScript(url)) {
                            SpiderLog.log("native sniffer defer empty " + url);
                            return new WebResourceResponse("text/javascript",
                                    "utf-8", new ByteArrayInputStream(
                                            "".getBytes("UTF-8")));
                        }
                    } catch (Throwable ignored) {
                    }
                    // fix33：同上，广告/统计域名直接返回空响应。
                    if (url != null) {
                        String host = null;
                        try {
                            host = Uri.parse(url).getHost();
                        } catch (Throwable ignored) {
                        }
                        if (host == null || host.length() == 0 || isAdHost(host)) {
                            SpiderLog.log("native sniffer blocked " + host);
                            return emptyResponse();
                        }
                    }
                    logUrl(url);
                    checkHit(url, new HashMap<String, String>());
                    return null;
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    if (request != null && request.getUrl() != null
                            && isMediaUrl(request.getUrl().toString())) {
                        checkHit(request.getUrl().toString(), new HashMap<String, String>());
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    if (isMediaUrl(url)) {
                        checkHit(url, new HashMap<String, String>());
                        return true;
                    }
                    return false;
                }

                @Override
                public void onReceivedSslError(WebView view, SslErrorHandler handler,
                        SslError error) {
                    // fix34：对标原版 CustomWebView——证书有问题也继续，
                    // 避免个别资源证书问题卡住加载。
                    try {
                        handler.proceed();
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    // fix32：构建指纹——这一行没出现，说明 onPageFinished 在嗅探
                    // WebView 里根本没触发（fix28/30/31 全挂在这上面，四轮全军覆没）。
                    SpiderLog.log("native sniffer page finished " + url);
                    // fix32：驱动注入不再只依赖 onPageFinished——start() 里还有
                    // 一路 3 秒延时注入（见 driverTask）；JS 里 window.__zakaSniffDriver
                    // 守卫保证只装一次，重复注入无害。
                    // 触发逻辑（fix31 的缺陷）：fix31 只在第 1 次 drive() 时点链接，
                    // 那时 Alpine 可能还没初始化，点的是没绑 @click.prevent 的原生
                    // 链接，会直接导航；而且 em 不存在时触发就永远错过了。fix32 改成
                    // 每次 drive() 都检查：只有 episodeManagerInstance 就绪时才触发
                    // 一次（先置 __zakaSniffTriggered 再调 autoLoad，就算抛错也不重试；
                    // 链接在 em 存在时才点，Alpine 已绑定 @click.prevent，走
                    // handleEpisodeClick，不会导航）。第 2 次起只做：播所有 video、
                    // 调 ArtPlayer 实例 play()、没播起来时点一下 .video-player 区域。
                    // 播起来就不再点，避免反复点把视频暂停了。
                    // 嗅探到地址或超时销毁 WebView 时，这个定时器跟着页面一起没了。
                    injectDriver();
                    // fix42：页面加载完，查一次是不是人机验证页，是就弹验证弹窗。
                    checkVerifyPage();
                }

                // v53：记 HTTP 错误状态码——/video/play 回 401 还是 200，
                // 光看请求日志看不出来（v52：url 13 发出去了，没下文）。
                // onReceivedHttpError 对 fetch/XHR 的 4xx/5xx 也会触发。
                @Override
                public void onReceivedHttpError(WebView view,
                        WebResourceRequest request, WebResourceResponse errorResponse) {
                    try {
                        if (request != null && errorResponse != null) {
                            SpiderLog.log("native sniffer http error "
                                    + errorResponse.getStatusCode() + " "
                                    + request.getUrl());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            // fix31：抓页面 console——Alpine 初始化报错、未处理的 Promise 拒绝
            //（WASM 动态 import 失败会以 Uncaught (in promise) 出现）都走这里，
            // 之前日志里完全没有这类证据，分不清是驱动没跑还是页面 JS 报错。
            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                    try {
                        if (consoleMessage != null) {
                            String level = consoleMessage.messageLevel() == null
                                    ? "?" : consoleMessage.messageLevel().name();
                            logConsole(level, consoleMessage.message());
                        }
                    } catch (Throwable ignored) {
                    }
                    return true;
                }

                // fix50：照抄 TVBox——JS 弹窗直接吞掉（返回 true），不弹系统框
                // 卡住解析。
                @Override
                public boolean onJsAlert(WebView view, String url, String message,
                        android.webkit.JsResult result) {
                    return true;
                }

                @Override
                public boolean onJsConfirm(WebView view, String url, String message,
                        android.webkit.JsResult result) {
                    return true;
                }

                @Override
                public boolean onJsPrompt(WebView view, String url, String message,
                        String defaultValue, android.webkit.JsPromptResult result) {
                    return true;
                }
            });
            // v52：挂法改回 TVBox 原样——1x1 addContentView 挂窗口最上层。
            // TVBox 和咱们的源一模一样（都是 parse=1 + 同一个播放页 +
            // 同一套 header），设置也是 v42 原样照抄的，剩下的差别就是
            // 怎么挂：TVBox 1x1 在最上层（有非零可见区域，不被节流），
            // 咱们 v43 是满屏挂最底层、被播放器界面全盖住——defer 脚本
            // 下了也不执行（v47），疑似被当成不可见而节流。v44 满屏放
            // 最上层更差（盖住整个播放器），但 1x1 在最上层不盖东西，
            // TVBox 就是这么跑的。v41 试过 1x1，但那时还没 v46 的 stub，
            // 同步脚本卡住把什么都盖住了；现在 stub + 注入 + WASM 修补
            // 都有了，再试一次挂法。验证弹窗和 cleanupWebView 都是用
            // webView.getParent() 通取的，换挂法不用另改。
            try {
                boolean attached = false;
                if (activity != null) {
                    try {
                        activity.addContentView(webView,
                                new ViewGroup.LayoutParams(1, 1));
                        attached = true;
                    } catch (Throwable ignored) {
                    }
                }
                if (!attached && parent != null) {
                    parent.addView(webView,
                            new FrameLayout.LayoutParams(1, 1));
                }
            } catch (Throwable ignored) {
            }
            // 初始请求带上 playerContent 的 header（Referer 之类解析页可能要认）。
            Map<String, String> extra = headers == null
                    ? new HashMap<String, String>() : headers;
            // fix33：原版 start() 里 setAcceptThirdPartyCookies(this, true)。
            try {
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
            } catch (Throwable ignored) {
            }
            // v56：构建指纹改成 v56（注入/kick 改成快轮询，不等 6/14 秒探针）
            //——日志里有没有 "native sniffer start v56" 这一行，就能证明装的包
            // 是不是最新构建，不再靠猜。
            SpiderLog.log("native sniffer start v56");
            webView.loadUrl(url, extra);
            timeoutTask = new Runnable() {
                @Override
                public void run() {
                    onTimeoutInner();
                }
            };
            handler.postDelayed(timeoutTask, TIMEOUT_MS);
            // fix32：驱动注入第二通道——loadUrl 后约 3 秒再注入一次，不再只依赖
            // onPageFinished（它可能根本不触发）。JS 守卫保证只装一次。
            driverTask = new Runnable() {
                @Override
                public void run() {
                    injectDriver();
                    // sniff-verify-fix1：3 秒也查一次验证页，不等 6 秒探针。
                    checkVerifyPage();
                }
            };
            handler.postDelayed(driverTask, 3000);
            // fix32：探针改由 start() 调度（start 后约 6 秒、约 14 秒各一次；
            // fix33 再加一次约 30 秒），不再挂在 onPageFinished 上。
            scheduleProbes();
            // v56 提速：再加一路 1 秒快轮询查注入条件，满足立刻注，不等 6 秒探针。
            startFastInjectPoll();
        } catch (Throwable e) {
            SpiderLog.log("native sniffer fail start " + e);
            destroy();
            postTimeout();
        }
    }

    /** fix32 驱动 JS：抽成常量，两路注入（onPageFinished + start 后 3 秒）共用。 */
    private static final String DRIVER_JS =
            "(function(){"
            + "if(window.__zakaSniffDriver)return;"
            + "window.__zakaSniffDriver=true;var n=0;"
            + "function drive(){n++;"
            + "if(n>30){clearInterval(window.__zakaSniffTimer);return;}"
            + "try{"
            + "if(!window.__zakaSniffTriggered){"
            + "var em=window.episodeManagerInstance;"
            + "if(em&&em.autoLoadCurrentEpisode){"
            + "window.__zakaSniffTriggered=true;"
            + "em.autoLoadCurrentEpisode();"
            + "var a=document.querySelector('a[data-line=\"1\"][data-episode=\"1\"]');"
            + "if(a){a.click();}}}"
            + "var vs=document.querySelectorAll('video');"
            + "var anyPlaying=false;"
            + "for(var i=0;i<vs.length;i++){var v=vs[i];"
            + "if(!v.paused){anyPlaying=true;}"
            + "try{v.play();}catch(e){}}"
            + "var ap=window.artPlayerInstance;"
            + "if(ap&&ap.player&&ap.player.play){try{ap.player.play();}catch(e){}}"
            + "if(n>1&&!anyPlaying){var box=document.querySelector('.video-player');"
            + "if(box){box.click();}}"
            + "}catch(e){}}"
            + "drive();window.__zakaSniffTimer=setInterval(drive,1500);"
            + "})();";

    /** fix32 注入驱动：两路共用（onPageFinished + start 后 3 秒延时）。 */
    private void injectDriver() {
        if (destroyed || done) return;
        final WebView wv = webView;
        if (wv == null) return;
        try {
            // fix42：先注反 webdriver（Aizy 的做法），再注驱动。两路注入
            // 都走这里，onPageFinished 不触发时 3 秒那路也一样注到。
            wv.evaluateJavascript(WebViewSettingsMgr.ANTI_WEBDRIVER_JS, null);
            wv.evaluateJavascript(DRIVER_JS, null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix42 + sniff-verify-fix1：判断当前页是不是人机验证/登录墙，
     * 返回标记串（空串=不是）：page:* 整页挑战（Cloudflare 等）、
     * widget:* 嵌入式验证组件（Turnstile/reCAPTCHA/hCaptcha/滑块，
     * 必须可见才算，隐藏的组件不弹）、login:* 登录墙（可见密码框 +
     * 标题/URL/表单带登录字样 + 页面没有 video）。宁漏不误：正文只认
     * 强特征，普通页面出现“验证/登录”字样不弹。
     */
    private static final String VERIFY_CHECK_JS =
            "(function(){"
            + "try{"
            + "var t=(document.title||'').toLowerCase();"
            + "var u=(location.href||'').toLowerCase();"
            + "var b='';"
            + "try{b=(document.body?document.body.innerText:'').slice(0,3000).toLowerCase();}catch(e){}"
            + "var reT=/cloudflare|attention required|just a moment|verify you are human|captcha|人机验证|安全检查/;"
            + "var reU=/cloudflare|\\/captcha|\\/challenge|\\/verify|\\/human-check/;"
            + "var reB=/checking your browser|verify you are human|are you a robot|confirm you are human|人机验证|请完成验证|安全检查|滑块验证|拖动滑块/;"
            + "if(reT.test(t))return 'page:title';"
            + "if(reU.test(u))return 'page:url';"
            + "if(reB.test(b))return 'page:body';"
            + "function vis(el){try{var r=el.getBoundingClientRect();"
            + "return r.width>10&&r.height>10&&(el.offsetParent!==null||getComputedStyle(el).position==='fixed');}catch(e){return false;}}"
            + "var ws=[['.cf-turnstile','turnstile'],['iframe[src*=\"challenges.cloudflare.com\"]','turnstile'],"
            + "['.g-recaptcha','recaptcha'],['iframe[src*=\"recaptcha\"]','recaptcha'],"
            + "['.h-captcha','hcaptcha'],['iframe[src*=\"hcaptcha.com\"]','hcaptcha'],"
            + "['.geetest_holder','geetest'],['.geetest_panel','geetest'],"
            + "['.nc-container','slider'],['[class*=\"slider-verify\"]','slider'],"
            + "['[class*=\"verify-slider\"]','slider'],['[class*=\"captcha\"]','captcha']];"
            + "for(var i=0;i<ws.length;i++){var els=document.querySelectorAll(ws[i][0]);"
            + "for(var j=0;j<els.length;j++){if(vis(els[j]))return 'widget:'+ws[i][1];}}"
            + "var pw=document.querySelector('input[type=\"password\"]');"
            + "if(pw&&vis(pw)&&!document.querySelector('video')){"
            + "var act='';try{var f=pw.form;if(f)act=(f.action||'').toLowerCase();}catch(e){}"
            + "if(/login|sign.?in|登录|登陆/.test(t)||/login|sign.?in/.test(u)||/login|sign.?in/.test(act))"
            + "return 'login:wall';}"
            + "return '';"
            + "}catch(e){return '';}"
            + "})()";

    /** 从 evaluateJavascript 的返回值里剥掉外层引号。 */
    private static String unquoteJs(String value) {
        if (value == null || "null".equals(value)) return "";
        String v = value.trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
        }
        return v;
    }

    /** fix42：查一次当前页是不是验证页，是就弹验证弹窗（最多 3 次）。 */
    private void checkVerifyPage() {
        if (destroyed || done || verifyDialogShown) return;
        if (verifyDialogCount >= 3) return;
        final WebView wv = webView;
        if (wv == null) return;
        try {
            wv.evaluateJavascript(VERIFY_CHECK_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    try {
                        if (destroyed || done || verifyDialogShown) return;
                        String marker = unquoteJs(value);
                        if (marker.length() > 0) {
                            SpiderLog.log("sniff-verify-fix1 detected marker=" + marker);
                            showVerifyDialog(marker);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix42：把嗅探 WebView 弹出来给用户做验证。
     * 平时嗅探 WebView 是 1x1 挂在窗口里的（fix43），用户看不见；验证页必须人
     * 手点，弹一个 Dialog 把 WebView 装进去给用户看。弹窗期间暂停 45 秒
     * 超时（用户要点验证，需要时间）；点“完成”后收回去、Cookie 落盘、
     * 重新计时 45 秒继续嗅探；点“取消”或直接关掉就按失败处理。
     * 点外面不消失——验证没做完就关掉等于放弃，必须明确点取消。
     */
    private void showVerifyDialog(final String marker) {
        if (destroyed || done || verifyDialogShown) return;
        if (webView == null) return;
        verifyDialogShown = true;
        verifyDialogCount++;
        verifyMarker = marker == null ? "" : marker;
        verifyGoneCount = 0;
        if (timeoutTask != null) {
            handler.removeCallbacks(timeoutTask);
            timeoutTask = null;
        }
        SpiderLog.log("sniff-verify-fix1 dialog show marker=" + verifyMarker
                + " count=" + verifyDialogCount);
        try {
            activity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (destroyed || done) return;
                        if (webView == null) return;
                        try {
                            ViewGroup p = (ViewGroup) webView.getParent();
                            if (p != null) p.removeView(webView);
                        } catch (Throwable ignored) {
                        }
                        // sniff-verify-fix1：弹窗里要能真操作——恢复聚焦
                        // （滑块拖动/输入框打字）和图片加载（验证码图），
                        // 平时嗅探的不可聚焦+屏蔽图片会让验证没法做。
                        try {
                            webView.setFocusable(true);
                            webView.setFocusableInTouchMode(true);
                            webView.getSettings().setBlockNetworkImage(false);
                            webView.requestFocus();
                        } catch (Throwable ignored) {
                        }
                        FrameLayout container = new FrameLayout(activity);
                        int h = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.65);
                        container.setLayoutParams(new ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, h));
                        container.addView(webView, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT));
                        verifyDialog = new AlertDialog.Builder(activity)
                                .setTitle("请完成验证，完成后点继续")
                                .setView(container)
                                .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dialog, int which) {
                                        onVerifyDone(false);
                                    }
                                })
                                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dialog, int which) {
                                        onVerifyCancel();
                                    }
                                })
                                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                                    @Override
                                    public void onCancel(DialogInterface dialog) {
                                        onVerifyCancel();
                                    }
                                })
                                .create();
                        verifyDialog.setCanceledOnTouchOutside(false);
                        verifyDialog.show();
                        startVerifyPollAndCap();
                    } catch (Throwable e) {
                        SpiderLog.log("sniff-verify-fix1 dialog fail " + e);
                        // 弹窗弹不出来就当没验证过，恢复超时继续嗅探。
                        verifyDialogShown = false;
                        restoreSniffViewState();
                        armTimeout();
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * sniff-verify-fix1：弹窗期间的轮询与上限。
     * 整页挑战（page:*）过验后标记会消失——每 2 秒查一次，连续两次
     * 查不到就自动收窗继续嗅探，用户不用再点继续。嵌入式组件过验后
     * 还留在页面上，不自动收，等用户点继续。人工操作上限 3 分钟，
     * 超了按取消走失败框，避免无限挂着。
     */
    private void startVerifyPollAndCap() {
        stopVerifyPollAndCap();
        if (verifyMarker.startsWith("page:")) {
            verifyPollTask = new Runnable() {
                @Override
                public void run() {
                    if (destroyed || done || !verifyDialogShown) return;
                    final WebView wv = webView;
                    if (wv == null) return;
                    try {
                        wv.evaluateJavascript(VERIFY_CHECK_JS, new ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String value) {
                                if (destroyed || done || !verifyDialogShown) return;
                                if (unquoteJs(value).length() == 0) {
                                    verifyGoneCount++;
                                    if (verifyGoneCount >= 2) {
                                        SpiderLog.log("sniff-verify-fix1 marker gone, auto resume");
                                        onVerifyDone(true);
                                        return;
                                    }
                                } else {
                                    verifyGoneCount = 0;
                                }
                                if (verifyPollTask != null) {
                                    handler.postDelayed(verifyPollTask, 2000);
                                }
                            }
                        });
                    } catch (Throwable ignored) {
                        if (verifyPollTask != null) {
                            handler.postDelayed(verifyPollTask, 2000);
                        }
                    }
                }
            };
            handler.postDelayed(verifyPollTask, 2000);
        }
        verifyCapTask = new Runnable() {
            @Override
            public void run() {
                if (destroyed || done || !verifyDialogShown) return;
                SpiderLog.log("sniff-verify-fix1 dialog cap 180s, cancel");
                onVerifyCancel();
            }
        };
        handler.postDelayed(verifyCapTask, 180000);
    }

    private void stopVerifyPollAndCap() {
        if (verifyPollTask != null) {
            handler.removeCallbacks(verifyPollTask);
            verifyPollTask = null;
        }
        if (verifyCapTask != null) {
            handler.removeCallbacks(verifyCapTask);
            verifyCapTask = null;
        }
    }

    /** sniff-verify-fix1：收窗后恢复嗅探态（不可聚焦、屏蔽图片、1x1 挂回窗口）。 */
    private void restoreSniffViewState() {
        if (webView == null) return;
        try {
            webView.setFocusable(false);
            webView.setFocusableInTouchMode(false);
            webView.clearFocus();
            webView.getSettings().setBlockNetworkImage(true);
        } catch (Throwable ignored) {
        }
        try {
            ViewGroup p = (ViewGroup) webView.getParent();
            if (p != null) p.removeView(webView);
        } catch (Throwable ignored) {
        }
        // 必须挂回窗口：脱离窗口的 WebView 会被节流，继续嗅探走不完。
        try {
            boolean attached = false;
            if (activity != null) {
                try {
                    activity.addContentView(webView, new ViewGroup.LayoutParams(1, 1));
                    attached = true;
                } catch (Throwable ignored) {
                }
            }
            if (!attached && parent != null) {
                parent.addView(webView, new FrameLayout.LayoutParams(1, 1));
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * fix42 + sniff-verify-fix1：用户点“继续”或整页挑战自动消失——
     * 收回 WebView、Cookie 落盘、重新计时继续嗅探（同一 WebView 同一
     * 会话，验证 Cookie 不丢）。收窗后再查一次：整页挑战标记还在就
     * 带 Cookie 重载一次；标记没了就注入驱动继续嗅，并延时复查，
     * 又出挑战还能再弹（最多 3 次）。
     */
    private void onVerifyDone(final boolean auto) {
        if (!verifyDialogShown) return;
        verifyDialogShown = false;
        stopVerifyPollAndCap();
        if (auto && verifyDialog != null) {
            try {
                verifyDialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
        verifyDialog = null;
        restoreSniffViewState();
        try {
            SpiderCookieBridge.flush();
            int n = SpiderCookieBridge.countCookies(sniffUrl);
            SpiderLog.log("sniff-verify-fix1 resume auto=" + auto + " cookies=" + n);
        } catch (Throwable ignored) {
        }
        armTimeout();
        final WebView wv = webView;
        if (wv == null || destroyed || done) return;
        try {
            wv.evaluateJavascript(VERIFY_CHECK_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    if (destroyed || done || webView == null) return;
                    String marker = unquoteJs(value);
                    try {
                        if (marker.startsWith("page:")) {
                            SpiderLog.log("sniff-verify-fix1 still page marker=" + marker + ", reload");
                            webView.reload();
                        } else {
                            injectDriver();
                        }
                    } catch (Throwable ignored) {
                    }
                    // 过验后页面跳转/重载可能再出挑战，5 秒后复查一次。
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            checkVerifyPage();
                        }
                    }, 5000);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** fix42：用户点“取消”或直接关掉——按失败处理。 */
    private void onVerifyCancel() {
        if (!verifyDialogShown && verifyDialog == null) return;
        verifyDialogShown = false;
        stopVerifyPollAndCap();
        if (verifyDialog != null) {
            try {
                verifyDialog.dismiss();
            } catch (Throwable ignored) {
            }
            verifyDialog = null;
        }
        SpiderLog.log("sniff-verify-fix1 cancel marker=" + verifyMarker);
        if (destroyed || done) return;
        done = true;
        cleanupWebView();
        postTimeout();
    }

    /** fix42：重新挂一个 45 秒超时（弹窗“完成”后、或弹窗弹不出来时用）。 */
    private void armTimeout() {
        if (destroyed || done) return;
        if (timeoutTask != null) handler.removeCallbacks(timeoutTask);
        timeoutTask = new Runnable() {
            @Override
            public void run() {
                onTimeoutInner();
            }
        };
        handler.postDelayed(timeoutTask, TIMEOUT_MS);
    }

    /** fix31 状态探针 JS：返回 JSON 字符串（Alpine/剧集链接/video/错误/可见性）。 */
    private static final String PROBE_JS =
            "(function(){var r={};"
            + "try{"
            + "r.alpine=typeof window.Alpine;"
            // fix53：defer 脚本诊断——alpine/app.ultra 的 <script> 标签在不在
            // DOM 里。标签在、Alpine 还是 undefined = 下了没执行；标签不在 =
            // 解析根本没到那一行。
            + "r.alpTag=!!document.querySelector('script[src*=\"alpine\"]');"
            + "r.appTag=!!document.querySelector('script[src*=\"app.ultra\"]');"
            + "r.em=!!window.episodeManagerInstance;"
            + "r.link=!!document.querySelector('a[data-line=\"1\"][data-episode=\"1\"]');"
            + "r.videos=document.querySelectorAll('video').length;"
            // v55：v54 探针 videos 从 0 变 1（桩建了真 video），但 m3u8 没被
            // 请求——不知道地址到没到 video.src、播放器的 url 又是什么。
            // vsrc = 第一个 video 元素的实际 src；aurl = 桩 Artplayer 的 url。
            + "var _v=document.querySelector('video');r.vsrc=_v?(_v.currentSrc||_v.src||''):'';"
            + "r.aurl=(window.artPlayerInstance&&window.artPlayerInstance.player)?(window.artPlayerInstance.player.url||''):'';"
            + "r.ap=!!window.artPlayerInstance;"
            + "r.wasmCfg=!!document.getElementById('wasm-cfg');"
            // fix44：定位解析卡点——body（64 行）、navbar（约 70 行）、
            // .video-player（约 404 行）依次出现在哪，卡点就在最后一个
            // 出现和第一个没出现的元素之间；body 都没有就是卡在同步脚本。
            + "r.body=!!document.body;"
            + "r.nav=!!document.getElementById('navbar');"
            + "r.vp=!!document.querySelector('.video-player');"
            // fix45：钉死卡在哪个同步脚本——Hls（58 行）、Artplayer（59 行）
            // 是否已定义。Hls 未定义就是卡在 hls.js 没下完；Hls 有了、Artplayer
            // 没有就是卡在 artplayer.js；两个都有、body 还没有就是卡在 danmaku
            //（61 行）或 artplayer-ads（63 行）。
            + "r.hls=typeof window.Hls;"
            + "r.artp=typeof window.Artplayer;"
            + "var o=document.getElementById('player-error-overlay');"
            + "r.errShown=!!(o&&o.style.display&&o.style.display!=='none');"
            + "var m=document.getElementById('player-error-message');"
            + "r.errMsg=m?m.textContent:'';"
            + "r.vis=document.visibilityState;"
            + "r.ready=document.readyState;"
            + "}catch(e){r.err='probe:'+e;}"
            + "return JSON.stringify(r);})()";

    /** fix31 状态探针：把页面关键状态记进日志（回调值是 JSON 字符串本身，直接原样记）。 */
    private void runProbe() {
        if (destroyed || done) return;
        final WebView wv = webView;
        if (wv == null) return;
        try {
            wv.evaluateJavascript(PROBE_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    try {
                        SpiderLog.log("native sniffer probe " + value);
                    } catch (Throwable ignored) {
                    }
                    // fix57：触发条件修了两处。v48 的注入一次都没跑，因为
                    // evaluateJavascript 回调收到的 value 是 JSON 转义过的
                    // 字符串（"{\"alpine\":\"undefined\",...}"，引号前有反斜杠），
                    // 之前按不带反斜杠的 "alpine":"undefined" 匹配，永远对不上。
                    // 现在按转义后的样子匹配。另外放宽：ready 不用等 interactive，
                    // body 出来（集数链接已在 DOM 里）就可以注，免得解析一直
                    // loading 就永远不注。只做一次（deferInjected）。
                    try {
                        if (value != null
                                && value.contains("\\\"alpine\\\":\\\"undefined\\\"")
                                && (value.contains("\\\"ready\\\":\\\"interactive\\\"")
                                        || value.contains("\\\"ready\\\":\\\"complete\\\"")
                                        || value.contains("\\\"body\\\":true"))) {
                            injectDeferScripts();
                        }
                    } catch (Throwable ignored) {
                    }
                    // fix58：注入完了（deferInjected）、em 有了、videos 还是 0 =
                    // 自动加载没跑起来，手动踢一脚 autoLoadCurrentEpisode。
                    // 只踢一次（loadKicked）。
                    try {
                        if (value != null && deferInjected && !loadKicked
                                && value.contains("\\\"em\\\":true")
                                && value.contains("\\\"videos\\\":0")) {
                            kickEpisodeLoad();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
        // fix42：探针时间点（6 秒/14 秒/30 秒）也查一次验证页——onPageFinished
        // 可能不触发，挑战页是后来才跳出来的，这里能补上。
        checkVerifyPage();
    }

    /** fix32：start() 后约 6 秒、约 14 秒和约 30 秒各跑一次探针（只排一次）。 */
    private synchronized void scheduleProbes() {
        if (probesScheduled) return;
        probesScheduled = true;
        probeTask6s = new Runnable() {
            @Override
            public void run() {
                runProbe();
            }
        };
        probeTask14s = new Runnable() {
            @Override
            public void run() {
                runProbe();
            }
        };
        // fix33：超时放宽到 45 秒，再加一次 30 秒探针（页面可能 14 秒还没解析完）。
        probeTask30s = new Runnable() {
            @Override
            public void run() {
                runProbe();
            }
        };
        handler.postDelayed(probeTask6s, 6000);
        handler.postDelayed(probeTask14s, 14000);
        handler.postDelayed(probeTask30s, 30000);
    }

    /** 命中一个媒体地址：只取第一个，其余忽略（拦截在 IO 线程跑，所以要同步）。 */
    private synchronized void checkHit(final String url,
            final Map<String, String> requestHeaders) {
        if (done || destroyed) return;
        if (!isMediaUrl(url)) return;
        done = true;
        // fix42：嗅到地址就把 Cookie 落盘——解析页的 Cookie（可能含验证后
        // 的通行 Cookie）已经在 CookieManager 里，flush 一下让爬虫的桥
        // 马上能读到；只记个数不记内容。
        try {
            SpiderCookieBridge.flush();
            int n = SpiderCookieBridge.countCookies(sniffUrl);
            SpiderLog.log("native sniffer hit cookies=" + n
                    + " verifyCount=" + verifyDialogCount);
        } catch (Throwable ignored) {
        }
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                cleanupWebView();
                if (listener != null) listener.onFound(url, requestHeaders);
            }
        });
    }

    /** 45 秒超时回调（主线程）。 */
    private synchronized void onTimeoutInner() {
        if (done || destroyed) return;
        done = true;
        cleanupWebView();
        postTimeout();
    }

    private void postTimeout() {
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onTimeout();
            }
        });
    }

    /** 停掉并销毁嗅探 WebView（主线程调；可重复调）。 */
    private void cleanupWebView() {
        stopVerifyPollAndCap();
        verifyDialogShown = false;
        // fix42：验证弹窗还开着就先关掉（退出播放页、切集、超时都会走到这里）。
        if (verifyDialog != null) {
            try {
                verifyDialog.dismiss();
            } catch (Throwable ignored) {
            }
            verifyDialog = null;
        }
        if (timeoutTask != null) {
            handler.removeCallbacks(timeoutTask);
            timeoutTask = null;
        }
        if (probeTask6s != null) {
            handler.removeCallbacks(probeTask6s);
            probeTask6s = null;
        }
        if (probeTask14s != null) {
            handler.removeCallbacks(probeTask14s);
            probeTask14s = null;
        }
        if (probeTask30s != null) {
            handler.removeCallbacks(probeTask30s);
            probeTask30s = null;
        }
        if (driverTask != null) {
            handler.removeCallbacks(driverTask);
            driverTask = null;
        }
        if (webView != null) {
            try {
                webView.stopLoading();
            } catch (Throwable ignored) {
            }
            try {
                ViewGroup p = (ViewGroup) webView.getParent();
                if (p != null) p.removeView(webView);
            } catch (Throwable ignored) {
            }
            try {
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
    }

    /**
     * 销毁嗅探器：页面退出 / 返回键时调；可重复调；销毁后不再回调 listener。
     * 可能在任意线程调，清理动作走 UI 线程。
     */
    public synchronized void destroy() {
        if (destroyed) return;
        destroyed = true;
        done = true;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                cleanupWebView();
            }
        });
    }

    /** header 的 key 大小写都要认（User-Agent / user-agent 都是它）。 */
    private static String findHeader(Map<String, String> headers, String name) {
        if (headers == null) return null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }
}
