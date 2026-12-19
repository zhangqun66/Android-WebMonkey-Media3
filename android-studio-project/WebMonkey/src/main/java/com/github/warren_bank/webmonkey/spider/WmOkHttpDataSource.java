package com.github.warren_bank.webmonkey.spider;

import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.github.catvod.net.OkDns;
import com.github.catvod.net.OkHttp;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.EventListener;
import okhttp3.Handshake;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * tvbox-align-fix1: TVBox/FongMi plays parse=0 streams through
 * OkHttpDataSource + a dedicated OkHttpClient (30s timeouts,
 * trust-all TLS, redirects followed, spider headers as default
 * request properties on every playlist/segment request).
 * WebMonkey used DefaultHttpDataSource (HttpsURLConnection) plus
 * a local relay that retried the same signed URL; ole EOF and
 * guazi 403 are the symptom. This is the same contract on the
 * OkHttp 3.12.13 already on the classpath via libs:catvod, so
 * no new dependency and no relay burn of signed URLs.
 */
@UnstableApi
public final class WmOkHttpDataSource extends BaseDataSource implements HttpDataSource {

    public static final class Factory implements HttpDataSource.Factory {
        private Map<String, String> defaultRequestProperties =
                Collections.emptyMap();

        @Override
        public Factory setDefaultRequestProperties(
                Map<String, String> defaultRequestProperties) {
            this.defaultRequestProperties = defaultRequestProperties == null
                    ? Collections.<String, String>emptyMap()
                    : new LinkedHashMap<String, String>(defaultRequestProperties);
            return this;
        }

        @Override
        public WmOkHttpDataSource createDataSource() {
            return new WmOkHttpDataSource(defaultRequestProperties);
        }
    }

    private static volatile OkHttpClient client;

    // tvbox-align-fix4: FongMi structure - playback client is
    // OkHttp.player() (shared builder: OkDns hosts/DoH, trust-all
    // TLS, manual redirect keeping headers, auth memory, deflate
    // network interceptor; isolated dispatcher/pool). fix2
    // reflected the host Spider stub (client()/safeDns() returned
    // null), silently fell back to system DNS, and invented
    // connectionSpecs + a truncating deflate interceptor. No
    // protocol restriction: TVBox does not force http1.
    private static OkHttpClient client() {
        OkHttpClient c = client;
        if (c != null) return c;
        synchronized (WmOkHttpDataSource.class) {
            if (client != null) return client;
            SpiderLog.log("tvbox-align-fix4 client=OkHttp.player dns="
                    + OkHttp.dnsMode());
            client = OkHttp.player().newBuilder()
                    .eventListenerFactory(new EventListener.Factory() {
                        @Override public EventListener create(Call call) {
                            return new EventListener() {
                                @Override public void connectEnd(Call call,
                                        InetSocketAddress address, Proxy proxy,
                                        Protocol protocol) {
                                    InetAddress ip = address.getAddress();
                                    SpiderLog.log("tvbox-align-fix4 connect host="
                                            + call.request().url().host()
                                            + " ip=" + (ip == null ? "?"
                                                    : ip.getHostAddress())
                                            + " proto=" + protocol);
                                }
                                @Override public void secureConnectEnd(Call call,
                                        Handshake handshake) {
                                    SpiderLog.log("tvbox-align-fix4 tls host="
                                            + call.request().url().host()
                                            + " version=" + handshake.tlsVersion());
                                }
                            };
                        }
                    })
                    .build();
            return client;
        }
    }

    // tvbox-align-fix7: ole play.xluuss.com answers 444 on h2
    // (OkHttp 3.12 h2 fingerprint) while another ole node serves
    // playlist over http/1.1 and segments over h2 fine. Not a
    // global http1 force (TVBox does not): only a host that
    // 444s on h2 (or EOFs) is retried once over HTTP/1.1 with
    // the same request, then remembered so its playlist and
    // segments go http1 directly instead of burning a 444
    // round per request.
    private static final Set<String> HTTP1_HOSTS =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static volatile OkHttpClient http1Client;

    private static OkHttpClient http1Client() {
        OkHttpClient c = http1Client;
        if (c != null) return c;
        synchronized (WmOkHttpDataSource.class) {
            if (http1Client != null) return http1Client;
            http1Client = client().newBuilder()
                    .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                    .connectionPool(new ConnectionPool())
                    .build();
            return http1Client;
        }
    }

