// cctv-capture-record: appendBuffer wrap is detected (mosaic).
// Record decoded video element via captureStream instead.
(function () {
  try {
    if (window.__wmCdrm) return;
    var api = window.WebMonkeyMedia3;
    if (!api) return;
    var rec = null, seq = 0, on = false;
    function diag(m) { try { api.mseDiag(m); } catch (e) {} }
    function b64(buf) {
      var bytes = new Uint8Array(buf), bin = '', CH = 32768;
      for (var i = 0; i < bytes.length; i += CH)
        bin += String.fromCharCode.apply(null, bytes.subarray(i, i + CH));
      return btoa(bin);
    }
    window.__wmCdrm = {
      start: function () {
        if (on) return 'already-on';
        var v = document.querySelector('video');
        if (!v || !v.captureStream) return 'no-video ready=' + (v && v.readyState);
        try {
          var stream = v.captureStream();
          rec = new MediaRecorder(stream, {
            mimeType: 'video/webm;codecs=vp8,opus',
            videoBitsPerSecond: 2500000, audioBitsPerSecond: 128000 });
          rec.ondataavailable = function (ev) {
            if (!ev.data || !ev.data.size) return;
            diag('cctv-capture chunk size=' + ev.data.size);
            ev.data.arrayBuffer().then(function (buf) {
              try { api.mseChunk('video/webm', ++seq, b64(buf)); } catch (e) {}
            });
          };
          rec.onerror = function (e) { diag('cctv-capture err ' + e); };
          rec.start(1000);
          setInterval(function () {
            try {
              if (v.paused) v.play();
              diag('cctv-capture alive paused=' + v.paused + ' ready=' + v.readyState + ' t=' + v.currentTime.toFixed(1) + ' rec=' + rec.state);
            } catch (e) {}
          }, 5000);
          on = true;
          diag('cctv-capture started ready=' + v.readyState);
          return 'ok capture started';
        } catch (e) { return 'fail ' + e; }
      },
      stop: function () {
        on = false;
        try { if (rec && rec.state !== 'inactive') rec.stop(); } catch (e) {}
        rec = null;
        return 'stopped';
      }
    };
    diag('cctv-capture hook ready');
  } catch (e) {}
})();
