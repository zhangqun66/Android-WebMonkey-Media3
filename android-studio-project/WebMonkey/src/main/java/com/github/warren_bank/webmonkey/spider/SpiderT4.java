package com.github.warren_bank.webmonkey.spider;

import android.util.Base64;

import com.github.catvod.crawler.Spider;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SpiderT4：type 4 远程源（照 FongMi SiteApi 的 type 4 分支）。
 * api 是远程接口地址，ext 非空时每次请求带 extend=ext（ext 是 http
 * 地址时先取回内容当 extend，和 FongMi fetchExt 一样）；extend 长
 * 度 >1000 改 POST 表单。参数：home filter=true；category
 * ac=detail&t&pg&ext=base64url(筛选)；detail ac=detail&ids；
 * search wd&quick&extend=""(&pg)；player play&id&flag。
 */
public class SpiderT4 extends Spider {

    private final String api;
    private final int type;
    private String ext;
    private boolean extFetched = false;

    public SpiderT4(String api, String ext) {
        this(api, ext, 4);
    }

    public SpiderT4(String api, String ext, int type) {
        this.api = api == null ? "" : api.trim();
        this.ext = ext == null ? "" : ext;
        this.type = type;
    }

    private String fetchExt() {
        if (!extFetched && ext.startsWith("http")) {
            extFetched = true;
            try {
                String body = httpGet(ext);
                if (body != null && body.length() > 0) ext = body;
            } catch (Throwable ignored) {
            }
        }
        return ext;
    }

    private String call(LinkedHashMap<String, String> params) {
        try {
            return callInner(params);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private String callInner(LinkedHashMap<String, String> params) throws Exception {
        String extend = type == 4 ? fetchExt() : "";
        if (extend.length() > 0 && !params.containsKey("extend")) {
            params.put("extend", extend);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), "UTF-8"))
                    .append('=')
                    .append(URLEncoder.encode(e.getValue(), "UTF-8"));
        }
        if (extend.length() <= 1000) {
            String url = api + (api.contains("?") ? "&" : "?") + sb;
            SpiderLog.log("t4-fix1 GET " + url.substring(0, Math.min(160, url.length())));
            return httpGet(url);
        }
        SpiderLog.log("t4-fix1 POST " + api + " extendLen=" + extend.length());
        return httpPost(api, sb.toString());
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36");
        return readBody(conn);
    }

    private String httpPost(String urlStr, String form) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36");
        OutputStream out = conn.getOutputStream();
        out.write(form.getBytes("UTF-8"));
        out.close();
        return readBody(conn);
    }

    private String readBody(HttpURLConnection conn) throws Exception {
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 400
                ? conn.getInputStream() : conn.getErrorStream();
        if (in == null) throw new IllegalStateException("t4 http " + code);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        String body = new String(bos.toByteArray(), "UTF-8");
        if (body.startsWith("\uFEFF")) body = body.substring(1);
        SpiderLog.log("t4-fix1 http " + code + " len=" + body.length());
        return body;
    }

    @Override
    public String homeContent(boolean filter) {
        LinkedHashMap<String, String> params = new LinkedHashMap<String, String>();
        if (type == 4) params.put("filter", "true");
        return call(params);
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter,
            HashMap<String, String> extend) {
        LinkedHashMap<String, String> params = new LinkedHashMap<String, String>();
        JSONObject obj = new JSONObject();
        if (extend != null) {
            for (Map.Entry<String, String> e : extend.entrySet()) {
                try { obj.put(e.getKey(), e.getValue()); } catch (Exception ignored) {}
            }
        }
        if (type == 4) {
            try {
                params.put("ext", Base64.encodeToString(
                        obj.toString().getBytes("UTF-8"),
                        Base64.URL_SAFE | Base64.NO_WRAP));
            } catch (Exception ignored) {
            }
        } else if (obj.length() > 0) {
            // type1-fix1: FongMi type 1 筛选走 f=<extend json>
            params.put("f", obj.toString());
        }
        params.put("ac", "detail");
        params.put("t", tid == null ? "" : tid);
        params.put("pg", pg == null || pg.length() == 0 ? "1" : pg);
        return call(params);
    }

    @Override
    public String detailContent(List<String> ids) {
        LinkedHashMap<String, String> params = new LinkedHashMap<String, String>();
        params.put("ac", "detail");
        params.put("ids", ids == null || ids.isEmpty() ? "" : ids.get(0));
        return call(params);
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        LinkedHashMap<String, String> params = new LinkedHashMap<String, String>();
        params.put("wd", key == null ? "" : key);
        params.put("quick", String.valueOf(quick));
        params.put("extend", "");
        if (pg != null && !"1".equals(pg)) params.put("pg", pg);
        return call(params);
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        if (type == 1) {
            // type1-fix1: FongMi type 1 播放地址就是 id 本身，直链。
            try {
                JSONObject obj = new JSONObject();
                obj.put("parse", 0);
                obj.put("url", id == null ? "" : id);
                obj.put("flag", flag == null ? "" : flag);
                return obj.toString();
            } catch (Exception e) {
                return "{}";
            }
        }
        LinkedHashMap<String, String> params = new LinkedHashMap<String, String>();
        params.put("play", id == null ? "" : id);
        params.put("flag", flag == null ? "" : flag);
        return call(params);
    }
}
