package com.github.warren_bank.webmonkey.spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * yt-java-fix1: Go 油管引擎（yt_6_1es4.go）纯 Java 移植，不再加载
 * yt64.so。innertube browse/search 展开合集与频道，player API 多
 * 客户端（VISIONOS/ANDROID_VR/ANDROID/IOS）取 adaptiveFormats 拼
 * DASH MPD（data URI），直播走 hlsManifestUrl，字幕直给 timedtext
 * VTT（原 Go 经 127.0.0.1:1988 代理转 SRT，这里直接 fmt=vtt，
 * 播放器叠加层本就解析 VTT）。ID 格式与原版一致：VD@@@/PL@@@/
 * PD@@@/ZB@@@/zv@@@/zp@@@。
 */
public final class YoutubeEngine {

    private YoutubeEngine() {
    }

    private static final String HOME_URL = "https://www.youtube.com";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                    + " (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36";
    private static final String WEB_CLIENT_VERSION = "2.20250122.04.00";

    private static volatile String innerTubeApiKey = "";
    private static final Map<String, String> pageTokens =
            new HashMap<String, String>();
    private static volatile String classesJson = "[]";
    private static volatile String filtersJson = "{}";
    private static volatile boolean configLoaded = false;

    private static final Map<String, String> SP_PARAMS =
            new HashMap<String, String>();
    private static final Map<String, String> DATE_PARAMS =
            new HashMap<String, String>();

    static {
        SP_PARAMS.put("video", "EgIQAQ==");
        SP_PARAMS.put("playlist", "CAISAhAD");
        SP_PARAMS.put("channel", "CAISAhAC");
        SP_PARAMS.put("dsp", "CAISAhAB");
        SP_PARAMS.put("zb", "EgJAAQ==");
        DATE_PARAMS.put("day", "EgQIAhAB");
        DATE_PARAMS.put("week", "EgQIAxAB");
        DATE_PARAMS.put("month", "EgQIBBAB");
        DATE_PARAMS.put("year", "EgQIBRAB");
        DATE_PARAMS.put("latest", "EgQIAhAB");
        DATE_PARAMS.put("hottest", "CAMSAhAB");
        DATE_PARAMS.put("favorite", "CAESAhAB");
    }

    // ---------- HTTP ----------

    static String fetchGet(String url) {
        return fetch(url, null, null);
    }

    static String fetchPost(String url, String payload) {
        return fetch(url, payload, null);
    }

