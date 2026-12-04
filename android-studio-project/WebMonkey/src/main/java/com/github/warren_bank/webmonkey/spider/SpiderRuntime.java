package com.github.warren_bank.webmonkey.spider;

import android.app.Application;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SpiderRuntime：第 1 期初始化入口，App.onCreate 里调一次。
 *
 * 只做一件事（后台线程做，绝不在主线程调 spider）：读
 * assets/spider-config.json，建好共用的 SiteApi（SpiderBridge /
 * SpiderHelper 优先用这份，等不上才自己建）。
 *
 * 注意：故意不调 jar 的 Init.init（它会拉起 jar 自带的 8082/8083/
 * 18080/18088 服务）。宿主走 SiteApi 直接调 Spider 接口，两套入口
 * 不能并行；如需调试 jar 自带服务，显式调 JarLoader.initJarServers()。
 *
 * 2026-12-05：删掉了第 1 期的 jar 验证（tryJar，查 sojar.jar 里
 * CntvSpider 的 homeContent）——sojar.jar 早就不用了，本地 py/js
 * 直接走 App 自带的 WmPySpider/WmJsSpider，线路走自己的 jar；
 * 每次启动还打 "verify jar not found: .../sojar.jar" 纯属噪音。
 * 这里只留建 SiteApi，jar 有问题时各源头自己报错。
 */
public class SpiderRuntime {

    private static final String TAG = SpiderRuntime.class.getSimpleName();

    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static volatile SiteApi api;

    public static void init(final Application app) {
        if (!started.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                verify(app);
            }
        }, "spider-init").start();
    }

    public static SiteApi getApi() {
        return api;
    }

    private static void verify(Application app) {
        SpiderLog.init(app);
        SpiderLog.log("verify start");
        try {
            SpiderConfig config = SpiderConfig.load(app, "spider-config.json");
            api = new SiteApi(app, config);
            SpiderLog.log("verify SiteApi created sites=" + config.getSites().size());
        } catch (Throwable e) {
            Log.e(TAG, "spider init failed", e);
            SpiderLog.log("verify fail: " + e);
        }
    }
}
