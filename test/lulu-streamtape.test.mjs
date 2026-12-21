import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const root = new URL('../', import.meta.url);
const frame = readFileSync(fileURLToPath(new URL('assets/frame.js', root)), 'utf8');

const htmlStart = frame.indexOf('// HTML5 media discovery runs in every frame');
const htmlEnd = frame.indexOf('// BEGIN NetShort API response discovery', htmlStart);
assert.notEqual(htmlStart, -1, 'HTML5 media discovery section exists');
assert.ok(htmlEnd > htmlStart, 'HTML5 section ends before provider-specific hooks');
const htmlSource = frame.slice(htmlStart, htmlEnd);

function runHtml5Scanner(mediaUrl, hostname, hiddenText = '', sourceUrl = '') {
  const seen = [];
  const listeners = {};
  const hidden = { textContent: hiddenText, innerText: hiddenText };
  const video = {
    currentSrc: mediaUrl,
    src: mediaUrl,
    querySelectorAll: selector => selector === 'source[src]' && sourceUrl ? [{ src: sourceUrl, type: 'video/mp4' }] : [],
    getAttribute: () => ''
  };
  const window = {
    AnantPlay: {
      html5(url, type, page) { seen.push({ url, type, page }); }
    }
  };
  const document = {
    querySelectorAll: selector => selector === 'video' ? [video]
      : selector.includes('#norobotlink') && hiddenText ? [hidden] : [],
    addEventListener(name, callback) { listeners[name] = callback; }
  };
  vm.runInNewContext(htmlSource, {
    window,
    AnantPlay: window.AnantPlay,
    document,
    location: { href: 'https://' + hostname + '/e/test', hostname, origin: 'https://' + hostname },
    URL,
    Set,
    setInterval: () => 1,
    clearInterval: () => {}
  });
  listeners.loadedmetadata();
  return seen;
}

const streamtapeUrl = 'https://streamtape.com/get_video?id=video123&expires=1798269753&token=keep-this-signed-value';
const streamtapeSeen = runHtml5Scanner(streamtapeUrl, 'streamtape.com');
assert.equal(streamtapeSeen.length, 1, 'Streamtape direct source is discovered');
assert.equal(streamtapeSeen[0].url, streamtapeUrl, 'Streamtape query is preserved exactly');
assert.equal(streamtapeSeen[0].type, 'video/mp4', 'Streamtape get_video source is marked MP4');

const unrelatedSeen = runHtml5Scanner('https://cdn.example/get_video?id=video123', 'streamtape.com');
assert.equal(unrelatedSeen.length, 0, 'extensionless get_video URLs from other hosts are ignored');

const hiddenStreamtapeUrl = '//streamtape.com/get_video?id=hidden-video&expires=1798269753&token=hidden-signed-value';
const hiddenStreamtapeSeen = runHtml5Scanner('blob:https://streamtape.com/player/session', 'streamtape.com', hiddenStreamtapeUrl);
assert.equal(hiddenStreamtapeSeen.length, 1, 'Streamtape hidden get_video node is discovered when video uses a blob URL');
assert.equal(hiddenStreamtapeSeen[0].url, 'https:' + hiddenStreamtapeUrl, 'hidden Streamtape signed URL is resolved without changing its query');
assert.equal(hiddenStreamtapeSeen[0].type, 'video/mp4', 'hidden Streamtape source is marked MP4');

const doodUrl = 'https://doodstream.com/stream/opaque-video-tokenized?token=md5-tail-123456';
const doodSeen = runHtml5Scanner(doodUrl, 'doodstream.com');
assert.equal(doodSeen.length, 1, 'DoodStream extensionless token URL is discovered');
assert.equal(doodSeen[0].url, doodUrl, 'DoodStream tokenized URL is preserved exactly');
assert.equal(doodSeen[0].type, 'video/mp4', 'DoodStream direct source is marked MP4');

const doodBlob = runHtml5Scanner('blob:https://doodstream.com/player/session', 'doodstream.com', '', doodUrl);
assert.equal(doodBlob.length, 1, 'DoodStream tokenized source is recovered from source element when currentSrc is blob');
assert.equal(doodBlob[0].url, doodUrl, 'DoodStream source-element token URL is preserved');

const doodMp4Source = 'https://cdn-video.example/direct/video.mp4?token=mp4-token&expires=456';
const doodMp4Blob = runHtml5Scanner('blob:https://doodstream.com/player/session', 'doodstream.com', '', doodMp4Source);
assert.equal(doodMp4Blob.length, 1, 'DoodStream .mp4 source element is recovered when currentSrc is blob');
assert.equal(doodMp4Blob[0].url, doodMp4Source, 'DoodStream .mp4 source URL is preserved');
assert.equal(doodMp4Blob[0].type, 'video/mp4', 'DoodStream .mp4 source type is retained');

