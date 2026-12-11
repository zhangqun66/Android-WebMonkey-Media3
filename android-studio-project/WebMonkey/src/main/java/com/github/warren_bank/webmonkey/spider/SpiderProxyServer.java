package com.github.warren_bank.webmonkey.spider;

import android.util.Log;

import com.github.catvod.Proxy;
import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.Spider;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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


    // ysp-relay-fix1: host live HLS relay. Direct signed CDN urls
    // (yangshipin.py) start 1080 then 403 after 15-30s in media3;
    // re-signing works but interrupts. Relay playlist+segments
    // through 127.0.0.1 with the spider headers, segment cache,
    // stale playlist and 403 backoff, so media3 never talks to
    // the signed CDN directly. No source change, no extra signing.
    private static class RelaySession {
        String url; Map<String, String> headers;
    }
    private static class RelayEntry {
        byte[] body; String mime; long at;
        RelayEntry(byte[] b, String m) { body = b; mime = m; at = System.currentTimeMillis(); }
    }
    private static final ConcurrentHashMap<String, RelaySession> relaySessions =
            new ConcurrentHashMap<String, RelaySession>();
    private static final ConcurrentHashMap<String, RelayEntry> relayCache =
            new ConcurrentHashMap<String, RelayEntry>();
    private static final ConcurrentHashMap<String, Long> relayCooldown =
            new ConcurrentHashMap<String, Long>();

    public static String registerHlsRelay(String url, Map<String, String> headers) {
        int port = getPort();
        if (port < 0 || url == null || url.length() == 0) return null;
        RelaySession sess = new RelaySession();
        sess.url = url;
        sess.headers = new LinkedHashMap<String, String>();
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                String k = e.getKey().toLowerCase(java.util.Locale.US);
                if (k.equals("user-agent") || k.equals("referer")
                        || k.equals("cookie") || k.equals("origin")
                        || k.equals("accept-language")) {
                    sess.headers.put(e.getKey(), e.getValue());
                }
            }
        }
        String id = Integer.toHexString((url + System.nanoTime()).hashCode());
        if (relaySessions.size() > 16) relaySessions.clear();
        relaySessions.put(id, sess);
        SpiderLog.log("ysp-relay-fix1 registered id=" + id
                + " headers=" + sess.headers.size());
        return "http://127.0.0.1:" + port + "/proxy?do=hlsrelay&id=" + id
                + "&type=m3u8";
    }

    private static String relayMime(String target, String ctype, boolean playlist) {
        if (playlist) return "application/vnd.apple.mpegurl";
        String t = target.toLowerCase(java.util.Locale.US);
        int q = t.indexOf('?'); if (q >= 0) t = t.substring(0, q);
        if (t.endsWith(".m4s") || t.endsWith(".mp4")) return "video/mp4";
        if (t.endsWith(".aac")) return "audio/aac";
        if (ctype != null && ctype.length() > 0
                && !ctype.contains("octet-stream")) return ctype;
        return "video/mp2t";
    }

    private static Object[] relayResult(RelayEntry e) {
        return new Object[]{Integer.valueOf(200), e.mime,
                new ByteArrayInputStream(e.body)};
    }

    private static byte[] readAll(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536]; int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > cap) throw new IOException("relay body too large");
        }
        return out.toByteArray();
    }

    private static String rewritePlaylist(String text, String base, String id)
            throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            String t = line.trim();
            if (t.length() == 0) { sb.append(line).append("\n"); continue; }
            if (t.startsWith("#")) {
                int i = t.indexOf("URI=\"");
                if (i >= 0) {
                    int j = t.indexOf('"', i + 5);
                    if (j > i) {
                        String uri = t.substring(i + 5, j);
                        String abs = new URL(new URL(base), uri).toString();
                        line = t.substring(0, i + 5) + relayUrl(id, abs)
                                + t.substring(j);
                    }
                }
                sb.append(line).append("\n");
            } else {
                String abs = new URL(new URL(base), t).toString();
                sb.append(relayUrl(id, abs)).append("\n");
            }
        }
        return sb.toString();
    }

    private static String relayUrl(String id, String abs) throws Exception {
        String enc = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(abs.getBytes(StandardCharsets.UTF_8));
        boolean pl = abs.toLowerCase(java.util.Locale.US).contains(".m3u8");
        return "/proxy?do=hlsrelay&id=" + id + "&u=" + URLEncoder.encode(enc, "UTF-8")
                + (pl ? "&type=m3u8" : "");
    }

    private static Object[] dispatchRelay(Map<String, String> params) throws Exception {
        String id = params.get("id");
        RelaySession sess = id == null ? null : relaySessions.get(id);
        if (sess == null) {
            // hls-relay-fix3: never throw out of relay dispatch;
            // the generic dispatcher only logs the exception
            // class (proxy dispatch fail err=IOException) and
            // media3 sees an opaque 500. Log cause + return
            // a status the player can fall back from.
            SpiderLog.log("hls-relay-fix3 session gone id=" + id);
            return new Object[]{Integer.valueOf(410),
                    "text/plain; charset=utf-8",
                    new ByteArrayInputStream(
                            "relay session gone".getBytes(StandardCharsets.UTF_8))};
        }
        String target = sess.url;
        String u = params.get("u");
        if (u != null && u.length() > 0) {
            target = new String(java.util.Base64.getUrlDecoder().decode(u),
                    StandardCharsets.UTF_8);
        }
        if (!target.startsWith("http://") && !target.startsWith("https://")) {
            SpiderLog.log("hls-relay-fix3 bad target scheme");
            return new Object[]{Integer.valueOf(400),
                    "text/plain; charset=utf-8",
                    new ByteArrayInputStream(
                            "relay bad target".getBytes(StandardCharsets.UTF_8))};
        }
        String host = "";
        try { host = new URL(target).getHost(); } catch (Throwable ignored) {}
        boolean playlist = target.toLowerCase(java.util.Locale.US).contains(".m3u8")
                || "m3u8".equals(params.get("type"));
        RelayEntry cached = relayCache.get(target);
        long now = System.currentTimeMillis();
        // segment cache: signed segment urls are immutable, reuse
        // instead of re-hitting CDN (quota friendly).
        if (!playlist && cached != null && now - cached.at < 180000) {
            return relayResult(cached);
        }
        Long cool = relayCooldown.get(host);
        if (cool != null && now < cool.longValue()) {
            if (cached != null && now - cached.at < 90000) {
                SpiderLog.log("ysp-relay-fix1 stale served host=" + host
                        + " playlist=" + playlist);
                return relayResult(cached);
            }
            return new Object[]{Integer.valueOf(503), "text/plain; charset=utf-8",
                    new ByteArrayInputStream("relay cooldown".getBytes(StandardCharsets.UTF_8))};
        }
        Exception lastErr = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection conn = null;
            try {
                // hls-relay-fix2: manual redirects (incl.
                // http<->https, OkHttp/TVBox behaviour;
                // HttpURLConnection auto-follow refuses
                // cross-protocol and drops headers).
                String cur = target; int code = -1;
                for (int hop = 0; hop < 6; hop++) {
                conn = (HttpURLConnection) new URL(cur).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(12000);
                conn.setInstanceFollowRedirects(false);
                for (Map.Entry<String, String> e : sess.headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Accept-Encoding", "identity");
                code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303
                        || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect(); conn = null;
                    if (loc == null || loc.length() == 0) break;
                    cur = new URL(new URL(cur), loc).toString();
                    try { host = new URL(cur).getHost(); }
                    catch (Throwable ignored) {}
                    SpiderLog.log("hls-relay-fix2 redirect hop=" + hop
                            + " host=" + host + " code=" + code);
                    continue;
                }
                break;
                }
                if (code == 403 || code == 429 || code >= 500) {
                    relayCooldown.put(host, Long.valueOf(
                            System.currentTimeMillis() + 3000));
                    SpiderLog.log("ysp-relay-fix1 upstream code=" + code
                            + " host=" + host + " playlist=" + playlist
                            + " attempt=" + attempt);
                    if (cached != null && now - cached.at < 90000) {
                        SpiderLog.log("ysp-relay-fix1 stale served host=" + host);
                        return relayResult(cached);
                    }
                    if (attempt == 0) { Thread.sleep(1200); continue; }
                    return new Object[]{Integer.valueOf(503),
                            "text/plain; charset=utf-8",
                            new ByteArrayInputStream(
                                    "relay upstream error".getBytes(StandardCharsets.UTF_8))};
                }
                if (code < 200 || code >= 300) {
                    return new Object[]{Integer.valueOf(code),
                            "text/plain; charset=utf-8",
                            new ByteArrayInputStream(
                                    "relay upstream".getBytes(StandardCharsets.UTF_8))};
                }
                byte[] body = readAll(conn.getInputStream(),
                        playlist ? 2 * 1024 * 1024 : 24 * 1024 * 1024);
                if (body.length == 0) {
                    // ole EOF class: empty 200 from CDN
                    SpiderLog.log("hls-relay-fix2 empty body host=" + host
                            + " playlist=" + playlist
                            + " attempt=" + attempt);
                    if (attempt == 0) { Thread.sleep(800); continue; }
                    return new Object[]{Integer.valueOf(503),
                            "text/plain; charset=utf-8",
                            new ByteArrayInputStream(
                                    "relay empty upstream".getBytes(StandardCharsets.UTF_8))};
                }
                String ctype = conn.getContentType();
                boolean isPl = playlist || (body.length > 7
                        && new String(body, 0, 7, StandardCharsets.UTF_8)
                                .startsWith("#EXTM3U"));
                if (isPl) {
                    String text = rewritePlaylist(
                            new String(body, StandardCharsets.UTF_8), cur, id);
                    body = text.getBytes(StandardCharsets.UTF_8);
                }
                RelayEntry entry = new RelayEntry(body,
                        relayMime(target, ctype, isPl));
                if (relayCache.size() > 64) relayCache.clear();
                relayCache.put(target, entry);
                return relayResult(entry);
            } catch (Exception e) {
                lastErr = e;
                // hls-relay-fix3: full cause (class+message+
                // cause class), host/status context only --
                // never the signed url or header values. This
                // distinguishes EOF/reset/timeout/SSL, which
                // the old dispatch-fail line hid completely.
                Throwable cause = e.getCause();
                SpiderLog.log("hls-relay-fix3 upstream fail host=" + host
                        + " playlist=" + playlist
                        + " attempt=" + attempt
                        + " err=" + e.getClass().getSimpleName()
                        + ": " + e.getMessage()
                        + (cause == null ? ""
                                : " cause=" + cause.getClass().getSimpleName()
                                        + ": " + cause.getMessage()));
                if (attempt == 0) { Thread.sleep(800); continue; }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (cached != null && System.currentTimeMillis() - cached.at < 90000) {
            SpiderLog.log("ysp-relay-fix1 stale served host=" + host + " err=" + lastErr);
            return relayResult(cached);
        }
        SpiderLog.log("hls-relay-fix3 upstream exhausted host=" + host
                + " playlist=" + playlist + " err=" + lastErr);
        return new Object[]{Integer.valueOf(503),
                "text/plain; charset=utf-8",
                new ByteArrayInputStream(
                        "relay upstream fail".getBytes(StandardCharsets.UTF_8))};
    }

    /** 把 /proxy 请求按原版规则分流到蜘蛛的 proxyLocal。 */
    private static class ProxyDispatcher implements ProxyHttpServer.Dispatcher {
        public Object[] dispatch(Map<String, String> params) throws Exception {
            String action = params.get("do");
            // 健康检查：jar 的 Proxy.proxy("ck") 也是回 "ok"，这里不用等 jar。
            // sniff-cdrm-js: descrambled fMP4 from the CCTV page MSE
            // hook, served chunked (blocking stream) to mpv.
            if ("cdrm".equals(action)) {
                String track = params.get("track");
                return new Object[]{Integer.valueOf(200), "video/mp4",
                        com.github.warren_bank.webmonkey.CdrmMseStream.openStream(track)};
            }
            if ("tgstream".equals(action)) {
                return com.github.warren_bank.webmonkey.TgStreamRelay.serve(params);
            }
            if ("hlsrelay".equals(action)) {
                return dispatchRelay(params);
            }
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
            logParamsShape(siteKey, params);
            return callProxyLocal(siteKey, spider, params);
        }


        // ---- py-proxy-fix5: concurrency gate + single-flight +
        // short cache + backoff retry for py/js proxyLocal.
        //
        // Device evidence (yangshipin CCTV9, 2026-12-10 18:50):
        // playlist proxyLocal takes ~3s per call (source signs /
        // auths upstream every time), media3 fetches playlist and
        // segments in parallel, and the same segment is requested
        // more than once (identical byte counts repeat). ~20s in,
        // segment calls start returning the source's own 503 and
        // keep failing on immediate retry, yet the same segment
        // succeeds seconds later -- upstream rate limiting /
        // single-use token burn from duplicate concurrent calls.
        // TVBox survives because its player+loader path issues
        // fewer duplicate calls. Host-side mitigation:
        // - per-site gate: at most 2 concurrent proxyLocal calls,
        //   playlist (type=m3u8) jumps ahead of waiting segments
        //   so the live playlist never goes stale behind segments;
        // - single-flight: identical in-flight requests share one
        //   spider call instead of hammering upstream twice;
        // - short cache: 200 byte[]/String bodies cached (playlist
        //   1.5s to absorb probe+player duplicate burst, segments
        //   180s so a re-requested segment never re-hits upstream);
        // - 503/502 backoff retry 0.4/1/2s (fix4 retried once).
        // Stream bodies (generators) are never cached or shared.
        // py-proxy-fix9: gate 2 -> 1. Device log 2026-12-10
        // 19:30: parallel segment calls made upstream return
        // HTTP 599 (segment temporarily unavailable) and the
        // playlist call timed out behind them; playback stalled
        // after start. Serialize per site; playlist requests
        // still jump ahead of waiting segments in acquire(), so
        // the live playlist refresh is never queued behind a
        // segment, and upstream sees one call at a time like
        // TVBox's loader rhythm.
        // py-proxy-fix12: one segment at a time (fix9), but a
        // playlist call may run beside it; serialising the
        // playlist behind a 13s segment made segments expire.
        private static final int GATE_LIMIT = 2;
        // py-proxy-fix15: 1.5s -> 4s. The detail warm lands the
        // playlist, the user taps play a beat later and the copy
        // was already stale, so playback paid a second signing
        // round. Live segment seqs stay fetchable well past 4s.
        private static final long PLAYLIST_CACHE_MS = 4000;
        private static final long SEGMENT_CACHE_MS = 180000;
        private static final long CACHE_MAX_BYTES = 40L * 1024 * 1024;
        private static final ConcurrentHashMap<String, Gate> gates =
                new ConcurrentHashMap<String, Gate>();
        // py-proxy-fix17: playlist failure cooldown per
        // site+slug. After a >=500 playlist, upstream is not
        // touched again for 30s: stale copy if held, else fast
        // 503. Player HLS retries during cooldown cost no
        // signing quota; after it, exactly one new attempt.
        private static final ConcurrentHashMap<String, Long> playlistFailUntil =
                new ConcurrentHashMap<String, Long>();
        private static final long PLAYLIST_FAIL_COOLDOWN_MS = 30000;
        private static final ConcurrentHashMap<String, InFlight> inFlight =
                new ConcurrentHashMap<String, InFlight>();
        private static final Map<String, Cached> cache =
                new LinkedHashMap<String, Cached>(16, 0.75f, true);
        private static long cacheBytes = 0;
        private static final Set<String> loggedShapes =
                Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

        private static class Gate {
            int active = 0;
            int activeSegments = 0;
            int playlistWaiting = 0;
        }

        private static class InFlight {
            final CountDownLatch done = new CountDownLatch(1);
            volatile Object[] shared = null;
        }

        private static class Cached {
            Object[] result;
            long storedAt;
            long expiresAt;
            long bytes;
        }

        /** Log params key names + value lengths once per shape. No values. */
        private void logParamsShape(String siteKey, Map<String, String> params) {
            List<String> keys = new ArrayList<String>(params.keySet());
            Collections.sort(keys);
            String shape = siteKey + "|" + params.get("type") + "|" + keys;
            if (!loggedShapes.add(shape)) return;
            StringBuilder lens = new StringBuilder();
            for (String key : keys) {
                String value = params.get(key);
                if (value != null && value.length() > 24) {
                    if (lens.length() > 0) lens.append(',');
                    lens.append(key).append('=').append(value.length());
                }
            }
            SpiderLog.log("py-proxy-fix5 params keys=" + keys + " longLens=" + lens
                    + " site=" + siteKey);
        }

        private Object[] callProxyLocal(String siteKey, Spider spider,
                                        Map<String, String> params) throws Exception {
            String key = requestKey(siteKey, params);
            // py-proxy-fix7: probe may reuse a playlist up to 15s
            // old (liveness only); the player still gets <=1.5s.
            boolean probe = "1".equals(params.get("x-wm-probe"));
            Object[] hit = cacheGet(key, probe ? 15000 : PLAYLIST_CACHE_MS,
                    isPlaylist(params));
            if (hit != null) {
                SpiderLog.log("py-proxy-fix5 cache hit type=" + params.get("type")
                        + " site=" + siteKey);
                return hit;
            }
            if (isPlaylist(params)) {
                Long until = playlistFailUntil.get(failKey(siteKey, params));
                if (until != null
                        && System.currentTimeMillis() < until.longValue()) {
                    Object[] stale = cacheGet(key, 90000, true);
                    SpiderLog.log("py-proxy-fix17 playlist cooldown stale="
                            + (stale != null) + " site=" + siteKey);
                    if (stale != null) return stale;
                    return new Object[]{Integer.valueOf(503),
                            "text/plain; charset=utf-8",
                            "playlist cooldown".getBytes(StandardCharsets.UTF_8)};
                }
            }
            InFlight mine = new InFlight();
            InFlight existing = inFlight.putIfAbsent(key, mine);
            if (existing != null) {
                // py-proxy-fix15: a playlist follower (player
                // joining the detail warm's cold call) must not
                // sit the full 16-20s upstream wait -- the player
                // read timeout fires first and recovery loops.
                // Wait 8s, then serve the stale playlist if any,
                // else a fast 503; the leader keeps running and
                // fills the cache for the player's HLS retry.
                boolean playlist = isPlaylist(params);
                boolean finished = false;
                try {
                    finished = existing.done.await(playlist ? 8 : 60,
                            TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                if (existing.shared != null) {
                    SpiderLog.log("py-proxy-fix5 singleflight shared type="
                            + params.get("type") + " site=" + siteKey);
                    return copyResult(existing.shared);
                }
                if (playlist && !finished) {
                    Object[] stale = cacheGet(key, 90000, true);
                    SpiderLog.log("py-proxy-fix15 playlist follower fast fail stale="
                            + (stale != null) + " site=" + siteKey);
                    if (stale != null) return stale;
                    return new Object[]{Integer.valueOf(503),
                            "text/plain; charset=utf-8",
                            "playlist warming".getBytes(StandardCharsets.UTF_8)};
                }
                // Leader produced a stream / failure: fall through
                // and make our own call (not registered, one-off).
                return callGated(siteKey, spider, params, key, null);
            }
            Object[] result = null;
            try {
                result = callGated(siteKey, spider, params, key, mine);
                return result;
            } finally {
                // py-proxy-fix14: a recording stream finishes the
                // single-flight (shared copy + latch) at EOF, so a
                // duplicate warm/player request waits for the same
                // segment instead of re-hitting upstream.
                if (result == null || result.length < 3
                        || !(result[2] instanceof RecordingInputStream)) {
                    inFlight.remove(key, mine);
                    mine.done.countDown();
                }
            }
        }

        private Object[] callGated(String siteKey, Spider spider,
                                   Map<String, String> params, String key,
                                   InFlight mine) throws Exception {
            boolean playlist = isPlaylist(params);
            Gate gate = gates.get(siteKey);
            if (gate == null) {
                Gate fresh = new Gate();
                Gate raced = gates.putIfAbsent(siteKey, fresh);
                gate = raced != null ? raced : fresh;
            }
            if (!acquire(gate, playlist)) {
                // py-proxy-fix15: playlist queued behind a long
                // segment call; fail fast (stale if held) instead
                // of holding the player past its read timeout.
                Object[] stale = cacheGet(key, 90000, true);
                SpiderLog.log("py-proxy-fix15 playlist gate fast fail stale="
                        + (stale != null) + " site=" + siteKey);
                if (mine != null) {
                    if (stale != null) mine.shared = copyResult(stale);
                    inFlight.remove(key, mine);
                    mine.done.countDown();
                }
                if (stale != null) return stale;
                return new Object[]{Integer.valueOf(503),
                        "text/plain; charset=utf-8",
                        "playlist busy".getBytes(StandardCharsets.UTF_8)};
            }
            boolean gateHeldByStream = false;
            try {
                Object[] rs = materialize(callWithRetry(siteKey, spider, params),
                        playlist);
                logErrorBody(siteKey, params, rs);
                // py-proxy-fix9: playlist fetch failed upstream
                // (503/599/timeout body) but we still hold a recent
                // playlist for this slug: serve the stale copy
                // instead of killing playback. Segments named in
                // it are mostly still fetchable, and the player
                // keeps refreshing on its HLS rhythm until a fresh
                // playlist lands. Stale window 90s.
                if (playlist && statusOf(rs) >= 500) {
                    playlistFailUntil.put(failKey(siteKey, params),
                            Long.valueOf(System.currentTimeMillis()
                                    + PLAYLIST_FAIL_COOLDOWN_MS));
                    SpiderLog.log("py-proxy-fix17 playlist fail cooldown 30s site="
                            + siteKey);
                    Object[] stale = cacheGet(key, 90000, true);
                    if (stale != null) {
                        SpiderLog.log("py-proxy-fix9 stale playlist served status="
                                + statusOf(rs) + " site=" + siteKey);
                        if (mine != null) mine.shared = copyResult(stale);
                        return stale;
                    }
                }
                if (rs == null) {
                    throw new IllegalStateException("proxyLocal returned null, site="
                            + siteKey + " do=" + params.get("do"));
                }
                if (playlist && statusOf(rs) == 200) {
                    playlistFailUntil.remove(failKey(siteKey, params));
                }
                if (isShareable(rs)) {
                    cachePut(key, rs, playlist);
                    if (mine != null) mine.shared = copyResult(rs);
                } else if (!playlist && statusOf(rs) == 200
                        && rs.length > 2 && rs[2] instanceof InputStream
                        && !(rs[2] instanceof ByteArrayInputStream)) {
                    // py-proxy-fix14: streamed segment. Record while
                    // the player reads (cache + single-flight copy
                    // at EOF) and keep the segment gate held until
                    // EOF/close: the call itself now returns in
                    // ms, so releasing here would let parallel
                    // segment downloads hammer upstream (fix9 599).
                    RecordingInputStream rec = new RecordingInputStream(
                            (InputStream) rs[2], key, rs, mine, gate);
                    Object[] copy = copyResult(rs);
                    copy[2] = rec;
                    gateHeldByStream = true;
                    return copy;
                }
                return rs;
            } finally {
                if (!gateHeldByStream) release(gate, playlist);
            }
        }

        private Object[] callWithRetry(String siteKey, Spider spider,
                                       Map<String, String> params) throws Exception {
            // py-proxy-fix9: segment 599/503 needs a longer
            // breather than playlist signing hiccups, but the
            // serial gate means a long segment retry also blocks
            // the playlist refresh behind it -- cap segment
            // budget at 9s (was 15s, log showed 16.5s spent) and
            // let the player-side recovery handle the rest.
            // py-proxy-fix17: playlist = single attempt, no
            // retry rounds burning signing quota (21:23 log:
            // five 8s rounds, no start). Segments keep one
            // retry after a longer 3s breather (503 self-heal
            // proven on device).
            long[] backoff = isPlaylist(params)
                    ? new long[0]
                    : new long[]{3000};
            // py-proxy-fix8: cap the total retry budget on the
            // player request path. Each proxyLocal call can take
            // >8s upstream (signing + its own waits); stacking 3
            // retries held the playlist response past the player
            // timeout and fed the probe/re-resolve loop. Playlist
            // retries must finish within 6s total, segments
            // within 15s; past that return the 503 as-is and let
            // the player retry on its own HLS rhythm. A single
            // in-flight call cannot be interrupted, so the cap
            // gates starting another retry.
            // host-compat-audit1: a null result or a thrown
            // exception is the same transient upstream failure as
            // a 502/503 body (py proxyLocal returns null when both
            // localProxy/proxy miss, jar spiders throw); retry it
            // under the same budget instead of failing the player
            // on the first hiccup. Deterministic misses still end
            // at the budget, never loop.
            long budgetMs = isPlaylist(params) ? 6000 : 9000;
            long startMs = System.currentTimeMillis();
            Object[] rs = null;
            Exception failure = null;
            try {
                rs = spider.proxyLocal(params);
            } catch (Exception e) {
                failure = e;
            }
            for (int i = 0; i < backoff.length
                    && (rs == null || isRetryable(rs)); i++) {
                long elapsed = System.currentTimeMillis() - startMs;
                if (elapsed + backoff[i] > budgetMs) {
                    SpiderLog.log("py-proxy-fix8 proxy retry budget spent elapsed="
                            + elapsed + "ms budget=" + budgetMs + "ms type="
                            + params.get("type") + " site=" + siteKey
                            + ", return " + statusOf(rs) + " to player");
                    break;
                }
                SpiderLog.log("py-proxy-fix5 proxy " + statusOf(rs) + " retry "
                        + (i + 1) + "/" + backoff.length + " type=" + params.get("type")
                        + " site=" + siteKey
                        + (failure == null ? ""
                                : " err=" + failure.getClass().getSimpleName()));
                try {
                    Thread.sleep(backoff[i]);
                } catch (InterruptedException ignored) {
                }
                try {
                    Object[] retry = spider.proxyLocal(params);
                    if (retry != null) {
                        rs = retry;
                        failure = null;
                    }
                } catch (Exception e) {
                    failure = e;
                }
            }
            if (rs == null && failure != null) throw failure;
            return rs;
        }

        // py-proxy-fix7: WmPySpider always returns the body as an
        // InputStream, so fix5's byte[]/String cache and
        // single-flight never actually shared anything -- every
        // duplicate playlist/segment request hit upstream again.
        // Materialize bodies up to 8MB into byte[] so cache,
        // single-flight and the 503 body log work; larger streams
        // pass through with their already-read prefix re-attached.
        private Object[] materialize(Object[] rs, boolean playlist) throws Exception {
            if (rs == null || rs.length < 3 || !(rs[2] instanceof InputStream)) return rs;
            // Generator streams (live FLV) must not be buffered:
            // only materialize already-in-memory bodies, playlists
            // and error bodies (all small).
            if (!(rs[2] instanceof ByteArrayInputStream)
                    && !playlist && statusOf(rs) < 400) return rs;
            InputStream in = (InputStream) rs[2];
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[32 * 1024];
            int n;
            while ((n = in.read(chunk)) != -1) {
                buf.write(chunk, 0, n);
                if (buf.size() > 8 * 1024 * 1024) {
                    Object[] copy = copyResult(rs);
                    copy[2] = new SequenceInputStream(
                            new ByteArrayInputStream(buf.toByteArray()), in);
                    return copy;
                }
            }
            Object[] copy = copyResult(rs);
            copy[2] = buf.toByteArray();
            return copy;
        }

        /** py-proxy-fix7: log the source's own error body (first
         *  100 chars, long token-like runs masked) so an upstream
         *  503 says why instead of just its byte count. */
        private void logErrorBody(String siteKey, Map<String, String> params,
                Object[] rs) {
            int status = statusOf(rs);
            if (status < 500 || rs.length < 3) return;
            String text = null;
            if (rs[2] instanceof byte[]) {
                text = new String((byte[]) rs[2], StandardCharsets.UTF_8);
            } else if (rs[2] instanceof String) {
                text = (String) rs[2];
            }
            if (text == null) return;
            text = text.replaceAll("[A-Za-z0-9_\\-]{32,}", "***")
                    .replaceAll("[\\r\\n\\t]+", " ").trim();
            if (text.length() > 100) text = text.substring(0, 100);
            SpiderLog.log("py-proxy-fix7 proxy error status=" + status
                    + " type=" + params.get("type") + " site=" + siteKey
                    + " body=" + text);
        }

        private boolean isRetryable(Object[] rs) {
            int status = statusOf(rs);
            return status == 503 || status == 502;
        }

        private int statusOf(Object[] rs) {
            if (rs == null || rs.length == 0 || rs[0] == null) return -1;
            if (rs[0] instanceof Number) {
                return ((Number) rs[0]).intValue();
            }
            // host-compat-audit1: js/py spiders return "200" as a
            // string often enough that retry/cache must read it.
            try {
                return Integer.parseInt(String.valueOf(rs[0]).trim());
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }

        private String failKey(String siteKey, Map<String, String> params) {
            String slug = params.get("slug");
            if (slug == null) slug = params.get("id");
            return siteKey + "|" + (slug == null ? "" : slug);
        }

        private boolean isPlaylist(Map<String, String> params) {
            String type = params.get("type");
            if (type == null) return false;
            // host-compat-audit1: type=M3U8/HLS from hand-written
            // proxy urls must get playlist cache/gate treatment.
            String lower = type.trim().toLowerCase(java.util.Locale.US);
            return "m3u8".equals(lower) || "hls".equals(lower);
        }

        private boolean isShareable(Object[] rs) {
            if (statusOf(rs) != 200 || rs.length < 3) return false;
            Object body = rs[2];
            if (body instanceof byte[]) return ((byte[]) body).length <= 8 * 1024 * 1024;
            if (body instanceof String) return ((String) body).length() <= 1024 * 1024;
            return false;
        }

        private long bodyBytes(Object[] rs) {
            Object body = rs.length > 2 ? rs[2] : null;
            if (body instanceof byte[]) return ((byte[]) body).length;
            if (body instanceof String) return ((String) body).length() * 2L;
            return 0;
        }

        private Object[] copyResult(Object[] rs) {
            Object[] copy = new Object[rs.length];
            System.arraycopy(rs, 0, copy, 0, rs.length);
            if (rs.length > 3 && rs[3] instanceof Map) {
                copy[3] = new LinkedHashMap<String, String>((Map<String, String>) rs[3]);
            }
            return copy;
        }

        private String requestKey(String siteKey, Map<String, String> params) {
            List<String> keys = new ArrayList<String>(params.keySet());
            Collections.sort(keys);
            StringBuilder sb = new StringBuilder(siteKey);
            for (String key : keys) {
                // Volatile per-connection headers must not split
                // otherwise identical requests.
                // py-proxy-fix7: probe/player/media3 send different
                // UA/Referer/Range for the same slug/seq; those must
                // not split cache/single-flight identity.
                if ("host".equals(key) || "connection".equals(key)
                        || "accept-encoding".equals(key)
                        || "x-wm-probe".equals(key) || "range".equals(key)
                        || "user-agent".equals(key) || "referer".equals(key)
                        // py-proxy-fix15: per-request signing headers
                        // (yangshipin UID/APPID/APPRANDOMSTR/APPSIGN)
                        // differ between the detail warm and the
                        // player, splitting single-flight/cache so
                        // both paid an upstream signing round.
                        || "uid".equals(key) || "appid".equals(key)
                        || "apprandomstr".equals(key)
                        || "appsign".equals(key)) continue;
                sb.append('\n').append(key).append('=').append(params.get(key));
            }
            return sb.toString();
        }

        private Object[] cacheGet(String key, long playlistMaxAgeMs, boolean playlist) {
            synchronized (cache) {
                Cached cached = cache.get(key);
                if (cached == null) return null;
                long now = System.currentTimeMillis();
                if (playlist && now - cached.storedAt > playlistMaxAgeMs) return null;
                if (now > cached.expiresAt) {
                    cache.remove(key);
                    cacheBytes -= cached.bytes;
                    return null;
                }
                return copyResult(cached.result);
            }
        }

        private void cachePut(String key, Object[] rs, boolean playlist) {
            long bytes = bodyBytes(rs);
            synchronized (cache) {
                Cached old = cache.remove(key);
                if (old != null) cacheBytes -= old.bytes;
                Cached cached = new Cached();
                cached.result = copyResult(rs);
                cached.bytes = bytes;
                cached.storedAt = System.currentTimeMillis();
                // Playlist entries live 90s in the map: probes
                // reuse up to 15s, player freshness is enforced
                // by age in cacheGet (1.5s), and py-proxy-fix9
                // serves the stale copy up to 90s when a fresh
                // playlist fetch fails upstream.
                cached.expiresAt = cached.storedAt
                        + (playlist ? 90000 : SEGMENT_CACHE_MS);
                cache.put(key, cached);
                cacheBytes += bytes;
                Iterator<Map.Entry<String, Cached>> it = cache.entrySet().iterator();
                while ((cacheBytes > CACHE_MAX_BYTES || cache.size() > 12) && it.hasNext()) {
                    Map.Entry<String, Cached> eldest = it.next();
                    if (eldest.getKey().equals(key)) break;
                    cacheBytes -= eldest.getValue().bytes;
                    it.remove();
                }
            }
        }

        // py-proxy-fix14: tee a streamed segment into memory
        // (cap 8MB) while serving it; at EOF publish cache +
        // single-flight shared copy, release the segment gate
        // and complete the in-flight latch. Close before EOF
        // releases everything without publishing a partial copy.
        private class RecordingInputStream extends InputStream {
            private final InputStream in;
            private final String key;
            private final Object[] template;
            private final InFlight mine;
            private final Gate gate;
            private final ByteArrayOutputStream buf =
                    new ByteArrayOutputStream();
            private boolean overflow = false;
            private boolean finished = false;

            RecordingInputStream(InputStream in, String key,
                    Object[] template, InFlight mine, Gate gate) {
                this.in = in;
                this.key = key;
                this.template = template;
                this.mine = mine;
                this.gate = gate;
            }

            @Override
            public int read() throws IOException {
                int b = in.read();
                if (b == -1) finish(true);
                else if (!overflow) {
                    buf.write(b);
                    if (buf.size() > 8 * 1024 * 1024) overflow = true;
                }
                return b;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = in.read(b, off, len);
                if (n == -1) finish(true);
                else if (n > 0 && !overflow) {
                    buf.write(b, off, n);
                    if (buf.size() > 8 * 1024 * 1024) overflow = true;
                }
                return n;
            }

            @Override
            public void close() throws IOException {
                try {
                    in.close();
                } finally {
                    finish(false);
                }
            }

            private synchronized void finish(boolean eof) {
                if (finished) return;
                finished = true;
                if (eof && !overflow) {
                    Object[] copy = copyResult(template);
                    copy[2] = buf.toByteArray();
                    cachePut(key, copy, false);
                    if (mine != null) mine.shared = copyResult(copy);
                    SpiderLog.log("py-proxy-fix14 segment recorded bytes="
                            + buf.size());
                }
                if (mine != null) {
                    inFlight.remove(key, mine);
                    mine.done.countDown();
                }
                release(gate, false);
            }
        }

        /** Returns false only for a playlist that waited past
         *  its budget (py-proxy-fix15 fast fail); segments keep
         *  the old proceed-anyway behaviour. */
        private boolean acquire(Gate gate, boolean playlist) {
            long deadline = System.currentTimeMillis()
                    + (playlist ? 8000 : 45000);
            synchronized (gate) {
                if (playlist) gate.playlistWaiting++;
                try {
                    while (gate.active >= GATE_LIMIT
                            || (!playlist && gate.activeSegments >= 1)
                            || (!playlist && gate.playlistWaiting > 0)) {
                        long wait = deadline - System.currentTimeMillis();
                        if (wait <= 0) {
                            if (playlist) return false;
                            break;
                        }
                        try {
                            gate.wait(Math.min(wait, 500));
                        } catch (InterruptedException ignored) {
                        }
                    }
                } finally {
                    if (playlist) gate.playlistWaiting--;
                }
                gate.active++;
                if (!playlist) gate.activeSegments++;
                return true;
            }
        }

        private void release(Gate gate, boolean playlist) {
            synchronized (gate) {
                if (gate.active > 0) gate.active--;
                if (!playlist && gate.activeSegments > 0) gate.activeSegments--;
                gate.notifyAll();
            }
        }

        private boolean endsWithSp(String value, String sp) {
            return value != null && (value.equals(sp) || value.endsWith("/" + sp)
                    || value.endsWith("\\" + sp));
        }
    }
}
