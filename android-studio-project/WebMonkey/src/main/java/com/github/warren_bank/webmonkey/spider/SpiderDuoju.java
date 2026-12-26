package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.os.Environment;

import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 多聚短剧原生源（完整版）：宿主自起插件 Go 后端（127.0.0.1:2593），
 * 按原网页 JS 同款接口接全四平台，内容功能与原网页一致：
 *  红果 推荐/榜单(内容类型+榜名)/漫剧/真人剧/筛选(体裁/主题/设定/背景/
 *       画风/排序/受众/时间/状态多条件组合)/搜索/详情全字段/五档清晰度/
 *       预热/演职员
 *  人人 精选首页分区 + 全部分类/搜索/详情/画质 AI4K/HD/SD 线路
 *  剧场 /api/theatre/platforms 运行时平台清单，逐平台分类/搜索/详情/多线路
 *  抖音 推荐 feed + 全部分类，单视频详情，作者/评论写入简介
 * 界面走 lzweb 影视壳（分类/筛选/详情/选集/上下滑切集/预取），Media3 播放。
 */
public class SpiderDuoju extends Spider {
    private static final String BASE = "http://127.0.0.1:2593";
    private Context ctx;
    private volatile boolean backendReady = false;
    private static final Map<String, JSONObject> DY_CACHE =
            new ConcurrentHashMap<String, JSONObject>();
    // 红果当前剧集表（详情时存），playerContent 据此预热下一集。
    private static final java.util.List<String> HG_EPS =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());

    private void prewarmHg(final String ep, final String def, final String why) {
        new Thread(new Runnable() {
            @Override public void run() {
                long t0 = System.currentTimeMillis();
                try {
                    get("/api/hongguo/prewarm?episode=" + enc(ep)
                            + "&definition=" + enc(def), 15000);
                    SpiderLog.log("duoju-native prewarm why=" + why + " ep=" + ep
                            + " def=" + def + " ms="
                            + (System.currentTimeMillis() - t0));
                } catch (Exception e) {
                    SpiderLog.log("duoju-native prewarm fail why=" + why
                            + " ep=" + ep + " err=" + e);
                }
            }
        }).start();
    }

    @Override
    public void init(Context context, String extend) {
        ctx = context == null ? null : context.getApplicationContext();
    }

    private String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (Exception e) { return s == null ? "" : s; }
    }

    private String get(String path, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + path).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("User-Agent", "lzweb-duoju");
        InputStream in = c.getInputStream();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[8192];
        int n;
        while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
        r.close();
        SpiderLog.log("duoju-native GET " + path + " len=" + sb.length());
        return sb.toString();
    }

    private JSONObject getJson(String path) throws Exception {
        ensureBackend();
        return new JSONObject(get(path, 20000));
    }

    private synchronized void ensureBackend() {
        if (backendReady) return;
        try {
            get("/api/hongguo/categories", 1500);
            backendReady = true;
            return;
        } catch (Exception ignored) {}
        try {
            File dl = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
            File[] dirs = new File[]{new File(dl, "lz/plugins"), dl};
            File vpm = null;
            for (File dir : dirs) {
                File[] fs = dir.listFiles();
                if (fs == null) continue;
                for (File f : fs) {
                    if (f.getName().toLowerCase().contains("duoju")
                            || f.getName().contains("多聚短剧")) { vpm = f; break; }
                }
                if (vpm != null) break;
            }
            if (vpm == null || ctx == null) {
                SpiderLog.log("duoju-native backend vpm not found");
                return;
            }
            File dir = new File(ctx.getFilesDir(), "duoju-backend");
            dir.mkdirs();
            File so = new File(dir, "libduojudrama.so");
            ZipFile zip = new ZipFile(vpm);
            ZipEntry e = zip.getEntry("lib/arm64-v8a/libduojudrama.so");
            if (e != null && (!so.exists() || so.length() != e.getSize())) {
                InputStream in = zip.getInputStream(e);
                FileOutputStream out = new FileOutputStream(so);
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.close(); in.close();
            }
            zip.close();
            so.setExecutable(true, false);
            new ProcessBuilder("/system/bin/linker64", so.getAbsolutePath())
                    .directory(dir).redirectErrorStream(true).start();
            SpiderLog.log("duoju-native backend started");
            for (int i = 0; i < 40; i++) {
                Thread.sleep(500);
                try {
                    get("/api/hongguo/categories", 1500);
                    backendReady = true;
                    return;
                } catch (Exception ignored) {}
            }
        } catch (Throwable e) {
            SpiderLog.log("duoju-native backend fail " + e);
        }
    }

    private JSONObject cls(String tid, String name) throws Exception {
        return new JSONObject().put("type_id", tid).put("type_name", name);
    }

    private JSONObject vod(String id, String name, String pic, String remarks)
            throws Exception {
        return new JSONObject().put("vod_id", id).put("vod_name", name)
                .put("vod_pic", absPic(pic)).put("vod_remarks", remarks);
    }

    /** 海报相对路径（/api/proxy?url=...）拼本地后端前缀，
     * 否则 PosterLoader 报 no protocol 没图片。 */
    private String absPic(String pic) {
        if (pic == null || pic.length() == 0) return "";
        if (pic.startsWith("http://") || pic.startsWith("https://")) return pic;
        if (pic.startsWith("//")) return "https:" + pic;
        if (pic.startsWith("/")) return "http://127.0.0.1:2593" + pic;
        return "http://127.0.0.1:2593/" + pic;
    }

    private String firstStr(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v.length() > 0) return v;
        }
        return "";
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        JSONArray cls = new JSONArray();
        JSONObject filters = new JSONObject();
        // 红果（原剧场结构：推荐/榜单/漫剧/真人剧/筛选）
        String[] hgCats = {"推荐", "榜单", "漫剧", "真人剧", "筛选"};
        for (String c : hgCats) cls.put(cls("hg:" + c, "红果·" + c));
        // 榜单筛选：内容类型（榜名由后端 contents 决定，空=默认榜）
        JSONArray rankFilters = new JSONArray();
        rankFilters.put(filterRow("内容", "content", new String[][]{
                {"全部", "all"}, {"真人剧", "human"}, {"漫剧", "comic_series_rank"},
                {"AI剧", "ai_playlet"}, {"系列剧", "series_album"}}));
        filters.put("hg:榜单", rankFilters);
        // 红果筛选面板：/api/hongguo/categories panels[{genre,rows[{key,name,options}]}]
        try {
            JSONObject fd = getJson("/api/hongguo/categories");
            JSONArray panels = fd.optJSONArray("panels");
            JSONArray rows = new JSONArray();
            rows.put(filterRow("体裁", "genre", new String[][]{
                    {"真人剧", "short_play"}, {"漫剧", "comic_series"},
                    {"AI剧", "ai_series"}}));
            if (panels != null) {
                // 合并所有体裁面板的行（同 key 取并集选项）
                Map<String, JSONObject> byKey = new HashMap<String, JSONObject>();
                Map<String, JSONArray> valsByKey = new HashMap<String, JSONArray>();
                for (int i = 0; i < panels.length(); i++) {
                    JSONObject p = panels.optJSONObject(i);
                    if (p == null) continue;
                    JSONArray prs = p.optJSONArray("rows");
                    if (prs == null) continue;
                    for (int j = 0; j < prs.length(); j++) {
                        JSONObject r = prs.optJSONObject(j);
                        if (r == null) continue;
                        String key = r.optString("key");
                        if (key.length() == 0 || "genre".equals(key)) continue;
                        JSONArray opts = r.optJSONArray("options");
                        if (opts == null || opts.length() == 0) continue;
                        JSONObject row = byKey.get(key);
                        JSONArray vals = valsByKey.get(key);
                        if (row == null) {
                            row = new JSONObject().put("name",
                                    firstStr(r, "name", "key")).put("key", key);
                            vals = new JSONArray();
                            vals.put(new JSONObject().put("n", "全部").put("v", ""));
                            byKey.put(key, row);
                            valsByKey.put(key, vals);
                            row.put("value", vals);
                            rows.put(row);
                        }
                        for (int k = 0; k < opts.length(); k++) {
                            JSONObject o = opts.optJSONObject(k);
                            if (o == null) continue;
                            String v = firstStr(o, "value", "v", "id");
                            String nm = firstStr(o, "name", "n", "label");
                            if (v.length() == 0 || nm.length() == 0) continue;
                            boolean dup = false;
                            for (int x = 0; x < vals.length(); x++) {
                                if (v.equals(vals.optJSONObject(x).optString("v"))) {
                                    dup = true; break;
                                }
                            }
                            if (!dup) vals.put(new JSONObject()
                                    .put("n", nm).put("v", v));
                        }
                    }
                }
            }
            filters.put("hg:筛选", rows);
            SpiderLog.log("duoju-native filter rows=" + rows.length());
        } catch (Exception e) {
            SpiderLog.log("duoju-native categories fail " + e);
        }
        // 人人：精选 + 后端分类
        cls.put(cls("rr:__home", "人人·精选"));
        try {
            JSONObject d = getJson("/api/cinema/home?source=renren");
            JSONArray cats = d.optJSONArray("categories");
            if (cats != null) {
                for (int i = 0; i < cats.length(); i++) {
                    JSONObject c = cats.optJSONObject(i);
                    if (c == null) continue;
                    String id = firstStr(c, "id", "category", "name");
                    String nm = firstStr(c, "name", "title");
                    if (id.length() == 0 || nm.length() == 0) continue;
                    if ("精选".equals(nm) || "首页".equals(nm)) continue;
                    cls.put(cls("rr:" + id, "人人·" + nm));
                }
            }
        } catch (Exception e) {
            SpiderLog.log("duoju-native renren cats fail " + e);
        }
        // 剧场：运行时平台清单（红果/人人已单列，其余平台逐个成类）
        try {
            JSONObject d = getJson("/api/theatre/platforms");
            JSONArray plats = d.optJSONArray("platforms");
            if (plats != null) {
                for (int i = 0; i < plats.length(); i++) {
                    JSONObject p = plats.optJSONObject(i);
                    if (p == null) continue;
                    String key = p.optString("key");
                    String nm = firstStr(p, "name", "key");
                    if (key.length() == 0) continue;
                    if ("hongguo".equals(key) || "renren".equals(key)) continue;
                    cls.put(cls("th:" + key, "剧场·" + nm));
                }
            }
            SpiderLog.log("duoju-native theatre platforms="
                    + (plats == null ? 0 : plats.length()));
        } catch (Exception e) {
            SpiderLog.log("duoju-native theatre platforms fail " + e);
        }
        // 抖音：推荐 + 全部分类（后端清单优先，失败用原网页 fallback）
        String[] dyCats = {"推荐", "精选", "游戏", "影视", "美食", "音乐",
                "二次元", "知识", "小剧场", "生活vlog", "体育", "旅行",
                "汽车", "美妆穿搭", "动物", "亲子", "三农", "公开课"};
        try {
            JSONObject d = getJson("/api/douyin/categories");
            JSONArray cats = d.optJSONArray("categories");
            if (cats != null && cats.length() >= 8) {
                java.util.List<String> names = new java.util.ArrayList<String>();
                names.add("推荐");
                for (int i = 0; i < cats.length(); i++) {
                    JSONObject c = cats.optJSONObject(i);
                    String nm = c == null ? "" : c.optString("name");
                    if ("全部".equals(nm)) nm = "精选";
                    if (nm.length() > 0 && !names.contains(nm)) names.add(nm);
                }
                dyCats = names.toArray(new String[0]);
            }
        } catch (Exception e) {
            SpiderLog.log("duoju-native douyin cats fail " + e);
        }
        for (String c : dyCats) cls.put(cls("dy:" + c, "抖音·" + c));
        return new JSONObject().put("class", cls).put("filters", filters).toString();
    }

    private JSONObject filterRow(String name, String key, String[][] vals)
            throws Exception {
        JSONArray arr = new JSONArray();
        for (String[] v : vals) arr.put(new JSONObject().put("n", v[0]).put("v", v[1]));
        return new JSONObject().put("name", name).put("key", key).put("value", arr);
    }

    @Override
    public String homeVideoContent() throws Exception {
        return categoryContent("hg:推荐", "1", false, new HashMap<String, String>());
    }

    private JSONArray hgItems(JSONArray items) throws Exception {
        JSONArray list = new JSONArray();
        if (items == null) return list;
        for (int j = 0; j < items.length(); j++) {
            JSONObject it = items.optJSONObject(j);
            if (it == null || it.optString("id").length() == 0) continue;
            String remarks = firstStr(it, "remarks", "remark", "subtitle", "badge");
            if (it.optInt("episode_count") > 0 && remarks.length() == 0)
                remarks = "全" + it.optInt("episode_count") + "集";
            list.put(vod("hg:" + it.optString("id"),
                    firstStr(it, "title", "name"),
                    firstStr(it, "cover", "cover_url", "pic"), remarks));
        }
        return list;
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter,
            HashMap<String, String> extend) throws Exception {
        int page = 1;
        try { page = Math.max(1, Integer.parseInt(pg)); } catch (Exception ignored) {}
        if (extend == null) extend = new HashMap<String, String>();
        JSONArray list = new JSONArray();
        boolean hasMore = true;
        SpiderLog.log("duoju-native category tid=" + tid + " page=" + page
                + " extend=" + extend);
        if (tid.startsWith("hg:")) {
            String cat = tid.substring(3);
            JSONObject d;
            if ("筛选".equals(cat)) {
                String genre = extend.containsKey("genre")
                        && extend.get("genre").length() > 0
                        ? extend.get("genre") : "short_play";
                StringBuilder u = new StringBuilder("/web/api/filter?genre=")
                        .append(enc(genre)).append("&page=").append(page);
                java.util.List<String> keys =
                        new java.util.ArrayList<String>(extend.keySet());
                java.util.Collections.sort(keys);
                for (String k : keys) {
                    if ("genre".equals(k)) continue;
                    String v = extend.get(k);
                    if (v == null || v.length() == 0) continue;
                    u.append("&s=").append(enc(k + ":" + v));
                }
                d = getJson(u.toString());
            } else if ("榜单".equals(cat)) {
                String content = extend.containsKey("content")
                        && extend.get("content").length() > 0
                        ? extend.get("content") : "all";
                String board = extend.containsKey("board")
                        ? extend.get("board") : "";
                d = getJson("/web/api/list?plat=hongguo&cat=" + enc("榜单")
                        + "&content=" + enc(content) + "&board=" + enc(board)
                        + "&page=" + page);
            } else {
                d = getJson("/web/api/list?plat=hongguo&cat=" + enc(cat)
                        + "&page=" + page);
            }
            JSONObject data = d.optJSONObject("data");
            JSONArray items = data == null ? d.optJSONArray("list")
                    : data.optJSONArray("list");
            list = hgItems(items);
            hasMore = data != null && data.optBoolean("has_more");
            if (data != null && data.has("contents"))
                SpiderLog.log("duoju-native rank contents=" + data.opt("contents"));
        } else if (tid.startsWith("rr:")) {
            String cat = tid.substring(3);
            if ("__home".equals(cat)) {
                JSONObject d = getJson("/api/cinema/home?source=renren");
                JSONArray hero = d.optJSONArray("hero");
                if (hero != null) for (int j = 0; j < hero.length(); j++) {
                    JSONObject it = hero.optJSONObject(j);
                    if (it != null) list.put(vod("rr:" + it.optString("id"),
                            firstStr(it, "title", "name"),
                            firstStr(it, "cover", "pic"), ""));
                }
                JSONArray sections = d.optJSONArray("sections");
                if (sections != null) for (int i = 0; i < sections.length(); i++) {
                    JSONObject sec = sections.optJSONObject(i);
                    JSONArray items = sec == null ? null : sec.optJSONArray("items");
                    if (items == null) continue;
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject it = items.optJSONObject(j);
                        if (it == null) continue;
                        list.put(vod("rr:" + it.optString("id"),
                                firstStr(it, "title", "name"),
                                firstStr(it, "cover", "pic"),
                                firstStr(it, "remarks", "subtitle")));
                    }
                }
                hasMore = false;
            } else {
                JSONObject d = getJson("/api/cinema/list?source=renren&category="
                        + enc(cat) + "&page=" + page);
                JSONArray items = d.optJSONArray("items");
                if (items == null) items = d.optJSONArray("list");
                if (items != null) for (int j = 0; j < items.length(); j++) {
                    JSONObject it = items.optJSONObject(j);
                    if (it == null) continue;
                    list.put(vod("rr:" + it.optString("id"),
                            firstStr(it, "title", "name"),
                            firstStr(it, "cover", "pic"),
                            firstStr(it, "remarks", "subtitle")));
                }
                hasMore = d.optBoolean("hasMore", d.optBoolean("has_more", true));
            }
        } else if (tid.startsWith("th:")) {
            String platform = tid.substring(3);
            String cat = extend.containsKey("cat") ? extend.get("cat") : "";
            JSONObject d = getJson("/api/theatre/home?platform=" + enc(platform)
                    + "&cat=" + enc(cat) + "&page=" + page);
            JSONArray items = d.optJSONArray("items");
            if (items != null) for (int j = 0; j < items.length(); j++) {
                JSONObject it = items.optJSONObject(j);
                if (it == null) continue;
                list.put(vod("th:" + platform + ":" + it.optString("id"),
                        firstStr(it, "title", "name"),
                        firstStr(it, "cover", "pic", "cover_url"),
                        firstStr(it, "remarks", "subtitle", "badge")));
            }
            hasMore = d.optBoolean("hasMore", d.optBoolean("has_more", true));
            JSONArray cats = d.optJSONArray("cats");
            SpiderLog.log("duoju-native theatre " + platform + " cats=" + cats);
        } else if (tid.startsWith("dy:")) {
            String cat = tid.substring(3);
            JSONObject d;
            if ("推荐".equals(cat)) {
                d = getJson("/api/douyin/feed");
            } else {
                String name = "精选".equals(cat) ? "全部" : cat;
                d = getJson("/api/douyin/category?name=" + enc(name)
                        + "&cursor=" + (page - 1));
            }
            JSONArray items = d.optJSONArray("items");
            if (items != null) for (int j = 0; j < items.length(); j++) {
                JSONObject it = items.optJSONObject(j);
                if (it == null || it.optString("play_url").length() == 0) continue;
                String id = firstStr(it, "id", "aweme_id");
                if (id.length() == 0) id = String.valueOf(it.optString("play_url").hashCode());
                DY_CACHE.put(id, it);
                list.put(vod("dy:" + id,
                        firstStr(it, "title", "desc", "name"),
                        firstStr(it, "cover", "cover_url", "pic"),
                        firstStr(it, "author", "author_name")));
            }
            hasMore = true;
        }
        return new JSONObject().put("list", list).put("page", page)
                .put("pagecount", hasMore ? page + 1 : page)
                .put("limit", 24).put("total", 9999).toString();
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        String raw = ids == null || ids.isEmpty() ? "" : String.valueOf(ids.get(0));
        JSONObject vod = new JSONObject();
        SpiderLog.log("duoju-native detail " + raw);
        if (raw.startsWith("rr:")) {
            String id = raw.substring(3);
            JSONObject d = getJson("/api/cinema/detail?source=renren&id=" + enc(id));
            vod.put("vod_id", raw).put("vod_name", firstStr(d, "title", "name"))
                    .put("vod_pic", absPic(firstStr(d, "cover", "pic")))
                    .put("vod_content", firstStr(d, "description", "intro"))
                    .put("vod_remarks", firstStr(d, "remarks", "subtitle"))
                    .put("vod_actor", firstStr(d, "cast", "actor", "actors"))
                    .put("vod_director", firstStr(d, "director", "directors"))
                    .put("vod_year", firstStr(d, "year"))
                    .put("type_name", firstStr(d, "category", "type"));
            JSONArray arr = d.optJSONArray("episodes");
            String[] qualities = {"AI4K", "HD", "SD"};
            String[] qNames = {"人人AI4K", "人人高清", "人人标清"};
            StringBuilder froms = new StringBuilder();
            StringBuilder urls = new StringBuilder();
            for (int q = 0; q < qualities.length; q++) {
                StringBuilder eps = new StringBuilder();
                if (arr != null) for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null) continue;
                    String playId = e.has("playId") && !e.isNull("playId")
                            ? e.optString("playId")
                            : (e.has("sid") && !e.isNull("sid")
                                    ? e.optString("sid") : String.valueOf(i + 1));
                    if (eps.length() > 0) eps.append('#');
                    eps.append("第").append(i + 1).append("集$rr|")
                            .append(id).append('|').append(playId)
                            .append('|').append(qualities[q]);
                }
                if (froms.length() > 0) { froms.append("$$$"); urls.append("$$$"); }
                froms.append(qNames[q]);
                urls.append(eps);
            }
            vod.put("vod_play_from", froms.toString());
            vod.put("vod_play_url", urls.toString());
            // 详情打开即预热前3集（默认720p），点播/滑下一集直接起播，
            // 照原网页提前预热的时机。
            synchronized (HG_EPS) {
                HG_EPS.clear();
                if (arr != null) for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e != null && e.optString("id").length() > 0) {
                        HG_EPS.add(e.optString("id"));
                    }
                }
                for (int i = 0; i < Math.min(3, HG_EPS.size()); i++) {
                    prewarmHg(HG_EPS.get(i), "720p", "detail");
                }
            }
        } else if (raw.startsWith("th:")) {
            String rest = raw.substring(3);
            int sep = rest.indexOf(':');
            String platform = sep > 0 ? rest.substring(0, sep) : "";
            String id = sep > 0 ? rest.substring(sep + 1) : rest;
            JSONObject d = getJson("/api/theatre/detail?platform=" + enc(platform)
                    + "&id=" + enc(id));
            JSONObject det = d.optJSONObject("detail");
            if (det == null) det = d;
            vod.put("vod_id", raw).put("vod_name", firstStr(det, "title", "name"))
                    .put("vod_pic", absPic(firstStr(det, "cover", "pic", "cover_url")))
                    .put("vod_content", firstStr(det, "description", "intro"))
                    .put("vod_remarks", firstStr(det, "remarks", "subtitle"))
                    .put("vod_actor", firstStr(det, "cast", "actor"))
                    .put("vod_year", firstStr(det, "year"));
            JSONArray arr = det.optJSONArray("episodes");
            if (arr == null) arr = d.optJSONArray("episodes");
            StringBuilder froms = new StringBuilder();
            StringBuilder urls = new StringBuilder();
            for (int line = 0; line < 3; line++) {
                StringBuilder eps = new StringBuilder();
                if (arr != null) for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null) continue;
                    String playId = e.has("playId") && !e.isNull("playId")
                            ? e.optString("playId") : String.valueOf(i + 1);
                    if (eps.length() > 0) eps.append('#');
                    eps.append("第").append(i + 1).append("集$th|")
                            .append(platform).append('|').append(id)
                            .append('|').append(playId).append('|').append(line);
                }
                if (froms.length() > 0) { froms.append("$$$"); urls.append("$$$"); }
                froms.append("线路").append(line + 1);
                urls.append(eps);
            }
            vod.put("vod_play_from", froms.toString());
            vod.put("vod_play_url", urls.toString());
        } else if (raw.startsWith("dy:")) {
            String id = raw.substring(3);
            JSONObject it = DY_CACHE.get(id);
            String title = it == null ? id : firstStr(it, "title", "desc", "name");
            StringBuilder content = new StringBuilder();
            if (it != null) {
                content.append(firstStr(it, "desc", "title"));
                String author = firstStr(it, "author", "author_name");
                if (author.length() > 0) content.append("\n作者：").append(author);
            }
            // 作者资料 + 评论（原网页抽屉功能，写入简介）
            try {
                String authorId = it == null ? ""
                        : firstStr(it, "author_id", "authorId");
                if (authorId.length() > 0) {
                    JSONObject a = getJson("/api/douyin/author?id=" + enc(authorId));
                    JSONObject u = a.optJSONObject("author_detail");
                    if (u != null) content.append("\n")
                            .append(firstStr(u, "name", "nickname"))
                            .append(" ").append(firstStr(u, "signature", "desc"));
                }
            } catch (Exception e) {
                SpiderLog.log("duoju-native dy author fail " + e);
            }
            try {
                JSONObject c = getJson("/api/douyin/comments?id=" + enc(id)
                        + "&cursor=0");
                JSONArray items = c.optJSONArray("items");
                if (items != null && items.length() > 0) {
                    content.append("\n\n评论：");
                    for (int i = 0; i < Math.min(items.length(), 20); i++) {
                        JSONObject cm = items.optJSONObject(i);
                        if (cm == null) continue;
                        content.append("\n")
                                .append(firstStr(cm, "author", "nickname", "user"))
                                .append("：")
                                .append(firstStr(cm, "text", "content", "comment"));
                    }
                }
            } catch (Exception e) {
                SpiderLog.log("duoju-native dy comments fail " + e);
            }
            vod.put("vod_id", raw).put("vod_name", title)
                    .put("vod_pic", absPic(it == null ? ""
                            : firstStr(it, "cover", "cover_url", "pic")))
                    .put("vod_content", content.toString())
                    .put("vod_play_from", "抖音")
                    .put("vod_play_url", "播放$dy|" + id);
        } else {
            String id = raw.startsWith("hg:") ? raw.substring(3) : raw;
            JSONObject d = getJson("/api/hongguo/series?id=" + enc(id));
            String cast = "";
            JSONArray castArr = d.optJSONArray("cast");
            if (castArr != null) {
                StringBuilder cb = new StringBuilder();
                for (int i = 0; i < castArr.length(); i++) {
                    JSONObject c = castArr.optJSONObject(i);
                    String nm = c == null ? castArr.optString(i)
                            : firstStr(c, "name", "actor", "role");
                    if (nm.length() == 0) continue;
                    if (cb.length() > 0) cb.append(", ");
                    cb.append(nm);
                }
                cast = cb.toString();
            } else {
                cast = firstStr(d, "cast", "actor");
            }
            vod.put("vod_id", raw).put("vod_name", firstStr(d, "title", "name"))
                    .put("vod_pic", absPic(firstStr(d, "cover_url", "cover")))
                    .put("vod_content", firstStr(d, "description", "intro"))
                    .put("vod_remarks", d.optInt("episode_count") > 0
                            ? "全" + d.optInt("episode_count") + "集"
                            : firstStr(d, "status", "remarks"))
                    .put("vod_actor", cast)
                    .put("vod_director", firstStr(d, "producer", "director"))
                    .put("type_name", firstStr(d, "category", "type"));
            JSONArray arr = d.optJSONArray("episodes");
            String[] defs = {"720p", "1080p", "540p", "480p", "360p"};
            StringBuilder froms = new StringBuilder();
            StringBuilder urls = new StringBuilder();
            for (String def : defs) {
                StringBuilder eps = new StringBuilder();
                if (arr != null) for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null || e.optString("id").length() == 0) continue;
                    int num = e.optInt("number", i + 1);
                    if (eps.length() > 0) eps.append('#');
                    eps.append("第").append(num).append("集$hg|")
                            .append(e.optString("id")).append('|').append(def);
                }
                if (froms.length() > 0) { froms.append("$$$"); urls.append("$$$"); }
                froms.append("红果").append(def.toUpperCase());
                urls.append(eps);
            }
            vod.put("vod_play_from", froms.toString());
            vod.put("vod_play_url", urls.toString());
        }
        return new JSONObject().put("list", new JSONArray().put(vod)).toString();
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        int page = 1;
        try { page = Math.max(1, Integer.parseInt(pg)); } catch (Exception ignored) {}
        JSONArray list = new JSONArray();
        try {
            JSONObject d = getJson("/web/api/search?wd=" + enc(key) + "&page=" + page);
            JSONObject data = d.optJSONObject("data");
            JSONArray items = data == null ? d.optJSONArray("list")
                    : data.optJSONArray("list");
            JSONArray hg = hgItems(items);
            for (int i = 0; i < hg.length(); i++) list.put(hg.optJSONObject(i));
        } catch (Exception e) {
            SpiderLog.log("duoju-native search hg fail " + e);
            try {
                JSONObject d = getJson("/api/hongguo/search?q=" + enc(key));
                JSONArray hg = hgItems(d.optJSONArray("items"));
                for (int i = 0; i < hg.length(); i++) list.put(hg.optJSONObject(i));
            } catch (Exception ignored) {}
        }
        try {
            JSONObject d = getJson("/api/cinema/search?source=renren&q=" + enc(key));
            JSONArray items = d.optJSONArray("items");
            if (items != null) for (int j = 0; j < items.length(); j++) {
                JSONObject it = items.optJSONObject(j);
                if (it != null) list.put(vod("rr:" + it.optString("id"),
                        firstStr(it, "title", "name"),
                        firstStr(it, "cover", "pic"), ""));
            }
        } catch (Exception ignored) {}
        try {
            JSONObject d = getJson("/api/theatre/platforms");
            JSONArray plats = d.optJSONArray("platforms");
            if (plats != null) for (int i = 0; i < plats.length(); i++) {
                JSONObject p = plats.optJSONObject(i);
                if (p == null) continue;
                String platform = p.optString("key");
                if (platform.length() == 0 || "hongguo".equals(platform)
                        || "renren".equals(platform)) continue;
                try {
                    JSONObject sd = getJson("/api/theatre/search?platform="
                            + enc(platform) + "&q=" + enc(key) + "&page=" + page);
                    JSONArray items = sd.optJSONArray("items");
                    if (items != null) for (int j = 0; j < items.length(); j++) {
                        JSONObject it = items.optJSONObject(j);
                        if (it != null) list.put(vod(
                                "th:" + platform + ":" + it.optString("id"),
                                firstStr(it, "title", "name"),
                                firstStr(it, "cover", "pic"),
                                firstStr(p, "name", "key")));
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return new JSONObject().put("list", list).put("page", page)
                .put("pagecount", page + 1).put("limit", 24)
                .put("total", 9999).toString();
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags)
            throws Exception {
        ensureBackend();
        String raw = id == null ? "" : id;
        String url;
        SpiderLog.log("duoju-native play flag=" + flag + " id=" + raw);
        if (raw.startsWith("rr|")) {
            String[] p = raw.split("\\|");
            url = BASE + "/api/cinema/stream/play.mp4?source=renren&id="
                    + enc(p.length > 1 ? p[1] : "") + "&ep="
                    + enc(p.length > 2 ? p[2] : "1")
                    + (p.length > 3 && p[3].length() > 0
                            ? "&quality=" + enc(p[3]) : "");
        } else if (raw.startsWith("th|")) {
            String[] p = raw.split("\\|");
            url = BASE + "/api/theatre/stream/play.mp4?platform="
                    + enc(p.length > 1 ? p[1] : "") + "&series="
                    + enc(p.length > 2 ? p[2] : "") + "&id="
                    + enc(p.length > 3 ? p[3] : "1") + "&line="
                    + enc(p.length > 4 ? p[4] : "0");
        } else if (raw.startsWith("dy|")) {
            JSONObject it = DY_CACHE.get(raw.substring(3));
            url = it == null ? "" : it.optString("play_url");
        } else {
            String[] p = raw.split("\\|");
            String ep = p.length > 1 ? p[1] : raw;
            String def = p.length > 2 && p[2].length() > 0 ? p[2] : "720p";
            url = BASE + "/api/hongguo/stream?episode=" + enc(ep)
                    + "&definition=" + enc(def) + "&f=.mp4";
            // 起播即预热本集+下2集（原网页提前量），切集时后端已解析缓存。
            prewarmHg(ep, def, "play-current");
            synchronized (HG_EPS) {
                int idx = HG_EPS.indexOf(ep);
                if (idx >= 0) {
                    for (int i = idx + 1; i < Math.min(idx + 3, HG_EPS.size()); i++) {
                        prewarmHg(HG_EPS.get(i), def, "play-next");
                    }
                }
            }
        }
        return new JSONObject().put("parse", 0).put("playUrl", "")
                .put("url", url).put("header", new JSONObject()).toString();
    }
}
