package com.github.warren_bank.webmonkey.spider;

import android.util.Log;

import com.github.catvod.Proxy;
import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.Spider;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SpiderProxyServer：第 11 期 fix25-9978，宿主侧 9978 本地代理服务。
 *
 * 背景：之前 Proxy.getUrl() 只是个空壳（写死 9978，但没有任何服务监听），
 * py/js 蜘蛛凡是返回 127.0.0.1:9978 播放地址的（game_live 直播、斗鱼回看），
 * MPV 连过去都没人接，播不了。本服务把原版（FongMi/TV）的那一套按最小
 * 规模搬过来：本地起 HTTP 服务 → 按 siteKey 找到蜘蛛 → 调它的
 * proxyLocal → 把 [status, contentType, body, headers] 原样写回。
 *
 * 原版依据（zhangqun66/tvbox，FongMi/TV，提交 5e292ceb，逐文件读过）：
 * - app Server.start()：9978..9998 扫端口，Nano(i).start()，Proxy.set(i)。
 * - app Nano.serve()：路由到 process.Proxy（url 以 /proxy 开头）。
 * - app process.Proxy.doResponse()：params = query + headers + POST 体，
 *   调 BaseLoader.proxyLocal(params)，回 [status, contentType,
 *   InputStream body, headers?]，分块写回；出错 500。
 * - app BaseLoader.proxyLocal()：按 do 分流——"js"→JsLoader，"py"→
 *   PyLoader，其余→JarLoader（jar 的 Proxy.proxy，管 ck/mqitv/bili/
 *   webdav/local）。PyLoader.proxyInvoke：有 siteKey 就按 siteKey 找
 *   站点的蜘蛛调 proxyLocal，没 siteKey 用最近那个蜘蛛。
 * - catvod Proxy.java 只是端口 holder（set/getPort/getUrl）。
 *
 * 本服务的改动点（相对原版，刻意缩小的）：
 * - 不用 NanoHTTPD（项目里没有这个依赖），用 ProxyHttpServer
 *   （ServerSocket 纯 JDK 实现，不加 Gradle 依赖）。
 * - 不建 PY 聚合器（9978→10001-10003 重写、sp= 戳记不在本轮）。
 * - 不做 m3u8 正文重写：原版那段（PY.java rewritePortOnly）是聚合器的
 *   9978→10001 端口映射，属于聚合器；基础服务收到的 m3u8 文本原样回，
 *   里面若是 9978 绝对地址会自己回来，若是相对地址则按 m3u8 自身的
 *   9978 地址解析，也会回来。
 * - 没 siteKey 时不 fallback 到“最近蜘蛛”（SiteApi 不记这个），直接 400。
 *
 * 已知缺口（不要当成已修好，见 APPLY）：
 * 直播 FLV 串流在 jar 的 proxyLocal 里就被毁掉了——jar 的
 * PyExternalSpider.toProxyResponse / JsExternalSpider.doProxyLocal
 * 都把 body 整段读成 byte[]（toBytes / String.valueOf），py 的
 * localProxy 回的是个生成器，toBytes 只能把它 str() 成
 * "<generator object ...>" 这种垃圾字节。本服务只能原样转发 jar
 * 给回来的东西：回看（JSON）、m3u8、字节/文本都能正常走；直播 FLV
 * 要通，得绕过 jar 的 proxyLocal 直接调 py 的 localProxy（后续轮次，
 * 方案见 APPLY）。
 *
 * 启动点：SiteApi.getSpider 里 jarLoader.load() 成功后调 start(this)，
 * 和 SpiderJsServer.start 同一个位置、同一个道理——App.onCreate 时
 * 还没有 SiteApi。每个进程只起一次（AtomicBoolean 守卫），但 SiteApi
 * 引用每次都更新（换了配置就用新的那份）。
 */
public class SpiderProxyServer {

    private static final String TAG = SpiderProxyServer.class.getSimpleName();

    private static final int PORT_FROM = 9978;
    private static final int PORT_TO = 9998;

    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static volatile SiteApi siteApi;
    private static volatile ProxyHttpServer server;
    // py-compat-fix2: last site that ran playerContent, for
    // TVBox-style fallback routing of proxy URLs that carry
    // neither siteKey nor sp.
    private static volatile Site lastPlayerSite;

    public static void notePlayerSite(Site site) {
        if (site != null) lastPlayerSite = site;
    }

    /** SiteApi.getSpider 里调：jar 已加载，SiteApi 已就绪。 */
    public static void start(SiteApi api) {
        if (api != null) siteApi = api;
        if (!started.compareAndSet(false, true)) return;
        try {
            ProxyHttpServer http = new ProxyHttpServer(new ProxyDispatcher());
            int port = http.start(PORT_FROM, PORT_TO);
            server = http;
            Proxy.set(port);
            SpiderLog.log("native proxy started port=" + port);
            Log.i(TAG, "proxy server started on port " + port);
        } catch (Throwable e) {
            // 起失败不要把 started 锁死：下次 getSpider 再试一次
            //（比如 9978..9998 当时全被占，稍后可能空出来）。
            started.set(false);
            SpiderLog.log("native proxy failed " + e);
            Log.w(TAG, "proxy server failed to start", e);
        }
    }

    public static int getPort() {
        return server == null ? -1 : server.getPort();
    }

