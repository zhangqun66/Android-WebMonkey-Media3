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
        var _intentHandler = function (ev) {
          try {
            var t = ev.target;
            if (!t || !t.closest) return;
            var msg = t.closest('[data-mid]') || t.closest('.bubble, .Message, .message');
            var viewer = t.closest('[class*="media-viewer"], [class*="MediaViewer"]');
            if (!msg && !viewer) return;
            var scope = msg || viewer;
            var hasMedia = !!(scope.querySelector && scope.querySelector('video, img, [class*="media"], [class*="Media"]'));
            if (!hasMedia && !viewer) return;
            var raw = msg ? String(msg.innerText || msg.textContent || '').slice(0, 4000) : '';
            var cat = raw ? parseCatalog(raw, '', raw) : { title: '', desc: '' };
            // sniff-tags-fix1: raw is THIS tapped message only;
            // keep it so tags/intro never come from another message.
            var _mid = msg && msg.getAttribute ? (msg.getAttribute('data-mid') || '') : '';
            var _prev = st.tgIntent;
            // sniff-newclick-fix1: tapping a DIFFERENT message must
            // replace the candidate. Old tgUrl stayed pinned, the
            // takeover re-notified the old video (deduped), and
            // scanPerfStream kept refreshing the old docId from
            // still-downloading segments, so the new clicked video
            // was never sniffed. Drop the old stream address and
            // exclude its docId until the new stream appears.
            // sniff-newclick-fix2: pointerdown fires before click for
            // the same tap; do not let the second event reset intent
            // and clear the exclusion of the previous video.
            var _same = !!(_prev && ((_mid && _prev.mid && _mid === _prev.mid)
              || (raw && _prev.raw && raw === _prev.raw)));
            if (_same && (now() - _prev.at) < 2000) return;
            // Only a positively-same message (or a tap inside the
            // viewer) keeps the old candidate. A chat tap whose
            // mid/raw could not be compared is a NEW video: fix1
            // treated it as same, old tgUrl stayed and its segments
            // kept refreshing tgUrlAt, so takeover re-notified the
            // old video (deduped) and the new one never appeared.
            var _different = !_prev || (!!msg && !_same);
            if (_different && st.tgUrl) {
              st.tgExcludeDoc = tgDocId(st.tgUrl) || '';
              st.tgUrl = ''; st.tgUrlAt = 0;
              st.tgBlobUrl = ''; st.tgBlobAt = 0;
            } else if (!_different && _same) {
              st.tgExcludeDoc = '';
            }
            // sniff-fix5: user taps the meta post (rawLen hundreds)
            // then the bare video (rawLen=6); intent was overwritten
            // by the bare tap and intro came out empty. Keep the
            // strongest recent meta text on this page as fallback.
            if (raw.length >= 60 && (/(片名|简介|剧情|主演|导演|类型|地区|年份)\s*[:：]/.test(raw)
                || /《[^》]{2,60}》/.test(raw))) {
              st.tgMetaRaw = raw; st.tgMetaAt = now();
            }
            st.tgIntent = { at: now(), title: cat.title || '', desc: cat.desc || '',
                            raw: raw, mid: _mid,
                            poster: collectPoster(null, msg) || '' };
            // sniff-newclick-fix2: performance resource buffer
            // (default 150) fills during the first video; entries
            // for the second clicked video are then never recorded
            // and scanPerfStream only ever sees the old stream.
            // Clear it on a new tap so the new stream is recorded.
            if (_different) { try { performance.clearResourceTimings(); } catch (e) {} }
            try { if (api.sniffDiag) api.sniffDiag('intent diff=' + _different + ' mid=' + !!_mid + ' rawLen=' + raw.length + ' excl=' + !!st.tgExcludeDoc); } catch (e) {}
            try { setTimeout(function () { tgTakeover(); }, 300); } catch (e) {}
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
    // sniff-episodes-fix4: a page/album with 10 videos only ever
    // notified the tapped one -- remember() kept a single tgUrl
    // and scanPerfStream took one entry, so the other videos on
    // the page never reached 分集 (log episodes=1). Keep every
    // distinct docId stream seen on this page (preload/fetch/
    // perf) so they can ride the notify payload as episodes
    // under the current meta. Candidate logic is unchanged.
    function recordStream(u) {
      try {
        if (!u || (u.indexOf('/stream/') < 0 && u.indexOf('/hls_stream/') < 0)) return;
        var doc = tgDocId(u) || u;
        st.tgStreams = st.tgStreams || {};
        st.tgStreamOrder = st.tgStreamOrder || [];
        if (!st.tgStreams[doc]) {
          st.tgStreams[doc] = u;
          st.tgStreamsAt = st.tgStreamsAt || {};
          st.tgStreamsAt[doc] = now();
          st.tgStreamOrder.push(doc);
          while (st.tgStreamOrder.length > 30) {
            var _old = st.tgStreamOrder.shift();
            delete st.tgStreams[_old];
            if (st.tgStreamsAt) delete st.tgStreamsAt[_old];
          }
        }
      } catch (e) {}
    }
    function collectEpisodes(currentUrl, intro) {
      var eps = [], seen = {};
      try {
        var pushEp = function (u) {
          if (!u || seen[u] || /^blob:/i.test(u) || eps.length >= 20) return;
          seen[u] = 1;
          eps.push({ url: u, title: (intro && intro.title) || '',
            desc: (intro && intro.desc) || '',
            source: (intro && intro.source) || '', dur: 0, poster: '' });
        };
        if (isTg) {
          scanPerfStream();
          // sniff-fix5: sibling videos already loaded in DOM carry
          // their stream src even if perf buffer was cleared.
          try {
            var dvs = document.querySelectorAll('video');
            for (var di = 0; di < dvs.length; di++) {
              var du = dvs[di].currentSrc || dvs[di].src || '';
              try { if (du) du = new URL(du, location.href).href; } catch (e) {}
              recordStream(du);
            }
          } catch (e) {}
          var order = st.tgStreamOrder || [];
          // Only streams seen around this tap belong to the
          // current page/album; an earlier series tapped minutes
          // ago must not ride along as episodes.
          var since = (st.tgIntent && (now() - st.tgIntent.at) < 120000)
            ? st.tgIntent.at - 180000 : now() - 300000;
          for (var i = 0; i < order.length; i++) {
            var at = st.tgStreamsAt ? (st.tgStreamsAt[order[i]] || 0) : 0;
            if (at && at < since && st.tgStreams[order[i]] !== currentUrl) continue;
            pushEp(st.tgStreams[order[i]]);
          }
          pushEp(currentUrl);
        } else {
          var vs = document.querySelectorAll('video');
          for (var j = 0; j < vs.length; j++) {
            var u = vs[j].currentSrc || vs[j].src || '';
            if (isHttp(u) && (RE_MANIFEST.test(u) || RE_FILE.test(u))) pushEp(u);
          }
          pushEp(currentUrl);
        }
      } catch (e) {}
      return eps;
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
        // sniff-newclick-fix1: old video segments still downloading
        // must not resurrect the replaced candidate.
        if (_doc && st.tgExcludeDoc && _doc === st.tgExcludeDoc
            && st.tgIntent && (now() - st.tgIntent.at) < 120000
            && (!st.tgIntent.doc || st.tgIntent.doc !== _doc)) return;
        if (_doc && st.tgExcludeDoc && _doc !== st.tgExcludeDoc) st.tgExcludeDoc = '';
        recordStream(u); // sniff-episodes-fix4: sibling episodes
        if (_doc && st.tgUrl && tgDocId(st.tgUrl) === _doc) {
          st.tgUrlAt = now(); return;
        }
        var _new = st.tgUrl !== u;
        st.tgUrl = u; st.tgUrlAt = now(); st.tgBlobAt = 0; st.tgBlobUrl = '';
        // tg-takeover-fix1: stream address appearing IS the sniff
        // signal. Do not wait for the page video to buffer/metadata
        // (web spinning = no notify). If the user just tapped a
        // message or the viewer is open, hint right now.
        if (_new) { try { setTimeout(function () { tgTakeover(); }, 0); } catch (e) {} }
        return;
      }
      // sniff-fix6: HLS-type TG video spinning in web: only the
      // hls/<enc> playlist request ever appears, no /stream/ and
      // no hls_stream segment until hls.js parses it, so waiting
      // url=false forever. Fetch the playlist in page context
      // (SW serves it), pull the hls_stream whole-file address
      // out and remember that; relay range-fetches it as before.
      if (isTg && u.indexOf('/hls/') >= 0) { resolveHls(u); return; }
      if (!RE_MANIFEST.test(u) && !RE_FILE.test(u)) return;
      st.net.push({ u: u, t: now(), m: RE_MANIFEST.test(u) ? 1 : 0 });
      while (st.net.length > 16) st.net.shift();
    }

    // sniff-fix6: see remember() hls/ branch. Async, deduped per
    // playlist for 15s, never blocks stream-type sniffing.
    function resolveHls(u) {
      try {
        st.tgHlsAt = st.tgHlsAt || {};
        if (st.tgHlsAt[u] && (now() - st.tgHlsAt[u]) < 15000) return;
        st.tgHlsAt[u] = now();
        var ctl = null, timer = 0;
        try { ctl = new AbortController(); timer = setTimeout(function () { try { ctl.abort(); } catch (e) {} }, 20000); } catch (e) {}
        fetch(u, ctl ? { signal: ctl.signal } : undefined).then(function (r) {
          return r && r.ok ? r.text() : '';
        }).then(function (txt) {
          try { if (timer) clearTimeout(timer); } catch (e) {}
          if (!txt) return;
          var lines = String(txt).split(/\r?\n/);
          for (var i = 0; i < lines.length; i++) {
            var ln = lines[i].trim();
            if (!ln || ln.charAt(0) === '#') continue;
            var seg = ln;
            try { seg = new URL(ln, u).href; } catch (e) {}
            if (seg.indexOf('/hls_stream/') >= 0 || seg.indexOf('/stream/') >= 0) {
              try { if (api.sniffDiag) api.sniffDiag('sniff-fix6 hls resolved seg=true'); } catch (e) {}
              remember(seg);
              return;
            }
            if (seg.indexOf('/hls/') >= 0 || seg.indexOf('hls_quality') >= 0) {
              resolveHls(seg); return;
            }
          }
          try { if (api.sniffDiag) api.sniffDiag('sniff-fix6 hls resolved seg=false lines=' + lines.length); } catch (e) {}
        }).catch(function (e) {
          try { if (timer) clearTimeout(timer); } catch (e2) {}
          try { if (api.sniffDiag) api.sniffDiag('sniff-fix6 hls resolve fail'); } catch (e2) {}
        });
      } catch (e) {}
    }

    // tg-takeover-fix2: early takeover grabbed the blob: src before
    // the service-worker /stream/ address was seen; relay fetch of
    // a MediaSource blob fails at start=0 (blob=true log, then
    // BAD_HTTP_STATUS). Stream requests made by the <video>
    // element itself bypass fetch/XHR hooks, so also scan
    // performance resource entries for /stream/.
    function scanPerfStream() {
      if (!isTg) return;
      try { performance.setResourceTimingBufferSize(1000); } catch (e) {}
      try {
        var es = performance.getEntriesByType('resource');
        // sniff-newclick-fix1: newest entry is often a segment of
        // the PREVIOUS video still downloading; returning on it
        // starved the new clicked video. Walk all entries, skip
        // the excluded old docId and anything started before the
        // fresh tap, take the newest qualifying stream.
        var _fresh = st.tgIntent && (now() - st.tgIntent.at) < 120000;
        // sniff-episodes-fix4: page preloads of the other videos
        // in this album/page are already in the perf buffer;
        // collect every distinct docId (except the excluded
        // previous video) for 分集, candidate pick below as before.
        for (var k = 0; k < es.length; k++) {
          var ku = es[k] && es[k].name;
          if (!ku || (ku.indexOf('/stream/') < 0 && ku.indexOf('/hls_stream/') < 0)) continue;
          if (_fresh && st.tgExcludeDoc && tgDocId(ku) === st.tgExcludeDoc) continue;
          recordStream(ku);
        }
        for (var i = es.length - 1; i >= 0; i--) {
          var u = es[i] && es[i].name;
          // sniff-fix6: hls/ playlist entry counts too (remember
          // resolves it to the hls_stream address); without this
          // an HLS video whose playlist bypassed fetch/XHR hooks
          // was never seen while the web viewer spun.
          if (!u || (u.indexOf('/stream/') < 0 && u.indexOf('/hls_stream/') < 0
              && u.indexOf('/hls/') < 0)) continue;
          if (_fresh && st.tgExcludeDoc && tgDocId(u) === st.tgExcludeDoc) continue;
          if (_fresh && es[i].startTime && performance.timeOrigin
              && (performance.timeOrigin + es[i].startTime) < st.tgIntent.at - 2000) continue;
          remember(u); break;
        }
        // sniff-newclick-fix2: keep room for the next video's
        // stream entries; a full buffer silently drops them.
        if (es.length > 120) { try { performance.clearResourceTimings(); } catch (e) {} }
      } catch (e) {}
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

    // sniff-direct-fix1: menu switch, live-read via bridge so
    // toggling needs no page reload. On = tapped video goes
    // straight to the sniff media3 player; off = hint + list.
    function directOn() {
      try { return !!(api.directPlay && api.directPlay()); }
      catch (e) { return false; }
    }
    function maybeDirect(payload, v) {
      try {
        if (!directOn() || !payload || !payload.url) return false;
        st.directLaunched = st.directLaunched || {};
        var t = now(), prev = st.directLaunched[payload.url];
        if (prev && (t - prev) < 120000) return false;
        // sniff-direct-fix2: early notify fires before the TG
        // service worker is serving ranges; launching at once
        // (and pausing the page video) starved the relay fetch.
        // Coalesce rapid taps, give the page a moment to start
        // downloading, and mute instead of pausing so the SW
        // keeps fetching. One launch per burst, latest tap wins.
        // sniff-direct-fix3: no global cooldown here. It blocked
        // the second tapped video (notify dedupe then suppresses
        // re-notify for 120s, so direct never recovered). The
        // 2.5s pending timer already coalesces rapid taps and
        // the per-url check above stops relaunching the same one.
        // sniff-direct-fix4: a fixed 2.5s delay is not proof the
        // TG service worker is serving ranges yet. Launching
        // while the page video is still spinning (readyState 0,
        // currentTime 0) made relay fetches time out / fail,
        // while list play later worked. Wait until the page
        // video itself has data (or ~15s cap), latest tap wins.
        if (!st.directPending || st.directPending.payload.url !== payload.url) {
          st.directTries = 0;
        }
        st.directPending = { payload: payload, v: v };
        if (st.directTimer) return true;
        var directTick = function () {
          st.directTimer = null;
          var pend = st.directPending;
          if (!pend || !directOn()) { st.directPending = null; return; }
          var pv = pend.v;
          // sniff-fetch-fix2: pend.v can be a stale element TG
          // already replaced with its viewer video; its
          // readyState stays 0, so direct waited the full 15s
          // cap (log 15:22:38 notify -> 15:22:59 register) and
          // launched after the page/SW had gone quiet, then
          // relay fetch start=0 aborted/failed. Any large page
          // video with data proves the SW is serving ranges.
          var ready = !pv || (pv.readyState >= 2)
            || ((pv.currentTime || 0) > 0.5)
            || (pend.payload.dur > 0);
          if (!ready) {
            try {
              var vs = document.querySelectorAll('video');
              for (var i = 0; i < vs.length; i++) {
                var vv = vs[i];
                if (vv.getBoundingClientRect
                    && vv.getBoundingClientRect().width < 300) continue;
                if (vv.readyState >= 2 || (vv.currentTime || 0) > 0.5) {
                  ready = true; break;
                }
              }
            } catch (e) {}
          }
          // sniff-fix5: 15s cap launched at notify+17s (log
          // 16:10:49 -> 16:11:06) after page/SW went quiet and
          // relay never served. Cap ~6.5s total; relay foreground
          // fetch drives the SW like list play does.
          if (!ready && (st.directTries = (st.directTries || 0) + 1) < 4) {
            st.directTimer = setTimeout(directTick, 1000);
            return;
          }
          st.directPending = null;
          // sniff-fix5: payload was frozen at notify time (eps=1,
          // descLen=1, dur=0). Refresh intro/episodes/duration
          // from the page as it is NOW, and mute-play page videos
          // so the SW keeps downloading for the relay.
          try {
            var bv = pend.v, bvs = document.querySelectorAll('video'), ba = 0;
            for (var bi = 0; bi < bvs.length; bi++) {
              var br = bvs[bi].getBoundingClientRect ? bvs[bi].getBoundingClientRect() : {width:0,height:0};
              if (br.width * br.height > ba) { ba = br.width * br.height; bv = bvs[bi]; }
              try { bvs[bi].muted = true; } catch (e) {}
            }
            if (bv) {
              try { bv.muted = true; var pp = bv.play && bv.play(); if (pp && pp.catch) pp.catch(function(){}); } catch (e) {}
              var ri = collectIntro(bv, pend.payload.url);
              if ((ri.desc || '').length > (pend.payload.desc || '').length) pend.payload.desc = ri.desc;
              if (ri.title && (!pend.payload.title || pend.payload.title.length < 5)) pend.payload.title = ri.title;
              if (ri.source && !pend.payload.source) pend.payload.source = ri.source;
              if (!pend.payload.dur && isFinite(bv.duration) && bv.duration > 0)
                pend.payload.dur = Math.round(bv.duration * 1000);
              var reps = collectEpisodes(pend.payload.url,
                { title: pend.payload.title, desc: pend.payload.desc, source: pend.payload.source });
              if (reps && reps.length > ((pend.payload.eps || []).length)) pend.payload.eps = reps;
            }
            try { if (api.sniffDiag) api.sniffDiag('direct launch eps=' + ((pend.payload.eps || []).length)
              + ' descLen=' + ((pend.payload.desc || '').length) + ' tries=' + (st.directTries || 0)); } catch (e) {}
          } catch (e) {}
          var r = '';
          try { r = api.play ? api.play(JSON.stringify(pend.payload)) : ''; } catch (e) {}
          if (r !== 'ok') return;
          st.directLaunched[pend.payload.url] = now();
          st.directLastAt = now();
          try {
            if (pend.v) pend.v.muted = true;
            var mvs = document.querySelectorAll('video');
            for (var mi = 0; mi < mvs.length; mi++) mvs[mi].muted = true;
          } catch (e) {}
        };
        st.directTimer = setTimeout(directTick, 2500);
        return true;
      } catch (e) { return false; }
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
    function tgMessageText(v) {
      // The clicked message caption is NOT inside the media viewer;
      // search the chat DOM for the best message body instead.
      var best = '', bestScore = 0;
      var sels = '[data-mid], .bubble, .Message, .message, [class*="message-content"], [class*="MessageContent"], [class*="text-content"], [class*="caption"], [class*="Caption"]';
      var nodes = document.querySelectorAll(sels);
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        if (el.closest && el.closest('[class*="media-viewer"], [class*="MediaViewer"], [class*="chat-list"], [class*="ChatList"]')) continue;
        var raw = String(el.innerText || el.textContent || '').slice(0, 4000);
        var clean = stripViewerText(raw);
        if (clean.length < 30) continue;
        var score = Math.min(clean.length, 800);
        if (/片名|简介|剧情|主演|导演|类型|地区|年份/.test(clean)) score += 600;
        if (/#\S+/.test(clean)) score += 80;
        if (/《[^》]{2,60}》/.test(clean)) score += 200;
        // chat-list rows / many timestamps = not a message body
        if ((clean.match(/\d{1,2}:\d{2}/g) || []).length > 3) score -= 500;
        if (score > bestScore) { bestScore = score; best = raw; }
      }
      return bestScore >= 120 ? best : '';
    }
    function collectPoster(v, msgEl) {
      try {
        if (v && isHttp(v.poster)) return v.poster;
        var og = metaVal('meta[property="og:image"]') || metaVal('meta[name="twitter:image"]');
        if (isHttp(og)) return og;
        var scope = msgEl || document;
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
    // sniff-intro-only-fix1: intro text only, sniff notify/list
    // untouched. A tapped-message caption may only describe the
    // docId it was first bound to; another video gets its own
    // bubble text or an empty intro, never the previous caption.
    function intentDocOk(urlHint) {
      var it = st.tgIntent;
      if (!it || !it.doc) return true;
      var doc = tgDocId(urlHint || st.tgUrl || '');
      return !doc || doc === it.doc;
    }
    function collectIntro(v, urlHint) {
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
          // tgMessageText() searches the whole chat and can pick
          // a different video's caption, so its text may fill the
          // intro but must never supply tags.
          var curText = stripViewerText(mt).length >= 10 ? mt : '';
          if (!curText && st.tgIntent && (now() - st.tgIntent.at) < 120000
              && st.tgIntent.raw && intentDocOk(urlHint)) {
            curText = st.tgIntent.raw;
            var _idoc = tgDocId(urlHint || '');
            if (_idoc && !st.tgIntent.doc) st.tgIntent.doc = _idoc;
            if (stripViewerText(mt).length < 30) mt = curText;
          }
          // sniff-yunshui-fix1: intro empty (descLen=0) when the
          // tapped bubble text was not captured at click time.
          // Re-read the SAME message by data-mid, else the media
          // viewer's own caption (current video only, no chat search).
          if (stripViewerText(mt).length < 30 && st.tgIntent && st.tgIntent.mid
              && intentDocOk(urlHint)) {
            try {
              var same = document.querySelector('[data-mid="' + st.tgIntent.mid + '"]');
              var stxt = same ? String(same.innerText || same.textContent || '').slice(0, 4000) : '';
              if (stripViewerText(stxt).length > stripViewerText(mt).length) {
                mt = stxt; curText = mt;
                var _mdoc = tgDocId(urlHint || '');
                if (_mdoc && !st.tgIntent.doc) st.tgIntent.doc = _mdoc;
              }
            } catch (e) {}
          }
          // sniff-gear-fix1: viewer caption belongs to the video
          // the page is playing now; it wins over a tapped/old
          // intent caption even when the old one is longer.
          try {
            var _inViewer = v.closest && v.closest('[class*="media-viewer"], [class*="MediaViewer"]');
            var cap = document.querySelector('[class*="media-viewer"] [class*="caption"], [class*="MediaViewer"] [class*="Caption"], [class*="media-viewer"] [class*="text-content"], [class*="MediaViewer"] [class*="TextContent"]');
            var ctxt = cap ? String(cap.innerText || cap.textContent || '').slice(0, 4000) : '';
            if (stripViewerText(ctxt).length >= 10
                && (_inViewer || stripViewerText(ctxt).length > stripViewerText(mt).length)) {
              mt = ctxt; curText = ctxt;
            }
          } catch (e) {}
          // sniff-episodes-fix4: tapped video message often has
          // no caption at all (log rawLen=6, descLen=0); the meta
          // (片名/简介/主演...) is the album caption or the post
          // right before/after the videos. Only adjacent messages
          // with strong catalog markers may fill the intro -- no
          // whole-chat search, so another series cannot leak in.
          if (stripViewerText(mt).length < 30) {
            try {
              var anchor = msg || (st.tgIntent && st.tgIntent.mid
                ? document.querySelector('[data-mid="' + st.tgIntent.mid + '"]') : null);
              var strongMeta = function (raw) {
                var c = stripViewerText(raw);
                return c.length >= 30 && (/(片名|简介|剧情|主演|导演|类型|地区|年份)\s*[:：]/.test(c)
                  || /《[^》]{2,60}》/.test(c)
                  || (c.length >= 60 && /#\S+/.test(c)));
              };
              var tryMeta = function (el) {
                if (!el) return false;
                var raw = String(el.innerText || el.textContent || '').slice(0, 4000);
                if (!strongMeta(raw)) return false;
                mt = raw; curText = raw;
                return true;
              };
              var album = anchor && anchor.closest
                ? anchor.closest('[class*="album"], [class*="Album"], [class*="grouped"], [class*="Grouped"]') : null;
              // sniff-fix5: album meta is often not a DOM sibling
              // (grouped media wrappers); search messages in
              // document order around the anchor instead.
              if (stripViewerText(mt).length < 30 && anchor && anchor.getAttribute) {
                try {
                  var all = document.querySelectorAll('[data-mid]');
                  var ai = -1, amid = anchor.getAttribute('data-mid');
                  for (var qi = 0; qi < all.length; qi++)
                    if (all[qi].getAttribute('data-mid') === amid) { ai = qi; break; }
                  if (ai >= 0) {
                    for (var off = 1; off <= 6 && stripViewerText(mt).length < 30; off++) {
                      if (tryMeta(all[ai - off])) break;
                      tryMeta(all[ai + off]);
                    }
                  }
                } catch (e) {}
              }
              if (stripViewerText(mt).length < 30 && st.tgMetaRaw
                  && (now() - (st.tgMetaAt || 0)) < 300000) {
                mt = st.tgMetaRaw; curText = mt;
              }
              if (stripViewerText(mt).length < 30 && !tryMeta(album) && anchor) {
                var sib = anchor.previousElementSibling, hops = 0;
                while (sib && hops < 3 && !tryMeta(sib)) {
                  sib = sib.previousElementSibling; hops++;
                }
                if (stripViewerText(mt).length < 30) {
                  sib = anchor.nextElementSibling; hops = 0;
                  while (sib && hops < 2 && !tryMeta(sib)) {
                    sib = sib.nextElementSibling; hops++;
                  }
                }
              }
            } catch (e) {}
          }
          // sniff-intro-only-fix1: no whole-chat tgMessageText()
          // fallback -- it picks the highest-scored caption in
          // the page, which is routinely a different video.
          // Short/absent own caption = empty intro, not borrowed.
          if (mt && stripViewerText(mt).length > stripViewerText(desc).length) desc = mt;
          st._curTagText = curText;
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
      return { title: cat.title || cleanText(title, 160), desc: finalDesc, source: cleanText(source, 80), poster: collectPoster(v, null) };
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
        var viewer = document.querySelector('[class*="media-viewer"], [class*="MediaViewer"]');
        if ((!intent || (now() - intent.at) > 120000) && !viewer) return false;
        // sniff-gear-fix1: current web video = the one inside the
        // media viewer, not the largest bubble video in chat;
        // intro/duration must follow what the page is playing.
        var vs = document.querySelectorAll('video');
        var v = viewer && viewer.querySelector ? viewer.querySelector('video') : null;
        var bestArea = -1;
        if (!v) for (var i = 0; i < vs.length; i++) {
          var r = vs[i].getBoundingClientRect ? vs[i].getBoundingClientRect() : {width:0,height:0};
          var area = r.width * r.height;
          if (area > bestArea) { bestArea = area; v = vs[i]; }
        }
        var url = st.tgUrl || (v ? (v.currentSrc || v.src || '') : '');
        if (!url || (st.tgExcludeDoc && tgDocId(url) === st.tgExcludeDoc
            && intent && (now() - intent.at) < 120000)) {
          if (intent && (now() - intent.at) < 120000
              && (now() - (st._diagAt || 0)) > 5000) {
            st._diagAt = now();
            try { if (api.sniffDiag) api.sniffDiag('sniff-fix6 waiting url=' + !!url + ' excl=' + !!st.tgExcludeDoc + ' viewer=' + !!viewer + ' videos=' + vs.length); } catch (e) {}
          }
          // sniff-fix6: web spinning, no stream address yet and
          // no viewer: nudge the tapped message's own video to
          // start (muted, not paused) so TG/SW issues the stream
          // request we sniff. At most once per 6s per tap; page
          // playback itself is not stopped or replaced here.
          if (intent && (now() - intent.at) < 120000
              && (now() - (st._kickAt || 0)) > 6000) {
            st._kickAt = now();
            try {
              var kv = null;
              if (intent.mid) {
                var km = document.querySelector('[data-mid="' + intent.mid + '"]');
                if (km && km.querySelector) kv = km.querySelector('video');
              }
              if (!kv) kv = v;
              if (kv && kv.paused) {
                kv.muted = true;
                var kp = kv.play && kv.play();
                if (kp && kp.catch) kp.catch(function () {});
                try { if (api.sniffDiag) api.sniffDiag('sniff-fix6 kick page video'); } catch (e) {}
              }
            } catch (e) {}
          }
          return false;
        }
        // sniff-newclick-fix1: fresh tap, stream address predates
        // it = previous video; wait for the new stream instead of
        // re-notifying the old candidate.
        if (intent && (now() - intent.at) < 120000 && url === st.tgUrl
            && st.tgUrlAt && st.tgUrlAt < intent.at - 2000
            && (!intent.doc || tgDocId(url) !== intent.doc)) return false;
        if (tgBlobWait(url)) return false; // wait for /stream/
        var d = (v && isFinite(v.duration) && v.duration > 0) ? v.duration : 0;
        if (d > 0 && d < 15) return false; // known short preview
        var intro = v ? collectIntro(v, url) : { title: '', desc: '', source: '', poster: '' };
        // sniff-intro-only-fix1: bind tapped caption to the first
        // docId after the tap; stale intent or a different docId
        // (next/preloaded video) must not reuse title/desc/poster.
        // Notify itself still fires exactly as before.
        var _doc = tgDocId(url);
        var _preTapStream = url === st.tgUrl && st.tgUrlAt
          && intent && st.tgUrlAt < intent.at - 2000;
        if (intent && !_preTapStream && (now() - intent.at) < 120000
            && (!intent.doc || !_doc || intent.doc === _doc)) {
          if (_doc && !intent.doc) intent.doc = _doc;
          if (!intro.title && intent.title) intro.title = intent.title;
          if ((intro.desc || '').length < (intent.desc || '').length) intro.desc = intent.desc;
          if (!intro.poster && intent.poster) intro.poster = intent.poster;
        }
        var payload = {
          url: url, page: location.href, ua: navigator.userAgent,
          cookie: (document.cookie || '').substring(0, 4096),
          title: intro.title || document.title || '', desc: intro.desc || '',
          source: intro.source || '', vw: v ? (v.videoWidth || 0) : 0,
          vh: v ? (v.videoHeight || 0) : 0,
          pos: 0, dur: d ? Math.round(d * 1000) : 0,
          poster: intro.poster || '', mime: '', tg: 1, early: 1, score: 160,
          eps: collectEpisodes(url, intro)
        };
        st.notified = st.notified || {};
        var t = now(), prevN = st.notified[url];
        var improved = prevN && ((prevN.dur === 0 && payload.dur > 0)
          || (payload.desc || '').length > (prevN.descLen || 0) + 20);
        if (prevN && !improved && (t - prevN.t) < 120000) return false;
        st.notified[url] = { t: t, dur: payload.dur, descLen: (payload.desc || '').length };
        var r = '';
        try { r = api.notify ? api.notify(JSON.stringify(payload)) : ''; } catch (e) { r = ''; }
        if (r === 'ok') {
          st.last = url; st.lastTs = t;
          // sniff-direct-fix1: first sniff of the tapped TG video
          // goes straight to the player; updates never relaunch.
          if (!prevN) maybeDirect(payload, v);
          return true;
        }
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
      var intro = collectIntro(v, url);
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
        tg: isTg ? 1 : 0,
        eps: collectEpisodes(url, intro)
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
      if (r === 'ok') {
        st.last = url; st.lastTs = t;
        // sniff-direct-fix1: only a video the user just tapped
        // (fresh gesture) launches directly; autoplay/poll
        // discoveries stay hint-only even with the switch on.
        if (!prevN && userWants()) return maybeDirect(payload, v);
      }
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
