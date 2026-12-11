package com.github.catvod.net;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * tvbox-align-fix4: FongMi OkDns equivalent. Config hosts mapping
 * first, then config DoH (JSON API form, no extra dependency),
 * then system DNS. WebMonkey previously had no DNS layer at all:
 * Spider.safeDns() was a stub returning null, so a TVBox config
 * with doh/hosts silently did nothing and playback resolved via
 * the system resolver to whatever CDN node it picked (ole 444).
 */
public class OkDns implements Dns {

    private final Map<String, String> hosts = new ConcurrentHashMap<String, String>();
    // tvbox-align-fix5: default playback DoH = TVBox built-in
    // candidates (Tencent, then Ali). Set even before a config
    // is parsed so dynamic py/js/jar playback never falls back
    // to doh=0 system DNS by accident. Config doh replaces it.
    private final List<String> dohUrls = new ArrayList<String>() {{
        add("https://doh.pub/dns-query");
        add("https://dns.alidns.com/dns-query");
    }};
    private final Map<String, List<InetAddress>> cache = new ConcurrentHashMap<String, List<InetAddress>>();
    private volatile OkHttpClient dohClient;

    public synchronized void setHosts(List<String> list) {
        hosts.clear();
        if (list == null) return;
        for (String item : list) {
            if (item == null) continue;
            int i = item.indexOf('=');
            if (i <= 0) continue;
            hosts.put(item.substring(0, i).trim().toLowerCase(), item.substring(i + 1).trim());
        }
        cache.clear();
    }

    public synchronized void setDoh(List<String> urls) {
        dohUrls.clear();
        if (urls != null && !urls.isEmpty()) {
            dohUrls.addAll(urls);
        } else {
            dohUrls.add("https://doh.pub/dns-query");
            dohUrls.add("https://dns.alidns.com/dns-query");
        }
        cache.clear();
    }

    public String mode() {
        return "hosts=" + hosts.size() + " doh=" + dohUrls.size();
    }

    @Override
    public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        String host = hostname.toLowerCase();
        String mapped = hosts.get(host);
        if (mapped == null) {
            for (Map.Entry<String, String> e : hosts.entrySet()) {
                String key = e.getKey();
                if (key.startsWith("*.") && host.endsWith(key.substring(1))) mapped = e.getValue();
            }
        }
        if (mapped != null) {
            List<InetAddress> out = new ArrayList<InetAddress>();
            out.add(InetAddress.getByName(mapped));
            return out;
        }
        List<InetAddress> hit = cache.get(host);
        if (hit != null) return hit;
        List<String> urls;
        synchronized (this) { urls = new ArrayList<String>(dohUrls); }
        for (String doh : urls) {
            try {
                List<InetAddress> out = queryDoh(doh, host);
                if (!out.isEmpty()) {
                    cache.put(host, out);
                    return out;
                }
            } catch (Throwable ignored) {
            }
        }
        return Dns.SYSTEM.lookup(hostname);
    }

    private List<InetAddress> queryDoh(String doh, String host) throws Exception {
        if (dohClient == null) {
            dohClient = new OkHttpClient.Builder()
                    .dns(Dns.SYSTEM)
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build();
        }
        List<InetAddress> out = new ArrayList<InetAddress>();
        String[] types = {"A", "AAAA"};
        for (String type : types) {
            String sep = doh.contains("?") ? "&" : "?";
            Request req = new Request.Builder()
                    .url(doh + sep + "name=" + host + "&type=" + type)
                    .header("Accept", "application/dns-json")
                    .build();
            Response resp = dohClient.newCall(req).execute();
            try {
                if (!resp.isSuccessful() || resp.body() == null) continue;
                JSONObject json = new JSONObject(resp.body().string());
                JSONArray answer = json.optJSONArray("Answer");
                if (answer == null) continue;
                for (int i = 0; i < answer.length(); i++) {
                    JSONObject item = answer.optJSONObject(i);
                    if (item == null) continue;
                    int t = item.optInt("type");
                    if (t != 1 && t != 28) continue;
                    String data = item.optString("data", "");
                    if (data.length() == 0) continue;
                    try { out.add(InetAddress.getByName(data)); } catch (Throwable ignored) { }
                }
            } finally {
                resp.close();
            }
        }
        return out;
    }
}
