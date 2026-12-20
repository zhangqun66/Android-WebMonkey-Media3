package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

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

    public void setApi(SiteApi api) {
        this.api = api;
    }

    @Override
    public void init(Context context, String extend) throws Exception {
        if (context != null) appContext = context.getApplicationContext();
        if (extend != null && extend.trim().length() > 0) {
            rootDir = extend.trim();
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
        return ".m3u".equals(ext) || ".m3u8".equals(ext);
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
            if (f.isDirectory() || isVideo(f) || isPlaylist(f)) {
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
        File dir = (tid == null || tid.length() == 0)
                ? new File(rootDir) : new File(tid);
        JSONObject obj = new JSONObject();
        obj.put("list", dirItems(dir));
        obj.put("page", 1);
        obj.put("pagecount", 1);
        obj.put("limit", 0);
        obj.put("total", 0);
        return obj.toString();
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        String id = (ids == null || ids.isEmpty()) ? "" : ids.get(0);
        File f = new File(id == null ? "" : id);
        JSONObject v = new JSONObject();
        v.put("vod_id", id);
        v.put("vod_name", baseName(f.getName()));
        v.put("vod_pic", "");
        v.put("vod_play_from", "本地文件");
        StringBuilder eps = new StringBuilder();
        if (isPlaylist(f)) {
            List<String[]> channels = parsePlaylist(f);
            for (String[] ch : channels) {
                if (eps.length() > 0) eps.append('#');
                eps.append(epName(ch[0])).append('$').append(epUrl(ch[1]));
            }
            v.put("vod_remarks", channels.size() + " 个频道");
            v.put("vod_content", f.getAbsolutePath());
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

    @Override
    public String playerContent(String flag, String id,
            List<String> vipFlags) throws Exception {
        String url = id == null ? "" : id.replace("%23", "#");
        // file-yt-fix1: 文件/播放列表里的油管地址本地播不了，
        // 转交线路里的油管源解析直链（含字幕）；没有或失败就
        // parse=1 交播放器内置 WebView 嗅探。
        if (isYoutubeUrl(url)) {
            String delegated = delegateYoutube(url);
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
            if (api == null || api.getConfig() == null
                    || api.getConfig().getSites() == null) {
                SpiderLog.log("file-yt-fix1 no api/config");
                return null;
            }
            Site ytSite = null;
            for (Site site : api.getConfig().getSites()) {
                if (site == null) continue;
                String hay = ((site.getApi() == null ? "" : site.getApi())
                        + " " + (site.getName() == null ? "" : site.getName())
                        + " " + (site.getKey() == null ? "" : site.getKey()))
                        .toLowerCase(Locale.US);
                if (hay.contains("filespider")) continue;
                if (hay.contains("\u6cb9\u7ba1") || hay.contains("youtube")) {
                    ytSite = site;
                    break;
                }
            }
            if (ytSite == null) {
                SpiderLog.log("file-yt-fix1 no youtube site in line");
                return null;
            }
            String vid = youtubeVideoId(url);
            String[] tries = vid.length() > 0 && !vid.equals(url)
                    ? new String[]{url, vid} : new String[]{url};
            for (String tryId : tries) {
                SpiderLog.log("file-yt-fix1 delegate site=" + ytSite.getKey()
                        + " id=" + tryId);
                String json = api.playerContent(ytSite.getKey(), "",
                        tryId, "[]", true);
                if (json == null || json.length() == 0) continue;
                try {
                    JSONObject o = new JSONObject(json);
                    String playUrl = o.optString("url", "");
                    if (playUrl.length() > 0 && !isYoutubeUrl(playUrl)) {
                        SpiderLog.log("file-yt-fix1 delegate ok site="
                                + ytSite.getKey());
                        return json;
                    }
                } catch (Throwable parseErr) {
                    SpiderLog.log("file-yt-fix1 delegate bad json err="
                            + parseErr);
                }
            }
            SpiderLog.log("file-yt-fix1 delegate empty site=" + ytSite.getKey());
        } catch (Throwable e) {
            SpiderLog.log("file-yt-fix1 delegate fail err=" + e);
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
                    && f.getName().toLowerCase(Locale.US).contains(kw)) {
                out.put(vod(f));
            }
        }
    }
}
