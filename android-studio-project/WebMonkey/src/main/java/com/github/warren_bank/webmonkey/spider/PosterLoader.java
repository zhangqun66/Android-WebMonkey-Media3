package com.github.warren_bank.webmonkey.spider;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PosterLoader：最小版异步海报加载器（不引第三方图片库，项目不让加依赖）。
 *
 * - 4 线程池下载，不堵主线程；
 * - 内存 LRU 缓存（最大内存的 1/8），滑回来不用重新下；
 * - 按目标宽度 360px 降采样解码，省内存；
 * - ImageView 打上 url 当 tag，加载完先对 tag，GridView 复用时不会串图；
 * - 不发 Referer（和 WebView 版 referrerpolicy="no-referrer" 一致）；
 *   但 404 时会带同源 Referer 再试一次（部分图床防盗链，没 Referer 回 404）。
 */
public class PosterLoader {

    private static final String TAG = PosterLoader.class.getSimpleName();
    private static final int THREADS = 4;
    private static final int TARGET_WIDTH = 360;

    private static ExecutorService pool;
    private static LruCache<String, Bitmap> cache;

    private static synchronized ExecutorService getPool() {
        if (pool == null || pool.isShutdown()) {
            pool = Executors.newFixedThreadPool(THREADS);
        }
        return pool;
    }