    // yt-ipv6-fix1: googlevideo manifest 签名绑 IPv6 出口，
    // DoH 解析走 IPv4 会被重置；该域名走系统 DNS。
    private static volatile OkHttpClient googleClient;
    private static OkHttpClient googleClient() {
        OkHttpClient c = googleClient;
        if (c != null) return c;
        synchronized (WmOkHttpDataSource.class) {
            if (googleClient != null) return googleClient;
            // yt-fast-fix1: 大连接池复用，音视频分片不再每片新建 TLS
            googleClient = client().newBuilder()
                    .dns(okhttp3.Dns.SYSTEM)
                    .connectionPool(new ConnectionPool(16, 5,
                            java.util.concurrent.TimeUnit.MINUTES))
                    .build();
            return googleClient;
        }
    }

    private static boolean isEofLike(IOException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.io.EOFException) return true;
            String m = t.getMessage();
            if (m != null && m.contains("unexpected end of stream")) return true;
            if (m != null && m.contains("stream was reset")) return true;
        }
        return false;
    }

    private final Map<String, String> defaultRequestProperties;
    private final Map<String, String> requestProperties =
            new LinkedHashMap<String, String>();

    private DataSpec dataSpec;
    private Response response;
    private InputStream inputStream;
    private boolean opened;
    private long bytesToRead;
    private long bytesRead;
    private int responseCode = -1;

    private WmOkHttpDataSource(Map<String, String> defaultRequestProperties) {
        super(true);
        this.defaultRequestProperties = defaultRequestProperties;
    }

    @Override
    public void setRequestProperty(String name, String value) {
        requestProperties.put(name, value);
    }

    @Override
    public void clearRequestProperty(String name) {
        requestProperties.remove(name);
    }

    @Override
    public void clearAllRequestProperties() {
        requestProperties.clear();
    }

    @Override
    public int getResponseCode() {
        return responseCode;
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return response == null
                ? Collections.<String, List<String>>emptyMap()
                : response.headers().toMultimap();
    }

    @Override
    public Uri getUri() {
        if (response != null) {
            return Uri.parse(response.request().url().toString());
        }
        return dataSpec == null ? null : dataSpec.uri;
    }

    @Override
    public long open(DataSpec dataSpec) throws HttpDataSourceException {
        this.dataSpec = dataSpec;
        bytesRead = 0;
        transferInitializing(dataSpec);
        Request.Builder builder = new Request.Builder()
                .url(dataSpec.uri.toString());
        Map<String, String> headers =
                new LinkedHashMap<String, String>(defaultRequestProperties);
        headers.putAll(requestProperties);
        headers.putAll(dataSpec.httpRequestHeaders);
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            // OkHttp owns these; a spider-supplied copy (stale
            // Host especially) makes nginx answer 444.
            if (e.getKey().equalsIgnoreCase("Host")
                    || e.getKey().equalsIgnoreCase("Content-Length")
                    || e.getKey().equalsIgnoreCase("Connection")
                    || e.getKey().equalsIgnoreCase("Accept-Encoding")
                    || e.getKey().equalsIgnoreCase("Range")) {
                continue;
            }
            try {
                builder.header(e.getKey(), e.getValue());
            } catch (IllegalArgumentException ignored) {
                SpiderLog.log("tvbox-align-fix4 header dropped key=" + e.getKey());
            }
        }
        // tvbox-align-fix4: media3 official OkHttpDataSource
        // (what TVBox uses) sends identity unless FLAG_ALLOW_GZIP.
        // fix1-3 stripped spider AE and let OkHttp add gzip, so
        // segments declared gzip where TVBox never does.
        if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
            builder.header("Accept-Encoding", "identity");
        }
        // dataSpec Range always wins over any spider Range.
        if (dataSpec.position != 0 || dataSpec.length != C.LENGTH_UNSET) {
            String range = "bytes=" + dataSpec.position + "-";
            if (dataSpec.length != C.LENGTH_UNSET) {
                range += (dataSpec.position + dataSpec.length - 1);
            }
            builder.header("Range", range);
        }
        if (dataSpec.httpBody != null) {
            builder.post(RequestBody.create(null, dataSpec.httpBody));
        }
        Request request = builder.build();
        String reqHost = request.url().host();
        boolean http1 = HTTP1_HOSTS.contains(reqHost);
        try {
            response = (reqHost.endsWith("googlevideo.com") ? googleClient()
                    : http1 ? http1Client() : client())
                    .newCall(request).execute();
        } catch (IOException e) {
            if (!http1 && isEofLike(e)) {
                HTTP1_HOSTS.add(reqHost);
                SpiderLog.log("tvbox-align-fix7 host=" + reqHost
                        + " eof, retry http1");
                try {
                    response = http1Client().newCall(request).execute();
                } catch (IOException e2) {
                    closeQuietly();
                    throw HttpDataSourceException.createForIOException(
                            e2, dataSpec, HttpDataSourceException.TYPE_OPEN);
                }
            } else {
                closeQuietly();
                throw HttpDataSourceException.createForIOException(
                        e, dataSpec, HttpDataSourceException.TYPE_OPEN);
            }
        }
        if (response.code() == 444
                && response.protocol() == Protocol.HTTP_2 && !http1) {
            String finalHost = response.request().url().host();
            HTTP1_HOSTS.add(finalHost);
            HTTP1_HOSTS.add(reqHost);
            SpiderLog.log("tvbox-align-fix7 host=" + finalHost
                    + " 444 on h2, retry http1");
            closeQuietly();
            try {
                response = http1Client().newCall(request).execute();
            } catch (IOException e) {
                closeQuietly();
                throw HttpDataSourceException.createForIOException(
                        e, dataSpec, HttpDataSourceException.TYPE_OPEN);
            }
        }
        responseCode = response.code();
        SpiderLog.log("tvbox-align-fix7 resp code=" + responseCode
                + " proto=" + response.protocol()
                + " host=" + response.request().url().host()
                + " dnsDiag=" + OkDns.lastDiag);
        if (responseCode == 416 && dataSpec.position != 0) {
            // media3 official: seek at/past end is EOF, not error.
            closeQuietly();
            opened = true;
            transferStarted(dataSpec);
            bytesToRead = 0;
            return 0;
        }
        if (responseCode < 200 || responseCode > 299) {
            Map<String, List<String>> headerFields =
                    response.headers().toMultimap();
            String message = response.message();
            byte[] errorBody = new byte[0];
            try {
                if (response.body() != null) {
                    errorBody = response.body().bytes();
                    if (errorBody.length > 512) {
                        byte[] cut = new byte[512];
                        System.arraycopy(errorBody, 0, cut, 0, 512);
                        errorBody = cut;
                    }
                }
            } catch (Throwable ignored) {
            }
            closeQuietly();
            throw new InvalidResponseCodeException(responseCode, message,
                    null, headerFields, dataSpec, errorBody);
        }
        if (response.body() == null) {
            closeQuietly();
            throw new HttpDataSourceException(
                    new IOException("empty response body"), dataSpec,
                    HttpDataSourceException.TYPE_OPEN);
        }
        inputStream = response.body().byteStream();
        long contentLength = response.body().contentLength();
        long bytesToSkip = responseCode == 200 && dataSpec.position != 0
                ? dataSpec.position : 0;
        try {
            skipFully(bytesToSkip);
        } catch (IOException e) {
            closeQuietly();
            throw HttpDataSourceException.createForIOException(
                    e, dataSpec, HttpDataSourceException.TYPE_OPEN);
        }
        if (dataSpec.length != C.LENGTH_UNSET) {
            bytesToRead = dataSpec.length;
        } else if (contentLength != -1) {
            bytesToRead = contentLength - bytesToSkip;
            if (bytesToRead < 0) {
                closeQuietly();
                throw new HttpDataSourceException(
                        new IOException("content length shorter than position"),
                        dataSpec, HttpDataSourceException.TYPE_OPEN);
            }
        } else {
            bytesToRead = C.LENGTH_UNSET;
        }
        opened = true;
        transferStarted(dataSpec);
        return bytesToRead;
    }

    private void skipFully(long count) throws IOException {
        long remaining = count;
        byte[] scratch = new byte[8192];
        while (remaining > 0) {
            int read = inputStream.read(scratch, 0,
                    (int) Math.min(scratch.length, remaining));
            if (read == -1) throw new IOException("unexpected end of stream");
            remaining -= read;
            bytesTransferred(read);
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int length)
            throws HttpDataSourceException {
        if (length == 0) return 0;
        if (bytesToRead != C.LENGTH_UNSET) {
            long remaining = bytesToRead - bytesRead;
            if (remaining == 0) return C.RESULT_END_OF_INPUT;
            length = (int) Math.min(length, remaining);
        }
        int read;
        try {
            read = inputStream.read(buffer, offset, length);
        } catch (IOException e) {
            // h2-reset-fix1: h2 分片被重置，记下该域名走 http1，
            // 播放器恢复重试时直接 http1
            if (isEofLike(e) && response != null) {
                String h = response.request().url().host();
                if (HTTP1_HOSTS.add(h)) {
                    SpiderLog.log("h2-reset-fix1 host=" + h + " -> http1");
                }
            }
            throw HttpDataSourceException.createForIOException(
                    e, dataSpec, HttpDataSourceException.TYPE_READ);
        }
        if (read == -1) return C.RESULT_END_OF_INPUT;
        bytesRead += read;
        bytesTransferred(read);
        return read;
    }

    @Override
    public void close() throws HttpDataSourceException {
        if (opened) {
            opened = false;
            transferEnded();
        }
        closeQuietly();
        responseCode = -1;
    }

    private void closeQuietly() {
        if (response != null) {
            try {
                response.close();
            } catch (Throwable ignored) {
            }
            response = null;
        }
        inputStream = null;
    }
}
