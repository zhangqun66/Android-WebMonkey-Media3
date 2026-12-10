package com.github.warren_bank.webmonkey.spider;

/**
 * fix63（2026-12-03）：WmJsSpider（JsExternalSpider 固化，QuickJS 跑 /lz/js 脚本）。
 *
 * 来源：用户提供的 sojar 源码（spider.zip 里的 Init.java / JsExternalSpider.java /
 * ServerManager.java），只搬 JsServer/PyServer/ServerManager 这一条线及其直接依赖，
 * 其余（Init.init、MusicUiManager、Ui、PY.java 等）一律没搬。
 * 改动：包名改成 WebMonkey 的；Init.context() 改成启动时存下的 Application；
 * Proxy.handle / JsExternalSpider 拆成独立的 WmProxy / WmJsSpider。
 * 编进 App 之后，8083（JsServer）、18080（JarApiServer）、18088（SjblApiServer）
 * 都是 App 自带的，不再依赖运行时加载的任何 jar（远程 jar、bb.jar、sojar.jar
 * 都不再是 JsServer 的来源）。PyServer 也搬进来了，但 App 的 py 源走 Chaquopy
 *（PyExternalSpider 进程内跑），不走 8082，所以 WmServerManager 启动时不拉 PyServer。
 * 只改包名和类名，逻辑一字未动。QuickJS 依赖 App 已有
 *（wang.harlon.quickjs:wrapper-android:3.2.3，见 WebMonkey/build.gradle 第 2 期注释）。
 * 注意：它只服务固化的 WmJsServer（8083，csp_PY 聚合）；直接的 .js 文件源
 * 仍走 SiteApi.getSpider → 加载的 jar 里的 JsExternalSpider（原有行为，不动）。
 */

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import com.github.catvod.bean.Result;
import com.github.catvod.crawler.Spider;
import com.whl.quickjs.wrapper.JSArray;
import com.whl.quickjs.wrapper.JSCallFunction;
import com.whl.quickjs.wrapper.JSFunction;
import com.whl.quickjs.wrapper.JSObject;
import com.whl.quickjs.wrapper.QuickJSContext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class WmJsSpider extends Spider {

    private static final String TAG = "WmJsSpider";

    private QuickJSContext qjs;
    private JSObject globalObj;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<JSCallFunction> retainList = new ArrayList<>();

    // host-compat-audit1: per-instance client with its own cookie
    // jar. The old static client had no CookieJar at all, so JS
    // req/http logins never persisted cookies between calls; a
    // shared jar would leak cookies across sites.
    private final Map<String, List<Cookie>> cookieStore =
            new HashMap<String, List<Cookie>>();
    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .cookieJar(new CookieJar() {
                @Override
                public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
                    synchronized (cookieStore) {
                        List<Cookie> kept = new ArrayList<Cookie>();
                        List<Cookie> old = cookieStore.get(url.host());
                        if (old != null) {
                            for (Cookie c : old) {
                                boolean replaced = false;
                                for (Cookie n : cookies) {
                                    if (c.name().equals(n.name())
                                            && c.path().equals(n.path())) {
                                        replaced = true;
                                        break;
                                    }
                                }
                                if (!replaced
                                        && c.expiresAt() > System.currentTimeMillis()) {
                                    kept.add(c);
                                }
                            }
                        }
                        for (Cookie n : cookies) {
                            if (n.expiresAt() > System.currentTimeMillis()) {
                                kept.add(n);
                            }
                        }
                        cookieStore.put(url.host(), kept);
                    }
                }

                @Override
                public List<Cookie> loadForRequest(HttpUrl url) {
                    synchronized (cookieStore) {
                        List<Cookie> out = new ArrayList<Cookie>();
                        List<Cookie> stored = cookieStore.get(url.host());
                        if (stored != null) {
                            for (Cookie c : stored) {
                                if (c.matches(url)
                                        && c.expiresAt() > System.currentTimeMillis()) {
                                    out.add(c);
                                }
                            }
                        }
                        return out;
                    }
                }
            })
            .build();

    // host-compat-audit1: site identity for local storage and
    // proxy routing; SiteApi sets it before init (py already had it,
    // js never did, so this.siteKey/local were unusable per site).
    private String siteKey = "";
    private Context appContext;

    public void setSiteKey(String key) {
        siteKey = key == null ? "" : key;
    }

    private static final String DEFAULT_JS_PATH = "/storage/emulated/0/lz/js/独播库.js";

    private boolean isInitSuccess = true;
    private String initErrorMessage = "";
    private static volatile String lastRequestUrl = "";

    // ==================== 安全标准加载 SO ====================
    private static volatile boolean sSoInitialized = false;

    private static synchronized void ensureQuickJsLoaded(Context context) {
        if (sSoInitialized) return;
        try {
            Class<?> loaderClz = Class.forName("com.whl.quickjs.android.QuickJSLoader");
            Method m = loaderClz.getMethod("init");
            m.invoke(null);
            sSoInitialized = true;
            return;
        } catch (Throwable ignored) {}

        try {
            Class<?> loaderClz = Class.forName("com.whl.quickjs.wrapper.QuickJSLoader");
            Method m = loaderClz.getMethod("init");
            m.invoke(null);
            sSoInitialized = true;
            return;
        } catch (Throwable ignored) {}

        try {
            System.loadLibrary("quickjs");
            sSoInitialized = true;
        } catch (Throwable ignored) {}
    }

    private static String computeMd5(String input) {
        if (input == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String computeSha1(String input) {
        if (input == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public void init(Context context, String extend) {
        appContext = context == null ? null : context.getApplicationContext();
        try { super.init(context, extend); } catch (Throwable e) {
            SpiderLog.log("host-compat-audit1 js super.init fail: " + e);
        }
        runSafe(new Callable<Object>() {
            @Override public Object call() {
            try {
                retainList.clear();
                initErrorMessage = "";

                // 1. 安全初始化底层 SO
                ensureQuickJsLoaded(context);

                qjs = QuickJSContext.create();
                globalObj = qjs.getGlobalObject();

                // 2. 注入全局沙盒环境
                qjs.evaluate("const globalThis = this; const window = this; const self = this;", "polyfill.js");
                // host-compat-audit1: local is bound after native
                // methods below (persistent, per site); the old
                // in-memory object lost logins on every restart.

                // 3. 注入 ES6 关键类
                String urlPolyfill =
                    "if (typeof URLSearchParams === 'undefined') {\n" +
                    "    globalThis.URLSearchParams = function(init) {\n" +
                    "        this.params = {};\n" +
                    "        if (typeof init === 'string') {\n" +
                    "            let pairs = init.split('&');\n" +
                    "            for (let pair of pairs) {\n" +
                    "                let parts = pair.split('=');\n" +
                    "                if (parts[0]) {\n" +
                    "                    this.params[decodeURIComponent(parts[0])] = decodeURIComponent(parts[1] || '');\n" +
                    "                }\n" +
                    "            }\n" +
                    "        }\n" +
                    "    };\n" +
                    "    globalThis.URLSearchParams.prototype.get = function(key) { return this.params[key] || null; };\n" +
                    "    globalThis.URLSearchParams.prototype.set = function(key, val) { this.params[key] = val; };\n" +
                    "    globalThis.URLSearchParams.prototype.toString = function() {\n" +
                    "        return Object.keys(this.params).map(k => encodeURIComponent(k) + '=' + encodeURIComponent(this.params[k])).join('&');\n" +
                    "    };\n" +
                    "}\n" +
                    "if (typeof URL === 'undefined') {\n" +
                    "    globalThis.URL = function(url, base) { this.href = url; };\n" +
                    "}\n";
                qjs.evaluate(urlPolyfill, "url_polyfill.js");

                // 4. 注册所有 Java 原生底层方法（同时绑定 _nativeHttp / _http）
                injectNativeMethods();

                // 5. 用纯 JS 对象重构包装 http 和 req，并对齐各种别名
                String advancedPolyfills =
                    "globalThis._http = globalThis._http || globalThis._nativeHttp;\n" +
                    "const _rawHttp = globalThis._http || globalThis._nativeHttp;\n" +
                    "globalThis.http = function(url, opt) { return _rawHttp(url, opt); };\n" +
                    "globalThis.http.get = function(url, opt) { opt = opt || {}; opt.method = 'GET'; return _rawHttp(url, opt); };\n" +
                    "globalThis.http.post = function(url, opt) { opt = opt || {}; opt.method = 'POST'; return _rawHttp(url, opt); };\n" +
                    "globalThis.req = globalThis.http;\n" +
                    "globalThis.md5X = function(s) { return globalThis.md5(s); };\n" +
                    "globalThis.sha1X = function(s) { return globalThis.sha1(s); };\n";
                qjs.evaluate(advancedPolyfills, "http_wrap.js");
                // host-compat-audit1: local.get/set/delete in both
                // shapes: FongMi (key, default) and classic drpy
                // (rule, key[, value]).
                qjs.evaluate(
                    "globalThis.local = {"
                    + " get: function(a, b) {"
                    + "   if (b !== undefined && typeof b === 'string') {"
                    + "     var v = _wmLocalGet(a + '_' + b);"
                    + "     if (v !== null && v !== undefined) return v;"
                    + "   }"
                    + "   var v2 = _wmLocalGet(String(a));"
                    + "   return (v2 === null || v2 === undefined)"
                    + "     ? (b === undefined ? null : b) : v2;"
                    + " },"
                    + " set: function(a, b, c) {"
                    + "   if (c !== undefined) _wmLocalSet(a + '_' + b, String(c));"
                    + "   else _wmLocalSet(String(a), String(b));"
                    + " },"
                    + " delete: function(a, b) {"
                    + "   if (b !== undefined) _wmLocalDelete(a + '_' + b);"
                    + "   _wmLocalDelete(String(a));"
                    + " }"
                    + "};", "local.js");

                // 6. 载入附加库
                String httpJs = readAssetOrLocal(context, "js/lib/http.js",
                        "/storage/emulated/0/lz/js/lib/http.js",
                        "/storage/emulated/0/lz/js/http.js");
                if (!httpJs.isEmpty()) qjs.evaluate(httpJs, "http.js");

                String cryptoJs = readAssetOrLocal(context, "js/lib/crypto-js.js",
                        "/storage/emulated/0/lz/js/lib/crypto-js.js",
                        "/storage/emulated/0/lz/js/crypto-js.js");
                if (!cryptoJs.isEmpty()) {
                    qjs.evaluate(cryptoJs, "crypto-js.js");
                    qjs.evaluate("if(typeof CryptoJS === 'undefined' && typeof module !== 'undefined' && module.exports) { globalThis.CryptoJS = module.exports.CryptoJS || module.exports; }", "crypto_bind.js");
                }

                qjs.evaluate("var module = { exports: {} }; var exports = module.exports;", "mod.js");

                // host-compat-audit1: JSON ext {"path":..., "extend":cfg}
                // (SiteApi now preserves site config for direct js);
                // cfg is what spider init(cfg) receives, plain path
                // form keeps the old init(path) behaviour.
                String targetJsPath = (extend == null || extend.isEmpty()) ? DEFAULT_JS_PATH : extend;
                String initCfg = null;
                if (targetJsPath.trim().startsWith("{")) {
                    try {
                        JSONObject extObj = new JSONObject(targetJsPath);
                        String path = extObj.optString("path", "");
                        if (path.length() > 0) {
                            targetJsPath = path;
                            Object rawCfg = extObj.opt("extend");
                            initCfg = rawCfg == null || rawCfg == JSONObject.NULL
                                    ? "" : String.valueOf(rawCfg);
                        }
                    } catch (Throwable e) {
                        SpiderLog.log("host-compat-audit1 js ext json parse fail: " + e);
                    }
                }
                if (targetJsPath.startsWith("file://")) targetJsPath = targetJsPath.replace("file://", "");

                String script = readLocalFile(targetJsPath);
                if (script.isEmpty()) {
                    isInitSuccess = false;
                    initErrorMessage = "JS文件不存在: " + targetJsPath;
                    return null;
                }

                script = script.replaceAll("(?m)^\\s*import\\s+.*$", "// import removed");
                script = script.replaceAll("(?m)^\\s*export\\s+default\\s+", "globalThis.__biz_export = ");
                script = script.replaceAll("(?m)^\\s*export\\s+", "");

                qjs.evaluate(script, "biz.js");

                String initSpiderJs =
                    "if (!globalThis.__JS_SPIDER__) { \n" +
                    "    let defaultExport = globalThis.__biz_export || module.exports;\n" +
                    "    if (typeof __jsEvalReturn !== 'undefined') {\n" +
                    "        globalThis.__JS_SPIDER__ = __jsEvalReturn();\n" +
                    "    } else if (defaultExport) {\n" +
                    "        globalThis.__JS_SPIDER__ = typeof defaultExport === 'function' ? defaultExport() : defaultExport;\n" +
                    "    }\n" +
                    "}\n";
                qjs.evaluate(initSpiderJs, "spider_init.js");

                // host-compat-audit1: expose siteKey before init.
                try {
                    globalObj.setProperty("siteKey", siteKey);
                    JSObject spiderObj = (JSObject) globalObj.getProperty("__JS_SPIDER__");
                    if (spiderObj != null && siteKey.length() > 0) {
                        spiderObj.setProperty("siteKey", siteKey);
                    }
                } catch (Throwable e) {
                    SpiderLog.log("host-compat-audit1 js siteKey inject fail: " + e);
                }
                callJSInternal("init", initCfg != null ? initCfg : targetJsPath);
                isInitSuccess = true;
                SpiderLog.log("host-compat-audit1 js init done site=" + siteKey
                        + " cfgLen=" + (initCfg == null ? -1 : initCfg.length()));
                Log.d(TAG, "✅ JS 爬虫成功初始化: " + targetJsPath);
            } catch (Throwable e) {
                isInitSuccess = false;
                initErrorMessage = e.getClass().getSimpleName() + ": " + e.getMessage();
                Log.e(TAG, "JS 初始化崩溃: " + initErrorMessage, e);
            }
            return null;
            }
        });
    }

    private android.content.SharedPreferences localPrefs() {
        if (appContext == null) return null;
        return appContext.getSharedPreferences(
                "spider-js-local", Context.MODE_PRIVATE);
    }

    private String localStoreKey(String key) {
        String scope = siteKey.length() > 0 ? siteKey : "default";
        return computeMd5(scope) + ":" + key;
    }

    private void executePendingJobs() {
        if (qjs == null) return;
        try {
            Method targetMethod = null;
            for (Method m : qjs.getClass().getMethods()) {
                if (m.getName().toLowerCase().contains("pendingjob")) {
                    targetMethod = m;
                    break;
                }
            }
            if (targetMethod != null) {
                targetMethod.setAccessible(true);
                Class<?> returnType = targetMethod.getReturnType();
                if (returnType == boolean.class || returnType == Boolean.class) {
                    while (true) {
                        Boolean hasJobs = (Boolean) targetMethod.invoke(qjs);
                        if (hasJobs == null || !hasJobs) break;
                    }
                } else if (returnType == int.class || returnType == Integer.class) {
                    while (true) {
                        Integer count = (Integer) targetMethod.invoke(qjs);
                        if (count == null || count <= 0) break;
                    }
                } else {
                    targetMethod.invoke(qjs);
                }
            }
        } catch (Throwable ignored) {}
    }

    // ==================== 捕获 Promise 异常并把错误栈返回 ====================
    private String callJSInternal(String func, Object... args) {
        try {
            JSObject spiderObj = (JSObject) globalObj.getProperty("__JS_SPIDER__");
            if (spiderObj == null) {
                return "__JAVAERR__:" + func + ":__JS_SPIDER__ is null";
            }
            Object f = spiderObj.getProperty(func);
            if (!(f instanceof JSFunction)) {
                return "__JAVAERR__:" + func + ":not a function, type=" + (f == null ? "null" : f.getClass().getSimpleName());
            }

            Object[] convertedArgs = new Object[args.length];
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof HashMap) {
                    JSObject jsMap = qjs.createNewJSObject();
                    HashMap<?, ?> map = (HashMap<?, ?>) arg;
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        jsMap.setProperty(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                    }
                    convertedArgs[i] = jsMap;
                } else if (arg instanceof List) {
                    JSArray jsArr = qjs.createNewJSArray();
                    List<?> list = (List<?>) arg;
                    for (int j = 0; j < list.size(); j++) {
                        jsArr.setProperty(String.valueOf(j), String.valueOf(list.get(j)));
                    }
                    convertedArgs[i] = jsArr;
                } else {
                    convertedArgs[i] = arg;
                }
            }

            Object res = ((JSFunction) f).call(convertedArgs);

            if (res instanceof JSObject) {
                JSObject jsObj = (JSObject) res;

                if (jsObj.getProperty("then") instanceof JSFunction) {
                    qjs.evaluate(
                        "function _unwrap(p) {" +
                        "  globalThis.__DONE = false;" +
                        "  globalThis.__TMP = '';" +
                        "  try {" +
                        "    p.then(function(r) {" +
                        "      var s;" +
                        "      try { s = (typeof r === 'string' ? r : JSON.stringify(r)); }" +
                        "      catch (je) { s = String(r); }" +
                        "      globalThis.__TMP = s;" +
                        "      globalThis.__DONE = true;" +
                        "    }).catch(function(e) {" +
                        "      var msg = (e && e.stack) ? e.stack : (e && e.message ? e.message : String(e));" +
                        "      globalThis.__TMP = '__ERR__:' + msg;" +
                        "      globalThis.__DONE = true;" +
                        "    });" +
                        "  } catch (ee) {" +
                        "    globalThis.__TMP = '__SYNCERR__:' + String(ee);" +
                        "    globalThis.__DONE = true;" +
                        "  }" +
                        "}", "unwrap.js");
                    ((JSFunction) globalObj.getProperty("_unwrap")).call(jsObj);

                    long start = System.currentTimeMillis();
                    // host-compat-audit1: 10s was too short for
                    // player signing chains; 30s + explicit timeout log.
                    while (System.currentTimeMillis() - start < 30000) {
                        executePendingJobs();
                        Object done = globalObj.getProperty("__DONE");
                        if (done instanceof Boolean && (Boolean) done) {
                            break;
                        }
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException ignored) {}
                    }

                    Object doneAfter = globalObj.getProperty("__DONE");
                    if (!(doneAfter instanceof Boolean)
                            || !((Boolean) doneAfter).booleanValue()) {
                        SpiderLog.log("host-compat-audit1 js " + func
                                + " promise timeout 30s site=" + siteKey);
                    }
                    executePendingJobs();
                    Object tmp = globalObj.getProperty("__TMP");
                    String out = tmp != null ? tmp.toString() : "";
                    globalObj.setProperty("__TMP", (String) null);
                    globalObj.setProperty("__DONE", false);
                    if (out.startsWith("__ERR__:") || out.startsWith("__SYNCERR__:")) {
                        Log.e(TAG, "JS [" + func + "] rejected: " + out);
                    }
                    return out;
                }
                return qjs.stringify(jsObj);
            }
            return res != null ? res.toString() : "";
        } catch (Throwable t) {
            Log.e(TAG, "执行 JS 函数 [" + func + "] 异常: ", t);
            return "__JAVAERR__:" + func + ":" + t.getClass().getSimpleName() + ":" + t.getMessage();
        }
    }

    private String callJS(final String func, final Object... args) {
        if (!isInitSuccess && func.equals("home")) return createErrorJson(initErrorMessage);
        String res = runSafe(new Callable<String>() {
            @Override public String call() {
                String out = callJSInternal(func, args);
                executePendingJobs();
                return out;
            }
        });
        // host-compat-audit1: internal error markers used to be
        // returned to the UI as if they were spider payloads.
        if (res != null && (res.startsWith("__JAVAERR__:")
                || res.startsWith("__ERR__:")
                || res.startsWith("__SYNCERR__:"))) {
            SpiderLog.log("host-compat-audit1 js " + func + " fail site="
                    + siteKey + " err=" + res);
            return "";
        }
        return res == null ? "" : res;
    }

    private void bindFunction(String name, JSCallFunction func) {
        retainList.add(func);
        globalObj.setProperty(name, func);
    }

    private static String resolveAbsoluteUrl(String baseUrl, String relativePath) {
        if (relativePath == null || relativePath.isEmpty()) return "";
        if (relativePath.startsWith("http://") || relativePath.startsWith("https://")) return relativePath;
        try {
            return new java.net.URL(new java.net.URL(baseUrl), relativePath).toString();
        } catch (Exception e) {
            return relativePath;
        }
    }

    private Object doRequest(Object[] args) {
        try {
            String url = (String) args[0];
            lastRequestUrl = url;

            JSONObject options = new JSONObject();
            if (args.length > 1 && args[1] instanceof JSObject) {
                options = new JSONObject(qjs.stringify((JSObject) args[1]));
            }

            Request.Builder builder = new Request.Builder().url(url);
            String contentType = "application/x-www-form-urlencoded";
            boolean hasUa = false;

            JSONObject headers = options.optJSONObject("headers");
            if (headers != null) {
                Iterator<String> keys = headers.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    String val = headers.optString(key);
                    builder.addHeader(key, val);
                    if (key.equalsIgnoreCase("content-type")) {
                        contentType = val;
                    }
                    if (key.equalsIgnoreCase("user-agent")) hasUa = true;
                }
            }

            if (!hasUa) {
                builder.addHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Safari/537.36");
            }
            String method = options.optString("method", "GET").toUpperCase();
            // host-compat-audit1: body and data are both used by JS
            // spiders; methods beyond GET/POST were silently GET.
            String bodyText = options.has("body")
                    ? options.optString("body", "")
                    : options.optString("data", "");
            if ("GET".equals(method) || "HEAD".equals(method)) {
                builder.method(method, null);
            } else {
                builder.method(method, RequestBody.create(
                        MediaType.parse(contentType), bodyText));
            }
            OkHttpClient client = httpClient;
            if (options.optInt("redirect", 1) == 0) {
                client = httpClient.newBuilder()
                        .followRedirects(false)
                        .followSslRedirects(false).build();
            }
            long timeoutMs = options.optLong("timeout", 0);
            if (timeoutMs > 0) {
                client = client.newBuilder()
                        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .build();
            }
            Response response = client.newCall(builder.build()).execute();
            try {
                JSObject jsRes = qjs.createNewJSObject();
                jsRes.setProperty("code", response.code());
                jsRes.setProperty("content", response.body() != null ? response.body().string() : "");
                JSObject jsHeaders = qjs.createNewJSObject();
                okhttp3.Headers respHeaders = response.headers();
                for (String headerName : respHeaders.names()) {
                    // host-compat-audit1: keep original case too;
                    // JS header access is case-sensitive.
                    jsHeaders.setProperty(headerName, respHeaders.get(headerName));
                    jsHeaders.setProperty(headerName.toLowerCase(), respHeaders.get(headerName));
                }
                jsRes.setProperty("headers", jsHeaders);
                return jsRes;
            } finally {
                response.close();
            }
        } catch (Throwable e) {
            SpiderLog.log("host-compat-audit1 js req fail site=" + siteKey
                    + " err=" + e);
            try {
                JSObject jsRes = qjs.createNewJSObject();
                jsRes.setProperty("code", 0);
                jsRes.setProperty("content", "");
                jsRes.setProperty("error", String.valueOf(e));
                jsRes.setProperty("headers", qjs.createNewJSObject());
                return jsRes;
            } catch (Throwable ex) { return null; }
        }
    }

    private void injectNativeMethods() {
        // host-compat-audit1: print/log/console were no-ops; route
        // them into spider-debug like py print.
        JSCallFunction printFunc = new JSCallFunction() {
            @Override public Object call(Object... args) {
                StringBuilder sb = new StringBuilder("js print:");
                for (Object a : args) sb.append(' ').append(String.valueOf(a));
                String line = sb.toString();
                SpiderLog.log(line.length() > 1000
                        ? line.substring(0, 1000) : line);
                return null;
            }
        };
        bindFunction("log", printFunc);
        bindFunction("print", printFunc);
        bindFunction("_wmLocalGet", new JSCallFunction() {
            @Override public Object call(Object... args) {
                android.content.SharedPreferences prefs = localPrefs();
                if (prefs == null || args.length == 0) return null;
                return prefs.getString(
                        localStoreKey(String.valueOf(args[0])), null);
            }
        });
        bindFunction("_wmLocalSet", new JSCallFunction() {
            @Override public Object call(Object... args) {
                android.content.SharedPreferences prefs = localPrefs();
                if (prefs != null && args.length > 1) {
                    prefs.edit().putString(
                            localStoreKey(String.valueOf(args[0])),
                            String.valueOf(args[1])).apply();
                }
                return null;
            }
        });
        bindFunction("_wmLocalDelete", new JSCallFunction() {
            @Override public Object call(Object... args) {
                android.content.SharedPreferences prefs = localPrefs();
                if (prefs != null && args.length > 0) {
                    prefs.edit().remove(
                            localStoreKey(String.valueOf(args[0]))).apply();
                }
                return null;
            }
        });

        // ★ 兼容多种 JS 脚本的原生 http 方法命名
        JSCallFunction httpFunc = new JSCallFunction() {
            @Override public Object call(Object... args) { return doRequest(args); }
        };
        bindFunction("_nativeHttp", httpFunc);
        bindFunction("_http", httpFunc);
        bindFunction("httpGet", httpFunc);
        bindFunction("httpPost", httpFunc);

        bindFunction("pdfa", new JSCallFunction() {
            @Override public Object call(Object... args) {
                String html = args.length > 0 ? String.valueOf(args[0]) : "";
                String rule = args.length > 1 ? String.valueOf(args[1]) : "";
                JSArray array = qjs.createNewJSArray();
                try {
                    Document doc = Jsoup.parse(html);
                    String[] splits = rule.split("&&");
                    Elements elements = doc.select(splits[0]);
                    for (int i = 0; i < elements.size(); i++) {
                        Element el = elements.get(i);
                        String val = el.outerHtml();
                        if (splits.length > 1) {
                            String attr = splits[1];
                            if (attr.equalsIgnoreCase("text")) val = el.text();
                            else if (attr.equalsIgnoreCase("html")) val = el.html();
                            else {
                                val = el.attr(attr);
                                if ((attr.equalsIgnoreCase("href") || attr.equalsIgnoreCase("src")) && !val.startsWith("http") && !lastRequestUrl.isEmpty()) {
                                    val = resolveAbsoluteUrl(lastRequestUrl, val);
                                }
                            }
                        }
                        array.setProperty(String.valueOf(i), val);
                    }
                } catch (Exception ignored) {}
                return array;
            }
        });

        bindFunction("pdfh", new JSCallFunction() {
            @Override public Object call(Object... args) {
                String html = args.length > 0 ? String.valueOf(args[0]) : "";
                String rule = args.length > 1 ? String.valueOf(args[1]) : "";
                try {
                    Document doc = Jsoup.parse(html);
                    String[] splits = rule.split("&&");
                    Elements elements = doc.select(splits[0]);
                    if (elements.isEmpty()) return "";
                    Element el = elements.first();
                    if (splits.length > 1) {
                        String attr = splits[1];
                        if (attr.equalsIgnoreCase("text")) return el.text();
                        if (attr.equalsIgnoreCase("html")) return el.html();
                        String val = el.attr(attr);
                        if ((attr.equalsIgnoreCase("href") || attr.equalsIgnoreCase("src")) && !val.startsWith("http") && !lastRequestUrl.isEmpty()) {
                            val = resolveAbsoluteUrl(lastRequestUrl, val);
                        }
                        return val;
                    }
                    return el.outerHtml();
                } catch (Exception e) { return ""; }
            }
        });

        bindFunction("pd", new JSCallFunction() {
            @Override public Object call(Object... args) {
                String html = args.length > 0 ? String.valueOf(args[0]) : "";
                String rule = args.length > 1 ? String.valueOf(args[1]) : "";
                try {
                    Document doc = Jsoup.parse(html);
                    String[] splits = rule.split("&&");
                    Elements elements = doc.select(splits[0]);
                    if (elements.isEmpty()) return "";
                    Element el = elements.first();
                    if (splits.length > 1) {
                        String attr = splits[1];
                        if (attr.equalsIgnoreCase("text")) return el.text();
                        if (attr.equalsIgnoreCase("html")) return el.html();
                        String val = el.attr(attr);
                        if ((attr.equalsIgnoreCase("href") || attr.equalsIgnoreCase("src")) && !val.startsWith("http") && !lastRequestUrl.isEmpty()) {
                            val = resolveAbsoluteUrl(lastRequestUrl, val);
                        }
                        return val;
                    }
                    return el.outerHtml();
                } catch (Exception e) { return ""; }
            }
        });

        JSObject consoleObj = qjs.createNewJSObject();
        consoleObj.setProperty("log", printFunc);
        consoleObj.setProperty("error", printFunc);
        consoleObj.setProperty("warn", printFunc);
        consoleObj.setProperty("info", printFunc);

        globalObj.setProperty("console", consoleObj);

        bindFunction("md5", new JSCallFunction() {
            @Override public Object call(Object... args) {
                String input = args.length > 0 ? String.valueOf(args[0]) : "";
                return computeMd5(input);
            }
        });

        bindFunction("sha1", new JSCallFunction() {
            @Override public Object call(Object... args) {
                String input = args.length > 0 ? String.valueOf(args[0]) : "";
                return computeSha1(input);
            }
        });

        bindFunction("base64Encode", new JSCallFunction() {
            @Override public Object call(Object... args) {
                String input = args.length > 0 ? String.valueOf(args[0]) : "";
                return Base64.encodeToString(input.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            }
        });

        bindFunction("base64Decode", new JSCallFunction() {
            @Override public Object call(Object... args) {
                String input = args.length > 0 ? String.valueOf(args[0]) : "";
                try {
                    byte[] decoded = Base64.decode(input, Base64.NO_WRAP);
                    return new String(decoded, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    return "";
                }
            }
        });

        bindFunction("aesDecrypt", new JSCallFunction() {
            @Override public Object call(Object... args) {
                if (args.length < 2) return "";
                String encrypted = String.valueOf(args[0]);
                String key = String.valueOf(args[1]);
                String iv = args.length > 2 ? String.valueOf(args[2]) : "1234567890123456";
                try {
                    SecretKeySpec keySpec = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES");
                    IvParameterSpec ivSpec = new IvParameterSpec(iv.getBytes(StandardCharsets.UTF_8));
                    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec);
                    byte[] decrypted = cipher.doFinal(Base64.decode(encrypted, Base64.DEFAULT));
                    return new String(decrypted, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    return "";
                }
            }
        });

        bindFunction("aesEncrypt", new JSCallFunction() {
            @Override public Object call(Object... args) {
                if (args.length < 2) return "";
                String text = String.valueOf(args[0]);
                String key = String.valueOf(args[1]);
                String iv = args.length > 2 ? String.valueOf(args[2]) : "1234567890123456";
                try {
                    SecretKeySpec keySpec = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES");
                    IvParameterSpec ivSpec = new IvParameterSpec(iv.getBytes(StandardCharsets.UTF_8));
                    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec);
                    byte[] encrypted = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
                    return Base64.encodeToString(encrypted, Base64.DEFAULT);
                } catch (Exception e) {
                    return "";
                }
            }
        });
    }

    @Override public String homeContent(boolean filter) { return callJS("home", filter); }
    @Override public String homeVideoContent() { return callJS("homeVod"); }
    @Override public String categoryContent(String tid, String pg, boolean f, HashMap<String, String> ext) {
        return callJS("category", tid == null ? "" : tid,
                pg == null || pg.length() == 0 ? "1" : pg, f,
                ext == null ? new HashMap<String, String>() : ext);
    }
    @Override public String detailContent(List<String> ids) {
        return callJS("detail",
                ids == null || ids.isEmpty() || ids.get(0) == null
                        ? "" : ids.get(0));
    }
    @Override public String searchContent(String key, boolean quick) { return callJS("search", key == null ? "" : key, quick); }

    // fix80h：同 WmPySpider——SiteApi 调 3 参数版，之前只覆写了 2 参数版，
    // 3 参数版掉回基类直接 return ""，所有 js 源搜索也是空。补上。
    @Override public String searchContent(String key, boolean quick, String pg) { return callJS("search", key == null ? "" : key, quick, (pg == null || pg.length() == 0) ? "1" : pg); }

    @Override
    public String playerContent(String flag, String id, List<String> vip) {
        String res = callJS("play", flag == null ? "" : flag,
                id == null ? "" : id,
                vip == null ? new ArrayList<String>() : vip);
        if (res == null || res.trim().isEmpty()) return "";
        String trimmed = res.trim();
        // host-compat-audit1: a JSON array result was wrapped as a
        // playable URL string; only bare URLs get wrapped.
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return Result.get().url(trimmed).string();
        }
        return trimmed;
    }

    private boolean jsHasFunction(final String name) {
        Boolean has = runSafe(new Callable<Boolean>() {
            @Override public Boolean call() {
                if (globalObj == null) return Boolean.FALSE;
                JSObject spiderObj = (JSObject) globalObj.getProperty("__JS_SPIDER__");
                return Boolean.valueOf(spiderObj != null
                        && spiderObj.getProperty(name) instanceof JSFunction);
            }
        });
        return has != null && has.booleanValue();
    }

    // host-compat-audit1: contract hooks JS spiders may define.
    public boolean isVideoFormat(String url) {
        if (!jsHasFunction("isVideoFormat")) return false;
        String out = callJS("isVideoFormat", url == null ? "" : url);
        return "true".equalsIgnoreCase(out == null ? "" : out.trim());
    }

    public boolean manualVideoCheck() {
        if (!jsHasFunction("manualVideoCheck")) return false;
        String out = callJS("manualVideoCheck");
        return "true".equalsIgnoreCase(out == null ? "" : out.trim());
    }

    public String liveContent(String url) {
        if (!jsHasFunction("live")) return "";
        return callJS("live", url == null ? "" : url);
    }

    public String action(String action) {
        if (!jsHasFunction("action")) return "";
        return callJS("action", action == null ? "" : action);
    }

    @Override
    public Object[] proxyLocal(final Map<String, String> params) {
        if (params == null || params.isEmpty()) return null;
        return runSafe(new Callable<Object[]>() {
            @Override public Object[] call() {
            try {
                JSObject spiderObj = (JSObject) globalObj.getProperty("__JS_SPIDER__");
                if (spiderObj == null) return null;
                // host-compat-audit1: spiders override proxy (new)
                // or localProxy (classic); array results may carry
                // a 4th headers element and dict results
                // {code,type,content,headers} are also legal.
                String[] candidates = new String[]{"proxy", "localProxy"};
                for (String name : candidates) {
                    Object f = spiderObj.getProperty(name);
                    if (!(f instanceof JSFunction)) continue;
                    JSObject jsParams = qjs.createNewJSObject();
                    for (Map.Entry<String, String> entry : params.entrySet()) {
                        jsParams.setProperty(entry.getKey(),
                                entry.getValue() == null ? "" : entry.getValue());
                    }
                    Object res = ((JSFunction) f).call(jsParams);
                    Object[] normalized = normalizeJsProxyResult(res, name);
                    if (normalized != null) return normalized;
                }
                SpiderLog.log("host-compat-audit1 js proxyLocal no usable"
                        + " result site=" + siteKey
                        + " type=" + params.get("type"));
            } catch (Throwable t) {
                SpiderLog.log("host-compat-audit1 js proxyLocal fail site="
                        + siteKey + " err=" + t);
                Log.e(TAG, "JS proxyLocal 执行异常: ", t);
            }
            return null;
            }
        });
    }

    private Object[] normalizeJsProxyResult(Object res, String via) {
        try {
            int code = 200;
            String mime = "application/octet-stream";
            Object content = null;
            Map<String, String> headers = new HashMap<String, String>();
            if (res instanceof JSArray) {
                JSArray arr = (JSArray) res;
                try {
                    code = (int) Double.parseDouble(String.valueOf(arr.get(0)));
                } catch (Throwable ignored) {}
                Object mimeObj = arr.get(1);
                if (mimeObj != null && !"null".equals(String.valueOf(mimeObj))) {
                    mime = String.valueOf(mimeObj);
                }
                content = arr.get(2);
                Object headersObj = null;
                try { headersObj = arr.get(3); } catch (Throwable ignored) {}
                if (headersObj instanceof JSObject) {
                    JSONObject h = new JSONObject(qjs.stringify((JSObject) headersObj));
                    Iterator<String> keys = h.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        headers.put(k, h.optString(k, ""));
                    }
                }
            } else if (res instanceof JSObject) {
                JSONObject obj = new JSONObject(qjs.stringify((JSObject) res));
                if (!obj.has("content") && !obj.has("body")
                        && !obj.has("code") && !obj.has("status")) {
                    return null;
                }
                code = obj.optInt("code", obj.optInt("status", 200));
                mime = obj.optString("type",
                        obj.optString("contentType", mime));
                content = obj.has("content") ? obj.optString("content", "")
                        : obj.optString("body", "");
                JSONObject h = obj.optJSONObject("headers");
                if (h != null) {
                    Iterator<String> keys = h.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        headers.put(k, h.optString(k, ""));
                    }
                }
            } else if (res instanceof String) {
                content = res;
            } else {
                return null;
            }
            byte[] bytes = new byte[0];
            if (content instanceof byte[]) {
                bytes = (byte[]) content;
            } else if (content != null) {
                bytes = content.toString().getBytes(StandardCharsets.UTF_8);
            }
            SpiderLog.log("host-compat-audit1 js proxyLocal ok via=" + via
                    + " code=" + code + " mime=" + mime
                    + " bytes=" + bytes.length
                    + " headers=" + headers.size() + " site=" + siteKey);
            return new Object[]{Integer.valueOf(code), mime,
                    new ByteArrayInputStream(bytes), headers};
        } catch (Throwable t) {
            SpiderLog.log("host-compat-audit1 js proxyLocal normalize"
                    + " fail via=" + via + " err=" + t);
            return null;
        }
    }

    private String readAssetOrLocal(Context context, String assetPath, String... localPaths) {
        String content = "";
        if (context != null) {
            content = readAsset(context, assetPath);
        }
        if (!content.isEmpty()) return content;

        if (localPaths != null) {
            for (String path : localPaths) {
                content = readLocalFile(path);
                if (!content.isEmpty()) return content;
            }
        }
        return "";
    }

    private String readAsset(Context context, String path) {
        try (InputStream is = context.getAssets().open(path)) {
            byte[] buffer = new byte[is.available()];
            is.read(buffer);
            return new String(buffer, StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    private String readLocalFile(String path) {
        try {
            File file = new File(path);
            if (!file.exists()) return "";
            BufferedReader br = new BufferedReader(new FileReader(file));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append("\n");
            br.close();
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private <T> T runSafe(Callable<T> task) {
        try {
            Future<T> future = executor.submit(task);
            // host-compat-audit1: unbounded get() hung the caller
            // forever on a stuck script and swallowed every error.
            return future.get(120, TimeUnit.SECONDS);
        } catch (Throwable e) {
            SpiderLog.log("host-compat-audit1 js runSafe fail site="
                    + siteKey + " err=" + e);
            return null;
        }
    }

    @Override
    public void destroy() {
        runSafe(new Callable<Object>() {
            @Override public Object call() {
                retainList.clear();
                if (qjs != null) {
                    try { qjs.destroy(); } catch (Throwable ignored){}
                    qjs = null;
                }
                return null;
            }
        });
        executor.shutdown();
        super.destroy();
    }

    private String createErrorJson(String msg) {
        try {
            JSONObject result = new JSONObject();
            JSONArray classes = new JSONArray();
            JSONObject errClass = new JSONObject();
            errClass.put("type_id", "error");
            errClass.put("type_name", "JS加载失败: " + (msg != null ? msg : "未知错误"));
            classes.put(errClass);
            result.put("class", classes);
            return result.toString();
        } catch (Exception e) { return ""; }
    }
}