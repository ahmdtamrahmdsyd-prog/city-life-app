/*__KORNISH_POLYFILL__*/
(function () {
  try {
    function d(o, k, v) { try { Object.defineProperty(o, k, { value: v, writable: true, configurable: true }); } catch (e) { o[k] = v; } }
    function atFn(n) { n = Math.trunc(n) || 0; if (n < 0) n += this.length; return (n < 0 || n >= this.length) ? undefined : this[n]; }
    if (!Array.prototype.at) d(Array.prototype, 'at', atFn);
    if (!String.prototype.at) d(String.prototype, 'at', atFn);
    if (!Object.hasOwn) d(Object, 'hasOwn', function (o, k) { return Object.prototype.hasOwnProperty.call(o, k); });
    if (!String.prototype.replaceAll) d(String.prototype, 'replaceAll', function (a, b) { return this.split(a).join(b); });
    if (!Array.prototype.findLast) d(Array.prototype, 'findLast', function (f) { for (var i = this.length - 1; i >= 0; i--) { if (f(this[i], i, this)) return this[i]; } });
    if (!Array.prototype.findLastIndex) d(Array.prototype, 'findLastIndex', function (f) { for (var i = this.length - 1; i >= 0; i--) { if (f(this[i], i, this)) return i; } return -1; });
    if (!Array.prototype.flat) d(Array.prototype, 'flat', function (depth) { var out = [], d2 = depth === undefined ? 1 : depth; (function walk(a, lvl) { for (var i = 0; i < a.length; i++) { if (Array.isArray(a[i]) && lvl > 0) walk(a[i], lvl - 1); else out.push(a[i]); } })(this, d2); return out; });
    if (!Array.prototype.flatMap) d(Array.prototype, 'flatMap', function (f) { return Array.prototype.concat.apply([], this.map(f)); });
    if (!Object.fromEntries) d(Object, 'fromEntries', function (e) { var o = {}; for (var i = 0; i < e.length; i++) { o[e[i][0]] = e[i][1]; } return o; });
    if (!Promise.allSettled) d(Promise, 'allSettled', function (ps) { return Promise.all(ps.map(function (p) { return Promise.resolve(p).then(function (v) { return { status: 'fulfilled', value: v }; }, function (e) { return { status: 'rejected', reason: e }; }); })); });
    if (!Promise.any) d(Promise, 'any', function (ps) { return new Promise(function (ok, no) { var n = 0; if (!ps.length) no(new Error('AggregateError')); for (var i = 0; i < ps.length; i++) { (function (i) { Promise.resolve(ps[i]).then(ok, function () { if (++n === ps.length) no(new Error('AggregateError')); }); })(i); } }); });
    if (!Promise.prototype.finally) d(Promise.prototype, 'finally', function (f) { var P = this.constructor; return this.then(function (v) { return P.resolve(f()).then(function () { return v; }); }, function (e) { return P.resolve(f()).then(function () { throw e; }); }); });
    function rc() { while (this.firstChild) this.removeChild(this.firstChild); for (var i = 0; i < arguments.length; i++) { var n = arguments[i]; this.appendChild(typeof n === 'string' ? document.createTextNode(n) : n); } }
    if (!Node.prototype.replaceChildren) d(Node.prototype, 'replaceChildren', rc);
    if (!Element.prototype.replaceChildren) d(Element.prototype, 'replaceChildren', rc);
    if (window.Document && !Document.prototype.replaceChildren) d(Document.prototype, 'replaceChildren', rc);
    if (window.DocumentFragment && !DocumentFragment.prototype.replaceChildren) d(DocumentFragment.prototype, 'replaceChildren', rc);
    function ap() { for (var i = 0; i < arguments.length; i++) { var n = arguments[i]; this.appendChild(typeof n === 'string' ? document.createTextNode(n) : n); } }
    if (!Element.prototype.append) d(Element.prototype, 'append', ap);
    if (!Element.prototype.prepend) d(Element.prototype, 'prepend', function () { for (var i = arguments.length - 1; i >= 0; i--) { var n = arguments[i]; this.insertBefore(typeof n === 'string' ? document.createTextNode(n) : n, this.firstChild); } });
    if (typeof structuredClone === 'undefined') d(window, 'structuredClone', function (v) { try { return JSON.parse(JSON.stringify(v)); } catch (e) { return v; } });
    if (!window.crypto) window.crypto = {};
    if (!crypto.randomUUID) d(crypto, 'randomUUID', function () { var b = new Uint8Array(16); if (crypto.getRandomValues) crypto.getRandomValues(b); else for (var i = 0; i < 16; i++) b[i] = Math.random() * 256 | 0; b[6] = b[6] & 15 | 64; b[8] = b[8] & 63 | 128; var h = ''; for (var j = 0; j < 16; j++) { h += ('0' + b[j].toString(16)).slice(-2); if (j === 3 || j === 5 || j === 7 || j === 9) h += '-'; } return h; });
    if (window.CanvasRenderingContext2D && !CanvasRenderingContext2D.prototype.roundRect) d(CanvasRenderingContext2D.prototype, 'roundRect', function (x, y, w, h, r) { var rr = Math.min(typeof r === 'number' ? r : (r && r[0]) || 0, Math.abs(w) / 2, Math.abs(h) / 2); this.moveTo(x + rr, y); this.lineTo(x + w - rr, y); this.quadraticCurveTo(x + w, y, x + w, y + rr); this.lineTo(x + w, y + h - rr); this.quadraticCurveTo(x + w, y + h, x + w - rr, y + h); this.lineTo(x + rr, y + h); this.quadraticCurveTo(x, y + h, x, y + h - rr); this.lineTo(x, y + rr); this.quadraticCurveTo(x, y, x + rr, y); return this; });
    if (!navigator.share) d(navigator, 'share', function () { return Promise.reject(new Error('not supported')); });
    if (!navigator.vibrate) d(navigator, 'vibrate', function () { return false; });
    if (typeof WeakRef === 'undefined') d(window, 'WeakRef', function (o) { this.deref = function () { return o; }; });
    if (typeof FinalizationRegistry === 'undefined') d(window, 'FinalizationRegistry', function () { this.register = function () {}; this.unregister = function () {}; });
    if (window.Intl && !Intl.Segmenter) d(Intl, 'Segmenter', function () { this.segment = function (s) { var out = []; for (var i = 0; i < s.length; i++) out.push({ segment: s[i], index: i, input: s }); out[Symbol.iterator] = function () { var k = 0; return { next: function () { return k < out.length ? { value: out[k++], done: false } : { value: undefined, done: true }; } }; }; return out; }; });
    if (typeof globalThis === 'undefined') { try { window.globalThis = window; } catch (e) {} }
    console.log('KORNISH-POLYFILL-READY');
    window.addEventListener('error', function (e) { console.log('KORNISH-ERR:' + e.message + ' @' + (e.filename || '') + ':' + e.lineno + ' STACK:' + ((e.error && e.error.stack) || '').slice(0, 700)); });
    window.addEventListener('unhandledrejection', function (e) { var r = e.reason; console.log('KORNISH-REJ:' + (r && (r.stack || r.message || r))); });
  } catch (err) { console.log('KORNISH-DIAGFAIL:' + err); }
})();
