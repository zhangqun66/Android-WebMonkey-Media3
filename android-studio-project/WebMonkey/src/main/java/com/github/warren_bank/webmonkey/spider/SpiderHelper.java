package com.github.warren_bank.webmonkey.spider;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SpiderHelper：第 5 期原生界面的共享小帮手。
 *
 * 只做三件事，不碰 spider 层本身：
 * 1. 取 SiteApi（和 SpiderBridge.api() 同一套逻辑：优先用 SpiderRuntime 在 App 启动时
 *    建好的那份，等不上才自己建一份）——必须在后台线程调，里面会睡几秒等 verify；
 * 2. 解析 spider 返回的 JSON（字段名、切分规则和 WebView 版 index.html 一模一样）；
 * 3. 放几个简单的数据 bean（Vod / Source / Episode / Category / Filter），
 *    都实现 Serializable，方便用 Intent 在几个 Activity 之间传。
 */
public class SpiderHelper {

    private static final String TAG = SpiderHelper.class.getSimpleName();

    private static SiteApi sharedApi;

    /** 和 SpiderBridge.api() 同一套逻辑。只能在后台线程调（会等 verify，最多睡 5 秒）。 */
    public static synchronized SiteApi getApi(Context context) {
        if (sharedApi != null) return sharedApi;
        sharedApi = SpiderRuntime.getApi();
        if (sharedApi != null) return sharedApi;
        SpiderLog.log("native getApi: waiting for SpiderRuntime api (verify not finished yet)");
        for (int i = 0; i < 50 && sharedApi == null; i++) {
            try { Thread.sleep(100); } catch (InterruptedException ignored) { break; }
            sharedApi = SpiderRuntime.getApi();
        }
        if (sharedApi != null) {
            SpiderLog.log("native getApi: got shared api");
            return sharedApi;
        }
        SpiderLog.log("native getApi: shared api still null after 5s, creating own SiteApi");
        try {
            SpiderConfig config = SpiderConfig.load(context, "spider-config.json");
            SpiderSources.mergeDynamicSites(config);
            sharedApi = new SiteApi(context, config);
        } catch (Throwable e) {
            Log.e(TAG, "create SiteApi failed", e);
            SpiderLog.log("native getApi: create own SiteApi failed: " + e);
        }
        return sharedApi;
    }

    /**
     * 换线路时用：把当前共用的 SiteApi 换成一份新的。
     * 新 SiteApi 自带全新的 spider 缓存，旧站点的 spider 实例跟着旧 SiteApi 一起丢掉，
     * 不会再用旧配置的数据。首页/详情/播放页都走 getApi() 拿，所以换完立刻生效。
     */
    public static synchronized void setApi(SiteApi api) {
        sharedApi = api;
        SpiderLog.log("native setApi: " + (api == null ? "null"
                : ("sites=" + (api.getConfig() == null ? "?" : api.getConfig().getSites().size()))));
    }


    /** TVBox 跳转链接协议（FongMi Sniffer.CLICKER）：字段文本里嵌
     * [a=cr:{"id":"3546913932577658/{pg}","name":"虾小头动画馆"}/]虾小头动画馆[/a]，
     * 显示只留名字，点击以 id 为 tid、name 为标题打开分类列表
     * （id 带 /{pg} 是分类模板，如 UP 主空间稿件）。目标 JSON 字段
     * id/name 为现行形态，type_id/type_name 为兼容形态。 */
    public static class LinkSeg {
        public String text = "";
        public String typeId = "";
        public String typeName = "";
        // a=lz 扩展：action=search/category/detail/play/copy，
        // 全部在影视壳内完成，不跳浏览器。以后加动作只加这里。
        public String action = "";
        public String keyword = "";
        public String siteKey = "";
        public String vodId = "";
        public String url = "";
        public String plugin = "";
    }

    private static final Pattern VOD_LINK =
            Pattern.compile("\\[a=(cr|lz):(\\{.*?\\})/\\](.*?)\\[/a\\]");

