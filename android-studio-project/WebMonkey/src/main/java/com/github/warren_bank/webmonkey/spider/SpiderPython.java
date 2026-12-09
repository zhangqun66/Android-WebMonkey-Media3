package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SpiderPython：第 6 期 fix4，Python 运行时预启动。
 *
 * 背景（2026-11-29 21:54 日志铁证）：
 * jar 里的 PyExternalSpider.ensureRuntime 先调 Python.isStarted()，
 * 没启动才走它自己的启动流程，而启动流程里有一行
 *     Class.forName("com.chaquo.python.PythonPlatform")
 * 这个类在 Chaquopy 17.2.0 里根本不存在——它被改成了嵌套类
 * com.chaquo.python.Python$Platform，Python.start(Platform) 要的就是它，
 * AndroidPlatform 继承的就是 Python.Platform。
 * 所以 PY 源 init 直接报：
 *     初始化失败: ClassNotFoundException: com.chaquo.python.PythonPlatform
 *
 * 修法（不用重编 jar）：宿主在 App 启动时就把 Python 先启动起来。
 * jar 的 ensureRuntime 开头就是 isStarted() 检查，已启动就直接跳过
 * 那段坏掉的反射——老 jar 不用动，PY 源就能跑。
 *
 * 必须在主线程调（App.onCreate），且必须在 SpiderRuntime.init 之前调：
 * 顺序是 App.onCreate → SpiderPython.start(this) → SpiderRuntime.init(this)，
 * 这样第一个 PyExternalSpider.init 跑起来的时候 Python 已经就绪了。
 *
 * 启动失败也不抛异常、不让 App 崩：只记一行日志，PY 源到时还是报它
 * 原来的错，至少别的地方（央视、JS 演示）不受影响。
 * Chaquopy 的类由第 2 期加的 Gradle 插件提供，不用加新依赖。
 */
public class SpiderPython {

    private static final AtomicBoolean attempted = new AtomicBoolean(false);

    /** 在主线程调一次；重复调是空操作。 */
    public static void start(Context context) {
        if (!attempted.compareAndSet(false, true)) return;
        try {
            if (Python.isStarted()) {
                SpiderLog.log("native python prestart already");
                addSysPaths();
                installLogBridge();
                return;
            }
            if (context == null) {
                SpiderLog.log("native python prestart failed context is null");
                return;
            }
            Python.start(new AndroidPlatform(context.getApplicationContext()));
            SpiderLog.log("native python prestart started");
            addSysPaths();
            installLogBridge();
        } catch (Throwable e) {
            SpiderLog.log("native python prestart failed " + e);
        }
    }

    /**
     * 第 6 期 fix6 建、fix7 修：sys.path 兜底。
     * jar 里 PyExternalSpider 的加载器（LOADER_SOURCE）只把脚本自己所在的
     * 目录插到 sys.path 最前面，所以 /lz/py/sy/ 里的脚本 import 它同目录的
     * 兄弟模块能找到，但 import /lz/py/ 下的公共模块就找不到。
     * 这里把 /lz/py 和 /lz/py/sy 也插到最前面，盖住这层。
     *
     * fix7 修的是 fix6 的调用方式：之前是
     *     builtins.callAttr("exec", code)
     * exec 只给一个参数时，它用当前 Python 帧的 globals，而从 Java 调过来
     * 根本没有帧，直接报
     *     PyException: SystemError: frame does not exist
     * （2026-11-30 06:38 日志）。照 jar 的原样改：先拿 builtins.dict()
     * 建一个 globals 字典，再 exec(code, dict)——PyExternalSpider.loadModule
     * 里就是这么调的（pyCall(sBuiltins, "exec", LOADER_SOURCE, globals)）。
     * 失败只记一行日志，不影响已经启动的 Python。
     */
    private static void addSysPaths() {
        try {
            String code = "import sys\n"
                    + "for _d in ('/storage/emulated/0/lz/py', '/storage/emulated/0/lz/py/sy'):\n"
                    + "    if _d not in sys.path:\n"
                    + "        sys.path.insert(0, _d)\n";
            PyObject builtins = Python.getInstance().getModule("builtins");
            PyObject globals = builtins.callAttr("dict");
            builtins.callAttr("exec", code, globals);
            SpiderLog.log("native python sys.path added /lz/py /lz/py/sy");
        } catch (Throwable e) {
            SpiderLog.log("native python sys.path failed " + e);
        }
    }

