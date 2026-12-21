package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * play-history-fix1: 影视播放历史。JSON 存 SharedPreferences，
 * 最多 100 条，按 siteKey+vodId 去重（vodId 空时 siteKey+title），
 * 最新在前。播放页每 10 秒和暂停/退出时写入。
 */
public final class PlayHistory {

    private static final String PREF = "play_history";
    private static final String KEY = "items";
    private static final int MAX = 100;

    public static final class Item {
        public String siteKey = "";
        // source-name-fix1: 源显示名（记录时定格，旧记录靠 displayName 兜底）
        public String siteName = "";
        public String vodId = "";
        public String title = "";
        public String poster = "";
        public String flag = "";
        public int epIndex = 0;
        public String epName = "";
        // play-history-fix2: 集地址/ID，续播先按它匹配（集号会因详情截断错位）
        public String epUrl = "";
        public long posMs = 0;
        public long durMs = 0;
        public long ts = 0;

        /** source-name-fix1: 显示用源名；没存过就用 siteKey 的文件名部分。 */
        public String displayName() {
            if (siteName != null && siteName.trim().length() > 0) return siteName.trim();
            return fallbackName(siteKey);
        }

        public static String fallbackName(String key) {
            if (key == null) return "";
            String k = key.trim();
            int slash = Math.max(k.lastIndexOf('/'), k.lastIndexOf('\\'));
            if (slash >= 0 && slash + 1 < k.length()) k = k.substring(slash + 1);
            if (k.endsWith(".py") || k.endsWith(".js")) k = k.substring(0, k.length() - 3);
            return k;
        }

        String dedupeKey() {
            if (vodId != null && vodId.length() > 0) return siteKey + "|" + vodId;
            return siteKey + "|t|" + title;
        }
    }

    /** source-name-fix2: 外层入口，详情/播放页直接调 PlayHistory.fallbackName。 */
    public static String fallbackName(String key) {
        return Item.fallbackName(key);
    }

    private PlayHistory() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static synchronized List<Item> list(Context ctx) {
        List<Item> out = new ArrayList<Item>();
        try {
            String raw = prefs(ctx).getString(KEY, "[]");
            JSONArray arr = new JSONArray(raw == null ? "[]" : raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Item it = new Item();
                it.siteKey = o.optString("siteKey", "");
                it.siteName = o.optString("siteName", ""); // source-name-fix1
                it.vodId = o.optString("vodId", "");
                it.title = o.optString("title", "");
                it.poster = o.optString("poster", "");
                it.flag = o.optString("flag", "");
                it.epIndex = o.optInt("epIndex", 0);
                it.epName = o.optString("epName", "");
                it.epUrl = o.optString("epUrl", "");
                it.posMs = o.optLong("posMs", 0);
                it.durMs = o.optLong("durMs", 0);
                it.ts = o.optLong("ts", 0);
                out.add(it);
            }
        } catch (Throwable e) {
            SpiderLog.log("play-history-fix1 list fail " + e);
        }
        return out;
    }

    private static synchronized void saveAll(Context ctx, List<Item> items) {
        try {
            JSONArray arr = new JSONArray();
            for (int i = 0; i < items.size() && i < MAX; i++) {
                Item it = items.get(i);
                JSONObject o = new JSONObject();
                o.put("siteKey", it.siteKey);
                o.put("siteName", it.siteName == null ? "" : it.siteName); // source-name-fix1
                o.put("vodId", it.vodId);
                o.put("title", it.title);
                o.put("poster", it.poster);
                o.put("flag", it.flag);
                o.put("epIndex", it.epIndex);
                o.put("epName", it.epName);
                o.put("epUrl", it.epUrl == null ? "" : it.epUrl);
                o.put("posMs", it.posMs);
                o.put("durMs", it.durMs);
                o.put("ts", it.ts);
                arr.put(o);
            }
            prefs(ctx).edit().putString(KEY, arr.toString()).apply();
        } catch (Throwable e) {
            SpiderLog.log("play-history-fix1 save fail " + e);
        }
    }

    /** 记录一次播放进度；同片旧记录移除后置顶。 */
    public static synchronized void record(Context ctx, Item item) {
        if (ctx == null || item == null) return;
        if ((item.title == null || item.title.length() == 0)
                && (item.vodId == null || item.vodId.length() == 0)) return;
        item.ts = System.currentTimeMillis();
        List<Item> items = list(ctx);
        String key = item.dedupeKey();
        for (int i = items.size() - 1; i >= 0; i--) {
            if (key.equals(items.get(i).dedupeKey())) items.remove(i);
        }
        items.add(0, item);
        saveAll(ctx, items);
        SpiderLog.log("source-name-fix1 record site=" + item.displayName() + " title=" + item.title
                + " ep=" + item.epIndex + " epName=" + item.epName
                + " epUrl=" + item.epUrl + " posMs=" + item.posMs
                + " durMs=" + item.durMs + " total=" + items.size());
    }

    public static synchronized void remove(Context ctx, Item item) {
        if (ctx == null || item == null) return;
        List<Item> items = list(ctx);
        String key = item.dedupeKey();
        for (int i = items.size() - 1; i >= 0; i--) {
            if (key.equals(items.get(i).dedupeKey())) items.remove(i);
        }
        saveAll(ctx, items);
    }

    public static synchronized void clear(Context ctx) {
        if (ctx == null) return;
        prefs(ctx).edit().remove(KEY).apply();
        SpiderLog.log("play-history-fix1 clear");
    }
}
