// Provider-neutral HTML5 media discovery. Runs in every frame at document start.
// It observes real media elements only; it does not click, autoplay, pause, or rewrite page requests.
(function () {
  'use strict';
  if (window.__streamhubMediaProbe) return;
  window.__streamhubMediaProbe = true;

  var sent = Object.create(null);
  var MAX_SENT = 64;

  function classify(value, mime) {
    if (!value || typeof value !== 'string') return '';
    var raw = value.trim();
    if (!/^https?:\/\//i.test(raw)) return '';
    var type = String(mime || '').toLowerCase().split(';')[0].trim();
    var path = '';
    try { path = new URL(raw, location.href).pathname.toLowerCase(); } catch (e) { return ''; }
    if (type === 'video/mp4' || /\.mp4$/i.test(path)) return 'video/mp4';
    if (/^(application\/(x-mpegurl|vnd\.apple\.mpegurl|mpegurl)|audio\/mpegurl)$/.test(type)
        || /\.m3u8$/i.test(path)) return 'application/vnd.apple.mpegurl';
    if (type === 'application/dash+xml' || /\.mpd$/i.test(path)) return 'application/dash+xml';
    return '';
  }

  function report(value, mime) {
    var type = classify(value, mime);
    if (!type || !window.AnantPlay || typeof window.AnantPlay.html5 !== 'function') return;
    var absolute;
    try { absolute = new URL(value, location.href).href; } catch (e) { return; }
    if (sent[absolute]) return;
    if (Object.keys(sent).length >= MAX_SENT) sent = Object.create(null);
    sent[absolute] = true;
    try { window.AnantPlay.html5(absolute, type, location.href); } catch (e) {}
  }

  function inspectVideo(video) {
    if (!video || video.nodeType !== 1) return;
    try {
      var current = video.currentSrc || video.getAttribute('src') || video.src || '';
      var ownType = video.getAttribute('type') || '';
      report(current, ownType);
      var sources = video.querySelectorAll('source');
      for (var i = 0; i < sources.length && i < 8; i++) {
        var source = sources[i];
        report(source.currentSrc || source.src || source.getAttribute('src') || '', source.type || ownType);
      }
    } catch (e) {}
  }

  function scan(root) {
    try {
      if (root && root.matches && root.matches('video')) inspectVideo(root);
      var videos = root && root.querySelectorAll ? root.querySelectorAll('video') : document.querySelectorAll('video');
      for (var i = 0; i < videos.length && i < 32; i++) inspectVideo(videos[i]);
    } catch (e) {}
  }

  ['loadstart', 'loadedmetadata', 'durationchange', 'canplay', 'playing'].forEach(function (name) {
    document.addEventListener(name, function (event) {
      if (event.target && String(event.target.tagName || '').toLowerCase() === 'video')
        inspectVideo(event.target);
    }, true);
  });

  try {
    new MutationObserver(function (records) {
      for (var i = 0; i < records.length; i++) {
        var record = records[i];
        if (record.type === 'attributes') {
          var target = record.target;
          if (target && String(target.tagName || '').toLowerCase() === 'video') inspectVideo(target);
          else if (target && String(target.tagName || '').toLowerCase() === 'source')
            inspectVideo(target.parentElement);
        } else {
          for (var j = 0; j < record.addedNodes.length; j++) scan(record.addedNodes[j]);
        }
      }
    }).observe(document.documentElement || document, {
      subtree: true, childList: true, attributes: true, attributeFilter: ['src', 'type']
    });
  } catch (e) {}

  scan(document);
  // Some players assign currentSrc after their initial DOM mutations without changing attributes.
  var passes = 0;
  var timer = setInterval(function () {
    scan(document);
    if (++passes >= 24) clearInterval(timer);
  }, 1250);
})();
