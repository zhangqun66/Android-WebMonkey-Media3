package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * 浮窗搜索（Fuchuang / FloatAssistant）的宿主适配器。
 * 移植自 sojar 的 ExperimentUiSpider 宿主接口（fcSearch / fcSearchPage /
 * fcHome / fcCategory / fcDetail / fcGroupedSources / fcCurrentSourceKey /
 * fcCurrentSourceName / fcOpenDetail / fcSwitchSourceOne），实现改成调
 * WebMonkey 自己的 SiteApi（线路/py/js/采集源/xl 五组统一走它）+
 * SpiderDetailActivity + SpiderSources。
 *
 * 当前源存在静态字段里：SpiderHomeActivity 切源时（loadHome 里源定下来后）
 * 调 setCurrentSource 同步；浮窗里换源调 fcSwitchSourceOne，也会写回
 * SpiderSources 的上次选中，下次回首页显示新源。
 *
 * 注意：fc* 里调 SiteApi 的方法（searchContent/homeContent/categoryContent/
 * detailContent/playerContent）只能在后台线程调——SpiderHelper.getApi 会等
 * SpiderRuntime 初始化（最多 5 秒）。Fuchuang/FloatAssistant 本来就是在
 * WORKER 线程里调这些方法，安全；不要在主线程直接调它们。
 */
public class WmFcHost {

    private final Context appCtx;

    private static volatile String currentSiteKey = "";
    private static volatile String currentSiteName = "";
    private static volatile String currentType = SpiderSources.TYPE_HOST;

    public WmFcHost(Context ctx) {
        appCtx = ctx == null ? null : ctx.getApplicationContext();
        // 默认源：上次选中的源。App.onCreate 时 SpiderRuntime 还没验证完，
        // 这里不调 getApi（会卡主线程），只读 SharedPreferences；
        // 读不到就留空，等 SpiderHomeActivity.loadHome 同步，或
        // fcGroupedSources 第一次调用时回落到第一个宿主源。
        try {
            String[] last = appCtx == null ? null : SpiderSources.getLastSelected(appCtx);
            if (last != null && last.length >= 2 && last[1] != null && last[1].length() > 0) {
                currentType = (last[0] == null || last[0].length() == 0)
                        ? SpiderSources.TYPE_HOST : last[0];
                currentSiteKey = last[1];
                currentSiteName = (last.length >= 3 && last[2] != null && last[2].length() > 0)
                        ? last[2] : last[1];
            }
        } catch (Throwable ignored) {
        }
    }

    /** SpiderHomeActivity 切源成功后同步当前源（loadHome 里源定下来后调）。 */
    public static void setCurrentSource(String key, String name, String type) {
        if (key != null) currentSiteKey = key;
        if (name != null) currentSiteName = name;
        if (type != null && type.length() > 0) currentType = type;
    }

    /** 当前源的 siteKey（浮窗搜/爬都用它）。 */
    public static String getCurrentSiteKey() {
        return currentSiteKey == null ? "" : currentSiteKey;
    }

    /** 当前源的名字。 */
    public static String getCurrentSiteName() {
        return currentSiteName == null ? "" : currentSiteName;
    }

    /** 当前源的类型（host/py/js/cj/xl）。 */
    public static String getCurrentType() {
        return currentType == null ? SpiderSources.TYPE_HOST : currentType;
    }

