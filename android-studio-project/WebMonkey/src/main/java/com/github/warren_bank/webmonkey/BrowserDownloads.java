package com.github.warren_bank.webmonkey;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 浏览器下载记录：存在 SharedPreferences "browser_downloads" 里，
 * 一条就是 {id, fileName, url, time}，最新的在最前。跟历史记录
 * （BrowserHistory）同一套存法。id 是系统 DownloadManager 的下载
 * 编号，状态/进度/文件位置都拿这个 id 去 DownloadManager 查，
 * 这里只记“下过什么”，不记状态，免得两边对不上。
 * 记录点在 WmDownloadListener（网页里点下载链接时），
 * 入口是浏览器菜单“下载管理”，打开 BrowserDownloadsActivity。
 * 注意：长按存图（BrowserActivity_Base.saveImage）不记在这里，
 * 它有自己的完成通知，文件也在系统下载目录里。
 */
public final class BrowserDownloads {
    private BrowserDownloads() {}

    private static final String PREFS = "browser_downloads";
    private static final String KEY_LIST = "list";
    private static final int MAX = 200;

    public static final class Entry {
        public final long id;
        public final String fileName;
        public final String url;
        public final long time;
        public Entry(long id, String fileName, String url, long time) {
            this.id = id;
            this.fileName = fileName;
            this.url = url;
            this.time = time;
        }
    }

    public static List<Entry> load(Context ctx) {
        List<Entry> out = new ArrayList<Entry>();
        try {
            String s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, null);
            if (s == null || s.length() == 0) return out;
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                long id = o.optLong("id", -1);
                if (id < 0) continue;
                out.add(new Entry(id, o.optString("fileName", "download"),
                        o.optString("url", ""), o.optLong("time", 0)));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static void save(Context ctx, List<Entry> list) {
        try {
            JSONArray a = new JSONArray();
            for (Entry e : list) {
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("fileName", e.fileName);
                o.put("url", e.url);
                o.put("time", e.time);
                a.put(o);
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LIST, a.toString()).apply();
        } catch (Throwable ignored) {}
    }

    /**
     * 记一条下载：最新的放最前。超过 200 条删最旧的记录——
     * 只删记录，文件不动（文件在系统下载目录里，归系统管）。
     */
    public static void record(Context ctx, long id, String fileName, String url) {
        if (ctx == null || id < 0) return;
        List<Entry> list = load(ctx);
        String name = (fileName == null || fileName.length() == 0) ? "download" : fileName;
        list.add(0, new Entry(id, name, url == null ? "" : url, System.currentTimeMillis()));
        while (list.size() > MAX) list.remove(list.size() - 1);
        save(ctx, list);
    }

    /** 删一条记录（只删记录，文件和 DownloadManager 那边都不动）。 */
    public static void remove(Context ctx, long id) {
        List<Entry> list = load(ctx);
        boolean changed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id == id) { list.remove(i); changed = true; }
        }
        if (changed) save(ctx, list);
    }

    /** 清空全部记录（只清记录，文件保留，正在下载的也不会停）。 */
    public static void clear(Context ctx) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_LIST).apply();
        } catch (Throwable ignored) {}
    }
}
