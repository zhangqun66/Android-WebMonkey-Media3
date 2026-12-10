import json
import re
import sys
import threading
import time

import requests
from requests.adapters import HTTPAdapter
from lxml import etree
from urllib.parse import urlencode

from com.github.catvod import Proxy
from com.github.catvod.crawler import Spider as JavaSpider

from .net import DialogAdapter, JsAdapter, LocalAdapter, NetAdapter

# host-compat-audit1: py print() only reached logcat through
# Chaquopy, never the spider-debug log the user actually reads.
# Bridge stdout/stderr lines into SpiderLog once, keeping the
# original streams as fallback if the Java side is unavailable.
_WM_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
          "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")


def _wm_install_print_bridge():
    if getattr(sys.stdout, "_wm_spider_log", False):
        return
    try:
        from com.github.warren_bank.webmonkey.spider import SpiderLog
    except Exception:
        return

    class _Writer:
        _wm_spider_log = True

        def __init__(self, tag):
            self._tag = tag
            self._buf = ""

        def write(self, text):
            if not isinstance(text, str):
                text = str(text)
            self._buf += text
            while "\n" in self._buf:
                line, self._buf = self._buf.split("\n", 1)
                if line.strip():
                    try:
                        SpiderLog.log(self._tag + line[:1000])
                    except Exception:
                        pass
            return len(text)

        def flush(self):
            if self._buf.strip():
                try:
                    SpiderLog.log(self._tag + self._buf[:1000])
                except Exception:
                    pass
            self._buf = ""

        def isatty(self):
            return False

    sys.stdout = _Writer("py print: ")
    sys.stderr = _Writer("py stderr: ")


_wm_install_print_bridge()

# py-proxy-fix12: classic spiders call requests.get/post (or
# self.fetch) once per playlist/segment. Bare requests.get
# builds a throwaway Session per call, discarding the urllib3
# connection pool, so every segment re-pays DNS+TCP+TLS to the
# CDN and the body is buffered whole before localProxy returns.
# Route the module-level API through a per-thread pooled
# keep-alive session (thread-local: Session cookie state is not
# thread-safe, the pool itself is). Semantics otherwise match
# requests.api.request; stream=True callers get the live
# response and can iter_content it as a generator body.
_wm_tls = threading.local()


def _wm_pooled_session():
    session = getattr(_wm_tls, "session", None)
    if session is None:
        session = requests.Session()
        adapter = HTTPAdapter(pool_connections=16, pool_maxsize=16,
                              max_retries=0)
        session.mount("http://", adapter)
        session.mount("https://", adapter)
        _wm_tls.session = session
    return session


# py-proxy-fix16: header fidelity. TVBox classic fetch is a bare
# requests call: no cookie jar, no session default headers.
# Our pooled session (fix12) merged Session defaults
# (Accept/Accept-Encoding/Connection) and replayed cookies set
# by earlier hosts on later requests; signed CDNs (yangshipin
# bk playlist hosts) answer that with 403 while the same source
# in TVBox gets 200. Send exactly the headers the spider gave
# (plus caller-added UA), drop session defaults the spider did
# not set, and never carry cookies across requests unless the
# spider passed cookies/Cookie itself. Connection pooling and
# keep-alive at the socket level stay.
_WM_SESSION_DEFAULT_HEADERS = ("accept", "accept-encoding", "connection")


def _wm_fidelity_send(method, url, headers=None, cookies=None, params=None,
                      data=None, json_body=None, timeout=None, verify=True,
                      stream=False, allow_redirects=True):
    session = _wm_pooled_session()
    given = {}
    for key, value in (headers or {}).items():
        given[str(key).lower()] = value
    try:
        session.cookies.clear()
    except Exception:
        pass
    request = requests.Request(method, url, headers=headers, cookies=cookies,
                               params=params, data=data, json=json_body)
    prepared = session.prepare_request(request)
    for name in list(prepared.headers.keys()):
        low = name.lower()
        if low in _WM_SESSION_DEFAULT_HEADERS and low not in given:
            del prepared.headers[name]
        elif low == "cookie" and not cookies and "cookie" not in given:
            del prepared.headers[name]
        elif low in ("host", "content-length"):
            pass  # computed by requests/urllib3, always correct
    settings = session.merge_environment_settings(
        prepared.url, {}, stream, verify, None)
    try:
        return session.send(prepared, timeout=timeout,
                            allow_redirects=allow_redirects, **settings)
    finally:
        try:
            session.cookies.clear()
        except Exception:
            pass


