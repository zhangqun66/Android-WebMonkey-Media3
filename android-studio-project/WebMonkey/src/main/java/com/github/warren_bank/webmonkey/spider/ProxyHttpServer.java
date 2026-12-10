package com.github.warren_bank.webmonkey.spider;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ProxyHttpServer：第 11 期 fix25-9978，纯 JDK 的最小 HTTP 服务器
 * （ServerSocket 实现，不引 NanoHTTPD、不加 Gradle 依赖）。
 *
 * 只做一件事：把本地代理请求（GET /proxy?...）交给一个 Dispatcher，
 * 再把 Dispatcher 返回的 [status, contentType, body, headers] 写回
 * HTTP 响应。body 是 InputStream 时用分块传输（chunked）边读边写，
 * 绝不整段读进内存；body 是 byte[] / String 时写 Content-Length。
 *
 * 协议细节照抄原版（FongMi/TV 的 Nano + Proxy 进程）：
 * - 路由：只认以 /proxy 开头的路径，其余 404。
 * - 参数合并顺序：query 参数 → HTTP 头 → POST 表单体，后者覆盖前者
 *   （原版 Proxy.doResponse：params = query；putAll(headers)；putAll(files)）。
 * - 来源的 Content-Length / Transfer-Encoding 不转送，由本服务器自己定。
 *
 * 线程模型：一个 accept 线程 + 每连接一个处理线程（daemon）。
 * 连接处理完就关（Connection: close），播放器下次请求会重连。
 */
public class ProxyHttpServer {

    /** Dispatcher：收到一组参数，返回 [status, contentType, body, headers]。 */
    public interface Dispatcher {
        /**
         * @param params query + headers + POST 表单合并后的参数（全是字符串）
         * @return Object[]：[0]=Integer 状态码，[1]=String MIME，
         *         [2]=body（InputStream / byte[] / String / null），
         *         [3]=可选 Map&lt;String,String&gt; 响应头；返回 null 表示没找到
         */
        Object[] dispatch(Map<String, String> params) throws Exception;
    }

    private static final int MAX_HEAD_BYTES = 64 * 1024;
    private static final int COPY_BUFFER = 8192;
    // host-compat-audit1: cap concurrent connections and bound the
    // request-head read, so half-open player sockets cannot pile up
    // unbounded daemon threads (NanoHTTPD has a session pool too).
    private static final int MAX_CONNECTIONS = 64;
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
    private final AtomicInteger activeConnections = new AtomicInteger(0);

    private final Dispatcher dispatcher;
    private volatile ServerSocket serverSocket;
    private volatile int port = -1;
    private volatile boolean running = false;

    public ProxyHttpServer(Dispatcher dispatcher) {
        if (dispatcher == null) throw new IllegalArgumentException("dispatcher is null");
        this.dispatcher = dispatcher;
    }

    public int getPort() {
        return port;
    }

    public boolean isRunning() {
        return running;
    }

