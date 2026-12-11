package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;

import java.lang.reflect.Type;
import java.util.HashSet;
import java.util.Set;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 最小版 SpiderConfig（只做四件事，不抄 TVBox 的 ApiConfig 全文）：
 * 1. 读 assets 里的 spider-config.json（第 1 期只支持本地文件，不走远程下载）；
 * 2. 解析 spider 字段（jar 本地路径）；
 * 3. 解析 sites 建 Site 列表。
 *
 * 配置里多余的字段（parses / lives / rules / flags / _sites_later 等）
 * Gson 默认忽略，第 1 期用不上。
 */
public class SpiderConfig {

    private String spider;
    private List<Site> sites;
    // tvbox-align-fix4: TVBox config network layer. Previously
    // Gson silently dropped doh/hosts/headers, so playback DNS
    // and per-host header rules never matched TVBox.
    private com.google.gson.JsonElement doh;
    private com.google.gson.JsonElement hosts;
    private com.google.gson.JsonElement headers;

    /** 配置文件所在的目录（loadFromFile 时记下，供 fix4 的 api 路径解析用；Gson 不碰它）。 */
    private transient File baseDir;

    public static SpiderConfig load(Context context, String assetName) throws Exception {
        InputStream is = context.getAssets().open(assetName);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
        is.close();
        return parse(new String(out.toByteArray(), "UTF-8"));
    }

