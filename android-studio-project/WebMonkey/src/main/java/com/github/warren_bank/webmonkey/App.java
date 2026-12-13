package com.github.warren_bank.webmonkey;

import com.github.catvod.Runtime;
import com.github.warren_bank.webmonkey.extras.TLSSocketFactory;
import com.github.warren_bank.webmonkey.spider.CrashHandler;
import com.github.warren_bank.webmonkey.spider.Fuchuang;
import com.github.warren_bank.webmonkey.spider.MusicBridgeServer;
import com.github.warren_bank.webmonkey.spider.MusicUiManager;
import com.github.warren_bank.webmonkey.spider.SpiderDialogBridge;
import com.github.warren_bank.webmonkey.spider.SpiderPython;
import com.github.warren_bank.webmonkey.spider.SpiderRuntime;
import com.github.warren_bank.webmonkey.spider.WmFcHost;

import at.pardus.android.webview.gm.util.CacheFileHelper;

import android.app.Activity;
import android.app.Application;
import android.database.CursorWindow;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebView;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.lang.reflect.Field;
import javax.net.ssl.HttpsURLConnection;

public class App extends Application {
  @Override
  public void onCreate() {
    super.onCreate();

    // browser-render-fix9: 定量证据排除内存压力（avail 2.6-3.0GB/
    // total 7.6GB、lowMemory=false、importance=100、pss 213MB），
    // TG 数据已清 cookieNames=0 仍约 13-26 秒回收，abc 与 TG
    // 同秒 gone 证明共享渲染进程。嫌疑转到旧 WebView profile
    // 本体损坏（手机重启后出现）。换干净 data directory suffix，
    // 必须在本进程任何 WebView 创建前调用，故放 App.onCreate
    // 最前。代价：所有站点登录态在旧 profile，需重新登录；
    // 书签/历史/插件是应用侧存储，不受影响。manifest 无
    // android:process，单应用进程，suffix 全局一份即可；
    // 渲染进程是 Chromium 沙箱子进程（multiprocess 默认开）。
    try {
      WebView.setDataDirectorySuffix("lzweb2");
      SpiderLog.logSync("browser-render-fix9 profile=lzweb2"
          + " suffixSet=true");
    } catch (Throwable e) {
      SpiderLog.logSync("browser-render-fix9 profile=lzweb2"
          + " suffixSet=false err=" + e);
    }

    if (
      (Build.VERSION.SDK_INT >= 16) &&
      (Build.VERSION.SDK_INT <  20)
    ) {
      try {
        TLSSocketFactory socketFactory = new TLSSocketFactory();

        HttpsURLConnection.setDefaultSSLSocketFactory(socketFactory);
      }
      catch(Exception e) {}
    }

    try {
      Field field = CursorWindow.class.getDeclaredField("sCursorWindowSize");
      field.setAccessible(true);
      field.set(null, 250 * 1024 * 1024); //250MB
    }
    catch(Exception e) {}

    CacheFileHelper.deleteAll(this);

    // 先装崩溃记录器：jar 里抛 Error 也能把堆栈留进 Download/crash.txt
    CrashHandler.install(this);

    // 第 6 期 fix4：先在主线程把 Chaquopy Python 运行时启动起来，再起 spider 验证。
    // jar 里的 PyExternalSpider.ensureRuntime 开头就是 Python.isStarted() 检查，
    // 已启动就跳过它那段坏掉的反射（它找不存在的 com.chaquo.python.PythonPlatform 类）；
    // 没预启动的话，PY 源 init 直接报 "初始化失败: ClassNotFoundException: com.chaquo.python.PythonPlatform"。
    // 顺序不能换：SpiderPython.start 必须在 SpiderRuntime.init 之前。
    SpiderPython.start(this);

    // 第 6 期 fix7：JsServer 不再在这里起——App.onCreate 时 jar 还没加载，
    // 宿主 Class.forName 也永远看不到 jar 里的类（fix6 日志就是这么失败的）。
    // 改成 SiteApi.getSpider 里 jarLoader.load() 成功之后立刻起
    // （走 jar 自己的 DexClassLoader，见 SpiderJsServer）。
    // fix63：上面那条只针对 jar 里的 JsServer。固化进 App 的 WmJsServer /
    // WmServerManager（18080/18088/8083）不需要任何 jar，可以直接在这里起，
    // 后台线程、只起一次（WmServerManager 里 SERVICE_BOOTED 守卫）。
    // 注意：如果 git diff 显示 App.java 只有下面这 ~10 行新增就正常；
    // 如果还有别的改动，不要提交（这个文件上次改动是 fix25/fix51，别带上旧基线差）。
    final Application appSelf = this;
    new Thread(new Runnable() {
      @Override
      public void run() {
        try {
          com.github.warren_bank.webmonkey.spider.WmServerManager.start(appSelf);
        } catch (Throwable e) {
          android.util.Log.w("App", "WmServerManager start failed", e);
        }
      }
    }, "wm-servers").start();

    // 第 1 期：spider 运行时初始化（只一次，后台线程做验证，见 SpiderRuntime）
    Runtime.init(this);
    // 第 11 期 fix25-dialog：对话框桥接跟踪前台 Activity（只注册一次，
    // 供 SpiderDialogBridge.show() 弹 AlertDialog 用）。
    SpiderDialogBridge.install(this);
    // fix73：MusicBridgeServer.init/start 从来没人调过——fix51 只在
    // MusicBridgeServer 注释里写了“App.onCreate 里调 init()”，App.java
    // 里实际没有这行，sMusicUiManager 一直是 null，8084 的桥也没起来。
    // 所以 ⚙→进入音乐播放器永远报“MusicUiManager not initialized”
    // （2026-12-04 08:41:53 日志）。构造只存 Context、不弹框，
    // open() 用前台 Activity，放 install 之后是安全的。
    MusicBridgeServer.init(new MusicUiManager(this));
    MusicBridgeServer.start();
    SpiderRuntime.init(this);

    // 2026-12-05 恢复补丁已撤：PlayerView 改成懒建后 onCreate 不再卡住，
    // mpv/Media3 都能进播放页了，不用再启动时强制回 Media3，引擎恢复
    // 用户自己选（播放页顶栏按钮切换）。

    // 浮窗搜索（移植自 sojar 的 Fuchuang）：可拖动的浮球，点开三页
    // （源内搜索/数据爬取/搜索爬取），搜当前源、换源、点结果进详情，
    // 爬取生成 .m3u 文本文件。宿主是 WmFcHost（调 SiteApi）。
    // 挂法用 Fuchuang 自带的：有悬浮窗权限走系统悬浮窗，否则挂当前
    // Activity 的 DecorView，不用新增 manifest 权限。
    try {
      Fuchuang.init(this);
      Fuchuang.attach(new WmFcHost(this));
      registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
        @Override
        public void onActivityResumed(Activity activity) {
          try {
            Fuchuang.onActivityResumed(activity);
          } catch (Throwable ignored) {
          }
        }

        @Override
        public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        }

        @Override
        public void onActivityStarted(Activity activity) {
        }

        @Override
        public void onActivityPaused(Activity activity) {
        }

        @Override
        public void onActivityStopped(Activity activity) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
        }
      });
    } catch (Throwable ignored) {
    }

  }
}