    /**
     * 从 fromPort 开始往上试，绑上第一个空闲端口（原版 Server.start
     * 就是 9978..9998 这样扫的）。返回实际绑上的端口，扫不到抛 IOException。
     */
    public synchronized int start(int fromPort, int toPort) throws IOException {
        if (running) return port;
        IOException last = null;
        for (int p = fromPort; p <= toPort; p++) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(p));
                serverSocket = ss;
                port = p;
                running = true;
                Thread acceptThread = new Thread(new AcceptLoop(), "proxy-http-accept");
                acceptThread.setDaemon(true);
                acceptThread.start();
                return p;
            } catch (IOException e) {
                last = e;
            }
        }
        throw new IOException("no free port in " + fromPort + "-" + toPort, last);
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        port = -1;
    }

    private class AcceptLoop implements Runnable {
        public void run() {
            while (running) {
                try {
                    Socket socket = serverSocket.accept();
                    if (activeConnections.incrementAndGet() > MAX_CONNECTIONS) {
                        activeConnections.decrementAndGet();
                        SpiderLog.log("host-compat-audit1 proxy connection cap reached, reject");
                        try { socket.close(); } catch (IOException ignored) {}
                        continue;
                    }
                    Thread t = new Thread(new Connection(socket), "proxy-http-conn");
                    t.setDaemon(true);
                    t.start();
                } catch (IOException e) {
                    if (running) {
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException ignored) {
                        }
                    }
                }
            }
        }
    }

    private class Connection implements Runnable {
        private final Socket socket;

        Connection(Socket socket) {
            this.socket = socket;
        }

        public void run() {
            InputStream in = null;
            OutputStream out = null;
            try {
                try { socket.setTcpNoDelay(true); } catch (Throwable ignored) {}
                in = socket.getInputStream();
                out = socket.getOutputStream();
                handle(in, out);
            } catch (Throwable ignored) {
            } finally {
                activeConnections.decrementAndGet();
                try {
                    if (out != null) out.flush();
                } catch (IOException ignored) {
                }
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
        }

        private boolean headOnly = false;

        private void handle(InputStream in, OutputStream out) throws IOException {
            try { socket.setSoTimeout(60000); } catch (Throwable ignored) {}
            byte[] head = readHead(in);
            if (head == null || head.length == 0) return;
            String headText = new String(head, "ISO-8859-1");
            String[] lines = headText.split("\r\n");
            if (lines.length == 0) return;
            String[] requestLine = lines[0].split(" ");
            if (requestLine.length < 2) {
                writeError(out, 400, "bad request");
                return;
            }
            String method = requestLine[0].toUpperCase(java.util.Locale.US);
            String target = requestLine[1];
            // host-compat-audit1: NanoHTTPD (FongMi) serves any
            // method through /proxy; players probe with HEAD and
            // some spiders are driven with PUT/DELETE (webdav).
            // HEAD dispatches like GET but the body is suppressed
            // in writeResult/writeError.
            headOnly = "HEAD".equals(method);
            if (!"GET".equals(method) && !"POST".equals(method)
                    && !headOnly && !"PUT".equals(method)
                    && !"DELETE".equals(method)) {
                writeError(out, 405, "method not allowed");
                return;
            }
            String path;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            } else {
                path = target;
            }
            // 去掉绝对 URI 形式里的 scheme://host（代理式请求可能带完整 URL）
            if (path.startsWith("http://") || path.startsWith("https://")) {
                int slash = path.indexOf('/', path.indexOf("://") + 3);
                path = slash >= 0 ? path.substring(slash) : "/";
            }
            Map<String, String> headers = new LinkedHashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                if (line.length() == 0) continue;
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                headers.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
            }
            // bili-host-fix1：FongMi 本地服务有 /file/<path> 路由（Local
            // process），把共享存储根下的文件原样回。哔哩 ext 指向
            // http://127.0.0.1:9978/file/lz/bilibili.txt，native 蜘蛛
            // init 时走 http 拉这个地址读 class/filters/cookie；我们
            // 之前只有 /proxy 路由、/file 一律 404，且 9978 被占时我们
            // 绑 9979，蜘蛛拉的还是 9978（多半是 TVBox 后台在服务，
            // TVBox 一关就断）。补齐 /file 路由，SiteApi 把 ext 里的
            // 9978 改写到自有端口，蜘蛛读的一直是自家服务。
            if (path.startsWith("/file/")) {
                serveLocalFile(out, path, headers);
                return;
            }
            if (!path.startsWith("/proxy")) {
                writeError(out, 404, "not found");
                return;
            }
            // host-compat-audit1: merge order back to FongMi
            // Proxy.doResponse (query -> headers -> POST files),
            // header names lowercased like NanoHTTPD. fix4 had
            // query winning over headers to protect routing keys;
            // keep only that protection (do/siteKey/sp/type can
            // never be clobbered by a header), while range /
            // referer / user-agent headers now win over same-name
            // query params exactly as in TVBox.
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.putAll(parseQuery(query));
            for (Map.Entry<String, String> e : headers.entrySet()) {
                String name = e.getKey().toLowerCase(java.util.Locale.US);
                if (("do".equals(name) || "sitekey".equals(name)
                        || "sp".equals(name) || "type".equals(name))
                        && params.containsKey(name)) continue;
                params.put(name, e.getValue());
            }
            // NanoHTTPD puts the raw siteKey query key in params
            // as-is; spiders read params["siteKey"]. The header
            // guard above used the lowercase name only to decide
            // clobbering, the query key itself is untouched.
            if ("POST".equals(method) || "PUT".equals(method)) {
                readRequestBody(in, out, headers, params);
            }
            Object[] rs;
            try {
                rs = dispatcher.dispatch(params);
            } catch (Throwable e) {
                // host-compat-audit1: log the failure shape (never
                // param values, they can carry tokens) instead of
                // silently returning 500 to the player.
                SpiderLog.log("host-compat-audit1 proxy dispatch fail do="
                        + params.get("do") + " type=" + params.get("type")
                        + " site=" + params.get("siteKey")
                        + " err=" + e.getClass().getSimpleName());
                writeError(out, 500, "dispatch failed");
                return;
            }
            if (rs == null || rs.length < 3) {
                writeError(out, 404, "no proxy result");
                return;
            }
            writeResult(out, rs);
        }


        /**
         * host-compat-audit1: request body shapes NanoHTTPD gives
         * FongMi spiders via parseBody: urlencoded form fields,
         * multipart fields plus file parts as temp-file paths
         * (the files map, merged last), and any other body as
         * params["postData"]. Chunked transfer encoding and
         * Expect: 100-continue are honoured; bodies over the cap
         * are dropped with a log line instead of OOM.
         */
        private void readRequestBody(InputStream in, OutputStream out,
                Map<String, String> headers, Map<String, String> params)
                throws IOException {
            String expect = getHeaderIgnoreCase(headers, "expect");
            if (expect != null && expect.toLowerCase(java.util.Locale.US)
                    .contains("100-continue")) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n"
                        .getBytes("ISO-8859-1"));
                out.flush();
            }
            byte[] body = null;
            String encoding = getHeaderIgnoreCase(headers, "transfer-encoding");
            if (encoding != null && encoding.toLowerCase(java.util.Locale.US)
                    .contains("chunked")) {
                body = readChunked(in);
            } else {
                String contentLength = getHeaderIgnoreCase(headers, "content-length");
                int length = 0;
                if (contentLength != null) {
                    try {
                        length = Integer.parseInt(contentLength.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (length > MAX_BODY_BYTES) {
                    SpiderLog.log("host-compat-audit1 proxy body too large len=" + length);
                    return;
                }
                if (length > 0) body = readFully(in, length);
            }
            if (body == null || body.length == 0) return;
            String contentType = getHeaderIgnoreCase(headers, "content-type");
            String lowerType = contentType == null ? ""
                    : contentType.toLowerCase(java.util.Locale.US);
            if (lowerType.startsWith("application/x-www-form-urlencoded")) {
                params.putAll(parseForm(new String(body, "ISO-8859-1")));
            } else if (lowerType.startsWith("multipart/form-data")) {
                parseMultipart(body, contentType, params);
            } else {
                params.put("postData", new String(body, "UTF-8"));
            }
        }

        private byte[] readChunked(InputStream in) throws IOException {
            java.io.ByteArrayOutputStream buf =
                    new java.io.ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) return null;
                int semi = sizeLine.indexOf(';');
                if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
                int size;
                try {
                    size = Integer.parseInt(sizeLine.trim(), 16);
                } catch (NumberFormatException e) {
                    return null;
                }
                if (size == 0) {
                    String trailer;
                    while ((trailer = readLine(in)) != null
                            && trailer.length() > 0) {
                    }
                    break;
                }
                if (buf.size() + size > MAX_BODY_BYTES) {
                    SpiderLog.log("host-compat-audit1 proxy chunked body too large");
                    return null;
                }
                byte[] chunk = readFully(in, size);
                if (chunk == null) return null;
                buf.write(chunk, 0, chunk.length);
                readLine(in);
            }
            return buf.toByteArray();
        }

        private String readLine(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int b;
            boolean any = false;
            while ((b = in.read()) != -1) {
                any = true;
                if (b == '\n') break;
                if (b != '\r') sb.append((char) b);
                if (sb.length() > 8192) break;
            }
            return any ? sb.toString() : null;
        }

        /** Multipart: text fields into params, file parts to temp files. */
        private void parseMultipart(byte[] body, String contentType,
                Map<String, String> params) {
            try {
                String boundary = null;
                String[] pieces = contentType.split(";");
                for (int i = 0; i < pieces.length; i++) {
                    String piece = pieces[i].trim();
                    if (piece.toLowerCase(java.util.Locale.US)
                            .startsWith("boundary=")) {
                        boundary = piece.substring("boundary=".length())
                                .replace("\"", "");
                    }
                }
                if (boundary == null || boundary.length() == 0) return;
                String text = new String(body, "ISO-8859-1");
                String[] parts = text.split(
                        java.util.regex.Pattern.quote("--" + boundary));
                for (int i = 0; i < parts.length; i++) {
                    String part = parts[i];
                    int headEnd = part.indexOf("\r\n\r\n");
                    if (headEnd < 0) continue;
                    String partHead = part.substring(0, headEnd);
                    String name = dispositionValue(partHead, "name");
                    if (name == null) continue;
                    String value = part.substring(headEnd + 4);
                    if (value.endsWith("\r\n")) {
                        value = value.substring(0, value.length() - 2);
                    }
                    String filename = dispositionValue(partHead, "filename");
                    if (filename != null && filename.length() > 0) {
                        File tmp = File.createTempFile("wm-proxy-", ".bin");
                        java.io.FileOutputStream fos =
                                new java.io.FileOutputStream(tmp);
                        try {
                            fos.write(value.getBytes("ISO-8859-1"));
                        } finally {
                            fos.close();
                        }
                        params.put(name, tmp.getAbsolutePath());
                    } else {
                        params.put(name, new String(
                                value.getBytes("ISO-8859-1"), "UTF-8"));
                    }
                }
            } catch (Throwable e) {
                SpiderLog.log("host-compat-audit1 proxy multipart fail err="
                        + e.getClass().getSimpleName());
            }
        }

        private String dispositionValue(String partHead, String key) {
            // Search case-insensitively, extract the original-case
            // value (NanoHTTPD keeps field names as sent).
            String lowerHead = partHead.toLowerCase(java.util.Locale.US);
            String needle = key + "=\"";
            int at = lowerHead.indexOf(needle);
            if (at < 0) return null;
            int start = at + needle.length();
            int end = partHead.indexOf('"', start);
            return end < 0 ? null : partHead.substring(start, end);
        }

        /** 逐字节读到 \r\n\r\n 为止（头最大 64KB），保证不超读进 body。 */
        private byte[] readHead(InputStream in) throws IOException {
            byte[] buf = new byte[MAX_HEAD_BYTES];
            int len = 0;
            int b;
            int match = 0;
            byte[] tail = new byte[] {'\r', '\n', '\r', '\n'};
            while (len < MAX_HEAD_BYTES && (b = in.read()) != -1) {
                buf[len++] = (byte) b;
                if (b == tail[match]) {
                    match++;
                    if (match == 4) break;
                } else if (b == tail[0]) {
                    match = 1;
                } else {
                    match = 0;
                }
            }
            if (len == 0) return null;
            byte[] head = new byte[len];
            System.arraycopy(buf, 0, head, 0, len);
            return head;
        }

        private byte[] readFully(InputStream in, int length) throws IOException {
            byte[] buf = new byte[length];
            int off = 0;
            while (off < length) {
                int n = in.read(buf, off, length - off);
                if (n < 0) return null;
                off += n;
            }
            return buf;
        }

        /**
         * bili-host-fix1 / host-compat-audit1: /file/<path> serves
         * a file under shared storage like FongMi Local, now with
         * Range (206), Content-Length, Accept-Ranges and a real
         * mime by extension, so local media/subtitle files seek
         * and sniff correctly instead of chunked text/plain.
         */
        private void serveLocalFile(OutputStream out, String path,
                Map<String, String> headers) throws IOException {
            String rel = path.substring("/file/".length());
            try {
                rel = URLDecoder.decode(rel, "UTF-8");
            } catch (Throwable ignored) {
            }
            File root = new File("/storage/emulated/0");
            File file = new File(root, rel);
            String rootPath = root.getCanonicalPath();
            String filePath = file.getCanonicalPath();
            if (!filePath.startsWith(rootPath + File.separator) || !file.isFile()) {
                SpiderLog.log("bili-host-fix1 file not found path=" + path);
                writeError(out, 404, "file not found");
                return;
            }
            long total = file.length();
            long startAt = 0;
            long endAt = total - 1;
            boolean partial = false;
            String range = getHeaderIgnoreCase(headers, "range");
            if (range != null && range.startsWith("bytes=") && total > 0) {
                String spec = range.substring("bytes=".length()).trim();
                int comma = spec.indexOf(',');
                if (comma >= 0) spec = spec.substring(0, comma);
                int dash = spec.indexOf('-');
                try {
                    if (dash == 0) {
                        long suffix = Long.parseLong(spec.substring(1).trim());
                        startAt = Math.max(0, total - suffix);
                    } else if (dash > 0) {
                        startAt = Long.parseLong(spec.substring(0, dash).trim());
                        String tail = spec.substring(dash + 1).trim();
                        if (tail.length() > 0) {
                            endAt = Math.min(total - 1, Long.parseLong(tail));
                        }
                    }
                    partial = startAt > 0 || endAt < total - 1;
                } catch (NumberFormatException ignored) {
                    startAt = 0;
                    endAt = total - 1;
                    partial = false;
                }
            }
            if (total > 0 && (startAt >= total || endAt < startAt)) {
                String head = "HTTP/1.1 416 " + reason(416) + "\r\n"
                        + "Content-Range: bytes */" + total + "\r\n"
                        + "Content-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(head.getBytes("ISO-8859-1"));
                return;
            }
            long length = total == 0 ? 0 : endAt - startAt + 1;
            SpiderLog.log("bili-host-fix1 file served path=" + path
                    + " len=" + total + " range=" + startAt + "-" + endAt);
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(partial ? 206 : 200).append(' ')
                    .append(reason(partial ? 206 : 200)).append("\r\n");
            head.append("Content-Type: ").append(fileMime(filePath)).append("\r\n");
            head.append("Accept-Ranges: bytes\r\n");
            if (partial) {
                head.append("Content-Range: bytes ").append(startAt)
                        .append('-').append(endAt).append('/').append(total)
                        .append("\r\n");
            }
            head.append("Content-Length: ").append(length).append("\r\n");
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("ISO-8859-1"));
            // py-proxy-fix11: headers out immediately, body follows
            // in flushed chunks below instead of one big write.
            out.flush();
            if (headOnly || length == 0) return;
            FileInputStream fis = new FileInputStream(file);
            try {
                long skipped = 0;
                while (skipped < startAt) {
                    long n = fis.skip(startAt - skipped);
                    if (n <= 0) break;
                    skipped += n;
                }
                byte[] buf = new byte[COPY_BUFFER];
                long remaining = length;
                while (remaining > 0) {
                    int n = fis.read(buf, 0,
                            (int) Math.min(buf.length, remaining));
                    if (n < 0) break;
                    out.write(buf, 0, n);
                    remaining -= n;
                }
            } finally {
                try { fis.close(); } catch (IOException ignored) {}
            }
        }

        private String fileMime(String filePath) {
            String lower = filePath.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".json")) return "application/json; charset=utf-8";
            if (lower.endsWith(".m3u8")) return "application/vnd.apple.mpegurl";
            if (lower.endsWith(".mpd")) return "application/dash+xml";
            if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
            if (lower.endsWith(".mkv")) return "video/x-matroska";
            if (lower.endsWith(".ts")) return "video/mp2t";
            if (lower.endsWith(".flv")) return "video/x-flv";
            if (lower.endsWith(".webm")) return "video/webm";
            if (lower.endsWith(".mp3")) return "audio/mpeg";
            if (lower.endsWith(".m4a") || lower.endsWith(".aac")) return "audio/mp4";
            if (lower.endsWith(".srt")) return "application/x-subrip; charset=utf-8";
            if (lower.endsWith(".vtt")) return "text/vtt; charset=utf-8";
            if (lower.endsWith(".ass") || lower.endsWith(".ssa")) return "text/x-ssa; charset=utf-8";
            if (lower.endsWith(".xml")) return "application/xml; charset=utf-8";
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
            if (lower.endsWith(".png")) return "image/png";
            return "text/plain; charset=utf-8";
        }

        private void writeError(OutputStream out, int status, String message) throws IOException {
            byte[] body = (message == null ? "" : message).getBytes("UTF-8");
            String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes("ISO-8859-1"));
            if (!headOnly) out.write(body);
        }

        private void writeResult(OutputStream out, Object[] rs) throws IOException {
            // host-compat-audit1: normalise every result shape a
            // spider can hand back. FongMi casts (Integer) rs[0]
            // and (String) rs[1] and dies on anything else; js/py
            // spiders do return "200", null mime, header values as
            // numbers or lists. Accept them all, log the odd ones.
            int status = 200;
            if (rs[0] instanceof Number) {
                status = ((Number) rs[0]).intValue();
            } else if (rs[0] != null) {
                try {
                    status = Integer.parseInt(String.valueOf(rs[0]).trim());
                } catch (NumberFormatException ignored) {
                    SpiderLog.log("host-compat-audit1 proxy bad status shape="
                            + rs[0].getClass().getSimpleName());
                    status = 502;
                }
            }
            if (status < 100 || status > 599) {
                SpiderLog.log("host-compat-audit1 proxy status out of range=" + status);
                status = 502;
            }
            String contentType = "application/octet-stream";
            if (rs[1] != null && String.valueOf(rs[1]).trim().length() > 0) {
                contentType = stripCrlf(String.valueOf(rs[1]).trim());
            }
            Object body = rs[2];
            Map<?, ?> extra = null;
            if (rs.length > 3 && rs[3] instanceof Map) {
                extra = (Map<?, ?>) rs[3];
            }
            InputStream stream = null;
            byte[] bytes = null;
            if (body instanceof InputStream) {
                stream = (InputStream) body;
            } else if (body instanceof byte[]) {
                bytes = (byte[]) body;
            } else if (body instanceof String) {
                bytes = ((String) body).getBytes("UTF-8");
            } else if (body == null) {
                bytes = new byte[0];
            } else {
                bytes = String.valueOf(body).getBytes("UTF-8");
            }
            boolean noBody = headOnly || status == 204 || status == 304;
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
            head.append("Content-Type: ").append(contentType).append("\r\n");
            if (extra != null) {
                for (Map.Entry<?, ?> e : extra.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    String name = stripCrlf(String.valueOf(e.getKey()).trim());
                    if (name.length() == 0
                            || "content-length".equalsIgnoreCase(name)
                            || "transfer-encoding".equalsIgnoreCase(name)
                            || "content-type".equalsIgnoreCase(name)
                            || "connection".equalsIgnoreCase(name)) {
                        continue;
                    }
                    String value;
                    if (e.getValue() instanceof List) {
                        StringBuilder joined = new StringBuilder();
                        for (Object item : (List<?>) e.getValue()) {
                            if (item == null) continue;
                            if (joined.length() > 0) joined.append(", ");
                            joined.append(String.valueOf(item));
                        }
                        value = joined.toString();
                    } else {
                        value = String.valueOf(e.getValue());
                    }
                    head.append(name).append(": ")
                            .append(stripCrlf(value)).append("\r\n");
                }
            }
            if (stream != null && !noBody) {
                head.append("Transfer-Encoding: chunked\r\n");
            } else if (bytes != null) {
                head.append("Content-Length: ")
                        .append(noBody ? 0 : bytes.length).append("\r\n");
            } else {
                head.append("Content-Length: 0\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("ISO-8859-1"));
            // py-proxy-fix11: headers out immediately, body follows
            // in flushed chunks below instead of one big write.
            out.flush();
            if (noBody) {
                if (stream != null) {
                    try { stream.close(); } catch (IOException ignored) {}
                }
                return;
            }
            if (stream != null) {
                try {
                    byte[] buf = new byte[COPY_BUFFER];
                    int n;
                    while ((n = stream.read(buf)) != -1) {
                        if (n == 0) continue;
                        out.write(Integer.toHexString(n).getBytes("ISO-8859-1"));
                        out.write("\r\n".getBytes("ISO-8859-1"));
                        out.write(buf, 0, n);
                        out.write("\r\n".getBytes("ISO-8859-1"));
                        out.flush();
                    }
                    out.write("0\r\n\r\n".getBytes("ISO-8859-1"));
                } catch (IOException e) {
                    // Generator/upstream died mid-stream: the socket
                    // close is the only signal left, but log it so
                    // a truncated live stream is diagnosable.
                    SpiderLog.log("host-compat-audit1 proxy stream truncated err="
                            + e.getClass().getSimpleName());
                    throw e;
                } finally {
                    try {
                        stream.close();
                    } catch (IOException ignored) {
                    }
                }
            } else {
                // py-proxy-fix11: materialised segment bodies
                // (1.3-6MB from py sources) go out in 64KB flushed
                // chunks so the player starts decoding the head of
                // the segment while the tail is still being written,
                // instead of one multi-MB write the socket buffers.
                int off = 0;
                while (off < bytes.length) {
                    int n = Math.min(65536, bytes.length - off);
                    out.write(bytes, off, n);
                    out.flush();
                    off += n;
                }
            }
        }

        private String stripCrlf(String value) {
            return value.replace("\r", " ").replace("\n", " ");
        }
    }

    /**
     * query 字符串解析。py-proxy-fix5: TVBox 的 NanoHTTPD 对 query 只做
     * percent 解码（decodePercent），'+' 保持原样；只有 POST 表单体才按
     * form 规则把 '+' 解成空格。我们之前对 query 用 URLDecoder，参数值
     * 里未编码的 '+'（base64 的 src/token 常见）会被改成空格，上游签名
     * 校验失败回 503——播一会儿才撞上含 '+' 的分片地址，与央视频日志
     * 吻合。query 改 percent-only，POST 表单走 parseForm 保持原规则。
     */
    public static Map<String, String> parseQuery(String query) {
        return parsePairs(query, false);
    }

    /** POST 表单体解析（application/x-www-form-urlencoded：+ 为空格）。 */
    public static Map<String, String> parseForm(String body) {
        return parsePairs(body, true);
    }

    private static Map<String, String> parsePairs(String query, boolean plusAsSpace) {
        Map<String, String> params = new LinkedHashMap<String, String>();
        if (query == null || query.length() == 0) return params;
        String[] pairs = query.split("&");
        for (int i = 0; i < pairs.length; i++) {
            String pair = pairs[i];
            if (pair.length() == 0) continue;
            String key;
            String value = "";
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                key = pair.substring(0, eq);
                value = pair.substring(eq + 1);
            } else {
                key = pair;
            }
            if (plusAsSpace) {
                try {
                    key = URLDecoder.decode(key, "UTF-8");
                    value = URLDecoder.decode(value, "UTF-8");
                } catch (Exception ignored) {
                }
            } else {
                key = decodePercent(key);
                value = decodePercent(value);
            }
            params.put(key.trim(), value);
        }
        return params;
    }

    /** percent 解码（%XX 按 UTF-8 字节还原，'+' 不动，非法 % 原样保留）。 */
    private static String decodePercent(String text) {
        if (text == null || text.indexOf('%') < 0) return text;
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '%' && i + 2 < text.length()) {
                int hi = Character.digit(text.charAt(i + 1), 16);
                int lo = Character.digit(text.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi << 4) + lo);
                    i += 2;
                    continue;
                }
            }
            if (c < 128) {
                bytes.write(c);
            } else {
                try {
                    byte[] encoded = String.valueOf(c).getBytes("UTF-8");
                    bytes.write(encoded, 0, encoded.length);
                } catch (Exception ignored) {
                    bytes.write('?');
                }
            }
        }
        try {
            return new String(bytes.toByteArray(), "UTF-8");
        } catch (Exception ignored) {
            return text;
        }
    }

    private static String getHeaderIgnoreCase(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 201: return "Created";
            case 204: return "No Content";
            case 206: return "Partial Content";
            case 301: return "Moved Permanently";
            case 302: return "Found";
            case 304: return "Not Modified";
            case 307: return "Temporary Redirect";
            case 308: return "Permanent Redirect";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 405: return "Method Not Allowed";
            case 406: return "Not Acceptable";
            case 408: return "Request Timeout";
            case 410: return "Gone";
            case 416: return "Range Not Satisfiable";
            case 429: return "Too Many Requests";
            case 404: return "Not Found";
            case 500: return "Internal Server Error";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            default: return "";
        }
    }
}