    public static List<LinkSeg> parseLinkSegs(String s) {
        List<LinkSeg> out = new ArrayList<LinkSeg>();
        if (s == null || s.length() == 0) return out;
        Matcher m = VOD_LINK.matcher(s);
        int last = 0;
        while (m.find()) {
            if (m.start() > last) {
                LinkSeg seg = new LinkSeg();
                seg.text = s.substring(last, m.start());
                out.add(seg);
            }
            LinkSeg seg = new LinkSeg();
            seg.text = m.group(3) == null ? "" : m.group(3).trim();
            try {
                JSONObject o = new JSONObject(m.group(2));
                seg.typeId = o.optString("id", o.optString("type_id", ""));
                seg.typeName = o.optString("name", o.optString("type_name", seg.text));
                if ("lz".equals(m.group(1))) {
                    seg.action = o.optString("action", "");
                    seg.keyword = o.optString("keyword", o.optString("wd", ""));
                    seg.siteKey = o.optString("siteKey", o.optString("site", ""));
                    seg.vodId = o.optString("vodId", o.optString("vod_id", ""));
                    seg.url = o.optString("url", "");
                    seg.plugin = o.optString("plugin", o.optString("pluginId", ""));
                    if (seg.action.length() == 0 && seg.typeId.length() > 0) {
                        seg.action = "category";
                    }
                }
            } catch (Exception ignored) {}
            if (seg.text.length() > 0) out.add(seg);
            last = m.end();
        }
        if (last < s.length()) {
            LinkSeg seg = new LinkSeg();
            seg.text = s.substring(last);
            out.add(seg);
        }
        if (out.isEmpty()) {
            LinkSeg seg = new LinkSeg();
            seg.text = s;
            out.add(seg);
        }
        return out;
    }

    public static boolean hasVodLink(String s) {
        return s != null && VOD_LINK.matcher(s).find();
    }