def _wm_header_keys(headers):
    parts = []
    for key, value in (headers or {}).items():
        parts.append("%s:%d" % (key, len(str(value))))
    return "[" + ",".join(parts) + "]"


def _wm_install_requests_pool():
    try:
        import requests.api as _api
        if getattr(_api.request, "_wm_pooled", False):
            return

        def _request(method, url, **kwargs):
            return _wm_fidelity_send(method, url, headers=kwargs.pop("headers", None),
                                     cookies=kwargs.pop("cookies", None),
                                     params=kwargs.pop("params", None),
                                     data=kwargs.pop("data", None),
                                     json_body=kwargs.pop("json", None),
                                     timeout=kwargs.pop("timeout", None),
                                     verify=kwargs.pop("verify", True),
                                     stream=kwargs.pop("stream", False),
                                     allow_redirects=kwargs.pop("allow_redirects", True))

        _request._wm_pooled = True
        _api.request = _request
    except Exception:
        pass


_wm_install_requests_pool()

# py-proxy-fix14: fetch diagnostics. yangshipin _via_fetch
# swallows every fetch exception and falls back to urllib
# (20s Connection refused in log), so host must log why fetch
# failed. Host only, never full URL/query/headers. OK lines
# throttled per host; failures and empty/error bodies always.
_wm_fetch_log_at = {}
_wm_fetch_log_lock = threading.Lock()


def _wm_fetch_host(url):
    try:
        from urllib.parse import urlsplit as _split
        return _split(str(url)).hostname or "?"
    except Exception:
        return "?"


def _wm_fetch_log(kind, url, started, detail):
    host = _wm_fetch_host(url)
    if kind == "ok":
        now = time.time()
        with _wm_fetch_log_lock:
            if now - _wm_fetch_log_at.get(host, 0) < 30:
                return
            _wm_fetch_log_at[host] = now
    try:
        print("py-proxy-fix16 fetch %s host=%s ms=%d %s" % (
            kind, host, int((time.time() - started) * 1000), detail))
    except Exception:
        pass



