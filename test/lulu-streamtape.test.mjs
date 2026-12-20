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
const hlsXhr = 'https://media.example/lulu/master.m3u8?token=xhr-signed&expires=456';
const hlsXhrOnly = 'https://media.example/lulu/xhr-only.m3u8?token=xhr-only-signed&expires=789';
const hlsFound = [];
const pageUrl = 'https://luluvdo.com/e/test-id';
const body = JSON.stringify({ data: { playlist: hlsFetch }, text: 'source=' + hlsXhr });
let originalPromise;
const response = {
  status: 200,
  headers: { get: name => name === 'content-type' ? 'application/json' : String(body.length) },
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

const requestOptions = { credentials: 'include' };
const returned = luluWindow.fetch('https://api.lulustream.com/player/config?id=test', requestOptions);
assert.equal(returned, originalPromise, 'LuluStream fetch returns the original Promise');
assert.deepEqual(luluWindow.lastFetchArgs, ['https://api.lulustream.com/player/config?id=test', requestOptions],
  'LuluStream fetch arguments are unchanged');
await returned;
await new Promise(resolve => setTimeout(resolve, 0));
assert.equal(hlsFound.length, 2, 'nested JSON and embedded-text HLS URLs are discovered');
assert.equal(hlsFound[0].url, hlsFetch, 'Fetch-discovered HLS URL is preserved exactly');
assert.equal(hlsFound[1].url, hlsXhr, 'embedded-text HLS URL is preserved exactly');
assert.equal(hlsFound[0].dash, false, 'LuluStream playlist is identified as HLS');
assert.equal(hlsFound[0].referer, pageUrl, 'LuluStream watch page is retained as Referer');
assert.equal(hlsFound[0].origin, 'https://luluvdo.com', 'LuluStream frame origin is retained');

// Verify XHR JSON response discovery.
const xhr = new FakeXHR();
assert.equal(xhr.open('GET', 'https://api.lulustream.com/player/source?id=test'), 'open-result');
xhr.response = { result: { hls: hlsXhrOnly } };
assert.equal(xhr.send(null), 'send-result');
assert.deepEqual(xhr.openArgs, ['GET', 'https://api.lulustream.com/player/source?id=test']);
assert.deepEqual(xhr.sendArgs, [null]);
assert.equal(hlsFound.length, 3, 'XHR JSON HLS URL is discovered in addition to deduplicated Fetch URLs');
assert.equal(hlsFound[2].url, hlsXhrOnly, 'XHR-discovered HLS URL is preserved exactly');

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
