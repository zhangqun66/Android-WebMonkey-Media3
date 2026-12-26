package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.net.wifi.WifiManager;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * dlna-cast-fix1: DLNA/UPnP 投屏，纯 Java 实现，不加依赖。
 *
 * 合同对齐 TVBox 投屏：SSDP 发现局域网 MediaRenderer（电视/盒子），
 * AVTransport SetAVTransportURI + Play 把当前视频地址推过去，手机变
 * 遥控器（播放/暂停/进度/音量/停止）。本地代理链接（127.0.0.1，
 * 含影视代理和 TG 嗅探 relay）推送前改写为手机局域网 IP 透传，
 * 代理本身绑通配地址（ProxyHttpServer InetSocketAddress(port)），
 * 电视同局域网可直接拉流。只加投屏层，不动嗅探/播放逻辑。
 */
public final class DlnaCast {

    private DlnaCast() {}

    public interface Listener {
        long currentPositionMs();
        void onCastingStarted();
        void onCastingStopped(long positionMs);
    }

    // dlna-cast-next-fix1: episode hooks supplied by the player
    // page. TV finished -> playNextForCast() runs the page's own
    // existing next-episode flow (影视 playNext / 嗅探 sim-click
    // next tile); when the new episode url is ready the page
    // calls pushNext() to send it to the same TV, no re-pick.
    public interface Hooks {
        boolean hasNext();
        void playNextForCast();
        String label();
    }

    // dlna-push-series-fix1: whole-series push to OK影视 box.
    // episodes: [name, epUrl] pairs; resolve(epUrl) runs on a
    // background thread only when the box actually requests that
    // episode, so signed urls are never burned for unwatched eps.
    public interface Series {
        java.util.List<String[]> episodes();
        String resolve(String epUrl);
        // dlna-cast-detail-fix1: detail page fields for the box
        default String pic() { return ""; }
        default String content() { return ""; }
        default String flagName() { return "lzweb"; }
        default int currentIndex() { return 0; }
    }

    public static final class Device {
        public String name = "";
        public String location = "";
        public String host = "";
        public String avTransportUrl = "";
        public String renderingUrl = "";
        public String connectionUrl = "";
    }

    private static Device castingDevice = null;
    private static String castingTitle = "";
    private static String castingUrl = "";
    private static int monitorGen = 0;
    private static boolean handoverExpected = false;

    public static boolean isCasting() {
        return castingDevice != null;
    }

    public static void updateButton(TextView btn) {
        if (btn != null) btn.setText(isCasting() ? "⧉●" : "⧉");
    }

    /** 点投屏按钮入口：未投屏发现设备列表，投屏中出控制弹窗。 */
    public static void showCast(final Activity act, final TextView btn,
                                final String url, final String title,
                                final Listener listener, final Hooks hooks) {
        showCast(act, btn, url, title, listener, hooks, null);
    }

