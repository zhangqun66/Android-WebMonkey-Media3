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
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 多聚短剧原生源：宿主自起插件 Go 后端（127.0.0.1:2593），
 * 直接调页面脚本同款本地接口拿分类/详情/全量集数/播放地址，
 * 进 lzweb Media3 播放页（选集、上下滑切集、下一集预取都在壳内）。
 * 接口来自插件内嵌网页脚本静态提取：
 *  红果 /web/api/list?plat=hongguo&cat=榜单、/api/hongguo/series?id=、
 *       /api/hongguo/stream?episode=&definition=、/api/hongguo/prewarm
 *  人人 /api/cinema/home|list|search|detail|stream/play.mp4?source=renren
 */
public class SpiderDuoju extends Spider {
    private static final String BASE = "http://127.0.0.1:2593";
    private Context ctx;
    private volatile boolean backendReady = false;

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
        return sb.toString();
    }

    private JSONObject getJson(String path) throws Exception {
        ensureBackend();
        return new JSONObject(get(path, 20000));
    }

    /** 后端没起就从插件包提取 .so 用 linker64 拉起（同 host38 做法）。 */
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

    @Override
    public String homeContent(boolean filter) throws Exception {
        JSONArray cls = new JSONArray();
        cls.put(new JSONObject().put("type_id", "hg-rank").put("type_name", "红果榜单"));
        cls.put(new JSONObject().put("type_id", "rr-home").put("type_name", "人人短剧"));
        return new JSONObject().put("class", cls).toString();
    }

    private JSONObject vod(String id, String name, String pic, String remarks) throws Exception {
        return new JSONObject().put("vod_id", id).put("vod_name", name)
                .put("vod_pic", pic).put("vod_remarks", remarks);
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter,
            HashMap<String, String> extend) throws Exception {
        int page = 1;
        try { page = Math.max(1, Integer.parseInt(pg)); } catch (Exception ignored) {}
        JSONArray list = new JSONArray();
        if ("rr-home".equals(tid)) {
            JSONObject d = getJson("/api/cinema/home?source=renren");
            JSONArray sections = d.optJSONArray("sections");
            if (sections != null) {
                for (int i = 0; i < sections.length(); i++) {
                    JSONArray items = sections.optJSONObject(i) == null ? null
                            : sections.optJSONObject(i).optJSONArray("items");
                    if (items == null) continue;
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject it = items.optJSONObject(j);
                        if (it == null) continue;
                        list.put(vod("rr:" + it.optString("id"),
                                it.optString("title"), it.optString("cover"),
                                it.optString("remarks")));
                    }
                }
            }
            JSONArray hero = d.optJSONArray("hero");
            if (hero != null) {
                for (int j = 0; j < hero.length(); j++) {
                    JSONObject it = hero.optJSONObject(j);
                    if (it != null) list.put(vod("rr:" + it.optString("id"),
                            it.optString("title"), it.optString("cover"), ""));
                }
            }
        } else {
            JSONObject d = getJson("/web/api/list?plat=hongguo&cat="
                    + enc("榜单") + "&content=all&page=" + page);
            JSONObject data = d.optJSONObject("data");
            JSONArray items = data == null ? d.optJSONArray("list")
                    : data.optJSONArray("list");
            if (items != null) {
                for (int j = 0; j < items.length(); j++) {
                    JSONObject it = items.optJSONObject(j);
                    if (it == null) continue;
                    list.put(vod("hg:" + it.optString("id"),
                            it.optString("title"), it.optString("cover"),
                            it.optString("remarks")));
                }
            }
        }
        return new JSONObject().put("list", list).put("page", page)
                .put("pagecount", page + 1).put("limit", 24)
                .put("total", 9999).toString();
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        String raw = ids == null || ids.isEmpty() ? "" : String.valueOf(ids.get(0));
        boolean rr = raw.startsWith("rr:");
        String id = raw.contains(":") ? raw.substring(raw.indexOf(':') + 1) : raw;
        JSONObject vod = new JSONObject();
        StringBuilder eps = new StringBuilder();
        if (rr) {
            JSONObject d = getJson("/api/cinema/detail?source=renren&id=" + enc(id));
            vod.put("vod_id", raw).put("vod_name", d.optString("title"))
                    .put("vod_pic", d.optString("cover"))
                    .put("vod_content", d.optString("description"))
                    .put("vod_remarks", d.optString("remarks"));
            JSONArray arr = d.optJSONArray("episodes");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null) continue;
                    String playId = e.has("playId") && !e.isNull("playId")
                            ? e.optString("playId") : String.valueOf(i + 1);
                    if (eps.length() > 0) eps.append('#');
                    eps.append("第").append(i + 1).append("集$rr|")
                            .append(id).append('|').append(playId);
                }
            }
            vod.put("vod_play_from", "人人");
        } else {
            JSONObject d = getJson("/api/hongguo/series?id=" + enc(id));
            vod.put("vod_id", raw).put("vod_name", d.optString("title"))
                    .put("vod_pic", d.optString("cover_url"))
                    .put("vod_content", d.optString("description"))
                    .put("vod_remarks", d.optInt("episode_count") > 0
                            ? "全" + d.optInt("episode_count") + "集" : "");
            JSONArray arr = d.optJSONArray("episodes");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null || e.optString("id").length() == 0) continue;
                    int num = e.optInt("number", i + 1);
                    if (eps.length() > 0) eps.append('#');
                    eps.append("第").append(num).append("集$hg|")
                            .append(e.optString("id"));
                }
            }
            vod.put("vod_play_from", "红果");
        }
        vod.put("vod_play_url", eps.toString());
        return new JSONObject().put("list", new JSONArray().put(vod)).toString();
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        JSONArray list = new JSONArray();
        try {
            JSONObject d = getJson("/api/hongguo/search?q=" + enc(key));
            JSONArray items = d.optJSONArray("items");
            if (items != null) {
                for (int j = 0; j < items.length(); j++) {
                    JSONObject it = items.optJSONObject(j);
                    if (it != null) list.put(vod("hg:" + it.optString("id"),
                            it.optString("title"), it.optString("cover"), ""));
                }
            }
        } catch (Exception ignored) {}
        try {
            JSONObject d = getJson("/api/cinema/search?source=renren&q=" + enc(key));
            JSONArray items = d.optJSONArray("items");
            if (items != null) {
                for (int j = 0; j < items.length(); j++) {
                    JSONObject it = items.optJSONObject(j);
                    if (it != null) list.put(vod("rr:" + it.optString("id"),
                            it.optString("title"), it.optString("cover"), ""));
                }
            }
        } catch (Exception ignored) {}
        return new JSONObject().put("list", list).put("page", 1)
                .put("pagecount", 1).put("limit", 24).put("total", list.length()).toString();
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags)
            throws Exception {
        ensureBackend();
        String raw = id == null ? "" : id;
        String url;
        if (raw.startsWith("rr|")) {
            String[] p = raw.split("\\|");
            url = BASE + "/api/cinema/stream/play.mp4?source=renren&id="
                    + enc(p.length > 1 ? p[1] : "") + "&ep="
                    + enc(p.length > 2 ? p[2] : "1");
        } else {
            String ep = raw.startsWith("hg|") ? raw.substring(3) : raw;
            url = BASE + "/api/hongguo/stream?episode=" + enc(ep)
                    + "&definition=720p&f=.mp4";
            // 预热当前集（后端解析+首块入缓存），滑动下一集时壳内预取再调本方法
            final String prewarm = "/api/hongguo/prewarm?episode=" + enc(ep)
                    + "&definition=720p";
            new Thread(new Runnable() {
                @Override public void run() {
                    try { get(prewarm, 10000); } catch (Exception ignored) {}
                }
            }).start();
        }
        return new JSONObject().put("parse", 0).put("playUrl", "")
                .put("url", url).put("header", new JSONObject()).toString();
    }
}
