(function () {
  'use strict';
  if (window.__streamhubBlobCapture) return;
  window.__streamhubBlobCapture = true;
  var originalCreate = URL.createObjectURL;
  var MAX_BYTES = 30 * 1024 * 1024;
  var CHUNK_CHARS = 32768; // multiple of four so each base64 chunk decodes independently
  var captureNames = window.__streamhubZimubabaFilenameCapture === true;
  var namesByUrl = Object.create(null);

  function usefulName(value) {
    var name = String(value || '').trim();
    var lower = name.toLowerCase().replace(/\\s+/g, ' ');
    if (!name || /^(download|unduh)(\\s+(subtitle|subtitles|sub|caption|original(\\s+srt)?|srt))?$/.test(lower)
        || /^(subtitle|subtitles|original srt|original subtitle|srt|file|blob)$/.test(lower)) return '';
    return name.slice(0, 512);
  }

  function rememberAnchor(anchor) {
    if (!captureNames || !anchor) return;
    var url = String(anchor.href || '');
    if (url.indexOf('blob:') !== 0) return;
    var candidates = [anchor.getAttribute('download'), anchor.getAttribute('data-filename'),
      anchor.getAttribute('title'), anchor.getAttribute('aria-label'), anchor.innerText, anchor.textContent];
    for (var i = 0; i < candidates.length; i++) {
      var name = usefulName(candidates[i]);
      if (name) { namesByUrl[url] = name; return; }
    }
  }

  if (captureNames) {
    document.addEventListener('click', function (event) {
      var target = event.target;
      var anchor = target && target.closest ? target.closest('a') : null;
      if (anchor) rememberAnchor(anchor);
    }, true);
  }

  function currentName(url) {
    if (!captureNames) return '';
    if (namesByUrl[url]) return namesByUrl[url];
    // DL_HOOK also tracks top-frame anchors; require an exact URL match.
    if (window.__dlUrl === url)
      return usefulName(window.__dl) || usefulName(window.__dlText);
    return '';
  }

  function send(url, index, total, chunk, fileName) {
    var message = { __streamhubBlob: 1, id: url, index: index, total: total, chunk: chunk };
    if (captureNames && fileName) message.fileName = fileName;
    try {
      if (window === top) {
        var bridge = window.StreamHubNativeBridge;
        if (bridge && bridge.postMessage) {
          var args = [url, index, total, chunk];
          if (captureNames && fileName) args.push(fileName);
          bridge.postMessage(JSON.stringify({ __streamhubBridge: 1, name: 'blobChunk',
            args: args, token: window.__streamhubNativeToken || '', page: location.href }));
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
          function emit(attempt) {
            var fileName = currentName(url);
            // The object URL is commonly created just before the download anchor is clicked.
            if (captureNames && !fileName && attempt < 15) {
              setTimeout(function () { emit(attempt + 1); }, 100);
              return;
            }
            for (var i = 0; i < total; i++)
              send(url, i, total, encoded.slice(i * CHUNK_CHARS, (i + 1) * CHUNK_CHARS), fileName);
            delete namesByUrl[url];
          }
          emit(0);
        } catch (e) { }
      };
      reader.readAsDataURL(value);
    } catch (e) { }
    return url;
  };
})();