    /**
     * py-log-fix1：Python stdout/stderr 转 SpiderLog。
     * base spider.log() 只是 print()，Chaquopy 的 print 只进 logcat，
     * 手机 Termux 读不到别的 App 的 logcat，py 源日志全丢、直链失败
     * 无从定位（华视影院 2026-12-09）。这里把 sys.stdout/sys.stderr
     * 换成行缓冲转发器：整行加 "py "/"py-err " 前缀进 spider-debug.txt，
     * 同时透传原流不破坏 logcat。单行截断 500 字、每分钟最多 300 行
     * 防刷屏。幂等：重复安装是空操作。失败只记一行，不影响 Python。
     */
    private static void installLogBridge() {
        try {
            String code = "import sys as _sys, time as _time\n"
                    + "if not getattr(_sys, '_wm_log_installed', False):\n"
                    + "    from java import jclass as _jclass\n"
                    + "    _SpiderLog = _jclass('com.github.warren_bank.webmonkey.spider.SpiderLog')\n"
                    + "    class _WmLogStream:\n"
                    + "        encoding = 'utf-8'\n"
                    + "        def __init__(self, orig, prefix):\n"
                    + "            self._orig = orig\n"
                    + "            self._prefix = prefix\n"
                    + "            self._buf = ''\n"
                    + "            self._win = 0\n"
                    + "            self._cnt = 0\n"
                    + "        def write(self, s):\n"
                    + "            try:\n"
                    + "                if self._orig is not None:\n"
                    + "                    self._orig.write(s)\n"
                    + "            except Exception:\n"
                    + "                pass\n"
                    + "            try:\n"
                    + "                self._buf += str(s)\n"
                    + "                while '\\n' in self._buf:\n"
                    + "                    _line, self._buf = self._buf.split('\\n', 1)\n"
                    + "                    _line = _line.rstrip('\\r')\n"
                    + "                    if not _line.strip():\n"
                    + "                        continue\n"
                    + "                    _now = int(_time.time()) // 60\n"
                    + "                    if _now != self._win:\n"
                    + "                        self._win = _now\n"
                    + "                        self._cnt = 0\n"
                    + "                    self._cnt += 1\n"
                    + "                    if self._cnt > 300:\n"
                    + "                        continue\n"
                    + "                    _SpiderLog.log(self._prefix + _line[:500])\n"
                    + "            except Exception:\n"
                    + "                pass\n"
                    + "            return len(s) if s else 0\n"
                    + "        def writelines(self, lines):\n"
                    + "            for _l in lines:\n"
                    + "                self.write(_l)\n"
                    + "        def flush(self):\n"
                    + "            try:\n"
                    + "                if self._orig is not None:\n"
                    + "                    self._orig.flush()\n"
                    + "            except Exception:\n"
                    + "                pass\n"
                    + "        def isatty(self):\n"
                    + "            return False\n"
                    + "    _sys.stdout = _WmLogStream(_sys.stdout, 'py ')\n"
                    + "    _sys.stderr = _WmLogStream(_sys.stderr, 'py-err ')\n"
                    + "    _sys._wm_log_installed = True\n";
            PyObject builtins = Python.getInstance().getModule("builtins");
            PyObject globals = builtins.callAttr("dict");
            builtins.callAttr("exec", code, globals);
            SpiderLog.log("py-log-fix1 stdout/stderr bridge installed");
        } catch (Throwable e) {
            SpiderLog.log("py-log-fix1 bridge failed " + e);
        }
    }
}
