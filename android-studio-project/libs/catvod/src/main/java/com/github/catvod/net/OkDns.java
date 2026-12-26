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
        add("https://dns.alidns.com/resolve");
    }};
    private final Map<String, List<InetAddress>> cache = new ConcurrentHashMap<String, List<InetAddress>>();
    private volatile OkHttpClient dohClient;
    // tvbox-align-fix6: last lookup provenance for spider-debug.
    // fix4/5 swallowed every DoH failure, so doh=2 with the same
    // system-DNS ip was indistinguishable from DoH returning it.
    public static volatile String lastDiag = "none";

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
            dohUrls.add("https://dns.alidns.com/resolve");
        }
        cache.clear();
    }

    public String mode() {
        return "hosts=" + hosts.size() + " doh=" + dohUrls.size();
    }

    @Override
    public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        String host = hostname.toLowerCase();
        // duoju-relay-fix: IP literals and localhost must never go
        // through DoH (127.0.0.1 relay/backend waited seconds).
        if ("localhost".equals(host) || host.matches("^[0-9.]+$") || host.indexOf(':') >= 0) {
            List<InetAddress> out = new ArrayList<InetAddress>();
            out.add(InetAddress.getByName(host));
            lastDiag = host + " literal";
            return out;
        }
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
        StringBuilder diag = new StringBuilder();
        for (String doh : urls) {
            try {
                List<InetAddress> out = queryDoh(doh, host);
                diag.append(' ').append(shortDoh(doh)).append('=')
                        .append(out.isEmpty() ? "empty" : out.get(0).getHostAddress());
                if (!out.isEmpty()) {
                    cache.put(host, out);
                    lastDiag = host + " via=doh" + diag;
                    return out;
                }
            } catch (Throwable t) {
                diag.append(' ').append(shortDoh(doh)).append("=err:")
                        .append(t.getClass().getSimpleName());
            }
        }
        List<InetAddress> sys = Dns.SYSTEM.lookup(hostname);
        lastDiag = host + " via=system" + diag + " sys="
                + (sys.isEmpty() ? "empty" : sys.get(0).getHostAddress());
        return sys;
    }

    private static String shortDoh(String doh) {
        int a = doh.indexOf("://");
        int b = a < 0 ? -1 : doh.indexOf('/', a + 3);
        return b < 0 ? doh : doh.substring(a + 3, b);
    }

    // tvbox-align-fix6: TVBox config doh urls are RFC8484 wire
    // endpoints (application/dns-message, used by OkHttp's
    // DnsOverHttps). This client speaks dns-json, whose Ali/
    // Google path is /resolve -- querying alidns /dns-query
    // with name/type always failed silently in fix4/5.
    private static String jsonEndpoint(String doh) {
        if ((doh.contains("dns.alidns.com") || doh.contains("dns.google"))
                && doh.endsWith("/dns-query")) {
            return doh.substring(0, doh.length() - "/dns-query".length())
                    + "/resolve";
        }
        return doh;
    }

    private List<InetAddress> queryDoh(String doh, String host) throws Exception {
        if (dohClient == null) {
            dohClient = new OkHttpClient.Builder()
                    .dns(Dns.SYSTEM)
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build();
        }
        // A first and return on hit: fix4/5 queried AAAA after A
        // in one try, so an AAAA failure discarded good A results
        // and lookup silently fell back to system DNS.
        List<InetAddress> out = queryType(doh, host, "A", 1);
        if (!out.isEmpty()) return out;
        return queryType(doh, host, "AAAA", 28);
    }

    private List<InetAddress> queryType(String doh, String host,
                                        String type, int want) throws Exception {
        List<InetAddress> out = new ArrayList<InetAddress>();
        String base = jsonEndpoint(doh);
        String sep = base.contains("?") ? "&" : "?";
        Request req = new Request.Builder()
                .url(base + sep + "name=" + host + "&type=" + type)
                .header("Accept", "application/dns-json")
                .build();
        Response resp = dohClient.newCall(req).execute();
        try {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new java.io.IOException("doh http " + resp.code());
            }
            JSONObject json = new JSONObject(resp.body().string());
            JSONArray answer = json.optJSONArray("Answer");
            if (answer == null) return out;
            for (int i = 0; i < answer.length(); i++) {
                JSONObject item = answer.optJSONObject(i);
                if (item == null || item.optInt("type") != want) continue;
                String data = item.optString("data", "");
                if (data.length() == 0) continue;
                try { out.add(InetAddress.getByName(data)); }
                catch (Throwable ignored) { }
            }
        } finally {
            resp.close();
        }
        return out;
    }
}
