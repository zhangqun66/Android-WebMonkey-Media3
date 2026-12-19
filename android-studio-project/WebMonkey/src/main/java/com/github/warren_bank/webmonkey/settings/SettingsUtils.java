package com.github.warren_bank.webmonkey.settings;

import com.github.warren_bank.webmonkey.R;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

public class SettingsUtils {

  public static SharedPreferences getPrefs(Context context) {
    return PreferenceManager.getDefaultSharedPreferences(context);
  }

  protected static SharedPreferences.Editor getPrefsEditor(Context context) {
    SharedPreferences prefs = getPrefs(context);
    return prefs.edit();
  }

  // --------------------

  public static void setLastUrl(Context context, String url) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_lasturl);

    editor.putString(pref_key, url);
    editor.commit();
  }

  public static String getLastUrl(Context context) {
    return getLastUrl(context, getPrefs(context));
  }

  private static String getLastUrl(Context context, SharedPreferences prefs) {
    String pref_key = context.getString(R.string.pref_lasturl);

    return prefs.getString(pref_key, "about:blank");
  }

  // --------------------

  public static void setLastUpdateTimestamp(Context context, long timestamp) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_lastupdate);

    editor.putLong(pref_key, timestamp);
    editor.commit();
  }

  public static long getLastUpdateTimestamp(Context context) {
    return getLastUpdateTimestamp(context, getPrefs(context));
  }

  private static long getLastUpdateTimestamp(Context context, SharedPreferences prefs) {
    String pref_key = context.getString(R.string.pref_lastupdate);

    return prefs.getLong(pref_key, 0l);
  }

  // --------------------

  public static String getHomePage(Context context) {
    return getHomePage(context, getPrefs(context));
  }

  private static String getHomePage(Context context, SharedPreferences prefs) {
    String pref_value = getUnresolvedHomePageValue(context, prefs);

    if (pref_value.equals(context.getString(R.string.pref_lasturl))) {
      return getLastUrl(context, prefs);
    }

    if (pref_value.equals(context.getString(R.string.pref_custom_homepage_key))) {
      return getCustomHomePage(context, prefs);
    }

    return pref_value;
  }

  protected static String getUnresolvedHomePageValue(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_homepage_key);
    String pref_default = context.getString(R.string.pref_homepage_default);
    String pref_value   = prefs.getString(pref_key, pref_default);

    return pref_value;
  }

  // --------------------

  public static String getCustomHomePage(Context context) {
    return getCustomHomePage(context, getPrefs(context));
  }

  private static String getCustomHomePage(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_custom_homepage_key);
    String pref_default = context.getString(R.string.pref_custom_homepage_default);
    String pref_value   = prefs.getString(pref_key, pref_default);

    return pref_value;
  }

  // --------------------

  public static void setUserAgent(Context context, String value) {
    setUserAgent(context, value, true);
  }

  public static void setUserAgent(Context context, String value, boolean updateWebViewSettings) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key   = null;
    String pref_value = null;

    if (value != null)
      value = value.trim();

    // WebView
    if ((value == null) || value.isEmpty() || value.toLowerCase().equals("webview")) {
      pref_key   = context.getString(R.string.pref_useragent_key);
      pref_value = context.getString(R.string.pref_useragent_array_values_1);

      editor.putString(pref_key, pref_value);
    }

    // Chrome desktop
    else if (value.toLowerCase().equals("chrome")) {
      pref_key   = context.getString(R.string.pref_useragent_key);
      pref_value = context.getString(R.string.pref_useragent_array_values_2);

      editor.putString(pref_key, pref_value);
    }

    // Custom URL
    else {
      pref_key   = context.getString(R.string.pref_useragent_key);
      pref_value = context.getString(R.string.pref_useragent_array_values_3);

      editor.putString(pref_key, pref_value);

      pref_key   = context.getString(R.string.pref_custom_useragent_key);
      pref_value = value;

      editor.putString(pref_key, pref_value);
    }

    editor.commit();

    if (updateWebViewSettings)
      WebViewSettingsMgr.updateUserAgent();
  }

  public static String getUserAgent(Context context) {
    return getUserAgent(context, true);
  }

  public static String getUserAgent(Context context, boolean resolveDefaultUserAgent) {
    return getUserAgent(context, resolveDefaultUserAgent, getPrefs(context));
  }

  private static String getUserAgent(Context context, boolean resolveDefaultUserAgent, SharedPreferences prefs) {
    String pref_value = getUnresolvedUserAgentValue(context, prefs);

    if (pref_value.equals(context.getString(R.string.pref_useragent_array_names_1))) {
      return getDefaultUserAgent(context, resolveDefaultUserAgent);
    }

    if (pref_value.equals(context.getString(R.string.pref_custom_useragent_key))) {
      return getCustomUserAgent(context, prefs);
    }

    return pref_value;
  }

  protected static String getUnresolvedUserAgentValue(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_useragent_key);
    String pref_default = context.getString(R.string.pref_useragent_default);
    String pref_value   = prefs.getString(pref_key, pref_default);

    return pref_value;
  }

  private static String getDefaultUserAgent(Context context, boolean resolveDefaultUserAgent) {
    // https://developer.android.com/reference/android/webkit/WebSettings.html#setUserAgentString(java.lang.String)
    //   If the string is null or empty, the system default value will be used.

    return (resolveDefaultUserAgent)
      ? WebViewSettingsMgr.getDefaultUserAgent()
      : null
    ;
  }

  // --------------------

  public static String getCustomUserAgent(Context context) {
    return getCustomUserAgent(context, getPrefs(context));
  }

  private static String getCustomUserAgent(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_custom_useragent_key);
    String pref_default = context.getString(R.string.pref_custom_useragent_default);
    String pref_value   = prefs.getString(pref_key, pref_default);

    return pref_value;
  }

  // --------------------

  public enum DocumentEndImplementation {
    document_domcontentloaded,
    webviewclient_onpagefinished
  }

  public static DocumentEndImplementation getRunAtDocumentEndImplementation(Context context) {
    return getRunAtDocumentEndImplementation(context, getPrefs(context));
  }

  private static DocumentEndImplementation getRunAtDocumentEndImplementation(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_run_at_document_end_implementation_key);
    String pref_default = context.getString(R.string.pref_run_at_document_end_implementation_default);
    String pref_value   = prefs.getString(pref_key, pref_default);

    try {
      return DocumentEndImplementation.valueOf(pref_value);
    }
    catch(Exception e) {
      return null;
    }
  }

  // --------------------

  public static String getBadSslPageloadBehavior(Context context) {
    return getBadSslPageloadBehavior(context, getPrefs(context));
  }

  private static String getBadSslPageloadBehavior(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_badssl_pageloadbehavior_key);
    String pref_default = context.getString(R.string.pref_badssl_pageloadbehavior_default);
    String pref_value   = prefs.getString(pref_key, pref_default);

    return pref_value;
  }

  // --------------------

  public static int getUpdateIntervalDays(Context context) {
    return getUpdateIntervalDays(context, getPrefs(context));
  }

  private static int getUpdateIntervalDays(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_updateinterval_key);
    String pref_default = context.getString(R.string.pref_updateinterval_default);
    String pref_value   = prefs.getString(pref_key, pref_default);

    return Integer.parseInt(pref_value, 10);
  }

  // --------------------

  public static String getSharedSecretPreference(Context context) {
    return getSharedSecretPreference(context, getPrefs(context));
  }

  private static String getSharedSecretPreference(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_sharedsecret_key);
    String pref_default = "";
    String pref_value   = prefs.getString(pref_key, pref_default);

    return pref_value;
  }

  // --------------------

  public static boolean getEnableRemoteDebuggerPreference(Context context) {
    return getEnableRemoteDebuggerPreference(context, getPrefs(context));
  }

  private static boolean getEnableRemoteDebuggerPreference(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_enableremotedebugger_key);
    String pref_default = context.getString(R.string.pref_enableremotedebugger_default);
    boolean val_default = "true".equals(pref_default);

    return prefs.getBoolean(pref_key, val_default);
  }

  // --------------------

  public static boolean isMedia3Enabled(Context context) {
    return isMedia3Enabled(context, getPrefs(context));
  }

  private static boolean isMedia3Enabled(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_media3_enabled_key);
    String pref_default = context.getString(R.string.pref_media3_enabled_default);
    boolean val_default = !"false".equals(pref_default);

    return prefs.getBoolean(pref_key, val_default);
  }

  public static boolean isMedia3AutoHandoff(Context context) {
    return isMedia3AutoHandoff(context, getPrefs(context));
  }

  private static boolean isMedia3AutoHandoff(Context context, SharedPreferences prefs) {
    String pref_key     = context.getString(R.string.pref_media3_autoplay_key);
    String pref_default = context.getString(R.string.pref_media3_autoplay_default);
    boolean val_default = "true".equals(pref_default);

    return prefs.getBoolean(pref_key, val_default);
  }

  // sniff-direct-fix1: 点页面视频直达嗅探 media3 播放界面开关
  // (浏览器菜单一级勾选)。默认关 = 现在的提示+嗅探列表手动点播;
  // 开 = 点击的视频一嗅到就直接进嗅探播放界面。独立偏好,不动
  // media3 enabled/autoplay 两项原有语义。
  public static boolean isSniffDirectPlay(Context context) {
    String pref_key = context.getString(R.string.pref_sniff_direct_key);

    return getPrefs(context).getBoolean(pref_key, false);
  }

  public static void setSniffDirectPlay(Context context, boolean enabled) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_sniff_direct_key);

    editor.putBoolean(pref_key, enabled);
    editor.commit();
  }

  // --------------------

  // 桌面版一键开关（浏览器 ⋮ 菜单）：独立布尔偏好，是盖在设置页 UA
  // 选择上面的一层覆盖——开着时 WebViewSettingsMgr 用桌面 UA，关掉
  // 就回到设置页选的那个（默认/桌面/自定义），不冲掉设置页的选择。
  public static boolean isDesktopMode(Context context) {
    String pref_key = context.getString(R.string.pref_desktopmode_key);

    return getPrefs(context).getBoolean(pref_key, false);
  }

  public static void setDesktopMode(Context context, boolean enabled) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_desktopmode_key);

    editor.putBoolean(pref_key, enabled);
    editor.commit();
  }

  // --------------------

  // 浏览器字号（WebSettings.setTextZoom 的百分比，100=标准）。
  // 设置页没有现成字号项，就存这一份，⋮ 菜单“字号”改、启动时应用。
  public static int getTextZoom(Context context) {
    String pref_key = context.getString(R.string.pref_textzoom_key);

    return getPrefs(context).getInt(pref_key, 100);
  }

  public static void setTextZoom(Context context, int zoom) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_textzoom_key);

    editor.putInt(pref_key, zoom);
    editor.commit();
  }

  // --------------------

  // 地址栏搜索引擎（⋮ 菜单“搜索引擎”选）：存引擎 id
  //（baidu/bing/google/custom），自定义时另存模板（%s 是关键词
  // 占位）。默认 Bing（国内外都能打开）。地址栏输关键词时
  // BrowserActivity_Base 按这里拼搜索网址。
  public static final String SEARCH_BAIDU = "baidu";
  public static final String SEARCH_BING = "bing";
  public static final String SEARCH_GOOGLE = "google";
  public static final String SEARCH_CUSTOM = "custom";

  public static String getSearchEngine(Context context) {
    String pref_key = context.getString(R.string.pref_searchengine_key);

    return getPrefs(context).getString(pref_key, SEARCH_BING);
  }

  public static void setSearchEngine(Context context, String engine) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_searchengine_key);

    editor.putString(pref_key, engine);
    editor.commit();
  }

  public static String getCustomSearchTemplate(Context context) {
    String pref_key = context.getString(R.string.pref_custom_searchengine_key);

    return getPrefs(context).getString(pref_key, "");
  }

  public static void setCustomSearchTemplate(Context context, String template) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_custom_searchengine_key);

    editor.putString(pref_key, template == null ? "" : template.trim());
    editor.commit();
  }

  /** 当前搜索引擎的搜索网址模板（%s 占位，自定义没填就退回 Bing）。 */
  public static String getSearchTemplate(Context context) {
    String engine = getSearchEngine(context);
    if (SEARCH_BAIDU.equals(engine)) return "https://www.baidu.com/s?wd=%s";
    if (SEARCH_GOOGLE.equals(engine)) return "https://www.google.com/search?q=%s";
    if (SEARCH_CUSTOM.equals(engine)) {
      String custom = getCustomSearchTemplate(context);
      if (custom != null && custom.length() > 0) return custom;
    }
    return "https://www.bing.com/search?q=%s";
  }

  // --------------------

  // 会话恢复（P1-7）：启动时恢复上次的普通标签（网址+标题+当前
  // 下标，JSON 存一份）。开关默认开，⋮ 菜单“恢复上次标签”切换；
  // 无痕标签不进会话。保存用 apply（异步落盘，页面跳转时频繁调
  // 也不卡），被系统杀掉时最多丢最后一次跳转的网址。
  public static boolean isRestoreSession(Context context) {
    String pref_key = context.getString(R.string.pref_restoresession_key);

    return getPrefs(context).getBoolean(pref_key, true);
  }

  public static void setRestoreSession(Context context, boolean enabled) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_restoresession_key);

    editor.putBoolean(pref_key, enabled);
    editor.commit();
  }

  public static void saveTabSession(Context context, String json) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_tabsession_key);

    editor.putString(pref_key, json == null ? "" : json);
    editor.apply();
  }

  public static String getTabSession(Context context) {
    String pref_key = context.getString(R.string.pref_tabsession_key);

    return getPrefs(context).getString(pref_key, "");
  }

  public static void clearTabSession(Context context) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_tabsession_key);

    editor.remove(pref_key);
    editor.apply();
  }

  // --------------------

  // 站点权限记忆（P1-6 网页权限）：按 origin + 权限种类记住站点
  // 询问的结果（true=允许、false=拒绝），下次同站同权限不再弹
  // 站点询问（系统运行时权限没给时仍要走系统申请）。一份 JSON
  // 存一个偏好键：{"https://example.com|camera":true,...}，
  // kind 取 camera/mic/geo。无痕标签不读不写（每次都问、不
  // 落盘，见 BrowserActivity_Base）；清除数据中心的“站点数据”
  // 会把这份记忆一并清掉（clearSitePermissions）。
  public static Boolean getSitePermission(Context context, String origin, String kind) {
    if (origin == null || kind == null) return null;
    try {
      String pref_key = context.getString(R.string.pref_sitepermissions_key);
      String json = getPrefs(context).getString(pref_key, "");
      if (json == null || json.length() == 0) return null;
      org.json.JSONObject map = new org.json.JSONObject(json);
      String key = origin + "|" + kind;
      if (!map.has(key)) return null;
      return Boolean.valueOf(map.optBoolean(key, false));
    } catch (Throwable e) {
      return null;
    }
  }

  public static void setSitePermission(Context context, String origin,
                                       String kind, boolean allowed) {
    if (origin == null || kind == null) return;
    try {
      String pref_key = context.getString(R.string.pref_sitepermissions_key);
      String json = getPrefs(context).getString(pref_key, "");
      org.json.JSONObject map = (json == null || json.length() == 0)
              ? new org.json.JSONObject()
              : new org.json.JSONObject(json);
      map.put(origin + "|" + kind, allowed);
      SharedPreferences.Editor editor = getPrefsEditor(context);
      editor.putString(pref_key, map.toString());
      editor.apply();
    } catch (Throwable ignored) {
    }
  }

  /** 清掉全部站点权限记忆（清除数据中心“站点数据”时调）。 */
  public static void clearSitePermissions(Context context) {
    try {
      SharedPreferences.Editor editor = getPrefsEditor(context);
      String pref_key = context.getString(R.string.pref_sitepermissions_key);
      editor.remove(pref_key);
      editor.apply();
    } catch (Throwable ignored) {
    }
  }

  // --------------------

  // 广告拦截开关（P2-1，⋮ 菜单“广告拦截”）：读写的是 withAdBlock
  // flavor 里 AdBlockSettingsUtils 用的同一个偏好键
  //（pref_adblock_enable，键字符串在 main 的 strings.xml 里也定义
  // 了一份、值一致），所以 main 代码不用引用 flavor 类，两个变体
  // 都能编译；noAdBlock 变体里这个开关写了也没人读（无拦截代码）。
  // 默认开，跟 flavor 里 pref_adblock_enable_default=true 一致，
  // 保持装机包现有行为。各标签的 AdBlock Client 都监听这个键，
  // 改完自动生效（重新填充拦截列表），调用方再刷新当前页即可。
  public static boolean isAdBlockEnabled(Context context) {
    String pref_key = context.getString(R.string.pref_adblock_enable_key);

    return getPrefs(context).getBoolean(pref_key, true);
  }

  public static void setAdBlockEnabled(Context context, boolean enabled) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_adblock_enable_key);

    editor.putBoolean(pref_key, enabled);
    editor.commit();
  }

  // 广告拦截白名单（P2-1，⋮ 菜单“本站不拦截广告”）：存主机名
  // JSON 数组。页面主机在白名单里时，该页所有资源都不拦（AdBlock
  // Client 查这里）；判定走主机名逐级父域（白名单存 example.com，
  // www.example.com 也算），跟拦截列表的匹配方式一致。
  /** 白名单主机集合快照（AdBlock Client 缓存它逐请求判定，
   * 免得每个子资源都读偏好解析 JSON）。 */
  public static java.util.Set<String> getAdBlockWhitelist(Context context) {
    java.util.Set<String> hosts = new java.util.HashSet<String>();
    try {
      String pref_key = context.getString(R.string.pref_adblock_whitelist_key);
      String json = getPrefs(context).getString(pref_key, "");
      if (json == null || json.length() == 0) return hosts;
      org.json.JSONArray list = new org.json.JSONArray(json);
      for (int i = 0; i < list.length(); i++) {
        String entry = list.optString(i, "");
        if (entry.length() > 0) hosts.add(entry);
      }
    } catch (Throwable ignored) {
    }
    return hosts;
  }

  public static boolean isAdBlockWhitelisted(Context context, String host) {
    if (host == null || host.length() == 0) return false;
    String h = host.toLowerCase(java.util.Locale.US).trim();
    for (String entry : getAdBlockWhitelist(context)) {
      if (h.equals(entry) || h.endsWith("." + entry)) return true;
    }
    return false;
  }

  public static void setAdBlockWhitelisted(Context context, String host,
                                            boolean whitelisted) {
    if (host == null || host.length() == 0) return;
    try {
      String h = host.toLowerCase(java.util.Locale.US).trim();
      String pref_key = context.getString(R.string.pref_adblock_whitelist_key);
      String json = getPrefs(context).getString(pref_key, "");
      org.json.JSONArray old = (json == null || json.length() == 0)
              ? new org.json.JSONArray()
              : new org.json.JSONArray(json);
      org.json.JSONArray list = new org.json.JSONArray();
      for (int i = 0; i < old.length(); i++) {
        String entry = old.optString(i, "");
        if (entry.length() == 0 || entry.equals(h)) continue;
        list.put(entry);
      }
      if (whitelisted) list.put(h);
      SharedPreferences.Editor editor = getPrefsEditor(context);
      editor.putString(pref_key, list.toString());
      editor.commit();
    } catch (Throwable ignored) {
    }
  }

  // --------------------

  // 边缘手势（P2-5，⋮ 菜单“边缘手势”）：左右边缘滑动前进/后退。
  // 跟系统返回手势同区容易打架，默认关，老张自己开。
  public static boolean isEdgeGestureEnabled(Context context) {
    String pref_key = context.getString(R.string.pref_edgegesture_key);

    return getPrefs(context).getBoolean(pref_key, false);
  }

  public static void setEdgeGestureEnabled(Context context, boolean enabled) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_edgegesture_key);

    editor.putBoolean(pref_key, enabled);
    editor.commit();
  }

  // --------------------

  // 夜间模式独立开关（P2-6，⋮ 菜单“夜间模式”）：存三态整数——
  // -1 没动过（跟影视主题走，保持旧行为）、0 强制浅色、1 强制
  // 深色。菜单勾选显示的是当前实际生效状态（见
  // WebViewSettingsMgr.isNightModeEffective），点一次就落成显式
  // 0/1，之后不再跟主题。应用走平台 setForceDark（API 29-32
  // 有效，33+ 基本无操作，项目无 androidx.webkit 依赖不新加）。
  public static int getNightMode(Context context) {
    String pref_key = context.getString(R.string.pref_nightmode_key);

    return getPrefs(context).getInt(pref_key, -1);
  }

  public static void setNightMode(Context context, int mode) {
    SharedPreferences.Editor editor = getPrefsEditor(context);
    String pref_key = context.getString(R.string.pref_nightmode_key);

    editor.putInt(pref_key, mode);
    editor.commit();
  }

  // --------------------

  // TMDB Key（设置页“影视与 AI”分类填，存默认 prefs）：影视详情页
  // 拿它查 TMDB 高清剧照/评分/类型（TmdbClient）。留空或太短 =
  // 不启用，详情页保持原样。key 只存手机本地，不写进代码/日志。
  // 点视频直接播放（设置页“影视与 AI”开关）：开 = 跳过 TMDB 查询，
  // 详情线路一到直接进播放页，即使填了 TMDB Key 也跳过。
  public static boolean isDirectPlaySkipTmdb(Context context) {
    try {
      String pref_key = context.getString(R.string.pref_direct_play_key);
      return getPrefs(context).getBoolean(pref_key, false);
    } catch (Throwable ignored) {
      return false;
    }
  }

  public static String getTmdbKey(Context context) {
    String pref_key = context.getString(R.string.pref_tmdb_key_key);
    String pref_value = getPrefs(context).getString(pref_key, "");

    return pref_value == null ? "" : pref_value.trim();
  }

}