    private static synchronized LruCache<String, Bitmap> getCache() {
        if (cache == null) {
            int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
            final int sizeKb = Math.max(4096, maxKb / 8);
            cache = new LruCache<String, Bitmap>(sizeKb) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount() / 1024;
                }
            };
        }
        return cache;
    }

    /** 异步加载海报进 ImageView；没图（url 为空）就保持隐藏，露出后面的首字占位。 */
    public static void loadInto(final ImageView view, final String url) {
        if (view == null) return;
        if (url == null || url.length() == 0) {
            view.setVisibility(ImageView.INVISIBLE);
            return;
        }
        Bitmap hit = getCache().get(url);
        if (hit != null && !hit.isRecycled()) {
            view.setImageBitmap(hit);
            view.setVisibility(ImageView.VISIBLE);
            return;
        }
        view.setTag(url);
        view.setVisibility(ImageView.INVISIBLE);
        getPool().execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = download(url);
                if (bmp == null) return;
                getCache().put(url, bmp);
                view.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!url.equals(view.getTag())) return; // 已复用给别的图，不画
                        view.setImageBitmap(bmp);
                        view.setVisibility(ImageView.VISIBLE);
                    }
                });
            }
        });
    }

    /** loadBitmap 的回调：bmp 可能为 null（下载/解码失败）。 */
    public interface BitmapCallback {
        void onBitmap(Bitmap bmp);
    }

    /**
     * 只要 Bitmap 本身（详情页模糊背景 + 主色计算用）：命中缓存就在调用
     * 线程直接回调，未命中在下载线程池里回调。调用方自己切主线程碰 View。
     */
    public static void loadBitmap(final String url, final BitmapCallback cb) {
        loadBitmap(url, TARGET_WIDTH, cb);
    }

    /**
     * 指定降采样目标宽度的版本（TMDB 高清剧照背景用，360px 拉满屏会糊，
     * 传 1080）。缓存键带宽度后缀，跟小图版互不串。
     */
    public static void loadBitmap(final String url, final int targetWidth,
                                  final BitmapCallback cb) {
        if (cb == null) return;
        if (url == null || url.length() == 0) {
            cb.onBitmap(null);
            return;
        }
        final String cacheKey = targetWidth == TARGET_WIDTH
                ? url : url + "@" + targetWidth;
        Bitmap hit = getCache().get(cacheKey);
        if (hit != null && !hit.isRecycled()) {
            cb.onBitmap(hit);
            return;
        }
        getPool().execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bmp = download(url, targetWidth);
                if (bmp != null) getCache().put(cacheKey, bmp);
                cb.onBitmap(bmp);
            }
        });
    }

    private static Bitmap download(String urlStr) {
        return download(urlStr, TARGET_WIDTH);
    }

    // 海报地址可带 @Header=Value 后缀（@Referer=、@User-Agent= 等，
    // 可多个连写）。不拆开整串当 URL 请求必 404（瓜子源实测）。
    private static final String[] HEADER_SUFFIXES = {
            "Referer", "User-Agent", "Cookie", "Origin", "Accept",
            "Authorization", "Host", "X-Requested-With"};

    private static Bitmap download(String urlStr, int targetWidth) {
        if (urlStr != null) {
            int firstAt = -1;
            for (String h : HEADER_SUFFIXES) {
                int at = urlStr.indexOf("@" + h + "=");
                if (at > 0 && (firstAt < 0 || at < firstAt)) firstAt = at;
            }
            if (firstAt > 0) {
                String realUrl = urlStr.substring(0, firstAt);
                java.util.Map<String, String> headers =
                        new java.util.LinkedHashMap<String, String>();
                String rest = urlStr.substring(firstAt + 1);
                while (rest.length() > 0) {
                    int eq = rest.indexOf('=');
                    if (eq <= 0) break;
                    String name = rest.substring(0, eq);
                    String value = rest.substring(eq + 1);
                    int nextAt = -1;
                    for (String h : HEADER_SUFFIXES) {
                        int at = value.indexOf("@" + h + "=");
                        if (at >= 0 && (nextAt < 0 || at < nextAt)) nextAt = at;
                    }
                    if (nextAt >= 0) {
                        headers.put(name, value.substring(0, nextAt));
                        rest = value.substring(nextAt + 1);
                    } else {
                        headers.put(name, value);
                        rest = "";
                    }
                }
                return downloadOnce(realUrl, headers, targetWidth);
            }
        }
        // 先按原来方式下一遍（不带 Referer）；很多源的图这样就能下。
        Bitmap bmp = downloadOnce(urlStr, null, targetWidth);
        if (bmp != null) return bmp;
        // 404 再试一次，带上同源 Referer：部分图床做防盗链，没 Referer
        // 直接回 404（不是图真的没了）。Referer 用图自己的源站，最通用。
        try {
            URL u = new URL(urlStr);
            java.util.Map<String, String> headers =
                    new java.util.LinkedHashMap<String, String>();
            headers.put("Referer", u.getProtocol() + "://" + u.getHost() + "/");
            return downloadOnce(urlStr, headers, targetWidth);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap downloadOnce(String urlStr,
            java.util.Map<String, String> headers, int targetWidth) {
        HttpURLConnection conn = null;
        InputStream is = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36");
            if (headers != null) {
                for (java.util.Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            conn.connect();
            int code = conn.getResponseCode();
            if (code / 100 != 2) {
                // 失败要写进 spider-debug.txt。404 时记完整 URL，方便拿去
                // curl 测到底是图死了还是防盗链（只记域名不够用）。
                SpiderLog.log("poster fail http=" + code
                        + (headers != null ? " headers=1" : "") + " url=" + urlStr);
                return null;
            }
            // 一次读完，再从字节数组里解两次（先量尺寸降采样，再真解码），只连一次网
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            is = conn.getInputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            byte[] data = out.toByteArray();
            if (data.length == 0) {
                SpiderLog.log("poster fail empty url=" + urlStr);
                return null;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            int sample = 1;
            while (bounds.outWidth / sample > targetWidth) sample *= 2;
            opts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (bmp == null) {
                // 下到了但解不出来（不是图片、格式不支持、数据坏了）。
                SpiderLog.log("poster fail decode null bytes=" + data.length
                        + " url=" + urlStr);
            }
            return bmp;
        } catch (Throwable e) {
            Log.w(TAG, "poster download failed: " + urlStr + " " + e.getMessage());
            // 同样写进 spider-debug.txt，手机上才能看到（证书、超时、DNS 都在这里）。
            SpiderLog.log("poster fail " + e.getClass().getSimpleName()
                    + " " + e.getMessage() + " url=" + urlStr);
            return null;
        } finally {
            try { if (is != null) is.close(); } catch (Exception ignored) { }
            if (conn != null) conn.disconnect();
        }
    }
}
