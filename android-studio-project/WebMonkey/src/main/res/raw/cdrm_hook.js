// cctv-ab-minimal: only appendBuffer passthrough wrap, nothing else.
(function () {
  try {
    if (window.__wmCdrmMin) return;
    window.__wmCdrmMin = 1;
    var _append = SourceBuffer.prototype.appendBuffer;
    SourceBuffer.prototype.appendBuffer = function (data) {
      return _append.apply(this, arguments);
    };
    try { window.WebMonkeyMedia3.mseDiag('cctv-ab-minimal hook installed'); } catch (e) {}
  } catch (e) {}
})();