    public static void showCast(final Activity act, final TextView btn,
                                final String url, final String title,
                                final Listener listener, final Hooks hooks,
                                final Series series) {
        if (act == null) return;
        if (castingDevice != null) {
            showControl(act, btn, listener);
            return;
        }
        if (url != null && (url.startsWith("data:") || url.startsWith("blob:"))) {
            Toast.makeText(act, "当前地址是内嵌清单，电视拉不到，暂不支持投屏",
                    Toast.LENGTH_LONG).show();
            SpiderLog.log("dlna-cast-fix1 unsupported scheme "
                    + url.substring(0, Math.min(12, url.length())));
            return;
        }
        if (url == null || url.trim().length() == 0) {
            Toast.makeText(act, "当前没有可投屏的视频地址", Toast.LENGTH_SHORT).show();
            SpiderLog.log("dlna-cast-fix1 no url to cast");
            return;
        }
        final AlertDialog waiting = new AlertDialog.Builder(act)
                .setTitle("投屏")
                .setMessage("正在发现局域网投屏设备…")
                .setNegativeButton("取消", null)
                .show();
        new Thread(new Runnable() {
            @Override public void run() {
                final List<Device> devices = discover(act);
                final boolean[] okBox = new boolean[devices.size()];
                final boolean hasSeries = series != null
                        && series.episodes() != null && series.episodes().size() > 1;
                if (hasSeries) {
                    for (int i = 0; i < devices.size(); i++) {
                        okBox[i] = probeOkBox(devices.get(i).host);
                        SpiderLog.log("dlna-push-series-fix1 probe host="
                                + devices.get(i).host + " okBox=" + okBox[i]);
                    }
                }
                act.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { waiting.dismiss(); } catch (Throwable ignored) {}
                        if (act.isFinishing()) return;
                        if (devices.isEmpty()) {
                            SpiderLog.log("dlna-cast-fix1 discover none");
                            new AlertDialog.Builder(act)
                                    .setTitle("投屏")
                                    .setMessage("没发现投屏设备。确认电视/盒子已开机、"
                                            + "和手机同一 Wi-Fi，且电视端 DLNA/投屏功能已打开。")
                                    .setPositiveButton("知道了", null)
                                    .show();
                            return;
                        }
                        String[] labels = new String[devices.size()];
                        for (int i = 0; i < devices.size(); i++) {
                            Device d = devices.get(i);
                            labels[i] = d.name + "（" + d.host + "）"
                                    + (okBox[i] ? " · 整剧推送" : "");
                        }
                        new AlertDialog.Builder(act)
                                .setTitle("选择投屏设备")
                                .setItems(labels, new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface dialog, int which) {
                                        final Device dev = devices.get(which);
                                        if (okBox[which] && hasSeries) {
                                            final int n = series.episodes().size();
                                            new AlertDialog.Builder(act)
                                                    .setTitle("推送到 " + dev.name)
                                                    .setItems(new String[]{
                                                            "整剧推送（全" + n + "集，盒子内选集）",
                                                            "只投当前集"},
                                                            new DialogInterface.OnClickListener() {
                                                                @Override public void onClick(DialogInterface d2, int w2) {
                                                                    if (w2 == 0) pushSeries(act, dev, title, series, listener);
                                                                    else push(act, btn, dev, url, title, listener, hooks);
                                                                }
                                                            })
                                                    .setNegativeButton("取消", null)
                                                    .show();
                                        } else {
                                            push(act, btn, dev, url, title, listener, hooks);
                                        }
                                    }
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    }
                });
            }
        }, "dlna-discover").start();
    }

    private static void push(final Activity act, final TextView btn,
                             final Device device, final String url,
                             final String title, final Listener listener,
                             final Hooks hooks) {
        final String castUrl = castUrlFor(url.trim());
        final long posMs = listener != null ? listener.currentPositionMs() : 0L;
        SpiderLog.log("dlna-cast-fix1 push device=[" + device.name + "] ip=" + device.host
                + " title=[" + (title == null ? "" : title) + "] posMs=" + posMs
                + " url=" + hostPath(castUrl));
        Toast.makeText(act, "正在投屏到 " + device.name + "…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = setUri(device, castUrl, title);
                if (ok) ok = soap(device.avTransportUrl, "AVTransport", "Play",
                        "<InstanceID>0</InstanceID><Speed>1</Speed>") != null;
                if (ok && posMs > 5000L) seek(device, posMs);
                final boolean success = ok;
                act.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (success) {
                            castingDevice = device;
                            castingTitle = title == null ? "" : title;
                            castingUrl = castUrl;
                            updateButton(btn);
                            startMonitor(act, btn, listener, hooks);
                            if (listener != null) listener.onCastingStarted();
                            SpiderLog.log("dlna-cast-fix1 casting started device=["
                                    + device.name + "] ip=" + device.host);
                            Toast.makeText(act, "已投屏到 " + device.name
                                    + "，点「投屏中」可控制/停止", Toast.LENGTH_LONG).show();
                        } else {
                            SpiderLog.log("dlna-cast-fix1 push fail device=["
                                    + device.name + "] ip=" + device.host
                                    + " url=" + hostPath(castUrl));
                            Toast.makeText(act, "投屏失败，电视可能不支持该格式或地址不可达",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "dlna-push").start();
    }

    private static void showControl(final Activity act, final TextView btn,
                                    final Listener listener) {
        final Device device = castingDevice;
        String[] items = new String[]{
                "播放", "暂停", "快退 15 秒", "快进 15 秒",
                "音量 +", "音量 -", "停止投屏，回手机播"};
        new AlertDialog.Builder(act)
                .setTitle("投屏中：" + device.name
                        + (castingTitle.length() > 0 ? " · " + castingTitle : ""))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, final int which) {
                        new Thread(new Runnable() {
                            @Override public void run() {
                                control(act, btn, device, which, listener);
                            }
                        }, "dlna-control").start();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private static void control(final Activity act, final TextView btn,
                                final Device device, int which,
                                final Listener listener) {
        String action = "";
        boolean ok = false;
        long stopPosMs = -1L;
        switch (which) {
            case 0:
                action = "Play";
                ok = soap(device.avTransportUrl, "AVTransport", "Play",
                        "<InstanceID>0</InstanceID><Speed>1</Speed>") != null;
                break;
            case 1:
                action = "Pause";
                ok = soap(device.avTransportUrl, "AVTransport", "Pause",
                        "<InstanceID>0</InstanceID>") != null;
                break;
            case 2:
            case 3: {
                action = which == 2 ? "Seek-15" : "Seek+15";
                long cur = positionMs(device);
                if (cur < 0 && listener != null) cur = listener.currentPositionMs();
                long target = Math.max(0L, cur + (which == 2 ? -15000L : 15000L));
                ok = seek(device, target);
                break;
            }
            case 4:
            case 5: {
                action = which == 4 ? "Volume+" : "Volume-";
                ok = changeVolume(device, which == 4 ? 10 : -10);
                break;
            }
            default: {
                action = "Stop";
                stopPosMs = positionMs(device);
                ok = soap(device.avTransportUrl, "AVTransport", "Stop",
                        "<InstanceID>0</InstanceID>") != null;
                final long pos = stopPosMs;
                act.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        castingDevice = null;
                        castingTitle = "";
                        castingUrl = "";
                        monitorGen++;
                        updateButton(btn);
                        if (listener != null) listener.onCastingStopped(pos);
                        Toast.makeText(act, "已停止投屏，回手机播", Toast.LENGTH_SHORT).show();
                    }
                });
                break;
            }
        }
        SpiderLog.log("dlna-cast-fix1 control action=" + action + " ok=" + ok
                + " device=[" + device.name + "] ip=" + device.host
                + (stopPosMs >= 0 ? " stopPosMs=" + stopPosMs : ""));
    }

    /** dlna-cast-next-fix1: 嗅探切集关旧窗唤新窗前调用，投屏
     *  设备保留交接给新窗，新窗 pushNext 推新集到同一电视。 */
    public static void expectHandover() {
        if (castingDevice != null) {
            handoverExpected = true;
            SpiderLog.log("dlna-cast-next-fix1 handover expected device=["
                    + castingDevice.name + "] title=[" + castingTitle + "]");
        }
    }

    public static boolean isCastingUrl(String url) {
        return castingDevice != null && url != null
                && castingUrl.equals(rewriteLocalUrl(url.trim()));
    }

    /**
     * dlna-cast-next-fix1: 新集地址就绪后推到同一台电视，不用
     * 重选设备。代理链接同样改写局域网 IP 透传。成功暂停手机
     * （onCastingStarted），失败手机照常播不丢进度，投屏状态
     * 保留可重试。返回是否已发起推送。
     */
    public static boolean pushNext(final Activity act, final TextView btn,
                                   final String url, final String title,
                                   final String label,
                                   final Listener listener,
                                   final Hooks hooks) {
        final Device device = castingDevice;
        if (device == null || act == null) return false;
        if (url == null || url.trim().length() == 0
                || url.startsWith("data:") || url.startsWith("blob:")) {
            SpiderLog.log("dlna-cast-pause-fix1 pushNext unsupported phone plays label=["
                    + label + "] urlHead="
                    + (url == null ? "" : url.substring(0,
                            Math.min(12, url.length()))));
            if (listener != null) listener.onCastingStopped(-1L);
            return false;
        }
        final String castUrl = castUrlFor(url.trim());
        if (castUrl.equals(castingUrl)) {
            SpiderLog.log("dlna-cast-pause-fix1 pushNext same url phone paused label=["
                    + label + "] url=" + hostPath(castUrl));
            if (listener != null) listener.onCastingStarted();
            return true;
        }
        SpiderLog.log("dlna-cast-next-fix1 pushNext device=[" + device.name
                + "] ip=" + device.host + " label=[" + label
                + "] title=[" + (title == null ? "" : title)
                + "] url=" + hostPath(castUrl));
        Toast.makeText(act, "投屏下一集：" + label, Toast.LENGTH_SHORT).show();
        // dlna-cast-pause-fix1: hold phone paused from push start,
        // not only after async SOAP success; new episode must not
        // play on phone while TV push is in flight. Failure below
        // resumes phone via onCastingStopped(-1).
        if (listener != null) listener.onCastingStarted();
        SpiderLog.log("dlna-cast-pause-fix1 pushNext phone pause hold label=["
                + label + "] device=[" + device.name + "]");
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = setUri(device, castUrl, title);
                if (ok) ok = soap(device.avTransportUrl, "AVTransport", "Play",
                        "<InstanceID>0</InstanceID><Speed>1</Speed>") != null;
                final boolean success = ok;
                act.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (success) {
                            castingTitle = title == null ? "" : title;
                            castingUrl = castUrl;
                            handoverExpected = false;
                            updateButton(btn);
                            if (listener != null) listener.onCastingStarted();
                            startMonitor(act, btn, listener, hooks);
                            SpiderLog.log("dlna-cast-pause-fix1 pushNext ok phonePaused=true label=["
                                    + label + "] device=[" + device.name + "]");
                        } else {
                            SpiderLog.log("dlna-cast-pause-fix1 pushNext fail phone resumes label=["
                                    + label + "] device=[" + device.name
                                    + "] url=" + hostPath(castUrl)
                                    + " phone keeps playing");
                            Toast.makeText(act, "投屏下一集失败，手机继续播",
                                    Toast.LENGTH_LONG).show();
                            if (listener != null) listener.onCastingStopped(-1L);
                        }
                    }
                });
            }
        }, "dlna-push-next").start();
        return true;
    }

    /**
     * dlna-cast-next-fix1: 轮询电视状态。见过 PLAYING 后变
     * STOPPED/NO_MEDIA_PRESENT 且进度接近时长 = 播完：有下一
     * 集走播放页自己的切集流程，最后一集停投屏回手机提示。
     * 日志写电视状态/进度/时长内容证据，状态变化才打。
     */
    private static void startMonitor(final Activity act, final TextView btn,
                                     final Listener listener,
                                     final Hooks hooks) {
        final Device device = castingDevice;
        if (device == null || hooks == null) return;
        final int gen = ++monitorGen;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean seenPlaying = false;
                long maxPos = 0L;
                long duration = -1L;
                String lastState = "";
                while (gen == monitorGen && castingDevice == device) {
                    try { Thread.sleep(3000L); } catch (Throwable ignored) {}
                    if (gen != monitorGen || castingDevice != device) return;
                    String resp = soap(device.avTransportUrl, "AVTransport",
                            "GetTransportInfo", "<InstanceID>0</InstanceID>");
                    String state = resp == null ? "" : tagValue(resp,
                            "CurrentTransportState");
                    if (state == null) state = "";
                    long[] posDur = positionAndDuration(device);
                    if (posDur[0] > maxPos) maxPos = posDur[0];
                    if (posDur[1] > 0) duration = posDur[1];
                    if (!state.equals(lastState)) {
                        SpiderLog.log("dlna-cast-next-fix1 tv state=" + state
                                + " posMs=" + posDur[0] + " durMs=" + duration
                                + " label=[" + hooks.label() + "] device=["
                                + device.name + "]");
                        lastState = state;
                    }
                    if ("PLAYING".equals(state)) seenPlaying = true;
                    boolean stopped = "STOPPED".equals(state)
                            || "NO_MEDIA_PRESENT".equals(state);
                    boolean nearEnd = duration <= 0
                            || maxPos >= duration - 20000L;
                    if (seenPlaying && stopped && maxPos > 10000L && nearEnd) {
                        SpiderLog.log("dlna-cast-next-fix1 tv finished state="
                                + state + " maxPosMs=" + maxPos
                                + " durMs=" + duration + " label=["
                                + hooks.label() + "] hasNext=" + hooks.hasNext());
                        act.runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (gen != monitorGen
                                        || castingDevice != device) return;
                                if (hooks.hasNext()) {
                                    Toast.makeText(act, "电视播完，自动投下一集",
                                            Toast.LENGTH_SHORT).show();
                                    hooks.playNextForCast();
                                } else {
                                    castingDevice = null;
                                    castingTitle = "";
                                    castingUrl = "";
                                    monitorGen++;
                                    updateButton(btn);
                                    Toast.makeText(act,
                                            "最后一集已在电视播完，已停止投屏",
                                            Toast.LENGTH_LONG).show();
                                    SpiderLog.log("dlna-cast-next-fix1 last ep"
                                            + " cast stopped back to phone");
                                }
                            }
                        });
                        return;
                    }
                }
            }
        }, "dlna-monitor").start();
    }

    private static long[] positionAndDuration(Device device) {
        long[] out = new long[]{-1L, -1L};
        String resp = soap(device.avTransportUrl, "AVTransport",
                "GetPositionInfo", "<InstanceID>0</InstanceID>");
        if (resp == null) return out;
        out[0] = parseTime(tagValue(resp, "RelTime"));
        out[1] = parseTime(tagValue(resp, "TrackDuration"));
        return out;
    }

    /** 页面销毁时静默停止投屏，不回手机播。交接中保留设备。 */
    public static void stopQuietly() {
        if (handoverExpected && castingDevice != null) {
            handoverExpected = false;
            monitorGen++;
            SpiderLog.log("dlna-cast-next-fix1 stopQuietly handover keep device=["
                    + castingDevice.name + "]");
            return;
        }
        final Device device = castingDevice;
        castingDevice = null;
        castingTitle = "";
        castingUrl = "";
        monitorGen++;
        if (device == null) return;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = soap(device.avTransportUrl, "AVTransport", "Stop",
                        "<InstanceID>0</InstanceID>") != null;
                SpiderLog.log("dlna-cast-fix1 stop on destroy ok=" + ok
                        + " device=[" + device.name + "]");
            }
        }, "dlna-stop").start();
    }

    // ---------- 本地代理透传 ----------

    /**
     * 127.0.0.1/localhost 本地代理链接改写为手机局域网 IP，
     * 电视同网段直接拉手机代理流（影视代理、TG relay 同理）。
     * 非本地地址原样推送。日志写改写前后 host 内容证据。
     */
    public static String rewriteLocalUrl(String url) {
        if (url == null) return "";
        String lower = url.toLowerCase(Locale.US);
        boolean local = lower.startsWith("http://127.0.0.1")
                || lower.startsWith("https://127.0.0.1")
                || lower.startsWith("http://localhost")
                || lower.startsWith("https://localhost")
                || lower.startsWith("http://0.0.0.0");
        if (!local) {
            SpiderLog.log("dlna-cast-fix1 url direct host=" + hostPath(url));
            return url;
        }
        String ip = lanIp();
        if (ip == null) {
            SpiderLog.log("dlna-cast-fix1 rewrite fail no lan ip url=" + hostPath(url));
            return url;
        }
        String rewritten = url
                .replaceFirst("(?i)127\\.0\\.0\\.1", ip)
                .replaceFirst("(?i)localhost", ip)
                .replaceFirst("0\\.0\\.0\\.0", ip);
        SpiderLog.log("dlna-cast-fix1 rewrite local proxy "
                + hostPath(url) + " -> " + hostPath(rewritten));
        return rewritten;
    }

    private static String hostPath(String url) {
        try {
            URL u = new URL(url);
            return u.getProtocol() + "://" + u.getHost()
                    + (u.getPort() > 0 ? ":" + u.getPort() : "") + u.getPath();
        } catch (Throwable e) {
            return url == null ? "" : url.substring(0, Math.min(60, url.length()));
        }
    }

    public static String lanIp() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null) continue;
                    if (ip.startsWith("192.168.")) return ip;
                    if (a.isSiteLocalAddress() && fallback == null) fallback = ip;
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-fix1 lan ip fail " + e);
        }
        return fallback;
    }

    // ---------- SSDP 发现 ----------

    public static List<Device> discover(Context context) {
        Map<String, Device> found = new LinkedHashMap<String, Device>();
        WifiManager.MulticastLock lock = null;
        DatagramSocket socket = null;
        try {
            try {
                WifiManager wifi = (WifiManager) context.getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                if (wifi != null) {
                    lock = wifi.createMulticastLock("webmonkey-dlna");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                }
            } catch (Throwable e) {
                SpiderLog.log("dlna-cast-fix1 multicast lock fail " + e);
            }
            socket = new DatagramSocket();
            socket.setSoTimeout(800);
            String[] targets = new String[]{
                    "urn:schemas-upnp-org:device:MediaRenderer:1",
                    "urn:schemas-upnp-org:service:AVTransport:1"};
            InetAddress group = InetAddress.getByName("239.255.255.250");
            for (String st : targets) {
                String msg = "M-SEARCH * HTTP/1.1\r\n"
                        + "HOST: 239.255.255.250:1900\r\n"
                        + "MAN: \"ssdp:discover\"\r\n"
                        + "MX: 2\r\n"
                        + "ST: " + st + "\r\n\r\n";
                byte[] data = msg.getBytes("UTF-8");
                for (int i = 0; i < 2; i++) {
                    socket.send(new DatagramPacket(data, data.length, group, 1900));
                }
            }
            long deadline = System.currentTimeMillis() + 3500L;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(packet);
                } catch (Throwable timeout) {
                    continue;
                }
                String resp = new String(packet.getData(), 0, packet.getLength(), "UTF-8");
                String location = headerValue(resp, "LOCATION");
                if (location == null || found.containsKey(location)) continue;
                Device device = describe(location);
                if (device != null && device.avTransportUrl.length() > 0) {
                    found.put(location, device);
                    SpiderLog.log("dlna-cast-fix1 found device=[" + device.name
                            + "] ip=" + device.host
                            + " avTransport=" + hostPath(device.avTransportUrl));
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-fix1 discover fail " + e);
        } finally {
            if (socket != null) socket.close();
            if (lock != null) {
                try { lock.release(); } catch (Throwable ignored) {}
            }
        }
        List<Device> list = new ArrayList<Device>(found.values());
        SpiderLog.log("dlna-cast-fix1 discover count=" + list.size());
        return list;
    }

    private static String headerValue(String resp, String name) {
        for (String line : resp.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase(name)) {
                return line.substring(colon + 1).trim();
            }
        }
        return null;
    }

    private static Device describe(String location) {
        try {
            String xml = httpGet(location);
            if (xml == null) return null;
            Device device = new Device();
            device.location = location;
            device.host = new URL(location).getHost();
            String name = tagValue(xml, "friendlyName");
            device.name = name != null && name.length() > 0 ? name : device.host;
            String base = tagValue(xml, "URLBase");
            if (base == null || base.length() == 0) {
                URL u = new URL(location);
                base = u.getProtocol() + "://" + u.getHost()
                        + (u.getPort() > 0 ? ":" + u.getPort() : "") + "/";
            }
            Matcher services = Pattern.compile(
                    "<service[^>]*>(.*?)</service>", Pattern.DOTALL).matcher(xml);
            while (services.find()) {
                String block = services.group(1);
                String type = tagValue(block, "serviceType");
                String control = tagValue(block, "controlURL");
                if (type == null || control == null) continue;
                String resolved = resolve(base, control);
                if (type.contains("AVTransport")) device.avTransportUrl = resolved;
                if (type.contains("RenderingControl")) device.renderingUrl = resolved;
                if (type.contains("ConnectionManager")) device.connectionUrl = resolved;
            }
            return device;
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-fix1 describe fail " + hostPath(location) + " " + e);
            return null;
        }
    }

    private static String resolve(String base, String control) {
        try {
            return new URL(new URL(base), control).toString();
        } catch (Throwable e) {
            return control;
        }
    }

    private static String tagValue(String xml, String tag) {
        Matcher m = Pattern.compile(
                "<" + tag + "(?:\\s[^>]*)?>(.*?)</" + tag + ">",
                Pattern.DOTALL).matcher(xml);
        if (!m.find()) return null;
        return unescapeXml(m.group(1).trim());
    }

    // ---------- AVTransport / RenderingControl SOAP ----------

    private static boolean setUri(Device device, String rawUrl, String title) {
        // dlna-cast-format-fix1: TV renderers are format-picky
        // (box/OK影视 accepts anything, TV says 无此格式文件).
        // Probe local proxy streams for the real Content-Type,
        // give extensionless local urls a matching suffix, and
        // send full DLNA protocolInfo flags instead of bare mime.
        String mime = probeMime(rawUrl);
        String url = addCastSuffix(rawUrl, mime);
        String sink = fetchSinkProtocolInfo(device, mime);
        // dlna-cast-ts-fix1: TV sink has no HLS (客厅电视 sink only
        // mp4/wmx/wav...), m3u8 cast STOPPED with 无此格式文件.
        // Box/OK影视 supports HLS and keeps original path. For
        // no-HLS sinks, relay HLS segments as one continuous TS
        // stream from the phone; declare mp2t if sink lists it,
        // else mp4 (TVs commonly sniff the TS container).
        if ("application/vnd.apple.mpegurl".equals(mime)
                && sink != null
                && !sink.toLowerCase(Locale.US).contains("mpegurl")) {
            boolean tsOk = sink.toLowerCase(Locale.US).contains("mp2t")
                    || sink.toLowerCase(Locale.US).contains("video/mpeg");
            String relay = startTsRelay(rawUrl);
            if (relay != null) {
                mime = tsOk ? "video/mp2t" : "video/mp4";
                url = relay + (tsOk ? "/cast.ts" : "/cast.mp4");
                SpiderLog.log("dlna-cast-ts-fix1 hls unsupported by sink"
                        + " relay=" + url + " declareMime=" + mime
                        + " sinkHasMp2t=" + tsOk);
            }
        }
        String protocolInfo = protocolInfo(mime);
        SpiderLog.log("dlna-cast-format-fix1 cast url=" + hostPath(url)
                + " mime=" + mime + " protocolInfo=" + protocolInfo);
        String name = title == null || title.length() == 0 ? "WebMonkey" : title;
        String metadata = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                + "<dc:title>" + escapeXml(name) + "</dc:title>"
                + "<upnp:class>object.item.videoItem</upnp:class>"
                + "<res protocolInfo=\"" + protocolInfo + "\">"
                + escapeXml(url) + "</res></item></DIDL-Lite>";
        String body = "<InstanceID>0</InstanceID>"
                + "<CurrentURI>" + escapeXml(url) + "</CurrentURI>"
                + "<CurrentURIMetaData>" + escapeXml(metadata) + "</CurrentURIMetaData>";
        String resp = soap(device.avTransportUrl, "AVTransport",
                "SetAVTransportURI", body);
        if (resp == null) {
            // 部分电视拒绝 DIDL 元数据，无元数据重试一次。
            String bare = "<InstanceID>0</InstanceID>"
                    + "<CurrentURI>" + escapeXml(url) + "</CurrentURI>"
                    + "<CurrentURIMetaData></CurrentURIMetaData>";
            resp = soap(device.avTransportUrl, "AVTransport",
                    "SetAVTransportURI", bare);
            SpiderLog.log("dlna-cast-fix1 setUri bare retry ok=" + (resp != null));
        }
        SpiderLog.log("dlna-cast-fix1 setUri ok=" + (resp != null)
                + " mime=" + mime + " url=" + hostPath(url));
        return resp != null;
    }

    private static boolean seek(Device device, long positionMs) {
        String target = formatTime(positionMs);
        boolean ok = soap(device.avTransportUrl, "AVTransport", "Seek",
                "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>"
                        + target + "</Target>") != null;
        SpiderLog.log("dlna-cast-fix1 seek target=" + target + " ok=" + ok);
        return ok;
    }

    private static long positionMs(Device device) {
        String resp = soap(device.avTransportUrl, "AVTransport", "GetPositionInfo",
                "<InstanceID>0</InstanceID>");
        if (resp == null) return -1L;
        String rel = tagValue(resp, "RelTime");
        long ms = parseTime(rel);
        SpiderLog.log("dlna-cast-fix1 position relTime=" + rel + " ms=" + ms);
        return ms;
    }

    private static boolean changeVolume(Device device, int delta) {
        if (device.renderingUrl == null || device.renderingUrl.length() == 0) {
            SpiderLog.log("dlna-cast-fix1 volume no RenderingControl");
            return false;
        }
        String resp = soap(device.renderingUrl, "RenderingControl", "GetVolume",
                "<InstanceID>0</InstanceID><Channel>Master</Channel>");
        int current = 50;
        if (resp != null) {
            String v = tagValue(resp, "CurrentVolume");
            try { current = Integer.parseInt(v.trim()); } catch (Throwable ignored) {}
        }
        int target = Math.max(0, Math.min(100, current + delta));
        boolean ok = soap(device.renderingUrl, "RenderingControl", "SetVolume",
                "<InstanceID>0</InstanceID><Channel>Master</Channel>"
                        + "<DesiredVolume>" + target + "</DesiredVolume>") != null;
        SpiderLog.log("dlna-cast-fix1 volume " + current + " -> " + target + " ok=" + ok);
        return ok;
    }

    private static String soap(String controlUrl, String service,
                               String action, String innerBody) {
        if (controlUrl == null || controlUrl.length() == 0) return null;
        String serviceType = "urn:schemas-upnp-org:service:" + service + ":1";
        String envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<s:Body><u:" + action + " xmlns:u=\"" + serviceType + "\">"
                + innerBody
                + "</u:" + action + "></s:Body></s:Envelope>";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(controlUrl).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(8000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            conn.setRequestProperty("SOAPAction", "\"" + serviceType + "#" + action + "\"");
            byte[] data = envelope.getBytes("UTF-8");
            conn.setRequestProperty("Content-Length", String.valueOf(data.length));
            OutputStream out = conn.getOutputStream();
            out.write(data);
            out.close();
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream()
                    : conn.getInputStream());
            if (code >= 400) {
                SpiderLog.log("dlna-cast-fix1 soap " + action + " http=" + code
                        + " respHead=" + head(resp));
                return null;
            }
            return resp == null ? "" : resp;
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-fix1 soap " + action + " fail " + e);
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String httpGet(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            if (conn.getResponseCode() >= 400) return null;
            return readAll(conn.getInputStream());
        } catch (Throwable e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream in) {
        if (in == null) return null;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } catch (Throwable e) {
            return null;
        }
    }

    private static String head(String s) {
        if (s == null) return "";
        String flat = s.replaceAll("\\s+", " ");
        return flat.substring(0, Math.min(160, flat.length()));
    }


    private static String protocolInfo(String mime) {
        String flags = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;"
                + "DLNA.ORG_FLAGS=01700000000000000000000000000000";
        if ("video/mp4".equals(mime)) {
            return "http-get:*:video/mp4:" + flags;
        }
        return "http-get:*:" + mime + ":" + flags;
    }

    private static boolean isLocalCastUrl(String url) {
        if (url == null) return false;
        String low = url.toLowerCase(Locale.US);
        return low.contains("://127.0.0.1") || low.contains("://localhost")
                || low.contains("://192.168.") || low.contains("://10.")
                || low.contains("/ep/") || low.contains("/proxy");
    }

    /** Local proxy only: HEAD/range probe real Content-Type.
     *  External signed urls are never probed (would burn them). */
    private static String probeMime(String url) {
        String guessed = guessMime(url);
        if (!isLocalCastUrl(url)) return guessed;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("Range", "bytes=0-0");
            int code = conn.getResponseCode();
            String ct = conn.getContentType();
            SpiderLog.log("dlna-cast-format-fix1 probe http=" + code
                    + " contentType=" + ct + " guessed=" + guessed
                    + " url=" + hostPath(url));
            if (ct != null) {
                String low = ct.toLowerCase(Locale.US);
                if (low.contains("mpegurl") || low.contains("x-mpegurl")) {
                    return "application/vnd.apple.mpegurl";
                }
                if (low.contains("dash+xml")) return "application/dash+xml";
                if (low.contains("matroska")) return "video/x-matroska";
                if (low.contains("webm")) return "video/webm";
                if (low.contains("mp2t")) return "video/mp2t";
                if (low.contains("x-flv")) return "video/x-flv";
                if (low.contains("video/mp4")) return "video/mp4";
                // octet-stream/text from proxy: keep suffix guess,
                // default mp4 for /ep/ relay (serves video/mp4).
            }
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-format-fix1 probe fail " + e
                    + " url=" + hostPath(url));
        } finally {
            if (conn != null) conn.disconnect();
        }
        return guessed;
    }

    /** Extensionless local urls get a format suffix TVs check:
     *  /ep/<key> -> /ep/<key>/cast.mp4 (relay truncates at slash),
     *  /proxy?... -> /proxy.mp4?... (route is startsWith /proxy). */
    private static String addCastSuffix(String url, String mime) {
        if (url == null || !isLocalCastUrl(url)) return url;
        String ext = ".mp4";
        if ("application/vnd.apple.mpegurl".equals(mime)) ext = ".m3u8";
        else if ("application/dash+xml".equals(mime)) ext = ".mpd";
        else if ("video/x-matroska".equals(mime)) ext = ".mkv";
        else if ("video/webm".equals(mime)) ext = ".webm";
        else if ("video/mp2t".equals(mime)) ext = ".ts";
        else if ("video/x-flv".equals(mime)) ext = ".flv";
        String low = url.toLowerCase(Locale.US);
        int q = url.indexOf('?');
        String path = q >= 0 ? url.substring(0, q) : url;
        String query = q >= 0 ? url.substring(q) : "";
        String lowPath = path.toLowerCase(Locale.US);
        if (lowPath.endsWith(ext)) return url;
        if (lowPath.contains("/ep/")) {
            return path + "/cast" + ext + query;
        }
        if (lowPath.endsWith("/proxy")) {
            return path + ext + query;
        }
        if (low.contains("/proxy")) {
            int i = lowPath.indexOf("/proxy");
            return path.substring(0, i + 6) + ext
                    + path.substring(i + 6) + query;
        }
        return url;
    }

    private static String fetchSinkProtocolInfo(Device device, String mime) {
        if (device.connectionUrl == null
                || device.connectionUrl.length() == 0) {
            SpiderLog.log("dlna-cast-format-fix1 no ConnectionManager"
                    + " device=[" + device.name + "]");
            return null;
        }
        String resp = soap(device.connectionUrl, "ConnectionManager",
                "GetProtocolInfo", "");
        String sink = resp == null ? null : tagValue(resp, "Sink");
        SpiderLog.log("dlna-cast-format-fix1 sink supportsMime="
                + (sink != null && sink.toLowerCase(Locale.US)
                        .contains(mime.toLowerCase(Locale.US)))
                + " mime=" + mime + " sinkLen="
                + (sink == null ? 0 : sink.length()));
        if (sink != null) {
            for (int i = 0; i < sink.length(); i += 400) {
                SpiderLog.log("dlna-cast-ts-fix1 sink["
                        + i + "]=" + sink.substring(i,
                        Math.min(sink.length(), i + 400)));
            }
        }
        return sink;
    }

    // ---- dlna-cast-ts-fix1: HLS -> continuous TS relay ----
    private static ServerSocket tsRelaySocket = null;
    private static volatile String tsRelaySource = null;

    private static synchronized String startTsRelay(String sourceUrl) {
        try {
            tsRelaySource = sourceUrl;
            if (tsRelaySocket == null || tsRelaySocket.isClosed()) {
                tsRelaySocket = new ServerSocket(0);
                final ServerSocket server = tsRelaySocket;
                new Thread(new Runnable() {
                    @Override public void run() {
                        while (!server.isClosed()) {
                            try {
                                final Socket sock = server.accept();
                                new Thread(new Runnable() {
                                    @Override public void run() {
                                        serveTs(sock);
                                    }
                                }, "dlna-ts-conn").start();
                            } catch (Throwable e) {
                                SpiderLog.log("dlna-cast-ts-fix1 accept fail " + e);
                                break;
                            }
                        }
                    }
                }, "dlna-ts-relay").start();
            }
            String ip = lanIp();
            if (ip == null) return null;
            return "http://" + ip + ":" + tsRelaySocket.getLocalPort();
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-ts-fix1 start fail " + e);
            return null;
        }
    }

    private static void serveTs(Socket sock) {
        try {
            sock.setTcpNoDelay(true);
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    sock.getInputStream(), "UTF-8"));
            String line = br.readLine();
            while (line != null && line.length() > 0) line = br.readLine();
            OutputStream out = sock.getOutputStream();
            String head = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: video/mp2t\r\n"
                    + "transferMode.dlna.org: Streaming\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes("UTF-8"));
            out.flush();
            String source = tsRelaySource;
            SpiderLog.log("dlna-cast-ts-fix1 serve source=" + hostPath(source));
            List<String> segments = hlsSegments(source, 0);
            SpiderLog.log("dlna-cast-ts-fix1 segments=" + segments.size());
            byte[] buf = new byte[65536];
            int done = 0;
            for (String seg : segments) {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(seg).openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(15000);
                    InputStream in = conn.getInputStream();
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    out.flush();
                    in.close();
                    done++;
                } catch (Throwable e) {
                    SpiderLog.log("dlna-cast-ts-fix1 segment fail idx=" + done
                            + " " + e);
                    break;
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            SpiderLog.log("dlna-cast-ts-fix1 serve done segments=" + done);
            out.close();
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-ts-fix1 serve fail " + e);
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    private static List<String> hlsSegments(String playlistUrl, int depth) {
        List<String> out = new ArrayList<String>();
        if (playlistUrl == null || depth > 2) return out;
        String text = httpGet(playlistUrl);
        if (text == null) return out;
        boolean master = text.contains("#EXT-X-STREAM-INF");
        for (String raw : text.split("\\n")) {
            String line = raw.trim();
            if (line.length() == 0 || line.startsWith("#")) continue;
            String abs;
            try {
                abs = new URL(new URL(playlistUrl), line).toString();
            } catch (Throwable e) {
                continue;
            }
            if (master) {
                return hlsSegments(abs, depth + 1);
            }
            out.add(abs);
        }
        return out;
    }

    private static String guessMime(String url) {
        String low = url == null ? "" : url.toLowerCase(Locale.US);
        if (low.contains("type=m3u8") || low.contains(".m3u8")) {
            return "application/vnd.apple.mpegurl";
        }
        if (low.contains("type=mpd") || low.contains(".mpd")) {
            return "application/dash+xml";
        }
        if (low.contains(".mkv")) return "video/x-matroska";
        if (low.contains(".webm")) return "video/webm";
        if (low.contains(".ts")) return "video/mp2t";
        if (low.contains(".flv")) return "video/x-flv";
        return "video/mp4";
    }

    private static String formatTime(long ms) {
        long s = Math.max(0L, ms / 1000L);
        return String.format(Locale.US, "%d:%02d:%02d",
                s / 3600, (s % 3600) / 60, s % 60);
    }

    private static long parseTime(String text) {
        if (text == null) return -1L;
        try {
            String[] parts = text.trim().split(":");
            if (parts.length != 3) return -1L;
            long h = Long.parseLong(parts[0]);
            long m = Long.parseLong(parts[1]);
            double s = Double.parseDouble(parts[2]);
            return ((h * 60 + m) * 60) * 1000L + (long) (s * 1000);
        } catch (Throwable e) {
            return -1L;
        }
    }

    private static String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static String unescapeXml(String s) {
        if (s == null) return "";
        return s.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&amp;", "&");
    }


    // ---------- dlna-push-series-fix1 整剧推送 OK影视 ----------

    private static boolean probeOkBox(String host) {
        if (host == null || host.length() == 0) return false;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + host + ":9978/").openConnection();
            c.setConnectTimeout(1200);
            c.setReadTimeout(1200);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            return code > 0 && code < 500;
        } catch (Throwable e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static ServerSocket seriesServer = null;
    private static Series seriesRef = null;
    private static String seriesTitle = "";

    private static int ensureSeriesServer() throws Exception {
        if (seriesServer != null && !seriesServer.isClosed()) {
            return seriesServer.getLocalPort();
        }
        seriesServer = new ServerSocket(0);
        final ServerSocket ss = seriesServer;
        new Thread(new Runnable() {
            @Override public void run() {
                while (!ss.isClosed()) {
                    try {
                        final Socket sock = ss.accept();
                        new Thread(new Runnable() {
                            @Override public void run() { serveSeries(sock); }
                        }, "dlna-series-conn").start();
                    } catch (Throwable e) {
                        break;
                    }
                }
            }
        }, "dlna-series-server").start();
        SpiderLog.log("dlna-push-series-fix1 list server port=" + ss.getLocalPort());
        return ss.getLocalPort();
    }

    private static void serveSeries(Socket sock) {
        try {
            sock.setSoTimeout(30000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(sock.getInputStream(), "UTF-8"));
            String line = in.readLine();
            String path = "";
            if (line != null) {
                String[] parts = line.split(" ");
                if (parts.length >= 2) path = parts[1];
            }
            // dlna-cast-relay-fix1: keep Range/UA so local-proxy
            // relay can forward them upstream (box seek / probe).
            String reqRange = null;
            String reqUa = null;
            while ((line = in.readLine()) != null && line.length() > 0) {
                String low = line.toLowerCase(Locale.US);
                if (low.startsWith("range:")) reqRange = line.substring(6).trim();
                else if (low.startsWith("user-agent:")) reqUa = line.substring(11).trim();
            }
            OutputStream out = sock.getOutputStream();
            Series series = seriesRef;
            // dlna-cast-relay-fix1: relay works without a series
            // (single-episode DLNA cast).
            if (series == null && !path.startsWith("/cast-relay")) {
                writeHttp(out, 404, "text/plain", "no series");
                return;
            }
            java.util.List<String[]> eps = series == null
                    ? new ArrayList<String[]>() : series.episodes();
            String ip = lanIp();
            int port = seriesServer != null ? seriesServer.getLocalPort() : 0;
            if (path.startsWith("/cast-config")) {
                // dlna-cast-detail-fix1: box loads this config, its
                // only site is our phone CMS api; detail page on the
                // box then renders poster/intro/flag/episodes.
                String cfg = "{\"sites\":[{\"key\":\"lzwcast\",\"name\":\"lzweb投送\","
                        + "\"type\":1,\"api\":\"http://" + ip + ":" + port + "/cms\","
                        + "\"searchable\":0,\"quickSearch\":0,\"filterable\":0}],"
                        + "\"parses\":[],\"lives\":[]}";
                SpiderLog.log("dlna-cast-detail-fix1 serve config");
                writeHttp(out, 200, "application/json; charset=utf-8", cfg);
            } else if (path.startsWith("/cms")) {
                StringBuilder play = new StringBuilder();
                for (int i = 0; i < eps.size(); i++) {
                    String name = eps.get(i)[0] == null || eps.get(i)[0].length() == 0
                            ? ("第" + (i + 1) + "集") : eps.get(i)[0];
                    name = name.replace("$", " ").replace("#", " ");
                    if (i > 0) play.append("#");
                    play.append(name).append("$http://").append(ip).append(":")
                            .append(port).append("/cast-ep/").append(i).append(".m3u8");
                }
                String flag = series.flagName() == null || series.flagName().length() == 0
                        ? "lzweb" : series.flagName().replace("$", " ").replace("#", " ");
                String vod = "{\"vod_id\":1,\"vod_name\":" + jsonStr(seriesTitle)
                        + ",\"vod_pic\":" + jsonStr(series.pic())
                        + ",\"vod_content\":" + jsonStr(series.content())
                        + ",\"vod_remarks\":" + jsonStr("共" + eps.size() + "集")
                        + ",\"vod_play_from\":" + jsonStr(flag)
                        + ",\"vod_play_url\":" + jsonStr(play.toString()) + "}";
                String body = "{\"code\":1,\"msg\":\"数据列表\",\"page\":1,"
                        + "\"pagecount\":1,\"limit\":20,\"total\":1,\"list\":["
                        + vod + "]}";
                SpiderLog.log("dlna-cast-detail-fix1 serve cms detail eps="
                        + eps.size() + " path=" + path);
                writeHttp(out, 200, "application/json; charset=utf-8", body);
            } else if (path.startsWith("/cast-list")) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < eps.size(); i++) {
                    String name = eps.get(i)[0] == null ? ("第" + (i + 1) + "集") : eps.get(i)[0];
                    name = name.replace(",", " ").replace("\n", " ");
                    sb.append(name).append(",http://").append(ip).append(":")
                            .append(port).append("/cast-ep/").append(i).append("\n");
                }
                SpiderLog.log("dlna-push-series-fix1 serve list eps=" + eps.size()
                        + " title=[" + seriesTitle + "]");
                writeHttp(out, 200, "text/plain; charset=utf-8", sb.toString());
            } else if (path.startsWith("/cast-ep/")) {
                int idx = -1;
                try { idx = Integer.parseInt(path.substring(9).split("[^0-9]")[0]); }
                catch (Throwable ignored) {}
                if (idx < 0 || idx >= eps.size()) {
                    writeHttp(out, 404, "text/plain", "bad ep");
                    return;
                }
                SpiderLog.log("dlna-push-series-fix1 resolve ep=" + idx
                        + " name=[" + eps.get(idx)[0] + "]");
                String play = series.resolve(eps.get(idx)[1]);
                if (play == null || play.length() == 0) {
                    SpiderLog.log("dlna-push-series-fix1 resolve empty ep=" + idx);
                    writeHttp(out, 502, "text/plain", "resolve fail");
                    return;
                }
                String raw = play.trim();
                if (isLocalUrl(raw)) {
                    // dlna-cast-relay-fix1: hgtv 9980 / duoju 2593
                    // bind loopback only; rewriting host to LAN IP
                    // still times out on the box. Phone pulls the
                    // local proxy itself and relays the stream.
                    SpiderLog.log("dlna-cast-relay-fix1 ep=" + idx
                            + " local proxy relay " + hostPath(raw)
                            + " range=" + reqRange);
                    relayStream(out, raw, reqRange, reqUa, ip, port);
                    return;
                }
                String target = rewriteLocalUrl(raw);
                SpiderLog.log("dlna-push-series-fix1 redirect ep=" + idx
                        + " -> " + hostPath(target));
                String head = "HTTP/1.1 302 Found\r\nLocation: " + target
                        + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(head.getBytes("UTF-8"));
                out.flush();
            } else if (path.startsWith("/cast-relay")) {
                String u = null;
                int qi = path.indexOf("?u=");
                if (qi >= 0) {
                    try {
                        u = java.net.URLDecoder.decode(
                                path.substring(qi + 3).split("&")[0], "UTF-8");
                    } catch (Throwable ignored) {}
                }
                if (u == null || !(u.startsWith("http://") || u.startsWith("https://"))) {
                    writeHttp(out, 404, "text/plain", "bad relay");
                    return;
                }
                SpiderLog.log("dlna-cast-relay-fix1 segment relay "
                        + hostPath(u) + " range=" + reqRange);
                relayStream(out, u, reqRange, reqUa, ip, port);
            } else {
                writeHttp(out, 404, "text/plain", "not found");
            }
        } catch (Throwable e) {
            SpiderLog.log("dlna-push-series-fix1 serve fail " + e);
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    }


    // ---------- dlna-cast-relay-fix1 本地代理中转 ----------
    // hgtv.py proxy (9980) and duoju backend (2593) listen on
    // 127.0.0.1 only: the box cannot connect even after host
    // rewrite to the phone LAN IP (timeout, log-proven). The
    // cast server therefore pulls the loopback proxy itself
    // and streams it to the box, forwarding Range for seek.
    // Remote CDN urls keep the plain 302 path.

    private static boolean isLocalUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        return lower.startsWith("http://127.0.0.1")
                || lower.startsWith("https://127.0.0.1")
                || lower.startsWith("http://localhost")
                || lower.startsWith("https://localhost")
                || lower.startsWith("http://0.0.0.0");
    }

    // dlna-cast-relay-fix1: single-episode DLNA cast of a
    // loopback proxy url goes through the same relay.
    private static String castUrlFor(String url) {
        if (!isLocalUrl(url)) return rewriteLocalUrl(url);
        try {
            int port = ensureSeriesServer();
            String ip = lanIp();
            if (ip == null) return rewriteLocalUrl(url);
            String relay = "http://" + ip + ":" + port + "/cast-relay?u="
                    + java.net.URLEncoder.encode(url, "UTF-8");
            SpiderLog.log("dlna-cast-relay-fix1 single cast relay "
                    + hostPath(url) + " -> " + hostPath(relay));
            return relay;
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-relay-fix1 relay url fail " + e);
            return rewriteLocalUrl(url);
        }
    }

    private static void relayStream(OutputStream out, String target,
                                    String range, String ua,
                                    String ip, int port) throws Exception {
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = (HttpURLConnection) new URL(target).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        if (range != null && range.length() > 0) {
            c.setRequestProperty("Range", range);
        }
        if (ua != null && ua.length() > 0) c.setRequestProperty("User-Agent", ua);
        int code = c.getResponseCode();
        String type = c.getContentType();
        long len = c.getContentLengthLong();
        String crange = c.getHeaderField("Content-Range");
        SpiderLog.log("dlna-cast-relay-fix1 upstream code=" + code
                + " type=" + type + " len=" + len + " range=" + crange
                + " url=" + hostPath(target));
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) {
            writeHttp(out, 502, "text/plain", "relay empty");
            c.disconnect();
            return;
        }
        boolean playlist = (type != null
                && type.toLowerCase(Locale.US).contains("mpegurl"))
                || target.toLowerCase(Locale.US).contains(".m3u8");
        if (playlist && code < 400) {
            // Rewrite segment lines back through this relay so
            // loopback/relative segments stay reachable.
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            c.disconnect();
            String text = new String(bos.toByteArray(), "UTF-8");
            StringBuilder sb = new StringBuilder();
            for (String ln : text.split("\n")) {
                String t = ln.trim();
                if (t.length() == 0 || t.startsWith("#")) {
                    sb.append(ln).append("\n");
                    continue;
                }
                try {
                    String abs = new URL(new URL(target), t).toString();
                    if (isLocalUrl(abs)) {
                        sb.append("http://").append(ip).append(":").append(port)
                                .append("/cast-relay?u=")
                                .append(java.net.URLEncoder.encode(abs, "UTF-8"))
                                .append("\n");
                    } else {
                        sb.append(abs).append("\n");
                    }
                } catch (Throwable e) {
                    sb.append(ln).append("\n");
                }
            }
            byte[] body = sb.toString().getBytes("UTF-8");
            String head = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/vnd.apple.mpegurl\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes("UTF-8"));
            out.write(body);
            out.flush();
            SpiderLog.log("dlna-cast-relay-fix1 playlist relayed bytes="
                    + body.length + " ms=" + (System.currentTimeMillis() - t0));
            return;
        }
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(code).append(" OK\r\n");
        if (type != null) head.append("Content-Type: ").append(type).append("\r\n");
        if (len >= 0) head.append("Content-Length: ").append(len).append("\r\n");
        if (crange != null) head.append("Content-Range: ").append(crange).append("\r\n");
        head.append("Accept-Ranges: bytes\r\nConnection: close\r\n\r\n");
        out.write(head.toString().getBytes("UTF-8"));
        byte[] buf = new byte[65536];
        long total = 0;
        boolean first = true;
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                if (first) {
                    first = false;
                    SpiderLog.log("dlna-cast-relay-fix1 firstByte ms="
                            + (System.currentTimeMillis() - t0)
                            + " url=" + hostPath(target));
                }
                out.write(buf, 0, n);
                total += n;
            }
            out.flush();
        } catch (Throwable e) {
            SpiderLog.log("dlna-cast-relay-fix1 stream cut total=" + total
                    + " err=" + e);
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
            c.disconnect();
        }
        SpiderLog.log("dlna-cast-relay-fix1 done total=" + total
                + " ms=" + (System.currentTimeMillis() - t0));
    }

    private static String jsonStr(String v) {
        if (v == null) return "\"\"";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('"').toString();
    }

    private static void writeHttp(OutputStream out, int code, String type, String body)
            throws Exception {
        byte[] b = body.getBytes("UTF-8");
        String head = "HTTP/1.1 " + code + " OK\r\nContent-Type: " + type
                + "\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(b);
        out.flush();
    }

    private static void pushSeries(final Activity act, final Device device,
                                   final String title, final Series series,
                                   final Listener listener) {
        Toast.makeText(act, "正在整剧推送到 " + device.name + "…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                String detail = "";
                try {
                    seriesRef = series;
                    seriesTitle = title == null ? "" : title;
                    int port = ensureSeriesServer();
                    String ip = lanIp();
                    // dlna-cast-detail-fix1: FongMi native cast.
                    // Box loads our config, opens history detail
                    // page (poster/intro/flag/episodes), not a
                    // txt playlist in the player.
                    String configUrl = "http://" + ip + ":" + port + "/cast-config.json";
                    String deviceJson = "{}";
                    try {
                        HttpURLConnection dc = (HttpURLConnection) new URL(
                                "http://" + device.host + ":9978/device").openConnection();
                        dc.setConnectTimeout(3000);
                        dc.setReadTimeout(3000);
                        java.io.BufferedReader dr = new java.io.BufferedReader(
                                new java.io.InputStreamReader(dc.getInputStream(), "UTF-8"));
                        StringBuilder db = new StringBuilder();
                        String dl;
                        while ((dl = dr.readLine()) != null) db.append(dl);
                        deviceJson = db.toString();
                        dc.disconnect();
                    } catch (Throwable ignored) {}
                    int cur = Math.max(0, Math.min(series.currentIndex(),
                            series.episodes().size() - 1));
                    String curName = series.episodes().get(cur)[0];
                    String flag = series.flagName() == null || series.flagName().length() == 0
                            ? "lzweb" : series.flagName();
                    String configJson = "{\"type\":0,\"url\":" + jsonStr(configUrl)
                            + ",\"name\":\"lzweb投送\"}";
                    String historyJson = "{\"key\":\"lzwcast@@@1@@@0\""
                            + ",\"vodName\":" + jsonStr(seriesTitle)
                            + ",\"vodPic\":" + jsonStr(series.pic())
                            + ",\"vodFlag\":" + jsonStr(flag)
                            + ",\"vodRemarks\":" + jsonStr(curName == null ? "" : curName)
                            + ",\"episodeUrl\":" + jsonStr("http://" + ip + ":" + port
                                    + "/cast-ep/" + cur + ".m3u8")
                            + ",\"position\":0}";
                    String body = "do=cast&config="
                            + java.net.URLEncoder.encode(configJson, "UTF-8")
                            + "&device=" + java.net.URLEncoder.encode(deviceJson, "UTF-8")
                            + "&history=" + java.net.URLEncoder.encode(historyJson, "UTF-8");
                    String listUrl = configUrl;
                    HttpURLConnection c = (HttpURLConnection) new URL(
                            "http://" + device.host + ":9978/action").openConnection();
                    c.setConnectTimeout(3000);
                    c.setReadTimeout(5000);
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type",
                            "application/x-www-form-urlencoded");
                    OutputStream os = c.getOutputStream();
                    os.write(body.getBytes("UTF-8"));
                    os.flush();
                    int code = c.getResponseCode();
                    detail = "http=" + code + " list=" + listUrl
                            + " eps=" + series.episodes().size();
                    ok = code >= 200 && code < 400;
                    c.disconnect();
                } catch (Throwable e) {
                    detail = String.valueOf(e);
                }
                final boolean success = ok;
                SpiderLog.log("dlna-cast-detail-fix1 pushSeries device=["
                        + device.name + "] ok=" + success + " " + detail);
                act.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (success) {
                            if (listener != null) listener.onCastingStarted();
                            Toast.makeText(act, "整剧已推到 " + device.name
                                    + "，在盒子内选集播放", Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(act, "整剧推送失败，可改投当前集",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "dlna-push-series").start();
    }
}
