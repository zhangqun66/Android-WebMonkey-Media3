package com.github.warren_bank.webmonkey;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 浏览器收藏（书签）：存在 SharedPreferences "browser_bookmarks" 里，
 * 一条就是 {title, url, time, folder}。不用数据库，够用。
 * 菜单“收藏当前页”往里加，“收藏管理”打开 BrowserBookmarkActivity。
 *
 * 文件夹（P2-4）：folder 空字符串 = 未分类。旧数据没有 folder
 * 字段，读的时候 optString 兜底成未分类，完全向后兼容。
 * 导入导出也在这个类：JSON 是我们自己的格式，HTML 是 Netscape
 * 书签格式（Chrome 能导入，文件夹用 H3 分组）。
 */
public final class BrowserBookmarks {
    private BrowserBookmarks() {}

    private static final String PREFS = "browser_bookmarks";
    private static final String KEY_LIST = "list";

    public static final class Bookmark {
        public final String title;
        public final String url;
        public final long time;
        /** 文件夹名，空字符串 = 未分类。 */
        public final String folder;
        public Bookmark(String title, String url, long time) {
            this(title, url, time, "");
        }
        public Bookmark(String title, String url, long time, String folder) {
            this.title = title;
            this.url = url;
            this.time = time;
            this.folder = (folder == null) ? "" : folder.trim();
        }
    }

