(function () {
  'use strict';
  if (window.__streamhubBlobCapture) return;
  window.__streamhubBlobCapture = true;
  var originalCreate = URL.createObjectURL;
  var MAX_BYTES = 30 * 1024 * 1024;
  var CHUNK_CHARS = 32768;
  var captureNames = window.__streamhubZimubabaFilenameCapture === true;
  var namesByUrl = Object.create(null);
  var namesByBlob = typeof WeakMap === 'function' ? new WeakMap() : null;
  var namesByResponse = typeof WeakMap === 'function' ? new WeakMap() : null;

  function usefulName(value) {
    var name = String(value || '').trim();
    var lower = name.toLowerCase().replace(/\s+/g, ' ');
    if (!name || /^(download|unduh)(\s+(subtitle|subtitles|sub|caption|original(\s+srt)?|srt))?$/.test(lower)
        || /^(subtitle|subtitles|original srt|original subtitle|srt|file|blob)$/.test(lower)) return '';
    var base = name.replace(/\.(srt|vtt|ass|ssa)$/i, '').toLowerCase();
    if (!base || /^(subtitle|download|file|blob|unknown|original srt|original subtitle)$/.test(base)
        || /^[a-f0-9]{20,}$/.test(base) || /^subfetch[_-]/i.test(base)) return '';
    return name.slice(0, 512);
  }

  function decodeName(value) {
    value = String(value || '').trim().replace(/^["']|["']$/g, '');
    try { return decodeURIComponent(value.replace(/\+/g, '%20')); } catch (e) { return value; }
  }

  function dispositionName(header) {
    var value = String(header || '');
    var extended = /filename\*\s*=\s*(?:UTF-8''|utf-8'[^']*')?([^;]+)/i.exec(value);
    if (extended) {
      var name = usefulName(decodeName(extended[1]));
      if (name) return name;
    }
    var plain = /filename\s*=\s*(?:"([^"]+)"|([^;]+))/i.exec(value);
    return plain ? usefulName(decodeName(plain[1] || plain[2])) : '';
  }

  function urlName(value) {
    try {
      var url = new URL(value, location.href);
      var queryName = url.searchParams.get('filename') || url.searchParams.get('fileName')
        || url.searchParams.get('name') || url.searchParams.get('file');
      var candidate = queryName || url.pathname.substring(url.pathname.lastIndexOf('/') + 1);
      candidate = decodeName(candidate);
      return /\.(srt|vtt|ass|ssa)$/i.test(candidate) ? usefulName(candidate) : '';
    } catch (e) { return ''; }
  }

  function responseName(response) {
    try {
      return dispositionName(response.headers && response.headers.get('content-disposition'))
        || urlName(response.url || '');
    } catch (e) { return ''; }
  }

  function sendName(url, name) {
    if (!captureNames || !url || url.indexOf('blob:') !== 0) return;
    name = usefulName(name);
    if (!name) return;
    namesByUrl[url] = name;
    var message = { __streamhubBlobName: 1, id: url, fileName: name };
    try {
      if (window === top) {
        var bridge = window.StreamHubNativeBridge;
        if (bridge && bridge.postMessage)
          bridge.postMessage(JSON.stringify({ __streamhubBridge: 1, name: 'blobName',
            args: [url, name], token: window.__streamhubNativeToken || '', page: location.href }));
      } else parent.postMessage(message, '*');
    } catch (e) { }
  }

  function rememberAnchor(anchor) {
    if (!captureNames || !anchor) return;
    var url = String(anchor.href || '');
    if (url.indexOf('blob:') !== 0) return;
    var candidates = [anchor.download, anchor.getAttribute('download'), anchor.getAttribute('data-filename'),
      anchor.getAttribute('data-name'), anchor.getAttribute('title'), anchor.getAttribute('aria-label')];
    for (var parent = anchor.parentElement, depth = 0; parent && depth < 4; parent = parent.parentElement, depth++) {
      candidates.push(parent.getAttribute('data-filename'), parent.getAttribute('data-name'));
    }
    candidates.push(anchor.innerText, anchor.textContent);
    for (var i = 0; i < candidates.length; i++) {
      var name = usefulName(candidates[i]);
      if (name) { sendName(url, name); return; }
    }
  }

  if (captureNames) {
    document.addEventListener('click', function (event) {
      var target = event.target;
      var anchor = target && target.closest ? target.closest('a') : null;
      if (anchor) rememberAnchor(anchor);
    }, true);
    try {
      var anchorClick = HTMLAnchorElement.prototype.click;
      HTMLAnchorElement.prototype.click = function () {
        rememberAnchor(this);
        return anchorClick.apply(this, arguments);
      };
    } catch (e) { }
    // Keep the original fetch URL as well as the final response URL. Zimubaba's
    // /download/<id>/<release-name>.srt path can be redirected before Response.url
    // is exposed, so response.url alone may no longer contain the release filename.
    try {
      if (typeof window.fetch === 'function' && namesByResponse) {
        var originalFetch = window.fetch;
        window.fetch = function () {
          var args = Array.prototype.slice.call(arguments);
          var input = args[0];
          var requestUrl = input && typeof input.url === 'string' ? input.url : String(input || '');
          var requestName = urlName(requestUrl);
          return originalFetch.apply(this, args).then(function (response) {
            if (requestName) namesByResponse.set(response, requestName);
            return response;
          });
        };
      }
    } catch (e) { }
    try {
      if (typeof Response !== 'undefined' && Response.prototype.blob) {
        var responseBlob = Response.prototype.blob;
        Response.prototype.blob = function () {
          var name = responseName(this) || (namesByResponse && namesByResponse.get(this)) || '';
          var result = responseBlob.apply(this, arguments);
          return result.then(function (blob) {
            if (name && namesByBlob) namesByBlob.set(blob, name);
            return blob;
          });
        };
      }
    } catch (e) { }
    try {
      var xhrOpen = XMLHttpRequest.prototype.open;
      var xhrSend = XMLHttpRequest.prototype.send;
      XMLHttpRequest.prototype.open = function (method, url) {
        this.__streamhubRequestUrl = String(url || '');
        return xhrOpen.apply(this, arguments);
      };
      XMLHttpRequest.prototype.send = function () {
        this.addEventListener('load', function () {
          try {
            if (this.response instanceof Blob && namesByBlob) {
              var name = dispositionName(this.getResponseHeader('Content-Disposition'))
                || urlName(this.responseURL || this.__streamhubRequestUrl || '');
              if (name) namesByBlob.set(this.response, name);
            }
          } catch (e) { }
        }, { once: true });
        return xhrSend.apply(this, arguments);
      };
    } catch (e) { }
  }

  function currentName(url) {
    if (!captureNames) return '';
    if (namesByUrl[url]) return namesByUrl[url];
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
      } else parent.postMessage(message, '*');
    } catch (e) { }
  }

  URL.createObjectURL = function (value) {
    var url = originalCreate.call(this, value);
    try {
      if (!(value instanceof Blob) || value.size <= 0 || value.size > MAX_BYTES) return url;
      var type = String(value.type || '').toLowerCase();
      if (type && !(type.indexOf('text/') === 0 || type.indexOf('application/x-subrip') === 0
          || type.indexOf('application/octet-stream') === 0 || type.indexOf('application/vnd') === 0)) return url;
      if (captureNames) {
        var blobName = (namesByBlob && namesByBlob.get(value)) || usefulName(value.name) || '';
        if (blobName) sendName(url, blobName);
      }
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
            if (captureNames && !fileName && attempt < 30) {
              setTimeout(function () { emit(attempt + 1); }, 100);
              return;
            }
            for (var i = 0; i < total; i++)
              send(url, i, total, encoded.slice(i * CHUNK_CHARS, (i + 1) * CHUNK_CHARS), fileName);
          }
          emit(0);
        } catch (e) { }
      };
      reader.readAsDataURL(value);
    } catch (e) { }
    return url;
  };
})();