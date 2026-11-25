// Viola Workspace — Android bridge. Injected at document start by MainActivity.
// Makes the site's existing Web Push flow (DeviceAlerts.tsx) work through Firebase Cloud Messaging,
// and adds downloads for blob:/data: files. The page code does not need to change.
(function () {
  if (window.__violaBridge || !window.ViolaAndroid) return;
  window.__violaBridge = true;
  var A = window.ViolaAndroid, LS = window.localStorage, seq = 0, waits = {};

  window.__violaAndroid = {
    resolve: function (id, value) { var w = waits[id]; if (w) { delete waits[id]; w(value); } }
  };
  function call(method) {
    return new Promise(function (res) { var id = 'v' + (++seq); waits[id] = res; A[method](id); });
  }

  // ---------- Installed-app mode (like a Home Screen web app) ----------
  try { Object.defineProperty(navigator, 'standalone', { value: true, configurable: true }); } catch (e) {}
  var mm = window.matchMedia && window.matchMedia.bind(window);
  if (mm) window.matchMedia = function (q) {
    var r = mm(q);
    if (/display-mode\s*:\s*(standalone|fullscreen)/i.test(q)) {
      try { Object.defineProperty(r, 'matches', { value: true, configurable: true }); } catch (e) {}
    }
    return r;
  };

  // ---------- Notification API -> Android notifications ----------
  function NativeNotification(title, opts) {
    opts = opts || {};
    A.showNotification(String(title), String(opts.body || ''), (opts.data && opts.data.url) || null);
    this.title = title; this.body = opts.body; this.close = function () {};
  }
  Object.defineProperty(NativeNotification, 'permission', { get: function () { return A.notificationPermission(); } });
  NativeNotification.requestPermission = function (cb) {
    return call('requestNotificationPermission').then(function (r) { if (typeof cb === 'function') cb(r); return r; });
  };
  window.Notification = NativeNotification;

  // ---------- Web Push polyfill: serviceWorker.pushManager -> FCM ----------
  // Endpoint https://fcm.violakrd.app/<token>; the Laravel backend sends those through FCM.
  function b64url(bytes) {
    var s = ''; for (var i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
    return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
  function fromB64url(str) {
    var s = atob(str.replace(/-/g, '+').replace(/_/g, '/')), a = new Uint8Array(s.length);
    for (var i = 0; i < s.length; i++) a[i] = s.charCodeAt(i); return a;
  }
  function fakeKeys() {
    var k = LS.getItem('viola-fcm-keys');
    if (k) return JSON.parse(k);
    var p = new Uint8Array(65), a = new Uint8Array(16);
    crypto.getRandomValues(p); crypto.getRandomValues(a); p[0] = 4;
    k = { p256dh: b64url(p), auth: b64url(a) };
    LS.setItem('viola-fcm-keys', JSON.stringify(k)); return k;
  }
  function makeSub(token) {
    var keys = fakeKeys(), endpoint = 'https://fcm.violakrd.app/' + encodeURIComponent(token);
    return {
      endpoint: endpoint, expirationTime: null, options: { userVisibleOnly: true },
      getKey: function (n) { return keys[n] ? fromB64url(keys[n]).buffer : null; },
      toJSON: function () { return { endpoint: endpoint, expirationTime: null, keys: keys }; },
      unsubscribe: function () { LS.removeItem('viola-fcm-on'); return Promise.resolve(true); }
    };
  }
  var pushManager = {
    getSubscription: function () {
      var tok = LS.getItem('viola-fcm-token');
      return Promise.resolve(tok && LS.getItem('viola-fcm-on') && A.notificationPermission() === 'granted' ? makeSub(tok) : null);
    },
    subscribe: function () {
      return NativeNotification.requestPermission().then(function (r) {
        if (r !== 'granted') { var e = new Error('Notifications are not allowed'); e.name = 'NotAllowedError'; throw e; }
        if (!A.pushAvailable()) throw new Error('Alerts are not available in this version of the app yet.');
        return call('getPushToken');
      }).then(function (tok) {
        if (!tok) throw new Error('Could not register this phone for alerts. Try again.');
        LS.setItem('viola-fcm-token', tok); LS.setItem('viola-fcm-on', '1');
        return makeSub(tok);
      });
    },
    permissionState: function () {
      var p = A.notificationPermission(); return Promise.resolve(p === 'default' ? 'prompt' : p);
    }
  };
  var registration = {
    scope: location.origin + '/', active: { state: 'activated' }, installing: null, waiting: null,
    pushManager: pushManager,
    showNotification: function (title, opts) { new NativeNotification(title, opts); return Promise.resolve(); },
    getNotifications: function () { return Promise.resolve([]); },
    update: function () { return Promise.resolve(); }, unregister: function () { return Promise.resolve(true); },
    addEventListener: function () {}, removeEventListener: function () {}
  };
  var swc = {
    controller: null, ready: Promise.resolve(registration),
    register: function () { return Promise.resolve(registration); },
    getRegistration: function () { return Promise.resolve(registration); },
    getRegistrations: function () { return Promise.resolve([registration]); },
    addEventListener: function () {}, removeEventListener: function () {}, startMessages: function () {}
  };
  try { Object.defineProperty(navigator, 'serviceWorker', { value: swc, configurable: true }); } catch (e) {}
  if (!window.PushManager) window.PushManager = function () {};
  if (!window.PushManager.supportedContentEncodings) window.PushManager.supportedContentEncodings = ['aes128gcm'];

  // ---------- Downloads ----------
  function nameFrom(a, url) {
    var n = a && a.getAttribute('download');
    if (n) return n;
    try { n = decodeURIComponent(new URL(url, location.href).pathname.split('/').pop()); } catch (e) {}
    return n || ('download-' + Date.now());
  }
  function saveBlobUrl(url, name) {
    return fetch(url).then(function (r) { return r.blob(); }).then(function (blob) {
      return new Promise(function (res, rej) {
        var fr = new FileReader();
        fr.onload = function () { A.saveBase64(name, blob.type || null, String(fr.result).split(',')[1]); res(); };
        fr.onerror = rej; fr.readAsDataURL(blob);
      });
    });
  }
  window.violaDownload = function (url, name) {
    name = name || nameFrom(null, url);
    if (/^(blob|data):/i.test(url)) return saveBlobUrl(url, name);
    A.downloadUrl(new URL(url, location.href).href, name); return Promise.resolve();
  };
  var EXT = /\.(pdf|zip|rar|7z|docx?|xlsx?|pptx?|csv|txt|json|png|jpe?g|gif|webp|heic|svg|mp4|mov|mp3|wav|m4a|psd|ai|eps)(\?|#|$)/i;
  document.addEventListener('click', function (ev) {
    var a = ev.target && ev.target.closest && ev.target.closest('a[href]');
    if (!a) return;
    var href = a.href;
    if (!(a.hasAttribute('download') || /^(blob|data):/i.test(href) || EXT.test(href))) return;
    ev.preventDefault(); ev.stopPropagation();
    window.violaDownload(href, nameFrom(a, href)).catch(function (e) { alert('Download failed: ' + (e && e.message || e)); });
  }, true);
})();