class Spider:
    # host-compat-audit1: no singleton. The old __new__ returned one
    # shared instance per class, so two sites on the same spider
    # class (and loadSpider children of the same class) shared
    # net/local/siteKey state and reset each other in __init__.
    # The host already caches one instance per site.

    def __init__(self):
        self.extend = ""
        # 第 11 期 fix23-py：新版 py 蜘蛛要 self.net / self.js，jar 加载器
        # 从不给（只注入 getProxyUrl/proxyUrl），所以在 __init__ 里自己绑。
        # __init__ 在实例化时跑，jar 的两次 injectProxy 都在它之后，且注入
        # 只碰 getProxyUrl/proxyUrl，不动 net/js，所以绑在这里能活下来。
        # 样例的 init() 不调 super().init()，不能指望 init 里再绑。
        # py-compat-fix1: storage name must not collide with subclass
        # methods. Classic spiders define _proxy_url(self, typ, **kw);
        # an instance attr _proxy_url=None shadowed it, so every
        # self._proxy_url(...) raised TypeError in this host only
        # (huavod detail-live/player returned len=0, TVBox played).
        self._wm_proxy_url = None
        self.siteKey = ""
        self.net = NetAdapter()
        self.js = JsAdapter()
        # 第 11 期 fix24-py：新版要 self.local / self.dialog。
        # local 是纯 Python 版（内存 + filesDir 落盘，见 base/net.py）；
        # dialog 调宿主 Java 桥接 SpiderDialogBridge（第 11 期 fix25-dialog，
        # 合同照抄 FongMi 的 com.github.catvod.utils.Dialog）。
        # 注意：siteKey 在 __init__ 时还是 ""（jar 不往 Python 里传），
        # 所以 local 目前所有站共用一个 "default" 文件，见 APPLY。
        self.local = LocalAdapter(self.siteKey)
        self.dialog = DialogAdapter()

    def __setattr__(self, name, value):
        # 第 11 期 fix23-py：挡 jar 的注入遮蔽。
        # PyExternalSpider.init() 的顺序（sojar 源码，亲测）：
        #   instantiate() -> injectProxy() -> init() -> injectProxy()
        # 两次 injectProxy 都调 Python 助手 set_proxy 做
        #   setattr(实例, 'getProxyUrl', 零参函数)
        #   setattr(实例, 'proxyUrl', 代理地址字符串)
        # 不拦的话，实例属性会遮住下面这两个同名方法，样例调
        # self.getProxyUrl({"live": ...}) 会对零参函数传参直接 TypeError。
        # 这里只记下注入的代理地址（供 getProxyUrl 用），不设实例属性，
        # 类方法就一直有效。setattr 是 Python 层调用（pyCall -> callAttr），
        # 会走这个 __setattr__；若装机发现仍 TypeError，说明注入没走这里，
        # 退路是把 getProxyUrl 做成数据描述符（见 APPLY）。
        if name == "getProxyUrl":
            url = None
            try:
                url = value() if callable(value) else value
            except Exception:
                url = None
            if isinstance(url, str) and url:
                object.__setattr__(self, "_wm_proxy_url", url)
            return
        if name == "proxyUrl":
            if isinstance(value, str) and value:
                object.__setattr__(self, "_wm_proxy_url", value)
            return
        object.__setattr__(self, name, value)
        if name == "siteKey" and isinstance(value, str) and value:
            # host-compat-audit1: siteKey arrives after __init__, so
            # self.local was bound to the shared "default" store for
            # every site. Rebind to this site's own store.
            try:
                old_local = getattr(self, "local", None)
                new_local = LocalAdapter(value)
                # py-proxy-fix10: carry in-memory state over when
                # the per-site store starts empty but the shared
                # default store already holds this spider's data.
                if (old_local is not None
                        and not getattr(new_local, "_data", None)
                        and getattr(old_local, "_data", None)):
                    new_local._data = dict(old_local._data)
                    try:
                        new_local._save()
                    except Exception:
                        pass
                object.__setattr__(self, "local", new_local)
            except Exception:
                pass

    def init(self, extend=""):
        # host-compat-audit1: remember extend; _wm_site_key() and
        # loadModule() sibling lookup rely on it, and subclasses
        # that call super().init() expect it stored.
        self.extend = extend

    # 第 11 期 fix21：经典 base 本来就该有的 HTTP 助手。UVod 这类 py
    # 蜘蛛全部走 self.post(url, data=..., headers=..., timeout=...) 取数，
    # 原版 FongMi 的 base 也没有这两个方法——它靠宿主的 NetAdapter；
    # sojar jar 是经典加载器，只认 base 里的 post/get。没有它们，
    # _post_api 一律抛 AttributeError 被吞掉，分类永远空列表。
    # 直接返回 requests 的 Response（有 .status_code/.text/.content/
    # .json()/.headers），和蜘蛛期望的接口一致。
    def get(self, url, **kwargs):
        # host-compat-audit1: default UA + timeout; bare
        # python-requests UA is blocked by many sources and a
        # missing timeout can hang a spider call forever.
        headers = dict(kwargs.pop("headers", None) or {})
        if not any(k.lower() == "user-agent" for k in headers):
            headers["User-Agent"] = _WM_UA
        kwargs.setdefault("timeout", 10)
        kwargs.setdefault("stream", False)  # py-proxy-fix14 real bytes
        rsp = _wm_fidelity_send("GET", url, headers=headers,
                                cookies=kwargs.pop("cookies", None),
                                params=kwargs.pop("params", None),
                                timeout=kwargs.pop("timeout", 10),
                                verify=kwargs.pop("verify", True),
                                stream=kwargs.pop("stream", False),
                                allow_redirects=kwargs.pop("allow_redirects", True))
        rsp.encoding = "utf-8"
        return rsp

    # 第 11 期 fix22：改成经典 base 的显式签名（用户贴的经典 base
    # 原样），并显式设 utf-8 编码。fix21 的 **kwargs 透传版没设
    # encoding，个别中文页会乱码。json=None 只遮住本方法内的
    # json 模块名，方法体没用到 json 模块，没影响。
    def post(self, url, params=None, data=None, json=None, cookies=None, headers=None,
             timeout=5, verify=True, stream=False, allow_redirects=True):
        headers = dict(headers or {})
        if not any(k.lower() == "user-agent" for k in headers):
            headers["User-Agent"] = _WM_UA
        rsp = _wm_fidelity_send("POST", url, headers=headers, cookies=cookies,
                                params=params, data=data, json_body=json,
                                timeout=timeout, verify=verify, stream=stream,
                                allow_redirects=allow_redirects)
        rsp.encoding = 'utf-8'
        return rsp

    def fetch(self, url, params=None, cookies=None, headers=None, timeout=5, verify=True, stream=False, allow_redirects=True):  # py-proxy-fix14 real bytes
        headers = dict(headers or {})
        if not any(k.lower() == "user-agent" for k in headers):
            headers["User-Agent"] = _WM_UA
        started = time.time()
        try:
            rsp = _wm_fidelity_send("GET", url, headers=headers, cookies=cookies,
                                    params=params, timeout=timeout, verify=verify,
                                    stream=stream, allow_redirects=allow_redirects)
        except Exception as error:
            _wm_fetch_log("fail", url, started, "%s: %s" % (
                type(error).__name__, str(error)[:160]))
            raise
        rsp.encoding = 'utf-8'
        if stream:
            _wm_fetch_log("ok", url, started,
                          "status=%s stream=1" % rsp.status_code)
        else:
            body = rsp.content
            detail = "status=%s bytes=%d enc=%s ctype=%s reqKeys=%s" % (
                rsp.status_code, len(body or b""),
                rsp.headers.get("Content-Encoding") or "-",
                (rsp.headers.get("Content-Type") or "-")[:40],
                _wm_header_keys(headers))
            _wm_fetch_log("ok" if body and rsp.status_code < 400
                          else "empty", url, started, detail)
        return rsp

    def homeContent(self, filter):
        return {"class": []}

    def homeVideoContent(self):
        return {"list": []}

    def categoryContent(self, tid, pg, filter, extend):
        return {"list": []}

    def detailContent(self, ids):
        return {"list": []}

    def searchContent(self, key, quick, pg="1"):
        return {"list": []}

    def playerContent(self, flag, id, vipFlags):
        return {}

    def liveContent(self, url):
        return ""

    def proxy(self, params):
        return [404, "text/plain", ""]

    def isVideoFormat(self, url):
        return False

    def manualVideoCheck(self):
        return False

    def action(self, action):
        return {}

    def danmaku(self, id, emit):
        raise NotImplementedError("Spider does not support live danmaku")

    def destroy(self):
        pass

    def getActivity(self):
        from com.github.catvod import Runtime

        return Runtime.activity()

    def getDependence(self):
        return []

    def loadSpider(self, name):
        # 第 11 期 fix24-py：纯 Python 版。原来调 self.runtime.spider(name)，
        # 但 jar 加载器从不设 self.runtime，调它必 AttributeError。
        # 做法：用 loadModule 载入同目录的兄弟蜘蛛模块，取它的 Spider 类，
        # 实例化后把当前站点的 net/local/js/dialog 共享过去（不另建站资源），
        # 不自动调子蜘蛛的 init（迁移文档：loadSpider 不自动调 init，
        # 调用方在 init 里显式调 self.child.init(extend)）。
        # 和 FongMi 的差别：没有 Runtime 注册表（不跟踪子蜘蛛的释放；
        # 子蜘蛛共用父站点的资源，随父站点一起释放），也不设 runtime。
        module = self.loadModule(name)
        cls = getattr(module, "Spider", None)
        if not isinstance(cls, type) or cls is Spider or not issubclass(cls, Spider):
            raise TypeError("loadSpider: %s must export a Spider subclass" % name)
        spider = cls()
        spider.siteKey = self.siteKey
        spider.net = self.net
        spider.local = self.local
        spider.js = self.js
        spider.dialog = self.dialog
        return spider

    def loadModule(self, name):
        # 第 11 期 fix23-py：FongMi 新版的 loadModule 用 self.runtime.load_reference，
        # 但 jar 加载器从不设 self.runtime，调它必 AttributeError。
        # jar 加载蜘蛛文件时把文件所在目录插到 sys.path[0]，所以同目录的
        # 兄弟模块（game_live_protocol / game_live_stream / game_live_yy）
        # 直接用 importlib 找得到。不用 os.getcwd()（经典 base 的做法，
        # Chaquopy 下 cwd 不是蜘蛛目录）。名字冲突的坑：两个蜘蛛各带一个
        # 同名兄弟模块时会共用 sys.modules 里的第一个，样例的名字够独特，
        # 暂不处理，见 APPLY。
        import hashlib
        import importlib.util
        import os
        import sys

        # host-compat-audit1: prefer the sibling file next to this
        # spider and load it under a site-unique module name, so two
        # spiders shipping a same-named helper do not share the
        # first one's module (and its state) via sys.modules.
        ext = getattr(self, "extend", "") or ""
        if isinstance(ext, str) and ext.endswith(".py"):
            sibling = os.path.join(os.path.dirname(ext), name + ".py")
            if os.path.isfile(sibling):
                unique = "wm_%s_%s" % (
                    hashlib.md5(sibling.encode("utf-8")).hexdigest()[:12], name)
                if unique in sys.modules:
                    return sys.modules[unique]
                spec = importlib.util.spec_from_file_location(unique, sibling)
                if spec is not None and spec.loader is not None:
                    module = importlib.util.module_from_spec(spec)
                    sys.modules[unique] = module
                    spec.loader.exec_module(module)
                    return module
        if name in sys.modules:
            return sys.modules[name]
        spec = importlib.util.find_spec(name)
        if spec is not None:
            module = importlib.util.module_from_spec(spec)
            sys.modules[name] = module
            spec.loader.exec_module(module)
            return module
        for entry in sys.path:
            if not entry:
                continue
            path = os.path.join(entry, name + ".py")
            if os.path.isfile(path):
                spec = importlib.util.spec_from_file_location(name, path)
                module = importlib.util.module_from_spec(spec)
                sys.modules[name] = module
                spec.loader.exec_module(module)
                return module
        raise ImportError("loadModule: no module named " + name)

    def _wm_site_key(self):
        # py-compat-fix2: host injects siteKey for dynamic py
        # sites; if it is still empty, fall back to the script
        # path in extend (dynamic sites are keyed by that path)
        # so proxy URLs never carry an unroutable siteKey=.
        key = getattr(self, "siteKey", "") or ""
        if key:
            return key
        ext = getattr(self, "extend", "") or ""
        if isinstance(ext, str) and ext.endswith(".py"):
            return ext
        return key

    def proxyUrl(self, params=None, local=True):
        params = {} if params is None else params
        if not isinstance(params, dict):
            raise TypeError("Proxy parameters require a dict")
        # host-compat-audit1: spiders commonly pass int/bool values;
        # coerce instead of raising (FongMi stringifies query values).
        params = {str(k): ("true" if v is True else "false" if v is False else str(v))
                  for k, v in params.items() if v is not None}
        if not isinstance(local, bool):
            raise TypeError("Proxy local flag requires a boolean")
        if "do" in params or "siteKey" in params:
            raise ValueError("Reserved proxy parameter")
        url = str(Proxy.getUrl(local))
        query = urlencode({"do": "py", "siteKey": self._wm_site_key(), **params})
        return url + "?" + query

    def danmakuUrl(self, id):
        return str(JavaSpider.danmakuUrl(self.siteKey, id))

    def log(self, msg):
        if isinstance(msg, (dict, list)):
            print(json.dumps(msg, ensure_ascii=False))
        else:
            print(f"{msg}")

    # 第 11 期 fix22：经典 base 的工具/缓存/代理方法（用户贴的经典
    # base 原样）。之前我们自带的 base 缺这 13 个方法，py 蜘蛛
    # 调 self.fetch / self.getCache / self.regStr 等会直接抛
    # AttributeError，和 UVod 缺 self.post 是同一个毛病。
    # getProxyUrl 用宿主真实的 Proxy.getUrl（不是经典文件里的
    # mock），localProxy/getCache/setCache/delCache 是桩。
    def regStr(self, reg, src, group=1):
        m = re.search(reg, src)
        return m.group(group) if m else ''

    def removeHtmlTags(self, src):
        clean = re.compile('<.*?>')
        return re.sub(clean, '', src)

    def cleanText(self, src):
        clean = re.sub('[\U0001F600-\U0001F64F\U0001F300-\U0001F5FF\U0001F680-\U0001F6FF\U0001F1E0-\U0001F1FF]', '', src)
        return clean

    def html(self, content):
        return etree.HTML(content)

    def str2json(self, s):
        return json.loads(s)

    def json2str(self, s):
        return json.dumps(s, ensure_ascii=False)

    def getProxyUrl(self, params=None, local=True):
        # 第 11 期 fix23-py：新版样例调 self.getProxyUrl({"live": "douyu:123"})
        # 传 dict，经典调法是无参或传 bool。FongMi 新版里这个方法是 Java 注入的，
        # Python 的 base 里没有，只能按 proxyUrl 的形状补一个行为一致的。
        # 底地址优先用 __setattr__ 拦到的注入地址（宿主配的代理地址），
        # 没有才用 Proxy.getUrl(local)。经典无参保持老形状 base + "?do=py"。
        if isinstance(params, bool):
            local = params
            params = None
        if params is not None and not isinstance(params, dict):
            raise TypeError("getProxyUrl requires a dict of string params or a boolean")
        if params is not None:
            params = {str(k): ("true" if v is True else "false" if v is False else str(v))
                      for k, v in params.items() if v is not None}
        base = getattr(self, "_wm_proxy_url", None) or str(Proxy.getUrl(local))
        base = base.split("?", 1)[0]
        if params:
            if "do" in params or "siteKey" in params:
                raise ValueError("Reserved proxy parameter")
            query = urlencode({"do": "py", "siteKey": self._wm_site_key(), **params})
            return base + "?" + query
        return base + "?do=py"

    def getDanmakuUrl(self, id):
        # 第 11 期 fix23-py：样例调 self.getDanmakuUrl(id)，我们 base 只有
        # danmakuUrl(id)。FongMi 新版里 getDanmakuUrl 也是 Java 注入的，
        # 行为和 danmakuUrl 一致，这里直接转发。
        return self.danmakuUrl(id)

    def localProxy(self, param):
        return {}

    def getCache(self, key):
        # host-compat-audit1: was a stub returning None, so classic
        # spiders re-fetched/re-logged-in on every call. Back it by
        # the per-site local store.
        try:
            return self.local.get("cache:" + str(key))
        except Exception:
            return None

    def setCache(self, key, value):
        try:
            self.local.set("cache:" + str(key), value)
        except Exception:
            pass
        return 'succeed'

    def delCache(self, key):
        try:
            self.local.delete("cache:" + str(key))
        except Exception:
            pass
        return 'succeed'

    def getName(self):
        return "Spider"

    @staticmethod
    def link(name, target):
        if not isinstance(target, dict):
            raise TypeError("link requires a target dict")
        target = json.dumps(target, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        return f"[a=cr:{target}/]{name!s}[/a]"

    @staticmethod
    def page(items, pg, limit, total=None):
        pg = max(1, int(pg))
        if isinstance(limit, bool) or not isinstance(limit, int) or limit < 1:
            raise ValueError("page requires a positive limit")
        if total is None:
            total = len(items)
            items = items[(pg - 1) * limit : pg * limit]
        if isinstance(total, bool) or not isinstance(total, int) or total < 0:
            raise ValueError("page requires a nonnegative total")
        return {"list": items, "page": pg, "pagecount": max(1, (total + limit - 1) // limit), "limit": limit, "total": total}
