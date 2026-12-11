package com.github.catvod.net;

import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.Dns;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import okio.Okio;

public class OkHttp {

    public static final String POST = "POST";
    public static final String GET = "GET";

    private OkHttpClient client;

    private static class Loader {
        static volatile OkHttp INSTANCE = new OkHttp();
    }

    private static OkHttp get() {
        return Loader.INSTANCE;
    }

    public static Response newCall(Request request) throws IOException {
        return client().newCall(request).execute();
    }

    public static Response newCall(String url) throws IOException {
        return client().newCall(new Request.Builder().url(url).build()).execute();
    }

    public static Response newCall(String url, Map<String, String> header) throws IOException {
        return client().newCall(new Request.Builder().url(url).headers(Headers.of(header)).tag(NO_REDIRECT).build()).execute();
    }

    public static String string(String url) {
        return string(url, null);
    }

    public static String string(String url, Map<String, String> header) {
        return string(url, null, header);
    }

    public static String string(String url, Map<String, String> params, Map<String, String> header) {
        return url.startsWith("http") ? new OkRequest(GET, url, params, header).execute(client()).getBody() : "";
    }

    public static String post(String url, Map<String, String> params) {
        return post(url, params, null).getBody();
    }

    public static OkResult post(String url, Map<String, String> params, Map<String, String> header) {
        return new OkRequest(POST, url, params, header).execute(client());
    }

    public static String post(String url, String json) {
        return post(url, json, null).getBody();
    }

    public static OkResult post(String url, String json, Map<String, String> header) {
        return new OkRequest(POST, url, json, header).execute(client());
    }

    public static String getLocation(String url, Map<String, String> header) throws IOException {
        return getLocation(noRedirectClient().newCall(new Request.Builder().url(url).headers(Headers.of(header)).tag(NO_REDIRECT).build()).execute().headers().toMultimap());
    }

    public static String getLocation(Map<String, List<String>> headers) {
        if (headers == null) return null;
        if (headers.containsKey("location")) return headers.get("location").get(0);
        if (headers.containsKey("Location")) return headers.get("Location").get(0);
        return null;
    }

    // tvbox-align-fix4: one base builder for spider + player,
    // FongMi structure. Previously Spider.client()/safeDns()
    // were host stubs returning null, playback built its own
    // divergent client (connectionSpecs, broken deflate), and
    // config doh/hosts/headers never applied.
    private static final OkDns OK_DNS = new OkDns();
    private static final Map<String, String> AUTH = new ConcurrentHashMap<String, String>();
    private static final Map<String, Map<String, String>> HEADER_RULES =
            new ConcurrentHashMap<String, Map<String, String>>();

    public static Dns dns() {
        return OK_DNS;
    }

    public static String dnsMode() {
        return OK_DNS.mode();
    }

    public static synchronized void setConfig(List<String> doh, List<String> hosts,
                                              Map<String, Map<String, String>> headerRules) {
        OK_DNS.setDoh(doh);
        OK_DNS.setHosts(hosts);
        HEADER_RULES.clear();
        if (headerRules != null) HEADER_RULES.putAll(headerRules);
        get().client = null;
    }

    public static synchronized OkHttpClient client() {
        if (get().client == null) get().client = getBuilder().build();
        return get().client;
    }

    /** FongMi OkHttp.player(): same config, isolated dispatcher/pool. */
    public static OkHttpClient player() {
        return client().newBuilder()
                .dispatcher(new Dispatcher())
                .connectionPool(new ConnectionPool())
                .build();
    }

    private static OkHttpClient noRedirectClient() {
        // Tag is set on the request itself in getLocation; an
        // interceptor added here would run after redirectInterceptor.
        return client();
    }

    private static final Object NO_REDIRECT = new Object();

