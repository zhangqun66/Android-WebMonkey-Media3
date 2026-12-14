package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * storage-audit-fix1: lzweb 数据 4.41GB（应用 90MB、缓存 784KB）审计+上限。
 *
 * 查清的内部写入分布（代码核对）：
 * - 缓存目录几乎空：分集预取 episode-prefetch 有 100MB 上限、启动 CacheFileHelper
 *   清缓存，所以大头不在 getCacheDir。
 * - TG relay 会话缓存是内存 64MB/会话，不落盘。
 * - 下载走系统 DownloadManager 到公共 Download，不占应用数据。
 * - 数据目录大头嫌疑：app_webview（TG 等站点的 IndexedDB/Service Worker
 *   CacheStorage 媒体缓存）、files/sensevoice 模型约 237MB、Chaquopy Python
 *   解包、spider-jars/dex、reading 缓存、mpv.log。
 *
 * 本类启动后台线程：先记各目录实际大小（内容证据，不靠猜），再只清可丢弃
 * 缓存并设上限。绝不动：Cookies/IndexedDB/Local Storage（登录）、书签历史
 * （shared_prefs/databases）、源与 jar 本体、阅读书架与本地书、模型。
 */
public final class StorageAudit {

    private static final String TAG = "storage-audit-fix1";
    private static final String TAG2 = "storage-swcap-fix2";
    private static volatile boolean started = false;
    private static volatile long lastSwTrimMs = 0;

    // 可丢弃缓存上限（字节）
    private static final long CAP_WEBVIEW_CACHE = 300L * 1024 * 1024;
    // browser-tg-sw-disable-fix25: SW disabled, cache cap zero.
    private static final long CAP_SW_CACHE = 0L;
    private static final long CAP_JS_CACHE = 50L * 1024 * 1024;
    private static final long CAP_SANDBOX_CACHE = 100L * 1024 * 1024;
    private static final long CAP_LOG_FILE = 5L * 1024 * 1024;

    private StorageAudit() {}