    public static boolean isRunning() {
        return server != null && server.isRunning();
    }

    /** 把 /proxy 请求按原版规则分流到蜘蛛的 proxyLocal。 */
    private static class ProxyDispatcher implements ProxyHttpServer.Dispatcher {
        public Object[] dispatch(Map<String, String> params) throws Exception {
            String action = params.get("do");
            // 健康检查：jar 的 Proxy.proxy("ck") 也是回 "ok"，这里不用等 jar。
            if ("ck".equals(action)) {
                return new Object[]{Integer.valueOf(200), "text/plain; charset=utf-8",
                        new ByteArrayInputStream("ok".getBytes(StandardCharsets.UTF_8))};
            }
            if ("py".equals(action) || "js".equals(action)) {
                return dispatchSpider(params);
            }
            // 其余 do（mqitv/bili/webdav/local 等）走 jar 自己的 Proxy.proxy。
            SiteApi api = siteApi;
            if (api == null) throw new IllegalStateException("proxy server has no SiteApi");
            JarLoader jarLoader = api.getJarLoader();
            Object[] rs = jarLoader.proxy(params);
            if (rs == null) throw new IllegalStateException("jar proxy returned null, do=" + action);
            return rs;
        }

        private Object[] dispatchSpider(Map<String, String> params) throws Exception {
            SiteApi api = siteApi;
            if (api == null) throw new IllegalStateException("proxy server has no SiteApi");
            String siteKey = params.get("siteKey");
            Site site = null;
            if (siteKey != null && siteKey.length() > 0) {
                site = api.getConfig().getSite(siteKey);
                if (site == null) {
                    // py-compat-fix2: dynamic py/js sites are keyed
                    // by absolute path and may not be merged into
                    // config yet; look in the dynamic cache too.
                    site = SpiderSources.findDynamicSite(siteKey);
                }
                if (site == null) {
                    SpiderLog.log("py-compat-fix2 proxy site not found siteKey=" + siteKey);
                }
            }
            if (site == null) {
                // py-compat-fix1: classic spiders hand-write
                // 127.0.0.1:9978/proxy?do=py&type=..&sp=<file>.py with no
                // siteKey (TVBox routes those by sp / last spider). Route by
                // sp filename against site key/api/ext so unmodified
                // TVBox py sources play here too.
                String sp = params.get("sp");
                if (sp != null && sp.length() > 0) {
                    // Local py/js scan sites live in the dynamic cache, not
                    // in config; their key is the absolute file path.
                    site = SpiderSources.findDynamicSite(SpiderSources.PY_DIR + sp);
                    if (site == null) {
                        site = SpiderSources.findDynamicSite(SpiderSources.JS_DIR + sp);
                    }
                }
                if (site == null && sp != null && sp.length() > 0 && api.getConfig().getSites() != null) {
                    for (Site candidate : api.getConfig().getSites()) {
                        if (candidate == null) continue;
                        if (endsWithSp(candidate.getKey(), sp)
                                || endsWithSp(candidate.getApi(), sp)
                                || endsWithSp(candidate.getExt(), sp)) {
                            site = candidate;
                            break;
                        }
                    }
                }
                if (site != null) {
                    siteKey = site.getKey();
                    SpiderLog.log("py-compat-fix1 proxy routed by sp=" + sp + " site=" + siteKey);
                }
            }
            if (site == null && lastPlayerSite != null) {
                // py-compat-fix2: no siteKey, no sp (or sp matched
                // nothing): route to the spider that most recently
                // produced a play URL, like TVBox PyLoader.
                site = lastPlayerSite;
                siteKey = site.getKey();
                SpiderLog.log("py-compat-fix2 proxy routed by last player site=" + siteKey
                        + " do=" + params.get("do") + " type=" + params.get("type"));
            }
            if (site == null) {
                SpiderLog.log("py-compat-fix2 proxy 500 reason=no siteKey, no sp match, no last player site"
                        + " do=" + params.get("do") + " type=" + params.get("type"));
                throw new IllegalArgumentException("proxy missing siteKey");
            }
            Spider spider = api.getSpider(site);
            if (spider == null) throw new IllegalStateException("proxy spider is null: " + siteKey);
            Object[] rs = spider.proxyLocal(params);
            // py-proxy-fix4: live segment proxies (yangshipin)
            // intermittently return their own 503 for one segment;
            // TVBox player retries the segment, media3 treats 503
            // as fatal and falls back. Retry the spider call once
            // here so a transient upstream 503 does not kill live
            // playback. Body stream of the failed attempt is unread.
            if (rs != null && rs.length > 0 && rs[0] instanceof Number
                    && ((Number) rs[0]).intValue() == 503) {
                SpiderLog.log("py-proxy-fix4 proxy 503 retry type=" + params.get("type")
                        + " site=" + siteKey);
                try {
                    Thread.sleep(400);
                } catch (InterruptedException ignored) {
                }
                Object[] retry = spider.proxyLocal(params);
                if (retry != null) rs = retry;
            }
            if (rs == null) {
                throw new IllegalStateException("proxyLocal returned null, site=" + siteKey + " do=" + params.get("do"));
            }
            return rs;
        }

        private boolean endsWithSp(String value, String sp) {
            return value != null && (value.equals(sp) || value.endsWith("/" + sp)
                    || value.endsWith("\\" + sp));
        }
    }
}