    private static OkHttpClient.Builder getBuilder() {
        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .dns(OK_DNS)
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .hostnameVerifier(new HostnameVerifier() {
                    @Override public boolean verify(String hostname, SSLSession session) {
                        return true;
                    }
                })
                .addInterceptor(authInterceptor())
                .addInterceptor(redirectInterceptor())
                .addNetworkInterceptor(responseInterceptor());
        try {
            final X509TrustManager trustAll = new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            };
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(null, new TrustManager[]{trustAll}, new SecureRandom());
            SSLSocketFactory factory = ssl.getSocketFactory();
            b.sslSocketFactory(factory, trustAll);
        } catch (Throwable ignored) {
        }
        return b;
    }

    /** FongMi RequestInterceptor: remember ?auth= per host, re-apply. */
    private static Interceptor authInterceptor() {
        return new Interceptor() {
            @Override public Response intercept(Chain chain) throws IOException {
                Request request = chain.request();
                String auth = request.url().queryParameter("auth");
                if (auth != null) {
                    AUTH.put(request.url().host(), auth);
                } else {
                    String saved = AUTH.get(request.url().host());
                    if (saved != null) {
                        request = request.newBuilder()
                                .url(request.url().newBuilder()
                                        .addQueryParameter("auth", saved).build())
                                .build();
                    }
                }
                return chain.proceed(request);
            }
        };
    }

    /** FongMi ProxyRedirectInterceptor: manual redirects, keep headers. */
    private static Interceptor redirectInterceptor() {
        return new Interceptor() {
            @Override public Response intercept(Chain chain) throws IOException {
                Request request = chain.request();
                Response response = chain.proceed(request);
                if (request.tag() == NO_REDIRECT) return response;
                int hops = 0;
                while (isRedirect(response.code()) && hops < 20) {
                    String location = response.header("Location");
                    if (location == null) break;
                    HttpUrl url = request.url().resolve(location);
                    if (url == null) break;
                    response.close();
                    Request.Builder next = request.newBuilder().url(url);
                    if (!url.host().equals(request.url().host())) {
                        next.removeHeader("Authorization");
                    }
                    int code = response.code();
                    if (code == 303 || ((code == 301 || code == 302)
                            && !"GET".equals(request.method())
                            && !"HEAD".equals(request.method()))) {
                        next.method("GET", null);
                        next.removeHeader("Content-Length");
                        next.removeHeader("Content-Type");
                    }
                    request = next.build();
                    response = chain.proceed(request);
                    hops++;
                }
                return response;
            }
        };
    }

    private static boolean isRedirect(int code) {
        return code == 300 || code == 301 || code == 302
                || code == 303 || code == 307 || code == 308;
    }

    /**
     * FongMi ResponseInterceptor (network layer): config header
     * rules override per host; deflate decode with zlib probe.
     */
    private static Interceptor responseInterceptor() {
        return new Interceptor() {
            @Override public Response intercept(Chain chain) throws IOException {
                Request request = chain.request();
                Map<String, String> rule = HEADER_RULES.get(request.url().host());
                if (rule != null && !rule.isEmpty()) {
                    Request.Builder b = request.newBuilder();
                    for (Map.Entry<String, String> e : rule.entrySet()) {
                        if (e.getKey() != null && e.getValue() != null) {
                            b.header(e.getKey(), e.getValue());
                        }
                    }
                    request = b.build();
                }
                Response response = chain.proceed(request);
                String encoding = response.header("Content-Encoding");
                if (response.body() == null || encoding == null
                        || !"deflate".equalsIgnoreCase(encoding)) {
                    return response;
                }
                final ResponseBody body = response.body();
                BufferedSource source = body.source();
                source.request(2);
                byte[] head = source.buffer().clone().readByteArray(
                        Math.min(2, source.buffer().size()));
                boolean zlib = head.length == 2
                        && (head[0] & 0x0f) == 8
                        && (((head[0] & 0xff) << 8) + (head[1] & 0xff)) % 31 == 0;
                final InputStream is = new InflaterInputStream(
                        body.byteStream(), new Inflater(!zlib));
                ResponseBody decoded = new ResponseBody() {
                    @Override public MediaType contentType() { return body.contentType(); }
                    @Override public long contentLength() { return -1; }
                    @Override public BufferedSource source() {
                        return Okio.buffer(Okio.source(is));
                    }
                };
                return response.newBuilder()
                        .removeHeader("Content-Encoding")
                        .removeHeader("Content-Length")
                        .body(decoded)
                        .build();
            }
        };
    }
}