    private static String fetch(String url, String payload, String ua) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", ua == null ? UA : ua);
            conn.setRequestProperty("Accept-Encoding", "gzip");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            if (payload != null) {
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                byte[] body = payload.getBytes("UTF-8");
                conn.setRequestProperty("Content-Length",
                        String.valueOf(body.length));
                OutputStream os = conn.getOutputStream();
                os.write(body);
                os.close();
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream()
                    : conn.getInputStream();
            if (in == null) return "";
            if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) {
                in = new GZIPInputStream(in);
            }
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            br.close();
            return sb.toString();
        } catch (Throwable e) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---------- JSON helpers ----------

    private static JSONObject asObj(Object o) {
        return o instanceof JSONObject ? (JSONObject) o : null;
    }

    private static JSONArray asArr(Object o) {
        return o instanceof JSONArray ? (JSONArray) o : null;
    }

    private static String str(JSONObject o, String key) {
        if (o == null) return "";
        Object v = o.opt(key);
        return v instanceof String ? (String) v : "";
    }

    static String extractText(Object obj) {
        JSONObject m = asObj(obj);
        if (m == null) return "";
        String st = str(m, "simpleText");
        if (st.length() > 0) return st;
        String cnt = str(m, "content");
        if (cnt.length() > 0) return cnt;
        JSONArray runs = asArr(m.opt("runs"));
        if (runs != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < runs.length(); i++) {
                JSONObject run = asObj(runs.opt(i));
                if (run != null) sb.append(str(run, "text"));
            }
            return sb.toString();
        }
        return "";
    }

    static String cleanTitle(String text) {
        if (text == null) return "";
        return text.replace("$", "").replace("&", "").replace("#", "");
    }

    static String extractTitle(JSONObject item) {
        Object titleObj = null;
        if (item.has("title")) {
            titleObj = item.opt("title");
        } else {
            JSONObject meta = asObj(item.opt("metadata"));
            if (meta != null) {
                JSONObject lmvm = asObj(meta.opt("lockupMetadataViewModel"));
                if (lmvm != null) {
                    titleObj = lmvm.opt("title");
                } else {
                    JSONObject pmr = asObj(meta.opt("playlistMetadataRenderer"));
                    if (pmr != null) titleObj = pmr.opt("title");
                }
            }
        }
        return cleanTitle(extractText(titleObj));
    }

    private static void findTokens(Object val, List<String> results) {
        if (val == null) return;
        JSONObject m = asObj(val);
        if (m != null) {
            JSONObject cmd = asObj(m.opt("continuationCommand"));
            if (cmd != null && str(cmd, "token").length() > 0) {
                results.add(str(cmd, "token"));
            }
            JSONObject sd = asObj(m.opt("searchContinuationData"));
            if (sd != null && str(sd, "continuation").length() > 0) {
                results.add(str(sd, "continuation"));
            }
            JSONObject nd = asObj(m.opt("nextContinuationData"));
            if (nd != null && str(nd, "continuation").length() > 0) {
                results.add(str(nd, "continuation"));
            }
            Iterator<String> keys = m.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!k.equals("continuationCommand")
                        && !k.equals("searchContinuationData")
                        && !k.equals("nextContinuationData")) {
                    findTokens(m.opt(k), results);
                }
            }
            return;
        }
        JSONArray a = asArr(val);
        if (a != null) {
            for (int i = 0; i < a.length(); i++) findTokens(a.opt(i), results);
        }
    }

    static final class RenderNode {
        final String type;
        final JSONObject node;

        RenderNode(String type, JSONObject node) {
            this.type = type;
            this.node = node;
        }
    }

    private static final String[][] RENDER_KEYS = {
            {"videoRenderer", "video"},
            {"playlistVideoRenderer", "video"},
            {"gridVideoRenderer", "video"},
            {"compactVideoRenderer", "video"},
            {"reelItemRenderer", "video"},
            {"playlistRenderer", "playlist"},
            {"gridPlaylistRenderer", "playlist"},
            {"compactPlaylistRenderer", "playlist"},
            {"channelRenderer", "channel"},
    };

    private static void findRenderNodes(Object val, List<RenderNode> results) {
        if (val == null) return;
        JSONObject m = asObj(val);
        if (m != null) {
            Set<String> skip = new HashSet<String>();
            for (String[] rk : RENDER_KEYS) {
                JSONObject vr = asObj(m.opt(rk[0]));
                if (vr != null) results.add(new RenderNode(rk[1], vr));
                skip.add(rk[0]);
            }
            JSONObject lockup = asObj(m.opt("lockupViewModel"));
            if (lockup != null) {
                String ct = str(lockup, "contentType");
                if ("LOCKUP_CONTENT_TYPE_VIDEO".equals(ct)) {
                    results.add(new RenderNode("video", lockup));
                } else if ("LOCKUP_CONTENT_TYPE_PLAYLIST".equals(ct)) {
                    results.add(new RenderNode("playlist", lockup));
                } else if ("LOCKUP_CONTENT_TYPE_CHANNEL".equals(ct)) {
                    results.add(new RenderNode("channel", lockup));
                }
            }
            skip.add("lockupViewModel");
            // richGrid / sectionList / grid / continuation actions are
            // covered by the generic recursion below (Go recursed into
            // them explicitly then again generically, dedupe by id
            // downstream made that harmless).
            Iterator<String> keys = m.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!skip.contains(k)) findRenderNodes(m.opt(k), results);
            }
            return;
        }
        JSONArray a = asArr(val);
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                findRenderNodes(a.opt(i), results);
            }
        }
    }

    private static String getApiKey() {
        if (innerTubeApiKey.length() > 0) return innerTubeApiKey;
        // yt-search-fix1: 首页偶尔回同意页/空页抓不到 key，搜索就
        // 直接 0 条；多试两个页面再放弃。
        String[] pages = {HOME_URL, HOME_URL + "/embed/",
                HOME_URL + "/results?search_query=test"};
        for (String page : pages) {
            String html = fetchGet(page);
            Matcher m = Pattern.compile(
                    "\"INNERTUBE_API_KEY\":\"(.*?)\"").matcher(html);
            if (m.find() && m.group(1).length() > 0) {
                innerTubeApiKey = m.group(1);
                break;
            }
            SpiderLog.log("yt-search-fix1 apiKey miss page=" + page
                    + " htmlLen=" + html.length());
        }
        return innerTubeApiKey;
    }

    private static String searchPayload(String query, String params) {
        try {
            JSONObject client = new JSONObject();
            client.put("clientName", "WEB");
            client.put("clientVersion", WEB_CLIENT_VERSION);
            JSONObject context = new JSONObject();
            context.put("client", client);
            JSONObject p = new JSONObject();
            p.put("context", context);
            p.put("query", query);
            if (params != null && params.length() > 0) {
                p.put("params", params);
            }
            return p.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private static String findThumbnailUrl(Object obj) {
        if (obj == null) return "";
        JSONObject m = asObj(obj);
        if (m != null) {
            JSONArray sources = asArr(m.opt("sources"));
            if (sources != null && sources.length() > 0) {
                JSONObject last = asObj(sources.opt(sources.length() - 1));
                if (last != null && str(last, "url").length() > 0) {
                    return str(last, "url");
                }
            }
            JSONArray thumbs = asArr(m.opt("thumbnails"));
            if (thumbs != null && thumbs.length() > 0) {
                JSONObject last = asObj(thumbs.opt(thumbs.length() - 1));
                if (last != null && str(last, "url").length() > 0) {
                    return str(last, "url");
                }
            }
            String[] first = {"thumbnail", "image", "cover"};
            for (String k : first) {
                if (m.has(k)) {
                    String res = findThumbnailUrl(m.opt(k));
                    if (res.length() > 0) return res;
                }
            }
            Iterator<String> keys = m.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (k.equals("thumbnail") || k.equals("image")
                        || k.equals("cover")
                        || k.equals("channelThumbnailSupportedRenderers")
                        || k.equals("channelThumbnail")
                        || k.equals("avatar")) {
                    continue;
                }
                String res = findThumbnailUrl(m.opt(k));
                if (res.length() > 0) return res;
            }
            String[] lastKeys = {"channelThumbnailSupportedRenderers",
                    "channelThumbnail"};
            for (String k : lastKeys) {
                if (m.has(k)) {
                    String res = findThumbnailUrl(m.opt(k));
                    if (res.length() > 0) return res;
                }
            }
            return "";
        }
        JSONArray a = asArr(obj);
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                String res = findThumbnailUrl(a.opt(i));
                if (res.length() > 0) return res;
            }
        }
        return "";
    }

    private static String extractThumb(JSONObject item) {
        String u = findThumbnailUrl(item);
        if (u.startsWith("//")) return "https:" + u;
        return u;
    }

    /** @return {isLive, isUpcoming} */
    private static boolean[] checkLiveStatus(JSONObject item) {
        if (item == null) return new boolean[]{false, false};
        if (item.has("upcomingEventData")) return new boolean[]{false, true};
        JSONArray badges = asArr(item.opt("badges"));
        if (badges != null) {
            for (int i = 0; i < badges.length(); i++) {
                JSONObject b = asObj(badges.opt(i));
                if (b == null) continue;
                JSONObject r = asObj(b.opt("metadataBadgeRenderer"));
                if (r == null) continue;
                String style = str(r, "style");
                String label = str(r, "label");
                if ("BADGE_STYLE_TYPE_LIVE_NOW".equals(style)
                        || "LIVE".equalsIgnoreCase(label)
                        || "直播".equals(label)) {
                    return new boolean[]{true, false};
                }
                if ("BADGE_STYLE_TYPE_UPCOMING".equals(style)
                        || "UPCOMING".equalsIgnoreCase(label)
                        || "首播".equals(label)) {
                    return new boolean[]{false, true};
                }
            }
        }
        JSONArray overlays = asArr(item.opt("thumbnailOverlays"));
        if (overlays != null) {
            for (int i = 0; i < overlays.length(); i++) {
                JSONObject o = asObj(overlays.opt(i));
                if (o == null) continue;
                JSONObject status = asObj(
                        o.opt("thumbnailOverlayTimeStatusRenderer"));
                if (status == null) continue;
                String style = str(status, "style");
                String txt = extractText(status.opt("text")).toUpperCase();
                if ("LIVE".equals(style) || "LIVE".equals(txt)
                        || txt.contains("直播")) {
                    return new boolean[]{true, false};
                }
                if ("UPCOMING".equals(style) || "UPCOMING".equals(txt)
                        || txt.contains("首播")) {
                    return new boolean[]{false, true};
                }
            }
        }
        String viewText = extractText(item.opt("viewCountText"))
                + extractText(item.opt("shortViewCountText"));
        if (viewText.contains("正在观看")
                || viewText.toLowerCase().contains("watching")) {
            return new boolean[]{true, false};
        }
        if (viewText.contains("等候中")
                || viewText.toLowerCase().contains("waiting")) {
            return new boolean[]{false, true};
        }
        return new boolean[]{false, false};
    }

    private static String buildVideoRemarks(JSONObject item) {
        boolean[] live = checkLiveStatus(item);
        if (live[0]) {
            String vc = extractText(item.opt("shortViewCountText"));
            if (vc.length() == 0) vc = extractText(item.opt("viewCountText"));
            return vc.length() > 0 ? "🔴 直播中 · " + vc : "🔴 直播中";
        }
        if (live[1]) return "⏰ 直播预告";
        String duration = extractText(item.opt("lengthText"));
        if (duration.length() == 0) {
            JSONArray overlays = asArr(item.opt("thumbnailOverlays"));
            if (overlays != null) {
                for (int i = 0; i < overlays.length(); i++) {
                    JSONObject o = asObj(overlays.opt(i));
                    if (o == null) continue;
                    JSONObject status = asObj(
                            o.opt("thumbnailOverlayTimeStatusRenderer"));
                    if (status != null) {
                        duration = extractText(status.opt("text"));
                        break;
                    }
                }
            }
        }
        String viewCount = extractText(item.opt("shortViewCountText"));
        if (viewCount.length() == 0) {
            viewCount = extractText(item.opt("viewCountText"));
        }
        String publishedTime = extractText(item.opt("publishedTimeText"));
        String videoInfo = extractText(item.opt("videoInfo"));
        if (duration.length() == 0 && viewCount.length() == 0
                && publishedTime.length() == 0 && videoInfo.length() == 0) {
            JSONObject img = asObj(item.opt("image"));
            if (img != null) {
                JSONObject livm = asObj(img.opt("lockupImageViewModel"));
                if (livm != null) {
                    JSONArray overlays = asArr(livm.opt("overlays"));
                    if (overlays != null) {
                        for (int i = 0; i < overlays.length(); i++) {
                            JSONObject o = asObj(overlays.opt(i));
                            if (o == null) continue;
                            JSONObject textOverlay = asObj(o.opt(
                                    "lockupImageTextOverlayViewModel"));
                            if (textOverlay != null) {
                                duration = extractText(
                                        textOverlay.opt("text"));
                                break;
                            }
                        }
                    }
                }
            }
            JSONObject meta = asObj(item.opt("metadata"));
            if (meta != null) {
                JSONObject lmvm = asObj(meta.opt("lockupMetadataViewModel"));
                if (lmvm != null) {
                    JSONObject contentMeta = asObj(lmvm.opt("metadata"));
                    if (contentMeta != null) {
                        JSONObject cvm = asObj(contentMeta.opt(
                                "contentMetadataViewModel"));
                        if (cvm != null) {
                            JSONArray rows = asArr(cvm.opt("metadataRows"));
                            if (rows != null && rows.length() > 0) {
                                JSONObject firstRow = asObj(rows.opt(0));
                                if (firstRow != null) {
                                    JSONArray parts = asArr(
                                            firstRow.opt("metadataParts"));
                                    if (parts != null) {
                                        List<String> metaList =
                                                new ArrayList<String>();
                                        for (int i = 0; i < parts.length();
                                                i++) {
                                            JSONObject p = asObj(parts.opt(i));
                                            if (p == null) continue;
                                            String t = extractText(
                                                    p.opt("text"));
                                            if (t.length() > 0) {
                                                metaList.add(t);
                                            }
                                        }
                                        if (!metaList.isEmpty()) {
                                            videoInfo = join(metaList, " · ");
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        List<String> remark = new ArrayList<String>();
        if (duration.length() > 0) remark.add(duration);
        if (videoInfo.length() > 0 && viewCount.length() == 0
                && publishedTime.length() == 0) {
            remark.add(videoInfo);
        } else {
            if (viewCount.length() > 0) remark.add(viewCount);
            if (publishedTime.length() > 0) remark.add(publishedTime);
        }
        return remark.isEmpty() ? "视频" : join(remark, " · ");
    }

    private static String buildPlaylistRemarks(JSONObject item) {
        String videoCount = extractText(item.opt("videoCountText"));
        if (videoCount.length() == 0) {
            JSONObject meta = asObj(item.opt("metadata"));
            if (meta != null) {
                JSONObject lmvm = asObj(meta.opt("lockupMetadataViewModel"));
                if (lmvm != null) {
                    videoCount = extractText(lmvm.opt("subtitle"));
                }
            }
        }
        return videoCount.length() == 0 ? "播放列表"
                : "播放列表 · " + videoCount;
    }

    private static String buildChannelRemarks(JSONObject item) {
        String stat = extractText(item.opt("subscriberCountText"));
        if (stat.length() == 0) stat = extractText(item.opt("videoCountText"));
        return stat.length() > 0 ? stat + " · 频道" : "频道";
    }

    private static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static JSONObject getChannelTabContent(JSONObject data,
            String tabSuffix) {
        if (data == null) return null;
        JSONObject contents = asObj(data.opt("contents"));
        if (contents == null) return null;
        Object tabsObj = null;
        JSONObject twoCol = asObj(contents.opt("twoColumnBrowseResultsRenderer"));
        if (twoCol != null) {
            tabsObj = twoCol.opt("tabs");
        } else {
            JSONObject singleCol = asObj(
                    contents.opt("singleColumnBrowseResultsRenderer"));
            if (singleCol != null) tabsObj = singleCol.opt("tabs");
        }
        JSONArray tabs = asArr(tabsObj);
        if (tabs == null) return null;
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject wrapper = asObj(tabs.opt(i));
            if (wrapper == null) continue;
            JSONObject r = asObj(wrapper.opt("tabRenderer"));
            if (r == null) continue;
            boolean isTarget = false;
            JSONObject endpoint = asObj(r.opt("endpoint"));
            if (endpoint != null) {
                JSONObject cmdMeta = asObj(endpoint.opt("commandMetadata"));
                if (cmdMeta != null) {
                    JSONObject webMeta = asObj(
                            cmdMeta.opt("webCommandMetadata"));
                    if (webMeta != null
                            && str(webMeta, "url").endsWith(tabSuffix)) {
                        isTarget = true;
                    }
                }
            }
            if (isTarget) {
                JSONObject c = asObj(r.opt("content"));
                if (c != null) return c;
            }
        }
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject wrapper = asObj(tabs.opt(i));
            if (wrapper == null) continue;
            JSONObject r = asObj(wrapper.opt("tabRenderer"));
            if (r != null && r.optBoolean("selected", false)) {
                JSONObject c = asObj(r.opt("content"));
                if (c != null) return c;
            }
        }
        return null;
    }

    private static void cacheNextToken(JSONObject jsonObj, String cacheKey) {
        if (jsonObj == null) return;
        List<String> tokens = new ArrayList<String>();
        findTokens(jsonObj, tokens);
        if (!tokens.isEmpty()) {
            synchronized (pageTokens) {
                pageTokens.put(cacheKey, tokens.get(tokens.size() - 1));
            }
        }
    }

    private static String cachedToken(String cacheKey) {
        synchronized (pageTokens) {
            String t = pageTokens.get(cacheKey);
            return t == null ? "" : t;
        }
    }

    private static JSONObject vod(String id, String name, String pic,
            String remarks) {
        JSONObject v = new JSONObject();
        try {
            v.put("vod_id", id);
            v.put("vod_name", name);
            v.put("vod_pic", pic);
            v.put("vod_remarks", remarks);
        } catch (Throwable ignored) {
        }
        return v;
    }

    private static String browsePayload(String browseId, String continuation) {
        try {
            JSONObject client = new JSONObject();
            client.put("clientName", "WEB");
            client.put("clientVersion", WEB_CLIENT_VERSION);
            JSONObject context = new JSONObject();
            context.put("client", client);
            JSONObject payload = new JSONObject();
            payload.put("context", context);
            if (continuation != null) {
                payload.put("continuation", continuation);
            } else {
                payload.put("browseId", browseId);
            }
            return payload.toString();
        } catch (Throwable e) {
            return "{}";
        }
    }

    private static JSONObject parseJson(String s) {
        try {
            return s == null || s.length() == 0 ? null : new JSONObject(s);
        } catch (Throwable e) {
            return null;
        }
    }

    private static JSONArray fetchChannelItems(String cId, int page,
            String cacheKey) {
        if (cId.startsWith("UC")) {
            String uuId = "UU" + cId.substring(2);
            return fetchPlaylistVideos(uuId, page, cacheKey);
        }
        return fetchChannelItemsHtml(cId, page, cacheKey);
    }

    /** 合集一页视频（VD@@@），continuation 翻页。 */
    public static JSONArray fetchPlaylistVideos(String playlistId, int page,
            String cacheKey) {
        JSONArray list = new JSONArray();
        List<RenderNode> nodes = new ArrayList<RenderNode>();
        String apiUrl = HOME_URL + "/youtubei/v1/browse?key=" + getApiKey();
        if (page == 1) {
            String browseId = playlistId;
            if (!browseId.startsWith("VL")) browseId = "VL" + browseId;
            JSONObject jsonObj = parseJson(
                    fetchPost(apiUrl, browsePayload(browseId, null)));
            findRenderNodes(jsonObj, nodes);
            cacheNextToken(jsonObj, cacheKey + "_" + (page + 1));
        } else {
            String token = cachedToken(cacheKey + "_" + page);
            if (token.length() == 0) return list;
            JSONObject jsonObj = parseJson(
                    fetchPost(apiUrl, browsePayload(null, token)));
            findRenderNodes(jsonObj, nodes);
            cacheNextToken(jsonObj, cacheKey + "_" + (page + 1));
        }
        Set<String> seen = new HashSet<String>();
        for (RenderNode item : nodes) {
            if (!"video".equals(item.type)) continue;
            String vId = str(item.node, "videoId");
            if (vId.length() == 0) vId = str(item.node, "contentId");
            String title = extractTitle(item.node);
            if (vId.length() == 0 || title.length() == 0
                    || seen.contains(vId)) {
                continue;
            }
            seen.add(vId);
            list.put(vod("VD@@@" + vId, title, extractThumb(item.node),
                    buildVideoRemarks(item.node)));
        }
        return list;
    }

    private static final Pattern YT_INITIAL_DATA =
            Pattern.compile("ytInitialData\\s*=\\s*(\\{.*?\\});",
                    Pattern.DOTALL);

    private static JSONArray fetchChannelItemsHtml(String cId, int page,
            String cacheKey) {
        JSONArray vods = new JSONArray();
        List<RenderNode> nodes = new ArrayList<RenderNode>();
        if (page == 1) {
            String htmlUrl = HOME_URL + (cId.startsWith("@")
                    ? "/" + cId + "/videos"
                    : "/channel/" + cId + "/videos");
            Matcher m = YT_INITIAL_DATA.matcher(fetchGet(htmlUrl));
            if (m.find()) {
                JSONObject jsonObj = parseJson(m.group(1));
                JSONObject tabContent = getChannelTabContent(jsonObj, "/videos");
                JSONObject target = tabContent != null ? tabContent : jsonObj;
                findRenderNodes(target, nodes);
                cacheNextToken(target, cacheKey + "_" + (page + 1));
            }
        } else {
            String token = cachedToken(cacheKey + "_" + page);
            if (token.length() == 0) return vods;
            String apiUrl = HOME_URL + "/youtubei/v1/browse?key=" + getApiKey();
            JSONObject jsonObj = parseJson(
                    fetchPost(apiUrl, browsePayload(null, token)));
            findRenderNodes(jsonObj, nodes);
            cacheNextToken(jsonObj, cacheKey + "_" + (page + 1));
        }
        Set<String> seen = new HashSet<String>();
        for (RenderNode item : nodes) {
            if (!"video".equals(item.type)) continue;
            String vId = str(item.node, "videoId");
            if (vId.length() == 0) vId = str(item.node, "contentId");
            String title = extractTitle(item.node);
            if (title.length() == 0 || vId.length() == 0
                    || seen.contains(vId)) {
                continue;
            }
            String remarks = buildVideoRemarks(item.node);
            if ("视频".equals(remarks.trim())) continue;
            seen.add(vId);
            vods.put(vod("VD@@@" + vId, title, extractThumb(item.node),
                    remarks));
        }
        return vods;
    }

    private static JSONArray fetchChannelPlaylists(String cId, int page,
            String cacheKey) {
        JSONArray vods = new JSONArray();
        List<RenderNode> nodes = new ArrayList<RenderNode>();
        if (page == 1) {
            String htmlUrl = HOME_URL + (cId.startsWith("@")
                    ? "/" + cId + "/playlists"
                    : "/channel/" + cId + "/playlists");
            Matcher m = YT_INITIAL_DATA.matcher(fetchGet(htmlUrl));
            if (m.find()) {
                JSONObject jsonObj = parseJson(m.group(1));
                JSONObject tabContent = getChannelTabContent(jsonObj,
                        "/playlists");
                JSONObject target = tabContent != null ? tabContent : jsonObj;
                findRenderNodes(target, nodes);
                cacheNextToken(target, cacheKey + "_" + (page + 1));
            }
        } else {
            String token = cachedToken(cacheKey + "_" + page);
            if (token.length() == 0) return vods;
            String apiUrl = HOME_URL + "/youtubei/v1/browse?key=" + getApiKey();
            JSONObject jsonObj = parseJson(
                    fetchPost(apiUrl, browsePayload(null, token)));
            findRenderNodes(jsonObj, nodes);
            cacheNextToken(jsonObj, cacheKey + "_" + (page + 1));
        }
        Set<String> seen = new HashSet<String>();
        for (RenderNode item : nodes) {
            if (!"playlist".equals(item.type)) continue;
            String pId = str(item.node, "playlistId");
            if (pId.length() == 0) pId = str(item.node, "contentId");
            String title = extractTitle(item.node);
            if (pId.length() == 0 || title.length() == 0
                    || seen.contains(pId)) {
                continue;
            }
            seen.add(pId);
            vods.put(vod("PL@@@" + pId, title, extractThumb(item.node),
                    buildPlaylistRemarks(item.node)));
        }
        return vods;
    }

    private static String resultJson(int page, int pageCount, int total,
            JSONArray list) {
        try {
            JSONObject r = new JSONObject();
            r.put("page", page);
            r.put("pagecount", pageCount);
            r.put("limit", 20);
            if (total >= 0) r.put("total", total);
            r.put("list", list == null ? new JSONArray() : list);
            return r.toString();
        } catch (Throwable e) {
            return "{\"list\":[]}";
        }
    }

    private static boolean matchesCId(String s) {
        return s != null && s.matches("^UC[\\w-]+$");
    }

    /** 分类/搜索共用（原 getSearchData），前缀语义原样保留。 */
    public static String getSearchData(String tid, String pg,
            Map<String, String> extend) {
        int page = 1;
        try {
            page = Integer.parseInt(pg == null ? "1" : pg.trim());
            if (page < 1) page = 1;
        } catch (Throwable ignored) {
        }
        JSONArray list = new JSONArray();
        if (tid == null) tid = "";

        if (matchesCId(tid) || tid.startsWith("@")) {
            tid = "PD@@@" + tid;
        }

        if (tid.startsWith("PD@@@")) {
            if (page > 1) return resultJson(page, page, -1, list);
            String cId = tid.substring(5);
            String pic = "https://www.youtube.com/img/desktop/yt_1200.png";
            JSONObject a = vod("zv@@@" + cId, "频道视频 (全部)", pic,
                    "浏览频道全部视频");
            JSONObject b = vod("zp@@@" + cId, "频道列表 (合集)", pic,
                    "浏览频道播放列表");
            try {
                a.put("vod_tag", "folder");
                b.put("vod_tag", "folder");
            } catch (Throwable ignored) {
            }
            list.put(a);
            list.put(b);
            return resultJson(1, 1, 2, list);
        }

        if (tid.startsWith("zv@@@")) {
            list = fetchChannelItems(tid.substring(5), page, tid);
            return resultJson(page, page + 1, 9999, list);
        }

        if (tid.startsWith("zp@@@") || tid.startsWith("CP@@@")) {
            list = fetchChannelPlaylists(tid.substring(5), page, tid);
            return resultJson(page, page + 1, 9999, list);
        }

        boolean isPlaylist = tid.startsWith("PL");
        String baseQuery = isPlaylist ? tid.substring(2) : tid;
        String finalQuery = baseQuery;
        String dateFilter = "";

        if (extend != null && !extend.isEmpty()) {
            String filterTid = extend.get("tid");
            if (filterTid != null) {
                if (filterTid.startsWith("PL")) {
                    isPlaylist = true;
                    filterTid = filterTid.substring(2);
                }
                if (filterTid.length() > 0) finalQuery = filterTid;
            }
            List<String> otherKeywords = new ArrayList<String>();
            for (Map.Entry<String, String> e : extend.entrySet()) {
                String v = e.getValue();
                if (v == null || v.length() == 0) continue;
                if ("date".equals(e.getKey())) {
                    dateFilter = v;
                } else if (!"tid".equals(e.getKey())) {
                    otherKeywords.add(v);
                }
            }
            if (!otherKeywords.isEmpty()) {
                finalQuery = finalQuery + " " + join(otherKeywords, " ");
            }
        }

        String mediaType = isPlaylist ? "playlist" : "video";
        String query = finalQuery;

        if (query.startsWith("|")) {
            query = query.substring(1);
            String upper = query.toUpperCase();
            if (upper.startsWith("PL")) {
                mediaType = "playlist";
            } else if (upper.startsWith("PD") || upper.startsWith("UC")) {
                mediaType = "channel";
            }
        } else if (query.length() >= 2) {
            String prefix = query.substring(0, 2).toUpperCase();
            if (prefix.equals("PL") || prefix.equals("PD")
                    || prefix.equals("VD") || prefix.equals("ZB")
                    || prefix.equals("DS")) {
                query = query.substring(2).trim();
                if (query.startsWith("_")) query = query.substring(1).trim();
                if (prefix.equals("PD")) {
                    mediaType = "channel";
                } else if (prefix.equals("PL")) {
                    mediaType = "playlist";
                } else if (prefix.equals("ZB")) {
                    mediaType = "zb";
                } else if (prefix.equals("DS")) {
                    mediaType = "dsp";
                    query += " #shorts";
                } else {
                    mediaType = "video";
                }
            } else if (query.toUpperCase().startsWith("UC")) {
                mediaType = "channel";
            }
        }

        if (query.length() == 0 && "zb".equals(mediaType)) {
            query = "直播";
        }
        if (query.length() == 0) {
            return resultJson(page, page, -1, list);
        }

        String cachePrefix = isPlaylist ? "PL_" : "";
        String cacheKey = cachePrefix + finalQuery + "_" + page;

        String apiKey = getApiKey();
        if (apiKey.length() == 0) {
            return resultJson(page, page, -1, list);
        }
        String apiUrl = HOME_URL + "/youtubei/v1/search?key=" + apiKey;
        String payload;
        String usedParams = "";
        if (page == 1) {
            String params = SP_PARAMS.get(mediaType);
            if (params == null) params = "";
            if ("video".equals(mediaType) && dateFilter.length() > 0) {
                String dp = DATE_PARAMS.get(dateFilter);
                if (dp != null) params = dp;
            } else if ("zb".equals(mediaType)) {
                if ("hottest".equals(dateFilter)
                        || "favorite".equals(dateFilter)) {
                    params = "CAMSAkAB";
                } else if ("latest".equals(dateFilter)
                        || "day".equals(dateFilter)) {
                    params = "CAISAkAB";
                } else {
                    params = "EgJAAQ==";
                }
            }
            if (isPlaylist) params = "EgIQAw==";
            usedParams = params;
            payload = searchPayload(query, params);
            if (payload.length() == 0) {
                return resultJson(page, page, -1, list);
            }
        } else {
            String token = cachedToken(cacheKey);
            if (token.length() == 0) {
                return resultJson(page, page, -1, list);
            }
            payload = browsePayload(null, token);
        }

        String resp = fetchPost(apiUrl, payload);
        JSONObject jsonObj = parseJson(resp);
        List<RenderNode> nodes = new ArrayList<RenderNode>();
        findRenderNodes(jsonObj, nodes);
        SpiderLog.log("yt-search-fix1 query=" + query + " sp=" + usedParams
                + " media=" + mediaType + " page=" + page
                + " apiKeyLen=" + apiKey.length()
                + " respLen=" + resp.length()
                + " nodes=" + nodes.size());
        // yt-search-fix1: PL 搜索 0 节点时换 spParams 的 playlist
        // 参数再试，再不行不带 params 试（沙箱实测两种 sp 都回
        // ~20 个 lockup 合集，0 节点说明手机端响应异常）。
        if (page == 1 && nodes.isEmpty() && isPlaylist) {
            String[] retryParams = {"CAISAhAD", ""};
            for (String rp : retryParams) {
                String r2 = fetchPost(apiUrl, searchPayload(query, rp));
                JSONObject j2 = parseJson(r2);
                List<RenderNode> n2 = new ArrayList<RenderNode>();
                findRenderNodes(j2, n2);
                SpiderLog.log("yt-search-fix1 retry query=" + query
                        + " sp=" + rp + " respLen=" + r2.length()
                        + " nodes=" + n2.size());
                if (!n2.isEmpty()) {
                    resp = r2;
                    jsonObj = j2;
                    nodes = n2;
                    break;
                }
            }
        }

        Set<String> seen = new HashSet<String>();
        for (RenderNode item : nodes) {
            String title = extractTitle(item.node);
            if (title.length() == 0) continue;
            String pic = extractThumb(item.node);
            if ("playlist".equals(item.type)) {
                if ("zb".equals(mediaType)) continue;
                String pId = str(item.node, "playlistId");
                if (pId.length() == 0) pId = str(item.node, "contentId");
                if (pId.length() == 0 || seen.contains(pId)) continue;
                seen.add(pId);
                list.put(vod("PL@@@" + pId, title, pic,
                        buildPlaylistRemarks(item.node)));
            } else if ("channel".equals(item.type)) {
                if ("zb".equals(mediaType)) continue;
                String cId = str(item.node, "channelId");
                if (cId.length() == 0) cId = str(item.node, "contentId");
                if (cId.length() == 0 || seen.contains(cId)) continue;
                seen.add(cId);
                JSONObject v = vod("PD@@@" + cId, title, pic,
                        buildChannelRemarks(item.node));
                try {
                    v.put("vod_tag", "folder");
                } catch (Throwable ignored) {
                }
                list.put(v);
            } else if ("video".equals(item.type)) {
                String vId = str(item.node, "videoId");
                if (vId.length() == 0) vId = str(item.node, "contentId");
                if (vId.length() == 0 || seen.contains(vId)) continue;
                boolean[] live = checkLiveStatus(item.node);
                if ("zb".equals(mediaType) && !live[0] && !live[1]
                        && item.node.has("lengthText")) {
                    continue;
                }
                seen.add(vId);
                if (pic.length() == 0) {
                    pic = "https://img.youtube.com/vi/" + vId
                            + "/hqdefault.jpg";
                }
                String vodIdPrefix = "zb".equals(mediaType)
                        ? "ZB@@@" : "VD@@@";
                list.put(vod(vodIdPrefix + vId, title, pic,
                        buildVideoRemarks(item.node)));
            }
        }

        cacheNextToken(jsonObj, cachePrefix + finalQuery + "_" + (page + 1));
        SpiderLog.log("yt-search-fix1 result query=" + query
                + " list=" + list.length());
        return resultJson(page, page + 1, 9999, list);
    }

    // ---------- player (ytMpd) ----------

    private static String parseLengthSeconds(Object ls) {
        if (ls instanceof String) return "PT" + ls + "S";
        if (ls instanceof Number) {
            return "PT" + Math.round(((Number) ls).doubleValue()) + "S";
        }
        return "PT0S";
    }

    private static Map<String, String> cachedClientInfo;
    private static long clientInfoAt;
    private static String cachedVisitorData = "";
    private static long visitorDataAt;

    private static synchronized Map<String, String> getYouTubeClientInfo() {
        long now = System.currentTimeMillis();
        if (cachedClientInfo != null && now - clientInfoAt < 1800000L) {
            return cachedClientInfo;
        }
        Map<String, String> info = new HashMap<String, String>();
        String body = fetchGet("https://www.youtube.com/sw.js");
        Matcher m = Pattern.compile(
                "\"client\":\\s*\\{\\s*\"hl\":\\s*\"([^\"]+)\",\\s*\"gl\":"
                        + "\\s*\"([^\"]+)\",\\s*\"clientName\":\\s*\"([^\"]+)\","
                        + "\\s*\"clientVersion\":\\s*\"([^\"]+)\"")
                .matcher(body);
        if (m.find()) {
            info.put("hl", m.group(1));
            info.put("gl", m.group(2));
            info.put("clientName", m.group(3));
            info.put("clientVersion", m.group(4));
        } else {
            info.put("hl", "zh-CN");
            info.put("gl", "US");
            info.put("clientName", "WEB");
            info.put("clientVersion", "2.20240228.00.00");
        }
        cachedClientInfo = info;
        clientInfoAt = now;
        return info;
    }

    private static synchronized String getVisitorData(
            Map<String, String> clientInfo) {
        long now = System.currentTimeMillis();
        if (cachedVisitorData.length() > 0
                && now - visitorDataAt < 1800000L) {
            return cachedVisitorData;
        }
        try {
            JSONObject request = new JSONObject();
            request.put("internalExperimentFlags", new JSONArray());
            request.put("useSsl", true);
            JSONObject client = new JSONObject();
            client.put("utcOffsetMinutes", 0);
            client.put("hl", clientInfo.get("hl"));
            client.put("clientName", clientInfo.get("clientName"));
            client.put("gl", clientInfo.get("gl"));
            client.put("clientScreen", "WATCH");
            client.put("clientVersion", clientInfo.get("clientVersion"));
            client.put("platform", "DESKTOP");
            JSONObject user = new JSONObject();
            user.put("lockedSafetyMode", false);
            JSONObject context = new JSONObject();
            context.put("request", request);
            context.put("client", client);
            context.put("user", user);
            JSONObject payload = new JSONObject();
            payload.put("context", context);
            JSONObject data = parseJson(fetchPost(
                    "https://www.youtube.com/youtubei/v1/visitor_id"
                            + "?prettyPrint=false",
                    payload.toString()));
            if (data != null) {
                JSONObject rc = asObj(data.opt("responseContext"));
                if (rc != null && str(rc, "visitorData").length() > 0) {
                    cachedVisitorData = str(rc, "visitorData");
                    visitorDataAt = now;
                    return cachedVisitorData;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static String parseSignatureCipher(String cipherStr) {
        String streamUrl = "";
        String sig = "";
        String sp = "sig";
        for (String part : cipherStr.split("&")) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            String key = part.substring(0, eq);
            String val = part.substring(eq + 1);
            try {
                val = URLDecoder.decode(val, "UTF-8");
            } catch (Throwable ignored) {
            }
            if ("url".equals(key)) {
                streamUrl = val;
            } else if ("s".equals(key)) {
                sig = val;
            } else if ("sp".equals(key)) {
                sp = val;
            }
        }
        if (streamUrl.length() > 0 && sig.length() > 0) {
            return streamUrl + "&" + sp + "=" + sig;
        }
        return streamUrl;
    }

    public static String extractVideoId(String rawUrl) {
        if (rawUrl == null) return "";
        if (rawUrl.length() == 11) return rawUrl;
        Matcher m = Pattern.compile("[?&]v=([^&#]+)").matcher(rawUrl);
        if (m.find()) return m.group(1);
        Matcher mp = Pattern.compile("/(embed|v|shorts)/([^/?#]+)")
                .matcher(rawUrl);
        if (mp.find()) return mp.group(2);
        if (rawUrl.length() > 11) {
            String last11 = rawUrl.substring(rawUrl.length() - 11);
            if (last11.matches("^[a-zA-Z0-9_-]{11}$")) return last11;
        }
        return rawUrl;
    }

    /** @return title,pic,author,description,publishDate,viewCount,
     *          likeCount,category,keywords */
    public static String[] getVideoDetails(String videoId) {
        String[] out = {"YouTube 视频",
                "https://img.youtube.com/vi/" + videoId + "/hqdefault.jpg",
                "YouTube", "无描述", "", "", "", "", ""};
        try {
            Map<String, String> clientInfo = getYouTubeClientInfo();
            String visitorData = getVisitorData(clientInfo);
            JSONObject client = new JSONObject();
            client.put("clientName", "WEB");
            client.put("clientVersion", "2.20240228.00.00");
            client.put("hl", clientInfo.get("hl"));
            client.put("gl", clientInfo.get("gl"));
            client.put("visitorData", visitorData);
            JSONObject context = new JSONObject();
            context.put("client", client);
            JSONObject payload = new JSONObject();
            payload.put("context", context);
            payload.put("videoId", videoId);
            JSONObject data = parseJson(fetchWithHeaders(
                    "https://youtubei.googleapis.com/youtubei/v1/player"
                            + "?prettyPrint=false",
                    payload.toString(), UA, visitorData));
            if (data == null) return out;
            JSONObject vd = asObj(data.opt("videoDetails"));
            if (vd == null) return out;
            if (str(vd, "title").length() > 0) out[0] = str(vd, "title");
            if (str(vd, "author").length() > 0) out[2] = str(vd, "author");
            if (str(vd, "shortDescription").length() > 0) {
                out[3] = str(vd, "shortDescription");
            } else if (str(vd, "description").length() > 0) {
                out[3] = str(vd, "description");
            }
            JSONObject thumb = asObj(vd.opt("thumbnail"));
            if (thumb != null) {
                JSONArray thumbs = asArr(thumb.opt("thumbnails"));
                if (thumbs != null && thumbs.length() > 0) {
                    JSONObject last = asObj(thumbs.opt(thumbs.length() - 1));
                    if (last != null && str(last, "url").length() > 0) {
                        out[1] = str(last, "url");
                    }
                }
            }
            out[4] = str(vd, "publishDate");
            out[5] = str(vd, "viewCount");
            out[6] = str(vd, "likeCount");
            JSONArray kws = asArr(vd.opt("keywords"));
            if (kws != null && kws.length() > 0) {
                if (kws.opt(0) instanceof String) {
                    out[7] = (String) kws.opt(0);
                }
                List<String> kwStrings = new ArrayList<String>();
                for (int i = 0; i < kws.length(); i++) {
                    if (kws.opt(i) instanceof String) {
                        kwStrings.add((String) kws.opt(i));
                    }
                }
                out[8] = join(kwStrings, ",");
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String fetchWithHeaders(String url, String payload,
            String ua, String visitorData) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("Accept-Encoding", "gzip");
            if (visitorData != null && visitorData.length() > 0) {
                conn.setRequestProperty("X-Goog-Visitor-Id", visitorData);
            }
            byte[] body = payload.getBytes("UTF-8");
            OutputStream os = conn.getOutputStream();
            os.write(body);
            os.close();
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream()
                    : conn.getInputStream();
            if (in == null) return "";
            if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) {
                in = new GZIPInputStream(in);
            }
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            br.close();
            return sb.toString();
        } catch (Throwable e) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String htmlSpecialChars(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&#34;")
                .replace("'", "&#39;");
    }

    private static String numStr(Object o) {
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            if (d == Math.floor(d)) return String.valueOf((long) d);
            return String.valueOf(d);
        }
        return o == null ? "" : String.valueOf(o);
    }

    /** 一条 adaptiveFormat 解析结果。 */
    private static final class Stream {
        String id = "";
        String url = "";
        String mimeType = "";
        String width = "";
        String height = "";
        String codecs = "";
        long bandwidth;
        String frameRate = "";
        String duration = "";
        String audioSamplingRate = "";
        String indexRange = "";
        String initRange = "";
    }

    private static void parseStreams(JSONArray formats,
            List<Stream> vStreams, List<Stream> aStreams) {
        if (formats == null) return;
        Pattern codecRe = Pattern.compile("codecs=\"([^\"]+)\"");
        for (int i = 0; i < formats.length(); i++) {
            JSONObject sm = asObj(formats.opt(i));
            if (sm == null) continue;
            String mimeType = str(sm, "mimeType");
            if (mimeType.length() == 0) continue;
            JSONObject indexRange = asObj(sm.opt("indexRange"));
            JSONObject initRange = asObj(sm.opt("initRange"));
            if (indexRange == null || initRange == null) continue;
            String indexStart = str(indexRange, "start");
            String indexEnd = str(indexRange, "end");
            String initStart = str(initRange, "start");
            String initEnd = str(initRange, "end");
            if (indexStart.length() == 0 || indexEnd.length() == 0
                    || initStart.length() == 0 || initEnd.length() == 0) {
                continue;
            }
            String streamUrl = str(sm, "url");
            if (streamUrl.length() == 0) {
                if (str(sm, "signatureCipher").length() > 0) {
                    streamUrl = parseSignatureCipher(
                            str(sm, "signatureCipher"));
                } else if (str(sm, "cipher").length() > 0) {
                    streamUrl = parseSignatureCipher(str(sm, "cipher"));
                }
            }
            if (streamUrl.length() == 0) continue;
            String codec = "";
            Matcher cm = codecRe.matcher(mimeType);
            if (cm.find()) codec = cm.group(1);
            Stream st = new Stream();
            st.id = numStr(sm.opt("itag"));
            st.url = htmlSpecialChars(streamUrl);
            st.mimeType = htmlSpecialChars(mimeType.split(";")[0]);
            st.codecs = htmlSpecialChars(codec);
            Object br = sm.opt("bitrate");
            st.bandwidth = br instanceof Number
                    ? ((Number) br).longValue() : 0;
            st.duration = numStr(sm.opt("approxDurationMs"));
            st.indexRange = indexStart + "-" + indexEnd;
            st.initRange = initStart + "-" + initEnd;
            if (mimeType.contains("video")) {
                st.width = numStr(sm.opt("width"));
                st.height = numStr(sm.opt("height"));
                st.frameRate = numStr(sm.opt("fps"));
                vStreams.add(st);
            } else if (mimeType.contains("audio")) {
                st.audioSamplingRate = numStr(sm.opt("audioSampleRate"));
                aStreams.add(st);
            }
        }
    }

    private static JSONObject clientJson(String[][] pairs) {
        JSONObject c = new JSONObject();
        try {
            for (String[] p : pairs) {
                if ("androidSdkVersion".equals(p[0])) {
                    c.put(p[0], Integer.parseInt(p[1]));
                } else {
                    c.put(p[0], p[1]);
                }
            }
        } catch (Throwable ignored) {
        }
        return c;
    }

    /**
     * ytMpd：多客户端 player API，直播返 HLS，否则拼 DASH MPD
     * data URI。subs 直给 timedtext VTT + 谷歌机翻变体。
     *
     * @return [url, subsJsonArrayString]，失败 url 为错误文案/空
     */
    public static String[] ytMpd(String videoId) {
        Map<String, String> clientInfo = getYouTubeClientInfo();
        String visitorData = getVisitorData(clientInfo);
        String apiUrl = "https://youtubei.googleapis.com/youtubei/v1/player"
                + "?prettyPrint=false";
        String apiKey = getApiKey();
        if (apiKey.length() > 0) apiUrl += "&key=" + apiKey;

        String[][][] clients = {
                {{"clientName", "VISIONOS"}, {"clientVersion", "1.02"},
                        {"deviceMake", "Apple"},
                        {"deviceModel", "RealityDevice14,1"},
                        {"userAgent", "com.google.visionos.youtube/1.02"
                                + "(RealityDevice14,1; U; CPU visionOS"
                                + " 25_6_0 like Mac OS X;)"},
                        {"osName", "visionOS"}, {"osVersion", "25.6.0"},
                        {"hl", "en"}, {"gl", "US"}},
                {{"clientName", "ANDROID_VR"}, {"clientVersion", "1.65.10"},
                        {"deviceMake", "Oculus"},
                        {"deviceModel", "Quest 3"},
                        {"androidSdkVersion", "32"},
                        {"userAgent", "com.google.android.apps.youtube.vr"
                                + ".oculus/1.65.10 (Linux; U; Android 12L;"
                                + " eureka-user Build/SQ3A.220605.009.A1)"
                                + " gzip"},
                        {"osName", "Android"}, {"osVersion", "12L"},
                        {"hl", "en"}, {"gl", "US"}},
                {{"clientName", "ANDROID"}, {"clientVersion", "21.02.35"},
                        {"androidSdkVersion", "30"},
                        {"userAgent", "com.google.android.youtube/21.02.35"
                                + " (Linux; U; Android 11) gzip"},
                        {"osName", "Android"}, {"osVersion", "11"},
                        {"hl", "en"}, {"gl", "US"}},
                {{"clientName", "IOS"}, {"clientVersion", "21.02.3"},
                        {"deviceMake", "Apple"},
                        {"deviceModel", "iPhone16,2"},
                        {"userAgent", "com.google.ios.youtube/21.02.3"
                                + " (iPhone16,2; U; CPU iOS 18_3_2 like"
                                + " Mac OS X;)"},
                        {"osName", "iPhone"}, {"osVersion", "18.3.2.22D82"},
                        {"hl", "en"}, {"gl", "US"}},
        };

        List<Stream> videoStreams = new ArrayList<Stream>();
        List<Stream> audioStreams = new ArrayList<Stream>();
        String duration = "PT0S";
        JSONArray subs = new JSONArray();
        JSONObject playerResponse = null;

        for (String[][] clientPairs : clients) {
            JSONObject client = clientJson(clientPairs);
            String ua = client.optString("userAgent", UA);
            JSONObject data;
            try {
                JSONObject context = new JSONObject();
                context.put("client", client);
                JSONObject cpc = new JSONObject();
                cpc.put("html5Preference", "HTML5_PREF_WANTS");
                JSONObject playbackContext = new JSONObject();
                playbackContext.put("contentPlaybackContext", cpc);
                JSONObject payload = new JSONObject();
                payload.put("context", context);
                payload.put("videoId", videoId);
                payload.put("playbackContext", playbackContext);
                payload.put("contentCheckOk", true);
                payload.put("racyCheckOk", true);
                data = parseJson(fetchWithHeaders(apiUrl, payload.toString(),
                        ua, visitorData));
            } catch (Throwable e) {
                continue;
            }
            if (data == null) continue;
            JSONObject pr = asObj(data.opt("playerResponse"));
            playerResponse = pr != null ? pr : data;

            JSONObject captions = asObj(playerResponse.opt("captions"));
            if (captions != null) {
                JSONObject tracklist = asObj(
                        captions.opt("playerCaptionsTracklistRenderer"));
                if (tracklist != null) {
                    JSONArray tracks = asArr(tracklist.opt("captionTracks"));
                    if (tracks != null && subs.length() == 0) {
                        for (int i = 0; i < tracks.length(); i++) {
                            JSONObject t = asObj(tracks.opt(i));
                            if (t == null) continue;
                            String baseUrl = str(t, "baseUrl");
                            if (baseUrl.length() == 0) continue;
                            if (baseUrl.contains("fmt=")) {
                                baseUrl = baseUrl.replaceAll("fmt=[^&]+",
                                        "fmt=vtt");
                            } else {
                                baseUrl = baseUrl + "&fmt=vtt";
                            }
                            String lang = str(t, "languageCode");
                            String name = lang;
                            JSONObject nameObj = asObj(t.opt("name"));
                            if (nameObj != null
                                    && str(nameObj, "simpleText").length() > 0) {
                                name = str(nameObj, "simpleText");
                            }
                            try {
                                JSONObject sub = new JSONObject();
                                sub.put("name", name);
                                sub.put("url", baseUrl);
                                sub.put("format", "text/vtt");
                                sub.put("ext", "vtt");
                                subs.put(sub);
                                if (!lang.toLowerCase().startsWith("zh")) {
                                    JSONObject g = new JSONObject();
                                    g.put("name", name + " [谷歌机翻]");
                                    g.put("url", baseUrl
                                            + "&tlang=zh-CN&engine=google");
                                    g.put("format", "text/vtt");
                                    g.put("ext", "vtt");
                                    subs.put(g);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }

            JSONObject streamingData = asObj(
                    playerResponse.opt("streamingData"));
            if (streamingData == null) continue;

            boolean isLive = false;
            JSONObject vd = asObj(playerResponse.opt("videoDetails"));
            if (vd != null) {
                if (vd.optBoolean("isLive", false)) isLive = true;
                if (vd.optBoolean("isLiveContent", false)) isLive = true;
                if (vd.has("lengthSeconds")) {
                    duration = parseLengthSeconds(vd.opt("lengthSeconds"));
                }
            }

            String hlsUrl = str(streamingData, "hlsManifestUrl");
            if (hlsUrl.length() > 0) {
                return new String[]{hlsUrl, subs.toString()};
            }
            if (isLive && hlsUrl.length() > 0) {
                return new String[]{hlsUrl, subs.toString()};
            }

            videoStreams.clear();
            audioStreams.clear();
            parseStreams(asArr(streamingData.opt("adaptiveFormats")),
                    videoStreams, audioStreams);
            parseStreams(asArr(streamingData.opt("formats")),
                    videoStreams, audioStreams);
            if (!videoStreams.isEmpty() || !audioStreams.isEmpty()) break;
        }

        if (videoStreams.isEmpty() && audioStreams.isEmpty()) {
            return new String[]{"未能提取到音视频流链接", "[]"};
        }

        if ("PT0S".equals(duration) && playerResponse != null) {
            JSONObject microformat = asObj(playerResponse.opt("microformat"));
            if (microformat != null) {
                JSONObject renderer = asObj(
                        microformat.opt("playerMicroformatRenderer"));
                if (renderer != null && renderer.has("lengthSeconds")) {
                    duration = parseLengthSeconds(
                            renderer.opt("lengthSeconds"));
                }
            }
        }
        if ("PT0S".equals(duration)) {
            long maxMs = 0;
            List<Stream> all = new ArrayList<Stream>(videoStreams);
            all.addAll(audioStreams);
            for (Stream s : all) {
                try {
                    long ms = Long.parseLong(s.duration);
                    if (ms > maxMs) maxMs = ms;
                } catch (Throwable ignored) {
                }
            }
            duration = maxMs > 0
                    ? "PT" + Math.round(maxMs / 1000.0) + "S" : "PT1800S";
        }

        String mpd = createMpdFromStreams(videoStreams, audioStreams,
                duration);
        String encoded = base64(mpd.getBytes(java.nio.charset.Charset
                .forName("UTF-8")));
        return new String[]{"data:application/dash+xml;base64," + encoded,
                subs.toString()};
    }

    private static String base64(byte[] data) {
        final char[] table = ("ABCDEFGHIJKLMNOPQRSTUVWXYZ"
                + "abcdefghijklmnopqrstuvwxyz0123456789+/").toCharArray();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xff;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xff : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xff : 0;
            sb.append(table[b0 >> 2]);
            sb.append(table[((b0 & 3) << 4) | (b1 >> 4)]);
            sb.append(i + 1 < data.length
                    ? table[((b1 & 15) << 2) | (b2 >> 6)] : '=');
            sb.append(i + 2 < data.length ? table[b2 & 63] : '=');
        }
        return sb.toString();
    }

    private static String createMpdFromStreams(List<Stream> videoStreams,
            List<Stream> audioStreams, String duration) {
        StringBuilder mpd = new StringBuilder();
        mpd.append("<MPD xmlns='urn:mpeg:dash:schema:mpd:2011' ");
        mpd.append("xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' ");
        mpd.append("xsi:schemaLocation='urn:mpeg:dash:schema:mpd:2011"
                + " http://www.w3.org/2001/XMLSchema-instance' ");
        mpd.append("type='static' mediaPresentationDuration='");
        mpd.append(duration);
        mpd.append("' minBufferTime='PT1.500S'"
                + " profiles='urn:mpeg:dash:profile:isoff-on-demand:2011'>");
        mpd.append("\n<Period duration='").append(duration)
                .append("' start='PT0S'>\n");
        if (!videoStreams.isEmpty()) {
            mpd.append("  <AdaptationSet lang='chi'>\n");
            mpd.append("    <ContentComponent contentType='video'/>\n");
            for (Stream v : videoStreams) {
                mpd.append("    <Representation id='").append(v.id)
                        .append("' bandwidth='").append(v.bandwidth)
                        .append("' ");
                mpd.append("mimeType='").append(v.mimeType)
                        .append("' width='").append(v.width).append("' ");
                mpd.append("height='").append(v.height)
                        .append("' frameRate='").append(v.frameRate)
                        .append("' ");
                mpd.append("codecs='").append(v.codecs)
                        .append("' maxPlayoutRate='1' startWithSAP='1'>\n");
                mpd.append("      <BaseURL>").append(v.url)
                        .append("</BaseURL>\n");
                mpd.append("      <SegmentBase indexRange='")
                        .append(v.indexRange).append("'>\n");
                mpd.append("        <Initialization range='")
                        .append(v.initRange).append("'/>\n");
                mpd.append("      </SegmentBase>\n");
                mpd.append("    </Representation>\n");
            }
            mpd.append("  </AdaptationSet>\n");
        }
        if (!audioStreams.isEmpty()) {
            mpd.append("  <AdaptationSet lang='chi'>\n");
            mpd.append("    <ContentComponent contentType='audio'/>\n");
            for (Stream a : audioStreams) {
                mpd.append("    <Representation id='").append(a.id)
                        .append("' bandwidth='").append(a.bandwidth)
                        .append("' ");
                mpd.append("mimeType='").append(a.mimeType)
                        .append("' audioSamplingRate='")
                        .append(a.audioSamplingRate).append("' ");
                mpd.append("codecs='").append(a.codecs)
                        .append("' maxPlayoutRate='1' startWithSAP='1'>\n");
                mpd.append("      <BaseURL>").append(a.url)
                        .append("</BaseURL>\n");
                mpd.append("      <SegmentBase indexRange='")
                        .append(a.indexRange).append("'>\n");
                mpd.append("        <Initialization range='")
                        .append(a.initRange).append("'/>\n");
                mpd.append("      </SegmentBase>\n");
                mpd.append("    </Representation>\n");
            }
            mpd.append("  </AdaptationSet>\n");
        }
        mpd.append("</Period>\n</MPD>");
        return mpd.toString();
    }

    // ---------- spider surface (nInit/nHome/nCate/nSearch/nDetail/nPlayer) ----------

    /** extend: {"youtube_txt":"<url>"} 或直接 url；本地兜底
     *  /storage/emulated/0/lz/youtube.txt（原 Go 同路径）。 */
    public static synchronized void init(String extend) {
        if (configLoaded) return;
        configLoaded = true;
        String jsonStr = "";
        String configUrl = "";
        if (extend != null && extend.trim().length() > 0) {
            String ext = extend.trim();
            if (ext.startsWith("{")) {
                JSONObject extObj = parseJson(ext);
                if (extObj != null) configUrl = str(extObj, "youtube_txt");
            } else if (ext.startsWith("http")) {
                configUrl = ext;
            }
        }
        if (configUrl.length() > 0) jsonStr = fetchGet(configUrl);
        if (jsonStr.length() == 0) {
            jsonStr = readFile("/storage/emulated/0/lz/youtube.txt");
        }
        if (jsonStr.length() == 0) {
            jsonStr = readFile("/storage/emulated/0/lz/youtube.json");
        }
        if (jsonStr.length() > 0) {
            JSONObject root = parseJson(jsonStr);
            if (root != null) {
                if (root.has("class")) {
                    classesJson = String.valueOf(root.opt("class"));
                }
                if (root.has("filters")) {
                    filtersJson = String.valueOf(root.opt("filters"));
                }
            }
        }
        if ("[]".equals(classesJson)) {
            classesJson = "[{\"type_id\":\"VD_动作电影\","
                    + "\"type_name\":\"动作电影\"},"
                    + "{\"type_id\":\"VD_PL电视剧\","
                    + "\"type_name\":\"PL电视剧\"},"
                    + "{\"type_id\":\"VD_纪录片\","
                    + "\"type_name\":\"纪录片\"}]";
        }
    }

    private static String readFile(String path) {
        try {
            File f = new File(path);
            if (!f.isFile()) return "";
            InputStream in = new FileInputStream(f);
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            br.close();
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    public static String home(boolean filter) {
        init("");
        return "{\"class\":" + classesJson + ",\"filters\":"
                + filtersJson + "}";
    }

    public static String cate(String tid, String pg,
            Map<String, String> extend) {
        init("");
        return getSearchData(tid == null ? "" : tid,
                pg == null ? "1" : pg, extend);
    }

    public static String search(String key, String pg) {
        init("");
        return getSearchData(key == null ? "" : key,
                pg == null ? "1" : pg, null);
    }

    /** 合集全部集（最多 20 页 continuation），[name, watchUrl]。 */
    public static List<String[]> playlistEpisodes(String playlistId) {
        List<String[]> out = new ArrayList<String[]>();
        Set<String> seen = new HashSet<String>();
        String continuationToken = "";
        for (int page = 1; page <= 20; page++) {
            List<RenderNode> nodes = new ArrayList<RenderNode>();
            JSONObject jsonObj;
            String apiUrl = HOME_URL + "/youtubei/v1/browse?key="
                    + getApiKey();
            if (page == 1) {
                String browseId = playlistId.startsWith("VL")
                        ? playlistId : "VL" + playlistId;
                jsonObj = parseJson(fetchPost(apiUrl,
                        browsePayload(browseId, null)));
            } else {
                if (continuationToken.length() == 0) break;
                jsonObj = parseJson(fetchPost(apiUrl,
                        browsePayload(null, continuationToken)));
            }
            findRenderNodes(jsonObj, nodes);
            for (RenderNode item : nodes) {
                if (!"video".equals(item.type)) continue;
                String vId = str(item.node, "videoId");
                if (vId.length() == 0) vId = str(item.node, "contentId");
                String vTitle = extractTitle(item.node);
                if (vId.length() > 0 && vTitle.length() > 0
                        && !seen.contains(vId)) {
                    seen.add(vId);
                    out.add(new String[]{
                            "[" + buildVideoRemarks(item.node) + "] "
                                    + vTitle,
                            "https://www.youtube.com/watch?v=" + vId});
                }
            }
            if (jsonObj != null) {
                List<String> tokens = new ArrayList<String>();
                findTokens(jsonObj, tokens);
                continuationToken = tokens.isEmpty() ? ""
                        : tokens.get(tokens.size() - 1);
            } else {
                break;
            }
        }
        return out;
    }

    public static String detail(String idStr) {
        init("");
        if (idStr == null || idStr.length() == 0) return "";
        String[] parts = idStr.split("@@@", -1);
        if (parts.length < 2) return "";
        String prefix = parts[0];
        String realId = parts[1];
        JSONObject vodMap = new JSONObject();
        try {
            vodMap.put("vod_id", idStr);
            vodMap.put("vod_play_from", "YouTube直连");
            if ("VD".equals(prefix) || "ZB".equals(prefix)
                    || "DS".equals(prefix)) {
                String[] d = getVideoDetails(realId);
                vodMap.put("vod_name", cleanTitle(d[0]));
                vodMap.put("vod_pic", d[1]);
                vodMap.put("vod_actor", d[2]);
                vodMap.put("vod_director", d[2]);
                vodMap.put("vod_content", d[3]);
                vodMap.put("vod_play_url", "立即播放$"
                        + "https://www.youtube.com/watch?v=" + realId);
                String remarks = d[2];
                if (d[5].length() > 0) {
                    remarks += " · " + d[5] + " 次观看";
                }
                if (d[6].length() > 0) {
                    remarks += " · " + d[6] + " 赞";
                }
                vodMap.put("vod_remarks", remarks);
                if (d[4].length() >= 4) {
                    String year = d[4].substring(0, 4);
                    try {
                        Integer.parseInt(year);
                        vodMap.put("vod_year", year);
                    } catch (Throwable ignored) {
                    }
                }
                vodMap.put("vod_class",
                        d[7].length() > 0 ? d[7] : "YouTube");
                vodMap.put("vod_area", "");
                if (d[8].length() > 0) vodMap.put("vod_tag", d[8]);
            } else if ("PL".equals(prefix) || "CV".equals(prefix)) {
                List<String> episodes = new ArrayList<String>();
                String mainTitle = "";
                String firstPic = "";
                if ("PL".equals(prefix)) {
                    // 先取标题/首图（第一页），再全量集
                    String browseId = realId.startsWith("VL")
                            ? realId : "VL" + realId;
                    JSONObject jsonObj = parseJson(fetchPost(
                            HOME_URL + "/youtubei/v1/browse?key="
                                    + getApiKey(),
                            browsePayload(browseId, null)));
                    List<RenderNode> nodes = new ArrayList<RenderNode>();
                    findRenderNodes(jsonObj, nodes);
                    for (RenderNode item : nodes) {
                        if ("playlist".equals(item.type)) {
                            mainTitle = extractTitle(item.node);
                            break;
                        }
                    }
                    for (String[] ep : playlistEpisodes(realId)) {
                        String e = ep[0] + "$" + ep[1];
                        if (!episodes.contains(e)) episodes.add(e);
                    }
                    for (RenderNode item : nodes) {
                        if ("video".equals(item.type)
                                && firstPic.length() == 0) {
                            firstPic = extractThumb(item.node);
                        }
                    }
                } else {
                    mainTitle = "频道视频选集";
                    String cId = realId;
                    for (int page = 1; page <= 20; page++) {
                        JSONArray vods = fetchChannelItems(cId, page,
                                "CV@@@" + cId);
                        if (vods.length() == 0) break;
                        for (int i = 0; i < vods.length(); i++) {
                            JSONObject v = asObj(vods.opt(i));
                            if (v == null) continue;
                            String vid = str(v, "vod_id");
                            if (vid.startsWith("VD@@@")) {
                                vid = vid.substring(5);
                            }
                            String e = "[" + str(v, "vod_remarks") + "] "
                                    + str(v, "vod_name") + "$"
                                    + "https://www.youtube.com/watch?v="
                                    + vid;
                            if (!episodes.contains(e)) episodes.add(e);
                            if (firstPic.length() == 0) {
                                firstPic = str(v, "vod_pic");
                            }
                        }
                    }
                }
                if (mainTitle.length() == 0) {
                    mainTitle = "CV".equals(prefix)
                            ? "频道视频选集" : "YouTube 选集";
                }
                vodMap.put("vod_name", mainTitle);
                if (firstPic.length() > 0) vodMap.put("vod_pic", firstPic);
                if (!episodes.isEmpty()) {
                    vodMap.put("vod_remarks", "共 " + episodes.size() + " 集");
                }
                vodMap.put("vod_play_url", join(episodes, "#"));
            }
            JSONObject res = new JSONObject();
            JSONArray list = new JSONArray();
            list.put(vodMap);
            res.put("list", list);
            return res.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    public static String player(String flag, String id) {
        init("");
        if (id == null || id.length() == 0) return "";
        String videoId = extractVideoId(id);
        String[] mpd = ytMpd(videoId);
        try {
            JSONObject playRes = new JSONObject();
            playRes.put("parse", 0);
            playRes.put("play", 1);
            playRes.put("url", mpd[0]);
            JSONObject header = new JSONObject();
            header.put("User-Agent", UA);
            playRes.put("header", header);
            JSONArray subs = parseJsonArray(mpd[1]);
            if (subs != null && subs.length() > 0) {
                playRes.put("subs", subs);
            }
            return playRes.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private static JSONArray parseJsonArray(String s) {
        try {
            return s == null ? null : new JSONArray(s);
        } catch (Throwable e) {
            return null;
        }
    }
}
