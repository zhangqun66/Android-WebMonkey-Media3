package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.utils.Path;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * SiteApi：spider 唯一入口（最小版门面）。
 *
 * 第 1 期只支持 type 3 的 jar spider：按 site.api（csp_Xxx）经 JarLoader
 * 从 jar 里实例化 com.github.catvod.spider.Xxx，调 init 再调接口。
 *
 * 注意：Spider 的方法都是同步阻塞的，绝不能在主线程调。调用方
 * （SpiderRuntime、SpiderBridge）负责在后台线程调这里的方法。
 * 第 3 期补齐了 category / detail / player / search 四个接口，和
 * homeContent 同一个风格：失败返回 "{}"，原因记在 lastError 里。
 */
public class SiteApi {

    private static final String TAG = SiteApi.class.getSimpleName();

    private final Context appContext;
    private final SpiderConfig config;
    private final JarLoader jarLoader;
    private final Map<String, Spider> spiders = new HashMap<String, Spider>();
    // bili-ext-fix2：每个缓存蜘蛛实例 init 时实际用的 ext。ext 变了
    // （配置改了、cookie 合并结果变了）旧实例是旧登录状态，不能复用。
    private final Map<String, String> spiderExts = new HashMap<String, String>();
    // host-compat-audit1: written from spider worker threads, read
    // from UI/bridge threads; volatile so a stale error is not shown.
    private volatile String lastError = "";

    // music-bridge-fix1: last song list per site, for playlist/playIndex
    private static final ConcurrentHashMap<String, JSONArray> musicPlaylists =
            new ConcurrentHashMap<String, JSONArray>();

    // py-proxy-fix6: process-wide cache for direct py/js file spiders.
    // The per-instance spiders map above dies with its SiteApi, and
    // SiteApi is rebuilt on every line apply / cold-start forced
    // re-apply (SpiderLine.setApi(new SiteApi(...))). The proxy
    // server meanwhile keeps dispatching through whichever SiteApi
    // last called SpiderProxyServer.start(). So playerContent could
    // build slug/seq mapping state on one WmPySpider instance while
    // proxyLocal segment lookups ran on another fresh instance with
    // an empty mapping -- yangshipin segments then 503 while the
    // playlist keeps returning 200. TVBox keeps one spider instance
    // per site for the whole process; do the same here: direct
    // py/js spiders live in this static cache keyed by site key
    // (absolute script path), shared by every SiteApi, and are only
    // rebuilt when the script file signature or ext changes.
    private static final Map<String, Spider> directSpiders =
            new HashMap<String, Spider>();
    private static final Map<String, String> directSpiderSigs =
            new HashMap<String, String>();

    private static String directSig(String path, String ext) {
        long mtime = 0;
        long len = 0;
        try {
            File f = new File(path);
            mtime = f.lastModified();
            len = f.length();
        } catch (Throwable ignored) {
        }
        return mtime + "|" + len + "|" + (ext == null ? "" : ext);
    }

    private static int directInstanceId(Spider spider) {
        return spider instanceof WmPySpider
                ? ((WmPySpider) spider).getInstanceId()
                : System.identityHashCode(spider);
    }

    // py-proxy-fix7: playerContent short cache + single-flight.
    // Device log 2026-12-10 19:05 (yangshipin): detail prefetch,
    // player resolve and probe re-resolve each ran playerContent
    // for the same episode; every run re-signs upstream (~14s
    // queued) and rotates the slug token, so the playlist built
    // from the earlier slug starts returning the source's 503.
    // TVBox calls playerContent once per episode. Cache a
    // successful result 30s process-wide (prefetch populates,
    // player reuses) and merge concurrent identical calls into
    // one spider call. Probe-dead re-resolve passes forceFresh.
    private static final long PLAYER_CACHE_MS = 30000;
    private static final ConcurrentHashMap<String, Object[]> playerCache =
            new ConcurrentHashMap<String, Object[]>();
    private static final ConcurrentHashMap<String, CountDownLatch> playerInFlight =
            new ConcurrentHashMap<String, CountDownLatch>();

    public SiteApi(Context context, SpiderConfig config) {
        this.appContext = context.getApplicationContext();
        this.config = config;
        this.jarLoader = new JarLoader(appContext);
    }

    public SpiderConfig getConfig() {
        return config;
    }

    /** 第 6 期 fix7：JsServer.start 要一个 Context，用 SiteApi 建时存的那份。 */
    public Context getAppContext() {
        return appContext;
    }

    public JarLoader getJarLoader() {
        return jarLoader;
    }

    /** 最近一次 homeContent 失败的原因（空表示上次没出错）；失败时 SiteApi 只返回 "{}"，原因靠这个字段带出来。 */
    public String getLastError() {
        return lastError;
    }