    private SiteApi api() {
        if (appCtx == null) return null;
        try {
            return SpiderHelper.getApi(appCtx);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String curKey() {
        return currentSiteKey == null ? "" : currentSiteKey;
    }

    // ------------------------------------------------------------------
    // 搜索 / 首页 / 分类 / 详情：直接透传给 SiteApi
    // ------------------------------------------------------------------

    public String fcSearch(String kw) {
        SiteApi a = api();
        if (a == null || curKey().length() == 0) return "{\"list\":[]}";
        try {
            return a.searchContent(curKey(), kw, false, "1");
        } catch (Throwable ignored) {
            return "{\"list\":[]}";
        }
    }

    public String fcSearchPage(String kw, int pg) {
        SiteApi a = api();
        if (a == null || curKey().length() == 0) return "{\"list\":[]}";
        try {
            return a.searchContent(curKey(), kw, false, String.valueOf(pg));
        } catch (Throwable ignored) {
            return "{\"list\":[]}";
        }
    }

    public String fcHome() {
        SiteApi a = api();
        if (a == null || curKey().length() == 0) return "{\"class\":[]}";
        try {
            return a.homeContent(curKey());
        } catch (Throwable ignored) {
            return "{\"class\":[]}";
        }
    }

    public String fcCategory(String tid, String pg) {
        SiteApi a = api();
        if (a == null || curKey().length() == 0) return "{\"list\":[]}";
        try {
            return a.categoryContent(curKey(), tid, pg == null ? "1" : pg, false, "{}");
        } catch (Throwable ignored) {
            return "{\"list\":[]}";
        }
    }

    public String fcDetail(String vodId) {
        SiteApi a = api();
        if (a == null || curKey().length() == 0) return "{\"list\":[]}";
        try {
            return a.detailContent(curKey(), vodId);
        } catch (Throwable ignored) {
            return "{\"list\":[]}";
        }
    }

    // ------------------------------------------------------------------
    // 爬取取播放地址：playerContent 解析成真正的播放地址
    // ------------------------------------------------------------------

    /** 解析一个分集地址：直链直接返回；分集 id 调 playerContent 解析。失败返回 ""。 */
    public String fcPlayUrl(String flag, String epId) {
        if (epId == null || epId.length() == 0) return "";
        String u = epId.trim();
        if (u.startsWith("http://") || u.startsWith("https://")) return u;
        SiteApi a = api();
        if (a == null || curKey().length() == 0) return "";
        try {
            String json = a.playerContent(curKey(), flag == null ? "" : flag, u, "[]");
            SpiderHelper.PlayInfo info = SpiderHelper.parsePlay(json);
            if (info != null && info.url != null && info.url.length() > 0) return info.url;
        } catch (Throwable ignored) {
        }
        return "";
    }

    // ------------------------------------------------------------------
    // 分组源列表：Fuchuang 解析的格式
    // {"currentType":..,"currentKey":..,"currentName":..,
    //  "groups":[{"type":..,"typeName":..,"sites":[{"key":..,"name":..}]}]}
    // ------------------------------------------------------------------

    public String fcGroupedSources() {
        try {
            SiteApi a = null;
            try {
                a = api();
            } catch (Throwable ignored) {
            }
            List<Site> hostSites = null;
            if (a != null && a.getConfig() != null) {
                try {
                    hostSites = a.getConfig().getSites();
                } catch (Throwable ignored) {
                }
            }
            List<SpiderSources.Group> groups = null;
            if (appCtx != null) {
                try {
                    groups = SpiderSources.scanGroups(appCtx, hostSites);
                } catch (Throwable ignored) {
                }
            }
            // 当前源还是空时，回落到第一个宿主源（首次打开浮窗、又没进过首页的情况）。
            if (curKey().length() == 0 && groups != null) {
                for (SpiderSources.Group g : groups) {
                    if (g == null || !SpiderSources.TYPE_HOST.equals(g.type)) continue;
                    if (g.sites == null || g.sites.isEmpty()) continue;
                    SpiderSources.Source s = g.sites.get(0);
                    if (s != null && s.key != null && s.key.length() > 0) {
                        setCurrentSource(s.key, s.name, SpiderSources.TYPE_HOST);
                    }
                    break;
                }
            }
            JSONObject root = new JSONObject();
            root.put("currentType", getCurrentType());
            root.put("currentKey", curKey());
            root.put("currentName", getCurrentSiteName());
            JSONArray ga = new JSONArray();
            if (groups != null) {
                for (SpiderSources.Group g : groups) {
                    if (g == null) continue;
                    JSONObject go = new JSONObject();
                    go.put("type", g.type == null ? "" : g.type);
                    go.put("typeName", g.typeName == null ? "" : g.typeName);
                    JSONArray sa = new JSONArray();
                    if (g.sites != null) {
                        for (SpiderSources.Source s : g.sites) {
                            if (s == null || s.key == null) continue;
                            JSONObject so = new JSONObject();
                            so.put("key", s.key);
                            so.put("name", s.name == null ? s.key : s.name);
                            sa.put(so);
                        }
                    }
                    go.put("sites", sa);
                    ga.put(go);
                }
            }
            root.put("groups", ga);
            return root.toString();
        } catch (Throwable ignored) {
            return "{\"groups\":[]}";
        }
    }

    public String fcCurrentSourceKey() {
        return curKey();
    }

    public String fcCurrentSourceName() {
        String n = getCurrentSiteName();
        return n.length() > 0 ? n : curKey();
    }

    // ------------------------------------------------------------------
    // 打开详情 / 换源
    // ------------------------------------------------------------------

    /** 点搜索结果：跳 SpiderDetailActivity（它读 siteKey/vodId/vodName/vodPic）。 */
    public void fcOpenDetail(Activity act, String id, String name, String pic) {
        if (act == null || act.isFinishing()) return;
        try {
            Intent in = new Intent(act, SpiderDetailActivity.class);
            in.putExtra("siteKey", curKey());
            in.putExtra("vodId", id == null ? "" : id);
            in.putExtra("vodName", name == null ? "" : name);
            in.putExtra("vodPic", pic == null ? "" : pic);
            act.startActivity(in);
        } catch (Throwable ignored) {
        }
    }

    /** 浮窗里换源：只改当前源并写回上次选中；下次回首页 loadHome 会显示新源。 */
    public void fcSwitchSourceOne(String type, String key, String name) {
        try {
            setCurrentSource(key, name, type);
            if (appCtx != null && key != null && key.length() > 0) {
                SpiderSources.saveLastSelected(appCtx,
                        type == null ? SpiderSources.TYPE_HOST : type,
                        key, name == null ? key : name);
            }
        } catch (Throwable ignored) {
        }
    }
}
