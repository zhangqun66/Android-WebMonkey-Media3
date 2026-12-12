(function () {
  try {
    if (window.__wm3) return;
    var api = window.WebMonkeyMedia3;
    if (!api) return;

    var st = { net: [], last: '', lastTs: 0, gestureAt: 0, tries: {}, auto: false, enabled: true };
    try {
      st.enabled = !!api.enabled();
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

    // tg-takeover-fix1: tapping a TG message is the takeover
    // intent. Remember which message (intro/poster) was tapped so
    // we can notify as soon as a stream/blob address exists, even
    // while the web viewer is still spinning with no metadata.
    if (/(^|\.)telegram\.org$/i.test(location.hostname || '')) {
      try {
        // sniff-clicked-fix2: WebK may handle the tap on
        // pointerdown and suppress click; intent must register
        // on pointerdown too, else clicked+spinning = no sniff.
        var _intentHandler = function (ev) {
          try {
            var t = ev.target;
            if (!t || !t.closest) return;
            var msg = t.closest('[data-mid], .bubble, .Message, .message');
            var viewer = t.closest('[class*="media-viewer"], [class*="MediaViewer"], [class*="mediaViewer"], [class*="Media-viewer"]');
            if (!msg && !viewer) return;
            var scope = msg || viewer;
            var hasMedia = !!(scope.querySelector && scope.querySelector('video, img, [class*="media"], [class*="Media"]'));
            if (!hasMedia && !viewer) return;
            var raw = msg ? String(msg.innerText || msg.textContent || '').slice(0, 4000) : '';
            // sniff-clicked-fix1: viewer-only tap (next/prev in
            // viewer): caption scoped INSIDE the viewer only,
            // never searched across the chat page.
            if (!raw && viewer && viewer.querySelector) {
              var cap = viewer.querySelector('[class*="caption"], [class*="Caption"], [class*="text-content"]');
              var capText = cap ? String(cap.innerText || cap.textContent || '').slice(0, 4000) : '';
              if (stripViewerText(capText).length >= 10) raw = capText;
            }
            var cat = raw ? parseCatalog(raw, '', raw) : { title: '', desc: '' };
            // sniff-tags-fix1: raw is THIS tapped message only;
            // keep it so tags/intro never come from another message.
            var _prev = st.tgIntent;
            if (_prev && (now() - _prev.at) < 2000 && _prev.raw === raw) return;
            st.tgIntent = { at: now(), title: cat.title || '', desc: cat.desc || '',
                            raw: raw, poster: collectPoster(null, msg) || '' };
            // sniff-clicked-fix3: keep tapped video element; if
            // viewer never opens (viewer=false in log) playing it
            // is what makes WebK request stream/hls_stream at all.
            try { st.tgIntentVideo = scope.querySelector ? scope.querySelector('video') : null; } catch (e) { st.tgIntentVideo = null; }
            try { if (api.sniffDiag) api.sniffDiag('intent titleLen=' + (cat.title || '').length + ' rawLen=' + raw.length + ' hasStream=' + !!st.tgUrl); } catch (e) {}
            try { [300,1000,2500,5000].forEach(function (ms) { setTimeout(function () { tgTakeover(); }, ms); }); } catch (e) {}
          } catch (e) {}
        };
        window.addEventListener('pointerdown', _intentHandler, true);
        window.addEventListener('click', _intentHandler, true);
      } catch (e) {}
    }

    function isHttp(u) { return typeof u === 'string' && /^https?:\/\//i.test(u); }
    var RE_MANIFEST = /\.(m3u8|mpd)(\?|#|$)/i;
    var RE_FILE = /\.(mp4|webm|mkv|flv|mov|m4v)(\?|#|$)/i;

    /* 网络嗅探：给 blob:/MSE 站点留一条拿到真实媒体地址的路 */
    var isTg = /(^|\.)telegram\.org$/i.test(location.hostname || '');
    var RE_AD = /(^|[./_-])(ad|ads|advert|banner|promo|preroll|vast|doubleclick|googlesyndication|adservice)([./_-]|$)/i;
    function isAdUrl(u) { return RE_AD.test(String(u || '')); }
    // tg-dedup-fix1: same docId = same TG video, variants differ
    // only in size/quality; do not re-notify each variant.
    function tgDocId(u) {
      try {
        var m = decodeURIComponent(String(u || '')).match(/"docid"\s*:\s*"?(\d+)/i);
        return m ? m[1] : '';
      } catch (e) { return ''; }
    }
    function remember(u) {
      // tg-takeover-fix3: WebK getFileURL returns RELATIVE
      // 'stream/<encoded>' / 'hls/<encoded>' (no leading slash,
      // no origin); hls.js fetches those relative strings, so
      // isHttp() rejected every one and only the MediaSource
      // blob: src was ever seen (blob=true fetch fail). Resolve
      // against the page first. HLS videos have no /stream/ at
      // all: playlist hls/<enc>, variant hls_quality_file/<id>,
      // segments are absolute hls_stream/<enc> whole-file Range
      // URLs -- relay can range-fetch those like stream/.
      try { if (typeof u === 'string' && u) u = new URL(u, location.href).href; } catch (e) {}
      if (!isHttp(u) || isAdUrl(u)) return;
      // tg-stream-fix1: TG service-worker stream URL has no media
      // suffix; remember it, page fetch Range can read it.
      if (isTg && (u.indexOf('/stream/') >= 0 || u.indexOf('/hls_stream/') >= 0)) {
        var _doc = tgDocId(u);
        if (_doc && st.tgUrl && tgDocId(st.tgUrl) === _doc) {
          st.tgUrlAt = now(); return;
        }
        // sniff-clicked-fix1: only the clicked video counts.
        // First stream seen after the tap is the clicked one;
        // a different docId arriving while that intent is fresh
        // is preload/next-episode, do not steal the candidate.
        // sniff-clicked-fix2: a preload stream seen just BEFORE
        // the tap must not block the clicked video's stream.
        // Only a stream claimed AFTER the tap locks the candidate;
        // anything seen before the tap is replaceable.
        if (_doc && st.tgUrl && st.tgIntent
            && (now() - st.tgIntent.at) < 120000
            && st.tgUrlAt > st.tgIntent.at
            && tgDocId(st.tgUrl) && tgDocId(st.tgUrl) !== _doc) return;
        var _new = st.tgUrl !== u;
        st.tgUrl = u; st.tgUrlAt = now(); st.tgBlobAt = 0; st.tgBlobUrl = '';
        // tg-takeover-fix1: stream address appearing IS the sniff
        // signal. Do not wait for the page video to buffer/metadata
        // (web spinning = no notify). If the user just tapped a
        // message or the viewer is open, hint right now.
        if (_new) { try { setTimeout(function () { tgTakeover(); }, 0); } catch (e) {} }
        return true;
      }
      // sniff-clicked-fix3: HLS videos fetch hls/<enc> playlist
      // and hls_quality_file/<id> BEFORE any hls_stream segment;
      // while web spins only the playlist may exist. Capture it
      // and resolve the segment URL from its text.
      if (isTg && (u.indexOf('/hls/') >= 0 || u.indexOf('/hls_quality_file/') >= 0)) {
        if (st.tgHlsUrl !== u) { st.tgHlsUrl = u; try { setTimeout(function () { tgResolveHls(u); }, 0); } catch (e) {} }
        return true;
      }
      if (!RE_MANIFEST.test(u) && !RE_FILE.test(u)) return;
      st.net.push({ u: u, t: now(), m: RE_MANIFEST.test(u) ? 1 : 0 });
      while (st.net.length > 16) st.net.shift();
    }

    // tg-takeover-fix2: early takeover grabbed the blob: src before
    // the service-worker /stream/ address was seen; relay fetch of
    // a MediaSource blob fails at start=0 (blob=true log, then
    // BAD_HTTP_STATUS). Stream requests made by the <video>
    // element itself bypass fetch/XHR hooks, so also scan
    // performance resource entries for /stream/.
    function scanPerfStream() {
      if (!isTg) return;
      try {
        var es = performance.getEntriesByType('resource');
        // sniff-clicked-fix2: latest entry may be a preload of
        // another video; walk post-tap entries newest-first and
        // keep trying until one is actually claimed.
        for (var i = es.length - 1; i >= 0; i--) {
          var u = es[i] && es[i].name;
          if (!u || (u.indexOf('/stream/') < 0 && u.indexOf('/hls_stream/') < 0 && u.indexOf('/hls/') < 0 && u.indexOf('/hls_quality_file/') < 0)) continue;
          if (st.tgIntent && performance.timeOrigin
              && (performance.timeOrigin + (es[i].startTime || 0)) < st.tgIntent.at - 2000) continue;
          if (remember(u)) return;
        }
      } catch (e) {}
    }
    // sniff-clicked-fix3: fetch HLS playlist in page context and
    // pull the hls_stream/stream segment URL out of it; that
    // segment is the whole-file Range URL relay can play.
    function tgResolveHls(u) {
      try {
        if (!u) return;
        // sniff-clicked-fix4: log showed hls=true perfStream=0
        // and no notify: playlist fetch hangs while web spins,
        // tgHlsBusy stayed set forever and every retry returned
        // early; failures were swallowed silently. Time out,
        // clear busy, diag status/len/matches, allow retry.
        if (st.tgHlsBusy === u && now() - (st.tgHlsBusyAt || 0) < 4000) return;
        st.tgHlsBusy = u; st.tgHlsBusyAt = now();
        var f = window.__wmOrigFetch || window.fetch;
        var done = false;
        var timer = setTimeout(function () {
          if (done) return; done = true; st.tgHlsBusy = '';
          try { if (api.sniffDiag) api.sniffDiag('sniff-clicked-fix4 hls resolve timeout'); } catch (e) {}
        }, 4000);
        f(u, { credentials: 'include' }).then(function (r) {
          return r.text().then(function (txt) { return { status: r.status, txt: txt }; });
        }).then(function (res) {
          if (done) return; done = true; clearTimeout(timer); st.tgHlsBusy = '';
          var txt = String(res.txt || '');
          var m = txt.match(/[^\s"']*(?:hls_stream|stream)\/[^\s"']+/g) || [];
          var q = txt.match(/[^\s"']*hls_quality_file\/[^\s"']+/g) || [];
          try { if (api.sniffDiag) api.sniffDiag('sniff-clicked-fix4 hls resolve status=' + res.status + ' len=' + txt.length + ' seg=' + m.length + ' variant=' + q.length); } catch (e) {}
          for (var i = 0; i < m.length; i++) { if (remember(m[i])) return; }
          for (var j = 0; j < q.length; j++) tgResolveHls(new URL(q[j], location.href).href);
          // Fallback: any non-comment playlist line may be the
          // segment/variant address in a form regex missed.
          if (!m.length && !q.length) {
            var lines = txt.split(/\r?\n/);
            for (var k = 0; k < lines.length; k++) {
              var line = lines[k].trim();
              if (line && line.charAt(0) !== '#') { if (remember(line)) return; tgResolveHls(new URL(line, location.href).href); }
            }
          }
        }).catch(function (err) {
          if (done) return; done = true; clearTimeout(timer); st.tgHlsBusy = '';
          try { if (api.sniffDiag) api.sniffDiag('sniff-clicked-fix4 hls resolve fail err=' + String(err && err.message || err).slice(0, 60)); } catch (e) {}
        });
      } catch (e) { st.tgHlsBusy = ''; }
    }
    // tg-takeover-fix2: hold a blob-only candidate for up to 10s
    // waiting for the stream address (1s poll retries); only fall
    // back to blob if no stream ever appears.
    function tgBlobWait(url) {
      if (!isTg || !/^blob:/i.test(url || '') || st.tgUrl) return false;
      if (st.tgBlobUrl !== url) { st.tgBlobUrl = url; st.tgBlobAt = now(); }
      // tg-takeover-fix3: never fall back to blob -- page fetch
      // of a MediaSource blob always fails at start=0. Keep
      // waiting (1s poll) for stream/hls_stream instead of
      // pinning a dead blob candidate in the sniff list.
      return true;
    }

    try {
      var _fetch = window.fetch; window.__wmOrigFetch = _fetch;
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


    /* sniff-cdrm-js: 央视 CDRM 解扰在页面 JS/WASM 里，解扰后经
       hls.js transmux 成 fMP4 喂 MSE。拦截 appendBuffer 拿到解扰后
       的 init+媒体块，转发给原生播放器（本地代理 -> mpv）。
       只在 cctv/cntv 域名装 hook，其他站零开销。 */
    var isCctv = /(^|\.)(cctv|cntv)\.(com|cn)$/i.test(location.hostname || ''); // fix2: tv.cctv.com is .com
    function isCdrm(u) {
      if (!isHttp(u)) return false;
      var path = u.split('?')[0].toLowerCase();
      return path.indexOf('cdrmld') >= 0 || path.indexOf('/cdrm') >= 0;
    }
    function cdrmDiag(msg) {
      try { if (api.mseDiag) api.mseDiag(String(msg).slice(0, 220)); } catch (e) {}
    }
    // sniff-cdrm-webonly2: captured MSE chunks are still scrambled
    // and the hook disturbed web playback, so do not install it:
    // no appendBuffer/addSourceBuffer wrapping on cctv/cntv at all.
    if (false && isCctv) {
      var cdrm = { on: false, seq: 0, init: {}, recent: { video: [], audio: [] },
                   sb: 0, appends: 0, bytes: 0, diagAt: 0, queue: [], pumping: false };
      function cdrmTrack(mime) {
        return /audio/i.test(mime || '') ? 'audio' : 'video';
      }
      function cdrmB64(bytes) {
        var out = '';
        for (var i = 0; i < bytes.length; i += 32768) {
          out += String.fromCharCode.apply(null, bytes.subarray(i, i + 32768));
        }
        return btoa(out);
      }
      // All sends go through one async queue, one chunk per tick,
      // so base64+bridge never stall the page and order is kept.
      function cdrmSend(mime, seq, bytes) {
        try {
          cdrm.sendQ = cdrm.sendQ || [];
          cdrm.sendQ.push({ mime: mime, seq: seq, data: bytes });
          if (cdrm.sending) return;
          cdrm.sending = true;
          (function next() {
            try {
              var c = cdrm.sendQ.shift();
              if (!c) { cdrm.sending = false; return; }
              try { api.mseChunk(c.mime || '', c.seq, cdrmB64(c.data)); } catch (e) {}
              setTimeout(next, 0);
            } catch (e) { cdrm.sending = false; }
          })();
        } catch (e) {}
      }
      // fix5: never touch the page's buffer and never block its
      // appendBuffer. Original append runs first, untouched; copy,
      // base64, bridge and diag all happen later off the hot path.
      // Any hook failure is swallowed: web playback must not notice.
      function cdrmDiagAsync(msg) {
        try { setTimeout(function () { cdrmDiag(msg); }, 0); } catch (e) {}
      }
      function cdrmCapture(item) {
        try {
          var data = item.data, bytes;
          if (data instanceof ArrayBuffer) bytes = new Uint8Array(data.slice(0));
          else if (ArrayBuffer.isView(data)) {
            bytes = new Uint8Array(data.buffer.slice(data.byteOffset, data.byteOffset + data.byteLength));
          }
          if (!bytes || !bytes.length) return;
          var tr = cdrmTrack(item.mime);
          cdrm.appends++;
          cdrm.bytes += bytes.length;
          var isInit = bytes.length > 8 && bytes[4] === 0x66 && bytes[5] === 0x74
            && bytes[6] === 0x79 && bytes[7] === 0x70;
          if (isInit) {
            cdrm.init[tr] = { mime: item.mime, seq: item.seq, data: bytes };
            cdrm.recent[tr] = [];
            cdrmDiagAsync('init-seen track=' + tr + ' bytes=' + bytes.length + ' mime=' + item.mime);
          } else {
            cdrm.recent[tr].push({ mime: item.mime, seq: item.seq, data: bytes });
            while (cdrm.recent[tr].length > 8) cdrm.recent[tr].shift();
          }
          if (cdrm.appends <= 3 || now() - cdrm.diagAt > 10000) {
            cdrm.diagAt = now();
            cdrmDiagAsync('append n=' + cdrm.appends + ' track=' + tr
              + ' bytes=' + bytes.length + ' init=' + isInit + ' on=' + cdrm.on);
          }
          if (item.wasOn && cdrm.on) cdrmSend(item.mime, item.seq, bytes);
        } catch (e) {}
      }
      function cdrmPump() {
        if (cdrm.pumping) return;
        cdrm.pumping = true;
        try {
          setTimeout(function () {
            cdrm.pumping = false;
            try {
              var n = 0;
              while (cdrm.queue.length && n < 2) { cdrmCapture(cdrm.queue.shift()); n++; }
            } catch (e) {}
            if (cdrm.queue.length) cdrmPump();
          }, 0);
        } catch (e) { cdrm.pumping = false; }
      }
      function cdrmVideos() {
        var out = [];
        try {
          var vs = document.querySelectorAll('video');
          for (var i = 0; i < vs.length; i++) {
            var v = vs[i];
            out.push('paused=' + v.paused + ' ready=' + v.readyState + ' t=' + (v.currentTime||0).toFixed(1) + ' buf=' + (v.buffered&&v.buffered.length?v.buffered.end(v.buffered.length-1).toFixed(1):'-')
              + ' src=' + String(v.currentSrc || v.src || '').slice(0, 48));
          }
        } catch (e) {}
        return out.join(' | ') || 'none';
      }
      function cdrmStatus() {
        return 'host=' + location.hostname + ' top=' + (window.top === window)
          + ' mse=' + !!window.MediaSource + ' sb=' + cdrm.sb
          + ' appends=' + cdrm.appends + ' bytes=' + cdrm.bytes
          + ' initV=' + !!cdrm.init.video + ' initA=' + !!cdrm.init.audio
          + ' recentV=' + cdrm.recent.video.length
          + ' recentA=' + cdrm.recent.audio.length
          + ' on=' + cdrm.on + ' videos=[' + cdrmVideos() + ']';
      }
      function cdrmBroadcast(action) {
        try {
          var fs = document.querySelectorAll('iframe');
          for (var i = 0; i < fs.length; i++) {
            try { fs[i].contentWindow.postMessage({ __wmCdrm: action }, '*'); } catch (e) {}
          }
        } catch (e) {}
      }
      window.__wmCdrm = {
        start: function () {
          cdrm.on = true;
          cdrmBroadcast('start');
          try {
            var vs = document.querySelectorAll('video');
            for (var i = 0; i < vs.length; i++) {
              vs[i].muted = true;
              if (vs[i].paused) { var pr = vs[i].play(); if (pr && pr.catch) pr.catch(function () {}); }
            }
          } catch (e) {}
          // fix4: page is descrambler; keep it feeding while hidden.
          // Muted+paused or currentTime stuck far behind buffered end
          // makes hls.js stop appending (web spinning, native starves).
          if (!cdrm.keepAlive) {
            cdrm.keepAlive = setInterval(function () {
              if (!cdrm.on) return;
              try {
                var vs2 = document.querySelectorAll('video');
                for (var k = 0; k < vs2.length; k++) {
                  var v2 = vs2[k];
                  v2.muted = true;
                  if (v2.buffered && v2.buffered.length) {
                    var end = v2.buffered.end(v2.buffered.length - 1);
                    if (end - v2.currentTime > 24) v2.currentTime = Math.max(0, end - 6);
                  }
                  if (v2.paused) { var p2 = v2.play(); if (p2 && p2.catch) p2.catch(function () {}); }
                }
              } catch (e) {}
              if (now() - cdrm.diagAt > 10000) { cdrm.diagAt = now(); cdrmDiag('keepalive ' + cdrmStatus()); }
            }, 2000);
          }
          // fix5: drain pending copies first (copy only, no base64)
          // so recent is complete, then flush async one chunk per
          // tick: synchronous multi-MB base64 froze the page player.
          try { while (cdrm.queue.length) cdrmCapture(cdrm.queue.shift()); } catch (e) {}
          var flush = [];
          ['video', 'audio'].forEach(function (tr) {
            var ini = cdrm.init[tr];
            if (ini) flush.push(ini);
            var rec = cdrm.recent[tr].slice();
            for (var j = 0; j < rec.length; j++) flush.push(rec[j]);
          });
          var sent = flush.length;
          for (var f = 0; f < flush.length; f++) cdrmSend(flush[f].mime, flush[f].seq, flush[f].data);
          cdrmDiag('start sent=' + sent + ' ' + cdrmStatus());
          return 'ok sent=' + sent + ' ' + cdrmStatus();
        },
        stop: function () {
          cdrm.on = false;
          if (cdrm.keepAlive) { clearInterval(cdrm.keepAlive); cdrm.keepAlive = 0; }
          cdrmBroadcast('stop');
          try {
            var vs = document.querySelectorAll('video');
            for (var i = 0; i < vs.length; i++) { vs[i].muted = false; }
          } catch (e) {}
          return 'ok';
        },
        status: function () { return cdrmStatus(); }
      };
      try {
        window.addEventListener('message', function (ev) {
          try {
            if (!ev.data || !ev.data.__wmCdrm) return;
            if (ev.data.__wmCdrm === 'start' && !cdrm.on) window.__wmCdrm.start();
            if (ev.data.__wmCdrm === 'stop' && cdrm.on) window.__wmCdrm.stop();
          } catch (e) {}
        }, false);
      } catch (e) {}
      cdrmDiag('sniff-cdrm-js-fix5 hook installed ' + cdrmStatus()
        + ' mseChunk=' + !!api.mseChunk + ' enabled=' + st.enabled);
      try {
        var MS = window.MediaSource || window.ManagedMediaSource;
        if (MS && MS.prototype && MS.prototype.addSourceBuffer
            && window.SourceBuffer && SourceBuffer.prototype.appendBuffer) {
          var _addSB = MS.prototype.addSourceBuffer;
          MS.prototype.addSourceBuffer = function (mime) {
            var sb = _addSB.apply(this, arguments);
            try {
              sb.__wmMime = mime || '';
              cdrm.sb++;
              cdrmDiagAsync('addSourceBuffer mime=' + mime + ' ' + cdrmStatus());
            } catch (e) {}
            return sb;
          };
          var _append = SourceBuffer.prototype.appendBuffer;
          SourceBuffer.prototype.appendBuffer = function (data) {
            // fix5: page first, exactly as if no hook existed.
            // Original buffer is never read, copied or mutated
            // before this returns; capture is queued afterwards
            // and fully try/caught so it can never throw or delay.
            var result = _append.apply(this, arguments);
            try {
              cdrm.queue.push({ mime: this.__wmMime || '', seq: ++cdrm.seq,
                                data: data, wasOn: cdrm.on });
              cdrmPump();
            } catch (e) {}
            return result;
          };
        } else {
          cdrmDiag('no MSE in this frame ' + cdrmStatus());
        }
      } catch (e) { cdrmDiag('hook fail ' + e); }
    }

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
      // tg-stream-fix1: prefer remembered stream URL, else blob src
      // itself (page fetch can read both, native cannot).
      if (isTg) return st.tgUrl || v.currentSrc || v.src || '';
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
      // tg-early-fix1: TG viewer + stream load can take far longer
      // than 15s after the tap; keep the gesture window open there.
      return (now() - st.gestureAt) < (isTg ? 90000 : 15000);
    }

    // sniff-intro-fix1: page meta / TG message text for intro area
    function metaVal(sel) {
      try { var m = document.querySelector(sel); return m ? (m.getAttribute('content') || '').trim() : ''; } catch (e) { return ''; }
    }
    function cleanText(t, cap) {
      return String(t || '').replace(/\s+/g, ' ').trim().slice(0, cap || 800);
    }
    // sniff-intro-fix2: borrow TG catalog parsing (main.go/media.go):
    // title cleanup, episode range, intro fields, hashtag filtering.
    function cnNum(t) {
      if (/^\d+$/.test(t)) return parseInt(t, 10);
      var d = {'零':0,'〇':0,'一':1,'二':2,'三':3,'四':4,'五':5,'六':6,'七':7,'八':8,'九':9};
      var n = 0, cur = 0;
      for (var i = 0; i < t.length; i++) {
        var c = t[i];
        if (d[c] !== undefined) cur = d[c];
        else if (c === '十') { n += (cur || 1) * 10; cur = 0; }
        else if (c === '百') { n += (cur || 1) * 100; cur = 0; }
      }
      return n + cur;
    }
    function epLabel(text) {
      var m = text.match(/[【\[]\s*第\s*([\d一二三四五六七八九十百零〇]+)\s*[集话話]\s*[】\]]/)
        || text.match(/第\s*([\d一二三四五六七八九十百零〇]+)\s*[集话話]/);
      if (m) { var n = cnNum(m[1]); if (n > 0) return '第' + n + '集'; }
      m = text.match(/S\s*\d+\s*E\s*(\d+)/i);
      if (m) return '第' + parseInt(m[1], 10) + '集';
      m = text.match(/(\d{1,3})\s*[-~到至]\s*(\d{1,3})\s*(?:[集话話]|合集|全集)/);
      if (m) return '第' + m[1] + '-' + m[2] + '集';
      if (text.indexOf('上集') >= 0) return '上集';
      if (text.indexOf('下集') >= 0) return '下集';
      return '';
    }
    function cleanTitle(t) {
      t = cleanText(t, 160).replace(/^【[^】]*】\s*/, '');
      var idx = t.indexOf('#');
      if (idx > 0) t = t.slice(0, idx).replace(/[_\-,，、\s]+$/, '');
      t = t.replace(/第\s*([\d一二三四五六七八九十百零〇]+)\s*([集话話])/g, '第$1$2');
      return t.trim();
    }
    function extractField(text, keys) {
      var stop = '片名|名称|标题|剧名|又名|主演|演员|导演|监制|类型|地区|国家|语言|年份|年代|简介|剧情简介|剧情介绍|内容简介|介绍|剧情';
      var re = new RegExp('(?:^|\\n|。|；|;)\\s*(?:' + keys + ')(?:[:：\\s]+|讲述了|叙述了|讲述|叙述)?\\s*([\\s\\S]+)$');
      var m = text.match(re);
      if (!m) return '';
      var res = m[1];
      var sm = res.match(new RegExp('\\n\\s*(?:' + stop + ')\\s*[:：]|\\n\\s*#|\\n\\s*【'));
      if (sm) res = res.slice(0, sm.index);
      return cleanText(res.split('\n#')[0], 500);
    }
    // sniff-tags-fix1: hashtags are taken ONLY from tagText,
    // which callers set to the current video message (TG) or
    // the page's own meta (web). Text found by searching other
    // messages passes tagText='' so no foreign tags are shown;
    // no current-message tags = no tag line at all.
    function parseCatalog(raw, fallbackTitle, tagText) {
      var text = String(raw || '').slice(0, 4000);
      var title = '';
      var m = text.match(/(?:片名|名称|标题|剧名)\s*[:：]\s*([^\n]+)/);
      if (m) title = cleanTitle(m[1].replace(/#/g, ''));
      if (!title) { m = text.match(/《([^》]{1,60})》/); if (m) title = cleanTitle(m[1]); }
      if (!title) {
        var lines = text.split('\n');
        for (var i = 0; i < lines.length && i < 4; i++) {
          var line = lines[i].trim();
          if (!line || line[0] === '@' || /^(主演|导演|类型|地区|语言|年份|简介)\s*[:：]/.test(line)) continue;
          var tm = line.match(/^(?:AI短剧|AI漫剧|短剧|电影|电视剧|剧集|纪录片|影视)\s*[:：]\s*(.+)$/);
          title = cleanTitle(tm ? tm[1] : line.replace(/#\S+/g, ''));
          if (title && title.length <= 60 && !/https?:|t\.me\/|telegram/i.test(title)) break;
          title = '';
        }
      }
      if (!title || /^\d+$/.test(title)) title = cleanTitle(fallbackTitle || '');
      var ep = epLabel(title) || epLabel(text.slice(0, 300));
      if (ep && title.indexOf(ep) < 0) title = title ? title + ' ' + ep : ep;
      var plot = extractField(text, '简介|剧情简介|剧情介绍|内容简介|介绍|剧情');
      if (!plot && text) {
        var valid = [];
        text.split('\n').forEach(function(l) {
          l = cleanText(l.replace(/#\S+/g, ''), 500);
          if (l) valid.push(l);
        });
        plot = valid.length > 1 ? valid.slice(1).join(' ') : (valid[0] || '');
      }
      var deny = /计划|创作者|共创|抖音|即梦|热门|推荐|全集|合集|剧集|电影|短剧|创作|成长|造梦/;
      var tags = [], seen = {};
      var tagRe = /#([^\s#\n]+)/g, tg;
      var tagSrc = (tagText == null ? text : String(tagText || ''));
      while ((tg = tagRe.exec(tagSrc)) && tags.length < 8) {
        var tag = tg[1].replace(/[_\-,，、;；.。!！?？]+$/, '');
        if (tag && !seen[tag] && !deny.test(tag) && !/^\d+$/.test(tag)) { seen[tag] = 1; tags.push(tag); }
      }
      // explicit tag line only counts from current message too
      var explicit = tagSrc ? extractField(tagSrc, '标签|Tag|tags') : '';
      if (explicit) explicit.split(/[\/\s,，、]+/).forEach(function(t) {
        t = t.replace(/^#/, '').trim();
        if (t && !seen[t] && tags.length < 8) { seen[t] = 1; tags.push(t); }
      });
      if (plot) plot = plot.replace(/(^|\n)\s*标签\s*[:：][^\n]*/g, '$1').trim();
      var fields = [];
      [['类型','类型'],['地区','地区|国家|制片国家|产地'],['语言','语言|语种'],['年份','年份|年代'],['导演','导演|监制'],['主演','主演|演员']].forEach(function(pair) {
        var val = extractField(text, pair[1]);
        if (val) fields.push(pair[0] + '：' + cleanText(val, 120));
      });
      if (tags.length) fields.push('标签：' + tags.join(' / '));
      var desc = fields.join('\n');
      if (plot) desc = desc ? desc + '\n简介：' + cleanText(plot, 700) : cleanText(plot, 800);
      return { title: cleanText(title, 160), desc: desc.slice(0, 1000), ep: ep, tags: tags.length };
    }
    // sniff-detail-ui-fix1: TG viewer overlay text is just
    // "0:01 / 46:17" + icon glyphs (descLen=24 log) - not intro.
    function stripViewerText(t) {
      return String(t || '')
        .replace(/\d{1,2}:\d{2}(?::\d{2})?\s*\/\s*\d{1,2}:\d{2}(?::\d{2})?/g, ' ')
        .replace(/[\uE000-\uF8FF\uFFFD]/g, ' ')
        .replace(/\s+/g, ' ').trim();
    }
    // sniff-clicked-fix1: tgMessageText() whole-chat search
    // removed. Intro/tags/poster come from the clicked message
    // only; nothing found there = empty, never another video's.
    function collectPoster(v, msgEl) {
      try {
        if (v && isHttp(v.poster)) return v.poster;
        // sniff-clicked-fix1: TG poster only from the clicked
        // message bubble; og:image is the site icon and the
        // largest page img is some other message's cover.
        if (!isTg) {
          var og = metaVal('meta[property="og:image"]') || metaVal('meta[name="twitter:image"]');
          if (isHttp(og)) return og;
        }
        var scope = msgEl || (isTg ? null : document);
        if (!scope) return '';
        var imgs = scope.querySelectorAll ? scope.querySelectorAll('img') : [];
        var best = '', bestArea = 0;
        for (var i = 0; i < imgs.length; i++) {
          var src = imgs[i].currentSrc || imgs[i].src || '';
          if (!isHttp(src)) continue;
          var area = (imgs[i].naturalWidth || imgs[i].width || 0) * (imgs[i].naturalHeight || imgs[i].height || 0);
          if (area > bestArea) { bestArea = area; best = src; }
        }
        return best;
      } catch (e) { return ''; }
    }
    function collectIntro(v) {
      var title = metaVal('meta[property="og:title"]') || metaVal('meta[name="twitter:title"]');
      var desc = metaVal('meta[property="og:description"]') || metaVal('meta[name="description"]')
        || metaVal('meta[name="twitter:description"]');
      var source = metaVal('meta[property="og:site_name"]') || metaVal('meta[name="author"]');
      st._curTagText = null; // null = not TG, page meta tags ok
      try {
        if (isTg && v && v.closest) {
          // tg-list-relay-fix1: og title/desc on TG are the generic
          // site blurb, never the video intro; drop them so the
          // message text (or nothing) is what shows.
          if (/telegram/i.test(title)) title = '';
          if (/cloud-based mobile/i.test(desc)) desc = '';
          var msg = v.closest('[data-mid], .bubble, .Message, .message');
          var mt = msg ? String(msg.innerText || msg.textContent || '').slice(0, 4000) : '';
          // sniff-tags-fix1: current message = the bubble holding
          // the video, else the message the user just tapped.
          // Whole-chat search removed (sniff-clicked-fix1):
          // it picked other videos' captions for intro/tags.
          var curText = stripViewerText(mt).length >= 10 ? mt : '';
          if (!curText && st.tgIntent && (now() - st.tgIntent.at) < 120000 && st.tgIntent.raw) {
            curText = st.tgIntent.raw;
            if (stripViewerText(mt).length < 30) mt = curText;
          }
          // sniff-clicked-fix1: intro follows the clicked
          // message only. No whole-page search fallback: if
          // the clicked bubble/intent has no text, desc stays
          // empty instead of borrowing another video's intro.
          desc = curText || '';
          st._curTagText = curText;
          st._curMsgEl = msg || null;
          var head = document.querySelector('.chat-info .title, .topbar .title, [class*="ChatInfo"] h3, header h3');
          if (head && cleanText(head.innerText, 80)) source = cleanText(head.innerText, 80);
          if (!title || /telegram/i.test(title)) title = source || title;
        }
      } catch (e) {}
      if (!desc && !isTg) {
        try {
          var ps = document.querySelectorAll('article p, main p, .description, [class*="desc"]');
          for (var i = 0; i < ps.length && desc.length < 200; i++) {
            var pt = cleanText(ps[i].innerText || ps[i].textContent, 400);
            if (pt.length > 20) desc = desc ? desc + ' ' + pt : pt;
          }
        } catch (e) {}
      }
      if (!title) {
        try { var h1 = document.querySelector('h1'); if (h1) title = cleanText(h1.innerText, 120); } catch (e) {}
      }
      var cat = parseCatalog(desc, title,
        st._curTagText == null ? desc : st._curTagText);
      var finalDesc = cat.desc || cleanText(desc, 800);
      if (stripViewerText(finalDesc).length < 10) finalDesc = '';
      return { title: cat.title || cleanText(title, 160), desc: finalDesc, source: cleanText(source, 80), poster: collectPoster(v, isTg ? (st._curMsgEl || null) : null)
        || (isTg && st.tgIntent && (now() - st.tgIntent.at) < 120000 ? (st.tgIntent.poster || '') : '') };
    }

    // sniff-main-fix1: ads are short/muted/small or ad-hosted;
    // main video is large, visible, longer. Never auto-handoff.
    function isAdVideo(v, url) {
      if (isAdUrl(url)) return true;
      var d = (isFinite(v.duration) && v.duration > 0) ? v.duration : 0;
      var r = v.getBoundingClientRect ? v.getBoundingClientRect() : {width:0,height:0};
      var small = r.width > 0 && (r.width < 320 || r.height < 180);
      // sniff-main-fix2: 2-3s previews/loops are not main video
      if (d > 0 && d < 15) return true;
      if (d > 0 && d < 45 && (v.muted || small || v.loop || v.autoplay)) return true;
      if (small && v.muted && v.autoplay) return true;
      return false;
    }
    function mainScore(v) {
      var r = v.getBoundingClientRect ? v.getBoundingClientRect() : {width:0,height:0};
      var d = (isFinite(v.duration) && v.duration > 0) ? v.duration : 0;
      var score = Math.min(r.width * r.height / 10000, 200);
      if (d >= 120) score += 100; else if (d >= 45) score += 40;
      if (!v.muted) score += 20;
      if (v.currentSrc && /^blob:/i.test(v.currentSrc)) score += 30; // MSE main
      return score;
    }
    // tg-takeover-fix1: notify from stream address + tapped
    // message alone, without waiting for a playable <video>.
    // Web page spinning no longer means sniff silence: user can
    // open the sniff list and relay-play while web still loads.
    function tgTakeover() {
      try {
        if (!isTg || !st.enabled) return false;
        scanPerfStream();
        var intent = st.tgIntent;
        // sniff-clicked-fix1: sniff only the video the user
        // tapped. Viewer open / page autoplay alone no longer
        // notifies; a fresh tapped-message intent is required.
        if (!intent || (now() - intent.at) > 120000) return false;
        var viewer = document.querySelector('[class*="media-viewer"], [class*="MediaViewer"], [class*="mediaViewer"], [class*="Media-viewer"]');
        var vs = viewer ? viewer.querySelectorAll('video') : document.querySelectorAll('video');
        if (!vs.length) vs = document.querySelectorAll('video');
        var v = null, bestArea = -1;
        for (var i = 0; i < vs.length; i++) {
          var r = vs[i].getBoundingClientRect ? vs[i].getBoundingClientRect() : {width:0,height:0};
          var area = r.width * r.height;
          if (area > bestArea) { bestArea = area; v = vs[i]; }
        }
        var url = st.tgUrl || (v ? (v.currentSrc || v.src || '') : '');
        // sniff-clicked-fix2: clicked but web still spinning and
        // no stream address yet: log once per tap so the next
        // spider-debug shows intent-without-stream vs no intent.
        if (!url || tgBlobWait(url)) {
          // sniff-clicked-fix3: viewer=false + no stream means
          // WebK never started loading (tap on caption / viewer
          // not opened / spinning before request). Kick the
          // tapped video itself so stream/hls request fires.
          try {
            var iv = st.tgIntentVideo;
            if (iv && iv.paused && (!st.tgKickAt || st.tgKickAt < intent.at)) {
              st.tgKickAt = now();
              var pr = iv.play && iv.play();
              if (pr && pr.catch) pr.catch(function () {});
            }
          } catch (e) {}
          if (st.tgHlsUrl) { tgResolveHls(st.tgHlsUrl); try { setTimeout(function () { if (!st.tgUrl) tgResolveHls(st.tgHlsUrl); }, 4500); } catch (e) {} }
          if (!st.tgDiagAt || st.tgDiagAt < intent.at) {
            st.tgDiagAt = now();
            var _vc = 0, _pc = 0;
            try { _vc = document.querySelectorAll('video').length; } catch (e) {}
            try { _pc = performance.getEntriesByType('resource').filter(function (e) { return /stream\/|hls/.test(e.name || ''); }).length; } catch (e) {}
            try { if (api.sniffDiag) api.sniffDiag('waiting-stream blob=' + /^blob:/i.test(url || '') + ' viewer=' + !!viewer + ' videos=' + _vc + ' perfStream=' + _pc + ' hls=' + !!st.tgHlsUrl); } catch (e) {}
          }
          return false;
        }
        var d = (v && isFinite(v.duration) && v.duration > 0) ? v.duration : 0;
        if (d > 0 && d < 15) return false; // known short preview
        var intro = v ? collectIntro(v) : { title: '', desc: '', source: '', poster: '' };
        // sniff-clicked-fix1: clicked message wins for
        // title/intro/poster; page-derived values only fill
        // gaps when the tapped message itself had none.
        if (intent.title) intro.title = intent.title;
        if (intent.desc) intro.desc = intent.desc;
        if (intent.poster) intro.poster = intent.poster;
        var payload = {
          url: url, page: location.href, ua: navigator.userAgent,
          cookie: (document.cookie || '').substring(0, 4096),
          title: intro.title || document.title || '', desc: intro.desc || '',
          source: intro.source || '', vw: v ? (v.videoWidth || 0) : 0,
          vh: v ? (v.videoHeight || 0) : 0,
          pos: 0, dur: d ? Math.round(d * 1000) : 0,
          poster: intro.poster || '', mime: '', tg: 1, early: 1, score: 160
        };
        st.notified = st.notified || {};
        var t = now(), prevN = st.notified[url];
        var improved = prevN && ((prevN.dur === 0 && payload.dur > 0)
          || (payload.desc || '').length > (prevN.descLen || 0) + 20);
        if (prevN && !improved && (t - prevN.t) < 120000) return false;
        st.notified[url] = { t: t, dur: payload.dur, descLen: (payload.desc || '').length };
        var r = '';
        try { r = api.notify ? api.notify(JSON.stringify(payload)) : ''; } catch (e) { r = ''; }
        if (r === 'ok') { st.last = url; st.lastTs = t; return true; }
        return false;
      } catch (e) { return false; }
    }

    function handoff(v) {
      // sniff-cdrm-js-fix3: cctv/cntv 不拦 play()，原始网页播放
      // 照常；原生转发只从嗅探列表/菜单手动触发，失败回网页。
      if (isCctv) return false;
      if (!v || v.tagName !== 'VIDEO') return false;
      if (!st.enabled) return false;
      // sniff-main-fix3: clicked main video often starts >3s after tap
      // (TG viewer) or duration unknown at play(); long+large = main
      var _d = (isFinite(v.duration) && v.duration > 0) ? v.duration : 0;
      var _r = v.getBoundingClientRect ? v.getBoundingClientRect() : {width:0,height:0};
      // tg-early-fix1: TG viewer video is large+unmuted long before
      // duration/metadata arrive (web buffers first, notify was 49s
      // late); treat that as main so we hint at tap time, not after
      // the page has already loaded the video.
      var _main = _r.width >= 300 && _r.height >= 160
        && ((_d >= 45) || (isTg && !v.muted && (_d === 0 || _d >= 45)
            && (v.videoWidth || 0) >= 640 && _r.width >= 340));
      // tg-takeover-fix1: user tapped this message and a TG
      // stream/blob address exists: that is the main video even
      // if the viewer is still spinning (paused, readyState 0,
      // videoWidth/duration still 0). Known short dur still
      // blocked by isAdVideo below.
      if (isTg && st.tgIntent && (now() - st.tgIntent.at) < 120000
          && (st.tgUrl || /^blob:/i.test(v.currentSrc || v.src || ''))) _main = true;
      // sniff-clicked-fix1: TG sniff is the tapped video only;
      // autoplay/preview/main-looking videos the user did not
      // tap never notify.
      if (isTg && (!st.tgIntent || (now() - st.tgIntent.at) > 120000)) return false;
      if (!_main && !userWants() && !st.auto) return false;
      var url = pick(v);
      if (!url) return false;
      if (tgBlobWait(url)) return false; // tg-takeover-fix2
      if (!isTg && /^(blob|data|file|about):/i.test(url)) return false;
      if (url === location.href) return false;

      var t = now();
      if (url === st.last && (t - st.lastTs) < 4000) return false;
      var n = st.tries[url] || 0;
      if (n >= 2 && !_main) return false;
      st.tries[url] = n + 1;

      // sniff-main-fix3: no TG exemption, short previews blocked everywhere
      if (isAdVideo(v, url)) return false;
      var intro = collectIntro(v);
      // sniff-clicked-fix1: clicked message wins here too
      if (isTg && st.tgIntent) {
        if (st.tgIntent.title) intro.title = st.tgIntent.title;
        if (st.tgIntent.desc) intro.desc = st.tgIntent.desc;
        if (st.tgIntent.poster) intro.poster = st.tgIntent.poster;
      }
      var payload = {
        url: url,
        page: location.href,
        ua: navigator.userAgent,
        cookie: (document.cookie || '').substring(0, 4096),
        title: intro.title || document.title || '',
        desc: intro.desc,
        source: intro.source,
        vw: v.videoWidth || 0,
        vh: v.videoHeight || 0,
        pos: Math.max(0, Math.round((v.currentTime || 0) * 1000)),
        dur: (isFinite(v.duration) && v.duration > 0) ? Math.round(v.duration * 1000) : 0,
        poster: isHttp(v.poster) ? v.poster : (intro.poster || ''),
        mime: (v.getAttribute ? (v.getAttribute('type') || '') : ''),
        tg: isTg ? 1 : 0
      };

      payload.score = Math.round(mainScore(v));
      // sniff-main-fix2: dedupe repeated notify for same video
      st.notified = st.notified || {};
      // tg-early-fix1: early hint may carry dur=0/desc='' (metadata
      // and caption not in DOM yet); allow one update notify when
      // duration or a real description shows up, so list meta and
      // intro fill in instead of staying empty (descLen=0 log).
      var prevN = st.notified[url];
      var improved = prevN && ((prevN.dur === 0 && payload.dur > 0)
        || (payload.desc || '').length > (prevN.descLen || 0) + 20);
      if (prevN && !improved && (t - prevN.t) < 120000) return false;
      st.notified[url] = { t: t, dur: payload.dur, descLen: (payload.desc || '').length };
      // sniff-main-fix1: hint only, web keeps playing; user opens
      // sniff list manually to play in media3.
      var r = '';
      try { r = api.notify ? api.notify(JSON.stringify(payload)) : ''; } catch (e) { r = ''; }
      if (r === 'ok') { st.last = url; st.lastTs = t; }
      return false;
    }

    /* 拦在 play() 之前：用户一点播放，直接交给 Media3，页面里不会先响一下 */
    try {
      var _play = HTMLMediaElement.prototype.play;
      HTMLMediaElement.prototype.play = function () {
        try {
          if (this.tagName === 'VIDEO' && handoff(this)) {
            if (isCdrm(pick(this))) {
              /* sniff-cdrm-js: 放行页面播放，MSE 才有解扰数据 */
            } else {
              return Promise.resolve();
            }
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
        // sniff-main-fix3: retry when duration/size known
        v.addEventListener('loadedmetadata', function () { if (!v.paused) handoff(v); }, true);
        v.addEventListener('canplay', function () { if (!v.paused) handoff(v); }, true);
        v.addEventListener('playing', function () { handoff(v); }, true);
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
    // tg-early-fix1: events alone miss TG main video when play()
    // fires before duration/size are known and no further event
    // comes until buffering ends. Poll visible videos 1/s; handoff
    // dedupes, short previews stay blocked by isAdVideo/bridge.
    try {
      setInterval(function () {
        try {
          // tg-takeover-fix1: poll takeover while web spins;
          // paused/readyState-0 TG viewer video still counts.
          if (isTg) tgTakeover();
          var vs = document.querySelectorAll('video');
          for (var i = 0; i < vs.length; i++) {
            var v = vs[i];
            var _pr = v.getBoundingClientRect ? v.getBoundingClientRect() : {width:0};
            if (!v.paused || (isTg && _pr.width >= 300)) { watch(v); handoff(v); }
          }
        } catch (e) {}
      }, 1000);
    } catch (e) {}
  } catch (e) {}
})();