    public synchronized Spider getSpider(Site site) throws Exception {
        if (site == null) throw new IllegalArgumentException("site is null");
        Spider spider = spiders.get(site.getKey());
        if (spider != null) {
            String usedExt = spiderExts.get(site.getKey());
            String nowExt = site.getExt() == null ? "" : site.getExt();
            if (usedExt == null || usedExt.equals(nowExt)) return spider;
            // bili-ext-fix2：ext 变了，旧实例登录状态过期，扔掉重建。
            SpiderLog.log("bili-ext-fix2 ext changed site=" + site.getKey()
                    + " rebuild spider");
            spiders.remove(site.getKey());
            spiderExts.remove(site.getKey());
            synchronized (directSpiders) {
                directSpiders.remove(site.getKey());
                directSpiderSigs.remove(site.getKey());
            }
            spider = null;
        }
        if (site.getApi() != null && site.getApi().contains("://")) {
            Spider vpm = VpmEngineRegistry.create(site.getKey(), site.getApi());
            if (vpm != null) { vpm.init(appContext, site.getExt()); spiders.put(site.getKey(), vpm); spiderExts.put(site.getKey(), site.getExt()==null?"":site.getExt()); SpiderLog.log("vpm-engine-fix1 spider create api="+site.getApi()); return vpm; }
        }
        if ("csp_YoutubeEngine".equals(site.getApi())) {
            // yt-java-fix1: 内置油管源，纯 Java 引擎不进 jar。
            SpiderYoutube yt = new SpiderYoutube();
            yt.init(appContext, site.getExt());
            spiders.put(site.getKey(), yt);
            spiderExts.put(site.getKey(), site.getExt() == null ? "" : site.getExt());
            SpiderLog.log("yt-java-fix1 spider create");
            return yt;
        }
        if ("csp_Duoju".equals(site.getApi())) {
            SpiderDuoju dj = new SpiderDuoju();
            dj.init(appContext, site.getExt());
            spiders.put(site.getKey(), dj);
            spiderExts.put(site.getKey(), site.getExt() == null ? "" : site.getExt());
            SpiderLog.log("duoju-native spider create");
            return dj;
        }
        if ("csp_FileSpider".equals(site.getApi())) {
            // file-play-fix1: 内置文件播放，不进 jar；ext 是目录，
            // 目录改了靠上面 ext 变化检查重建实例。
            SpiderFile file = new SpiderFile();
            file.setApi(this);
            file.init(appContext, site.getExt());
            spiders.put(site.getKey(), file);
            spiderExts.put(site.getKey(), site.getExt() == null ? "" : site.getExt());
            SpiderLog.log("file-play-fix1 spider create dir=" + site.getExt());
            return file;
        }
        if (site.getType() == Site.TYPE_CMS) {
            // 第 11 期 fix4：SpiderCms 构造改成 (key, api, ext)，和原版
            // CmsExternalSpider(key) + initConfig(siteObj) 对上；key 只用来
            // 拼 makeUrl 的报错，api/paichu/ext 照旧从 Site 里拿。
            SpiderCms cms = new SpiderCms(site.getKey(), site.getApi(), site.getExt());
            spiders.put(site.getKey(), cms);
            SpiderLog.log("native cms spider create key=" + site.getKey());
            return cms;
        }
        if (site.getType() == 4 || site.getType() == 1) {
            // t4-fix1: type 4 远程源照 FongMi 走 HTTP 接口，不进 jar。
            SpiderT4 t4 = new SpiderT4(site.getApi(), site.getExt(), site.getType());
            spiders.put(site.getKey(), t4);
            SpiderLog.log("t4-fix1 spider create key=" + site.getKey());
            return t4;
        }
        if (site.getType() != 3) {
            throw new IllegalArgumentException("phase 1 only supports type 3 (jar spider), site " + site.getKey() + " type=" + site.getType());
        }
        // 第 6 期 fix4：api 是文件路径时（csp_../py/sy/文件.py、csp_xxx.js），
        // 它不是类名，不能直接拼成 com.github.catvod.spider.<路径> 去加载
        // （之前就是这么报 ClassNotFoundException 的）。按后缀走外部蜘蛛：
        // .py → jar 里的 PyExternalSpider，.js → JsExternalSpider，
        // ext 传按配置文件所在目录解析后的绝对路径（和 fix3 的 spider 解析同一规矩）。
        // jar 里没有这两个类时，ClassNotFoundException 会原样报出来（带类名），不吞掉。
        String api = site.getApi();
        String ext = site.getExt() == null ? "" : site.getExt();
        String name = api != null && api.startsWith("csp_") ? api.substring(4) : api;
        if (name != null) {
            String lower = name.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".py") || lower.endsWith(".js")) {
                String resolved = config.resolveApiPath(name);
                String cls = lower.endsWith(".py") ? "PyExternalSpider" : "JsExternalSpider";
                SpiderLog.log("native line: py/js api resolved " + name + " -> " + resolved);
                api = "csp_" + cls;
                if (lower.endsWith(".py") && ext.length() > 0) {
                    // 第 6 期 fix8：原来这里把站点的 JSON ext 整个丢掉、只传文件路径。
                    // jar 的 PyExternalSpider.ExtendConfig.parse 支持 JSON 格式 ext：
                    // {"path": "...", "extend": <配置>}，其中 extend 会原样传给 py
                    // 脚本的 init(cfg)。bb.json 里华视影院（tg_api.py）的 ext 如果带
                    // 配置（频道列表之类），丢掉它 py 脚本 init("") 就回落到内置默认
                    // TG 频道，首页就成了 TG 分类（2026-11-30 07:04 日志：华视影院
                    // class=12，第一分类 AVYYguoji5，和 tgvidio 一模一样）。所以 .py
                    // 且原始 ext 非空时传 JSON 形式：path 是解析后的绝对路径，extend
                    // 是原始 ext 原样（对象/数组直接嵌，普通字符串当字符串）。
                    // JsExternalSpider 的 normalizePath 不解析 JSON、只把 ext 当纯
                    // 路径（读 jar 源码核对过），所以 .js 保持纯路径不动。
                    // host-compat-audit1: never log ext text (may carry
                    // cookie/token); length + shape only.
                    SpiderLog.log("host-compat-audit1 py ext kept site=" + site.getKey()
                            + " extLen=" + ext.length()
                            + " extForm=" + (ext.trim().startsWith("{") ? "object"
                                    : ext.trim().startsWith("[") ? "array" : "plain"));
                    ext = buildPyExtJson(resolved, ext);
                } else if (lower.endsWith(".js")) {
                    // 第 11 期 fix23-js：新版 JS（FongMi 新运行时：ES import +
                    // 全局 net/js）在 jar 的 JsExternalSpider 里跑不起来——
                    // import 行被 jar 的 prepareScript 直接丢掉，net/js/crypto/
                    // TextEncoder 也不存在。先预处理成自包含的 classic 兼容
                    // 文件（ES import 内联 + spider-js-net-shim.js），再把
                    // 展开后的路径交给 jar；classic JS 或预处理失败时
                    // preprocess 返回原路径，不比原来更差。
                    ext = SpiderJsPreprocess.preprocess(appContext, resolved);
                    // host-compat-audit1: direct local .js runs in
                    // WmJsSpider, which understands the JSON ext form;
                    // keep the site config instead of dropping it the
                    // way the jar JsExternalSpider path must.
                    if (name.startsWith("/") && ext != null
                            && site.getExt() != null && site.getExt().length() > 0
                            && !site.getExt().equals(name)) {
                        ext = buildPyExtJson(ext, site.getExt());
                    }
                } else {
                    ext = resolved;
                }
            }
        }
        // fix67：本地 py/js 文件直跑。SpiderSources 扫 /lz/py/sy/、/lz/js/ 出来
        // 的本地文件建成 new Site(absPath, name, 3, "csp_" + absPath)，strip 掉
        // "csp_" 后 name 就是以 "/" 开头的绝对路径；JSON 站的 api 是类名
        // （csp_Xxx）或相对路径，不进这个分支。本地文件是用户自己的机制——
        // 直接读文件跑（WmPySpider 读文件 → Chaquopy，WmJsSpider 读文件 →
        // QuickJS），和系统（jar）是两回事，所以这里直接 new 内置类 + init，
        // 照常进 spiders 缓存，跳过下面全部 jar 逻辑（不 resolve、不 load、
        // 不 initJar、不起 SpiderJsServer）。远程精简 jar 里没有
        // PyExternalSpider 也不影响本地文件。
        // JSON 站仍走下面 jar 流程，一字不动，缺类就按系统原样抛错，不兜底
        // （fix66 的 fallback 已随 fix64 回退删掉，不要再加回来）。
        if (name != null && name.startsWith("/")) {
            String lower = name.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".py") || lower.endsWith(".js")) {
                // py-proxy-fix6: reuse the process-wide instance so
                // home/detail/playerContent/proxyLocal all share the
                // same py object and its in-memory state, whichever
                // SiteApi instance happens to serve the call.
                String sig = directSig(name, ext);
                synchronized (directSpiders) {
                    Spider cached = directSpiders.get(site.getKey());
                    if (cached != null && sig.equals(directSpiderSigs.get(site.getKey()))) {
                        if (cached instanceof WmPySpider) {
                            ((WmPySpider) cached).setSiteKey(site.getKey());
                        }
                        if (cached instanceof WmJsSpider) {
                            ((WmJsSpider) cached).setSiteKey(site.getKey());
                        }
                        SpiderProxyServer.start(this);
                        spiders.put(site.getKey(), cached);
                        SpiderLog.log("py-proxy-fix6 instance reuse id="
                                + directInstanceId(cached)
                                + " site=" + site.getKey());
                        return cached;
                    }
                    if (cached != null) {
                        SpiderLog.log("py-proxy-fix6 instance rebuild id="
                                + directInstanceId(cached)
                                + " reason=file-or-ext-changed site=" + site.getKey());
                        directSpiders.remove(site.getKey());
                        directSpiderSigs.remove(site.getKey());
                    }
                }
                Spider direct = lower.endsWith(".py") ? new WmPySpider() : new WmJsSpider();
                // py-compat-fix2: dynamic site key is the absolute
                // script path; hand it to the py spider before init
                // so self.proxyUrl() carries a routable siteKey, and
                // make sure the local proxy is up even when no jar
                // site was opened first.
                if (direct instanceof WmPySpider) {
                    ((WmPySpider) direct).setSiteKey(site.getKey());
                }
                if (direct instanceof WmJsSpider) {
                    ((WmJsSpider) direct).setSiteKey(site.getKey());
                }
                SpiderProxyServer.start(this);
                direct.init(appContext, ext);
                spiders.put(site.getKey(), direct);
                synchronized (directSpiders) {
                    directSpiders.put(site.getKey(), direct);
                    directSpiderSigs.put(site.getKey(), sig);
                }
                SpiderLog.log("native py/js direct run: " + site.getKey() + " -> "
                        + (lower.endsWith(".py") ? "WmPySpider" : "WmJsSpider"));
                SpiderLog.log("py-proxy-fix6 instance create id="
                        + directInstanceId(direct) + " site=" + site.getKey());
                return direct;
            }
        }
        // 先 load() 建 DexClassLoader（没调它就 getSpider 会报 "jar not loaded, call load() first"）；同路径重复调是空操作。
        // fix62：spider 字段可能是远程 jar 地址（TVBox 写法：url;md5;hash，
        // 地址常伪装成 .jpg）；先下载到私有目录缓存再交给 JarLoader
        // （它只认本地文件）。本地路径原样返回，不受影响。下载在后台线程
        // 做——getSpider 只在后台调，别在主线程调。
        // fix64：fix63 的 SiteApi 是按原版基线改的，漏了 fix62 这行，解压 fix63 后
        // 远程 jar 下载被整段盖掉（21:34 日志：无 download/cache 行、直接 jar not found）。
        // 本轮把 fix62 的 resolve 和 fix63 的 initJar（当时叫 initGuardJar）合进同一版。
        String jarPath = SpiderJarCache.resolve(appContext.getFilesDir(), config.getSpiderJar());
        // fix67：load() 现在返回是否真重建（JarLoader 改的）。以前这行日志在
        // load() 之前无条件打 "loading jar"，同 jar 复用时也在打，误导人
        // 以为每次点源都重载了 jar；现在按返回值说实话。
        boolean jarRebuilt = jarLoader.load(jarPath);
        SpiderLog.log("SiteApi getSpider " + site.getKey() + ": "
                + (jarRebuilt ? "loading jar " : "jar already loaded, reuse ") + jarPath);
        // fix63/fix69：加载的 jar 必须先调一次它的 Init.init，把 context /
        // native loader 设上，否则后面 getSpider 实例化 spider 时，Guard
        // 的 BaseSpiderGuard（DexNative.getSpider(null, ...)）或 aowu 的
        // NativeAmns（Init.context() 是 null）会在 native 层 / 静态初始化
        // 里崩（Java 侧 catch 不到，或报看不懂的 NoClassDefFoundError）。
        // initJar 通用化：sojar 式 jar（带 Init$JsServer/PyServer，服务已
        // 固化在 App 里）跳过不调，其余有 Init.init 的 jar 都调一次；
        // Init.init 失败时直接抛错，让 homeContent 记 fail、返回 {}。
        if (!jarLoader.initJar()) {
            throw new IllegalStateException("jar init failed: " + config.getSpiderJar());
        }
        // 第 6 期 fix7：jar 刚加载好，立刻用它自己的 DexClassLoader 拉起 JsServer（8083）。
        // 不能在 App.onCreate 做——那时 jar 还没加载，宿主 Class.forName 也永远看不到 jar 里的类
        // （fix6 日志：ClassNotFoundException: com.github.catvod.spider.Init$JsServer）。
        // 每个进程只起一次（SpiderJsServer 里的 AtomicBoolean 守卫）；JS聚合源的
        // categoryContent 走 8083 拿数据，没起它分类全是空。
        SpiderJsServer.start(this);
        // 第 11 期 fix25-9978：同位置起 9978 本地代理服务（SpiderProxyServer）。
        // 9978 是 py/js 蜘蛛的 proxyLocal 入口（game_live 直播、斗鱼回看都靠它），
        // 没起它时 Proxy.getUrl() 只是个空壳地址，请求过去没人接。
        // 每个进程只起一次（SpiderProxyServer 里的 AtomicBoolean 守卫）。
        SpiderProxyServer.start(this);
        // bili-quality-fix1：cookie 链路判别日志。B站高清档位取决于站点
        // ext 里有没有登录 cookie、蜘蛛 init(ext) 有没有拿到。只打 ext
        // 长度和是否含 cookie 字样，绝不打 ext 原文（里面可能有 token）。
        SpiderLog.log("bili-quality-fix1 getSpider site=" + site.getKey()
                + " extLen=" + ext.length()
                + " extHasCookie=" + ext.toLowerCase(java.util.Locale.US).contains("cookie"));
        // bili-ext-fix4：fix3 把 ext 改写成 {"json":...,"cookie":...}
        // 对象后，sojar 版 csp_Bilibili（JNI/Go native，nInit(extend)
        // 预期纯字符串 txt 地址、自己读文件拿 class/filters/cookie）
        // 解析路径变了：homeContent 从 class=42 掉到默认 class=4。
        // 换路线：ext 原样传，init 前把 ext 指向文件里的 cookie 写进
        // 蜘蛛缓存文件 Path.tv("bilibili")，让 setCookie 兜底读到。
        prepareCookieCache(site, ext);
        // bili-host-fix1：ext 指向 127.0.0.1:9978/file/... 时，若自有
        // 代理没绑上 9978（被 TVBox 等占用，我们在 9979），把端口改写
        // 到自有代理，蜘蛛拉 txt 读 class/filters/cookie 走自家 /file
        // 路由，不依赖别的 App 后台服务。ext 仍是纯字符串地址形态，
        // 不改蜘蛛解析路径（fix3 改对象形态把 class 42 弄成 4）。
        ext = rewriteLocalFileExt(site, ext);
        spider = jarLoader.getSpider(site.getKey(), api, ext);
        spiders.put(site.getKey(), spider);
        spiderExts.put(site.getKey(), site.getExt() == null ? "" : site.getExt());
        SpiderLog.log("SiteApi getSpider " + site.getKey() + ": loaded api=" + site.getApi());
        Log.i(TAG, "spider loaded: " + site.getKey() + " api=" + site.getApi());
        return spider;
    }

    /**
     * 第 6 期 fix8：给 .py 路径源拼 JSON 格式的 ext。
     * jar 的 PyExternalSpider.ExtendConfig.parse 认 {"path": "...", "extend": ...}：
     * path 是脚本绝对路径，extend 原样传给 py 脚本的 init(cfg)。原始 ext 是 JSON
     * 对象/数组就直接嵌进去，是普通字符串就当 extend 字符串。拼失败（原始 ext
     * 不是合法 JSON 又长得像 JSON）就退回纯路径，保证不比原来更差。
     */
    private static String buildPyExtJson(String resolvedPath, String rawExt) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("path", resolvedPath);
            String trimmed = rawExt.trim();
            if (trimmed.startsWith("{")) {
                obj.put("extend", new JSONObject(trimmed));
            } else if (trimmed.startsWith("[")) {
                obj.put("extend", new JSONArray(trimmed));
            } else {
                obj.put("extend", rawExt);
            }
            return obj.toString();
        } catch (Throwable e) {
            return resolvedPath;
        }
    }

    /**
     * bili-host-fix1：把 ext 里 127.0.0.1:9978/file/ 的端口改写到
     * 自有代理端口（自有代理已补 /file 路由）。只改纯字符串形态且
     * 自有端口不是 9978 时；其余原样返回。日志打改写结果。
     */
    private String rewriteLocalFileExt(Site site, String ext) {
        try {
            if (ext == null) return ext;
            String trimmed = ext.trim();
            int port = SpiderProxyServer.getPort();
            SpiderLog.log("bili-host-fix1 site=" + site.getKey()
                    + " proxyPort=" + port
                    + " extLocal9978=" + trimmed.contains("127.0.0.1:9978/file/"));
            if (port <= 0 || port == 9978) return ext;
            if (!trimmed.contains("127.0.0.1:9978/file/")) return ext;
            String rewritten = trimmed.replace("127.0.0.1:9978/file/",
                    "127.0.0.1:" + port + "/file/");
            SpiderLog.log("bili-host-fix1 site=" + site.getKey()
                    + " ext rewritten 9978->" + port);
            return rewritten;
        } catch (Throwable e) {
            SpiderLog.log("bili-host-fix1 rewrite fail site=" + site.getKey()
                    + " err=" + e);
            return ext;
        }
    }

    /**
     * bili-ext-fix4：ext 原样传给蜘蛛（fix3 改写 ext 把 sojar 版
     * csp_Bilibili 的 class/filters 弄丢了，class 42→4）。改为
     * init 前从 ext 指向的 txt/json 文件里取出 cookie，写入蜘蛛
     * 缓存文件 Path.tv("bilibili")（宿主 catvod Path 实现：
     * /storage/emulated/0/TV/.bilibili），FongMi Bili.setCookie
     * 兜底读它判登录。只对哔哩类站点做，避免别的源的 cookie
     * 写进哔哩缓存；内容相同不重写；任何失败只打日志不影响 init。
     * 日志绝不打 cookie 值。
     */
    private void prepareCookieCache(Site site, String ext) {
        try {
            String api = site.getApi() == null ? "" : site.getApi();
            String key = site.getKey() == null ? "" : site.getKey();
            boolean bili = api.toLowerCase(java.util.Locale.US).contains("bili")
                    || key.contains("\u54d4\u54e9");
            if (!bili) return;
            String trimmed = ext == null ? "" : ext.trim();
            String extForm = trimmed.startsWith("{") ? "object" : "plain";
            String ref = null;
            if (trimmed.startsWith("{")) {
                JSONObject obj = new JSONObject(trimmed);
                if (obj.optString("cookie", "").length() > 0) {
                    SpiderLog.log("bili-ext-fix4 site=" + key
                            + " extForm=object cookie already in ext, cache untouched");
                    return;
                }
                ref = obj.optString("json", "");
                if (ref.length() == 0) ref = null;
            } else if (trimmed.length() > 0
                    && (trimmed.contains("/") || trimmed.contains("."))) {
                ref = trimmed;
            }
            SpiderLog.log("bili-ext-fix4 site=" + key
                    + " extForm=" + extForm + " extLen=" + trimmed.length()
                    + " extIntact=true ref=" + (ref != null));
            if (ref == null) return;
            String text = readExtJsonRef(ref);
            if (text == null || text.length() == 0) {
                SpiderLog.log("bili-ext-fix4 site=" + key + " ref unreadable, cache untouched");
                return;
            }
            JSONObject fileObj;
            try {
                fileObj = new JSONObject(text);
            } catch (Throwable parseErr) {
                SpiderLog.log("bili-ext-fix4 site=" + key + " ref not json, cache untouched");
                return;
            }
            StringBuilder fileKeys = new StringBuilder();
            Iterator<String> fit = fileObj.keys();
            while (fit.hasNext()) {
                if (fileKeys.length() > 0) fileKeys.append(",");
                fileKeys.append(fit.next());
            }
            String fileCookie = fileObj.optString("cookie", "");
            SpiderLog.log("bili-ext-fix4 site=" + key
                    + " fileKeys=[" + fileKeys + "] cookieLen=" + fileCookie.length());
            if (fileCookie.length() == 0) return;
            File cache = Path.tv("bilibili");
            String existing = cache.isFile() ? Path.read(cache) : "";
            if (fileCookie.equals(existing)) {
                SpiderLog.log("bili-ext-fix4 site=" + key
                        + " cookie cache already same len=" + fileCookie.length()
                        + " path=" + cache.getAbsolutePath());
                return;
            }
            File parent = cache.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileOutputStream fos = new FileOutputStream(cache);
            fos.write(fileCookie.getBytes("UTF-8"));
            fos.close();
            SpiderLog.log("bili-ext-fix4 site=" + key
                    + " cookie cache written len=" + fileCookie.length()
                    + " path=" + cache.getAbsolutePath());
        } catch (Throwable e) {
            SpiderLog.log("bili-ext-fix4 prepare fail site=" + site.getKey() + " err=" + e);
        }
    }

    /**
     * bili-ext-fix3：127.0.0.1/localhost 的 /file/<path> 是 TVBox 本地
     * 文件服务形态（真机 http://127.0.0.1:9978/file/lz/bilibili.txt），
     * 9978 服务在我们这边未必在（代理在 9979），优先直读本地文件
     * /storage/emulated/0/<path>。不是这种形态返回 null。
     */
    private File localFileForRef(String ref) {
        try {
            String lower = ref.toLowerCase(java.util.Locale.US);
            if (!lower.startsWith("http://127.0.0.1")
                    && !lower.startsWith("http://localhost")) return null;
            int idx = lower.indexOf("/file/");
            if (idx < 0) return null;
            String path = ref.substring(idx + "/file/".length());
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            if (path.length() == 0 || path.contains("..")) return null;
            return new File("/storage/emulated/0/" + path);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 读 ext 指向的文件：本地文件服务形态直读，http(s) 拉取（8 秒超时、上限 1MB），本地按配置目录解析。 */
    private String readExtJsonRef(String ref) {
        try {
            InputStream is;
            File local = localFileForRef(ref);
            if (local != null && local.isFile()) {
                is = new FileInputStream(local);
            } else if (ref.startsWith("http://") || ref.startsWith("https://")) {
                HttpURLConnection conn = (HttpURLConnection) new URL(ref).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) return null;
                is = conn.getInputStream();
            } else {
                File f = new File(config.resolveApiPath(ref));
                if (!f.isFile()) return null;
                is = new FileInputStream(f);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > 1024 * 1024) break;
            }
            is.close();
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            return null;
        }
    }

    /** 调指定站点的 homeContent，返回 JSON 字符串；失败时返回 "{}"，原因记在 lastError 里，不抛异常。 */
    public String homeContent(String siteKey) {
        return homeContent(siteKey, true);
    }

    // host-compat-audit1: FongMi passes the filter flag through
    // homeContent(filter); keep the old entry defaulting to true
    // (configs that omit filterable must not lose filters) and let
    // callers that know the site setting pass it explicitly.
    public String homeContent(String siteKey, boolean filter) {
        lastError = "";
        SpiderLog.log("SiteApi homeContent " + siteKey + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi homeContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
                return "{}";
            }
            Spider spider = getSpider(site);
            String json = spider.homeContent(filter);
            json = mapKindsToClasses(siteKey, json);
            SpiderLog.log("SiteApi homeContent " + siteKey + " ok len=" + (json == null ? -1 : json.length()));
            logErrorPayloadIfAny(siteKey, json);
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi homeContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
            Log.e(TAG, "homeContent failed: " + siteKey, e);
            return "{}";
        }
    }

    // host-compat-audit1: FongMi calls homeVideoContent() separately
    // for the home recommendation list; SiteApi had no entry at all,
    // so spiders that only fill list there showed an empty home.
    public String homeVideoContent(String siteKey) {
        lastError = "";
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("host-compat-audit1 homeVideoContent fail: " + lastError);
                return "{}";
            }
            String json = getSpider(site).homeVideoContent();
            SpiderLog.log("host-compat-audit1 homeVideoContent " + siteKey
                    + " ok len=" + (json == null ? -1 : json.length()));
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("host-compat-audit1 homeVideoContent " + siteKey
                    + " fail: " + lastError);
            Log.e(TAG, "homeVideoContent failed: " + siteKey, e);
            return "{}";
        }
    }

    /**
     * 第 6 期 fix5：有些站点的 homeContent 不返回标准的 {"class":[...]}，
     * 而是 {"code":200,"data":{"kinds":[{"count":7,"kind":"novel","label":"小说"},
     * {"kind":"audiobook","label":"听书"},{"kind":"music","label":"音乐"},
     * {"kind":"news","label":"新闻"}]}}（TgNews / TgMusic / TgAudioBook 都是这个
     * 形状）。没有 class 数组时首页显示 class=0、一个栏目都没有。
     * kinds 本来就是它的分类：kind 当 type_id、label 当 type_name，
     * 补一个 class 数组进去，后面解析（SpiderHelper.parseClasses）就不用改。
     * 只有 class 缺失或为空、且 data.kinds 是非空数组时才补；其余情况原样返回。
     * 点分类后调 categoryContent(tid=kind)，spider 认不认这个 tid 由它自己决定，
     * 日志会如实记下结果。
     */
    private String mapKindsToClasses(String siteKey, String json) {
        if (json == null) return json;
        try {
            JSONObject obj = new JSONObject(json);
            JSONArray classes = obj.optJSONArray("class");
            if (classes != null && classes.length() > 0) return json;
            JSONObject data = obj.optJSONObject("data");
            if (data == null) return json;
            JSONArray kinds = data.optJSONArray("kinds");
            if (kinds == null || kinds.length() == 0) return json;
            JSONArray mapped = new JSONArray();
            for (int i = 0; i < kinds.length(); i++) {
                JSONObject k = kinds.optJSONObject(i);
                if (k == null) continue;
                String kind = k.optString("kind", "");
                if (kind.length() == 0) continue;
                JSONObject c = new JSONObject();
                c.put("type_id", kind);
                c.put("type_name", k.optString("label", kind));
                mapped.put(c);
            }
            if (mapped.length() == 0) return json;
            obj.put("class", mapped);
            SpiderLog.log("native homeContent kinds mapped site=" + siteKey
                    + " count=" + mapped.length());
            return obj.toString();
        } catch (Throwable ignored) {
            return json;
        }
    }

    /**
     * 诊断用（第 6 期 fix3）：homeContent 返回的栏目为空、或含 type_id
     * 为 "error" 的项时，把原始结果的前 300 个字符记进日志，下次看日志
     * 就知道 spider 到底回了什么错，不用再猜（比如演示源文件没拷对地方，
     * spider 回的就是一个 error 栏目）。正常结果不记、不改返回值和解析逻辑。
     */
    private void logErrorPayloadIfAny(String siteKey, String json) {
        if (json == null) return;
        try {
            JSONObject obj = new JSONObject(json);
            JSONArray classes = obj.optJSONArray("class");
            boolean bad = classes == null || classes.length() == 0;
            if (!bad) {
                for (int i = 0; i < classes.length(); i++) {
                    JSONObject c = classes.optJSONObject(i);
                    if (c != null && "error".equals(c.optString("type_id", ""))) {
                        bad = true;
                        break;
                    }
                }
            }
            if (bad) {
                String raw = json.length() > 300 ? json.substring(0, 300) : json;
                SpiderLog.log("native homeContent error payload site=" + siteKey + " raw=" + raw);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 分类列表：tid 分类 id，pg 页码（从 1 开始），filter 是否带筛选，extendJson 筛选条件 JSON（{"key":"value"}，可为空）。 */
    public String categoryContent(String siteKey, String tid, String pg, boolean filter, String extendJson) {
        lastError = "";
        SpiderLog.log("SiteApi categoryContent " + siteKey + " tid=" + tid + " pg=" + pg + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi categoryContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
                return "{}";
            }
            Spider spider = getSpider(site);
            // host-compat-audit1: FongMi always hands spiders a
            // non-null tid, a page string starting at "1" and a
            // HashMap<String,String> extend. Normalize nulls here
            // instead of letting each spider trip over them, and a
            // malformed extendJson degrades to no filters (logged)
            // rather than failing the whole category.
            if (tid == null) tid = "";
            if (pg == null || pg.length() == 0) pg = "1";
            HashMap<String, String> extend = new HashMap<String, String>();
            if (extendJson != null && extendJson.trim().length() > 0) {
                try {
                    JSONObject obj = new JSONObject(extendJson);
                    java.util.Iterator<String> keys = obj.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        Object v = obj.opt(k);
                        if (v == null || v == JSONObject.NULL) continue;
                        extend.put(k, String.valueOf(v));
                    }
                } catch (Throwable extendError) {
                    SpiderLog.log("host-compat-audit1 categoryContent extendJson"
                            + " unparsable site=" + siteKey
                            + " len=" + extendJson.length()
                            + " err=" + extendError + " using empty extend");
                }
            }
            // music-bridge-fix1: song folder click (see handleMusicSong)
            if (isMusicSongTid(tid) && hasMusicFetch(spider)) {
                return handleMusicSong(siteKey, spider, tid);
            }
            String json = spider.categoryContent(tid, pg, filter, extend);
            SpiderLog.log("SiteApi categoryContent " + siteKey + " tid=" + tid + " pg=" + pg + " ok len=" + (json == null ? -1 : json.length()));
            // jar-category-fix1（2026-12-08 23:12 日志）：homeContent 正常出
            // 分类、categoryContent 却回 len=38 的空 list，多个分类全空。
            // 蜘蛛实例状态坏了（cookie/限流/init 时机）时就会这样，宿主把
            // 缓存的实例扔掉、重新 getSpider（新建实例 + init 带 ext）再
            // 调一次，往往就恢复。只在第 1 页空时重试：翻页空是正常到底，
            // 不能为它重建实例打断分页状态。仍空就原样返回，日志打明
            // 空返回原文，下次能直接看蜘蛛到底回了什么。
            if ("1".equals(pg) && isEmptyCategory(json)) {
                String raw = json == null ? "null"
                        : (json.length() > 120 ? json.substring(0, 120) : json);
                SpiderLog.log("jar-category-fix1 empty category site=" + siteKey
                        + " tid=" + tid + " extEmpty="
                        + (site.getExt() == null || site.getExt().length() == 0)
                        + " extendEmpty=" + extend.isEmpty()
                        + " raw=" + raw + " rebuild spider and retry once");
                try {
                    // bili-host-fix1：空多半是搜索接口风控（-412），立刻
                    // 重建再打一次只会加剧。退避 2 秒再重试一次。
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    synchronized (this) {
                        spiders.remove(siteKey);
                        spiderExts.remove(siteKey);
                    }
                    // py-proxy-fix6: evict the process-wide direct
                    // instance too, or getSpider would hand the same
                    // stale spider straight back.
                    synchronized (directSpiders) {
                        directSpiders.remove(siteKey);
                        directSpiderSigs.remove(siteKey);
                    }
                    Spider fresh = getSpider(site);
                    String retryJson = fresh.categoryContent(tid, pg, filter, extend);
                    SpiderLog.log("jar-category-fix1 retry done site=" + siteKey
                            + " tid=" + tid + " len="
                            + (retryJson == null ? -1 : retryJson.length())
                            + " stillEmpty=" + isEmptyCategory(retryJson));
                    if (!isEmptyCategory(retryJson)) { cacheMusicPlaylist(siteKey, retryJson); return retryJson; }
                    if (retryJson != null) json = retryJson;
                } catch (Throwable retryError) {
                    SpiderLog.log("jar-category-fix1 retry fail site=" + siteKey
                            + " tid=" + tid + " err=" + retryError);
                }
            }
            cacheMusicPlaylist(siteKey, json);
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi categoryContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
            Log.e(TAG, "categoryContent failed: " + siteKey, e);
            return "{}";
        }
    }


    // music-bridge-fix1: Music1 (jar Go spider) song items are folders
    // with vod_id songId@@@title@@@cover@@@cacheKey. Clicking one calls
    // categoryContent, Go fetches url+lyric then calls Java bridge
    // openMusicPlayer via GoBridgeHelper.executeFromGo -- but the jar's
    // GoBridgeHelper switch has no openMusicPlayer case, so it returns
    // unknown-action and nothing opens; category result is empty.
    // Intercept here: fetch via the spider's own nFetchMedia (through
    // its private callNativeFetchMedia delegate helper when present),
    // then open our MusicUiManager with playlist + playIndex.
    private static boolean isMusicSongTid(String tid) {
        if (tid == null) return false;
        String[] parts = tid.split("@@@", -1);
        if (parts.length < 4) return false;
        if (!parts[0].matches("[0-9]+")) return false;
        return parts[2].startsWith("http") || parts[2].length() == 0;
    }

    private static boolean hasMusicFetch(Spider spider) {
        try {
            spider.getClass().getDeclaredMethod("nFetchMedia", String.class);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String fetchMusicMediaJson(Spider spider, String songId) throws Exception {
        try {
            java.lang.reflect.Method m =
                    spider.getClass().getDeclaredMethod("callNativeFetchMedia", String.class);
            m.setAccessible(true);
            Object r = m.invoke(spider, songId);
            return r == null ? "" : String.valueOf(r);
        } catch (NoSuchMethodException noHelper) {
            java.lang.reflect.Method m =
                    spider.getClass().getDeclaredMethod("nFetchMedia", String.class);
            m.setAccessible(true);
            Object r = m.invoke(spider, songId);
            return r == null ? "" : String.valueOf(r);
        }
    }

    private static void cacheMusicPlaylist(String siteKey, String json) {
        try {
            if (json == null) return;
            JSONArray list = new JSONObject(json).optJSONArray("list");
            if (list == null || list.length() == 0) return;
            JSONArray playlist = new JSONArray();
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                String vodId = item.optString("vod_id", "");
                if (!isMusicSongTid(vodId)) continue;
                String[] parts = vodId.split("@@@", -1);
                JSONObject song = new JSONObject();
                song.put("id", parts[0]);
                song.put("title", item.optString("vod_name", parts.length > 1 ? parts[1] : ""));
                song.put("cover", item.optString("vod_pic", parts.length > 2 ? parts[2] : ""));
                playlist.put(song);
            }
            if (playlist.length() > 0) {
                musicPlaylists.put(siteKey, playlist);
                SpiderLog.log("music-bridge-fix1 playlist cached site=" + siteKey
                        + " songs=" + playlist.length());
            }
        } catch (Throwable ignored) {
        }
    }

    private String handleMusicSong(String siteKey, final Spider spider, String tid) {
        String empty = "{\"page\":1,\"pagecount\":1,\"list\":[]}";
        try {
            String[] parts = tid.split("@@@", -1);
            final String songId = parts[0];
            String title = parts.length > 1 ? parts[1] : "";
            String cover = parts.length > 2 ? parts[2] : "";
            SpiderLog.log("music-bridge-fix1 song click site=" + siteKey
                    + " id=" + songId + " title=" + title);
            JSONObject media = new JSONObject(fetchMusicMediaJson(spider, songId));
            String realUrl = media.optString("url", "");
            String lrc = media.optString("lrc", "");
            SpiderLog.log("music-bridge-fix1 fetchMedia id=" + songId
                    + " urlLen=" + realUrl.length() + " lrcLen=" + lrc.length());
            if (realUrl.length() == 0) {
                SpiderLog.log("music-bridge-fix1 no url, not opening player id=" + songId);
                return empty;
            }
            JSONArray playlist = musicPlaylists.get(siteKey);
            int playIndex = 0;
            if (playlist == null || playlist.length() == 0) {
                playlist = new JSONArray();
                JSONObject song = new JSONObject();
                song.put("id", songId);
                song.put("title", title);
                song.put("cover", cover);
                playlist.put(song);
            } else {
                for (int i = 0; i < playlist.length(); i++) {
                    JSONObject song = playlist.optJSONObject(i);
                    if (song != null && songId.equals(song.optString("id", ""))) {
                        playIndex = i;
                        break;
                    }
                }
            }
            // music-ours-fix1: 点歌进我们的影视播放页（动态渐变背景 +
            // 滚动歌词，整份列表作分集、从点的那首起播），不再直接开
            // MusicUiManager 对话框。播放页顶栏 ♪ / ⚙「音乐播放器」
            // 仍可切到音乐播放器（enterMusicPlayer，经 playerContent
            // 拦截解析切歌）。已取到的 url/lrc 预填 playerCache，
            // 播放页解析本集不再重复打 GD。
            JSONObject playJson = new JSONObject();
            playJson.put("parse", 0);
            playJson.put("url", realUrl);
            playJson.put("lrc", lrc);
            playJson.put("cover", cover);
            playerCache.put(siteKey + "\n音乐\n" + songId + "\n[]",
                    new Object[]{playJson.toString(),
                            Long.valueOf(System.currentTimeMillis())});
            ArrayList<SpiderHelper.Episode> eps =
                    new ArrayList<SpiderHelper.Episode>();
            for (int i = 0; i < playlist.length(); i++) {
                JSONObject song = playlist.optJSONObject(i);
                if (song == null) continue;
                SpiderHelper.Episode ep = new SpiderHelper.Episode();
                ep.name = song.optString("title", "");
                ep.url = song.optString("id", "");
                if (ep.url.length() > 0) eps.add(ep);
            }
            if (eps.isEmpty()) {
                SpiderHelper.Episode ep = new SpiderHelper.Episode();
                ep.name = title;
                ep.url = songId;
                eps.add(ep);
                playIndex = 0;
            }
            SpiderHelper.Source src = new SpiderHelper.Source();
            src.from = "音乐";
            src.eps = eps;
            ArrayList<SpiderHelper.Source> sources =
                    new ArrayList<SpiderHelper.Source>();
            sources.add(src);
            Site site = config.getSite(siteKey);
            Intent in = new Intent(appContext, SpiderMpvPlayerActivity.class);
            in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            in.putExtra("siteKey", siteKey);
            in.putExtra("siteName", site != null && site.getName() != null
                    ? site.getName() : siteKey);
            in.putExtra("flag", "音乐");
            in.putExtra("epUrl", songId);
            in.putExtra("title", title);
            in.putExtra("epName", title);
            in.putExtra("poster", cover);
            in.putExtra("vodId", tid);
            in.putExtra("srcIdx", 0);
            in.putExtra("epIndex", playIndex);
            in.putExtra("musicOurs", true);
            in.putExtra("payloadToken", PlayerPayloadHolder.set(eps, sources));
            SpiderLog.log("music-ours-fix1 open native player title=" + title
                    + " index=" + playIndex + " songs=" + eps.size());
            appContext.startActivity(in);
            return empty;
        } catch (Throwable t) {
            SpiderLog.log("music-ours-fix1 fail tid=" + tid + " err=" + t);
            Log.e(TAG, "music-bridge-fix1 failed", t);
            return empty;
        }
    }

    /** jar-category-fix1：categoryContent 返回算不算空——list 缺失或为空数组。
     * 解析不了的返回也算空（蜘蛛回的不是正常 JSON 时同样值得重建重试一次）。 */
    private static boolean isEmptyCategory(String json) {
        if (json == null || json.length() == 0) return true;
        try {
            JSONArray list = new JSONObject(json).optJSONArray("list");
            return list == null || list.length() == 0;
        } catch (Throwable e) {
            return true;
        }
    }

    /** 详情：id 是单个 vod_id（列表页点进来的那条）。 */
    public String detailContent(String siteKey, String id) {
        lastError = "";
        SpiderLog.log("SiteApi detailContent " + siteKey + " id=" + id + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi detailContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
                return "{}";
            }
            Spider spider = getSpider(site);
            List<String> ids = new ArrayList<String>();
            ids.add(id == null ? "" : id);
            String json = spider.detailContent(ids);
            SpiderLog.log("SiteApi detailContent " + siteKey + " ok len=" + (json == null ? -1 : json.length()));
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi detailContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
            Log.e(TAG, "detailContent failed: " + siteKey, e);
            return "{}";
        }
    }

    /** 播放：flag 是 vod_play_from（播放源），id 是 vod_play_url 里 $ 后面的那段，vipFlagsJson 是 JSON 数组字符串（可为空）。 */
    public String playerContent(String siteKey, String flag, String id, String vipFlagsJson) {
        return playerContent(siteKey, flag, id, vipFlagsJson, false);
    }

    /** py-proxy-fix7: forceFresh=true skips the 30s cache (probe
     *  found the cached proxy token dead, need a new signature). */
    public String playerContent(String siteKey, String flag, String id,
            String vipFlagsJson, boolean forceFresh) {
        String cacheKey = siteKey + "\n" + flag + "\n" + id + "\n" + vipFlagsJson;
        if (forceFresh) {
            playerCache.remove(cacheKey);
        } else {
            Object[] hit = playerCache.get(cacheKey);
            if (hit != null && System.currentTimeMillis()
                    - ((Long) hit[1]).longValue() < PLAYER_CACHE_MS) {
                SpiderLog.log("py-proxy-fix7 playerContent cache hit site="
                        + siteKey + " flag=" + flag);
                lastError = "";
                SpiderProxyServer.notePlayerSite(config.getSite(siteKey));
                return (String) hit[0];
            }
            CountDownLatch mine = new CountDownLatch(1);
            CountDownLatch existing = playerInFlight.putIfAbsent(cacheKey, mine);
            if (existing != null) {
                try {
                    existing.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                Object[] shared = playerCache.get(cacheKey);
                if (shared != null) {
                    SpiderLog.log("py-proxy-fix7 playerContent singleflight shared site="
                            + siteKey + " flag=" + flag);
                    lastError = "";
                    return (String) shared[0];
                }
                // Leader failed: fall through and make our own call.
                return playerContentLocked(siteKey, flag, id, vipFlagsJson, cacheKey);
            }
            try {
                return playerContentLocked(siteKey, flag, id, vipFlagsJson, cacheKey);
            } finally {
                playerInFlight.remove(cacheKey, mine);
                mine.countDown();
            }
        }
        return playerContentLocked(siteKey, flag, id, vipFlagsJson, cacheKey);
    }

    private String playerContentLocked(String siteKey, String flag, String id,
            String vipFlagsJson, String cacheKey) {
        lastError = "";
        SpiderLog.log("SiteApi playerContent " + siteKey + " flag=" + flag + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi playerContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
                return "{}";
            }
            Spider spider = getSpider(site);
            // py-compat-fix2: remember for proxy fallback routing
            // when a spider hand-writes a proxy URL with no
            // siteKey and no sp (TVBox routes by last spider).
            SpiderProxyServer.notePlayerSite(site);
            if (flag == null) flag = "";
            if (id == null) id = "";
            List<String> vipFlags = new ArrayList<String>();
            if (vipFlagsJson != null && vipFlagsJson.trim().length() > 0) {
                // host-compat-audit1: vipFlags is a List<String> in
                // the FongMi contract; a malformed or non-array
                // payload must not fail playback resolution.
                try {
                    JSONArray arr = new JSONArray(vipFlagsJson);
                    for (int i = 0; i < arr.length(); i++) {
                        String v = arr.optString(i, "");
                        if (v.length() > 0) vipFlags.add(v);
                    }
                } catch (Throwable vipError) {
                    String single = vipFlagsJson.trim();
                    if (!single.startsWith("[") && !single.startsWith("{")) {
                        vipFlags.add(single);
                    }
                    SpiderLog.log("host-compat-audit1 playerContent vipFlags"
                            + " unparsable site=" + siteKey
                            + " len=" + vipFlagsJson.length()
                            + " kept=" + vipFlags.size() + " err=" + vipError);
                }
            }
            // music-ours-fix1: 捡的音乐so 分集 url 是纯数字 songId
            // （或原始 songId@@@... 形态），蜘蛛自己的 playerContent
            // 不认，统一走 nFetchMedia 拿直链+歌词，组标准 play JSON。
            // 只拦有 nFetchMedia 的蜘蛛，其它源数字 id 不受影响。
            if (hasMusicFetch(spider)
                    && (isMusicSongTid(id) || id.matches("[0-9]+"))) {
                String musicSongId = id.split("@@@", -1)[0];
                JSONObject media = new JSONObject(
                        fetchMusicMediaJson(spider, musicSongId));
                String musicUrl = media.optString("url", "");
                SpiderLog.log("music-ours-fix1 playerContent id=" + musicSongId
                        + " urlLen=" + musicUrl.length()
                        + " lrcLen=" + media.optString("lrc", "").length());
                if (musicUrl.length() > 0) {
                    JSONObject musicJson = new JSONObject();
                    musicJson.put("parse", 0);
                    musicJson.put("url", musicUrl);
                    musicJson.put("lrc", media.optString("lrc", ""));
                    String musicResult = musicJson.toString();
                    playerCache.put(cacheKey, new Object[]{musicResult,
                            Long.valueOf(System.currentTimeMillis())});
                    return musicResult;
                }
                return "{}";
            }
            // yt-route-fix1: 油管地址/id 一律走自有 YoutubeEngine，
            // 不交给源（youtube.js 的 playerContent 返回空 url）。
            // 引擎失败才回退源自己的 playerContent。
            String ytId = youtubeVideoId(site, flag, id);
            if (ytId != null) {
                SpiderLog.log("yt-route-fix1 route site=" + siteKey
                        + " flag=" + flag + " videoId=" + ytId);
                try {
                    String ytJson = YoutubeEngine.player(flag, ytId);
                    JSONObject ytObj = (ytJson == null || ytJson.length() == 0)
                            ? null : new JSONObject(ytJson);
                    if (ytObj != null
                            && ytObj.optString("url", "").length() > 0) {
                        SpiderLog.log("yt-route-fix1 engine ok len="
                                + ytJson.length());
                        playerCache.put(cacheKey, new Object[]{ytJson,
                                Long.valueOf(System.currentTimeMillis())});
                        return ytJson;
                    }
                    SpiderLog.log("yt-route-fix1 engine empty, fallback source");
                } catch (Throwable ytError) {
                    SpiderLog.log("yt-route-fix1 engine fail " + ytError
                            + ", fallback source");
                }
            }
            String json = spider.playerContent(flag, id, vipFlags);
            SpiderLog.log("SiteApi playerContent " + siteKey + " ok len=" + (json == null ? -1 : json.length()));
            if (json != null && json.length() > 20 && json.contains("\"url\"")) {
                playerCache.put(cacheKey, new Object[]{json,
                        Long.valueOf(System.currentTimeMillis())});
            }
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi playerContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
            Log.e(TAG, "playerContent failed: " + siteKey, e);
            return "{}";
        }
    }


    /** yt-route-fix1: 识别油管视频。返回 videoId，不是油管返回 null。
     *  规则：youtube/youtu.be 链接直接认；VD@@@ 前缀认；裸 11 位 id
     *  必须 flag 或源名带 youtube 才认（防别的源 11 位 id 误伤）；
     *  合集链接（只有 list= 没有 v=）不认，交给文件播放展开。 */
    private static String youtubeVideoId(Site site, String flag, String id) {
        if (id == null || id.length() == 0) return null;
        if (site != null && "csp_YoutubeEngine".equals(site.getApi())) {
            return null; // 内置油管源本身就是引擎
        }
        String lower = id.toLowerCase(java.util.Locale.US);
        if (lower.contains("youtube.com/") || lower.contains("youtu.be/")
                || lower.contains("youtube-nocookie.com/")) {
            if (lower.contains("list=") && !lower.contains("v=")
                    && !lower.contains("youtu.be/")) {
                return null; // 纯合集
            }
            String vid = YoutubeEngine.extractVideoId(id);
            return (vid != null && vid.matches("^[A-Za-z0-9_-]{11}$"))
                    ? vid : null;
        }
        if (id.startsWith("VD@@@")) {
            String vid = id.substring(5);
            return vid.matches("^[A-Za-z0-9_-]{11}$") ? vid : null;
        }
        boolean hint = (flag != null && flag.toLowerCase(java.util.Locale.US)
                        .contains("youtube"))
                || (site != null && ((site.getKey() != null && site.getKey()
                        .toLowerCase(java.util.Locale.US).contains("youtube"))
                    || (site.getName() != null && site.getName()
                        .toLowerCase(java.util.Locale.US).contains("youtube"))));
        if (hint && id.matches("^[A-Za-z0-9_-]{11}$")) return id;
        return null;
    }

    /** 搜索：quick 是否快速搜索；pg 为空时默认第 1 页。 */
    public String searchContent(String siteKey, String key, boolean quick, String pg) {
        lastError = "";
        SpiderLog.log("SiteApi searchContent " + siteKey + " key=" + key + " start");
        try {
            Site site = config.getSite(siteKey);
            if (site == null) {
                lastError = "site not found: " + siteKey;
                SpiderLog.log("SiteApi searchContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
                return "{}";
            }
            Spider spider = getSpider(site);
            if (key == null) key = "";
            String json = spider.searchContent(key, quick, (pg == null || pg.length() == 0) ? "1" : pg);
            // fix80h：兜底——jar 里的老蜘蛛（PyExternalSpider/JsExternalSpider）
            // 可能还没补 3 参数版，3 参数版掉回基类会返回空；这时改调 2 参数版
            // （所有蜘蛛都覆写了 2 参数版），不等 jar 重编也能搜。
            if (json == null || json.trim().length() == 0 || "{}".equals(json.trim())) {
                SpiderLog.log("SiteApi searchContent " + siteKey + " 3-arg empty, fallback to 2-arg");
                try {
                    json = spider.searchContent(key, quick);
                } catch (Throwable fallbackError) {
                    // host-compat-audit1: do not swallow; the 2-arg
                    // fallback failing is the real search error.
                    SpiderLog.log("host-compat-audit1 searchContent 2-arg"
                            + " fallback fail site=" + siteKey
                            + " err=" + fallbackError);
                }
            }
            SpiderLog.log("SiteApi searchContent " + siteKey + " ok len=" + (json == null ? -1 : json.length()));
            cacheMusicPlaylist(siteKey, json);
            return json == null ? "{}" : json;
        } catch (Throwable e) {
            lastError = String.valueOf(e);
            if (e.getCause() != null) lastError += " caused by " + e.getCause();
            SpiderLog.log("SiteApi searchContent " + siteKey + " fail: " + lastError + " configSites=" + (config.getSites() == null ? -1 : config.getSites().size()));
            Log.e(TAG, "searchContent failed: " + siteKey, e);
            return "{}";
        }
    }
}