const unrelatedToken = runHtml5Scanner('https://cdn.example/opaque?token=not-dood', 'other-stream.example');
assert.equal(unrelatedToken.length, 0, 'tokenized extensionless URL on unrelated pages is ignored');

// Exercise the LuluStream response hook independently from the existing global stream sniffer.
const luluStart = frame.indexOf('// BEGIN LuluStream HLS response discovery');
const luluEnd = frame.indexOf('// END LuluStream HLS response discovery', luluStart);
assert.notEqual(luluStart, -1, 'LuluStream HLS hook exists');
assert.ok(luluEnd > luluStart, 'LuluStream HLS hook markers are ordered');
const luluSource = frame.slice(luluStart + '// BEGIN LuluStream HLS response discovery'.length, luluEnd);

class FakeXHR {
  constructor() {
    this.listeners = {};
    this.responseType = 'json';
    this.status = 200;
    this.response = null;
    this.responseText = '';
  }
  addEventListener(name, callback) {
    (this.listeners[name] ||= []).push(callback);
  }
  open(method, url) {
    this.openArgs = [method, url];
    return 'open-result';
  }
  send(body) {
    this.sendArgs = [body];
    for (const callback of this.listeners.load || []) callback.call(this, { type: 'load' });
    return 'send-result';
  }
}

const hlsFetch = 'https://media.example/lulu/playlist.m3u8?token=fetch-signed&expires=123';
const hlsRelative = '/hls/01/0088/lulu/master.m3u8?token=relative-signed&expires=789';
const hlsXhrOnly = 'https://media.example/lulu/xhr-only.m3u8?token=xhr-only-signed&expires=456';
const mp4Fetch = 'https://media.example/lulu/direct.mp4?token=mp4-signed&expires=987';
const hlsFound = [];
const mp4Found = [];
const pageUrl = 'https://luluvdo.com/e/test-id';
const body = '<html><script>jwplayer("vplayer").setup({sources:[{file:"' + hlsFetch
  + '"},{file:"' + hlsRelative + '"},{file:"' + mp4Fetch + '"}]})</script></html>';
let originalPromise;
const response = {
  status: 200,
  url: 'https://luluvdo.com/dl',
  headers: { get: name => name === 'content-type' ? 'text/html' : String(body.length) },
  clone() { return { text: () => Promise.resolve(body) }; }
};
const luluWindow = {
  XMLHttpRequest: FakeXHR,
  fetch(input, ...args) {
    this.lastFetchArgs = [input, ...args];
    originalPromise = Promise.resolve(response);
    return originalPromise;
  },
  AnantPlay: {
    stream(url, dash, referer, origin) {
      hlsFound.push({ url, dash, referer, origin });
    },
    html5(url, type, page) {
      mp4Found.push({ url, type, page });
    }
  }
};
const luluLocation = { href: pageUrl, hostname: 'luluvdo.com', origin: 'https://luluvdo.com' };
vm.runInNewContext(luluSource, {
  window: luluWindow,
  location: luluLocation,
  URL,
  Reflect,
  Promise,
  WeakSet,
  Set,
  Number,
  String,
  Object,
  RegExp,
  TextDecoder
});

// The old generic config endpoint must not activate this provider-specific hook.
const ignoredResponse = await luluWindow.fetch('https://api.lulustream.com/player/config?id=test');
await ignoredResponse;
await new Promise(resolve => setTimeout(resolve, 0));
assert.equal(hlsFound.length, 0, 'non-/dl Lulu response is ignored');

// The real Lulu flow posts the embed form to /dl; response contains the vplayer/JWPlayer source list.
const requestOptions = {
  method: 'POST',
  credentials: 'include',
  body: 'op=embed&file_code=test-id&auto=1&referer=' + encodeURIComponent(pageUrl)
};
const returned = luluWindow.fetch('https://luluvdo.com/dl', requestOptions);
assert.equal(returned, originalPromise, 'LuluStream fetch returns the original Promise');
assert.deepEqual(luluWindow.lastFetchArgs, ['https://luluvdo.com/dl', requestOptions],
  'LuluStream POST URL and arguments are forwarded unchanged');
