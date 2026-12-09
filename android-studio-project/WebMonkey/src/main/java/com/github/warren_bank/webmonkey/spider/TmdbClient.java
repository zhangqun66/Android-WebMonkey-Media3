package com.github.warren_bank.webmonkey.spider;

import com.github.warren_bank.webmonkey.settings.SettingsUtils;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
* TmdbClient：TMDB 数据层（详情页原生复刻，2026-12-08 第一批）。
*
* 参考 spider.zip 里 ExperimentUiTmdbTemplate 的接口用法（search/multi
* 按片名搜 → detail append credits/recommendations/images 一次取全），
* 但原生 Java 实现、不用 WebView。两处比模板原版稳：
* 1. 匹配带年份校验：Vod 有年份时优先年份吻合（±1 年次之）的条目，
* 模板原版不校验年份直接取第一条，容易串片；
* 2. 无 key/无网/无匹配/解析失败全部静默回落（回调 null），
* 绝不弹错、绝不挡播放——详情页保持现有 B2 页面。
*
* key 从设置页“影视与 AI”分类读（SettingsUtils.getTmdbKey，存默认
* prefs），留空或太短直接回落、不发请求。key 只拼进请求 URL，
* 不写日志（日志只记 host 和状态码）。
*
* 结果按“清洗后片名|年份”内存缓存（含未命中，避免反复请求）；
* 回调统一切回主线程。图片档位：剧照 backdrop w780、海报 poster
* w342、头像 profile w185、推荐海报 w342。
* 演职员/相关推荐这批先取全存进 Info，下一批渲染。
*/
public class TmdbClient {

public static class Cast {
public String name = "";
public String character = "";
public String profileUrl = "";
}

public static class Recommendation {
public String title = "";
public String posterUrl = "";
/** 评分 0~10；-1 表示没有。 */
public double rating = -1;
}

public static class Info {
public String title = "";
public String originalTitle = "";
public String overview = "";
/** 评分 0~10；-1 表示没有（不显示评分 chip）。 */
public double rating = -1;
public String year = "";
public List<String> genres = new ArrayList<String>();
public String backdropUrl = "";
public String posterUrl = "";
public List<String> backdrops = new ArrayList<String>();
public List<Cast> cast = new ArrayList<Cast>();
public List<Recommendation> recommendations = new ArrayList<Recommendation>();
}

/** info 为 null = 回落（无 key/无网/无匹配），调用方保持原页面。 */
public interface Callback {
void onInfo(Info info);
}

private static final String[] HOSTS = new String[] {
"https://api.themoviedb.org/3",
"https://api.tmdb.org/3",
"https://tmdb.api.raw.moe/3"
};
private static final String IMG = "https://image.tmdb.org/t/p/";
private static final int CONNECT_TIMEOUT = 5000;
private static final int READ_TIMEOUT = 8000;

private static final Map<String, Info> CACHE = new HashMap<String, Info>();
private static final Handler MAIN = new Handler(Looper.getMainLooper());

/**
* 按片名（+年份）查 TMDB。任何失败都回调 null，调用方不用处理异常。
* 回调在主线程。
*/
public static void fetch(Context context, final String vodName,
final String vodYear, final Callback cb) {
if (cb == null) return;
final String key;
try {
key = context == null? "": SettingsUtils.getTmdbKey(context);
} catch (Throwable ignored) {
post(cb, null);
return;
}
final String query = cleanTitle(vodName);
if (key.length() < 10 || query.length() == 0) {
post(cb, null);
return;
}
final int year = parseYear(vodYear);
final String cacheKey = query + "|" + year;
synchronized (CACHE) {
if (CACHE.containsKey(cacheKey)) {
post(cb, CACHE.get(cacheKey));
return;
}
}
new Thread(new Runnable() {
@Override
public void run() {
Info info = null;
try {
info = fetchSync(key, query, year);
} catch (Throwable ignored) {
info = null;
}
synchronized (CACHE) {
if (CACHE.size() > 64) CACHE.clear();
CACHE.put(cacheKey, info);
}
post(cb, info);
}
}).start();
}

private static void post(final Callback cb, final Info info) {
MAIN.post(new Runnable() {
@Override
public void run() {
try {
cb.onInfo(info);
} catch (Throwable ignored) {
}
}
});
}

/** 后台线程跑：搜索 → 匹配 → detail。任一步失败返回 null。 */
private static Info fetchSync(String key, String query, int year) {
String searchPath = "/search/multi?language=zh-CN&query="
+ urlEncode(query);
JSONObject search = getJson(key, searchPath);
if (search == null) return null;
JSONArray results = search.optJSONArray("results");
if (results == null || results.length() == 0) return null;

JSONObject match = pickMatch(results, year);
if (match == null) return null;
String mediaType = match.optString("media_type", "");
long id = match.optLong("id", 0);
if (id <= 0) return null;
if (!"movie".equals(mediaType) &&!"tv".equals(mediaType)) return null;

String detailPath = "/" + mediaType + "/" + id
+ "?language=zh-CN"
+ "&append_to_response=credits,recommendations,images"
+ "&include_image_language=en,null";
JSONObject detail = getJson(key, detailPath);
if (detail == null) return null;
return parseDetail(detail, mediaType);
}

/**
* 匹配策略：只看 movie/tv；有年份时先找年份完全吻合的，
* 没有再找 ±1 年的，还没有才取第一条（防串片，模板原版缺陷）。
*/
private static JSONObject pickMatch(JSONArray results, int year) {
JSONObject first = null;
JSONObject nearYear = null;
for (int i = 0; i < results.length(); i++) {
JSONObject item = results.optJSONObject(i);
if (item == null) continue;
String type = item.optString("media_type", "");
if (!"movie".equals(type) &&!"tv".equals(type)) continue;
if (first == null) first = item;
if (year > 0) {
int itemYear = parseYear(item.optString(
"movie".equals(type)? "release_date": "first_air_date", ""));
if (itemYear == year) return item;
if (nearYear == null && itemYear > 0
&& Math.abs(itemYear - year) == 1) {
nearYear = item;
}
}
}
return nearYear!= null? nearYear: first;
}

private static Info parseDetail(JSONObject d, String mediaType) {
Info info = new Info();
boolean tv = "tv".equals(mediaType);
info.title = d.optString(tv? "name": "title", "");
info.originalTitle = d.optString(tv? "original_name": "original_title", "");
info.overview = d.optString("overview", "");
double vote = d.optDouble("vote_average", 0);
info.rating = vote > 0? vote: -1;
int year = parseYear(d.optString(tv? "first_air_date": "release_date", ""));
info.year = year > 0? String.valueOf(year): "";

JSONArray genres = d.optJSONArray("genres");
if (genres!= null) {
for (int i = 0; i < genres.length() && info.genres.size() < 3; i++) {
JSONObject g = genres.optJSONObject(i);
if (g == null) continue;
String name = g.optString("name", "");
if (name.length() > 0) info.genres.add(name);
}
}

info.backdropUrl = imageUrl(d.optString("backdrop_path", ""), "w780");
info.posterUrl = imageUrl(d.optString("poster_path", ""), "w342");

JSONObject images = d.optJSONObject("images");
if (images!= null) {
JSONArray backdrops = images.optJSONArray("backdrops");
if (backdrops!= null) {
for (int i = 0; i < backdrops.length() && info.backdrops.size() < 10; i++) {
JSONObject b = backdrops.optJSONObject(i);
if (b == null) continue;
String url = imageUrl(b.optString("file_path", ""), "w780");
if (url.length() > 0 &&!info.backdrops.contains(url)) {
info.backdrops.add(url);
}
}
}
}
if (info.backdropUrl.length() > 0
&&!info.backdrops.contains(info.backdropUrl)) {
info.backdrops.add(0, info.backdropUrl);
}
if (info.backdropUrl.length() == 0 &&!info.backdrops.isEmpty()) {
info.backdropUrl = info.backdrops.get(0);
}

JSONObject credits = d.optJSONObject("credits");
if (credits!= null) {
JSONArray cast = credits.optJSONArray("cast");
if (cast!= null) {
for (int i = 0; i < cast.length() && info.cast.size() < 10; i++) {
JSONObject c = cast.optJSONObject(i);
if (c == null) continue;
Cast entry = new Cast();
entry.name = c.optString("name", "");
entry.character = c.optString("character", "");
entry.profileUrl = imageUrl(c.optString("profile_path", ""), "w185");
if (entry.name.length() > 0) info.cast.add(entry);
}
}
}

JSONObject recs = d.optJSONObject("recommendations");
if (recs!= null) {
JSONArray list = recs.optJSONArray("results");
if (list!= null) {
for (int i = 0; i < list.length() && info.recommendations.size() < 6; i++) {
JSONObject r = list.optJSONObject(i);
if (r == null) continue;
Recommendation rec = new Recommendation();
rec.title = r.optString("title", "");
if (rec.title.length() == 0) rec.title = r.optString("name", "");
rec.posterUrl = imageUrl(r.optString("poster_path", ""), "w342");
double recVote = r.optDouble("vote_average", 0);
rec.rating = recVote > 0 ? recVote : -1;
if (rec.title.length() > 0) info.recommendations.add(rec);
}
}
}
return info;
}

private static String imageUrl(String path, String size) {
// proxy-mime-fix1：TMDB profile_path/backdrop_path 为 JSON null 时
// optString 返回字符串 "null"，拼出 w185null/w780null 反复 404。
if (path == null || path.length() == 0 || "null".equals(path)) return "";
return IMG + size + path;
}

/** 三个 host 依次试（模板同款兜底）；全失败返回 null。日志不带 key。 */
private static JSONObject getJson(String key, String path) {
for (int i = 0; i < HOSTS.length; i++) {
HttpURLConnection conn = null;
InputStream is = null;
try {
URL url = new URL(HOSTS[i] + path + "&api_key=" + key);
conn = (HttpURLConnection) url.openConnection();
conn.setConnectTimeout(CONNECT_TIMEOUT);
conn.setReadTimeout(READ_TIMEOUT);
conn.setInstanceFollowRedirects(true);
conn.setRequestProperty("User-Agent",
"Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36");
conn.setRequestProperty("Accept", "application/json");
int code = conn.getResponseCode();
if (code / 100!= 2) {
SpiderLog.log("tmdb fail http=" + code + " host=" + HOSTS[i]);
continue;
}
ByteArrayOutputStream out = new ByteArrayOutputStream();
is = conn.getInputStream();
byte[] buf = new byte[8192];
int n;
while ((n = is.read(buf))!= -1) out.write(buf, 0, n);
String body = out.toString("UTF-8");
if (body.length() == 0) continue;
return new JSONObject(body);
} catch (Throwable e) {
SpiderLog.log("tmdb fail " + e.getClass().getSimpleName()
+ " host=" + HOSTS[i]);
} finally {
try { if (is!= null) is.close();} catch (Exception ignored) {}
if (conn!= null) conn.disconnect();
}
}
return null;
}

/**
* 片名清洗（参考模板 cleanTitle）：去括号备注、第x集/季/期、
* 更新至/全x集、清晰度/语言等噪音，只留片名本体去搜。
*/
static String cleanTitle(String title) {
if (title == null) return "";
String t = title;
t = t.replaceAll("]*】|\\[[^\\]]*\\]|\\([^)]*\\)|（[^）]*）", "");
t = t.replaceAll("第[0-9一二三四五六七八九十百]+[集季期话]", "");
t = t.replaceAll("(更新至|全|共)[0-9一二三四五六七八九十百]+[集季期话]", "");
t = t.replaceAll("(?i)(4K|1080P|720P|480P|HD|BD|TC|TS|超清|高清|无删减|国语|粤语|英语|中字|双字|完结|蓝光|抢先版|剧场版)", "");
t = t.replace("《", "").replace("》", "");
t = t.replaceAll("\\s+", " ").trim();
return t;
}

/** 从 "2024" / "2024-05-01" / "2024年" 里抽四位年份；抽不到返回 0。 */
static int parseYear(String text) {
if (text == null) return 0;
for (int i = 0; i + 4 <= text.length(); i++) {
char a = text.charAt(i);
if (a!= '1' && a!= '2') continue;
boolean digits = true;
for (int j = 1; j < 4; j++) {
char c = text.charAt(i + j);
if (c < '0' || c > '9') { digits = false; break;}
}
if (digits) {
int year = Integer.parseInt(text.substring(i, i + 4));
if (year >= 1900 && year <= 2100) return year;
}
}
return 0;
}

private static String urlEncode(String text) {
try {
return URLEncoder.encode(text, "UTF-8");
} catch (Throwable ignored) {
return text;
}
}
}
