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

    // Sec-MS-GEC v2 (edge-tts 7.3): CS64 prefix + "-" + SHA256(prefix + data),
    // data = 5-min rounded Windows ticks + trusted token. v1 plain SHA is 403 now.
    private static final int[][] CS64_COEFF = {
            {0xE82E91B1, 0xB32700D0}, {0x44DE24C6, 0x88DFF51D},
            {0x3BEB65BC, 0x29514038}, {0xC89C5933, 0xB328CBDF},
            {0x8D1EC211, 0xD405B4D5}, {0x314EF5D5, 0x26E55F3C},
            {0xE92491B1, 0x607801C6}, {0xF0A5B9D5, 0x82B2C1FB},
            {0x06064CF3, 0xFA51A3DA}, {0xDA79FA60, 0x207CC464},
            {0xBED20560, 0x3C3C74F3}, {0x89F9C9F8, 0xD2D14B61},
            {0x35FA38C6, 0xBB04A2C1}, {0xCB49E3C6, 0xC5626167},
    };

    private static int rol16(int x) { return (x << 16) | (x >>> 16); }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format(Locale.US, "%02X", b));
        return sb.toString();
    }

    private static String secMsGec() throws Exception {
        long epochSeconds = System.currentTimeMillis() / 1000L + 11644473600L;
        long ticks = (epochSeconds - epochSeconds % 300L) * 10000000L;
        byte[] data = (ticks + TOKEN).getBytes("UTF-8");
        byte[] prefix = "Copyright (C) Microsoft Corporation. All rights reserved."
                .getBytes("UTF-8");
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(prefix);
        byte[] sha = md.digest(data);

        int keyA = le32(sha, 0) | 1;
        int keyB = le32(sha, 4) | 1;
        int factorA = keyA * 0x82893933;
        int factorB = keyB * 0x82893933;
        int paddedLen = ((data.length + 1 + 7) / 8) * 8;
        int words = paddedLen / 4;
        int[] terms = new int[CS64_COEFF.length + words];
        int[] offsets = new int[CS64_COEFF.length + words];
        for (int i = 0; i < CS64_COEFF.length; i++) {
            terms[i] = CS64_COEFF[i][0] * (i % 2 == 0 ? factorA : factorB);
            offsets[i] = CS64_COEFF[i][1];
        }
        byte[] padded = new byte[paddedLen];
        System.arraycopy(data, 0, padded, 1, data.length);
        for (int i = 0; i < words; i++) {
            int word = le32(padded, i * 4);
            int term = word * (i % 2 == 0 ? keyA : keyB);
            int offset = rol16(word) * (i % 2 == 0 ? 0xEF0569FB : 0xC31713DB);
            if (i == 0) {
                term += 0xF2F90B1A * factorA;
                offset += 0x0B1A0000;
            }
            terms[CS64_COEFF.length + i] = term;
            offsets[CS64_COEFF.length + i] = offset;
        }
        int swapAcc = 0, swapLast = 0, state = 0, acc = 0;
        int[] stateKeys = {0xCF98B111, 0x87085B9F, 0x12CEB96D, 0x257E1D83};
        for (int i = 0; i + 1 < terms.length; i += 2) {
            int x = terms[i], y = terms[i + 1];
            int t = rol16(offsets[i] + x);
            int q = t * 0x76F50F34;
            swapAcc += rol16(q) * 0xC3EFEA97 + q;
            t = rol16(offsets[i + 1] + y);
            q = t * 0x1881CE3C;
            swapLast = rol16(q) * 0x35BD1EC9 + q;
            swapAcc += swapLast;
            state = state * keyA + x;
            for (int k : stateKeys) state = rol16(state) * k;
            acc += state;
            t = state * keyB + y;
            t = rol16(t) * 0xA27416F5;
            t = rol16(t) * 0xD38396FF;
            state = rol16(rol16(t) * 0x7C932B89) * 0xBFA49F69;
            acc += state;
        }
        byte[] cs64 = new byte[8];
        int lo = swapLast ^ state, hi = swapAcc ^ acc;
        for (int i = 0; i < 4; i++) {
            cs64[i] = (byte) (lo >>> (8 * i));
            cs64[4 + i] = (byte) (hi >>> (8 * i));
        }
        return hex(cs64) + "-" + hex(sha);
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
