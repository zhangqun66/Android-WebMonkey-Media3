package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * file-play-fix1: 内置文件播放源（原 jar 里 FileSpider 的功能做进
 * APK，不再依赖 jar）。读一个可配置目录（影视设置「文件播放目录」，
 * 默认 /storage/emulated/0/Movies）：子文件夹是分类/文件夹条目，
 * 视频文件直接点播（同文件夹视频互为分集），.m3u/.m3u8 播放列表
 * 解析频道成分集。播放走 file:// 交给 Media3 本地硬解。
 */
public class SpiderFile extends Spider {

    public static final String DEFAULT_DIR = "/storage/emulated/0/Movies";

    private static final String[] VIDEO_EXTS = {
            ".mp4", ".mkv", ".webm", ".flv", ".mov", ".m4v",
            ".ts", ".avi", ".rmvb"
    };

    private String rootDir = DEFAULT_DIR;
    // file-yt-fix1: 转交油管源需要当前线路的 SiteApi（SiteApi 建
    // 实例时注入）；appContext 留作兜底。
    private Context appContext;
    private SiteApi api;
    // file-zx-fix1: zx.json 订阅内容缓存 10 分钟，key=root|index|url
    private final Map<String, Object[]> zxCache =
            new HashMap<String, Object[]>();
    private long zxJsonMtime = -1L;
    // file-yt3-fix1: 油管合集展开缓存 10 分钟，key=listId。
    // file-yt5-fix1: 静态并发缓存（后台线程填、详情只读），
    // 实例重建不丢；inflight 防同一合集重复排队。
    private static final Map<String, Object[]> ytPlaylistCache =
            new ConcurrentHashMap<String, Object[]>();
    private static final Set<String> ytInflight =
            ConcurrentHashMap.newKeySet();
    private static final ExecutorService ytPool =
            Executors.newFixedThreadPool(4);

    public void setApi(SiteApi api) {
        this.api = api;
    }

