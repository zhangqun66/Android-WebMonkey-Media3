package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import com.github.catvod.crawler.Spider;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class WmPySpider extends Spider {

    // py-proxy-fix6: stable per-instance id so device logs can prove
    // home/detail/playerContent/proxyLocal share one py object.
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_ID =
            new java.util.concurrent.atomic.AtomicInteger(1);
    private final int instanceId = NEXT_ID.getAndIncrement();

    // py-proxy-fix7: fix6 serialized every Python entry on one
    // instance lock; device log 2026-12-10 19:05 shows a 14s
    // playerContent network call holding it while playlist
    // proxyLocal queued behind and probe timed out. TVBox's py
    // loader takes no such lock: Chaquopy's GIL already makes
    // dict/session state ops atomic, and network waits release
    // the GIL so playlist/segment calls proceed in parallel
    // (proxy concurrency is capped host-side in
    // SpiderProxyServer). Long network calls must not hold a
    // host lock; duplicate signing is deduped in SiteApi instead.

    public int getInstanceId() {
        return instanceId;
    }

    private Object pyModule = null;
    // py-compat-fix2: dynamic py site key (absolute script path).
    // SiteApi sets it before init; without it base Spider.siteKey
    // stays empty and self.proxyUrl() builds siteKey= URLs that
    // the local proxy cannot route (huavod probe 500).
    private String siteKey = "";

    public void setSiteKey(String key) {
        siteKey = key == null ? "" : key;
        // host-compat-audit1: instance reuse may set the key after
        // init; push it into the live py object too (rebinds
        // self.local to this site in base Spider.__setattr__).
        if (pyModule != null && siteKey.length() > 0) injectSiteKey();
    }

    // host-compat-audit1: true when the last callPythonMethod raised
    // (vs legitimately returning empty), so searchContent only falls
    // back to the 2-arg form on a real TypeError, not on empty hits.
    private volatile boolean lastCallFailed = false;
    // py-proxy-fix10: cfg the py init() last received, kept so a
    // 403 from the proxy path can re-init once with the exact
    // same extend (dynamic py: the script path, cfgLen=42 for
    // yangshipin.py -- unchanged by host-compat-audit1) and retry.
    private volatile String lastInitCfg = null;
    private volatile long lastReinitMs = 0;
    private Object jsonModule = null; 

    private Class<?> pythonClass;
    private Object pythonInstance;
    private Method getModuleMethod;
    private Class<?> pyObjectClass;
    private Method callAttrMethod;
    private Method toStringMethod;
    private Method toJavaMethod;     // 用于将 Python 对象转为 Java 原生类型
    private Method asListMethod;     // 用于将 Python list 转为 Java List

    @Override
    public void init(Context context, String extend) {
        try { super.init(context, extend); } catch (Throwable e) {
            SpiderLog.log("host-compat-audit1 py super.init fail: " + e);
        }
        // host-compat-audit1: accept the jar PyExternalSpider ext
        // forms: plain script path, or JSON {"path":..., "extend":cfg}
        // where cfg (string/object/array) is what py init(cfg) gets.
        // Before this, a JSON ext was treated as a file path, the
        // file "did not exist" and every call silently returned "".
        String scriptPath = extend;
        String cfg = extend;
        if (extend != null && extend.trim().startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(extend);
                String path = obj.optString("path", "");
                if (path.length() > 0) {
                    scriptPath = path;
                    Object rawCfg = obj.opt("extend");
                    cfg = rawCfg == null || rawCfg == JSONObject.NULL ? ""
                            : String.valueOf(rawCfg);
                }
            } catch (Throwable e) {
                SpiderLog.log("host-compat-audit1 py ext json parse fail: " + e);
            }
        }
        if (scriptPath == null || scriptPath.isEmpty()) {
            scriptPath = "/storage/emulated/0/lz/py/sy/apple.py";
            cfg = scriptPath;
        }
        File scriptFile = new File(scriptPath);
        try {
            initPythonEnv(context);
            if (!scriptFile.isFile()) {
                SpiderLog.log("host-compat-audit1 py script missing: "
                        + scriptPath + " site=" + siteKey);
                return;
            }
            loadExternalScript(scriptPath);
            if (pyModule == null) {
                SpiderLog.log("host-compat-audit1 py module load failed: "
                        + scriptPath + " site=" + siteKey);
                return;
            }
            injectSiteKey();
            // host-compat-audit1: base _wm_site_key() falls back to
            // self.extend ending in .py; set it before init so a
            // spider that does not call super().init() still has it.
            try {
                safeCallAttr(pyModule, "__setattr__", "extend", cfg);
            } catch (Throwable e) {
                SpiderLog.log("host-compat-audit1 py extend inject fail: " + e);
            }
            injectProxyCapability();
            lastInitCfg = cfg;
            callPythonMethod("init", cfg);
            SpiderLog.log("host-compat-audit1 py init done site=" + siteKey
                    + " cfgLen=" + (cfg == null ? -1 : cfg.length())
                    + " failed=" + lastCallFailed);
        } catch (Throwable e) {
            SpiderLog.log("host-compat-audit1 py init fail site=" + siteKey
                    + " cause=" + causeText(e));
        }
    }

    private void initPythonEnv(Context context) throws Exception {
        pythonClass = Class.forName("com.chaquo.python.Python");
        
        Method isStartedMethod = pythonClass.getMethod("isStarted");
        boolean isStarted = (boolean) isStartedMethod.invoke(null);
        
        if (!isStarted) {
            Class<?> androidPlatformClass = Class.forName("com.chaquo.python.android.AndroidPlatform");
            Constructor<?> constructor = androidPlatformClass.getConstructor(Context.class);
            Object platform = constructor.newInstance(context);
            
            Class<?> pythonPlatformClass = Class.forName("com.chaquo.python.PythonPlatform");
            Method startMethod = pythonClass.getMethod("start", pythonPlatformClass);
            startMethod.invoke(null, platform);
        }

        Method getInstance = pythonClass.getMethod("getInstance");
        pythonInstance = getInstance.invoke(null);
        
        pyObjectClass = Class.forName("com.chaquo.python.PyObject");
        getModuleMethod = pythonClass.getMethod("getModule", String.class);
        callAttrMethod = pyObjectClass.getMethod("callAttr", String.class, Object[].class);
        toStringMethod = pyObjectClass.getMethod("toString");
        toJavaMethod = pyObjectClass.getMethod("toJava", Class.class);
        asListMethod = pyObjectClass.getMethod("asList");

        jsonModule = getModuleMethod.invoke(pythonInstance, "json");
    }

    private Object safeCallAttr(Object targetPyObj, String funcName, Object... args) throws Exception {
        if (targetPyObj == null) return null;
        Object[] finalArgs = (args == null) ? new Object[0] : args;
        return callAttrMethod.invoke(targetPyObj, new Object[]{ funcName, finalArgs });
    }

    private void loadExternalScript(String filePath) throws Exception {
        File file = new File(filePath);
        String dirPath = file.getParent(); 
        if (dirPath == null) dirPath = "";
        
        String escapedDirPath = dirPath.replace("\\", "\\\\").replace("'", "\\'");
        String escapedFilePath = filePath.replace("\\", "\\\\").replace("'", "\\'");

        Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
        Object globalsDict = safeCallAttr(builtins, "dict");
        
        String loaderScript = 
            "import sys\n" +
            "import os\n" +
            "import importlib.util\n" +
            "try:\n" +
            "    path_to_add = '" + escapedDirPath + "'\n" +
            "    if path_to_add not in sys.path:\n" +
            "        sys.path.append(path_to_add)\n" + 
            "    \n" +
            "    file_path = '" + escapedFilePath + "'\n" +
            // host-compat-audit1: unique module name per instance so
            // two sites running the same file (or a hash collision)
            // do not share module-level state through sys.modules.
            "    module_name = 'dynamic_spider_mod_" + Integer.toHexString(filePath.hashCode())
                    + "_" + instanceId + "'\n" +
            "    \n" +
            "    spec = importlib.util.spec_from_file_location(module_name, file_path)\n" +
            "    if spec and spec.loader:\n" +
            "        loaded_module = importlib.util.module_from_spec(spec)\n" +
            "        sys.modules[module_name] = loaded_module\n" +
            "        spec.loader.exec_module(loaded_module)\n" +
            "    else:\n" +
            "        loaded_module = None\n" +
            "except Exception as e:\n" +
            // host-compat-audit1: import errors were swallowed by
            // "except: pass"; surface the traceback and stash it
            // for the Java log line.
            "    import traceback\n" +
            "    traceback.print_exc()\n" +
            "    load_error = traceback.format_exc()\n";

        safeCallAttr(builtins, "exec", loaderScript, globalsDict);
        Object loadError = safeCallAttr(globalsDict, "get", "load_error");
        if (loadError != null) {
            String text = String.valueOf(loadError).replace('\n', ' ');
            if (text.length() > 800) text = text.substring(0, 800);
            SpiderLog.log("host-compat-audit1 py load error " + filePath
                    + " : " + text);
        }
        Object loadedModule = safeCallAttr(globalsDict, "get", "loaded_module");

        if (loadedModule == null) return;
        
        try {
            Object spiderClass = safeCallAttr(loadedModule, "__getattribute__", "Spider");
            if (spiderClass != null) {
                pyModule = safeCallAttr(spiderClass, "__call__");
            } else {
                pyModule = loadedModule;
            }
        } catch (Exception e) {
            pyModule = loadedModule;
        }
    }

    // py-compat-fix2: push the site key into the Python spider so
    // base proxyUrl()/getProxyUrl() emit a routable siteKey.
    private void injectSiteKey() {
        if (pyModule == null || siteKey.length() == 0) return;
        try {
            safeCallAttr(pyModule, "__setattr__", "siteKey", siteKey);
            SpiderLog.log("py-compat-fix2 siteKey injected " + siteKey);
        } catch (Throwable e) {
            SpiderLog.log("py-compat-fix2 siteKey inject fail: " + e);
        }
    }

    /**
     * 向 Python 注入 getProxyUrl 方法，激活 hongguo.py 中的原生代理分支
     */
    private void injectProxyCapability() {
        if (pyModule == null) return;
        try {
            // 获取 TVBox 壳环境提供的本地代理 URL（通常是 http://127.0.0.1:9978/proxy?do=py）
            String proxyUrl = "";
            try {
                Method getProxyMethod = getClass().getMethod("getProxyUrl");
                proxyUrl = (String) getProxyMethod.invoke(this);
            } catch (Throwable t) {
                proxyUrl = "";
            }
            // host-compat-audit1: fallback must use the port actually
            // bound (9978 may be held by TVBox, we may be on 9979)
            // and carry a routable siteKey; the old hardcoded
            // 9978/no-siteKey URL could never be routed back here.
            proxyUrl = rewriteProxyPort(proxyUrl);
            if (proxyUrl == null || proxyUrl.isEmpty()
                    || proxyUrl.indexOf("siteKey=") < 0) {
                int port = SpiderProxyServer.getPort();
                if (port <= 0) port = 9978;
                String key = siteKey;
                try {
                    key = java.net.URLEncoder.encode(siteKey, "UTF-8");
                } catch (Throwable ignored) {
                }
                proxyUrl = "http://127.0.0.1:" + port
                        + "/proxy?do=py&siteKey=" + key;
            }
            if (!proxyUrl.isEmpty()) {
                Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
                String escaped = proxyUrl.replace("\\", "\\\\")
                        .replace("'", "\\'");
                String injectCode = "def _get_proxy(): return '" + escaped + "'\n" +
                                    "setattr(target, 'getProxyUrl', _get_proxy)";
                Object localDict = safeCallAttr(builtins, "dict");
                safeCallAttr(localDict, "__setitem__", "target", pyModule);
                safeCallAttr(builtins, "exec", injectCode, localDict);
            }
        } catch (Throwable e) {
            SpiderLog.log("host-compat-audit1 py proxy inject fail: " + e);
        }
    }

    private String callPythonMethod(String funcName, Object... args) {
        lastCallFailed = false;
        if (pyModule == null) {
            lastCallFailed = true;
            SpiderLog.log("py-return-fix1 " + funcName + " pyModule null");
            return "";
        }
        try {
            Object resultObj = safeCallAttr(pyModule, funcName, args);
            if (resultObj == null) {
                SpiderLog.log("py-return-fix1 " + funcName + " returned null");
                return "";
            }
            // dict/list 自动 json.dumps；已经是 JSON 字符串的原样返回，
            // 不再二次编码成带引号的字符串。
            try {
                Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
                Object typeObj = safeCallAttr(builtins, "type", resultObj);
                String typeName = String.valueOf(safeCallAttr(typeObj, "__getattribute__", "__name__"));
                if ("str".equals(typeName)) {
                    return rewriteProxyPort((String) toStringMethod.invoke(resultObj));
                }
                // host-compat-audit1: py returning None used to
                // json.dumps into the literal string "null", which
                // then reached the UI as a payload.
                if ("NoneType".equals(typeName)) {
                    SpiderLog.log("host-compat-audit1 py " + funcName
                            + " returned None");
                    return "";
                }
                SpiderLog.log("py-return-fix1 " + funcName + " type=" + typeName);
            } catch (Throwable ignored) {
            }
            if (jsonModule != null) {
                try {
                    Object jsonStrObj = callAttrMethod.invoke(jsonModule, "dumps", new Object[]{resultObj});
                    return rewriteProxyPort((String) toStringMethod.invoke(jsonStrObj));
                } catch (Throwable dumpsError) {
                    // host-compat-audit1: dict/list holding bytes or
                    // other non-JSON values (common in playerContent
                    // headers) made the whole call return "". Retry
                    // with default=str like tolerant hosts do.
                    SpiderLog.log("host-compat-audit1 py " + funcName
                            + " dumps fail, retry default=str: "
                            + causeText(dumpsError));
                    Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
                    Object localDict = safeCallAttr(builtins, "dict");
                    safeCallAttr(localDict, "__setitem__", "obj", resultObj);
                    safeCallAttr(builtins, "exec",
                            "import json\n"
                            + "out = json.dumps(obj, ensure_ascii=False, default=str)",
                            localDict);
                    Object out = safeCallAttr(localDict, "get", "out");
                    if (out != null) {
                        return rewriteProxyPort(String.valueOf(out));
                    }
                    throw dumpsError;
                }
            }
            return rewriteProxyPort((String) toStringMethod.invoke(resultObj));
        } catch (Throwable e) {
            // 以前这里静默 return ""，py 侧抛错和返回空串分不清，
            // playerContent len=0 查无可查。把异常打进日志再返回空。
            Throwable cause = (e instanceof java.lang.reflect.InvocationTargetException
                    && ((java.lang.reflect.InvocationTargetException) e).getTargetException() != null)
                    ? ((java.lang.reflect.InvocationTargetException) e).getTargetException() : e;
            lastCallFailed = true;
            String msg = String.valueOf(cause);
            if (msg.length() > 500) msg = msg.substring(0, 500);
            SpiderLog.log("py-return-fix1 " + funcName + " fail: " + msg);
            return "";
        }
    }

    // py-compat-fix1: classic spiders hand-write 127.0.0.1:9978/proxy
    // URLs (TVBox always binds 9978 first). Our proxy scans 9978..9998
    // and may land on 9979 when TVBox holds 9978, so rewrite the port
    // in py results to the port we actually bound.
    private String rewriteProxyPort(String result) {
        if (result == null || result.length() == 0) return result;
        int port = SpiderProxyServer.getPort();
        if (port <= 0 || port == 9978) return result;
        String out = result.replace("127.0.0.1:9978/proxy", "127.0.0.1:" + port + "/proxy")
                .replace("localhost:9978/proxy", "localhost:" + port + "/proxy");
        if (!out.equals(result)) {
            SpiderLog.log("py-compat-fix1 proxy port 9978->" + port);
        }
        return out;
    }

    // ========== 健全的 TVBox 代理机制核心实现 ==========

    // py-proxy-fix3: unwrap reflection wrapper so the log shows the
    // real Python exception (class + message + traceback), not just
    // InvocationTargetException.
    private static Throwable unwrapCause(Throwable e) {
        Throwable cur = e;
        while (cur instanceof java.lang.reflect.InvocationTargetException
                && ((java.lang.reflect.InvocationTargetException) cur).getTargetException() != null) {
            cur = ((java.lang.reflect.InvocationTargetException) cur).getTargetException();
        }
        return cur;
    }

    private static String causeText(Throwable e) {
        Throwable cause = unwrapCause(e);
        String msg = cause.getClass().getName() + ": " + String.valueOf(cause.getMessage());
        // Chaquopy PyException toString carries the Python traceback.
        String full = String.valueOf(cause);
        if (full.length() > msg.length()) msg = full;
        if (msg.length() > 800) msg = msg.substring(0, 800);
        return msg.replace('\n', ' ');
    }

    private String pyTypeName(Object obj) {
        try {
            Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
            Object typeObj = safeCallAttr(builtins, "type", obj);
            return String.valueOf(safeCallAttr(typeObj, "__getattribute__", "__name__"));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    // Body may be bytes / str / bytearray / generator of chunks /
    // list of chunks depending on the spider (TVBox contract allows
    // all of these; jar toBytes destroyed generators).
    private byte[] convertProxyBody(Object body) throws Exception {
        if (body == null) return new byte[0];
        try {
            byte[] data = (byte[]) toJavaMethod.invoke(body, byte[].class);
            if (data != null) return data;
        } catch (Throwable ignored) {
        }
        try {
            String text = (String) toJavaMethod.invoke(body, String.class);
            if (text != null) return text.getBytes(StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
        }
        // Generator / iterator / list of chunks: iterate in Python.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Object iterator = null;
        try {
            iterator = safeCallAttr(body, "__iter__");
        } catch (Throwable ignored) {
        }
        if (iterator == null) iterator = body;
        int chunks = 0;
        while (true) {
            Object chunk;
            try {
                chunk = safeCallAttr(iterator, "__next__");
            } catch (Throwable e) {
                String text = causeText(e);
                if (text.contains("StopIteration")) break;
                throw e instanceof Exception ? (Exception) e : new Exception(text);
            }
            if (chunk == null) break;
            byte[] part = convertProxyBody(chunk);
            out.write(part, 0, part.length);
            chunks++;
            if (out.size() > 64 * 1024 * 1024) {
                SpiderLog.log("py-proxy-fix3 body truncated at 64MB chunks=" + chunks);
                break;
            }
        }
        SpiderLog.log("py-proxy-fix3 body iterated type=" + pyTypeName(body)
                + " chunks=" + chunks + " bytes=" + out.size());
        return out.toByteArray();
    }

    // py-proxy-fix4: headers element may be dict, dict_items
    // (spider returns headers.items(), yangshipin case), list of
    // [name, value] pairs or tuple pairs. dict_items has no
    // __getitem__, so asList() throws; iterate via __iter__/__next__
    // which every one of these shapes supports.
    private java.util.List<Object> pyIterate(Object obj) {
        java.util.List<Object> out = new java.util.ArrayList<Object>();
        if (obj == null) return out;
        Object iterator = obj;
        try {
            iterator = safeCallAttr(obj, "__iter__");
        } catch (Throwable ignored) {
        }
        if (iterator == null) iterator = obj;
        while (true) {
            Object item;
            try {
                item = safeCallAttr(iterator, "__next__");
            } catch (Throwable e) {
                if (causeText(e).contains("StopIteration")) break;
                throw e instanceof RuntimeException ? (RuntimeException) e
                        : new RuntimeException(causeText(e));
            }
            if (item == null) break;
            out.add(item);
            if (out.size() > 512) break;
        }
        return out;
    }

    private String pyToString(Object obj) {
        if (obj == null) return "";
        try {
            String text = (String) toJavaMethod.invoke(obj, String.class);
            if (text != null) return text;
        } catch (Throwable ignored) {
        }
        return String.valueOf(obj);
    }

    private Map<String, String> convertProxyHeaders(Object headers) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (headers == null) return map;
        try {
            Object items = headers;
            // dict -> items view; dict_items/list already iterable.
            try {
                items = safeCallAttr(headers, "items");
            } catch (Throwable ignored) {
                items = headers;
            }
            for (Object pair : pyIterate(items)) {
                try {
                    if ("str".equals(pyTypeName(pair))) {
                        String line = pyToString(pair);
                        int colon = line.indexOf(':');
                        if (colon > 0) {
                            map.put(line.substring(0, colon).trim(),
                                    line.substring(colon + 1).trim());
                        }
                        continue;
                    }
                    java.util.List<Object> kv = pyIterate(pair);
                    if (kv.size() >= 2) {
                        String k = pyToString(kv.get(0)).trim();
                        String v = pyToString(kv.get(1));
                        if (k.length() > 0 && !"null".equals(k)) map.put(k, v);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable e) {
            SpiderLog.log("py-proxy-fix4 headers convert fail: " + causeText(e));
        }
        return map;
    }

    // py-proxy-fix4: stream generator bodies chunk by chunk instead
    // of buffering the whole segment before the first byte reaches
    // the player. Buffering a 2-3MB live TS segment (plus Chaquopy
    // GIL serialising playlist fetches behind it) made live
    // playlists lag until segment URLs expired upstream (503).
    private class PyChunkInputStream extends InputStream {
        private final Object iterator;
        private byte[] current = new byte[0];
        private int pos = 0;
        private boolean done = false;
        private long total = 0;
        private final long startMs = System.currentTimeMillis();
        private long firstByteMs = -1;

        PyChunkInputStream(Object body) {
            Object it = body;
            try {
                it = safeCallAttr(body, "__iter__");
            } catch (Throwable ignored) {
            }
            iterator = it == null ? body : it;
        }

        private boolean fill() throws IOException {
            while (pos >= current.length) {
                if (done) return false;
                Object chunk;
                try {
                    chunk = safeCallAttr(iterator, "__next__");
                } catch (Throwable e) {
                    if (causeText(e).contains("StopIteration")) {
                        done = true;
                        SpiderLog.log("py-proxy-fix14 stream done bytes=" + total
                                    + " firstByteMs=" + firstByteMs
                                    + " totalMs=" + (System.currentTimeMillis() - startMs)
                                    + " site=" + siteKey);
                        return false;
                    }
                    throw new IOException(causeText(e));
                }
                if (chunk == null) {
                    done = true;
                    return false;
                }
                try {
                    current = convertProxyBody(chunk);
                } catch (Exception e) {
                    throw new IOException(causeText(e));
                }
                pos = 0;
                total += current.length;
                if (firstByteMs < 0 && current.length > 0) {
                    firstByteMs = System.currentTimeMillis() - startMs;
                    SpiderLog.log("py-proxy-fix14 stream firstByteMs="
                            + firstByteMs + " site=" + siteKey);
                }
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            if (!fill()) return -1;
            return current[pos++] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (!fill()) return -1;
            int n = Math.min(len, current.length - pos);
            System.arraycopy(current, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public void close() {
            done = true;
            try {
                safeCallAttr(iterator, "close");
            } catch (Throwable ignored) {
            }
        }
    }

    private String typeOfBody(Object body) {
        return body == null ? "" : pyTypeName(body);
    }

    private boolean isPyIterator(Object body) {
        if (body == null) return false;
        try {
            Object builtins = getModuleMethod.invoke(pythonInstance, "builtins");
            Object has = safeCallAttr(builtins, "hasattr", body, "__next__");
            Boolean value = (Boolean) toJavaMethod.invoke(has, Boolean.class);
            return value != null && value.booleanValue();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Object pyDictGet(Object dict, String... keys) {
        for (String key : keys) {
            try {
                Object value = safeCallAttr(dict, "get", key);
                if (value != null) return value;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // Normalize one candidate result; null means shape not usable
    // (e.g. base localProxy returning {} when the spider actually
    // overrides proxy() instead -- yangshipin case).
    private Object[] normalizeProxyResult(Object resultObj, String via) {
        if (resultObj == null) return null;
        try {
            Object codeObj = null;
            Object mimeObj = null;
            Object bodyObj = null;
            Object headersObj = null;
            String type = pyTypeName(resultObj);
            if ("dict".equals(type)) {
                codeObj = pyDictGet(resultObj, "code", "status");
                mimeObj = pyDictGet(resultObj, "type", "contentType", "content-type", "mime");
                bodyObj = pyDictGet(resultObj, "content", "body", "data", "stream");
                headersObj = pyDictGet(resultObj, "headers", "header");
                if (bodyObj == null && codeObj == null) {
                    SpiderLog.log("py-proxy-fix3 " + via + " returned empty dict, trying next");
                    return null;
                }
            } else if ("str".equals(type) || "bytes".equals(type)) {
                codeObj = null;
                bodyObj = resultObj;
            } else {
                List<?> list = (List<?>) asListMethod.invoke(resultObj);
                if (list == null || list.size() < 3) {
                    SpiderLog.log("py-proxy-fix3 " + via + " returned short list size="
                            + (list == null ? -1 : list.size()) + ", trying next");
                    return null;
                }
                codeObj = list.get(0);
                mimeObj = list.get(1);
                bodyObj = list.get(2);
                if (list.size() > 3) headersObj = list.get(3);
            }
            int code = 200;
            if (codeObj != null) {
                try {
                    Object parsed = toJavaMethod.invoke(codeObj, Integer.class);
                    if (parsed instanceof Integer) code = ((Integer) parsed).intValue();
                } catch (Throwable ignored) {
                    try {
                        code = Integer.parseInt(String.valueOf(
                                toJavaMethod.invoke(codeObj, String.class)).trim());
                    } catch (Throwable ignored2) {
                    }
                }
            }
            String mime = "application/octet-stream";
            if (mimeObj != null) {
                try {
                    String parsed = (String) toJavaMethod.invoke(mimeObj, String.class);
                    if (parsed != null && parsed.length() > 0) mime = parsed;
                } catch (Throwable ignored) {
                }
            }
            Map<String, String> headers = convertProxyHeaders(headersObj);
            Object bodyStream;
            long byteCount;
            // py-proxy-fix12: a requests/urllib response handed
            // back as the body streams via iter_content instead
            // of convertProxyBody buffering it whole.
            Object iterContent = null;
            // py-proxy-fix14: lazy-bytes reverted (source
            // bytes(content) copied the empty shell). Stream
            // only a live Response/generator/dict-stream body;
            // plain bytes/str are already-materialised bodies.
            if (!isPyIterator(bodyObj) && bodyObj != null
                    && !("bytes".equals(typeOfBody(bodyObj)))
                    && !("str".equals(typeOfBody(bodyObj)))) {
                try {
                    Object has = safeCallAttr(
                            getModuleMethod.invoke(pythonInstance, "builtins"),
                            "hasattr", bodyObj, "iter_content");
                    Boolean ok = (Boolean) toJavaMethod.invoke(has, Boolean.class);
                    if (ok != null && ok.booleanValue()) {
                        iterContent = safeCallAttr(bodyObj, "iter_content", 65536);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (iterContent != null) {
                bodyStream = new PyChunkInputStream(iterContent);
                byteCount = -1;
            } else if (isPyIterator(bodyObj)) {
                bodyStream = new PyChunkInputStream(bodyObj);
                byteCount = -1;
            } else {
                byte[] data = convertProxyBody(bodyObj);
                bodyStream = new ByteArrayInputStream(data);
                byteCount = data.length;
            }
            SpiderLog.log("py-proxy-fix4 proxyLocal ok via=" + via + " code=" + code
                    + " mime=" + mime + " bytes=" + byteCount
                    + " headers=" + headers.size() + " site=" + siteKey
                    + " py-proxy-fix6 instance id=" + instanceId);
            return new Object[]{Integer.valueOf(code), mime, bodyStream, headers};
        } catch (Throwable e) {
            SpiderLog.log("py-proxy-fix3 " + via + " normalize fail: " + causeText(e));
            return null;
        }
    }

    @Override
    public Object[] proxyLocal(Map<String, String> params) {
        Object[] result = proxyLocalOnce(params);
        // py-proxy-fix10: upstream 403 wrapped in the spider's
        // 503 body (yangshipin "bk playlist HTTP 403") usually
        // means stale login/token state. Re-init once with the
        // same extend and retry the playlist; cooldown stops a
        // 403 loop from re-signing on every segment.
        if (result != null && result.length > 2
                && result[0] instanceof Integer
                && ((Integer) result[0]).intValue() >= 500
                && result[2] instanceof ByteArrayInputStream
                && lastInitCfg != null
                && System.currentTimeMillis() - lastReinitMs > 60000) {
            try {
                ByteArrayInputStream in = (ByteArrayInputStream) result[2];
                byte[] body = new byte[in.available()];
                int read = in.read(body);
                String text = read > 0
                        ? new String(body, 0, read, StandardCharsets.UTF_8)
                        : "";
                result[2] = new ByteArrayInputStream(body, 0,
                        Math.max(read, 0));
                if (text.contains("403")) {
                    lastReinitMs = System.currentTimeMillis();
                    SpiderLog.log("py-proxy-fix10 proxy 403 body, "
                            + "re-init with same extend and retry site="
                            + siteKey);
                    callPythonMethod("init", lastInitCfg);
                    Object[] retry = proxyLocalOnce(params);
                    if (retry != null) return retry;
                }
            } catch (Throwable e) {
                SpiderLog.log("py-proxy-fix10 re-init retry fail site="
                        + siteKey + " cause=" + causeText(e));
            }
        }
        return result;
    }

    private Object[] proxyLocalOnce(Map<String, String> params) {
        if (pyModule == null || params == null) return null;
        try {
            // TVBox/FongMi contract: params is a dict of strings
            // (query + headers + POST form merged by the server).
            String jsonParams = new JSONObject(params).toString();
            Object pyParams = safeCallAttr(jsonModule, "loads", jsonParams);

            // Spiders override either localProxy (classic) or proxy
            // (newer base). Base class defines both (localProxy -> {},
            // proxy -> 404), so a bare call never raises for the
            // wrong name; validate the shape and fall through.
            String[] candidates = new String[]{"localProxy", "proxy"};
            for (String name : candidates) {
                Object resultObj;
                long callStart = System.currentTimeMillis();
                try {
                    resultObj = safeCallAttr(pyModule, name, pyParams);
                } catch (Throwable e) {
                    SpiderLog.log("py-proxy-fix3 " + name + " call fail site="
                            + siteKey + " cause=" + causeText(e));
                    continue;
                }
                Object[] normalized = normalizeProxyResult(resultObj, name);
                if (normalized != null) {
                    SpiderLog.log("py-proxy-fix14 proxyLocal callMs="
                            + (System.currentTimeMillis() - callStart)
                            + " type=" + params.get("type")
                            + " site=" + siteKey);
                    return normalized;
                }
            }
            SpiderLog.log("py-proxy-fix3 proxyLocal no usable result site=" + siteKey
                    + " type=" + params.get("type"));
            return null;
        } catch (Throwable e) {
            SpiderLog.log("py-proxy-fix3 proxyLocal fail site=" + siteKey
                    + " cause=" + causeText(e));
            return null;
        }
    }

    @Override
    public void destroy() {
        if (pyModule != null) callPythonMethod("destroy");
        super.destroy();
    }

    // host-compat-audit1: FongMi Spider contract methods the py
    // spider may override but the host never forwarded, so sniffing
    // and live/danmaku/action hooks silently used base defaults.
    // No @Override: harmless if a jar base class lacks one of them.
    public boolean isVideoFormat(String url) {
        if (pyModule == null) return false;
        String out = callPythonMethod("isVideoFormat", url == null ? "" : url);
        return "true".equalsIgnoreCase(out == null ? "" : out.trim());
    }

    public boolean manualVideoCheck() {
        if (pyModule == null) return false;
        String out = callPythonMethod("manualVideoCheck");
        return "true".equalsIgnoreCase(out == null ? "" : out.trim());
    }

    public String liveContent(String url) {
        if (pyModule == null) return "";
        return callPythonMethod("liveContent", url == null ? "" : url);
    }

    public String action(String action) {
        if (pyModule == null) return "";
        return callPythonMethod("action", action == null ? "" : action);
    }

    public String getName() {
        if (pyModule == null) return "Spider";
        String out = callPythonMethod("getName");
        return out == null || out.length() == 0 ? "Spider" : out;
    }

    // ========== 基础接口透传 ==========

    @Override
    public String homeContent(boolean filter) {
        return callPythonMethod("homeContent", filter);
    }

    @Override
    public String homeVideoContent() {
        return callPythonMethod("homeVideoContent");
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        Object pyExtend = null;
        try {
            if (extend != null && !extend.isEmpty() && jsonModule != null) {
                String jsonStr = new JSONObject(extend).toString();
                pyExtend = safeCallAttr(jsonModule, "loads", jsonStr);
            } else {
                if (jsonModule != null) {
                    pyExtend = safeCallAttr(jsonModule, "loads", "{}");
                }
            }
        } catch (Exception e) {
            pyExtend = extend;
        }
        return callPythonMethod("categoryContent", tid == null ? "" : tid,
                pg == null || pg.length() == 0 ? "1" : pg, filter, pyExtend);
    }

@Override
    public String detailContent(List<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        String videoId = ids.get(0);
        
        try {
            // 【核心修复】：通过 json.loads 传给 Python 原生 list，杜绝生成 jarray 包装对象
            JSONArray arr = new JSONArray();
            for (String id : ids) arr.put(id);
            Object pyIds = (jsonModule != null)
                    ? safeCallAttr(jsonModule, "loads", arr.toString())
                    : new String[]{ videoId };

            return callPythonMethod("detailContent", pyIds);
        } catch (Exception e) {
            SpiderLog.log("host-compat-audit1 py detailContent convert fail: "
                    + causeText(e));
            return "";
        }
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return callPythonMethod("searchContent", key, quick);
    }

    // fix80h：SiteApi 调的是 3 参数版 searchContent(key, quick, pg)，
    // 之前 WmPySpider 只覆写了 2 参数版，3 参数版掉回基类 Spider，
    // 基类直接 return ""，所以所有 py 源搜索都是空（len=0）。
    // 补上 3 参数版，把 pg 透传给 Python（py 的 searchContent 本来就
    // 有 pg 参数，默认 "1"）。JS 源同病，见 WmJsSpider。
    @Override
    public String searchContent(String key, boolean quick, String pg) {
        String result = callPythonMethod("searchContent", key, quick,
                (pg == null || pg.length() == 0) ? "1" : pg);
        // host-compat-audit1: only a raised call (classic 2-arg
        // spider TypeError) falls back; a legit empty result must
        // not run the search a second time against the source.
        if (lastCallFailed) {
            // py-compat-fix1: classic spiders define searchContent(key,
            // quick) only (TVBox calls the 2-arg form); the 3-arg call
            // raises TypeError and used to surface as empty search.
            result = callPythonMethod("searchContent", key, quick);
        }
        return result;
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        // vipFlags 以前以 Java Object[] 直传 Chaquopy，是 playerContent
        // 唯一异于其他接口的参数转换面；改走 json.loads 给 Python 原生
        // list，和 detailContent 的 ids 同一规矩。
        Object pyVipFlags;
        try {
            JSONArray arr = new JSONArray();
            if (vipFlags != null) {
                for (String v : vipFlags) arr.put(v);
            }
            pyVipFlags = (jsonModule != null)
                    ? safeCallAttr(jsonModule, "loads", arr.toString())
                    : new Object[0];
        } catch (Throwable e) {
            pyVipFlags = new Object[0];
        }
        return callPythonMethod("playerContent", flag == null ? "" : flag,
                id == null ? "" : id, pyVipFlags);
    }
}