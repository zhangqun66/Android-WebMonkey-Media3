(function () {
  try {
    if (window.__wm3) return;
    var api = window.WebMonkeyMedia3;
    if (!api) return;

    var st = { net: [], last: '', lastTs: 0, gestureAt: 0, tries: {}, auto: false };
    try {
      if (!api.enabled()) return;
      st.auto = !!api.autoHandoff();
    } catch (e) {}
    window.__wm3 = st;

    function now() { return Date.now(); }

    /* 用户手势：只有用户主动播放才接管，自动播放/背景视频/广告不动 */
    var gestureAt = 0;
    function mark() { gestureAt = now(); st.gestureAt = gestureAt; }
    var ge = ['pointerdown', 'touchstart', 'mousedown', 'click', 'keydown'];
    for (var gi = 0; gi < ge.length; gi++) {
      try { window.addEventListener(ge[gi], mark, true); } catch (e) {}
    }

    function isHttp(u) { return typeof u === 'string' && /^https?:\/\//i.test(u); }
    var RE_MANIFEST = /\.(m3u8|mpd)(\?|#|$)/i;
    var RE_FILE = /\.(mp4|webm|mkv|flv|mov|m4v)(\?|#|$)/i;

    /* 网络嗅探：给 blob:/MSE 站点留一条拿到真实媒体地址的路 */
    function remember(u) {
      if (!isHttp(u)) return;
      if (!RE_MANIFEST.test(u) && !RE_FILE.test(u)) return;
      st.net.push({ u: u, t: now(), m: RE_MANIFEST.test(u) ? 1 : 0 });
      while (st.net.length > 16) st.net.shift();
    }

    try {
      var _fetch = window.fetch;
      if (_fetch) {
        window.fetch = function (input) {
          try { remember(typeof input === 'string' ? input : (input && input.url)); } catch (e) {}
          return _fetch.apply(this, arguments);
        };
      }
    } catch (e) {}

    try {
      var _open = XMLHttpRequest.prototype.open;
      XMLHttpRequest.prototype.open = function (m, u) {
        try { remember(u); } catch (e) {}
        return _open.apply(this, arguments);
      };
    } catch (e) {}

    function netBest() {
      var t = now(), file = '', man = '';
      for (var i = st.net.length - 1; i >= 0; i--) {
        var n = st.net[i];
        if (t - n.t > 12000) continue;
        if (n.m && !man) man = n.u;
        if (!n.m && !file) file = n.u;
      }
      return man || file;
    }

    function pick(v) {
      if (isHttp(v.currentSrc)) return v.currentSrc;
      if (isHttp(v.src)) return v.src;
      var ss = v.querySelectorAll ? v.querySelectorAll('source') : null;
      if (ss) {
        for (var i = 0; i < ss.length; i++) {
          if (isHttp(ss[i].src)) return ss[i].src;
        }
      }
      if (/^blob:/i.test(v.currentSrc || v.src || '')) return netBest();
      return '';
    }

    function userWants() {
      try {
        if (navigator.userActivation && navigator.userActivation.isActive) return true;
      } catch (e) {}
      return (now() - st.gestureAt) < 3000;
    }

    function handoff(v) {
      if (!v || v.tagName !== 'VIDEO') return false;
      if (!userWants() && !st.auto) return false;
      var url = pick(v);
      if (!url) return false;
      if (/^(blob|data|file|about):/i.test(url)) return false;
      if (url === location.href) return false;

      var t = now();
      if (url === st.last && (t - st.lastTs) < 4000) return false;
      var n = st.tries[url] || 0;
      if (n >= 2) return false;
      st.tries[url] = n + 1;

      var payload = {
        url: url,
        page: location.href,
        ua: navigator.userAgent,
        cookie: (document.cookie || '').substring(0, 4096),
        title: document.title || '',
        pos: Math.max(0, Math.round((v.currentTime || 0) * 1000)),
        dur: (isFinite(v.duration) && v.duration > 0) ? Math.round(v.duration * 1000) : 0,
        poster: isHttp(v.poster) ? v.poster : '',
        mime: (v.getAttribute ? (v.getAttribute('type') || '') : '')
      };

      var r = '';
      try { r = api.play(JSON.stringify(payload)); } catch (e) { r = ''; }
      if (r === 'ok') {
        st.last = url;
        st.lastTs = t;
        try { v.pause(); } catch (e) {}
        return true;
      }
      return false;
    }

    /* 拦在 play() 之前：用户一点播放，直接交给 Media3，页面里不会先响一下 */
    try {
      var _play = HTMLMediaElement.prototype.play;
      HTMLMediaElement.prototype.play = function () {
        try {
          if (this.tagName === 'VIDEO' && handoff(this)) {
            return Promise.resolve();
          }
        } catch (e) {}
        return _play.apply(this, arguments);
      };
    } catch (e) {}

    /* 兜底：站点自己保存了 play 引用、绕过上面的 hook 时，用 play 事件接管 */
    function watch(v) {
      if (!v || v.tagName !== 'VIDEO' || v.__wm3w) return;
      v.__wm3w = 1;
      try {
        v.addEventListener('play', function () { handoff(v); }, true);
      } catch (e) {}
    }

    function scan(root) {
      if (!root) return;
      if (root.tagName === 'VIDEO') watch(root);
      if (root.querySelectorAll) {
        var vs = root.querySelectorAll('video');
        for (var i = 0; i < vs.length; i++) watch(vs[i]);
      }
    }

    try {
      var mo = new MutationObserver(function (recs) {
        for (var i = 0; i < recs.length; i++) {
          var an = recs[i].addedNodes;
          for (var j = 0; j < an.length; j++) scan(an[j]);
        }
      });
      mo.observe(document.documentElement || document, { childList: true, subtree: true });
    } catch (e) {}

    /* 同源 iframe：把同一段脚本注进子框架（跨域 iframe 由网络嗅探 + 页面原生播放兜底） */
    function bootFrames() {
      var src = window.__wm3Src || (window.parent && window.parent.__wm3Src) || '';
      if (!src) return;
      var fs = document.querySelectorAll('iframe');
      for (var i = 0; i < fs.length; i++) {
        try {
          var d = fs[i].contentDocument;
          if (!d || d.__wm3f) continue;
          d.__wm3f = 1;
          var s = d.createElement('script');
          s.textContent = src;
          (d.head || d.documentElement).appendChild(s);
        } catch (e) {}
      }
    }

    try { window.addEventListener('load', bootFrames, true); } catch (e) {}

    scan(document);
    bootFrames();
  } catch (e) {}
})();
