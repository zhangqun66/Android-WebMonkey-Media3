/*
 * 阅读书源交互协议，将规则引擎的验证请求交给宿主应用显示。
 */
package com.fongmi.legado;

import java.util.LinkedHashMap;
import java.util.Map;

/** 引擎不依赖具体 Activity，手机与电视端可共用同一套交互业务。 */
public final class LegadoInteraction {

    private static volatile Provider provider;

    private LegadoInteraction() {}

    public static void install(Provider value) {
        provider = value;
    }

    public static Provider require() {
        Provider value = provider;
        if (value == null) throw new IllegalStateException("阅读书源交互服务尚未初始化");
        return value;
    }

    public interface Provider {
        BrowserResult openBrowser(BrowserRequest request) throws Exception;

        void showBrowser(BrowserRequest request);

        String requestVerificationCode(VerificationCodeRequest request) throws Exception;
    }

    public static final class BrowserRequest {
        private final String sourceName; private final String url; private final String title;
        private final String html; private final String preloadJs; private final String method;
        private final String body; private final Map<String, String> headers;
        private final String cookie; private final boolean awaitResult;
        public BrowserRequest(String sourceName, String url, String title, String html,
                String preloadJs, String method, String body,
                Map<String, String> headers, String cookie, boolean awaitResult) {
            this.sourceName = value(sourceName); this.url = value(url);
            this.title = value(title); this.html = value(html);
            this.preloadJs = value(preloadJs);
            this.method = value(method).isEmpty() ? "GET" : method;
            this.body = value(body);
            this.headers = headers == null ? new LinkedHashMap<String, String>()
                    : new LinkedHashMap<String, String>(headers);
            this.cookie = value(cookie); this.awaitResult = awaitResult;
        }
        public String sourceName() { return sourceName; }
        public String url() { return url; }
        public String title() { return title; }
        public String html() { return html; }
        public String preloadJs() { return preloadJs; }
        public String method() { return method; }
        public String body() { return body; }
        public Map<String, String> headers() { return headers; }
        public String cookie() { return cookie; }
        public boolean awaitResult() { return awaitResult; }
    }

    public static final class BrowserResult {
        private final String url; private final String html; private final String cookie;
        public BrowserResult(String url, String html, String cookie) {
            this.url = value(url); this.html = value(html); this.cookie = value(cookie);
        }
        public String url() { return url; }
        public String html() { return html; }
        public String cookie() { return cookie; }
    }

    public static final class VerificationCodeRequest {
        private final String sourceName; private final byte[] image;
        public VerificationCodeRequest(String sourceName, byte[] image) {
            this.sourceName = value(sourceName);
            this.image = image == null ? new byte[0] : image.clone();
        }
        public String sourceName() { return sourceName; }
        public byte[] image() { return image.clone(); }
    }

    private static String value(String input) {
        return input == null ? "" : input;
    }
}
