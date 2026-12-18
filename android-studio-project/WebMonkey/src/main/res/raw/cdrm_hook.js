// cctv-capturestream-probe: appendBuffer wrap is detected by
// player (mosaic). Probe captureStream/MediaRecorder instead.
(function () {
  try {
    var api = window.WebMonkeyMedia3;
    function diag(m) { try { api.mseDiag(m); } catch (e) {} }
    var n = 0;
    var t = setInterval(function () {
      n++;
      var v = document.querySelector('video');
      if (v && v.readyState >= 2) {
        clearInterval(t);
        var cs = !!(v.captureStream || v.mozCaptureStream);
        var mr = typeof MediaRecorder !== 'undefined';
        var types = ['video/webm;codecs=vp9,opus','video/webm;codecs=vp8,opus','video/webm','video/mp4'];
        var ok = types.filter(function (x) { try { return mr && MediaRecorder.isTypeSupported(x); } catch (e) { return false; } });
        diag('cctv-capture-probe ready=' + v.readyState + ' captureStream=' + cs
          + ' recorder=' + mr + ' types=' + ok.join('|'));
      } else if (n > 40) { clearInterval(t); diag('cctv-capture-probe no-video'); }
    }, 2000);
  } catch (e) {}
})();
