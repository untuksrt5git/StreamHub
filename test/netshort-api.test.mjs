import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const root = new URL('../', import.meta.url);
const framePath = fileURLToPath(new URL('assets/frame.js', root));
const frameSource = readFileSync(framePath, 'utf8');
const begin = '// BEGIN NetShort API response discovery';
const end = '// END NetShort API response discovery';
const beginAt = frameSource.indexOf(begin);
const endAt = frameSource.indexOf(end, beginAt + begin.length);

assert.notEqual(beginAt, -1, 'NetShort API hook marker exists');
assert.notEqual(endAt, -1, 'NetShort API hook end marker exists');
assert.ok(endAt > beginAt, 'NetShort API hook markers are ordered');

const hookSource = frameSource.slice(beginAt + begin.length, endAt);
const offered = [];
const pageUrl = 'https://reelfren.net/watch/netshort/test?ep=1&lang=en';
const fetchUrl = 'https://ns-aws-cdn.netshort.com/fetchOpaque?a=0&auth_key=fetch-signed&mime_type=video_mp4&token=keep-fetch';
const xhrUrl = 'https://ns-aws-cdn.netshort.com/xhrOpaque?a=0&auth_key=xhr-signed&mime_type=video_mp4&token=keep-xhr';
const wrongMimeUrl = 'https://ns-aws-cdn.netshort.com/notMp4?a=0&auth_key=keep&mime_type=video_hls';
const wrongHostUrl = 'https://cdn.example/notNetShort?a=0&auth_key=keep&mime_type=video_mp4';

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

const apiUrl = 'https://api.reelfren.net/api/video?provider=netshort&id=2132747787917533185&ep=1&lang=en&server=1&cv=v21';
const wrongProviderUrl = 'https://api.reelfren.net/api/video?provider=other&id=1';
let originalFetchPromise;
let fetchCloneReads = 0;
const responseBody = JSON.stringify({
  data: JSON.stringify({
    video: { url: fetchUrl },
    alternatives: [wrongMimeUrl, wrongHostUrl]
  })
});
const response = {
  status: 200,
  headers: { get: name => name === 'content-length' ? String(responseBody.length) : 'application/json' },
  clone() {
    return {
      text() {
        fetchCloneReads++;
        return Promise.resolve(responseBody);
      }
    };
  }
};

const window = {
  XMLHttpRequest: FakeXHR,
  AnantPlay: {
    html5(url, type, page) {
      offered.push({ url, type, page });
    }
  },
  fetch(input, ...args) {
    this.lastFetchArgs = [input, ...args];
    originalFetchPromise = Promise.resolve(response);
    return originalFetchPromise;
  }
};
const location = { href: pageUrl, hostname: 'reelfren.net' };

vm.runInNewContext(hookSource, {
  window,
  location,
  URL,
  Reflect,
  Promise,
  WeakSet,
  Set,
  Number,
  String,
  Object,
  RegExp
});

const init = { method: 'GET', credentials: 'include' };
const returnedPromise = window.fetch(apiUrl, init);
assert.equal(returnedPromise, originalFetchPromise, 'fetch returns the original Promise');
assert.deepEqual(window.lastFetchArgs, [apiUrl, init], 'fetch arguments are forwarded unchanged');
await returnedPromise;
await new Promise(resolve => setTimeout(resolve, 0));

assert.equal(fetchCloneReads, 1, 'only the matching fetch response is cloned and read');
assert.equal(offered.length, 1, 'one valid URL is offered from the fetch response');
assert.equal(offered[0].url, fetchUrl, 'fetch signed URL is passed through byte-for-byte');
assert.equal(offered[0].type, 'video/mp4', 'fetch candidate is marked as MP4');
assert.equal(offered[0].page, pageUrl, 'fetch candidate retains the watch page as referer context');

// A request to a different provider must not be inspected, even if its JSON contains a matching CDN URL.
const unrelatedPromise = window.fetch(wrongProviderUrl);
await unrelatedPromise;
await new Promise(resolve => setTimeout(resolve, 0));
assert.equal(offered.length, 1, 'a non-NetShort provider response is ignored');

// XHR: preserve native open/send results and arguments while reading the parsed JSON response.
const xhr = new FakeXHR();
assert.equal(xhr.open('GET', apiUrl), 'open-result');
xhr.response = { result: { media: { source: xhrUrl } } };
assert.equal(xhr.send(null), 'send-result');
assert.deepEqual(xhr.openArgs, ['GET', apiUrl], 'XHR open arguments are unchanged');
assert.deepEqual(xhr.sendArgs, [null], 'XHR send arguments are unchanged');
assert.equal(offered.length, 2, 'matching XHR response is discovered');
assert.equal(offered[1].url, xhrUrl, 'XHR signed URL is passed through byte-for-byte');
assert.equal(offered[1].type, 'video/mp4');
assert.equal(offered[1].page, pageUrl);

// A different host/path/provider cannot activate XHR capture.
const ignoredXhr = new FakeXHR();
ignoredXhr.open('GET', wrongProviderUrl);
ignoredXhr.response = { url: 'https://ns-aws-cdn.netshort.com/ignored?mime_type=video_mp4' };
ignoredXhr.send();
assert.equal(offered.length, 2, 'non-NetShort XHR request is ignored');


class UnscopedXHR {
  open() { return 'native-open'; }
  send() { return 'native-send'; }
}
const unrelatedWindow = {
  XMLHttpRequest: UnscopedXHR,
  fetch() { return Promise.resolve(null); }
};
const unrelatedFetch = unrelatedWindow.fetch;
const unrelatedOpen = UnscopedXHR.prototype.open;
const unrelatedSend = UnscopedXHR.prototype.send;
vm.runInNewContext(hookSource, {
  window: unrelatedWindow,
  location: { href: 'https://other-streaming.example/watch', hostname: 'other-streaming.example' },
  URL,
  Reflect,
  Promise,
  WeakSet,
  Set,
  Number,
  String,
  Object,
  RegExp
});
assert.equal(unrelatedWindow.fetch, unrelatedFetch, 'fetch is not wrapped on unrelated sites');
assert.equal(UnscopedXHR.prototype.open, unrelatedOpen, 'XHR open is not wrapped on unrelated sites');
assert.equal(UnscopedXHR.prototype.send, unrelatedSend, 'XHR send is not wrapped on unrelated sites');

console.log('all NetShort API response discovery expectations pass');
