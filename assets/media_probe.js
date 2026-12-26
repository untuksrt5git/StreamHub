// Provider-neutral HTML5 media discovery. Runs in every frame at document start.
// Wait for real, visible playback and filter common ad players before native handoff.
// This probe never clicks, autoplays, pauses, or rewrites page requests.
(function () {
  'use strict';
  if (window.__streamhubMediaProbe) return;
  window.__streamhubMediaProbe = true;

  var sent = Object.create(null);
  var pending = Object.create(null);
  var flushTimer = 0;
  var MAX_SENT = 64;
  var AD_MARKERS = /(^|[\s_-])(ad|ads|advert|advertisement|sponsor|sponsored|preroll|pre-roll|postroll|vast|ima|adcontainer|ad-player|video-ad)([\s_-]|$)/i;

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

  function isAd(video, url) {
    // Do not reject short videos by duration alone: clips, shorts and short episodes are valid media.
    // Use explicit ad markers and visible-player context instead.
    try {
      if (AD_MARKERS.test(new URL(url, location.href).pathname)) return true;
      for (var node = video, depth = 0; node && depth < 7; node = node.parentElement, depth++) {
        var values = [node.id || '', typeof node.className === 'string' ? node.className : '',
          node.getAttribute && (node.getAttribute('aria-label') || ''),
          node.getAttribute && (node.getAttribute('title') || ''),
          node.getAttribute && (node.getAttribute('data-ad') || ''),
          node.getAttribute && (node.getAttribute('data-ad-unit') || '')];
        if (AD_MARKERS.test(values.join(' '))) return true;
      }
    } catch (e) {}
    return false;
  }

  function score(video, url) {
    try {
      if (!video || video.paused || video.ended || video.readyState < 2
          || !video.videoWidth || !video.videoHeight) return -1;
      var duration = Number(video.duration);
      if (!isFinite(duration) || duration <= 0 || isAd(video, url)) return -1;
      var rect = video.getBoundingClientRect();
      var area = Math.max(0, rect.width) * Math.max(0, rect.height);
      var visible = rect.width >= 160 && rect.height >= 90 && rect.bottom > 0 && rect.right > 0
        && rect.top < (window.innerHeight || 0) && rect.left < (window.innerWidth || 0);
      if (!visible) return -1;
      // Long-form, large, high-resolution video wins over auxiliary video elements.
      return Math.min(duration, 7200) * 4 + Math.min(area / 10000, 100)
        + Math.min((video.videoWidth * video.videoHeight) / 100000, 40);
    } catch (e) { return -1; }
  }

  function report(url, mime) {
    var type = classify(url, mime);
    if (!type || !window.AnantPlay || typeof window.AnantPlay.html5 !== 'function') return;
    var absolute;
    try { absolute = new URL(url, location.href).href; } catch (e) { return; }
    var now = Date.now();
    if (sent[absolute] && now - sent[absolute] < 4000) return;
    if (Object.keys(sent).length >= MAX_SENT) sent = Object.create(null);
    // Re-assert the currently selected source periodically. This lets a later episode source
    // supersede an earlier ad candidate even when the player reuses the same <video> element.
    sent[absolute] = now;
    try { window.AnantPlay.html5(absolute, type, location.href); } catch (e) {}
  }

  function flush() {
    flushTimer = 0;
    var best = null;
    Object.keys(pending).forEach(function (url) {
      var item = pending[url];
      var value = score(item.video, url);
      if (value > 0 && (!best || value > best.score))
        best = { url: url, mime: item.mime, score: value };
    });
    pending = Object.create(null);
    if (best) report(best.url, best.mime);
  }

  function inspectVideo(video) {
    if (!video || video.nodeType !== 1) return;
    try {
      // Only the selected/current source is eligible. Never hand off every <source> fallback.
      var current = video.currentSrc || video.getAttribute('src') || video.src || '';
      var mime = video.getAttribute('type') || '';
      if (!mime) {
        var sources = video.querySelectorAll('source');
        for (var i = 0; i < sources.length && i < 8; i++) {
          var sourceUrl = sources[i].currentSrc || sources[i].src || sources[i].getAttribute('src') || '';
          if (sourceUrl && new URL(sourceUrl, location.href).href === current) {
            mime = sources[i].type || '';
            break;
          }
        }
      }
      if (!classify(current, mime)) return;
      if (sent[current] && Date.now() - sent[current] < 4000) return;
      if (score(video, current) <= 0) return;
      pending[current] = { video: video, mime: mime };
      if (flushTimer) clearTimeout(flushTimer);
      flushTimer = setTimeout(flush, 1200);
    } catch (e) {}
  }

  function scan(root) {
    try {
      if (root && root.matches && root.matches('video')) inspectVideo(root);
      var videos = root && root.querySelectorAll ? root.querySelectorAll('video') : document.querySelectorAll('video');
      for (var i = 0; i < videos.length && i < 32; i++) inspectVideo(videos[i]);
    } catch (e) {}
  }

  ['loadedmetadata', 'durationchange', 'canplay', 'playing', 'timeupdate'].forEach(function (name) {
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