    public static List<Bookmark> load(Context ctx) {
        List<Bookmark> out = new ArrayList<Bookmark>();
        try {
            String s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, null);
            if (s == null || s.length() == 0) return out;
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String url = o.optString("url", "");
                if (url.length() == 0) continue;
                // 旧数据没有 folder 字段，optString 兜底成未分类。
                out.add(new Bookmark(o.optString("title", url), url,
                        o.optLong("time", 0), o.optString("folder", "")));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static void save(Context ctx, List<Bookmark> list) {
        try {
            JSONArray a = new JSONArray();
            for (Bookmark b : list) {
                JSONObject o = new JSONObject();
                o.put("title", b.title);
                o.put("url", b.url);
                o.put("time", b.time);
                o.put("folder", b.folder);
                a.put(o);
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LIST, a.toString()).apply();
        } catch (Throwable ignored) {}
    }

    /** 已收藏过返回 false（不重复加）。 */
    public static boolean add(Context ctx, String title, String url) {
        return add(ctx, title, url, "");
    }

    /** 已收藏过返回 false（不重复加）；想改文件夹用 moveToFolder。 */
    public static boolean add(Context ctx, String title, String url, String folder) {
        if (url == null || url.length() == 0) return false;
        List<Bookmark> list = load(ctx);
        for (Bookmark b : list) if (b.url.equals(url)) return false;
        if (title == null || title.length() == 0) title = url;
        list.add(0, new Bookmark(title, url, System.currentTimeMillis(), folder));
        save(ctx, list);
        return true;
    }

    public static void remove(Context ctx, String url) {
        if (url == null) return;
        List<Bookmark> list = load(ctx);
        boolean changed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) { list.remove(i); changed = true; }
        }
        if (changed) save(ctx, list);
    }

    public static boolean exists(Context ctx, String url) {
        return find(ctx, url) != null;
    }

    /** 按网址找一条，没有返回 null。 */
    public static Bookmark find(Context ctx, String url) {
        if (url == null) return null;
        for (Bookmark b : load(ctx)) if (b.url.equals(url)) return b;
        return null;
    }

    /** 按原网址找到并替换（标题和网址都能改，文件夹保持不变）。 */
    public static void update(Context ctx, String oldUrl, String newTitle, String newUrl) {
        Bookmark old = find(ctx, oldUrl);
        update(ctx, oldUrl, newTitle, newUrl, old == null ? "" : old.folder);
    }

    /** 按原网址找到并替换（标题、网址、文件夹都能改）。 */
    public static void update(Context ctx, String oldUrl, String newTitle, String newUrl, String folder) {
        if (oldUrl == null) return;
        if (newUrl == null || newUrl.length() == 0) return;
        if (newTitle == null || newTitle.length() == 0) newTitle = newUrl;
        List<Bookmark> list = load(ctx);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(oldUrl)) {
                list.set(i, new Bookmark(newTitle, newUrl, list.get(i).time, folder));
                break;
            }
        }
        save(ctx, list);
    }

    // ---- 文件夹（P2-4） ----

    /** 现有文件夹名（不含未分类），按名字排序。 */
    public static List<String> folders(Context ctx) {
        Set<String> set = new HashSet<String>();
        for (Bookmark b : load(ctx)) {
            if (b.folder.length() > 0) set.add(b.folder);
        }
        List<String> out = new ArrayList<String>(set);
        Collections.sort(out);
        return out;
    }

    /** 把一条书签移到文件夹（空 = 未分类）。找不到返回 false。 */
    public static boolean moveToFolder(Context ctx, String url, String folder) {
        if (url == null) return false;
        List<Bookmark> list = load(ctx);
        for (int i = 0; i < list.size(); i++) {
            Bookmark b = list.get(i);
            if (b.url.equals(url)) {
                list.set(i, new Bookmark(b.title, b.url, b.time, folder));
                save(ctx, list);
                return true;
            }
        }
        return false;
    }

    /** 文件夹改名（里面书签跟着改）。新名为空或没这个文件夹返回 false。 */
    public static boolean renameFolder(Context ctx, String oldName, String newName) {
        if (oldName == null || oldName.length() == 0) return false;
        if (newName == null || newName.trim().length() == 0) return false;
        newName = newName.trim();
        List<Bookmark> list = load(ctx);
        boolean changed = false;
        for (int i = 0; i < list.size(); i++) {
            Bookmark b = list.get(i);
            if (b.folder.equals(oldName)) {
                list.set(i, new Bookmark(b.title, b.url, b.time, newName));
                changed = true;
            }
        }
        if (changed) save(ctx, list);
        return changed;
    }

    /** 删除文件夹：里面的书签移回未分类，不删书签。返回移回的条数。 */
    public static int deleteFolder(Context ctx, String name) {
        if (name == null || name.length() == 0) return 0;
        List<Bookmark> list = load(ctx);
        int moved = 0;
        for (int i = 0; i < list.size(); i++) {
            Bookmark b = list.get(i);
            if (b.folder.equals(name)) {
                list.set(i, new Bookmark(b.title, b.url, b.time, ""));
                moved++;
            }
        }
        if (moved > 0) save(ctx, list);
        return moved;
    }

    // ---- 导入导出（P2-4） ----

    /** 导出成我们自己的 JSON 格式。 */
    public static String exportJson(Context ctx) {
        try {
            JSONArray a = new JSONArray();
            for (Bookmark b : load(ctx)) {
                JSONObject o = new JSONObject();
                o.put("title", b.title);
                o.put("url", b.url);
                o.put("time", b.time);
                o.put("folder", b.folder);
                a.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("bookmarks", a);
            return root.toString(2);
        } catch (Throwable e) {
            return "{\"version\":1,\"bookmarks\":[]}";
        }
    }

    /** 导出成 Netscape 书签 HTML（Chrome 能导入，文件夹 H3 分组）。 */
    public static String exportHtml(Context ctx) {
        List<Bookmark> list = load(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n");
        sb.append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n");
        sb.append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n");
        // 未分类的放最前面，文件夹按名字分组跟在后面。
        for (Bookmark b : list) {
            if (b.folder.length() == 0) appendHtmlItem(sb, b, "    ");
        }
        for (String folder : folders(ctx)) {
            sb.append("    <DT><H3>").append(escapeHtml(folder)).append("</H3>\n");
            sb.append("    <DL><p>\n");
            for (Bookmark b : list) {
                if (b.folder.equals(folder)) appendHtmlItem(sb, b, "        ");
            }
            sb.append("    </DL><p>\n");
        }
        sb.append("</DL><p>\n");
        return sb.toString();
    }

    private static void appendHtmlItem(StringBuilder sb, Bookmark b, String indent) {
        sb.append(indent).append("<DT><A HREF=\"").append(escapeHtml(b.url)).append("\"");
        if (b.time > 0) sb.append(" ADD_DATE=\"").append(b.time / 1000).append("\"");
        sb.append(">").append(escapeHtml(b.title)).append("</A>\n");
    }

    /**
     * 导入书签文件内容（JSON 或 HTML 自动认），按网址去重合并：
     * 已有的跳过（不覆盖标题/文件夹），新的加进来。
     * 返回 {新增条数, 跳过条数}；格式认不出返回 null。
     */
    public static int[] importData(Context ctx, String content) {
        if (content == null) return null;
        String s = content.trim();
        if (s.length() == 0) return null;
        List<Bookmark> incoming;
        if (s.startsWith("{") || s.startsWith("[")) {
            incoming = parseJson(s);
        } else if (s.toLowerCase().contains("<a ") || s.toLowerCase().contains("<dt>")) {
            incoming = parseHtml(s);
        } else {
            return null;
        }
        if (incoming == null) return null;
        List<Bookmark> list = load(ctx);
        Set<String> urls = new HashSet<String>();
        for (Bookmark b : list) urls.add(b.url);
        int added = 0;
        int skipped = 0;
        // 倒序加，导入文件里的顺序在列表里保持（新加的在前面）。
        for (int i = incoming.size() - 1; i >= 0; i--) {
            Bookmark b = incoming.get(i);
            if (b.url.length() == 0 || urls.contains(b.url)) {
                skipped++;
                continue;
            }
            urls.add(b.url);
            long time = b.time > 0 ? b.time : System.currentTimeMillis();
            list.add(0, new Bookmark(b.title, b.url, time, b.folder));
            added++;
        }
        if (added > 0) save(ctx, list);
        return new int[]{added, skipped};
    }

    private static List<Bookmark> parseJson(String s) {
        try {
            JSONArray a;
            if (s.startsWith("[")) {
                a = new JSONArray(s);
            } else {
                a = new JSONObject(s).optJSONArray("bookmarks");
                if (a == null) return null;
            }
            List<Bookmark> out = new ArrayList<Bookmark>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String url = o.optString("url", "").trim();
                if (url.length() == 0) continue;
                String title = o.optString("title", url);
                out.add(new Bookmark(title, url, o.optLong("time", 0),
                        o.optString("folder", "")));
            }
            return out;
        } catch (Throwable e) {
            return null;
        }
    }

    // Netscape 书签 HTML：H3 是文件夹名，后面的 DL 里是它的条目；
    // DL 嵌套用栈记当前文件夹，</DL> 弹栈。Chrome 导出的就是这个格式。
    private static final Pattern HTML_TOKEN = Pattern.compile(
            "<DT>\\s*<H3[^>]*>(.*?)</H3>"
                    + "|<DT>\\s*<A\\s+[^>]*HREF\\s*=\\s*\"([^\"]*)\"[^>]*>(.*?)</A>"
                    + "|<DL\\b[^>]*>"
                    + "|</DL\\s*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static List<Bookmark> parseHtml(String s) {
        List<Bookmark> out = new ArrayList<Bookmark>();
        List<String> stack = new ArrayList<String>();
        String pendingFolder = null;
        Matcher m = HTML_TOKEN.matcher(s);
        while (m.find()) {
            String token = m.group(0);
            String lower = token.toLowerCase();
            if (m.group(1) != null) {
                pendingFolder = decodeHtml(m.group(1)).trim();
            } else if (m.group(2) != null) {
                String url = decodeHtml(m.group(2)).trim();
                String title = decodeHtml(m.group(3)).trim();
                if (url.length() == 0) continue;
                if (title.length() == 0) title = url;
                String folder = stack.isEmpty() ? "" : stack.get(stack.size() - 1);
                out.add(new Bookmark(title, url, 0, folder));
            } else if (lower.startsWith("<dl")) {
                stack.add(pendingFolder == null ? "" : pendingFolder);
                pendingFolder = null;
            } else if (lower.startsWith("</dl")) {
                if (!stack.isEmpty()) stack.remove(stack.size() - 1);
            }
        }
        return out;
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String decodeHtml(String s) {
        if (s == null) return "";
        String out = s.replaceAll("<[^>]+>", "");
        out = out.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&");
        return out;
    }
}
