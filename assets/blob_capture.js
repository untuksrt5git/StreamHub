(function () {
  'use strict';
  if (window.__streamhubBlobCapture) return;
  window.__streamhubBlobCapture = true;
  var originalCreate = URL.createObjectURL;
  var MAX_BYTES = 30 * 1024 * 1024;
  var CHUNK_CHARS = 32768; // multiple of four so each base64 chunk decodes independently
  function send(url, index, total, chunk) {
    var message = { __streamhubBlob: 1, id: url, index: index, total: total, chunk: chunk };
    try {
      if (window === top) {
        var bridge = window.StreamHubNativeBridge;
        if (bridge && bridge.postMessage) {
          bridge.postMessage(JSON.stringify({ __streamhubBridge: 1, name: 'blobChunk',
            args: [url, index, total, chunk], token: window.__streamhubNativeToken || '', page: location.href }));
        }
      } else {
        parent.postMessage(message, '*');
      }
    } catch (e) { /* A frame may be detached while the Blob is being read. */ }
  }
  URL.createObjectURL = function (value) {
    var url = originalCreate.call(this, value);
    try {
      if (!(value instanceof Blob) || value.size <= 0 || value.size > MAX_BYTES) return url;
      var type = String(value.type || '').toLowerCase();
      if (type && !(type.indexOf('text/') === 0 || type.indexOf('application/x-subrip') === 0
          || type.indexOf('application/octet-stream') === 0 || type.indexOf('application/vnd') === 0)) return url;
      var reader = new FileReader();
      reader.onload = function () {
        try {
          var data = String(reader.result || '');
          var comma = data.indexOf(',');
          if (comma < 0) return;
          var encoded = data.slice(comma + 1);
          var total = Math.ceil(encoded.length / CHUNK_CHARS);
          if (!total || total > 1400) return;
          for (var i = 0; i < total; i++)
            send(url, i, total, encoded.slice(i * CHUNK_CHARS, (i + 1) * CHUNK_CHARS));
        } catch (e) { }
      };
      reader.readAsDataURL(value);
    } catch (e) { }
    return url;
  };
})();