    @Override
    public void init(Context context, String extend) throws Exception {
        if (context != null) appContext = context.getApplicationContext();
        if (extend != null && extend.trim().length() > 0) {
            String nd = extend.trim();
            if (!nd.equals(rootDir)) { // file-zx-fix1: 换目录失效缓存
                zxCache.clear();
                ytPlaylistCache.clear();
                zxJsonMtime = -1L;
            }
            rootDir = nd;
        }
        SpiderLog.log("file-play-fix1 init dir=" + rootDir);
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static String extOf(String name) {
        int p = name == null ? -1 : name.lastIndexOf('.');
        return p < 0 ? "" : name.substring(p).toLowerCase(Locale.US);
    }

    private static boolean isVideo(File f) {
        String ext = extOf(f.getName());
        for (String e : VIDEO_EXTS) if (e.equals(ext)) return true;
        return false;
    }

    private static boolean isPlaylist(File f) {
        String ext = extOf(f.getName());
        return ".m3u".equals(ext) || ".m3u8".equals(ext)
                || ".txt".equals(ext); // file-zx-fix1
    }

    private static String baseName(String name) {
        int p = name.lastIndexOf('.');
        return p > 0 ? name.substring(0, p) : name;
    }

    /** 集名里不能有 # $（分集分隔符），换成空格。 */
    private static String epName(String name) {
        return name.replace('#', ' ').replace('$', ' ').trim();
    }

    /** 分集地址里 # 会被当分隔符切掉，编码后 playerContent 再解。 */
    private static String epUrl(String url) {
        return url.replace("#", "%23");
    }

    private static final Comparator<File> FILE_ORDER = new Comparator<File>() {
        @Override
        public int compare(File a, File b) {
            if (a.isDirectory() != b.isDirectory()) {
                return a.isDirectory() ? -1 : 1;
            }
            return naturalCompare(a.getName(), b.getName());
        }
    };

    /** 自然排序：名字里的数字按数值比（第2集 < 第10集）。 */
    private static int naturalCompare(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int ia = i, jb = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                String na = a.substring(ia, i).replaceFirst("^0+(?!$)", "");
                String nb = b.substring(jb, j).replaceFirst("^0+(?!$)", "");
                if (na.length() != nb.length()) return na.length() - nb.length();
                int c = na.compareTo(nb);
                if (c != 0) return c;
            } else {
                int c = Character.toLowerCase(ca) - Character.toLowerCase(cb);
                if (c != 0) return c;
                i++;
                j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    private static File[] listSorted(File dir) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return null;
        Arrays.sort(files, FILE_ORDER);
        return files;
    }

    private static JSONObject vod(File f) throws Exception {
        JSONObject v = new JSONObject();
        v.put("vod_id", f.getAbsolutePath());
        v.put("vod_name", f.isDirectory() ? f.getName() : baseName(f.getName()));
        v.put("vod_pic", "");
        v.put("vod_remarks", f.isDirectory() ? "文件夹"
                : isPlaylist(f) ? "播放列表" : extOf(f.getName()).substring(1));
        if (f.isDirectory()) v.put("vod_tag", "folder");
        return v;
    }

    private static JSONObject placeholder(String text) throws Exception {
        JSONObject v = new JSONObject();
        v.put("vod_id", "");
        v.put("vod_name", text);
        v.put("vod_pic", "");
        v.put("vod_remarks", "");
        return v;
    }

    /** 一个目录下的条目：子文件夹（folder）+ 视频 + 播放列表。 */
    private JSONArray dirItems(File dir) throws Exception {
        JSONArray list = new JSONArray();
        File[] files = listSorted(dir);
        if (files == null) {
            list.put(placeholder("目录不可读：" + dir.getAbsolutePath()
                    + "（在影视设置改文件播放目录）"));
            return list;
        }
        for (File f : files) {
            if (f.isDirectory() || isVideo(f)
                    || (isPlaylist(f) && !"zx.json".equalsIgnoreCase(f.getName()))) {
                list.put(vod(f));
            }
        }
        if (list.length() == 0) {
            list.put(placeholder("此目录没有视频文件"));
        }
        return list;
    }

    // ------------------------------------------------------------------
    // Spider 接口
    // ------------------------------------------------------------------

    @Override
    public String homeContent(boolean filter) throws Exception {
        File root = new File(rootDir);
        JSONObject obj = new JSONObject();
        JSONArray classes = new JSONArray();
        JSONObject rootCls = new JSONObject();
        rootCls.put("type_id", root.getAbsolutePath());
        rootCls.put("type_name", "根目录");
        classes.put(rootCls);
        File[] files = listSorted(root);
        if (files != null) {
            for (File f : files) {
                if (!f.isDirectory()) continue;
                JSONObject c = new JSONObject();
                c.put("type_id", f.getAbsolutePath());
                c.put("type_name", f.getName());
                classes.put(c);
            }
        }
        // file-zx-fix1: zx.json 订阅条目作分类（原 FileSpider 行为）
        List<JSONObject> zx = zxEntries();
        for (int i = 0; i < zx.size(); i++) {
            JSONObject c = new JSONObject();
            c.put("type_id", "zx:" + i);
            c.put("type_name", zx.get(i).optString("name", "订阅" + (i + 1)));
            classes.put(c);
        }
        obj.put("class", classes);
        // 首页列表：根目录下的视频 + 播放列表（文件夹走分类进）。
        JSONArray list = new JSONArray();
        if (files == null) {
            list.put(placeholder("目录不可读：" + rootDir
                    + "（在影视设置改文件播放目录）"));
        } else {
            for (File f : files) {
                if (f.isFile() && (isVideo(f) || isPlaylist(f))) {
                    list.put(vod(f));
                }
            }
            for (int i = 0; i < zx.size(); i++) {
                JSONObject v = new JSONObject();
                v.put("vod_id", "zx:" + i);
                v.put("vod_name", zx.get(i).optString("name", "订阅" + (i + 1)));
                v.put("vod_pic", "");
                v.put("vod_remarks", "订阅");
                list.put(v);
            }
            if (list.length() == 0) {
                list.put(placeholder("根目录没有视频，点上面分类进子文件夹"));
            }
        }
        obj.put("list", list);
        SpiderLog.log("file-play-fix1 home dir=" + rootDir
                + " class=" + classes.length() + " list=" + list.length());
        return obj.toString();
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter,
            HashMap<String, String> extend) throws Exception {
        JSONObject obj = new JSONObject();
        if (tid != null && tid.startsWith("zx:")) {
            obj.put("list", zxCategoryItems(tid));
        } else {
            File dir = (tid == null || tid.length() == 0)
                    ? new File(rootDir) : new File(tid);
            obj.put("list", dirItems(dir));
        }
        obj.put("page", 1);
        obj.put("pagecount", 1);
        obj.put("limit", 0);
        obj.put("total", 0);
        return obj.toString();
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        String id = (ids == null || ids.isEmpty()) ? "" : ids.get(0);
        if (id != null && id.startsWith("zx:")) return zxDetail(id);
        File f = new File(id == null ? "" : id);
        JSONObject v = new JSONObject();
        v.put("vod_id", id);
        v.put("vod_name", baseName(f.getName()));
        v.put("vod_pic", "");
        v.put("vod_play_from", "本地文件");
        StringBuilder eps = new StringBuilder();
        if (isPlaylist(f)) {
            // file-yt2-fix1: 一条线路、全部频道作分集（原来每组一
            // 线路，129 条线路每条 1 集，没法展开选集）
            Map<String, List<String[]>> groups =
                    parseContent(readTextFile(f), baseName(f.getName()));
            StringBuilder urls = new StringBuilder();
            int total = appendChannels(urls, groups, -1);
            v.put("vod_play_from", epName(baseName(f.getName())));
            v.put("vod_remarks", total + " 个频道");
            v.put("vod_content", f.getAbsolutePath());
            v.put("vod_play_url", urls.toString());
            JSONArray l0 = new JSONArray(); l0.put(v);
            JSONObject o0 = new JSONObject(); o0.put("list", l0);
            return o0.toString();
        } else {
            // 同文件夹视频互为分集，点哪集播哪集、上下集顺着走。
            File parent = f.getParentFile();
            File[] files = listSorted(parent);
            if (files != null) {
                for (File s : files) {
                    if (!s.isFile() || !isVideo(s)) continue;
                    if (eps.length() > 0) eps.append('#');
                    eps.append(epName(baseName(s.getName())))
                            .append('$').append(epUrl(s.getAbsolutePath()));
                }
            }
            if (eps.length() == 0) {
                eps.append(epName(baseName(f.getName())))
                        .append('$').append(epUrl(f.getAbsolutePath()));
            }
            v.put("vod_remarks", extOf(f.getName()).replace(".", ""));
            v.put("vod_content", f.getAbsolutePath());
        }
        v.put("vod_play_url", eps.toString());
        JSONArray list = new JSONArray();
        list.put(v);
        JSONObject obj = new JSONObject();
        obj.put("list", list);
        return obj.toString();
    }

    /** 解析 .m3u/.m3u8：#EXTINF 行取逗号后频道名，下一非注释行是地址。 */
    private List<String[]> parsePlaylist(File f) {
        List<String[]> out = new ArrayList<String[]>();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), "UTF-8"));
            String line;
            String pendingName = null;
            while ((line = br.readLine()) != null && out.size() < 2000) {
                line = line.trim();
                if (line.length() == 0) continue;
                if (line.startsWith("#EXTINF")) {
                    int comma = line.indexOf(',');
                    pendingName = comma >= 0
                            ? line.substring(comma + 1).trim() : null;
                } else if (line.startsWith("#")) {
                    continue;
                } else {
                    String name = (pendingName == null || pendingName.length() == 0)
                            ? "频道" + (out.size() + 1) : pendingName;
                    out.add(new String[]{name, line});
                    pendingName = null;
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("file-play-fix1 playlist parse fail "
                    + f.getAbsolutePath() + " err=" + e);
        } finally {
            if (br != null) {
                try { br.close(); } catch (Throwable ignored) {}
            }
        }
        return out;
    }


    // ------------------------------------------------------------------
    // file-zx-fix1: zx.json 订阅（原 FileSpider 行为）
    // root/zx.json = [{name,url,header?}]，url http=远程订阅，
    // 否则本地播放列表文件（相对 root）。内容 m3u 或 txt genre 格式。
    // homeContent/category/detail 均在后台线程调用（loadHome/
    // loadCategory/detail 都是 new Thread），可同步拉取。
    // ------------------------------------------------------------------

    private List<JSONObject> zxEntries() {
        List<JSONObject> out = new ArrayList<JSONObject>();
        File f = new File(rootDir, "zx.json");
        if (!f.isFile()) return out;
        if (f.lastModified() != zxJsonMtime) { // 改了 zx.json 失效
            zxJsonMtime = f.lastModified();
            zxCache.clear();
        }
        try {
            String text = readTextFile(f);
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            JSONArray arr = new JSONArray(text.trim());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.optJSONObject(i);
                if (e != null && e.optString("url", "").length() > 0) out.add(e);
            }
            SpiderLog.log("file-zx-fix1 entries=" + out.size());
        } catch (Throwable e) {
            SpiderLog.log("file-zx-fix1 zx.json parse fail err=" + e);
        }
        return out;
    }

    private String zxContent(int index) {
        List<JSONObject> entries = zxEntries();
        if (index < 0 || index >= entries.size()) return "";
        JSONObject e = entries.get(index);
        String url = e.optString("url", "");
        String key = rootDir + "|" + index + "|" + url;
        Object[] hit = zxCache.get(key);
        if (hit != null && System.currentTimeMillis() - (Long) hit[1] < 600000L) {
            return (String) hit[0];
        }
        String content = "";
        try {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                content = fetchText(url, e.optJSONObject("header"));
            } else {
                File lf = new File(url);
                if (!lf.isAbsolute()) lf = new File(rootDir, url);
                content = readTextFile(lf);
            }
        } catch (Throwable ex) {
            SpiderLog.log("file-zx-fix1 fetch fail url=" + url + " err=" + ex);
        }
        if (content != null && content.startsWith("\uFEFF")) {
            content = content.substring(1);
        }
        if (content != null && content.length() > 0) {
            zxCache.put(key, new Object[]{content, System.currentTimeMillis()});
        }
        SpiderLog.log("file-zx-fix1 content index=" + index
                + " len=" + (content == null ? 0 : content.length()));
        return content == null ? "" : content;
    }

    private String fetchText(String url, JSONObject header) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36");
        c.setRequestProperty("Accept-Encoding", "gzip");
        if (header != null) {
            Iterator<String> keys = header.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                c.setRequestProperty(k, header.optString(k, ""));
            }
        }
        InputStream in = c.getInputStream();
        if ("gzip".equalsIgnoreCase(c.getContentEncoding())) {
            in = new GZIPInputStream(in);
        }
        try {
            return readStream(in);
        } finally {
            c.disconnect();
        }
    }

    private static String readStream(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(
                new InputStreamReader(in, "UTF-8"));
        String line;
        while ((line = br.readLine()) != null && sb.length() < 8000000) {
            sb.append(line).append('\n');
        }
        br.close();
        return sb.toString();
    }

    private static String readTextFile(File f) {
        try {
            return readStream(new FileInputStream(f));
        } catch (Throwable e) {
            SpiderLog.log("file-zx-fix1 read fail " + f + " err=" + e);
            return "";
        }
    }

    /** 解析 m3u（group-title 分组）或 txt（组名,#genre# / 名,url）。 */
    private Map<String, List<String[]>> parseContent(String content,
            String fallbackGroup) {
        Map<String, List<String[]>> groups =
                new LinkedHashMap<String, List<String[]>>();
        if (content == null) return groups;
        if (content.startsWith("\uFEFF")) content = content.substring(1);
        boolean isM3u = content.contains("#EXTINF")
                || content.trim().startsWith("#EXTM3U");
        String genre = fallbackGroup;
        String pendingName = null;
        String pendingGroup = null;
        int count = 0;
        for (String raw : content.split("\n")) {
            if (count >= 5000) break;
            String line = raw.trim();
            if (line.length() == 0) continue;
            if (isM3u) {
                if (line.startsWith("#EXTINF")) {
                    int comma = line.lastIndexOf(',');
                    pendingName = comma >= 0
                            ? line.substring(comma + 1).trim() : null;
                    pendingGroup = null;
                    int gi = line.indexOf("group-title=\"");
                    if (gi >= 0) {
                        int end = line.indexOf('"', gi + 13);
                        if (end > gi) pendingGroup =
                                line.substring(gi + 13, end).trim();
                    }
                } else if (!line.startsWith("#")) {
                    String g = pendingGroup == null || pendingGroup.length() == 0
                            ? fallbackGroup : pendingGroup;
                    String name = pendingName == null || pendingName.length() == 0
                            ? "频道" + (count + 1) : pendingName;
                    addChannel(groups, g, name, line);
                    count++;
                    pendingName = null;
                    pendingGroup = null;
                }
            } else {
                if (line.contains(",#genre#")) {
                    genre = line.substring(0, line.indexOf(",#genre#")).trim();
                    if (genre.length() == 0) genre = fallbackGroup;
                    continue;
                }
                int comma = line.indexOf(',');
                if (comma <= 0) continue;
                String name = line.substring(0, comma).trim();
                String url = line.substring(comma + 1).trim();
                // 原格式 url 里可能带 # 多地址，取第一条
                if (url.length() == 0) continue;
                addChannel(groups, genre, name, url);
                count++;
            }
        }
        return groups;
    }

    private static void addChannel(Map<String, List<String[]>> groups,
            String genre, String name, String url) {
        List<String[]> list = groups.get(genre);
        if (list == null) {
            list = new ArrayList<String[]>();
            groups.put(genre, list);
        }
        list.add(new String[]{name, url});
    }

    private JSONArray zxCategoryItems(String tid) throws Exception {
        JSONArray list = new JSONArray();
        int index = parseZxIndex(tid);
        List<JSONObject> entries = zxEntries();
        String name = index >= 0 && index < entries.size()
                ? entries.get(index).optString("name", "订阅") : "订阅";
        Map<String, List<String[]>> groups =
                parseContent(zxContent(index), name);
        int gi = 0;
        for (Map.Entry<String, List<String[]>> e : groups.entrySet()) {
            JSONObject v = new JSONObject();
            v.put("vod_id", "zx:" + index + ":" + gi);
            v.put("vod_name", e.getKey());
            v.put("vod_pic", "");
            v.put("vod_remarks", e.getValue().size() + " 个频道");
            list.put(v);
            gi++;
        }
        if (list.length() == 0) {
            list.put(placeholder("订阅拉取失败或无频道：" + name));
        }
        return list;
    }

    private static int parseZxIndex(String id) {
        try {
            return Integer.parseInt(id.split(":")[1]);
        } catch (Throwable e) {
            return -1;
        }
    }

    private String zxDetail(String id) throws Exception {
        String[] parts = id.split(":");
        int index = parseZxIndex(id);
        int genreIdx = -1;
        if (parts.length > 2) {
            try { genreIdx = Integer.parseInt(parts[2]); }
            catch (Throwable ignored) {}
        }
        List<JSONObject> entries = zxEntries();
        String name = index >= 0 && index < entries.size()
                ? entries.get(index).optString("name", "订阅") : "订阅";
        Map<String, List<String[]>> groups =
                parseContent(zxContent(index), name);
        // file-yt2-fix1: 一条线路（分组详情用组名，否则订阅名），
        // 频道全作分集
        String flag = name;
        if (genreIdx >= 0) {
            int gi = 0;
            for (String g : groups.keySet()) {
                if (gi == genreIdx) { flag = g; break; }
                gi++;
            }
        }
        StringBuilder urls = new StringBuilder();
        int total = appendChannels(urls, groups, genreIdx);
        JSONObject v = new JSONObject();
        v.put("vod_id", id);
        v.put("vod_name", name);
        v.put("vod_pic", "");
        v.put("vod_play_from", epName(flag));
        v.put("vod_play_url", urls.toString());
        v.put("vod_remarks", total + " 个频道");
        v.put("vod_content", index >= 0 && index < entries.size()
                ? entries.get(index).optString("url", "") : "");
        JSONArray list = new JSONArray(); list.put(v);
        JSONObject obj = new JSONObject(); obj.put("list", list);
        SpiderLog.log("file-zx-fix1 detail id=" + id + " channels=" + total);
        return obj.toString();
    }


    /**
     * file-yt2-fix1: 把分组频道拼成一条线路的分集串。
     * genreIdx>=0 只拼该组；多组时集名前加 [组名]。
     * 油管播放列表链接尝试展开成里面的视频集。
     */
    private int appendChannels(StringBuilder urls,
            Map<String, List<String[]>> groups, int genreIdx) {
        int total = 0, gi = 0;
        boolean multi = groups.size() > 1 && genreIdx < 0;
        for (Map.Entry<String, List<String[]>> e : groups.entrySet()) {
            if (genreIdx >= 0 && gi != genreIdx) { gi++; continue; }
            for (String[] ch : e.getValue()) {
                // file-yt5-fix1: 详情绝不阻塞展开（129 个合集
                // 串行展开要几分钟）。只用已缓存的展开结果；
                // 未缓存的保留合集本身作一集，后台 4 线程预展开
                // 填缓存，下次进详情就是展开好的分集。点合集集
                // 播放时 playerContent 单独展开那一个播第一集。
                List<String[]> expanded = cachedPlaylist(ch[1]);
                if (expanded == null) queuePlaylistExpand(ch[1]);
                if (expanded != null && !expanded.isEmpty()) {
                    for (String[] ep : expanded) {
                        if (urls.length() > 0) urls.append('#');
                        urls.append(epName(ep[0])).append('$')
                                .append(epUrl(ep[1]));
                        total++;
                    }
                    continue;
                }
                if (urls.length() > 0) urls.append('#');
                String nm = multi ? "[" + e.getKey() + "] " + ch[0] : ch[0];
                urls.append(epName(nm)).append('$').append(epUrl(ch[1]));
                total++;
            }
            gi++;
        }
        return total;
    }

    private static boolean isYoutubePlaylist(String url) {
        return url != null && isYoutubeUrl(url)
                && (url.contains("playlist?list=")
                    || url.contains("/playlist/"));
    }

    private static String youtubeListId(String url) {
        int i = url.indexOf("list=");
        if (i >= 0) {
            String rest = url.substring(i + 5);
            int amp = rest.indexOf('&');
            return amp >= 0 ? rest.substring(0, amp) : rest;
        }
        return "";
    }

    /**
     * file-yt3-fix1: 油管播放列表自己用 RSS 展开，不再转交 jar
     * 油管源 detailContent——jar 在主线程异步回调里 NPE 直接崩
     * （catvod merge getChildAt 空指针，try/catch 拦不住）。
     * GET youtube feeds/videos.xml?playlist_id=，解析 entry 的
     * yt:videoId + title，上限 100 集，缓存 10 分钟。
     * 失败返回 null，保留原合集链接走 playerContent 兜底。
     */
    private static final Pattern YT_ENTRY =
            Pattern.compile("<entry>(.*?)</entry>", Pattern.DOTALL);
    private static final Pattern YT_VIDEO_ID =
            Pattern.compile("<yt:videoId>([^<]+)</yt:videoId>");
    private static final Pattern YT_TITLE =
            Pattern.compile("<title>(.*?)</title>", Pattern.DOTALL);

    /** file-yt5-fix1: 只读缓存，不触发网络。 */
    private List<String[]> cachedPlaylist(String url) {
        if (!isYoutubePlaylist(url)) return null;
        String listId = youtubeListId(url);
        if (listId.length() == 0) return null;
        Object[] hit = ytPlaylistCache.get(listId);
        if (hit == null
                || System.currentTimeMillis() - (Long) hit[1] >= 600000L) {
            return null;
        }
        @SuppressWarnings("unchecked")
        List<String[]> cached = (List<String[]>) hit[0];
        return cached.isEmpty() ? null : cached;
    }

    /** file-yt5-fix1: 后台预展开填缓存，详情不等待。 */
    private void queuePlaylistExpand(final String url) {
        if (!isYoutubePlaylist(url)) return;
        final String listId = youtubeListId(url);
        if (listId.length() == 0
                || !listId.matches("[A-Za-z0-9_-]+")) return;
        if (!ytInflight.add(listId)) return;
        try {
            ytPool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        List<String[]> eps = expandYoutubePlaylist(url);
                        SpiderLog.log("file-yt5-fix1 bg expanded eps="
                                + (eps == null ? 0 : eps.size())
                                + " list=" + listId);
                    } catch (Throwable e) {
                        SpiderLog.log("file-yt5-fix1 bg fail list="
                                + listId + " err=" + e);
                    } finally {
                        ytInflight.remove(listId);
                    }
                }
            });
        } catch (Throwable e) {
            ytInflight.remove(listId);
        }
    }

    private List<String[]> expandYoutubePlaylist(String url) {
        if (!isYoutubePlaylist(url)) return null;
        try {
            String listId = youtubeListId(url);
            if (listId.length() == 0
                    || !listId.matches("[A-Za-z0-9_-]+")) {
                SpiderLog.log("file-yt3-fix1 playlist bad listId url=" + url);
                return null;
            }
            Object[] hit = ytPlaylistCache.get(listId);
            if (hit != null
                    && System.currentTimeMillis() - (Long) hit[1] < 600000L) {
                @SuppressWarnings("unchecked")
                List<String[]> cached = (List<String[]>) hit[0];
                return cached.isEmpty() ? null : cached;
            }
            // yt-java-fix1: 先用内置油管引擎展开合集（原
            // FileSpider 传 PL@@@<listId>），失败再 RSS 兜底
            List<String[]> engineEps = expandPlaylistByEngine(listId);
            if (engineEps != null && !engineEps.isEmpty()) {
                ytPlaylistCache.put(listId, new Object[]{engineEps,
                        System.currentTimeMillis()});
                SpiderLog.log("yt-java-fix1 playlist expanded eps="
                        + engineEps.size() + " list=" + listId);
                return engineEps;
            }
            String rssUrl = "https://www.youtube.com/feeds/videos.xml"
                    + "?playlist_id=" + listId;
            SpiderLog.log("file-yt3-fix1 playlist rss fetch list=" + listId);
            String xml = fetchText(rssUrl, null);
            List<String[]> out = new ArrayList<String[]>();
            if (xml != null && xml.length() > 0) {
                Matcher em = YT_ENTRY.matcher(xml);
                while (em.find() && out.size() < 100) {
                    String entry = em.group(1);
                    Matcher vm = YT_VIDEO_ID.matcher(entry);
                    if (!vm.find()) continue;
                    String vid = vm.group(1).trim();
                    if (vid.length() == 0) continue;
                    String title = "";
                    Matcher tm = YT_TITLE.matcher(entry);
                    if (tm.find()) title = xmlUnescape(tm.group(1).trim());
                    if (title.length() == 0) title = "视频" + (out.size() + 1);
                    out.add(new String[]{title,
                            "https://www.youtube.com/watch?v=" + vid});
                }
            }
            ytPlaylistCache.put(listId,
                    new Object[]{out, System.currentTimeMillis()});
            SpiderLog.log("file-yt3-fix1 playlist expanded eps=" + out.size()
                    + " list=" + listId);
            return out.isEmpty() ? null : out;
        } catch (Throwable e) {
            SpiderLog.log("file-yt3-fix1 playlist rss fail err=" + e);
            return null;
        }
    }

    /** yt-java-fix1: 内置 Java 引擎展开合集，失败返回 null。 */
    private List<String[]> expandPlaylistByEngine(String listId) {
        try {
            String json = YoutubeEngine.detail("PL@@@" + listId);
            if (json == null || json.length() == 0) return null;
            JSONArray list = new JSONObject(json).optJSONArray("list");
            if (list == null || list.length() == 0) return null;
            String playUrl = list.optJSONObject(0) == null ? ""
                    : list.optJSONObject(0).optString("vod_play_url", "");
            if (playUrl.length() == 0) return null;
            // 多线路只取第一条
            int cut = playUrl.indexOf("$$$");
            if (cut >= 0) playUrl = playUrl.substring(0, cut);
            List<String[]> out = new ArrayList<String[]>();
            for (String ep : playUrl.split("#")) {
                if (ep == null || ep.trim().length() == 0) continue;
                int dollar = ep.lastIndexOf('$');
                if (dollar < 0) continue;
                String name = ep.substring(0, dollar).trim()
                        .replace("[", "").replace("]", "").trim();
                String u = ep.substring(dollar + 1).trim();
                if (u.startsWith("VD@@@")) {
                    u = "https://www.youtube.com/watch?v=" + u.substring(5);
                } else if (u.startsWith("PL@@@")) {
                    continue;
                }
                if (name.length() == 0) {
                    name = "\u89c6\u9891" + (out.size() + 1);
                }
                out.add(new String[]{name, u});
                if (out.size() >= 500) break;
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable e) {
            SpiderLog.log("yt-java-fix1 playlist engine fail err=" + e);
            return null;
        }
    }

    /** yt-java-fix1: 内置 Java 引擎解析油管播放，失败返回 null。 */
    private String playByEngine(String flag, String url) {
        try {
            String vid = youtubeVideoId(url);
            String watch = vid.length() > 0
                    ? "https://www.youtube.com/watch?v=" + vid : url;
            String json = YoutubeEngine.player(flag == null ? "" : flag, watch);
            if (json == null || json.length() == 0) return null;
            String u = new JSONObject(json).optString("url", "");
            if (u.length() == 0 || isYoutubeUrl(u)) {
                SpiderLog.log("yt-java-fix1 player empty url");
                return null;
            }
            SpiderLog.log("yt-java-fix1 player ok");
            return json;
        } catch (Throwable e) {
            SpiderLog.log("yt-java-fix1 player engine fail err=" + e);
            return null;
        }
    }

    private static String xmlUnescape(String t) {
        if (t == null) return "";
        String s = t.trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
            s = s.substring(9, s.length() - 3);
        }
        return s.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&amp;", "&").trim();
    }

    /**
     * file-yt2-fix1: 线路里全部油管源，非「推流」的排前面
     * （推流那个返回 127.0.0.1 本地服务地址，服务没起就 502）。
     */
    private List<Site> youtubeSites() {
        List<Site> out = new ArrayList<Site>();
        try {
            if (api == null || api.getConfig() == null
                    || api.getConfig().getSites() == null) return out;
            for (Site site : api.getConfig().getSites()) {
                if (site == null) continue;
                String hay = ((site.getApi() == null ? "" : site.getApi())
                        + " " + (site.getName() == null ? "" : site.getName())
                        + " " + (site.getKey() == null ? "" : site.getKey()))
                        .toLowerCase(Locale.US);
                if (hay.contains("filespider")) continue;
                if (hay.contains("\u6cb9\u7ba1") || hay.contains("youtube")) {
                    out.add(site);
                }
            }
        } catch (Throwable ignored) {}
        // 推流类排最后
        List<Site> sorted = new ArrayList<Site>();
        for (Site site : out) {
            String nm = site.getName() == null ? "" : site.getName();
            if (!nm.contains("\u63a8\u6d41")) sorted.add(site);
        }
        for (Site site : out) {
            String nm = site.getName() == null ? "" : site.getName();
            if (nm.contains("\u63a8\u6d41")) sorted.add(site);
        }
        return sorted;
    }

    private static boolean isLocalhostUrl(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.US);
        return low.startsWith("http://127.0.0.1")
                || low.startsWith("https://127.0.0.1")
                || low.startsWith("http://localhost")
                || low.startsWith("https://localhost");
    }

    @Override
    public String playerContent(String flag, String id,
            List<String> vipFlags) throws Exception {
        String url = id == null ? "" : id.replace("%23", "#");
        // file-yt-fix1: 文件/播放列表里的油管地址本地播不了，
        // 转交线路里的油管源解析直链（含字幕）；没有或失败就
        // parse=1 交播放器内置 WebView 嗅探。
        if (isYoutubeUrl(url)) {
            // file-yt5-fix1: 点的是合集集——只展开这一个
            // （快），播展开后的第一集。
            if (isYoutubePlaylist(url)) {
                List<String[]> eps = expandYoutubePlaylist(url);
                if (eps != null && !eps.isEmpty()) {
                    String first = eps.get(0)[1];
                    SpiderLog.log("file-yt5-fix1 playlist play first eps="
                            + eps.size() + " url=" + first);
                    String firstJson = playByEngine(flag, first);
                    if (firstJson != null) return firstJson;
                    url = first;
                }
            }
            // yt-java-fix1: 内置引擎优先，失败再转交/嗅探
            String engineJson = playByEngine(flag, url);
            if (engineJson != null) return engineJson;
            String delegated = null;
            try {
                delegated = delegateYoutube(url);
            } catch (Throwable e) {
                // file-yt3-fix1: jar 转交抛什么都不能崩，走嗅探兜底
                SpiderLog.log("file-yt3-fix1 delegate throwable err=" + e);
            }
            if (delegated != null) return delegated;
            SpiderLog.log("file-yt-fix1 fallback parse=1 url=" + url);
            JSONObject yt = new JSONObject();
            yt.put("parse", 1);
            yt.put("url", url);
            return yt.toString();
        }
        JSONObject obj = new JSONObject();
        obj.put("parse", 0);
        obj.put("url", (url.startsWith("http://") || url.startsWith("https://"))
                ? url : "file://" + url);
        return obj.toString();
    }

    private static boolean isYoutubeUrl(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.US);
        return low.contains("youtube.com/") || low.contains("youtu.be/")
                || low.contains("youtube-nocookie.com/");
    }

    /** 从油管链接抽 videoId（watch?v= / youtu.be/ / shorts/ / live/）。 */
    private static String youtubeVideoId(String url) {
        try {
            String u = url;
            int q = u.indexOf("v=");
            if (u.contains("youtube.com/watch") && q >= 0) {
                String rest = u.substring(q + 2);
                int amp = rest.indexOf('&');
                return amp >= 0 ? rest.substring(0, amp) : rest;
            }
            String[] marks = {"youtu.be/", "youtube.com/shorts/",
                    "youtube.com/live/", "youtube.com/embed/"};
            for (String m : marks) {
                int i = u.indexOf(m);
                if (i >= 0) {
                    String rest = u.substring(i + m.length());
                    int cut = rest.length();
                    for (char c : new char[]{'?', '&', '/', '#'}) {
                        int p = rest.indexOf(c);
                        if (p >= 0 && p < cut) cut = p;
                    }
                    return rest.substring(0, cut);
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /**
     * file-yt-fix1: 在当前线路找油管源（api/name/key 含油管或
     * youtube），调它的 playerContent。先传完整链接，拿不到再传
     * videoId。结果必须带非油管页面的 url 才算成功。
     * 嵌套调用 SiteApi.playerContent 不持锁（getSpider 的
     * synchronized 只在建实例时短暂持有），不会死锁；缓存键
     * 按 site 区分，不会和文件源自己的调用互相等。
     */
    private String delegateYoutube(String url) {
        try {
            List<Site> sites = youtubeSites();
            if (sites.isEmpty()) {
                SpiderLog.log("file-yt2-fix1 no youtube site in line");
                return null;
            }
            String vid = youtubeVideoId(url);
            String[] tries = vid.length() > 0 && !vid.equals(url)
                    ? new String[]{url, vid} : new String[]{url};
            for (Site ytSite : sites) {
                for (String tryId : tries) {
                    SpiderLog.log("file-yt3-fix1 delegate site="
                            + ytSite.getKey() + " id=" + tryId);
                    String json = null;
                    try {
                        json = api.playerContent(ytSite.getKey(), "",
                                tryId, "[]", true);
                    } catch (Throwable e) {
                        // file-yt3-fix1: 单个油管源崩了试下一个
                        SpiderLog.log("file-yt3-fix1 delegate throwable site="
                                + ytSite.getKey() + " err=" + e);
                        continue;
                    }
                    if (json == null || json.length() == 0) continue;
                    try {
                        JSONObject o = new JSONObject(json);
                        String playUrl = o.optString("url", "");
                        // file-yt2-fix1: 本地推流地址服务没起必 502，跳过
                        if (isLocalhostUrl(playUrl)) {
                            SpiderLog.log("file-yt2-fix1 skip localhost site="
                                    + ytSite.getKey());
                            continue;
                        }
                        if (playUrl.length() > 0 && !isYoutubeUrl(playUrl)) {
                            SpiderLog.log("file-yt2-fix1 delegate ok site="
                                    + ytSite.getKey());
                            return json;
                        }
                    } catch (Throwable parseErr) {
                        SpiderLog.log("file-yt2-fix1 delegate bad json err="
                                + parseErr);
                    }
                }
            }
            SpiderLog.log("file-yt2-fix1 delegate empty all sites");
        } catch (Throwable e) {
            SpiderLog.log("file-yt2-fix1 delegate fail err=" + e);
        }
        return null;
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg)
            throws Exception {
        JSONArray list = new JSONArray();
        String kw = key == null ? "" : key.trim().toLowerCase(Locale.US);
        if (kw.length() > 0) {
            searchDir(new File(rootDir), kw, 0, list);
        }
        JSONObject obj = new JSONObject();
        obj.put("list", list);
        obj.put("page", 1);
        obj.put("pagecount", 1);
        return obj.toString();
    }

    /** 递归按文件名搜，深度上限 4、结果上限 100，防大目录卡住。 */
    private void searchDir(File dir, String kw, int depth, JSONArray out)
            throws Exception {
        if (depth > 4 || out.length() >= 100) return;
        File[] files = listSorted(dir);
        if (files == null) return;
        for (File f : files) {
            if (out.length() >= 100) return;
            if (f.isDirectory()) {
                searchDir(f, kw, depth + 1, out);
            } else if ((isVideo(f) || isPlaylist(f))
                    && !"zx.json".equalsIgnoreCase(f.getName())
                    && f.getName().toLowerCase(Locale.US).contains(kw)) {
                out.put(vod(f));
            }
        }
    }
}
