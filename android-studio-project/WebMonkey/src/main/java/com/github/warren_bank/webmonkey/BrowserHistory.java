package com.github.warren_bank.webmonkey;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 浏览器历史记录：存在 SharedPreferences "browser_history" 里，
 * 一条就是 {title, url, time}，最新的在最前。跟收藏（BrowserBookmarks）
 * 同一套存法，不用数据库，够用。
 * 记录点在 WmScriptBrowserWebViewClient_Base 的页面回调里，
 * 入口是浏览器菜单“历史记录”，打开 BrowserHistoryActivity。
 */
public final class BrowserHistory {
    private BrowserHistory() {}

    private static final String PREFS = "browser_history";
    private static final String KEY_LIST = "list";
    private static final int MAX = 500;

    public static final class Entry {
        public final String title;
        public final String url;
        public final long time;
        public Entry(String title, String url, long time) {
            this.title = title;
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
                String url = o.optString("url", "");
                if (url.length() == 0) continue;
                out.add(new Entry(o.optString("title", url), url, o.optLong("time", 0)));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static void save(Context ctx, List<Entry> list) {
        try {
            JSONArray a = new JSONArray();
            for (Entry e : list) {
                JSONObject o = new JSONObject();
                o.put("title", e.title);
                o.put("url", e.url);
                o.put("time", e.time);
                a.put(o);
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LIST, a.toString()).apply();
        } catch (Throwable ignored) {}
    }

    /**
     * 记一条历史：只记 http/https；同网址去重，移到最前并更新时间；
     * 标题给了就更新标题，没给（null/空）就保留旧标题，新条目先用网址
     * 兜底（单页应用跳转时标题还没到，先记网址，页面加载完再补标题）。
     * 超过 500 条删最旧的。
     */
    public static void record(Context ctx, String title, String url) {
        if (ctx == null || url == null) return;
        String lower = url.toLowerCase(Locale.US);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return;
        List<Entry> list = load(ctx);
        // 网址变化和页面加载完会连着记两次同一个网址：已经在最前、
        // 标题也没变、又是刚记的，就不用重复写了。
        if (!list.isEmpty() && list.get(0).url.equals(url)) {
            Entry first = list.get(0);
            boolean titleSame = (title == null || title.length() == 0)
                    || title.equals(first.title);
            if (titleSame && System.currentTimeMillis() - first.time < 10000) return;
        }
        String oldTitle = null;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) {
                oldTitle = list.get(i).title;
                list.remove(i);
            }
        }
        String t = title;
        if (t == null || t.length() == 0) t = oldTitle;
        if (t == null || t.length() == 0) t = url;
        list.add(0, new Entry(t, url, System.currentTimeMillis()));
        while (list.size() > MAX) list.remove(list.size() - 1);
        save(ctx, list);
    }

    public static void remove(Context ctx, String url) {
        if (url == null) return;
        List<Entry> list = load(ctx);
        boolean changed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) { list.remove(i); changed = true; }
        }
        if (changed) save(ctx, list);
    }

    public static void clear(Context ctx) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_LIST).apply();
        } catch (Throwable ignored) {}
    }

    /** 按标题/网址过滤（不分大小写）；关键词为空返回全部。 */
    public static List<Entry> search(Context ctx, String keyword) {
        List<Entry> all = load(ctx);
        if (keyword == null || keyword.trim().length() == 0) return all;
        String kw = keyword.trim().toLowerCase(Locale.US);
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : all) {
            if (e.title.toLowerCase(Locale.US).contains(kw)
                    || e.url.toLowerCase(Locale.US).contains(kw)) {
                out.add(e);
            }
        }
        return out;
    }
}