    /** 从手机上的文件读配置（选线路时用，例如 /storage/emulated/0/lz/xxx.json）。 */
    public static SpiderConfig loadFromFile(String path) throws Exception {
        if (path == null || path.length() == 0) throw new IllegalArgumentException("path is empty");
        File f = new File(path);
        if (!f.isFile()) throw new IllegalArgumentException("config file not found: " + path);
        FileInputStream is = new FileInputStream(f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
        is.close();
        SpiderConfig config = parse(new String(out.toByteArray(), "UTF-8"));
        // 第 6 期 fix4：记下配置文件所在目录，站点 api 里的相对文件路径
        // （例如 ../py/sy/文件.py）也要按这个目录解析（见 resolveApiPath）。
        config.baseDir = f.getParentFile();
        // host-compat-audit1: ./ ../ ext paths resolve against config dir.
        if (config.sites != null) {
            for (Site site : config.sites) {
                if (site != null) site.resolveRelativeExt(f.getParentFile());
            }
        }
        // 第 6 期 fix3：相对 jar 路径按配置文件所在目录解析（TVBox 的规矩）。
        config.resolveSpiderAgainst(f.getParentFile());
        return config;
    }

    /**
     * 相对 spider 路径按配置文件所在目录解析（TVBox 的规矩）：
     * 线路文件在 /storage/emulated/0/lz/aa.json，spider 写 "./yt.jar"
     * 或裸文件名 "yt.jar"，都解析成 /storage/emulated/0/lz/yt.jar。
     * 绝对路径（以 / 开头）和 http(s) 链接不动。
     * 注意：loadFromUrl 的相对 spider 不走这里——相对 URL 的 jar 没法
     * 直接当本地文件加载，超出本轮范围。
     */
    public void resolveSpiderAgainst(File dir) {
        if (spider == null || spider.length() == 0) return;
        if (spider.startsWith("http://") || spider.startsWith("https://")) return;
        // host-compat-audit1: local spider may carry a TVBox ";md5;hash"
        // suffix ("./x.jar;md5;..."). Canonicalising the whole string
        // baked the suffix into the filename and JarLoader then looked
        // for a file literally named "x.jar;md5;...". Split it off,
        // resolve the path part, drop the suffix for local files
        // (SpiderJarCache only verifies md5 for remote jars anyway).
        String path = spider;
        int sep = path.indexOf(";md5;");
        if (sep >= 0) path = path.substring(0, sep);
        if (path.startsWith("/")) {
            if (!path.equals(spider)) {
                SpiderLog.log("host-compat-audit1 spider local md5 suffix stripped");
                spider = path;
            }
            return;
        }
        if (dir == null) return;
        String resolved;
        try {
            resolved = new File(dir, path).getCanonicalPath();
        } catch (Throwable ignored) {
            resolved = new File(dir, path).getAbsolutePath();
        }
        SpiderLog.log("native line: spider resolved " + spider + " -> " + resolved);
        spider = resolved;
    }

    /**
     * 第 6 期 fix4：站点 api 里的相对文件路径按配置文件所在目录解析
     * （TVBox 的规矩，和 fix3 的 spider 解析一样）：
     * 线路文件在 /storage/emulated/0/lz/aa.json，api 写 "../py/sy/文件.py"，
     * 解析成 /storage/emulated/0/py/sy/文件.py；写 "./py/demo.py" 或裸文件名
     * "demo.py"，解析成 /storage/emulated/0/lz/py/demo.py。
     * 绝对路径（以 / 开头）和 http(s) 链接不动。
     * 注意：URL 线路没有本地目录，相对路径按 /storage/emulated/0/lz/ 解析
     * （TVBox 线路文件一般就放在 /lz/；不猜别的目录）。
     */
    public String resolveApiPath(String path) {
        if (path == null || path.length() == 0) return path;
        if (path.startsWith("/") || path.startsWith("http://") || path.startsWith("https://")) return path;
        File dir = baseDir != null ? baseDir : new File("/storage/emulated/0/lz/");
        try {
            // getCanonicalPath 会把 "./" 和 "../" 消掉，日志里就是干净的绝对路径。
            return new File(dir, path).getCanonicalPath();
        } catch (Throwable ignored) {
            return new File(dir, path).getAbsolutePath();
        }
    }

    /**
     * 从 http(s) 链接下载配置（选线路时用；必须在后台线程调，超时 10 秒）。
     *
     * fix61：按 TVBox 的做法载入——有些线路做了伪装，浏览器打开看着像
     * 一个站点或一张图片，实际是编码/加密过的配置。下载回来的整段内容
     * 先过 SpiderConfigDecode 解码（明文 JSON / 宽松 JSON / 图片隐写
     * **+Base64 / CatVod 2423 AES / 纯 Base64，按内容自动识别），
     * 解不开才报错（只记类型和长度，不记内容），调用方留在旧线路。
     * 地址本身也可以就是配置（TVBox 的“8位随机字符**Base64”写法）：
     * url 里含 ** 时 ** 后面的部分就是 base64 配置，不用联网。
     * 响应体上限 4MB（和 TVBox 探测工具一致，防超大图片撑爆内存）。
     */
    public static final int MAX_CONFIG_BYTES = 4 * 1024 * 1024;

    /**
     * fix68：URL 的 host 是中文域名时转 punycode（IDN.toASCII），其余原样。
     * 任何异常都返回原串（调用方按原来的错处理）。相对路径/无 host/IP
     * 字面量/IPv6/纯 ASCII host 一律不动；端口/路径/查询原样保留。
     * 注意：** 形式的配置地址（TVBox 8位随机字符**Base64）不要走这里，
     * loadFromUrl 里先判 embedded（decodeAddressPayload）再调这个方法。
     */
    public static String toAsciiUrl(String urlText) {
        if (urlText == null) return null;
        try {
            URL u = new URL(urlText);
            String host = u.getHost();
            if (host == null || host.length() == 0) return urlText;
            if (host.indexOf(':') >= 0) return urlText; // IPv6 字面量，不动
            String ascii = java.net.IDN.toASCII(host);
            if (ascii.equals(host)) return urlText;
            return new URL(u.getProtocol(), ascii, u.getPort(), u.getFile()).toString();
        } catch (Throwable ignored) {
            return urlText;
        }
    }

    public static SpiderConfig loadFromUrl(String urlText) throws Exception {
        if (urlText == null || urlText.length() == 0) throw new IllegalArgumentException("url is empty");
        String embedded = SpiderConfigDecode.decodeAddressPayload(urlText);
        if (embedded != null) {
            SpiderLog.log("native config url embedded base64 len=" + embedded.length());
            return parse(embedded);
        }
        HttpURLConnection conn = null;
        try {
            // fix68：中文域名（IDN）转 punycode。Java 的 HttpURLConnection
            // 不会自动做 IDN 转换，new URL("http://www.嗷呜.cc/tv") 发请求
            // 时 DNS 直接失败（http=000），fix61 的解码根本没机会跑。
            // 先把 host 转成 ASCII（www.xn--nsr30b.cc）再建 URL；
            // 显示/日志仍用原始 urlText。重定向是 HttpURLConnection
            // 默认跟随（这里没关），服务器回的 Location 本身就是
            // punycode ASCII（实测 /tv 302 到 http://www.xn--nsr30b.cc/），
            // 相对跳转按 ASCII 基础地址解析，也没问题。
            URL url = new URL(toAsciiUrl(urlText));
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("http " + code + " " + urlText);
            InputStream is = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            boolean truncated = false;
            while ((n = is.read(buf)) != -1) {
                if (total + n > MAX_CONFIG_BYTES) {
                    out.write(buf, 0, MAX_CONFIG_BYTES - total);
                    total = MAX_CONFIG_BYTES;
                    truncated = true;
                    break;
                }
                out.write(buf, 0, n);
                total += n;
            }
            is.close();
            if (truncated) {
                SpiderLog.log("native config url truncated at 4MB: " + urlText);
            }
            byte[] raw = out.toByteArray();
            String json = SpiderConfigDecode.decodeConfigBytes(raw);
            if (json == null) {
                throw new IllegalStateException("config decode failed: not plain/base64/stego/aes2423 len="
                        + raw.length + " url=" + urlText);
            }
            return parse(json);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * host-compat-audit1: tolerant int for site fields. Real TVBox
     * configs write type/searchable/quickSearch/filterable as numbers,
     * numeric strings ("3") or booleans (true); plain Gson int binding
     * fails the WHOLE config on the first such site. Numbers pass
     * through, strings parse, booleans map to 1/0, anything else is 0.
     */
    private static Gson tolerantGson() {
        return new GsonBuilder()
                .registerTypeAdapter(int.class, new JsonDeserializer<Integer>() {
                    @Override
                    public Integer deserialize(JsonElement el, Type type,
                                               JsonDeserializationContext ctx)
                            throws JsonParseException {
                        if (el == null || el.isJsonNull()) return Integer.valueOf(0);
                        try {
                            if (el.isJsonPrimitive()) {
                                com.google.gson.JsonPrimitive prim = el.getAsJsonPrimitive();
                                if (prim.isBoolean()) {
                                    return Integer.valueOf(prim.getAsBoolean() ? 1 : 0);
                                }
                                if (prim.isNumber()) return Integer.valueOf(prim.getAsInt());
                                if (prim.isString()) {
                                    String text = prim.getAsString().trim();
                                    if (text.length() == 0) return Integer.valueOf(0);
                                    if ("true".equalsIgnoreCase(text)) return Integer.valueOf(1);
                                    if ("false".equalsIgnoreCase(text)) return Integer.valueOf(0);
                                    return Integer.valueOf((int) Double.parseDouble(text));
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return Integer.valueOf(0);
                    }
                })
                .create();
    }

    /** JSON 文本 → SpiderConfig（三种加载入口共用）。 */
    public static SpiderConfig parse(String json) throws Exception {
        // host-compat-audit1: strip a UTF-8 BOM (file configs saved by
        // Windows editors carry one; lines.json/cj.json already strip,
        // the main config did not and Gson chokes on it).
        if (json != null && json.startsWith("\uFEFF")) json = json.substring(1);
        SpiderConfig config = tolerantGson().fromJson(json, SpiderConfig.class);
        if (config == null) throw new IllegalStateException("empty config");
        if (config.sites == null) config.sites = new ArrayList<Site>();
        // host-compat-audit1: sanitise the site list once, here, so every
        // consumer sees the same list: drop null / key-less entries
        // (unusable, and a null key poisons spider caches) and dedupe
        // by key first-wins (getSite already returned the first match;
        // duplicates only showed twice in the source picker). Sites
        // with an empty api are kept (per-site error, like TVBox) but
        // counted in the log. No ext values are logged.
        List<Site> clean = new ArrayList<Site>();
        Set<String> seen = new HashSet<String>();
        int dropped = 0;
        int dup = 0;
        int noApi = 0;
        for (Site site : config.sites) {
            if (site == null || site.getKey() == null || site.getKey().trim().length() == 0) {
                dropped++;
                continue;
            }
            if (!seen.add(site.getKey())) {
                dup++;
                continue;
            }
            if (site.getApi() == null || site.getApi().trim().length() == 0) noApi++;
            clean.add(site);
        }
        if (dropped > 0 || dup > 0 || noApi > 0) {
            SpiderLog.log("host-compat-audit1 config sites=" + clean.size()
                    + " droppedNoKey=" + dropped + " dupKey=" + dup + " noApi=" + noApi);
        }
        config.sites = clean;
        // tvbox-align-fix5: fix4 defined applyNetworkConfig but
        // never called it, so config doh/hosts/headers were dead
        // and playback always used system DNS (doh=0 in log).
        config.applyNetworkConfig();
        return config;
    }

    /** doh/hosts/headers -> catvod OkHttp (FongMi VodConfig initList). */
    private void applyNetworkConfig() {
        try {
            java.util.List<String> dohUrls = new ArrayList<String>();
            if (doh != null && doh.isJsonArray()) {
                for (com.google.gson.JsonElement e : doh.getAsJsonArray()) {
                    if (e.isJsonObject() && e.getAsJsonObject().has("url")) {
                        dohUrls.add(e.getAsJsonObject().get("url").getAsString());
                    } else if (e.isJsonPrimitive()) {
                        dohUrls.add(e.getAsString());
                    }
                }
            }
            java.util.List<String> hostList = new ArrayList<String>();
            if (hosts != null && hosts.isJsonArray()) {
                for (com.google.gson.JsonElement e : hosts.getAsJsonArray()) {
                    if (e.isJsonPrimitive()) hostList.add(e.getAsString());
                }
            }
            java.util.Map<String, java.util.Map<String, String>> rules =
                    new java.util.HashMap<String, java.util.Map<String, String>>();
            if (headers != null && headers.isJsonArray()) {
                for (com.google.gson.JsonElement e : headers.getAsJsonArray()) {
                    if (!e.isJsonObject()) continue;
                    com.google.gson.JsonObject o = e.getAsJsonObject();
                    if (!o.has("host") || !o.has("header")) continue;
                    java.util.Map<String, String> map =
                            new java.util.LinkedHashMap<String, String>();
                    com.google.gson.JsonElement h = o.get("header");
                    if (h.isJsonObject()) {
                        for (java.util.Map.Entry<String, com.google.gson.JsonElement> en
                                : h.getAsJsonObject().entrySet()) {
                            map.put(en.getKey(), en.getValue().getAsString());
                        }
                    }
                    if (!map.isEmpty()) {
                        rules.put(o.get("host").getAsString().toLowerCase(), map);
                    }
                }
            }
            // tvbox-align-fix5: TVBox/FongMi built-in DoH
            // candidates are Tencent/Ali/360 and default is
            // off (system DNS). WebMonkey has no DoH picker
            // yet, so playback defaults to the first two
            // TVBox candidates when the config gives none;
            // a config doh list replaces the default. This
            // changes which CDN node system DNS picks (ole
            // 444 node) instead of forcing http1/mpv retries.
            boolean defaultDoh = dohUrls.isEmpty();
            if (defaultDoh) {
                dohUrls.add("https://doh.pub/dns-query");
                dohUrls.add("https://dns.alidns.com/dns-query");
            }
            com.github.catvod.net.OkHttp.setConfig(dohUrls, hostList, rules);
            SpiderLog.log("tvbox-align-fix5 config doh=" + dohUrls.size()
                    + " defaultDoh=" + defaultDoh
                    + " hosts=" + hostList.size() + " headerRules=" + rules.size());
        } catch (Throwable t) {
            SpiderLog.log("tvbox-align-fix5 config network fail " + t);
        }
    }

    /** jar 本地路径，例如 /storage/emulated/0/lz/sojar.jar */
    public String getSpiderJar() {
        return spider;
    }

    /** 换线路时用：线路配置里没写 spider 就沿用内置配置的 jar 路径。 */
    public void setSpiderJar(String jar) {
        spider = jar;
    }

    public List<Site> getSites() {
        return sites;
    }

    public Site getSite(String key) {
        if (key == null) return null;
        for (Site site : sites) {
            if (key.equals(site.getKey())) return site;
        }
        // fix68：配置保持纯净（只含本线路 host 站），py/js/cj 动态源
        // 不在配置里；配置里找不到时再查动态组缓存（进程内一次性
        // 扫描，和原来 mergeDynamicSites 并进来的同一批 Site 对象，
        // host 优先——key 冲突时配置里的先赢，和原来一样）。首页/
        // 选源/详情/搜索/代理按 key 找 Site 全走这里，不用各处改。
        return SpiderSources.findDynamicSite(key);
    }

    /** 加一个站点：已有相同 key 的先删掉再加（去重），否则直接 append；sites 为 null 时先建一个。 */
    public void addSite(Site s) {
        if (s == null) return;
        if (sites == null) sites = new ArrayList<Site>();
        for (int i = sites.size() - 1; i >= 0; i--) {
            Site old = sites.get(i);
            if (old != null && s.getKey() != null && s.getKey().equals(old.getKey())) sites.remove(i);
        }
        sites.add(s);
    }
}
