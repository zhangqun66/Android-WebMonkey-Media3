package com.github.warren_bank.webmonkey.spider;

import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;

import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.OkHttpClient;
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
                    : new HashMap<String, String>(defaultRequestProperties);
            return this;
        }

        @Override
        public WmOkHttpDataSource createDataSource() {
            return new WmOkHttpDataSource(defaultRequestProperties);
        }
    }

    private static volatile OkHttpClient client;

    private static OkHttpClient client() {
        OkHttpClient c = client;
        if (c != null) return c;
        synchronized (WmOkHttpDataSource.class) {
            if (client != null) return client;
            OkHttpClient.Builder b = new OkHttpClient.Builder()
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true);
            try {
                final X509TrustManager trustAll = new X509TrustManager() {
                    @Override public void checkClientTrusted(
                            X509Certificate[] chain, String authType) { }
                    @Override public void checkServerTrusted(
                            X509Certificate[] chain, String authType) { }
                    @Override public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                };
                SSLContext ssl = SSLContext.getInstance("TLS");
                ssl.init(null, new TrustManager[]{trustAll}, new SecureRandom());
                SSLSocketFactory factory = ssl.getSocketFactory();
                b.sslSocketFactory(factory, trustAll);
                b.hostnameVerifier(new HostnameVerifier() {
                    @Override public boolean verify(String hostname,
                            SSLSession session) {
                        return true;
                    }
                });
            } catch (Throwable ignored) {
            }
            client = b.build();
            return client;
        }
    }

    private final Map<String, String> defaultRequestProperties;
    private final Map<String, String> requestProperties =
            new HashMap<String, String>();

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
                new HashMap<String, String>(defaultRequestProperties);
        headers.putAll(requestProperties);
        headers.putAll(dataSpec.httpRequestHeaders);
        boolean hasRange = false;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            if (e.getKey().equalsIgnoreCase("Range")) hasRange = true;
            try {
                builder.header(e.getKey(), e.getValue());
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (!hasRange && (dataSpec.position != 0
                || dataSpec.length != C.LENGTH_UNSET)) {
            String range = "bytes=" + dataSpec.position + "-";
            if (dataSpec.length != C.LENGTH_UNSET) {
                range += (dataSpec.position + dataSpec.length - 1);
            }
            builder.header("Range", range);
        }
        if (dataSpec.httpBody != null) {
            builder.post(RequestBody.create(null, dataSpec.httpBody));
        }
        try {
            response = client().newCall(builder.build()).execute();
        } catch (IOException e) {
            closeQuietly();
            throw HttpDataSourceException.createForIOException(
                    e, dataSpec, HttpDataSourceException.TYPE_OPEN);
        }
        responseCode = response.code();
        if (responseCode < 200 || responseCode > 299) {
            Map<String, List<String>> headerFields =
                    response.headers().toMultimap();
            String message = response.message();
            closeQuietly();
            throw new InvalidResponseCodeException(responseCode, message,
                    null, headerFields, dataSpec, new byte[0]);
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
