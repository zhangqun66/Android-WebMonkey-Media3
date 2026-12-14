package com.github.warren_bank.webmonkey.reading;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/** Microsoft Edge read-aloud synthesis (unofficial endpoint, no key).
 *  One websocket per segment; returns MP3 bytes. */
public class EdgeTtsClient {
    private static final String TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";
    private static final String VERSION = "143.0.3650.75";

    public static byte[] synthesize(String text, String voice, int ratePercent) throws Exception {
        String url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
                + "?TrustedClientToken=" + TOKEN
                + "&Sec-MS-GEC=" + secMsGec()
                + "&Sec-MS-GEC-Version=2-" + VERSION
                + "&ConnectionId=" + UUID.randomUUID().toString().replace("-", "");
        Request request = new Request.Builder().url(url)
                .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                        + " (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
                .header("Pragma", "no-cache")
                .header("Cache-Control", "no-cache")
                .build();
        final ByteArrayOutputStream audio = new ByteArrayOutputStream();
        final CountDownLatch done = new CountDownLatch(1);
        final String[] error = new String[1];
        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build();
        WebSocket ws = client.newWebSocket(request, new WebSocketListener() {
            @Override public void onOpen(WebSocket webSocket, Response response) {
                String ts = timestamp();
                webSocket.send("X-Timestamp:" + ts + "\r\n"
                        + "Content-Type:application/json; charset=utf-8\r\n"
                        + "Path:speech.config\r\n\r\n"
                        + "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":"
                        + "{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},"
                        + "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}");
                String rate = (ratePercent >= 0 ? "+" : "") + ratePercent + "%";
                String ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='zh-CN'>"
                        + "<voice name='" + voice + "'><prosody pitch='+0Hz' rate='" + rate
                        + "' volume='+0%'>" + escapeXml(text) + "</prosody></voice></speak>";
                webSocket.send("X-RequestId:" + UUID.randomUUID().toString().replace("-", "") + "\r\n"
                        + "Content-Type:application/ssml+xml\r\n"
                        + "X-Timestamp:" + ts + "\r\n"
                        + "Path:ssml\r\n\r\n" + ssml);
            }
            @Override public void onMessage(WebSocket webSocket, String textMsg) {
                if (textMsg.contains("Path:turn.end")) done.countDown();
            }
            @Override public void onMessage(WebSocket webSocket, ByteString bytes) {
                byte[] data = bytes.toByteArray();
                if (data.length < 2) return;
                int headerLen = ((data[0] & 0xff) << 8) | (data[1] & 0xff);
                int offset = 2 + headerLen;
                if (offset < data.length) {
                    synchronized (audio) { audio.write(data, offset, data.length - offset); }
                }
            }
            @Override public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                error[0] = t.getClass().getSimpleName() + ": " + t.getMessage()
                        + (response != null ? " http=" + response.code() : "");
                done.countDown();
            }
            @Override public void onClosed(WebSocket webSocket, int code, String reason) {
                done.countDown();
            }
        });
        boolean finished = done.await(30, TimeUnit.SECONDS);
        try { ws.close(1000, "done"); } catch (Throwable ignored) {}
        client.dispatcher().executorService().shutdown();
        if (!finished) throw new Exception("timeout");
        if (error[0] != null) throw new Exception(error[0]);
        byte[] result;
        synchronized (audio) { result = audio.toByteArray(); }
        if (result.length == 0) throw new Exception("empty audio");
        return result;
    }

    private static String secMsGec() throws Exception {
        long ticks = (System.currentTimeMillis() / 1000L + 11644473600L) * 10000000L;
        ticks -= ticks % 3000000000L;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest((ticks + TOKEN).getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : hash) sb.append(String.format(Locale.US, "%02X", b));
        return sb.toString();
    }

    private static String timestamp() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