await returned;
await new Promise(resolve => setTimeout(resolve, 0));
assert.equal(hlsFound.length, 2, 'absolute and root-relative HLS sources are discovered from vplayer HTML');
assert.equal(hlsFound[0].url, hlsFetch, 'absolute Fetch-discovered HLS URL is preserved exactly');
assert.equal(hlsFound[1].url, 'https://luluvdo.com' + hlsRelative, 'relative HLS URL is resolved against the Lulu origin');
assert.equal(hlsFound[0].dash, false, 'LuluStream playlist is identified as HLS');
assert.equal(hlsFound[0].referer, pageUrl, 'LuluStream watch page is retained as Referer');
assert.equal(hlsFound[0].origin, 'https://luluvdo.com', 'LuluStream frame origin is retained');
assert.equal(mp4Found.length, 1, 'JWPlayer progressive MP4 source is discovered too');
assert.equal(mp4Found[0].url, mp4Fetch, 'LuluStream MP4 signed URL is preserved exactly');
assert.equal(mp4Found[0].type, 'video/mp4', 'LuluStream progressive source is marked MP4');

// XHR must observe the same POST /dl flow, not unrelated requests.
const xhr = new FakeXHR();
xhr.responseType = '';
xhr.responseURL = 'https://luluvdo.com/dl';
xhr.responseText = '<script>jwplayer("vplayer").setup({sources:[{file:"' + hlsXhrOnly + '"}]})</script>';
assert.equal(xhr.open('POST', 'https://luluvdo.com/dl'), 'open-result');
assert.equal(xhr.send('op=embed&file_code=test-id&auto=1'), 'send-result');
assert.deepEqual(xhr.openArgs, ['POST', 'https://luluvdo.com/dl']);
assert.deepEqual(xhr.sendArgs, ['op=embed&file_code=test-id&auto=1']);
assert.equal(hlsFound.length, 3, 'Lulu XHR POST /dl response is discovered');
assert.equal(hlsFound[2].url, hlsXhrOnly, 'XHR-discovered HLS URL is preserved exactly');

const ignoredXhr = new FakeXHR();
ignoredXhr.responseType = '';
ignoredXhr.responseText = '<script>file="/ignored/master.m3u8"</script>';
assert.equal(ignoredXhr.open('GET', 'https://luluvdo.com/player/source?id=test'), 'open-result');
assert.equal(ignoredXhr.send(null), 'send-result');
assert.equal(hlsFound.length, 3, 'unrelated Lulu GET requests are ignored');

// A normal /dl form navigation replaces the document, so the response hook is not involved.
// The document-start fallback must still see Lulu's inline vplayer source.
const inlineFound = [];
const inlineWindow = {
  XMLHttpRequest: FakeXHR,
  fetch() { return Promise.resolve(null); },
  AnantPlay: {
    stream(url, dash, referer, origin) { inlineFound.push({ url, dash, referer, origin }); }
  }
};
const inlineDocument = {
  readyState: 'complete',
  querySelectorAll: selector => selector === 'script'
    ? [{ textContent: 'jwplayer("vplayer").setup({sources:[{file:"/hls/inline/master.m3u8?token=inline-signed"}]})' }]
    : [],
  addEventListener() {}
};
vm.runInNewContext(luluSource, {
  window: inlineWindow,
  document: inlineDocument,
  location: { href: 'https://luluvdo.com/e/inline-id', hostname: 'luluvdo.com', origin: 'https://luluvdo.com' },
  URL,
  Reflect,
  Promise,
  WeakSet,
  Set,
  Number,
  String,
  Object,
  RegExp,
  TextDecoder,
  setInterval: () => 1,
  clearInterval: () => {}
});
assert.equal(inlineFound.length, 1, 'Lulu inline JWPlayer source is discovered after normal form navigation');
assert.equal(inlineFound[0].url, 'https://luluvdo.com/hls/inline/master.m3u8?token=inline-signed',
  'relative inline HLS URL is resolved and signed query is preserved');

// The Lulu hook must not wrap Fetch or XHR on unrelated player hosts.
class OtherXHR {
  open() { return 'other-open'; }
  send() { return 'other-send'; }
}
const otherWindow = {
  XMLHttpRequest: OtherXHR,
  fetch() { return Promise.resolve(null); }
};
const originalOtherFetch = otherWindow.fetch;
const originalOtherOpen = OtherXHR.prototype.open;
const originalOtherSend = OtherXHR.prototype.send;
vm.runInNewContext(luluSource, {
  window: otherWindow,
  location: { href: 'https://unrelated.example/watch', hostname: 'unrelated.example', origin: 'https://unrelated.example' },
  URL,
  Reflect,
  Promise,
  WeakSet,
  Set,
  Number,
  String,
  Object,
  RegExp,
  TextDecoder
});
assert.equal(otherWindow.fetch, originalOtherFetch, 'unrelated-site Fetch is not wrapped');
assert.equal(OtherXHR.prototype.open, originalOtherOpen, 'unrelated-site XHR open is not wrapped');
assert.equal(OtherXHR.prototype.send, originalOtherSend, 'unrelated-site XHR send is not wrapped');

console.log('all LuluStream / Streamtape discovery expectations pass');