    public static void runAsync(final Context ctx) {
        if (ctx == null || started) return;
        started = true;
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    auditAndTrim(app);
                } catch (Throwable e) {
                    SpiderLog.log(TAG + " failed " + e);
                }
            }
        }, "storage-audit").start();
    }

    /**
     * storage-swcap-fix2: TG Service Worker CacheStorage 实测 4001MB，
     * fix1 清到 500MB 上限释放 3501MB 仍回收。现上限降 100MB，
     * 启动审计已按新上限清；进 TG 时再后台清一次（10 分钟节流，
     * 防回收重载反复触发）。只删 CacheStorage 最旧文件，绝不动
     * Cookies/IndexedDB/Local Storage（登录态）。
     */
    public static void trimSwCacheAsync(Context ctx, final String where) {
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        if (now - lastSwTrimMs < 10L * 60 * 1000) return;
        lastSwTrimMs = now;
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File files = app.getFilesDir();
                    File data = files == null ? null : files.getParentFile();
                    if (data == null) return;
                    File sw = new File(data,
                            "app_webview/Default/Service Worker/CacheStorage");
                    long before = sizeOf(sw);
                    SpiderLog.log(TAG2 + " where=" + where
                            + " swMB=" + (before / 1048576) + " capMB=0");
                    trimToCap(sw, CAP_SW_CACHE, "sw-cachestorage");
                    SpiderLog.log(TAG2 + " done where=" + where
                            + " swMB=" + (sizeOf(sw) / 1048576));
                } catch (Throwable e) {
                    SpiderLog.log(TAG2 + " failed " + e);
                }
            }
        }, "storage-swcap").start();
    }

    private static void auditAndTrim(Context app) {
        File files = app.getFilesDir();
        File data = files == null ? null : files.getParentFile();
        if (data == null) return;

        // ---- 审计：数据目录一级 + 关键二级目录实际大小 ----
        long total = 0;
        File[] top = data.listFiles();
        if (top != null) {
            for (int i = 0; i < top.length; i++) {
                long s = sizeOf(top[i]);
                total += s;
                if (s >= 1024 * 1024) {
                    SpiderLog.log(TAG + " dir " + top[i].getName() + " MB=" + (s / 1048576));
                }
            }
        }
        SpiderLog.log(TAG + " dataTotal MB=" + (total / 1048576)
                + " cacheDir MB=" + (sizeOf(app.getCacheDir()) / 1048576));

        File webview = new File(data, "app_webview");
        logSubdirs(webview, "app_webview");
        logSubdirs(new File(webview, "Default"), "app_webview/Default");
        logSubdirs(files, "files");

        // ---- 清理上限：只删可丢弃缓存的最旧文件，登录/书签/历史/源不动 ----
        File def = new File(webview, "Default");
        trimToCap(new File(def, "Cache"), CAP_WEBVIEW_CACHE, "webview-cache");
        trimToCap(new File(def, "Code Cache"), CAP_WEBVIEW_CACHE, "webview-codecache");
        trimToCap(new File(def, "GPUCache"), CAP_WEBVIEW_CACHE, "webview-gpucache");
        // Service Worker CacheStorage 是站点离线/媒体缓存，不是登录态
        // （登录在 IndexedDB/Local Storage/Cookies，本类不碰）。
        trimToCap(new File(def, "Service Worker/CacheStorage"), CAP_SW_CACHE, "sw-cachestorage");
        trimToCap(new File(files, "reading/jscache"), CAP_JS_CACHE, "reading-jscache");
        trimToCap(new File(files, "sandbox_cache"), CAP_SANDBOX_CACHE, "sandbox-cache");
        trimToCap(new File(files, "bin_tmp"), CAP_SANDBOX_CACHE, "bin-tmp");
        File mpvLog = new File(files, "mpv.log");
        if (mpvLog.isFile() && mpvLog.length() > CAP_LOG_FILE) {
            boolean ok = mpvLog.delete();
            SpiderLog.log(TAG + " trim mpv.log deleted=" + ok);
        }
        SpiderLog.log(TAG + " done");
    }

    private static void logSubdirs(File parent, String label) {
        if (parent == null || !parent.isDirectory()) return;
        File[] kids = parent.listFiles();
        if (kids == null) return;
        List<File> dirs = new ArrayList<File>();
        for (int i = 0; i < kids.length; i++) {
            if (kids[i].isDirectory()) dirs.add(kids[i]);
        }
        Collections.sort(dirs, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long d = sizeOf(b) - sizeOf(a);
                return d > 0 ? 1 : (d < 0 ? -1 : 0);
            }
        });
        int n = Math.min(dirs.size(), 12);
        for (int i = 0; i < n; i++) {
            long s = sizeOf(dirs.get(i));
            if (s >= 1024 * 1024) {
                SpiderLog.log(TAG + " dir " + label + "/" + dirs.get(i).getName()
                        + " MB=" + (s / 1048576));
            }
        }
    }

    /** 超上限时按最后修改时间删最旧文件，直到降到上限内。 */
    private static void trimToCap(File dir, long cap, String label) {
        if (dir == null || !dir.isDirectory()) return;
        final List<File> all = new ArrayList<File>();
        collectFiles(dir, all);
        long total = 0;
        for (int i = 0; i < all.size(); i++) total += all.get(i).length();
        if (total <= cap) return;
        Collections.sort(all, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long d = a.lastModified() - b.lastModified();
                return d > 0 ? 1 : (d < 0 ? -1 : 0);
            }
        });
        long freed = 0;
        int deleted = 0;
        for (int i = 0; i < all.size() && total - freed > cap; i++) {
            long len = all.get(i).length();
            if (all.get(i).delete()) {
                freed += len;
                deleted++;
            }
        }
        SpiderLog.log(TAG + " trim " + label + " beforeMB=" + (total / 1048576)
                + " capMB=" + (cap / 1048576) + " freedMB=" + (freed / 1048576)
                + " files=" + deleted);
    }

    private static void collectFiles(File f, List<File> out) {
        if (f == null) return;
        if (f.isFile()) {
            out.add(f);
            return;
        }
        File[] kids = f.listFiles();
        if (kids == null) return;
        for (int i = 0; i < kids.length; i++) collectFiles(kids[i], out);
    }

    private static long sizeOf(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids == null) return 0;
        for (int i = 0; i < kids.length; i++) total += sizeOf(kids[i]);
        return total;
    }
}
