(function () {
  'use strict';
  try {
    var host = String(location.hostname || '').toLowerCase();
    if (host !== 'abyssplayer.com' && !host.endsWith('.abyssplayer.com')) return;
    if (window.__streamhubXDramaProbe) return;
    window.__streamhubXDramaProbe = true;

    var events = [];
    var requests = [];
    var MAX_ITEMS = 24;
    function eventTime() {
      return { atEpochMs: Date.now(), frameElapsedMs: Math.round(performance.now()) };
    }
    events.push(Object.assign({ type: 'probe-start', detail: 'AbyssPlayer frame instrumentation active' }, eventTime()));

    function safeUrl(value) {
      try {
        var u = new URL(String(value || ''), location.href);
        if (u.protocol === 'blob:') return 'blob:';
        var path = u.pathname.split('/').map(function (part) {
          return part.length > 72 ? '[redacted]' : part;
        }).join('/');
        return u.protocol + '//' + u.host + path;
      } catch (e) { return String(value || '').split(/[?#]/)[0].slice(0, 180); }
    }

    function add(list, item) {
      if (list.length >= MAX_ITEMS) list.shift();
      list.push(Object.assign(eventTime(), item));
    }

    function noteEvent(type, detail) {
      add(events, { type: String(type).slice(0, 48), detail: String(detail || '').slice(0, 520) });
    }

    function isSettingsTarget(target) {
      try {
        var node = target;
        for (var depth = 0; node && depth < 6; depth++, node = node.parentElement) {
          var cls = typeof node.className === 'string' ? node.className : '';
          var label = (node.getAttribute && (node.getAttribute('aria-label') || node.getAttribute('title'))) || '';
          if (/vjs-settings-button/i.test(cls) || /settings/i.test(label)) return true;
        }
      } catch (e) {}
      return false;
    }

    function syntheticOriginStack() {
      try {
        var raw = String((new Error()).stack || '');
        var lines = raw.split('\n').slice(1);
        var useful = [];
        for (var i = 0; i < lines.length && useful.length < 4; i++) {
          var line = lines[i].trim();
          if (!line || /syntheticOriginStack|document\.addEventListener/.test(line)) continue;
          line = line.replace(/https?:\/\/[^\s)]+/g, function (url) {
            return url.split(/[?#]/)[0];
          });
          useful.push(line.slice(0, 140));
        }
        return useful.length ? useful.join(' <- ').slice(0, 300) : 'stack unavailable';
      } catch (e) { return 'stack unavailable'; }
    }

    function noteRequest(type, method, url) {
      add(requests, { type: type, method: String(method || '').slice(0, 12), url: safeUrl(url) });
    }

    // Inspect URL-shaped values only; never retain response text, tokens, or query strings.
    function inspectResponseUrls(body, source) {
      try {
        if (!body || body.length > 131072) return;
        var parsed = JSON.parse(body);
        var seen = 0;
        function walk(value, depth) {
          if (seen++ > 1800 || depth > 8 || value == null) return;
          if (typeof value === 'string') {
            if (/^(https?:)?\/\//i.test(value) || /^blob:/i.test(value)) {
              var path = '';
              try { path = new URL(value, location.href).pathname; } catch (e) {}
              if (/\.(m3u8|mpd|mp4|m4s|ts|m4v|webm|flv)(?:$|\/)/i.test(path)
                  || /(stream|video|media|manifest|playlist|source|segment|master)/i.test(path))
                noteRequest(source, 'URL', value);
            }
          } else if (Array.isArray(value)) {
            for (var i = 0; i < value.length && i < 300; i++) walk(value[i], depth + 1);
          } else if (typeof value === 'object') {
            Object.keys(value).slice(0, 300).forEach(function (key) { walk(value[key], depth + 1); });
          }
        }
        walk(parsed, 0);
      } catch (e) {}
    }

    try {
      if (typeof window.fetch === 'function') {
        var originalFetch = window.fetch;
        window.fetch = function () {
          var requestUrl = '';
          try {
            var input = arguments[0];
            requestUrl = input && input.url ? input.url : input;
            noteRequest('fetch', arguments[1] && arguments[1].method || 'GET', requestUrl);
          } catch (e) {}
          return originalFetch.apply(this, arguments).then(function (response) {
            try {
              noteRequest('fetch-response', String(response.status), response.url || requestUrl);
              var contentType = String(response.headers && response.headers.get('content-type') || '').toLowerCase();
              if (/json|javascript|text\//.test(contentType)) {
                response.clone().text().then(function (body) {
                  inspectResponseUrls(body, 'fetch-json');
                }).catch(function () {});
              }
            } catch (e) {}
            return response;
          });
        };
      }
    } catch (e) { noteEvent('fetch-hook-error', e && e.name); }

    try {
      if (window.XMLHttpRequest && XMLHttpRequest.prototype.open) {
        var originalOpen = XMLHttpRequest.prototype.open;
        XMLHttpRequest.prototype.open = function (method, url) {
          try {
            noteRequest('xhr', method, url);
            this.addEventListener('loadend', function () {
              try {
                noteRequest('xhr-response', String(this.status), this.responseURL || url);
                var type = String(this.getResponseHeader('content-type') || '').toLowerCase();
                if (/json|javascript|text\//.test(type) && typeof this.responseText === 'string')
                  inspectResponseUrls(this.responseText, 'xhr-json');
              } catch (e) {}
            }, { once: true });
          } catch (e) {}
          return originalOpen.apply(this, arguments);
        };
      }
    } catch (e) { noteEvent('xhr-hook-error', e && e.name); }

    try {
      if (window.MediaSource && MediaSource.prototype.addSourceBuffer) {
        var originalAddSourceBuffer = MediaSource.prototype.addSourceBuffer;
        MediaSource.prototype.addSourceBuffer = function (mime) {
          noteEvent('addSourceBuffer', String(mime || '').slice(0, 140));
          return originalAddSourceBuffer.apply(this, arguments);
        };
        noteEvent('mediaSource-api', 'available');
      } else {
        noteEvent('mediaSource-api', 'unavailable');
      }
    } catch (e) { noteEvent('mse-hook-error', e && e.name); }

    try {
      if (window.SourceBuffer && SourceBuffer.prototype.appendBuffer) {
        var originalAppendBuffer = SourceBuffer.prototype.appendBuffer;
        SourceBuffer.prototype.appendBuffer = function (buffer) {
          try { noteEvent('appendBuffer', 'bytes=' + (buffer && buffer.byteLength || 0)); } catch (e) {}
          return originalAppendBuffer.apply(this, arguments);
        };
      }
    } catch (e) { noteEvent('source-buffer-hook-error', e && e.name); }

    try {
      if (window.URL && URL.createObjectURL) {
        var originalCreateObjectURL = URL.createObjectURL;
        URL.createObjectURL = function (object) {
          try {
            if (window.MediaSource && object instanceof MediaSource) {
              noteEvent('createObjectURL', 'MediaSource -> blob:');
              object.addEventListener('sourceopen', function () { noteEvent('mediaSource', 'sourceopen'); });
              object.addEventListener('sourceended', function () { noteEvent('mediaSource', 'sourceended'); });
              object.addEventListener('sourceclose', function () { noteEvent('mediaSource', 'sourceclose'); });
            }
          } catch (e) {}
          return originalCreateObjectURL.apply(this, arguments);
        };
      }
    } catch (e) { noteEvent('object-url-hook-error', e && e.name); }

    function videoSnapshot() {
      return Array.prototype.slice.call(document.querySelectorAll('video')).slice(0, 6).map(function (v) {
        var src = v.currentSrc || v.getAttribute('src') || '';
        return {
          src: safeUrl(src),
          srcScheme: String(src).split(':')[0].slice(0, 12),
          sourceChildren: Array.prototype.slice.call(v.querySelectorAll('source')).slice(0, 6).map(function (s) {
            return { src: safeUrl(s.src || s.getAttribute('src') || ''), type: String(s.type || '').slice(0, 80) };
          }),
          readyState: v.readyState,
          networkState: v.networkState,
          paused: v.paused,
          ended: v.ended,
          duration: isFinite(v.duration) ? Math.round(v.duration) : null,
          width: v.videoWidth,
          height: v.videoHeight,
          error: v.error ? v.error.code : 0,
          srcObject: v.srcObject ? (v.srcObject.constructor && v.srcObject.constructor.name || 'object') : 'none'
        };
      });
    }

    // isTrusted distinguishes actual browser input from script-triggered clicks.
    function targetLabel(target) {
      if (!target) return 'unknown';
      var tag = String(target.tagName || 'node').toLowerCase().slice(0, 20);
      var id = String(target.id || '').replace(/[^A-Za-z0-9_-]/g, '').slice(0, 48);
      var cls = String(target.className && typeof target.className === 'string' ? target.className : '')
        .replace(/[^A-Za-z0-9_ -]/g, '').trim().replace(/\s+/g, ' ').slice(0, 72);
      var role = String(target.getAttribute && target.getAttribute('role') || '').replace(/[^A-Za-z0-9_-]/g, '').slice(0, 24);
      var label = String(target.getAttribute && (target.getAttribute('aria-label') || target.getAttribute('title')) || '')
        .replace(/[^A-Za-z0-9 _.,:-]/g, '').slice(0, 64);
      return 'tag=' + tag + ',id=' + id + ',class=' + cls + ',role=' + role + ',label=' + label;
    }
    ['pointerdown', 'pointerup', 'touchstart', 'touchend', 'click', 'dblclick', 'keydown', 'focusin', 'focusout'].forEach(function (type) {
      document.addEventListener(type, function (event) {
        var detail = 'trusted=' + !!event.isTrusted + ',' + targetLabel(event.target);
        if (event.pointerType) detail += ',pointer=' + String(event.pointerType).slice(0, 12);
        if (event.key) detail += ',key=' + String(event.key).slice(0, 16);
        // Capture origin only for the synthetic Escape/Settings events under investigation.
        // This observer never dispatches, cancels, or suppresses page events.
        var relevantSynthetic = !event.isTrusted
          && ((type === 'keydown' && String(event.key || '').toLowerCase() === 'escape')
            || ((type === 'pointerdown' || type === 'pointerup' || type === 'click')
              && isSettingsTarget(event.target)));
        if (relevantSynthetic) detail += ',origin=' + syntheticOriginStack();
        noteEvent('ui-' + type, detail);
      }, true);
    });

    ['play', 'playing', 'loadedmetadata', 'canplay', 'waiting', 'stalled', 'error', 'ended'].forEach(function (type) {
      document.addEventListener(type, function (event) {
        var target = event.target;
        if (target && String(target.tagName || '').toLowerCase() === 'video') {
          noteEvent('video-' + type, 'readyState=' + target.readyState
            + ',networkState=' + target.networkState + ',error=' + (target.error ? target.error.code : 0));
        }
      }, true);
    });

    try {
      if (window.WebSocket) {
        var OriginalWebSocket = window.WebSocket;
        window.WebSocket = function (url, protocols) {
          noteRequest('websocket', 'CONNECT', url);
          return protocols === undefined ? new OriginalWebSocket(url) : new OriginalWebSocket(url, protocols);
        };
        window.WebSocket.prototype = OriginalWebSocket.prototype;
      }
    } catch (e) {}
    try {
      if (window.EventSource) {
        var OriginalEventSource = window.EventSource;
        window.EventSource = function (url, options) {
          noteRequest('eventsource', 'CONNECT', url);
          return new OriginalEventSource(url, options);
        };
        window.EventSource.prototype = OriginalEventSource.prototype;
      }
    } catch (e) {}

    try {
      var entries = performance.getEntriesByType('resource');
      entries.slice(-80).forEach(function (entry) {
        var path = '';
        try { path = new URL(entry.name).pathname; } catch (e) {}
        if (/\.(m3u8|mpd|mp4|m4s|ts|m4v|webm|flv)(?:$|\/)/i.test(path)
            || /(stream|video|media|manifest|playlist|segment)/i.test(path)) {
          noteRequest('resource:' + (entry.initiatorType || 'unknown'), '', entry.name);
        }
      });
    } catch (e) {}

    try {
      if (window.PerformanceObserver) {
        var observer = new PerformanceObserver(function (list) {
          list.getEntries().forEach(function (entry) {
            var path = '';
            try { path = new URL(entry.name).pathname; } catch (e) {}
            if (/\.(m3u8|mpd|mp4|m4s|ts|m4v|webm|flv)(?:$|\/)/i.test(path)
                || /(stream|video|media|manifest|playlist|segment)/i.test(path)) {
              noteRequest('resource:' + (entry.initiatorType || 'unknown'), '', entry.name);
            }
          });
        });
        observer.observe({ type: 'resource', buffered: true });
      }
    } catch (e) {}

    var sent = {};
    function sendSnapshot(delay) {
      if (sent[delay]) return;
      sent[delay] = true;
      try {
        var data = {
          delayMs: delay,
          capturedAtEpochMs: Date.now(),
          frameElapsedMs: Math.round(performance.now()),
          videoCount: document.querySelectorAll('video').length,
          mediaSourceAvailable: typeof MediaSource !== 'undefined',
          videos: videoSnapshot(),
          events: events.slice(-MAX_ITEMS),
          requests: requests.slice(-MAX_ITEMS)
        };
        var message = {
          __streamhubBridge: 1,
          name: 'xdramaFrame',
          args: [safeUrl(location.href), JSON.stringify(data)]
        };
        parent.postMessage(message, '*');
      } catch (e) {}
    }

    function sendHeartbeat() {
      try {
        var videos = videoSnapshot().map(function (v) {
          return {
            paused: v.paused,
            ended: v.ended,
            readyState: v.readyState,
            networkState: v.networkState,
            duration: v.duration,
            error: v.error
          };
        });
        var data = {
          heartbeat: true,
          capturedAtEpochMs: Date.now(),
          frameElapsedMs: Math.round(performance.now()),
          videoCount: document.querySelectorAll('video').length,
          videos: videos
        };
        parent.postMessage({
          __streamhubBridge: 1,
          name: 'xdramaFrame',
          args: [safeUrl(location.href), JSON.stringify(data)]
        }, '*');
      } catch (e) {}
    }

    sendHeartbeat();
    setInterval(sendHeartbeat, 1000);
    setTimeout(function () { sendSnapshot(3000); }, 3000);
    setTimeout(function () { sendSnapshot(9000); }, 9000);
    setTimeout(function () { sendSnapshot(17000); }, 17000);
  } catch (e) {}
})();