    /** a=lz / a=cr 点击：全部在影视壳内打开，不跳浏览器。 */
    public static void handleLink(Context ctx, LinkSeg seg,
            String curSiteKey, String curSiteName) {
        if (ctx == null || seg == null) return;
        String action = seg.action == null ? "" : seg.action;
        SpiderLog.log("lz-link action=" + action + " text=" + seg.text);
        try {
            if ("search".equals(action)) {
                Intent in = new Intent(ctx, SpiderHomeActivity.class);
                in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                in.putExtra("searchKeyword",
                        seg.keyword.length() > 0 ? seg.keyword : seg.text);
                ctx.startActivity(in);
            } else if ("detail".equals(action)) {
                Intent in = new Intent(ctx, SpiderDetailActivity.class);
                in.putExtra("siteKey",
                        seg.siteKey.length() > 0 ? seg.siteKey : curSiteKey);
                in.putExtra("siteName", curSiteName);
                in.putExtra("vodId", seg.vodId.length() > 0 ? seg.vodId : seg.typeId);
                in.putExtra("vodName", seg.text);
                ctx.startActivity(in);
            } else if ("play".equals(action)) {
                Intent in = new Intent(ctx, SpiderMpvPlayerActivity.class);
                in.putExtra("siteKey",
                        seg.siteKey.length() > 0 ? seg.siteKey : curSiteKey);
                in.putExtra("siteName", curSiteName);
                in.putExtra("flag", "推送");
                in.putExtra("epUrl", seg.url.length() > 0 ? seg.url : seg.typeId);
                in.putExtra("title", seg.text);
                in.putExtra("epName", seg.text);
                ctx.startActivity(in);
            } else if ("plugin".equals(action)) {
                // 唤起插件窗体：带 plugin 就直接打开那个插件，
                // 不带就打开插件选择窗。
                Intent in = new Intent(ctx, VpmPluginActivity.class);
                if (seg.plugin.length() > 0) in.putExtra("pluginKey", seg.plugin);
                ctx.startActivity(in);
            } else if ("copy".equals(action)) {
                ClipboardManager cm = (ClipboardManager)
                        ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("lz",
                            seg.url.length() > 0 ? seg.url : seg.text));
                    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show();
                }
            } else {
                // category 或原版 a=cr：壳内打开分类列表
                Intent in = new Intent(ctx, SpiderHomeActivity.class);
                in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                in.putExtra("openTid", seg.typeId);
                in.putExtra("openTidName",
                        seg.typeName.length() > 0 ? seg.typeName : seg.text);
                ctx.startActivity(in);
            }
        } catch (Throwable e) {
            SpiderLog.log("lz-link fail " + e);
        }
    }

    /** 只留显示名（播放页信息区等不做点击的地方用）。 */
    public static String stripVodLinks(String s) {
        if (s == null) return "";
        if (!hasVodLink(s)) return s;
        StringBuilder sb = new StringBuilder();
        for (LinkSeg seg : parseLinkSegs(s)) sb.append(seg.text);
        return sb.toString();
    }

    /**
     * 第 11 期 fix11：简介去 HTML 标签。
     * 有些站的 vod_content 是整段 HTML（比如 "<p>&nbsp;一个虔诚的…</p>"），
     * 直接 setText 会把标签原样显示出来。做法：<br> / </p> / </div> / </li>
     * 先换成换行（免得两段话粘在一起），再去掉所有标签，再解常见实体
     *（&nbsp; &amp; &lt; &gt; &quot; &#39; 和数字实体 &#123; / &#x1F;），
     * 最后把多余空白折叠、首尾去空。没标签的纯文本原样返回，不会改坏。
     * 纯字符串处理，不依赖 android.text.Html（不同版本行为有差异）。
     */
    public static String stripHtml(String s) {
        if (s == null) return "";
        String t = s;
        t = t.replaceAll("(?i)<br[^>]*>", "\n");
        t = t.replaceAll("(?i)</p\\s*>", "\n");
        t = t.replaceAll("(?i)</div\\s*>", "\n");
        t = t.replaceAll("(?i)</li\\s*>", "\n");
        t = t.replaceAll("<[^>]+>", "");
        t = t.replace("&nbsp;", " ");
        t = t.replace("&amp;", "&");
        t = t.replace("&lt;", "<");
        t = t.replace("&gt;", ">");
        t = t.replace("&quot;", "\"");
        t = t.replace("&#39;", "'");
        t = t.replace("&#x27;", "'");
        t = t.replace("&apos;", "'");
        // 数字实体：&#8230;（…）/ &#x2014;（—）这类，逐个解码；解不出的留空。
        StringBuilder out = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '&' && i + 1 < t.length() && t.charAt(i + 1) == '#') {
                int semi = t.indexOf(';', i + 2);
                if (semi > 0 && semi - i < 8) {
                    String num = t.substring(i + 2, semi);
                    try {
                        int code;
                        if (num.length() > 0 && (num.charAt(0) == 'x' || num.charAt(0) == 'X')) {
                            code = Integer.parseInt(num.substring(1), 16);
                        } else {
                            code = Integer.parseInt(num);
                        }
                        if (code > 0 && code < 0x10000) {
                            out.append((char) code);
                            i = semi;
                            continue;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            out.append(c);
        }
        t = out.toString();
        t = t.replaceAll("[ \\t\\x0B\\f\\r]+", " ");
        t = t.replaceAll("\\n[ \\t]*\\n+", "\n");
        return t.trim();
    }

    // ---------------------------------------------------------------------------------------------
    // 数据 bean（字段名和 spider 返回的 JSON key 一一对应）
    // ---------------------------------------------------------------------------------------------

    /** 一个视频（category / detail / search 的 list 里的一项）。 */
    public static class Vod implements Serializable {
        private static final long serialVersionUID = 1L;
        public String vod_id = "";
        public String vod_name = "";
        public String vod_pic = "";
        public String vod_remarks = "";
        public String vod_year = "";
        public String vod_area = "";
        public String vod_director = "";
        public String vod_actor = "";
        public String vod_content = "";
        public String vod_play_from = "";
        public String vod_play_url = "";
        /** 第 6 期 fix7：TVBox 里 vod_tag="folder" 表示这条不是视频，是文件夹，
         * 点它要再调一次 categoryContent（tid=vod_id），而不是进详情页。 */
        public String vod_tag = "";
        /** 音乐模式：影视搜索词首字符是 - 时，doSearch 把结果全打上 vod_music="1"；
         * 详情页见了它就不用自己的分集，改用整份搜索列表当分集（每首歌一集）。 */
        public String vod_music = "";
    }

    /** 一个播放源（vod_play_from 里的一段）+ 它下面的剧集。 */
    public static class Source implements Serializable {
        private static final long serialVersionUID = 1L;
        public String from = "";
        public List<Episode> eps = new ArrayList<Episode>();
    }

    /** 一集：名字 + 播放用的地址（vod_play_url 里 $ 后面的那段）。 */
    public static class Episode implements Serializable {
        private static final long serialVersionUID = 1L;
        public String name = "";
        public String url = "";
    }

    /** 首页的一个分类（homeContent 的 class 数组里的一项）。 */
    public static class Category implements Serializable {
        private static final long serialVersionUID = 1L;
        public String typeId = "";
        public String typeName = "";
    }

    /** 一个筛选组（homeContent 的 filters[tid] 里的一项）。 */
    public static class Filter implements Serializable {
        private static final long serialVersionUID = 1L;
        public String name = "";
        public String key = "";
        public List<FilterValue> values = new ArrayList<FilterValue>();
    }

    /** 筛选组里的一个可选项。 */
    public static class FilterValue implements Serializable {
        private static final long serialVersionUID = 1L;
        public String n = "";
        public String v = "";
    }

    // ---------------------------------------------------------------------------------------------
    // JSON 解析（和 index.html 的处理一模一样）
    // ---------------------------------------------------------------------------------------------

    public static Vod parseVod(JSONObject o) {
        Vod v = new Vod();
        if (o == null) return v;
        v.vod_id = o.optString("vod_id", "");
        v.vod_name = o.optString("vod_name", "");
        v.vod_pic = o.optString("vod_pic", "");
        v.vod_remarks = o.optString("vod_remarks", "");
        v.vod_year = o.optString("vod_year", "");
        v.vod_area = o.optString("vod_area", "");
        v.vod_director = o.optString("vod_director", "");
        v.vod_actor = o.optString("vod_actor", "");
        v.vod_content = o.optString("vod_content", "");
        v.vod_play_from = o.optString("vod_play_from", "");
        v.vod_play_url = o.optString("vod_play_url", "");
        v.vod_tag = o.optString("vod_tag", "");
        v.vod_music = o.optString("vod_music", "");
        return v;
    }

    /** category / search 返回的 {"list":[Vod]}。 */
    public static List<Vod> parseVodList(String json) {
        List<Vod> out = new ArrayList<Vod>();
        try {
            JSONObject obj = new JSONObject(json == null ? "{}" : json);
            JSONArray arr = obj.optJSONArray("list");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                out.add(parseVod(arr.optJSONObject(i)));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** detail 返回的 {"list":[Vod]}，取第 0 个；如果直接就是一个 Vod 对象，也认。 */
    public static Vod parseDetail(String json) {
        try {
            JSONObject obj = new JSONObject(json == null ? "{}" : json);
            JSONArray arr = obj.optJSONArray("list");
            if (arr != null && arr.length() > 0) return parseVod(arr.optJSONObject(0));
            if (obj.has("vod_name")) return parseVod(obj);
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** homeContent 返回的 {"class":[{"type_id","type_name"}]}。 */
    public static List<Category> parseClasses(String json) {
        List<Category> out = new ArrayList<Category>();
        try {
            JSONObject obj = new JSONObject(json == null ? "{}" : json);
            JSONArray arr = obj.optJSONArray("class");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Category c = new Category();
                c.typeId = o.optString("type_id", "");
                c.typeName = o.optString("type_name", "");
                out.add(c);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * homeContent 返回的 {"filters":{tid:[{name,key,value:[{n,v}]}]}}，
     * 按 tid 分组返回。cntv 的 filters 是 {}，返回空 map。
     */
    public static Map<String, List<Filter>> parseFilters(String json) {
        Map<String, List<Filter>> out = new HashMap<String, List<Filter>>();
        try {
            JSONObject obj = new JSONObject(json == null ? "{}" : json);
            JSONObject filters = obj.optJSONObject("filters");
            if (filters == null) return out;
            Iterator<String> keys = filters.keys();
            while (keys.hasNext()) {
                String tid = keys.next();
                JSONArray arr = filters.optJSONArray(tid);
                if (arr == null) continue;
                List<Filter> list = new ArrayList<Filter>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Filter f = new Filter();
                    f.name = o.optString("name", "");
                    f.key = o.optString("key", "");
                    JSONArray vals = o.optJSONArray("value");
                    if (vals != null) {
                        for (int j = 0; j < vals.length(); j++) {
                            JSONObject vo = vals.optJSONObject(j);
                            if (vo == null) continue;
                            FilterValue fv = new FilterValue();
                            fv.n = vo.optString("n", "");
                            fv.v = vo.optString("v", "");
                            f.values.add(fv);
                        }
                    }
                    list.add(f);
                }
                out.put(tid, list);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 切播放源：和 index.html 的 splitSources 一模一样。
     * vod_play_from / vod_play_url 按 $$$ 分源、# 分集、第一个 $ 分“集名$地址”；
     * 没有 $ 的那段，集名和地址就是它本身；集名为空时叫“正片”。
     */
    public static List<Source> splitSources(String from, String url) {
        List<Source> out = new ArrayList<Source>();
        String[] froms = (from == null ? "" : from).split("\\$\\$\\$");
        String[] urls = (url == null ? "" : url).split("\\$\\$\\$");
        for (int i = 0; i < urls.length; i++) {
            if (urls[i] == null || urls[i].length() == 0) continue;
            Source s = new Source();
            // player-lines-fix2：线路名去首尾空白，纯空白当无名走兜底，
            // 免得 chip 显示成空白看着像无线路。
            String fromName = (i < froms.length && froms[i] != null)
                    ? froms[i].trim() : "";
            s.from = fromName.length() > 0 ? fromName : ("源" + (i + 1));
            String[] parts = urls[i].split("#");
            for (int j = 0; j < parts.length; j++) {
                String part = parts[j];
                if (part == null || part.length() == 0) continue;
                Episode ep = new Episode();
                int p = part.indexOf('$');
                if (p < 0) {
                    ep.name = part;
                    ep.url = part;
                } else {
                    ep.name = part.substring(0, p);
                    if (ep.name.length() == 0) ep.name = "正片";
                    ep.url = part.substring(p + 1);
                }
                s.eps.add(ep);
            }
            if (!s.eps.isEmpty()) out.add(s);
        }
        return out;
    }

    /** 筛选条件 map → {"key":"value"}，给 categoryContent 用。 */
    public static String extendToJson(Map<String, String> extend) {
        try {
            JSONObject obj = new JSONObject();
            if (extend != null) {
                for (Map.Entry<String, String> e : extend.entrySet()) {
                    obj.put(e.getKey(), e.getValue());
                }
            }
            return obj.toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    /** playerContent 返回的 header 对象 → Map，给 MediaPlayer.setDataSource 用。 */
    public static Map<String, String> headersToMap(JSONObject obj) {
        Map<String, String> out = new HashMap<String, String>();
        if (obj == null) return out;
        try {
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (k == null) continue;
                String key = k.trim();
                // guazi-fix1: spelling variants sources actually emit.
                if (key.equalsIgnoreCase("referrer")) key = "Referer";
                else if (key.equalsIgnoreCase("useragent")) key = "User-Agent";
                else if (key.equalsIgnoreCase("user-agent")) key = "User-Agent";
                else if (key.equalsIgnoreCase("referer")) key = "Referer";
                else if (key.equalsIgnoreCase("cookie")) key = "Cookie";
                if (key.length() == 0 || key.indexOf(':') >= 0
                        || key.indexOf(',') >= 0) continue;
                String v = obj.optString(k, "");
                if (v == null) continue;
                v = v.replace("\r", "").replace("\n", "").trim();
                if (v.length() == 0) continue;
                boolean dup = false;
                for (String existing : out.keySet()) {
                    if (existing.equalsIgnoreCase(key)) { dup = true; break; }
                }
                if (!dup) out.put(key, v);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** playerContent 返回的 {"url","parse","jx","header"} 解析结果。 */
    public static class PlayInfo {
        public String url = "";
        public int parse = 0;
        // 第 11 期 fix21：jx 字段之前根本不读，parse=1 且带 jx 的源
        // 只能走通用嗅探；先把值保留下来，不再悄悄丢掉。
        public String jx = "";
        // bili-dash-fix2：TVBox/FongMi 合同的 format 字段（Result.format），
        // 播放器拿它当 MediaItem mimeType（PlaySpec.getFormat →
        // MediaItemFactory.setMimeType）。哔哩这类 DASH 源靠它声明
        // application/dash+xml，之前根本不读，只能靠猜。
        public String format = "";
        public Map<String, String> headers = new HashMap<String, String>();
        // guazi-fix1: TVBox Result.danmaku (string url or [{name,url}]).
        // Parsed and kept; no renderer yet, must not block playback.
        public String danmaku = "";
        // fix51：py 音乐源（落雪音乐）的 playerContent 还会带歌词字段：
        // subs 是外挂字幕数组 [{"name":"歌词","url":"http://127.0.0.1:端口/s/xxx.srt","lang":"zh"}]，
        // 指向 py 自己起的本地小服务；lrc 是内联标准滚动歌词文本。
        // 这里只解析保存，渲染由播放器决定（MPV 用 sub-add 加外挂字幕）。
        public String subsUrl = "";
        public ArrayList<String> subsNames = new ArrayList<String>();
        public ArrayList<String> subsUrls = new ArrayList<String>();
        public String lrc = "";
        // fix53：多线路（音质线路）：playerContent 的 url 是数组时，交替的
        // label/url 对全解析进来，播放器切线路时直接换 URL，不用重新调
        // playerContent。url 是字符串时 lines 为空，行为和以前一样。
        public ArrayList<PlayLine> lines = new ArrayList<PlayLine>();
    }

    /** 多线路里的一条：label 是显示名（“无损音质”/“全景声”），url 是该线路地址。 */
    public static class PlayLine {
        public String label = "";
        public String url = "";
    }

    /** playerContent url 数组里算可用线路的地址形态。 */
    private static boolean isUsablePlayUrl(String u) {
        return u != null && (u.startsWith("http://") || u.startsWith("https://")
                || u.startsWith("data:") || u.startsWith("proxy://"));
    }

    public static PlayInfo parsePlay(String json) {
        PlayInfo info = new PlayInfo();
        try {
            JSONObject obj = new JSONObject(json == null ? "{}" : json);
            // fix53：url 可能是字符串，也可能是 JSON 数组。汽水音乐 py 源的
            // playerContent 返回 label 和 URL 交替的数组：
            // ["无损音质","http://127.0.0.1:39897/audio/xxx","全景声","http://...","录音室音质","http://..."]。
            // optString 遇到数组会返回整串数组文本，播放器原样交给 MPV 当文件路径
            // 就失败（Cannot open file）。数组时把每一对（label, url）都解析进
            // lines，info.url 默认取第一条（“无损音质”，即最高音质，正好）；
            // 一条可用 URL 都没有就留空，走原有“没有拿到播放地址”失败分支。
            Object urlObj = obj.opt("url");
            if (urlObj instanceof JSONArray) {
                JSONArray urlArr = (JSONArray) urlObj;
                for (int i = 0; i < urlArr.length(); i++) {
                    Object el = urlArr.opt(i);
                    if (el instanceof JSONObject) {
                        JSONObject o = (JSONObject) el;
                        String u = o.optString("url", "");
                        // bili-quality-fix1：data: 清单线路也算可用线路。
                        // bili-quality-fix2：proxy:// 线路也算（FongMi 哔哩
                        // playerContent 返回 [清晰度名, proxy://do=bili&qn=..]
                        // 数组，之前整组清晰度被悄悄丢掉；播放页把 proxy://
                        // 展开成本地代理 /proxy?do=.. 再播）。
                        if (isUsablePlayUrl(u)) {
                            PlayLine ln = new PlayLine();
                            ln.label = o.optString("label", o.optString("name", ""));
                            ln.url = u;
                            info.lines.add(ln);
                        }
                    } else if (el instanceof String) {
                        String s = (String) el;
                        if (isUsablePlayUrl(s)) {
                            // 裸 URL，没有 label
                            PlayLine ln = new PlayLine();
                            ln.label = "";
                            ln.url = s;
                            info.lines.add(ln);
                        } else {
                            // label：下一个元素应该是 URL
                            String u = "";
                            if (i + 1 < urlArr.length()) {
                                Object nx = urlArr.opt(i + 1);
                                if (nx instanceof String) u = (String) nx;
                            }
                            if (isUsablePlayUrl(u)) {
                                PlayLine ln = new PlayLine();
                                ln.label = s;
                                ln.url = u;
                                info.lines.add(ln);
                                i++; // 消费掉 URL
                            }
                            // label 后面不是 URL：不成线，跳过
                        }
                    }
                }
                if (!info.lines.isEmpty()) {
                    info.url = info.lines.get(0).url;
                    SpiderLog.log("native playinfo url from array lines=" + info.lines.size());
                } else {
                    info.url = "";
                    SpiderLog.log("native playinfo url array no usable url len=" + urlArr.length());
                }
            } else {
                info.url = obj.optString("url", "");
            }
            info.parse = obj.optInt("parse", 0);
            info.format = obj.optString("format", "");
            if (info.format != null && info.format.length() > 0) {
                SpiderLog.log("bili-dash-fix2 playinfo format=" + info.format);
            }
            info.jx = obj.optString("jx", "");
            if (info.jx != null && info.jx.length() > 0) {
                SpiderLog.log("native playinfo jx=" + info.jx);
            }
            // 第 11 期 fix21：header 可以是对象，也可以是字符串
            //（jar 自己的 Youtube.java 就是把 headerJson.toString()
            // 字符串放进结果）。字符串时先当 JSON 解析，解析失败就忽略，
            // 不崩。之前 optJSONObject 直接返回 null，UA/Referer 被
            // 悄悄丢掉，CDN 会 403。
            // guazi-fix1: FongMi field is "header"; many py sources
            // emit "headers" (or capitalised). Accept all, object or
            // JSON string, merge plural over singular.
            // tvbox-align-fix1: merge header + headers + Header
            // (object or JSON string each); plural wins per key.
            // Taking only the first dropped Cookie/Referer when a
            // source split them across fields.
            // tvbox-align-fix4: case-insensitive merge, order kept;
            // HashMap putAll let Referer/referer both survive and
            // the winner depended on iteration order.
            java.util.Map<String, String> mergedHeaders =
                    new java.util.TreeMap<String, String>(
                            String.CASE_INSENSITIVE_ORDER);
            String[] headerKeys = {"header", "Header", "headers"};
            for (String hk : headerKeys) {
                JSONObject part = obj.optJSONObject(hk);
                if (part == null) {
                    String partStr = obj.optString(hk, "");
                    if (partStr != null && partStr.length() > 0) {
                        try {
                            part = new JSONObject(partStr);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (part != null) mergedHeaders.putAll(headersToMap(part));
            }
            info.headers = mergedHeaders;
            Object dm = obj.opt("danmaku");
            if (dm instanceof JSONArray && ((JSONArray) dm).length() > 0) {
                JSONObject d0 = ((JSONArray) dm).optJSONObject(0);
                if (d0 != null) info.danmaku = d0.optString("url", "");
            } else if (dm instanceof String) {
                info.danmaku = (String) dm;
            }
            // fix51：py 音乐源歌词字段。subs 是数组，取第一个元素的 url；
            // lrc 是内联歌词文本。只读不渲染，播放器那边再决定怎么用。
            info.lrc = obj.optString("lrc", "");
            JSONArray subsArr = obj.optJSONArray("subs");
            if (subsArr != null && subsArr.length() > 0) {
                // subs-fix1: 优先中文/翻译字幕，兼容字符串元素
                String fallback = "";
                for (int i = 0; i < subsArr.length(); i++) {
                    JSONObject o = subsArr.optJSONObject(i);
                    String u = o != null ? o.optString("url", "")
                            : subsArr.optString(i, "");
                    if (u.length() == 0) continue;
                    String nm = o != null ? o.optString("name", "") : "";
                    // subs-lyrics-fix1: 歌词条目不进字幕列表/叠加层，
                    // 我们自己有滚动歌词（lrc），重复了。
                    String nmLow = nm.toLowerCase(java.util.Locale.ROOT);
                    String uLow = u.toLowerCase(java.util.Locale.ROOT);
                    if (nm.contains("歌词") || nmLow.contains("lyric")
                            || nmLow.equals("lrc") || uLow.contains(".lrc")) {
                        SpiderLog.log("subs-lyrics-fix1 excluded name=" + nm);
                        continue;
                    }
                    if (nm.length() == 0 && o != null) nm = o.optString("lang", "");
                    info.subsNames.add(nm.length() > 0 ? nm : ("字幕" + (i + 1)));
                    info.subsUrls.add(u);
                    if (fallback.length() == 0) fallback = u;
                    String meta = o != null ? o.toString() : u;
                    if (meta.contains("zh") || meta.contains("中文")
                            || meta.contains("翻译") || meta.contains("tlang")) {
                        fallback = u;
                        break;
                    }
                }
                info.subsUrl = fallback;
                SpiderLog.log("subs-fix1 count=" + subsArr.length()
                        + " urlLen=" + info.subsUrl.length());
            } else {
                String subsStr = obj.optString("subs", "");
                // subs-lyrics-fix1: 字符串形态的 .lrc 也不当字幕
                if (subsStr.startsWith("http")
                        && !subsStr.toLowerCase(java.util.Locale.ROOT).contains(".lrc")) {
                    info.subsUrl = subsStr;
                } else if (subsStr.length() > 0) {
                    SpiderLog.log("subs-lyrics-fix1 excluded subsStr");
                }
            }
            // fix53：歌词诊断——源既没给 subs 也没给 lrc 时记一行，下次看日志
            // 就能一眼确认这个源到底给没给歌词字段（而不是播放器没加上）。
            if (info.subsUrl.length() == 0 && info.lrc.length() == 0) {
                SpiderLog.log("native playinfo no lyrics fields");
            }
        } catch (Throwable ignored) {
        }
        return info;
    }

    /**
     * fix55：把标准 LRC 文本转成 SRT 文本（给 MPV 的 sub-add 用，App 自己转，
     * 不依赖 py 的本地小服务）。只认 [mm:ss.xx] / [mm:ss.xxx] 时间戳行；
     * [ti:]/[ar:] 这类元数据行和空文本行跳过；一行多个时间戳的拆成多条。
     * 每条显示到下一条的时间戳，最后一条 +4 秒（和落雪.py 里 lrc_to_srt
     * 的 tail=4.0 一致）。SRT 格式：序号、HH:MM:SS,mmm --> HH:MM:SS,mmm、
     * 文本、空行。输入为空或解析出 0 条时返回 ""，不崩。
     */
    public static String lrcToSrt(String lrc) {
        if (lrc == null || lrc.length() == 0) return "";
        ArrayList<long[]> times = new ArrayList<long[]>();
        ArrayList<String> texts = new ArrayList<String>();
        String[] lines = lrc.split("\n");
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            if (line == null) continue;
            line = line.replace("\r", "").trim();
            if (line.length() == 0) continue;
            // 逐个抠开头的 [..]；不是时间戳的 [..]（如 [ti:]）整行跳过。
            int pos = 0;
            ArrayList<Long> stamps = new ArrayList<Long>();
            boolean ok = true;
            while (pos < line.length() && line.charAt(pos) == '[') {
                int close = line.indexOf(']', pos);
                if (close < 0) { ok = false; break; }
                long ms = parseLrcStamp(line.substring(pos + 1, close));
                if (ms < 0) { ok = false; break; }
                stamps.add(Long.valueOf(ms));
                pos = close + 1;
            }
            if (!ok || stamps.isEmpty()) continue;
            String text = line.substring(pos).trim();
            if (text.length() == 0) continue;
            for (int si = 0; si < stamps.size(); si++) {
                times.add(new long[]{stamps.get(si).longValue()});
                texts.add(text);
            }
        }
        if (times.isEmpty()) return "";
        // 按开始时间升序（歌词行数小，直接插入排序；同时换 texts，保持一一对应）。
        for (int i = 1; i < times.size(); i++) {
            long t = times.get(i)[0];
            String tx = texts.get(i);
            int j = i - 1;
            while (j >= 0 && times.get(j)[0] > t) {
                times.get(j + 1)[0] = times.get(j)[0];
                texts.set(j + 1, texts.get(j));
                j--;
            }
            times.get(j + 1)[0] = t;
            texts.set(j + 1, tx);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < times.size(); i++) {
            long start = times.get(i)[0];
            long end = (i + 1 < times.size()) ? times.get(i + 1)[0] : start + 4000;
            if (end <= start) end = start + 1000;
            sb.append(i + 1).append("\n");
            sb.append(formatSrtTime(start)).append(" --> ").append(formatSrtTime(end)).append("\n");
            sb.append(texts.get(i)).append("\n\n");
        }
        return sb.toString();
    }

    /** 解析 [mm:ss.xx] / [mm:ss.xxx]（也容忍无小数和一位分钟），失败返回 -1。 */
    private static long parseLrcStamp(String inside) {
        try {
            int colon = inside.indexOf(':');
            if (colon <= 0) return -1;
            String minPart = inside.substring(0, colon).trim();
            String rest = inside.substring(colon + 1).trim();
            int dot = rest.indexOf('.');
            String secPart = dot < 0 ? rest : rest.substring(0, dot);
            String fracPart = dot < 0 ? "" : rest.substring(dot + 1);
            if (minPart.length() == 0 || secPart.length() == 0) return -1;
            for (int i = 0; i < minPart.length(); i++) if (!Character.isDigit(minPart.charAt(i))) return -1;
            for (int i = 0; i < secPart.length(); i++) if (!Character.isDigit(secPart.charAt(i))) return -1;
            for (int i = 0; i < fracPart.length(); i++) if (!Character.isDigit(fracPart.charAt(i))) return -1;
            long ms = Long.parseLong(minPart) * 60000 + Long.parseLong(secPart) * 1000;
            if (fracPart.length() > 0) {
                String f = fracPart.length() > 3 ? fracPart.substring(0, 3) : fracPart;
                long fv = Long.parseLong(f);
                if (f.length() == 1) ms += fv * 100;
                else if (f.length() == 2) ms += fv * 10;
                else ms += fv;
            }
            return ms;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 毫秒 → SRT 时间戳 HH:MM:SS,mmm（毫秒补零到 3 位）。 */
    private static String formatSrtTime(long ms) {
        if (ms < 0) ms = 0;
        long h = ms / 3600000;
        long m = (ms % 3600000) / 60000;
        long s = (ms % 60000) / 1000;
        long r = ms % 1000;
        String hs = h < 10 ? "0" + h : String.valueOf(h);
        String ms2 = m < 10 ? "0" + m : String.valueOf(m);
        String ss = s < 10 ? "0" + s : String.valueOf(s);
        String rs = r < 10 ? "00" + r : (r < 100 ? "0" + r : String.valueOf(r));
        return hs + ":" + ms2 + ":" + ss + "," + rs;
    }
}
