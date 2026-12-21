package com.github.warren_bank.webmonkey.spider;

import java.util.ArrayList;

/** parcel-fix1: 大分集/线路数据不进 Intent（TransactionTooLargeException，
 * Binder 事务上限约 1MB，文件播放大合集 detail 可达数百 KB、集名又长，
 * eps+sources 重复序列化直接超限崩溃）。改静态内存 holder 交接：
 * 发送方 set() 拿 token 只把 token 放 Intent，播放页 take(token) 取走并清空。
 * 进程被杀重建时 holder 为空，播放页回落到 Intent 里的 epUrl 单集播放。 */
public final class PlayerPayloadHolder {

    public static final class Payload {
        public final ArrayList<SpiderHelper.Episode> eps;
        public final ArrayList<SpiderHelper.Source> sources;
        Payload(ArrayList<SpiderHelper.Episode> eps,
                ArrayList<SpiderHelper.Source> sources) {
            this.eps = eps;
            this.sources = sources;
        }
    }

    private static volatile Payload pending;
    private static volatile long pendingToken;
    private static long nextToken = 1;

    private PlayerPayloadHolder() {}

    public static synchronized long set(ArrayList<SpiderHelper.Episode> eps,
                                        ArrayList<SpiderHelper.Source> sources) {
        pending = new Payload(eps, sources);
        pendingToken = nextToken++;
        long bytes = 0;
        int epCount = 0;
        if (eps != null) {
            epCount = eps.size();
            for (SpiderHelper.Episode e : eps) {
                if (e != null) bytes += len(e.name) + len(e.url);
            }
        }
        int srcCount = 0;
        if (sources != null) {
            srcCount = sources.size();
            for (SpiderHelper.Source s : sources) {
                if (s == null) continue;
                bytes += len(s.from);
                if (s.eps != null) {
                    for (SpiderHelper.Episode e : s.eps) {
                        if (e != null) bytes += len(e.name) + len(e.url);
                    }
                }
            }
        }
        SpiderLog.log("parcel-fix1 payload set token=" + pendingToken
                + " eps=" + epCount + " sources=" + srcCount
                + " approxChars=" + bytes);
        return pendingToken;
    }

    /** 取走并清空；token 对不上（旧 Intent 重建/进程重启）返回 null。 */
    public static synchronized Payload take(long token) {
        if (token == 0 || token != pendingToken || pending == null) {
            SpiderLog.log("parcel-fix1 payload miss token=" + token);
            return null;
        }
        Payload p = pending;
        pending = null;
        pendingToken = 0;
        SpiderLog.log("parcel-fix1 payload taken eps="
                + (p.eps == null ? 0 : p.eps.size())
                + " sources=" + (p.sources == null ? 0 : p.sources.size()));
        return p;
    }

    private static int len(String s) { return s == null ? 0 : s.length(); }
}
