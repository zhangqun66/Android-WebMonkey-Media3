(function () {
  try {
    if (window.__wm3) return;
    var api = window.WebMonkeyMedia3;
    // browser-tg-sw-disable-fix25: unregister TG service worker
    // and block re-register; page runs direct. Login stays in
    // IndexedDB/cookies, untouched.
    try {
      if (/(^|\.)telegram\.org$/i.test(location.hostname || '')
          && navigator.serviceWorker) {
        navigator.serviceWorker.register = function () {
          return Promise.reject(new Error('sw-disabled'));
        };
        if (navigator.serviceWorker.getRegistrations) {
          navigator.serviceWorker.getRegistrations().then(function (rs) {
            var n = 0;
            rs.forEach(function (r) { r.unregister(); n++; });
            console.log('browser-tg-sw-disable-fix25 sw-disabled'
              + ' host=' + location.hostname + ' unregistered=' + n);
          }).catch(function () {});
        }
      }
    } catch (e) {}
    // browser-tg-worker-fix26: kill TG animation (CSS + compositor/
    // tlottie workers); crypto/index workers and click sniff kept.
    try {
      if (/(^|\.)telegram\.org$/i.test(location.hostname || '')) {
        var stl = document.createElement('style');
        stl.textContent = '*{animation:none!important;transition:none!important}';
        (document.head || document.documentElement).appendChild(stl);
        if (window.Worker && !window.__wmWorkerOff) {
          window.__wmWorkerOff = true;
          var OrigWorker = window.Worker;
          window.Worker = function (url, opts) {
            if (/compositor\.worker|tlottie\.worker/.test(String(url))) {
              console.log('browser-tg-worker-fix26 worker-disabled url=' + url);
              throw new Error('worker-disabled');
            }
            return new OrigWorker(url, opts);
          };
          window.Worker.prototype = OrigWorker.prototype;
        }
        console.log('browser-tg-worker-fix26 worker-disabled armed host='
          + location.hostname);
      }
    } catch (e) {}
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
            // sniff-tap-identity-fix1: pointerdown fires while
            // scrolling/reading too; log 06:27 intent diff=true
            // on post after post, each clearing the candidate.
            // Only a tap ON the media tile (or viewer, or an
            // episode sim-click target) is a play intent; caption
            // and scroll touches never switch identity.
            var _onMedia = !!(t.closest && t.closest(
              'video, img, canvas, [class*="media"], [class*="Media"]'));
            var _swTap = !!(st.epSwitch && _mid
              && String(_mid) === String(st.epSwitch.mid)
              && (now() - st.epSwitch.at) < 120000);
            if (msg && !viewer && !_onMedia && !_swTap) return;
            // sniff-album-fix1: album caption lives in the tapped
            // bubble below the grid; tapping play inside the media
            // viewer has no bubble, so raw='' used to overwrite the
            // album intent and the intro vanished. Viewer taps keep
            // the fresh tapped-message intent instead.
            if (!msg && viewer && _prev && (now() - _prev.at) < 120000
                && _prev.raw) {
              raw = _prev.raw; _mid = _prev.mid || '';
              cat = parseCatalog(raw, '', raw);
            }
            var _album = msg ? albumContext(msg, ev)
              : ((_prev && (now() - _prev.at) < 120000)
                  ? { raw: _prev.albumRaw || '', count: _prev.albumCount || 0,
                      tap: (typeof _prev.albumTap === 'number' ? _prev.albumTap : -1),
                      eps: _prev.albumEps || [],
                      mids: _prev.albumMids || [],
                      durs: _prev.albumDurs || [],
                      photos: _prev.albumPhotos || 0 } : null);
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
              // sniff-eps-flow-fix1: do NOT clear the direct-launch
              // dedupe of the excluded old video. Clearing it let
              // the old candidate notify/direct-launch again after
              // a 分集 sim-click (log 21:41 tap index=0, player
              // reopened old index=1). Switching back is allowed
              // through epSwitch below, which bypasses dedupe only
              // for the newly sniffed target doc.
              st.tgUrl = ''; st.tgUrlAt = 0;
              st.tgBlobUrl = ''; st.tgBlobAt = 0;
            } else if (!_different && _same) {
              st.tgExcludeDoc = '';
            }
            // sniff-intro-eps-fix3: bare album video bubble text is
            // only a duration (rawLen=6 log); caption below the grid
            // is in albumRaw. Parse that for title/desc, else intent
            // desc stays empty and player shows 暂无简介.
            // sniff-album-intro-fix6: parseCatalog turns that bare
            // duration into a non-empty desc ("48:38"), which then
            // blocked the album caption merge below (own desc
            // non-empty + no title match) even though fix5 log
            // hit1 cap1683 had the full 名称/演员 caption. A bare
            // duration/glyph is not an intro: clear it so the
            // same-meta album caption fills title/desc. Real own
            // intro text is untouched (anti-串 guard unchanged).
            if (/^\d{1,2}:\d{2}(:\d{2})?$/.test((cat.desc || '').trim())
                || stripViewerText(cat.desc || '').length < 10)
              cat.desc = '';
            if (_album && _album.raw
                && stripViewerText(_album.raw).length
                     > stripViewerText(raw).length) {
              var _acat = parseCatalog(_album.raw, '', _album.raw);
              // sniff-intro-identity-fix1: longer neighbouring
              // text never overrides the tapped post's own
              // intro; only fill when own desc is empty, or
              // titles positively match (same meta).
              if (!(cat.desc || '')
                  || introTitlesMatch(_acat.title, cat.title)) {
                if ((_acat.desc || '').length > (cat.desc || '').length)
                  cat = _acat;
              }
            }
            // sniff-meta-intro-fix1: one meta = one intro. A
            // sim-clicked tile bubble carries only a duration
            // (rawLen=0/7), so the new intent used to overwrite
            // the caption and every switched episode launched
            // descLen=0. If this tap is a tile of the previous
            // intent's meta (or of the pending epSwitch meta),
            // inherit that meta's desc/albumRaw/title. A tap on
            // a different meta inherits nothing.
            try {
              var _swMids = (st.epSwitch
                && (now() - st.epSwitch.at) < 120000
                && st.epSwitch.mids) ? st.epSwitch.mids : null;
              var _sameMeta = !!(_mid && ((_prev && _prev.albumMids
                    && _prev.albumMids.indexOf(String(_mid)) >= 0)
                  || (_swMids && _swMids.indexOf(String(_mid)) >= 0)));
              if (_sameMeta && !(cat.desc || '')) {
                var _mi = st._metaIntro;
                // Cached intro must title-match this tap; an
                // old meta's cache never串 into a new video.
                if (_prev && _prev.desc
                    && (!cat.title || !_prev.title
                        || introTitlesMatch(_prev.title, cat.title))) {
                  cat.desc = _prev.desc;
                  if (!cat.title) cat.title = _prev.title || '';
                  if (_album && !_album.raw && _prev.albumRaw)
                    _album.raw = _prev.albumRaw;
                } else if (_mi && _mi.desc && _swMids
                    && _mi.key === _swMids.join(',')
                    && (!cat.title || !_mi.title
                        || introTitlesMatch(_mi.title, cat.title))) {
                  cat.desc = _mi.desc;
                  if (!cat.title) cat.title = _mi.title || '';
                  if (_album && !_album.raw && _mi.albumRaw)
                    _album.raw = _mi.albumRaw;
                }
              }
              if (_album && _album.mids && _album.mids.length >= 2
                  && (cat.desc || '')) {
                st._metaIntro = { key: _album.mids.join(','),
                  desc: cat.desc, title: cat.title || '',
                  albumRaw: _album.raw || '' };
              }
            } catch (e) {}
            var _durMs = 0;
            try {
              if (_album && typeof _album.tap === 'number'
                  && _album.tap >= 0 && _album.durs
                  && _album.durs[_album.tap])
                // sniff-album-intro-fix1: album durs are
                // already ms (48:38 = 2918000); multiplying
                // again gave intentDur=2918000000 and every
                // takeover held bad against the same episode.
                _durMs = _album.durs[_album.tap];
              if (!_durMs && raw && raw.length < 40) {
                var _dm = raw.match(/(\d+):(\d{2})(?::(\d{2}))?/);
                if (_dm) _durMs = (((+_dm[1]) * 60 + (+_dm[2]))
                  * (_dm[3] ? 60 : 1) + (+(_dm[3] || 0))) * 1000;
              }
            } catch (e) {}
            st.tgIntent = { at: now(), title: cat.title || '', desc: cat.desc || '',
                            raw: raw, mid: _mid, durMs: _durMs,
                            seq: _different
                              ? (((_prev && _prev.seq) || 0) + 1)
                              : ((_prev && _prev.seq) || 1),
                            albumRaw: _album ? (_album.raw || '') : '',
                            albumCount: _album ? (_album.count || 0) : 0,
                            albumTap: _album && typeof _album.tap === 'number' ? _album.tap : -1,
                            albumEps: _album ? (_album.eps || []) : [],
                            albumMids: _album ? (_album.mids || []) : [],
                            albumDurs: _album ? (_album.durs || []) : [],
                            albumPhotos: _album ? (_album.photos || 0) : 0,
                            albumIntroDiag: _album ? (_album.diag || '') : '',
                            poster: collectPoster(null, msg)
                              || (_prev && !msg ? (_prev.poster || '') : '') };
            // sniff-newclick-fix2: performance resource buffer
            // (default 150) fills during the first video; entries
            // for the second clicked video are then never recorded
            // and scanPerfStream only ever sees the old stream.
            // Clear it on a new tap so the new stream is recorded.
            // sniff-eps-flow-fix1: player 分集 / auto-next sim-click
            // sets epSwitch{mid,mids,oldDoc} before dispatching.
            // Identity is the tile mid: intent album = that meta's
            // tile set, tap slot = mid position, old doc excluded.
            try {
              var _sw = st.epSwitch;
              if (_sw && (now() - _sw.at) < 120000 && _mid
                  && String(_mid) === String(_sw.mid)) {
                st.tgExcludeDoc = _sw.oldDoc || st.tgExcludeDoc || '';
                if (_sw.mids && _sw.mids.length >= 2) {
                  st.tgIntent.albumMids = _sw.mids.slice();
                  st.tgIntent.albumCount = _sw.mids.length;
                  st.tgIntent.albumTap = _sw.mids.indexOf(String(_mid));
                }
                st.tgIntent.doc = '';
              }
            } catch (e) {}
            if (_different) { try { performance.clearResourceTimings(); } catch (e) {} }
            try { if (api.sniffDiag) api.sniffDiag('intent sniff-album-intro-fix5 ' + (st.tgIntent.albumIntroDiag || 'noDiag') + ' diff=' + _different + ' mid=' + !!_mid + ' rawLen=' + raw.length + ' excl=' + !!st.tgExcludeDoc + ' sniff-album-fix1 album=' + st.tgIntent.albumCount + ' albumEps=' + st.tgIntent.albumEps.length + ' sniff-album-fix4 sniff-eps-video-only-fix1 photos=' + (st.tgIntent.albumPhotos || 0) + ' sniff-single-intro-fix1 sniff-intro-identity-fix1 capLen=' + (st.tgIntent.albumRaw || '').length + ' sniff-tap-identity-fix1 seq=' + st.tgIntent.seq + ' midVal=' + (st.tgIntent.mid || '') + ' durMs=' + (st.tgIntent.durMs || 0) + ' titleLen=' + (st.tgIntent.title || '').length); } catch (e) {}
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
        // sniff-eps-flow-fix1: while an episode switch is pending,
        // the old video's segments must never resurrect it.
        if (_doc && st.epSwitch && (now() - st.epSwitch.at) < 120000
            && _doc === st.epSwitch.oldDoc) return;
        if (_doc && st.tgExcludeDoc && _doc !== st.tgExcludeDoc) st.tgExcludeDoc = '';
        // sniff-album-fix1: remember every stream docId seen, not
        // only the pinned candidate, so album siblings the viewer
        // preloads can join 分集. tgUrl selection unchanged.
        if (_doc) {
          st.tgStreams = st.tgStreams || {};
          var _ex = st.tgStreams[_doc];
          st.tgStreams[_doc] = { url: u, at: now(),
            firstAt: (_ex && _ex.firstAt) || now() };
        }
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
      try { performance.setResourceTimingBufferSize(1000); } catch (e) {}
      try {
        var es = performance.getEntriesByType('resource');
        // sniff-newclick-fix1: newest entry is often a segment of
        // the PREVIOUS video still downloading; returning on it
        // starved the new clicked video. Walk all entries, skip
        // the excluded old docId and anything started before the
        // fresh tap, take the newest qualifying stream.
        var _fresh = st.tgIntent && (now() - st.tgIntent.at) < 120000;
        // sniff-album-fix1: registry-only pass over all entries
        // (entry time kept, so pre-tap streams stay out of 分集).
        try {
          st.tgStreams = st.tgStreams || {};
          for (var j = 0; j < es.length; j++) {
            var ju = es[j] && es[j].name;
            if (!ju || (ju.indexOf('/stream/') < 0
                && ju.indexOf('/hls_stream/') < 0)) continue;
            var jd = tgDocId(ju);
            if (!jd || jd === st.tgExcludeDoc) continue;
            var jat = (performance.timeOrigin && es[j].startTime)
              ? performance.timeOrigin + es[j].startTime : now();
            var _je = st.tgStreams[jd];
            if (!_je || jat > _je.at)
              st.tgStreams[jd] = { url: ju, at: jat,
                firstAt: (_je && _je.firstAt)
                  ? Math.min(_je.firstAt, jat) : jat };
          }
        } catch (e) {}
        for (var i = es.length - 1; i >= 0; i--) {
          var u = es[i] && es[i].name;
          if (!u || (u.indexOf('/stream/') < 0 && u.indexOf('/hls_stream/') < 0)) continue;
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
    // sniff-cdrm-mse-fix7: hook re-enabled (udrm segments are
    // scrambled too). webonly2 had if(false) here, so start()
    // reported no-hook and the proxy starved.
    if (isCctv) {
      // sniff-cdrm-keepfeed: page is the descrambler; once mpv
      // opens the WebView hides, the CCTV player pauses/stops
      // appending and mpv starves after a few seconds. Spoof
      // visible+focused and swallow pause() while forwarding.
      try {
        Object.defineProperty(document, 'hidden', { get: function () { return false; } });
        Object.defineProperty(document, 'visibilityState', { get: function () { return 'visible'; } });
        document.hasFocus = function () { return true; };
        document.addEventListener('visibilitychange', function (e) { e.stopImmediatePropagation(); }, true);
      } catch (e) {}
      var cdrm = { on: false, seq: 0, init: {}, recent: { video: [], audio: [] },
                   sb: 0, appends: 0, bytes: 0, diagAt: 0, queue: [], pumping: false };
      try {
        var origPause = HTMLMediaElement.prototype.pause;
        HTMLMediaElement.prototype.pause = function () {
          if (cdrm.on) return;
          return origPause.apply(this, arguments);
        };
      } catch (e) {}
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
            out.push('paused=' + v.paused + ' ready=' + v.readyState + ' net=' + v.networkState + ' err=' + (v.error ? v.error.code + ':' + (v.error.message||'') : '-') + ' t=' + (v.currentTime||0).toFixed(1) + ' buf=' + (v.buffered&&v.buffered.length?v.buffered.start(0).toFixed(1)+'-'+v.buffered.end(v.buffered.length-1).toFixed(1):'-')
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
    // sniff-tap-identity-fix1: point A play B root cause: the
    // first stream seen after a tap was bound as the tapped
    // video, but TG preloads neighbouring posts, so a preload
    // stream (敦煌英雄) arriving first stole the intent
    // (乱世护宝) title/desc and fallback launched it. Proof
    // required: doc bound to this intent, or stream first
    // seen after the tap, or duration matching the tapped
    // tile. Pre-existing preload with no proof = wait, never
    // launch; duration mismatch = wrong video, never launch.
    function tappedIdentity(doc, durMs) {
      try {
        var it = st.tgIntent;
        if (!isTg || !it || (now() - it.at) > 120000) return 'ok';
        if (st.epSwitch && (now() - st.epSwitch.at) < 120000)
          return (doc && doc === st.epSwitch.oldDoc) ? 'bad' : 'ok';
        if (it.doc && doc && it.doc !== doc) return 'bad';
        if (it.durMs > 0 && durMs > 0
            && Math.abs(it.durMs - durMs) > 6000) return 'bad';
        if (doc && !it.doc && it.durMs > 0
            && st.tgStreams && st.tgStreams[doc]
            && st.tgStreams[doc].firstAt
            && st.tgStreams[doc].firstAt < it.at - 2000) {
          if (it.durMs > 0 && durMs > 0) return 'ok';
          return 'wait';
        }
        return 'ok';
      } catch (e) { return 'ok'; }
    }
    function maybeDirect(payload, v) {
      try {
        if (!directOn() || !payload || !payload.url) return false;
        // sniff-intro-eps-fix3: improved notify for the pending
        // direct video must update the frozen first payload.
        if (st.directPending && st.directPending.payload
            && st.directPending.payload.url === payload.url) {
          var _pp = st.directPending.payload;
          if ((payload.desc || '').length > (_pp.desc || '').length)
            _pp.desc = payload.desc;
          if ((payload.eps || []).length > (_pp.eps || []).length)
            _pp.eps = payload.eps;
          if (payload.title) _pp.title = payload.title;
          // sniff-direct-ready-fix1: improved notify knows the
          // real duration; pending payload kept dur=0, so the
          // ready check never saw it.
          if ((payload.dur || 0) > (_pp.dur || 0))
            _pp.dur = payload.dur;
          return true;
        }
        st.directLaunched = st.directLaunched || {};
        var t = now(), prev = st.directLaunched[payload.url];
        // sniff-eps-flow-fix1: dedupe by docId, not url variant
        // (same video re-notified with a variant url relaunched
        // the player repeatedly, log 21:42). A pending episode
        // switch bypasses dedupe only for a doc that is not the
        // old episode, so switching back still works.
        var _pdoc = tgDocId(payload.url);
        var _swTarget = !!(st.epSwitch
          && (now() - st.epSwitch.at) < 120000
          && _pdoc && _pdoc !== st.epSwitch.oldDoc);
        // sniff-direct-fallback-fix1: a doc direct already
        // launched or abandoned must not relaunch on an improved
        // notify (log 05:31 list play, then direct launched the
        // same video again). A fresh tap after that re-arms it.
        st._directDone = st._directDone || {};
        var _doneAt = _pdoc ? st._directDone[_pdoc] : 0;
        if (!_swTarget && _doneAt && (t - _doneAt) < 120000
            && !(st.tgIntent && st.tgIntent.at > _doneAt
                 && st.tgIntent.doc && st.tgIntent.doc === _pdoc))
          return false;
        if (!_swTarget) {
          if (prev && (t - prev) < 120000) return false;
          if (_pdoc) {
            for (var _lk in st.directLaunched) {
              if (tgDocId(_lk) === _pdoc
                  && (t - st.directLaunched[_lk]) < 120000)
                return false;
            }
          }
        }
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
        st.directPending = { payload: payload, v: v,
          seq: st.tgIntent ? (st.tgIntent.seq || 0) : 0,
          mid: st.tgIntent ? (st.tgIntent.mid || '') : '' };
        if (st.directTimer) return true;
        var directTick = function () {
          st.directTimer = null;
          var pend = st.directPending;
          if (!pend || !directOn()) { st.directPending = null; return; }
          // sniff-tap-identity-fix1: user tapped another video
          // during the ready wait; the frozen pending payload is
          // the old video and fallback used to launch it because
          // the NEW intent was fresh (log 06:34 reuse old
          // session). Latest tap wins by aborting, not launching.
          var _idState = tappedIdentity(tgDocId(pend.payload.url),
            pend.payload.dur || 0);
          if ((pend.seq && st.tgIntent
                && (st.tgIntent.seq || 0) !== pend.seq
                && !(st.epSwitch
                     && (now() - st.epSwitch.at) < 120000))
              || _idState === 'bad') {
            st.directPending = null;
            try {
              if (api.sniffDiag) api.sniffDiag(
                'sniff-tap-identity-fix1 abort launch seq='
                + pend.seq + ' curSeq='
                + (st.tgIntent ? st.tgIntent.seq : 0)
                + ' mid=' + pend.mid + ' doc='
                + tgDocId(pend.payload.url) + ' state=' + _idState);
            } catch (e) {}
            return;
          }
          // sniff-album-pair-fix1: early launch fired tries=0
          // with doc='' eps=0, relay registered total=-1
          // mime=text/plain (empty/wrong stream), then a second
          // launch with the real doc. Fast launch requires the
          // identity actually bound: a TG relay payload must be
          // a /stream/ or /hls_stream/ address (not an hls
          // playlist / page / blob address). Unbound: swap in
          // the bound stream address if it has appeared, else
          // keep waiting a few ticks for binding -- never launch
          // empty, never wait the old 17s either.
          // Same-duration pair meta: duration cannot tell the
          // two tiles apart, identity is tile mid + bound doc.
          // A doc-less payload there is unbound even if it is a
          // stream address; hold for the bound doc.
          var _pairUnbound = !!(st.tgIntent
            && (st.tgIntent.albumCount || 0) >= 2
            && !tgDocId(pend.payload.url));
          if (isTg && (_pairUnbound
              || (pend.payload.url.indexOf('/stream/') < 0
              && pend.payload.url.indexOf('/hls_stream/') < 0))) {
            var _bound = '';
            try {
              scanPerfStream();
              if (st.tgUrl && (st.tgUrl.indexOf('/stream/') >= 0
                  || st.tgUrl.indexOf('/hls_stream/') >= 0)
                  && (!_pairUnbound || tgDocId(st.tgUrl))
                  && tappedIdentity(tgDocId(st.tgUrl),
                       pend.payload.dur || 0) === 'ok')
                _bound = st.tgUrl;
            } catch (e) {}
            if (_bound) {
              pend.payload.url = _bound;
              if (st.tgIntent && tgDocId(_bound))
                st.tgIntent.doc = tgDocId(_bound);
              try {
                if (api.sniffDiag) api.sniffDiag(
                  'sniff-album-pair-fix1 bound stream swapped in'
                  + ' doc=' + tgDocId(_bound));
              } catch (e) {}
            } else {
              st.directTries = (st.directTries || 0) + 1;
              try {
                if (api.sniffDiag) api.sniffDiag(
                  'sniff-album-pair-fix1 hold unbound stream'
                  + ' tries=' + st.directTries);
              } catch (e) {}
              if (st.directTries < 10) {
                st.directTimer = setTimeout(directTick, 700);
                return;
              }
              st.directPending = null;
              return;
            }
          }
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
          // sniff-intro-fast-fix1: log 06:51 notify at once,
          // viewer=true, stream registered, identity ok, yet
          // ready waited tries=15 (~17s) then fallback launched
          // and played fine. Page-video data is not the proof
          // needed: a visible viewer loading THIS tapped video
          // plus identity ok means the SW is serving it; relay
          // retry + keepalive cover warm-up. Identity gate
          // above still blocks wrong-video launches.
          if (!ready && isTg && _idState === 'ok') {
            try {
              var _vws2 = document.querySelectorAll(
                '[class*="media-viewer"], [class*="MediaViewer"]');
              for (var _vj = 0; _vj < _vws2.length; _vj++) {
                var _vr2 = _vws2[_vj].getBoundingClientRect
                  ? _vws2[_vj].getBoundingClientRect() : null;
                if (_vr2 && _vr2.width > 200 && _vr2.height > 200) {
                  ready = true;
                  if (api.sniffDiag) api.sniffDiag(
                    'sniff-intro-fast-fix1 early launch viewer open'
                    + ' tries=' + (st.directTries || 0));
                  break;
                }
              }
            } catch (e) {}
          }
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
          if (!ready) {
            st.directTries = (st.directTries || 0) + 1;
            // sniff-direct-ready-fix1: log 21:33 notify durMs=0,
            // viewer=false the whole wait, then the old 15s cap
            // launched anyway and relay fetch start=0 aborted:
            // the page never loaded this video, so the TG
            // service worker never served its ranges. Only
            // simulate-clicking the tile makes the page load it
            // (user flow: sim click -> sniff -> wake media3).
            // Once per url, only while no viewer is open, so a
            // spinning viewer is never disturbed. Sniff
            // candidate/notify/relay untouched.
            // sniff-direct-fallback-fix1: log 05:30 tries=15 cap
            // hit with no sim click at all: a hidden viewer
            // container stays in the DOM, so querySelector alone
            // blocked the sim click forever. Only a VISIBLE
            // viewer counts. Retry the sim click, and also play
            // the page video muted so the SW starts serving.
            var _viewerOpen = false;
            try {
              var _vws = document.querySelectorAll(
                '[class*="media-viewer"], [class*="MediaViewer"]');
              for (var _vi = 0; _vi < _vws.length; _vi++) {
                var _vr = _vws[_vi].getBoundingClientRect
                  ? _vws[_vi].getBoundingClientRect() : null;
                if (_vr && _vr.width > 200 && _vr.height > 200) {
                  _viewerOpen = true; break;
                }
              }
            } catch (e) {}
            if (isTg && (st.directTries === 1
                || st.directTries === 4 || st.directTries === 7)
                && !_viewerOpen) {
              st._simClickFor = pend.payload.url;
              try {
                var _it = st.tgIntent || {};
                var _mid = '';
                if (typeof _it.albumTap === 'number'
                    && _it.albumTap >= 0 && _it.albumMids
                    && _it.albumMids[_it.albumTap])
                  _mid = String(_it.albumMids[_it.albumTap]);
                else if (_it.mid) _mid = String(_it.mid);
                var _el = _mid ? document.querySelector(
                  '[data-mid="' + _mid + '"]') : null;
                var _t = _el ? (_el.querySelector(
                  'video, img, canvas') || _el) : null;
                if (_t) {
                  try { _t.scrollIntoView({ block: 'center' }); }
                  catch (e) {}
                  ['pointerdown', 'mousedown', 'mouseup', 'click']
                    .forEach(function (n) {
                      try { _t.dispatchEvent(new MouseEvent(n,
                        { bubbles: true, cancelable: true })); }
                      catch (e) {}
                    });
                  try { _t.click(); } catch (e) {}
                  try {
                    var _pv2 = _el ? _el.querySelector('video') : null;
                    if (_pv2) { _pv2.muted = true; _pv2.play(); }
                  } catch (e) {}
                  if (api.sniffDiag) api.sniffDiag(
                    'sniff-direct-fallback-fix1 sim click tile mid='
                    + _mid + ' tries=' + st.directTries);
                }
              } catch (e) {}
            }
            var _cap = (st._simClickFor === pend.payload.url)
              ? 10 : 8;
            if (st.directTries < _cap) {
              st.directTimer = setTimeout(directTick, 700);
              return;
            }
            // Still not ready at the cap: do not launch a dead
            // player. TG only: its relay needs the page/SW
            // serving ranges; a plain http url plays without
            // the page, so non-TG keeps the old cap launch.
            // The sniff list entry stays; tapping the video
            // again re-notifies and retries direct.
            // sniff-direct-fallback-fix1: not ready at the cap
            // must not silently abandon a video the user just
            // tapped (log 05:30/05:31/05:32 sniffed, never
            // played; manual list play of the same registered
            // stream worked, first frame 2592x1080). Judgement:
            // maybeDirect only runs after notify ok, so this
            // stream is registered, not a bare preload guess;
            // a fresh tap intent (or pending episode switch)
            // names this video. Then launch the relay anyway:
            // relay fetch retry covers SW warm-up. Pure preload
            // with no fresh intent still does not launch, so no
            // dead player from background candidates.
            var _freshIntent = !!(st.tgIntent
              && (now() - st.tgIntent.at) < 120000)
              && tappedIdentity(tgDocId(pend.payload.url),
                   pend.payload.dur || 0) === 'ok';
            var _swPend = !!(st.epSwitch
              && (now() - st.epSwitch.at) < 120000);
            if (!isTg || _freshIntent || _swPend) {
              try {
                if (api.sniffDiag) api.sniffDiag(
                  'sniff-direct-fallback-fix1 not ready, '
                  + 'fallback launch tries=' + st.directTries);
              } catch (e) {}
              // fall through to launch below
            } else {
            st.directPending = null;
            st._directDone = st._directDone || {};
            if (tgDocId(pend.payload.url))
              st._directDone[tgDocId(pend.payload.url)] = now();
            try {
              if (api.sniffDiag) api.sniffDiag(
                'sniff-direct-fallback-fix1 preload only, '
                + 'no launch tries=' + st.directTries);
            } catch (e) {}
            return;
            }
          }
          st.directPending = null;
          // sniff-intro-eps-fix3: payload was frozen at first
          // notify (descLen=0, eps empty); by launch the caption
          // and album siblings exist. Refresh display fields only,
          // launch timing/relay unchanged.
          try {
            scanPerfStream();
            var _intro2 = pend.v
              ? collectIntro(pend.v, pend.payload.url) : null;
            if (_intro2) {
              if ((_intro2.desc || '').length
                    > (pend.payload.desc || '').length)
                pend.payload.desc = _intro2.desc;
              if (_intro2.title) pend.payload.title = _intro2.title;
              if (_intro2.source) pend.payload.source = _intro2.source;
              if (_intro2.poster && !pend.payload.poster)
                pend.payload.poster = _intro2.poster;
            }
            // sniff-album-intro-fix6: intent already captured the
            // album caption (fix5 log hit1 cap1683 名称/演员) but
            // payload still launched descLen=1 titleLen=1: the
            // frozen payload / collectIntro path never received
            // it. Transfer only: same fresh intent (seq match or
            // pending epSwitch) + title guard, parse its
            // albumRaw/desc into payload when longer. Identity,
            // episodes, launch timing untouched.
            try {
              var _it6 = st.tgIntent;
              var _same6 = !!(_it6 && (now() - _it6.at) < 120000
                && ((pend.seq && (_it6.seq || 0) === pend.seq)
                    || (st.epSwitch
                        && (now() - st.epSwitch.at) < 120000)));
              var _cap6 = _same6
                ? (_it6.albumRaw || _it6.desc || '') : '';
              if (_cap6 && stripViewerText(_cap6).length >= 30
                  && introTextMatchesTitle(_cap6,
                       pend.payload.title || '')) {
                var _cat6 = parseCatalog(_cap6, '', _cap6);
                if ((_cat6.desc || '').length
                      > (pend.payload.desc || '').length)
                  pend.payload.desc = _cat6.desc;
                if (_cat6.title
                    && (stripViewerText(pend.payload.title || '')
                          .length < 2
                        || introTitlesMatch(_cat6.title,
                             pend.payload.title)))
                  pend.payload.title = _cat6.title;
                // placeholder episodes carry the same intro
                if (_intro2) {
                  if ((pend.payload.desc || '').length
                        > (_intro2.desc || '').length)
                    _intro2.desc = pend.payload.desc;
                  if (pend.payload.title)
                    _intro2.title = pend.payload.title;
                }
              }
            } catch (e) {}
            var _eps2 = collectEps(pend.payload.url, _intro2 || {
              title: pend.payload.title, desc: pend.payload.desc,
              source: pend.payload.source });
            if (_eps2.length > (pend.payload.eps || []).length)
              pend.payload.eps = _eps2;
            pend.payload.curOrd = st.tgCurOrd;
            pend.payload.curMid = (st.tgIntent
              && st.tgIntent.albumMids && st.tgCurOrd >= 0)
              ? String(st.tgIntent.albumMids[st.tgCurOrd] || '')
              : (pend.payload.curMid || '');
            if (api.sniffDiag) api.sniffDiag(
              'sniff-album-intro-fix6 direct refresh descLen='
              + (pend.payload.desc || '').length
              + ' title=[' + (pend.payload.title || '') + ']'
              + ' descHead=['
              + String(pend.payload.desc || '')
                  .replace(/\s+/g, ' ').slice(0, 80) + ']'
              + ' eps=' + (pend.payload.eps || []).length
              + ' sniff-meta-intro-fix1 sniff-album-fix5 '
              + (st._epsDiag || ''));
          } catch (e) {}
          try {
            if (api.sniffDiag) api.sniffDiag(
              'sniff-tap-identity-fix1 launch seq=' + pend.seq
              + ' mid=' + pend.mid + ' doc='
              + tgDocId(pend.payload.url)
              + ' intentDoc=' + (st.tgIntent ? (st.tgIntent.doc || '') : '')
              + ' titleLen=' + (pend.payload.title || '').length
              + ' dur=' + (pend.payload.dur || 0));
          } catch (e) {}
          var r = '';
          try { r = api.play ? api.play(JSON.stringify(pend.payload)) : ''; } catch (e) {}
          if (r !== 'ok') return;
          st.directLaunched[pend.payload.url] = now();
          st.directLastAt = now();
          st._directDone = st._directDone || {};
          if (tgDocId(pend.payload.url))
            st._directDone[tgDocId(pend.payload.url)] = now();
          // sniff-eps-flow-fix1: switch completed by this launch.
          if (st.epSwitch && tgDocId(pend.payload.url)
              && tgDocId(pend.payload.url) !== st.epSwitch.oldDoc)
            st.epSwitch = null;
          try {
            if (pend.v) pend.v.muted = true;
            var mvs = document.querySelectorAll('video');
            for (var mi = 0; mi < mvs.length; mi++) mvs[mi].muted = true;
          } catch (e) {}
        };
        // Only shorten the debounce for a confirmed, ready TG video.
        // directTick still checks the latest tap and stream identity.
        var fastTg = isTg && _pdoc && st.tgIntent
          && t - st.tgIntent.at < 120000 && st.tgIntent.doc === _pdoc
          && tappedIdentity(_pdoc, payload.dur || 0) === 'ok'
          && /\/(?:hls_)?stream\//.test(payload.url)
          && v && v.readyState >= 2;
        st.directTimer = setTimeout(directTick, fastTg ? 250 : 1500);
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
          // sniff-intro-fast-fix1: a bare duration line
          // (2:02:42 screenshot) is not a title.
          if (/^\d{1,2}:\d{2}(:\d{2})?$/.test(title)) title = '';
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
    // sniff-album-fix1: TG album = one bubble, grid of videos,
    // caption text below the grid (screenshot: 3 videos + 综合简介
    // under them). Capture that bubble's text and any sibling
    // video addresses already in the DOM; nothing else changes.
    // sniff-album-fix4: album=0 on every tap (17:27 log). The
    // grid tiles are NOT <video> before playback (thumbnail
    // img/canvas + play badge), each album item is its own
    // [data-mid] bubble (rawLen=6 duration only) and the caption
    // is a neighbouring bubble (rawLen=566), so counting <video>
    // inside one bubble never reaches 2. Count large media
    // tiles instead and accept the grouped wrapper holding the
    // item bubbles plus at most one caption bubble. Sniff
    // candidate/notify/direct/relay logic untouched.
    // sniff-eps-video-only-fix1: a meta album can mix photos
    // and videos; counting every big img/canvas made photo
    // tiles into fake episodes. A tile is a video tile only
    // with positive evidence: a <video> element, a media-video
    // class on the tile/its bubble, or a duration badge in a
    // wrapper holding only this tile. media-photo with no
    // video evidence is a photo. No evidence = not an episode
    // (rather fewer episodes than a photo as an episode).
    function isVideoTile(c) {
      try {
        if (String(c.tagName || '').toLowerCase() === 'video')
          return true;
        var chain = '', el = c;
        for (var i = 0; i < 5 && el; i++) {
          chain += ' ' + String(el.className || '');
          if (el.getAttribute && el.getAttribute('data-mid')) break;
          el = el.parentElement;
        }
        if (/media-video|video-thumb|video-item|message-video/i
            .test(chain)) return true;
        // sniff-album-pair-fix1: poster + 2 video tiles + caption
        // meta (罪恶清除工 screenshot, both tiles 48:38) gave
        // album=0: video thumbs carry media-photo class and the
        // duration badge is a sibling overlay, so the wrapper
        // duration test below breaks on bigCount>1 (poster in
        // the same grid). A duration badge geometrically INSIDE
        // this tile's rect is positive video evidence; the
        // poster rect contains no badge, so it stays a photo.
        try {
          var _cr = c.getBoundingClientRect
            ? c.getBoundingClientRect() : null;
          var _scope = (c.closest && c.closest('[data-mid]'))
            || c.parentElement;
          if (_cr && _cr.width >= 56 && _scope
              && _scope.querySelectorAll) {
            var _els = _scope.querySelectorAll('span, div');
            for (var _bi = 0; _bi < _els.length; _bi++) {
              var _bt = String(_els[_bi].textContent || '').trim();
              if (!/^\d{1,2}:\d{2}(:\d{2})?$/.test(_bt)) continue;
              var _br = _els[_bi].getBoundingClientRect
                ? _els[_bi].getBoundingClientRect() : null;
              if (!_br || _br.width <= 0) continue;
              var _cx = _br.left + _br.width / 2;
              var _cy = _br.top + _br.height / 2;
              if (_cx >= _cr.left - 4 && _cx <= _cr.right + 4
                  && _cy >= _cr.top - 4 && _cy <= _cr.bottom + 4)
                return true;
            }
          }
        } catch (e) {}
        if (/media-photo/i.test(chain)) return false;
        el = c.parentElement;
        for (var w = 0; w < 5 && el; w++) {
          var media = el.querySelectorAll
            ? el.querySelectorAll('video, img, canvas') : [];
          var bigCount = 0;
          for (var m = 0; m < media.length; m++) {
            var mr = media[m].getBoundingClientRect
              ? media[m].getBoundingClientRect() : null;
            if ((mr && mr.width >= 56 && mr.height >= 56)
                || /media-photo|media-video/i
                    .test(String(media[m].className || '')))
              bigCount++;
          }
          if (bigCount > 1) break;
          var wt = String(el.innerText || el.textContent || '');
          if (/(^|\s)\d{1,2}:\d{2}(:\d{2})?(\s|$)/.test(wt))
            return true;
          if (el.getAttribute && el.getAttribute('data-mid')) break;
          el = el.parentElement;
        }
      } catch (e) {}
      return false;
    }
    function albumTiles(el) {
      var out = [];
      out.photos = 0;
      try {
        var cand = el.querySelectorAll
          ? el.querySelectorAll('video, img, canvas') : [];
        for (var i = 0; i < cand.length; i++) {
          var c = cand[i], cls = String(c.className || '');
          if (/avatar|emoji|reaction|sticker/i.test(cls)) continue;
          var r = c.getBoundingClientRect
            ? c.getBoundingClientRect() : null;
          var big = r && r.width >= 56 && r.height >= 56;
          if (!big && !/media-photo|media-video/i.test(cls)) continue;
          if (!isVideoTile(c)) { out.photos++; continue; }
          var nested = false;
          for (var j = 0; j < out.length; j++)
            if (out[j].contains && out[j].contains(c)) nested = true;
          if (!nested) out.push(c);
        }
      } catch (e) {}
      return out;
    }
    // sniff-single-intro-fix1: a single-video meta can be
    // poster photo + video bubble (duration only, rawLen=9
    // log) + a neighbouring caption bubble carrying
    // 片名/导演/主演/类型/制片国家 with no 《》 title, so the
    // old 《》-only neighbour test rejected it and the player
    // launched descLen=1. Count distinct strong film fields;
    // a neighbouring caption needs at least three of them.
    function captionFieldCount(t) {
      var labels = [/片名|名称|剧名|标题\s*[:：]/, /导演\s*[:：]/,
        /主演|演员\s*[:：]/, /类型\s*[:：]/,
        /制片国家|国家\/地区|地区\s*[:：]/,
        /简介|剧情简介|剧情介绍|内容简介\s*[:：]/,
        /年份|年代\s*[:：]/, /语言\s*[:：]/];
      var n = 0;
      for (var i = 0; i < labels.length; i++)
        if (labels[i].test(t)) n++;
      return n;
    }
    // sniff-album-intro-fix1: album caption below the grid
    // can be only 名称:罪恶清除工 + 演员:... (2 fields);
    // the >=3 gate rejected it, descLen=0 titleLen=1 while
    // 分集(2) was right. A title field plus one more strong
    // field is same-meta caption evidence; adjacency/mid/
    // duration/title guards in albumCaptionNear still apply,
    // so another meta's intro cannot串 in.
    function captionStrong(t) {
      var n = captionFieldCount(t);
      if (n >= 3) return true;
      return n >= 2
        && /(?:片名|名称|剧名|标题)\s*[:：]/.test(t);
    }
    // sniff-album-intro-fix5: user correction -- log the
    // actual text evidence, do not guess from lengths.
    // Channel caption is public text; first 120 chars per
    // level/candidate go into the diag at line head.
    // Also innerText can miss virtualised/hidden caption
    // nodes; take the longer of innerText/textContent.
    function elText(el) {
      if (!el) return '';
      var a = String(el.innerText || '');
      var b = String(el.textContent || '');
      return b.length > a.length ? b : a;
    }
    function diagSnip(t) {
      return '[' + String(t || '').replace(/\s+/g, ' ')
        .trim().slice(0, 120) + ']';
    }
    // sniff-intro-identity-fix1: intro identity is bound to
    // the tapped video. Screenshot: title #设计师 but intro
    // from another meta (寻找1999的月老) -- a neighbouring
    // caption / longer text won over the tapped post's own
    // caption. Title mismatch = reject, empty intro beats
    // a wrong intro.
    function normIntroTitle(t) {
      return String(t || '').replace(/[#《》\s]/g, '')
        .replace(/(高清|超清|蓝光|HD|4K|1080P|720P)$/i, '')
        .toLowerCase();
    }
    function introTitlesMatch(a, b) {
      a = normIntroTitle(a); b = normIntroTitle(b);
      if (!a || !b) return false;
      return a === b || a.indexOf(b) >= 0 || b.indexOf(a) >= 0;
    }
    function introTitleOf(text) {
      var t = parseCatalog(text || '', '', text || '').title || '';
      if (/^\d{1,2}:\d{2}(:\d{2})?$/.test(t.trim())) return '';
      return t;
    }
    function introTextMatchesTitle(text, title) {
      var core = normIntroTitle(title);
      if (!core) return true;
      var ct = introTitleOf(text);
      if (ct) return introTitlesMatch(ct, title);
      return normIntroTitle(text).indexOf(core) >= 0;
    }
    function albumCaptionNear(msgEl) {
      try {
        // Own bubble already carries its caption (video +
        // 说明 in one post, e.g. 设计师): never borrow a
        // neighbouring meta's caption.
        var _ownRaw = msgEl ? String(msgEl.innerText
          || msgEl.textContent || '').slice(0, 4000) : '';
        if (stripViewerText(_ownRaw).length >= 40
            && (captionFieldCount(_ownRaw) >= 2
                || /《[^》]{2,60}》/.test(_ownRaw)))
          return '';
        var _ownTitle = introTitleOf(_ownRaw);
        // sniff-intro-fast-fix1: log 06:51 rawLen=9 album=0
        // descLen=1 title=duration. Neighbour scan missed the
        // caption, but poster+video+caption grouped in one
        // wrapper is structural same-meta proof: climb while
        // the wrapper holds exactly this one video tile and
        // few mids; a chat column (many tiles) stops the climb.
        try {
          var _w = msgEl;
          for (var _wi = 0; _wi < 6 && _w; _wi++) {
            _w = _w.parentElement;
            if (!_w || !_w.querySelectorAll) break;
            var _wt = albumTiles(_w);
            if (_wt.length > 1) break;
            var _wm = _w.querySelectorAll('[data-mid]');
            if (_wm.length > 4) break;
            var _wx = String(_w.innerText || _w.textContent || '')
              .slice(0, 4000);
            if (_wt.length === 1 && stripViewerText(_wx).length >= 40
                && (captionStrong(_wx)
                    || (/《[^》]{2,60}》/.test(_wx)
                        && /(简介|类型|主演|导演)/.test(_wx)))
                && introTextMatchesTitle(_wx, _ownTitle))
              return _wx;
          }
        } catch (e) {}
        var all = document.querySelectorAll('[data-mid]');
        var idx = -1;
        for (var a = 0; a < all.length; a++)
          if (all[a] === msgEl
              || (all[a].contains && msgEl && all[a].contains(msgEl))) { idx = a; break; }
        var offs = [1, -1, 2, -2, 3, -3, 4, -4, 5, -5];
        for (var o = 0; o < offs.length && idx >= 0; o++) {
          var nb = all[idx + offs[o]];
          if (!nb) continue;
          // sniff-album-fix5: the caption bubble itself holds an
          // album tile; skipping tile-bearing neighbours skipped
          // exactly the caption. Strong meta text below is the
          // guard, not tile absence.
          var nt = String(nb.innerText || nb.textContent || '').slice(0, 4000);
          if (stripViewerText(nt).length >= 40
              && /《[^》]{2,60}》/.test(nt)
              && /(简介|类型|主演|状态|第\s*\d+\s*[-~到至]?\s*\d*\s*集)/.test(nt)
              && introTextMatchesTitle(nt, _ownTitle))
            return nt;
          // sniff-single-intro-fix1: field-style caption in an
          // adjacent bubble of the SAME meta (poster + video +
          // caption). Guards against borrowing another meta's
          // intro: neighbour within 3 bubbles, message ids
          // near-consecutive when numeric, at least three
          // strong film fields, and the neighbour carries no
          // video tile of its own (a neighbour with its own
          // video is another meta; a poster photo is fine and
          // still never becomes an episode).
          if (stripViewerText(nt).length >= 40
              && captionStrong(nt)) {
            var _ownMid = parseInt(msgEl && msgEl.getAttribute
              ? (msgEl.getAttribute('data-mid') || '') : '', 10);
            var _nbMid = parseInt(nb.getAttribute
              ? (nb.getAttribute('data-mid') || '') : '', 10);
            var _midOk = !(isFinite(_ownMid) && isFinite(_nbMid))
              || Math.abs(_nbMid - _ownMid) <= 8;
            // Neighbour carrying a video tile was rejected
            // outright; caption bubbles can hold a poster/
            // thumb tile. Identity guard instead: reject
            // only a neighbour whose own duration differs
            // from the tapped tile duration.
            var _nbTiles = albumTiles(nb).length;
            var _durOk = true;
            try {
              // Own duration from the tapped bubble text;
              // st.tgIntent here may still be the previous tap.
              var _ownDur = 0;
              var _odm = _ownRaw.match(/(\d{1,2}):(\d{2}):(\d{2})/);
              if (_odm) _ownDur = ((+_odm[1]) * 3600
                + (+_odm[2]) * 60 + (+_odm[3])) * 1000;
              var _dm2 = nt.match(/(\d{1,2}):(\d{2}):(\d{2})/);
              if (_nbTiles > 0 && _ownDur > 0 && _dm2) {
                var _nbDur = ((+_dm2[1]) * 3600 + (+_dm2[2]) * 60
                  + (+_dm2[3])) * 1000;
                if (Math.abs(_nbDur - _ownDur) > 6000) _durOk = false;
              }
            } catch (e) {}
            if (_midOk && _durOk
                && introTextMatchesTitle(nt, _ownTitle))
              return nt;
          }
        }
      } catch (e) {}
      return '';
    }
    function albumContext(msgEl, ev) {
      try {
        var root = null, el = msgEl, tiles = [], rootTiles = [];
        for (var i = 0; i < 8 && el; i++) {
          tiles = albumTiles(el);
          var _txt = String(el.innerText || el.textContent || '');
          if (tiles.length >= 2 && tiles.length <= 12
              && _txt.length < 2500) {
            // Grouped wrapper = item bubbles + at most one
            // caption bubble; a chat column holding unrelated
            // posts has far more [data-mid] than tiles and is
            // rejected, so old/other videos never join 分集.
            var mids = el.querySelectorAll
              ? el.querySelectorAll('[data-mid]') : [];
            var ownMid = (el.getAttribute && el.getAttribute('data-mid')) ? 1 : 0;
            // Climbing to the caption bubble adds its own mid
            // (items + caption + bubble = tiles+2); allow that
            // only while the tile count is unchanged.
            if (mids.length + ownMid
                <= tiles.length + (tiles.photos || 0)
                   + 1 + (root ? 1 : 0)) {
              // sniff-album-fix5: album=3 but descLen=15 log.
              // The first qualifying ancestor is the grid alone,
              // whose text is only the tile durations
              // ("15:26 3:14 5:00" = 15 chars); the caption
              // (《片名》/类型/状态) sits in the bubble OUTSIDE
              // the grid. Keep climbing while the tile count is
              // unchanged and take the ancestor carrying the
              // caption; stop at the first ancestor that no
              // longer qualifies (chat column / other posts).
              if (root && tiles.length !== rootTiles.length) break;
              root = el; rootTiles = tiles;
              if (/《[^》]{2,60}》/.test(_txt)
                  && /(简介|类型|主演|状态)/.test(_txt)) break;
              el = el.parentElement;
              continue;
            }
          }
          if (root) break;
          el = el.parentElement;
        }
        tiles = rootTiles;
        if (!root) {
          var cap = albumCaptionNear(msgEl);
          if (cap) return { raw: cap, count: 0, tap: -1, eps: [] };
          return null;
        }
        var eps = [], tap = -1;
        // sniff-album-fix6: sibling tiles are thumbnails with no
        // stream address anywhere in the DOM and the viewer does
        // not preload them (reg=0 log), so 分集 can never be
        // filled from addresses alone. Remember each tile's own
        // message id + duration in grid order: the player shows
        // placeholder 分集 rows and tapping one clicks that tile
        // in the page, which makes TG load its stream address.
        var mids = [], durs = [];
        for (var t2 = 0; t2 < tiles.length; t2++) {
          var _tm = '';
          try {
            var _te = tiles[t2].closest
              ? tiles[t2].closest('[data-mid]') : null;
            _tm = _te && _te.getAttribute
              ? (_te.getAttribute('data-mid') || '') : '';
          } catch (e) {}
          mids.push(_tm);
          var _td = 0;
          try {
            var _tt = String((tiles[t2].closest
                && tiles[t2].closest('[data-mid]')
                ? tiles[t2].closest('[data-mid]').innerText : '')
              || tiles[t2].innerText || '');
            var _dm = _tt.match(/(\d{1,2}):(\d{2})(?::(\d{2}))?/);
            if (_dm) _td = ((parseInt(_dm[1], 10) * 60
              + parseInt(_dm[2], 10)) * ( _dm[3] ? 60 : 1)
              + (_dm[3] ? parseInt(_dm[3], 10) : 0)) * 1000;
            if (_dm && _dm[3]) _td = (parseInt(_dm[1], 10) * 3600
              + parseInt(_dm[2], 10) * 60
              + parseInt(_dm[3], 10)) * 1000;
          } catch (e) {}
          durs.push(_td);
        }
        if (ev && typeof ev.clientX === 'number') {
          for (var q = 0; q < tiles.length; q++) {
            var r = tiles[q].getBoundingClientRect
              ? tiles[q].getBoundingClientRect() : null;
            if (r && ev.clientX >= r.left && ev.clientX <= r.right
                && ev.clientY >= r.top && ev.clientY <= r.bottom) {
              tap = q; break;
            }
          }
        }
        // sniff-album-fix6: synthetic tile click (player 分集
        // placeholder) has no coordinates; the tapped message id
        // itself identifies the grid position.
        if (tap < 0 && msgEl && msgEl.getAttribute) {
          var _msgMid = msgEl.getAttribute('data-mid') || '';
          for (var q3 = 0; q3 < mids.length; q3++)
            if (_msgMid && mids[q3] === _msgMid) { tap = q3; break; }
        }
        for (var k = 0; k < tiles.length; k++) {
          var v = tiles[k];
          if (!v) continue;
          var src = '';
          if (String(v.tagName || '').toLowerCase() === 'video')
            src = v.currentSrc || v.src || '';
          if (!src || /^blob:/i.test(src)) {
            // sniff-album-fix5: unplayed album tiles are thumbnail
            // img/canvas, so the video-src path finds no sibling
            // addresses (albumEps=0 log). Any stream address the
            // tile itself carries in an attribute still counts;
            // nothing is clicked or loaded to obtain one.
            src = '';
            try {
              var _els = [v].concat(v.querySelectorAll
                ? Array.prototype.slice.call(
                    v.querySelectorAll('video, a, [href], [src]')) : []);
              for (var a2 = 0; a2 < _els.length && !src; a2++) {
                var _at = _els[a2].attributes || [];
                for (var b2 = 0; b2 < _at.length; b2++) {
                  var _av = String(_at[b2].value || '');
                  if (_av.indexOf('/stream/') >= 0
                      || _av.indexOf('/hls_stream/') >= 0) {
                    src = _av; break;
                  }
                }
              }
            } catch (e) {}
            if (!src) continue;
          }
          try { if (src) src = new URL(src, location.href).href; } catch (e) {}
          if (!src || /^blob:/i.test(src)) continue;
          if (src.indexOf('/stream/') < 0
              && src.indexOf('/hls_stream/') < 0
              && !RE_FILE.test(src) && !RE_MANIFEST.test(src)) continue;
          var d = (isFinite(v.duration) && v.duration > 0)
            ? Math.round(v.duration * 1000) : 0;
          eps.push({ url: src, dur: d, ord: k,
                     poster: isHttp(v.poster) ? v.poster : '' });
        }
        var raw = elText(root)
          .split('\n').filter(function (l) {
            return !/^\s*\d{1,2}:\d{2}(:\d{2})?\s*$/.test(l);
          }).join('\n').slice(0, 4000);
        var _introDiag = 'raw' + raw.length + 'f'
          + captionFieldCount(raw) + diagSnip(raw);
        if (!captionStrong(raw)) {
          // sniff-album-intro-fix3: fix2 still descLen=1.
          // The ancestor climb breaks on the FIRST guard
          // (tile count change or mid bound) before ever
          // reaching the bubble holding the caption, and
          // no log said which guard stopped it. Record
          // every level (textLen/fields/tiles/mids/stop
          // reason, never caption text), keep climbing
          // past a failed level, and accept a level only
          // when tiles unchanged + mids bounded (same
          // meta proof as before).
          try {
            var _ap = root;
            for (var _ai = 0; _ai < 10 && _ap; _ai++) {
              _ap = _ap.parentElement;
              if (!_ap || !_ap.querySelectorAll) {
                _introDiag += ' L' + _ai + ':noParent'; break;
              }
              var _atiles = albumTiles(_ap).length;
              var _amids = _ap.querySelectorAll('[data-mid]').length;
              var _atx = elText(_ap).slice(0, 6000);
              var _af = captionFieldCount(_atx);
              _introDiag += ' L' + _ai + ':t' + _atiles
                + 'm' + _amids + 'x' + _atx.length + 'f' + _af
                + diagSnip(_atx);
              if (_atiles !== tiles.length) {
                _introDiag += 'stopTiles'; continue;
              }
              if (_amids > tiles.length + (tiles.photos || 0) + 6) {
                _introDiag += 'stopMids'; continue;
              }
              if (captionStrong(_atx)) {
                var _ci = _atx.search(
                  /(?:片名|名称|剧名|标题)\s*[:：]/);
                raw = (_ci > 0 ? _atx.slice(_ci) : _atx)
                  .slice(0, 4000);
                _introDiag += 'hitClimb';
                break;
              }
            }
          } catch (e) { _introDiag += ' climbErr'; }
        }
        if (!captionStrong(raw)) {
          // sniff-album-intro-fix3: same-bubble caption is
          // the text block directly BELOW the album grid
          // in the same column (screenshot: grid, then
          // 名称/演员/类型/剧情 in the white bubble).
          // Geometry is the same-meta proof when DOM
          // ancestry guards stop the climb: caption top
          // just under grid bottom, x-overlapping the
          // grid; another post's caption sits far away.
          // Mid consecutiveness checked when available.
          try {
            var _bb = null;
            for (var _bi = 0; _bi < tiles.length; _bi++) {
              var _br = tiles[_bi].getBoundingClientRect
                ? tiles[_bi].getBoundingClientRect() : null;
              if (!_br || !_br.width) continue;
              if (!_bb) _bb = { left: _br.left, right: _br.right,
                                bottom: _br.bottom };
              else {
                _bb.left = Math.min(_bb.left, _br.left);
                _bb.right = Math.max(_bb.right, _br.right);
                _bb.bottom = Math.max(_bb.bottom, _br.bottom);
              }
            }
            var _best = null, _bestDy = 1e9, _cand = 0;
            if (_bb && document.createTreeWalker) {
              var _tw = document.createTreeWalker(
                document.body, NodeFilter.SHOW_TEXT);
              var _tn;
              while ((_tn = _tw.nextNode())) {
                if (!/(?:片名|名称|剧名|标题)\s*[:：]/
                      .test(_tn.nodeValue || '')) continue;
                _cand++;
                var _ce = _tn.parentElement;
                for (var _cu = 0; _cu < 4 && _ce; _cu++) {
                  var _ctx = elText(_ce).slice(0, 6000);
                  if (captionStrong(_ctx)) {
                    // Title text node position, not the whole
                    // bubble (which also holds the grid above).
                    var _cr = null;
                    try {
                      var _rg = document.createRange();
                      _rg.selectNodeContents(_tn);
                      _cr = _rg.getBoundingClientRect();
                    } catch (e) {}
                    if (!_cr || !_cr.width)
                      _cr = _ce.getBoundingClientRect
                        ? _ce.getBoundingClientRect() : null;
                    if (_cr && _cr.width >= 30) {
                      var _dy = _cr.top - _bb.bottom;
                      var _ov = Math.min(_cr.right, _bb.right)
                        - Math.max(_cr.left, _bb.left);
                      var _midOk2 = true;
                      try {
                        var _cm = _ce.closest
                          ? _ce.closest('[data-mid]') : null;
                        var _cmv = parseInt(_cm && _cm.getAttribute
                          ? (_cm.getAttribute('data-mid') || '')
                          : '', 10);
                        if (isFinite(_cmv) && mids.length) {
                          _midOk2 = false;
                          for (var _mi2 = 0; _mi2 < mids.length; _mi2++) {
                            var _mv = parseInt(mids[_mi2], 10);
                            if (isFinite(_mv)
                                && Math.abs(_cmv - _mv) <= 8)
                              _midOk2 = true;
                          }
                        }
                      } catch (e) {}
                      _introDiag += ' cand dy' + Math.round(_dy)
                        + 'ov' + Math.round(_ov)
                        + 'mid' + (_midOk2 ? 1 : 0)
                        + diagSnip(_ctx);
                      if (_dy > -80 && _dy < 1200
                          && _ov > 0
                          && _midOk2 && _dy < _bestDy) {
                        _bestDy = _dy;
                        var _ci2 = _ctx.search(
                          /(?:片名|名称|剧名|标题)\s*[:：]/);
                        _best = (_ci2 > 0 ? _ctx.slice(_ci2) : _ctx)
                          .slice(0, 4000);
                      }
                    }
                    break;
                  }
                  _ce = _ce.parentElement;
                }
              }
            }
            _introDiag += ' candN' + _cand;
            if (_best) { raw = _best; _introDiag += ' hitBelow'; }
          } catch (e) { _introDiag += ' belowErr'; }
        }
        if (!captionStrong(raw)) {
          // sniff-album-intro-fix4: fix3 geometry/climb still
          // descLen=1 and its diag sat at the truncated tail
          // of the intent line. Grouped album items carry
          // consecutive data-mid and the caption rides on one
          // item bubble, which may not be an ancestor of the
          // grid root nor within 200px geometry. Structural
          // proof instead: a [data-mid] within +-8 of a tile
          // mid, strong caption fields, and no video tile of
          // its own outside this album (another meta's bubble
          // fails that). Nearest mid wins.
          try {
            var _tileMids = [];
            for (var _tmi = 0; _tmi < mids.length; _tmi++) {
              var _tmv = parseInt(mids[_tmi], 10);
              if (isFinite(_tmv)) _tileMids.push(_tmv);
            }
            var _near = null, _nearDiff = 99, _nearN = 0;
            if (_tileMids.length) {
              var _allMid = document.querySelectorAll('[data-mid]');
              for (var _ni = 0; _ni < _allMid.length; _ni++) {
                var _nel = _allMid[_ni];
                var _nmv = parseInt(_nel.getAttribute
                  ? (_nel.getAttribute('data-mid') || '') : '', 10);
                if (!isFinite(_nmv)) continue;
                var _nd = 99;
                for (var _nj = 0; _nj < _tileMids.length; _nj++)
                  _nd = Math.min(_nd,
                    Math.abs(_nmv - _tileMids[_nj]));
                if (_nd > 8) continue;
                var _ntx = elText(_nel).slice(0, 6000);
                _introDiag += ' nearMid' + _nmv + 'd' + _nd
                  + 'x' + _ntx.length + 'f'
                  + captionFieldCount(_ntx) + diagSnip(_ntx);
                if (!captionStrong(_ntx)) continue;
                _nearN++;
                var _ntiles = albumTiles(_nel);
                var _foreign = false;
                for (var _nk = 0; _nk < _ntiles.length; _nk++)
                  if (tiles.indexOf(_ntiles[_nk]) < 0)
                    _foreign = true;
                if (_foreign) continue;
                if (_nd < _nearDiff) {
                  _nearDiff = _nd;
                  var _nci = _ntx.search(
                    /(?:片名|名称|剧名|标题)\s*[:：]/);
                  _near = (_nci > 0 ? _ntx.slice(_nci) : _ntx)
                    .slice(0, 4000);
                }
              }
            }
            _introDiag += ' nearN' + _nearN
              + 'nearD' + (_near ? _nearDiff : -1);
            if (_near) { raw = _near; _introDiag += ' hitNear'; }
          } catch (e) { _introDiag += ' nearErr'; }
        }
        if (!captionStrong(raw)
            && !/《[^》]{2,60}》/.test(raw)) {
          var cap2 = albumCaptionNear(msgEl);
          _introDiag += ' cap2' + (cap2 ? cap2.length : 0)
            + diagSnip(cap2 || '');
          if (cap2) raw = (raw + '\n' + cap2).slice(0, 4000);
        }
        return { raw: raw, count: tiles.length, tap: tap, eps: eps, mids: mids, durs: durs,
                 photos: tiles.photos || 0,
                 diag: 'hit' + (captionStrong(raw) ? 1 : 0)
                   + 'cap' + raw.length + ' ' + _introDiag };
      } catch (e) { return null; }
    }
    // sniff-album-fix1: 分集 rows for this album only: DOM album
    // siblings first (grid order), then stream docIds first seen
    // since the tap (viewer preload of the other album items).
    // Current video and the replaced previous video are excluded.
    function collectEps(curUrl, intro) {
      var out = [], seen = {};
      try {
        var curDoc = tgDocId(curUrl);
        if (curDoc) seen[curDoc] = 1;
        if (curUrl) seen[curUrl] = 1;
        var add = function (u, dur, poster, ord) {
          try { if (u) u = new URL(u, location.href).href; } catch (e) {}
          if (!u || seen[u] || /^blob:/i.test(u)) return;
          var doc = tgDocId(u);
          if (doc && (seen[doc] || doc === st.tgExcludeDoc)) return;
          if (isTg && u.indexOf('/stream/') < 0
              && u.indexOf('/hls_stream/') < 0) return;
          // sniff-go-meta-fix1: no tile slot, no episode row.
          if (albumOk && (typeof ord !== 'number' || ord < 0
              || ord >= it.albumCount)) return;
          seen[u] = 1; if (doc) seen[doc] = 1;
          // sniff-eps-simclick-fix1: every album row carries its
          // tile mid, so tapping 分集 can close the player and
          // simulate-click that tile; sniff then wakes media3.
          // Only when tile mids are distinct (grouped tiles
          // sharing one bubble mid cannot be clicked apart).
          var _rowMid = '';
          try {
            if (albumOk && it && it.albumMids
                && typeof ord === 'number' && ord >= 0
                && ord < it.albumCount) {
              var _cand = String(it.albumMids[ord] || '');
              var _dupMid = false;
              for (var _q = 0; _q < it.albumCount; _q++) {
                if (_q !== ord
                    && String(it.albumMids[_q] || '') === _cand)
                  _dupMid = true;
              }
              if (_cand && !_dupMid) _rowMid = _cand;
            }
          } catch (e) {}
          out.push({ url: u, mid: _rowMid,
                     title: (intro && intro.title) || '',
                     desc: (intro && intro.desc) || '',
                     source: (intro && intro.source) || '',
                     dur: dur || 0, poster: poster || '',
                     ord: (typeof ord === 'number' ? ord : -1) });
        };
        var it = st.tgIntent;
        // sniff-intro-eps-fix3: re-read the tapped album bubble at
        // payload/launch time; sibling grid videos may only have
        // stream src after the tap opened the viewer.
        var freshEps = [];
        try {
          if (it && it.mid) {
            var sameEl = document.querySelector(
              '[data-mid="' + it.mid + '"]');
            var fresh = sameEl ? albumContext(sameEl) : null;
            if (fresh && fresh.eps) freshEps = fresh.eps;
            if (fresh && fresh.count > (it.albumCount || 0))
              it.albumCount = fresh.count;
            if (fresh && fresh.mids && fresh.mids.length)
              it.albumMids = fresh.mids;
            if (fresh && fresh.durs && fresh.durs.length)
              it.albumDurs = fresh.durs;
            if (fresh && typeof fresh.photos === 'number')
              it.albumPhotos = fresh.photos;
          }
        } catch (e) {}
        // sniff-eps-current-fix2: one video must not gain 分集.
        // albumContext climbing can group a neighbouring post's
        // tile with the tapped single video (album=2 ph=1 log on
        // a single-video meta), and registry/placeholder rows
        // then invent an episode. A real TG album's tile message
        // ids are distinct and near-consecutive, and tile bubbles
        // carry only a duration (at most one caption bubble may
        // carry text). Anything else is not an album for 分集:
        // no registry sibling, no placeholder, no curOrd. This
        // only gates episode rows; sniff candidate/notify/
        // direct/relay and placeholder simulate-click unchanged.
        var albumOk = false;
        try {
          if (it && it.albumCount >= 2 && it.albumMids
              && it.albumMids.length >= it.albumCount) {
            var _seen = {}, _min = 0, _max = 0, _long = 0;
            albumOk = true;
            for (var q4 = 0; q4 < it.albumCount; q4++) {
              var _mid4 = String(it.albumMids[q4] || '');
              var _num = parseInt(_mid4, 10);
              if (!_mid4 || _seen[_mid4] || !isFinite(_num)) {
                albumOk = false; break;
              }
              _seen[_mid4] = 1;
              if (!_min || _num < _min) _min = _num;
              if (_num > _max) _max = _num;
              var _el4 = document.querySelector(
                '[data-mid="' + _mid4 + '"]');
              var _tx4 = _el4 ? String(_el4.innerText
                || _el4.textContent || '')
                .replace(/\d{1,2}:\d{2}(:\d{2})?/g, '')
                .replace(/\s+/g, '') : '';
              if (_tx4.length > 24) _long++;
            }
            if (albumOk && (_max - _min
                > it.albumCount + 2 + (it.albumPhotos || 0)
                || _long > 1)) albumOk = false;
          }
        } catch (e) { albumOk = false; }
        // sniff-eps-flow-fix1: pending switch names the current
        // slot by tile mid; trust it over albumTap guessing.
        try {
          if (st.epSwitch && (now() - st.epSwitch.at) < 120000
              && st.epSwitch.mids && st.epSwitch.mids.length >= 2
              && it) {
            it.albumMids = st.epSwitch.mids.slice();
            it.albumCount = st.epSwitch.mids.length;
            albumOk = true;
          }
        } catch (e) {}
        var albumCount = albumOk ? it.albumCount : 0;
        // sniff-album-fix2: current video's album position. The
        // tapped grid index, unless the current docId is itself a
        // DOM album item (viewer swiped to another album video).
        st.tgCurOrd = -1;
        if (it && albumCount > 0) {
          st.tgCurOrd = (typeof it.albumTap === 'number')
            ? it.albumTap : -1;
          // sniff-direct-ready-fix1: tap on the caption/grid
          // container leaves albumTap=-1 (log curOrd=-1,
          // index=-1, current episode unmarked). The tapped
          // message id itself is a tile identity: if it is one
          // of this meta's tile mids, that slot is current.
          if (st.tgCurOrd < 0 && it.mid && it.albumMids) {
            for (var q5 = 0; q5 < it.albumMids.length; q5++) {
              if (String(it.albumMids[q5] || '') === String(it.mid)) {
                st.tgCurOrd = q5; break;
              }
            }
          }
          try {
            if (st.epSwitch && (now() - st.epSwitch.at) < 120000
                && st.epSwitch.mids) {
              var _swOrd = st.epSwitch.mids.indexOf(
                String(st.epSwitch.mid));
              if (_swOrd >= 0) st.tgCurOrd = _swOrd;
            }
          } catch (e) {}
          if (it.albumEps) {
            for (var m = 0; m < it.albumEps.length; m++) {
              if (curDoc && tgDocId(it.albumEps[m].url) === curDoc
                  && typeof it.albumEps[m].ord === 'number')
                st.tgCurOrd = it.albumEps[m].ord;
            }
          }
        }
        var knownOrd = {};
        if (st.tgCurOrd >= 0) knownOrd[st.tgCurOrd] = 1;
        for (var f = 0; albumOk && f < freshEps.length; f++) {
          var fo = (typeof freshEps[f].ord === 'number')
            ? freshEps[f].ord : -1;
          if (fo >= 0) knownOrd[fo] = 1;
          // sniff-direct-ready-fix1: a fresh DOM row whose
          // stream is the current video names the current slot.
          if (fo >= 0 && curDoc
              && tgDocId(freshEps[f].url) === curDoc)
            st.tgCurOrd = fo;
          add(freshEps[f].url, freshEps[f].dur,
              freshEps[f].poster, fo);
        }
        if (albumOk && it && it.albumEps) {
          for (var i = 0; i < it.albumEps.length; i++) {
            var ao = (typeof it.albumEps[i].ord === 'number')
              ? it.albumEps[i].ord : -1;
            if (ao >= 0) knownOrd[ao] = 1;
            add(it.albumEps[i].url, it.albumEps[i].dur,
                it.albumEps[i].poster, ao);
          }
        }
        // sniff-go-meta-fix1: borrow the Go service's data
        // model. There a grouped_id + msgID set IS the episode
        // list; here the current meta's tile mids are that set.
        // Episodes come only from this meta's tiles: a tile
        // with a DOM stream address is a real row, a tile
        // without one is a placeholder row carrying its mid,
        // tapped by simulate-clicking the tile so sniff wakes
        // media3. The old registry guess (viewer-preloaded
        // streams from the last 10min poured into unclaimed
        // slots) is removed: those streams have no tile
        // identity, so another meta's preload could pose as
        // this meta's episode. Sniff candidate/notify/direct/
        // relay untouched; tgStreams is still written by the
        // sniff paths, just no longer read for episodes.
        st._epsDiag = 'sniff-go-meta-fix1 albumOk=' + albumOk
          + ' album=' + albumCount + ' reg=0'
          + ' sniff-eps-video-only-fix1 photos='
          + ((it && it.albumPhotos) || 0);
        // sniff-album-fix6: slots still without an address become
        // placeholder rows carrying the tile message id, but only
        // when every tile has its own distinct mid (grouped tiles
        // sharing one bubble mid cannot be clicked apart).
        var _ph = 0;
        try {
          if (albumOk && it && it.albumMids
              && it.albumMids.length >= it.albumCount) {
            var _seenMid = {}, _distinct = true;
            for (var q2 = 0; q2 < it.albumCount; q2++) {
              var _mm = it.albumMids[q2];
              if (!_mm || _seenMid[_mm]) { _distinct = false; break; }
              _seenMid[_mm] = 1;
            }
            if (_distinct) {
              for (var s3 = 0; s3 < it.albumCount; s3++) {
                if (knownOrd[s3] || s3 === st.tgCurOrd) continue;
                out.push({ url: '', mid: it.albumMids[s3],
                  title: (intro && intro.title) || '',
                  desc: (intro && intro.desc) || '',
                  source: (intro && intro.source) || '',
                  dur: (it.albumDurs && it.albumDurs[s3]) || 0,
                  poster: '', ord: s3 });
                _ph++;
              }
            }
          }
        } catch (e) {}
        st._epsDiag = (st._epsDiag || ('sniff-go-meta-fix1 albumOk=' + albumOk + ' album=' + albumCount + ' reg=0')) + ' ph=' + _ph;
        out.sort(function (a, b) {
          var x = a.ord < 0 ? 99 : a.ord, y = b.ord < 0 ? 99 : b.ord;
          return x - y;
        });
      } catch (e) {}
      return out.slice(0, 11);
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
          // sniff-album-fix1: own bubble/viewer text short but the
          // tapped album bubble carries the caption below the grid;
          // use that same-album text (never another message).
          if (stripViewerText(mt).length < 30 && st.tgIntent
              && st.tgIntent.albumRaw && intentDocOk(urlHint)
              && introTextMatchesTitle(st.tgIntent.albumRaw,
                   st.tgIntent.title)
              && stripViewerText(st.tgIntent.albumRaw).length
                   > stripViewerText(mt).length) {
            mt = st.tgIntent.albumRaw; curText = mt;
          }
          // sniff-single-intro-fix1: single video whose caption
          // is the neighbouring bubble (poster + video +
          // 片名/导演/主演说明) and was not captured at tap time.
          // Re-read only the bubbles adjacent to the tapped
          // message id; albumCaptionNear's field/mid/no-video
          // guards keep another meta's intro out. Title then
          // comes from 片名 via parseCatalog below.
          if (stripViewerText(mt).length < 30 && st.tgIntent
              && st.tgIntent.mid && intentDocOk(urlHint)) {
            try {
              var _own = document.querySelector(
                '[data-mid="' + st.tgIntent.mid + '"]');
              var _cap = _own ? albumCaptionNear(_own) : '';
              if (_cap && stripViewerText(_cap).length
                  > stripViewerText(mt).length) {
                mt = _cap; curText = _cap;
                if (!st.tgIntent.albumRaw)
                  st.tgIntent.albumRaw = _cap;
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
          // sniff-intro-only-fix1: no whole-chat tgMessageText()
          // fallback -- it picks the highest-scored caption in
          // the page, which is routinely a different video.
          // Short/absent own caption = empty intro, not borrowed.
          // sniff-meta-intro-fix1: same-meta intro carried on
          // the intent (inherited across episode sim-clicks)
          // fills in when this tile/viewer text is only a
          // duration. intentDocOk keeps another meta's intro out.
          if (stripViewerText(mt).length < 30 && st.tgIntent
              && st.tgIntent.desc && intentDocOk(urlHint)
              && introTextMatchesTitle(st.tgIntent.desc,
                   st.tgIntent.title)
              && stripViewerText(st.tgIntent.desc).length
                   > stripViewerText(mt).length) {
            mt = st.tgIntent.desc; curText = mt;
          }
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
      var _ft = cat.title || cleanText(title, 160);
      if (/^\d{1,2}:\d{2}(:\d{2})?$/.test(_ft.trim())) _ft = '';
      if (!_ft && st.tgIntent && st.tgIntent.title
          && !/^\d{1,2}:\d{2}(:\d{2})?$/.test(st.tgIntent.title.trim()))
        _ft = st.tgIntent.title;
      return { title: _ft, desc: finalDesc, source: cleanText(source, 80), poster: collectPoster(v, null) };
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
        // sniff-eps-flow-fix1: pending switch waits for the
        // clicked tile's stream; old doc notify/direct blocked.
        if (st.epSwitch && (now() - st.epSwitch.at) < 120000
            && tgDocId(url) && tgDocId(url) === st.epSwitch.oldDoc)
          return false;
        if (!url || (st.tgExcludeDoc && tgDocId(url) === st.tgExcludeDoc
            && intent && (now() - intent.at) < 120000)) {
          if (intent && (now() - intent.at) < 120000
              && (now() - (st._diagAt || 0)) > 5000) {
            st._diagAt = now();
            try { if (api.sniffDiag) api.sniffDiag('waiting url=' + !!url + ' excl=' + !!st.tgExcludeDoc + ' viewer=' + !!viewer); } catch (e) {}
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
        // sniff-tap-identity-fix1: neighbour preload must not
        // bind as the tapped video (point A play B).
        var _idS = tappedIdentity(tgDocId(url),
          d ? Math.round(d * 1000) : 0);
        if (_idS !== 'ok') {
          if (intent && (now() - (st._diagAt || 0)) > 5000) {
            st._diagAt = now();
            try { if (api.sniffDiag) api.sniffDiag(
              'sniff-tap-identity-fix1 takeover hold state='
              + _idS + ' seq=' + (intent.seq || 0)
              + ' mid=' + (intent.mid || '') + ' doc='
              + tgDocId(url) + ' intentDur='
              + (intent.durMs || 0) + ' durMs='
              + (d ? Math.round(d * 1000) : 0)); } catch (e) {}
          }
          return false;
        }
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
          eps: collectEps(url, intro), curOrd: st.tgCurOrd,
          curMid: (st.tgIntent && st.tgIntent.albumMids
            && st.tgCurOrd >= 0)
            ? String(st.tgIntent.albumMids[st.tgCurOrd] || '') : ''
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
          if (!prevN || improved) maybeDirect(payload, v);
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
      // sniff-eps-flow-fix1: same old-doc block on handoff path.
      if (st.epSwitch && (now() - st.epSwitch.at) < 120000
          && tgDocId(url) && tgDocId(url) === st.epSwitch.oldDoc)
        return false;
      if (tgBlobWait(url)) return false; // tg-takeover-fix2
      if (isTg && tappedIdentity(tgDocId(url),
            _d ? Math.round(_d * 1000) : 0) !== 'ok') return false;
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
        eps: collectEps(url, intro), curOrd: st.tgCurOrd,
          curMid: (st.tgIntent && st.tgIntent.albumMids
            && st.tgCurOrd >= 0)
            ? String(st.tgIntent.albumMids[st.tgCurOrd] || '') : ''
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
        if ((!prevN && userWants()) || improved) return maybeDirect(payload, v);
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
      // browser-tg-mem-fix2: 轮询 1s->2.5s 节流，TG 重 DOM 每秒
      // querySelectorAll + getBoundingClientRect 强制布局吃渲染
      // 进程；宽度改 clientWidth。TG 未播视频停预加载，频道流
      // 多个视频同时缓冲是渲染内存大头。点击接管身份不变，
      // 事件路径仍即时，轮询只是兜底。
      var _pollN = 0;
      var _isoN = 0;
      setInterval(function () {
        try {
          // browser-tg-chan-fix17: fix12-fix14 iso/scan-stop never
          // landed in tip, poll kept scanning TG channel. TG poll
          // now stops scanning unconditionally (click events stay),
          // iso logs before the hidden gate, first poll must write.
          if (false && isTg) { // browser-tg-chan-fix23 poll restored
            // browser-tg-chan-fix18: videos=0 yet renderer still
            // reclaimed before entering a channel, so TG poll now
            // does zero DOM work (no querySelectorAll, no preload
            // loop); click-event takeover stays. Native/SW block
            // covers media preload. Log once only.
            if (_isoN === 0) {
              try { console.log('browser-tg-chan-fix18 iso poll=off host='
                + location.hostname + ' hidden=' + document.hidden); }
              catch (e) {}
            }
            _isoN++;
            return;
          }
          if (document.hidden) return;
          _pollN++;
          if (isTg && _pollN === 1) {
            try { console.log('browser-tg-chan-fix23 poll=on host='
              + location.hostname); } catch (e) {}
          }
          if (isTg) tgTakeover();
          var vs = document.querySelectorAll('video');
          var _pre = 0;
          for (var i = 0; i < vs.length; i++) {
            var v = vs[i];
            if (isTg && v.paused && v.preload !== 'none') {
              try { v.preload = 'none'; v.removeAttribute('autoplay'); _pre++; } catch (e) {}
            }
            if (!v.paused || (isTg && v.clientWidth >= 300)) { watch(v); handoff(v); }
          }
          if (_pollN % 12 === 0) {
            try { console.log('browser-tg-mem-fix2 poll n=' + _pollN
              + ' videos=' + vs.length + ' preloadNone=' + _pre); } catch (e) {}
          }
        } catch (e) {}
      }, 2500);
    } catch (e) {}
  } catch (e) {}
})();
