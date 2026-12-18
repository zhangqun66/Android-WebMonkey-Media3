// cctv-minimal-hook: standalone CDRM MSE capture only.
(function () {
  try {
    if (window.__wmCdrmHook) return;
    var api = window.WebMonkeyMedia3;
    if (!api) return;
    window.__wmCdrmHook = true;
    var st = { enabled: true };
    function now() { return Date.now(); }
    function isHttp(u) { return /^https?:\/\//i.test(u || ''); }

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
      try { window.__wmNative.set(MS.prototype.addSourceBuffer, 'function addSourceBuffer() { [native code] }'); } catch (e) {}
      // cctv-stealth: player checks native functions; spoof toString
      try {
        var _fts = Function.prototype.toString;
        var _native = new WeakMap();
        _native.set(MS.prototype.addSourceBuffer, 'function addSourceBuffer() { [native code] }');
        Function.prototype.toString = function () {
          if (_native.has(this)) return _native.get(this);
          return _fts.call(this);
        };
        window.__wmNative = _native;
      } catch (e) {}
      var _append = SourceBuffer.prototype.appendBuffer;
      try { window.__wmNative.set(_append, 'function appendBuffer() { [native code] }'); } catch (e) {}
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
      try { window.__wmNative.set(SourceBuffer.prototype.appendBuffer, 'function appendBuffer() { [native code] }'); } catch (e) {}
    } else {
      cdrmDiag('no MSE in this frame ' + cdrmStatus());
    }
  } catch (e) { cdrmDiag('hook fail ' + e); }
}
  } catch (e) {}
})();
