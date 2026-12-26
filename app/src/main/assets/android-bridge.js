// Viola Workspace — Android bridge. Injected at document start by MainActivity.
// Makes the site's existing Web Push flow (DeviceAlerts.tsx) work through Firebase Cloud Messaging,
// and adds downloads for blob:/data: files. The page code does not need to change.
(function () {
  if (window.__violaBridge || !window.ViolaAndroid) return;
  window.__violaBridge = true;
  var A = window.ViolaAndroid, LS = window.localStorage, seq = 0, waits = {};

  // Same contract as the iOS app; the website calls this once per bottom-tab press.
  window.violaTabHaptic = function () {
    try { if (typeof A.tabHaptic === 'function') A.tabHaptic(); } catch (e) {}
  };

  // The Stories gallery button goes straight to the phone's photos; every other upload keeps the full menu.
  document.addEventListener('click', function (ev) {
    var input = ev.target;
    if (!input || input.tagName !== 'INPUT' || input.type !== 'file' || !input.closest('.st-viewer')) return;
    if (!/^(image|video)\/\*(,(image|video)\/\*)?$/.test(input.accept || '')) return;
    try { if (typeof A.openGalleryNext === 'function') A.openGalleryNext(); } catch (e) {}
  }, true);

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

  // ---------- The day's reminders as a card in the notifications (src/lib/liveReminders.ts) ----------
  if (typeof A.showReminders === 'function') {
    var opened = null;
    window.violaReminders = {
      token: function () { return A.pushAvailable() ? call('getPushToken') : Promise.resolve(null); },
      show: function (answer) { A.showReminders(JSON.stringify(answer)); },
      keep: function () { A.clearReminders(); return Promise.resolve(); },
      get opened() { opened = opened || A.takeReminder() || null; return opened; },
      set opened(value) { opened = value; }
    };
    window.violaForgetStories = function () { if (A.forgetStories) A.forgetStories(); };
  }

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

/* ---------- Viola apps: universal downloads + login autofill (Android + iPhone) ----------
   Runs only inside the native Viola apps. Catches every way a page saves a file:
   <a download> clicks, programmatic a.click() on detached links (jsPDF / FileSaver),
   window.open(blob:/data:), and the same inside same-origin iframes (e.g. Monthly Report). */
(function () {
  var W = window;
  function platform() {
    if (W.ViolaAndroid && W.ViolaAndroid.saveBase64) return 'android';
    var c = W.Capacitor, wk = W.webkit && W.webkit.messageHandlers;
    if ((c && c.Plugins && c.Plugins.Filesystem) || (/ViolaWorkspaceApp/.test(navigator.userAgent) && wk && wk.bridge)) return 'ios';
    return null;
  }
  if (W.__violaDl || !platform()) return;
  W.__violaDl = true;

  var EXT = /\.(pdf|zip|rar|7z|docx?|xlsx?|pptx?|csv|txt|json|png|jpe?g|gif|webp|heic|svg|mp4|mov|mp3|wav|m4a|psd|ai|eps)(\?|#|$)/i;
  function clean(n) { return String(n || 'download').replace(/[\\/:*?"<>|]+/g, '_').slice(0, 150) || 'download'; }
  function nameFrom(url, fallback) {
    var n = '';
    try { n = decodeURIComponent(new URL(url, location.href).pathname.split('/').pop()); } catch (e) {}
    if (/^(blob|data):/i.test(url) || !n) n = fallback || ('Viola-' + new Date().toISOString().slice(0, 10));
    return clean(n);
  }
  function extFor(type) {
    var m = { 'application/pdf': '.pdf', 'image/png': '.png', 'image/jpeg': '.jpg', 'text/csv': '.csv', 'application/zip': '.zip',
      'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet': '.xlsx', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document': '.docx' };
    return m[type] || '';
  }
  function toB64(blob) {
    return new Promise(function (res, rej) {
      var r = new FileReader();
      r.onload = function () { res(String(r.result).split(',')[1] || ''); };
      r.onerror = rej; r.readAsDataURL(blob);
    });
  }
  function toast(msg) {
    try {
      var d = document.createElement('div');
      d.textContent = msg;
      d.style.cssText = 'position:fixed;left:50%;bottom:110px;transform:translateX(-50%);z-index:2147483647;background:#f4e9be;color:#0b0b0b;padding:10px 16px;border-radius:12px;font:600 14px system-ui;box-shadow:0 6px 24px rgba(0,0,0,.4);max-width:86vw;text-align:center';
      document.body.appendChild(d); setTimeout(function () { d.remove(); }, 2600);
    } catch (e) {}
  }

  // Saves a Blob: Android -> Downloads/Viola ; iPhone -> Files (Viola folder) + share sheet.
  W.__violaSaveBlob = function (blob, name) {
    name = clean(name);
    if (!/\.[a-z0-9]{2,5}$/i.test(name)) name += extFor(blob.type);
    return toB64(blob).then(function (data) {
      if (platform() === 'android') { W.ViolaAndroid.saveBase64(name, blob.type || 'application/octet-stream', data); return; }
      var P = W.Capacitor.Plugins;
      return P.Filesystem.writeFile({ path: 'Viola/' + name, data: data, directory: 'DOCUMENTS', recursive: true })
        .then(function (r) { toast('Saved to Files › Viola › ' + name); return P.Share && P.Share.share({ title: name, files: [r.uri] }).catch(function () {}); });
    }).catch(function (e) { toast('Download failed'); throw e; });
  };
  W.__violaSaveUrl = function (url, name) {
    if (/^https?:/i.test(url) && platform() === 'android' && W.ViolaAndroid.downloadUrl) { W.ViolaAndroid.downloadUrl(url, clean(name)); return Promise.resolve(); }
    return fetch(url, { credentials: 'include' }).then(function (r) {
      if (!r.ok) throw new Error('HTTP ' + r.status);
      var cd = r.headers.get('content-disposition') || '', m = /filename\*?=(?:UTF-8'')?"?([^";]+)/i.exec(cd);
      if (m) name = decodeURIComponent(m[1]);
      return r.blob();
    }).then(function (b) { return W.__violaSaveBlob(b, name); });
  };

  function patch(win) {
    try { if (!win || win.__violaPatched) return; win.__violaPatched = true; } catch (e) { return; }
    var blobs = {};
    var oCreate = win.URL.createObjectURL, oRevoke = win.URL.revokeObjectURL;
    if (oCreate) win.URL.createObjectURL = function (o) { var u = oCreate.call(win.URL, o); try { if (o && typeof o.size === 'number' && typeof o.slice === 'function') blobs[u] = o; } catch (e) {} return u; };
    if (oRevoke) win.URL.revokeObjectURL = function (u) { setTimeout(function () { delete blobs[u]; }, 120000); return oRevoke.call(win.URL, u); };

    function handle(a) {
      var href = a.getAttribute && a.getAttribute('href');
      if (!href) return false;
      try { href = new win.URL(href, win.location.href).href; } catch (e) {}
      var hasDl = a.hasAttribute('download');
      if (!(hasDl || /^(blob|data):/i.test(href) || EXT.test(href))) return false;
      var name = nameFrom(href, a.getAttribute('download'));
      if (hasDl && a.getAttribute('download')) name = clean(a.getAttribute('download'));
      var p = blobs[href] ? W.__violaSaveBlob(blobs[href], name) : W.__violaSaveUrl(href, name);
      p.catch(function () {});
      return true;
    }
    var AP = win.HTMLAnchorElement.prototype, oClick = AP.click;
    AP.click = function () { if (handle(this)) return; return oClick.apply(this, arguments); };
    var EP = win.EventTarget.prototype, oDispatch = EP.dispatchEvent;
    EP.dispatchEvent = function (ev) {
      if (ev && ev.type === 'click' && this instanceof win.HTMLAnchorElement && !this.isConnected && handle(this)) return false;
      return oDispatch.apply(this, arguments);
    };
    win.document.addEventListener('click', function (ev) {
      if (ev.defaultPrevented) return;            // already handled by the app's own bridge
      var a = ev.target && ev.target.closest && ev.target.closest('a[href]');
      if (a && handle(a)) { ev.preventDefault(); ev.stopImmediatePropagation(); }
    }, true);
    var oOpen = win.open;
    win.open = function (u) {
      if (typeof u === 'string' && /^(blob|data):/i.test(u)) {
        (blobs[u] ? W.__violaSaveBlob(blobs[u], nameFrom(u)) : W.__violaSaveUrl(u, nameFrom(u))).catch(function () {});
        return null;
      }
      return oOpen.apply(win, arguments);
    };

    // Login: help the phone's password manager recognise and save the sign-in form.
    function autofill(root) {
      try {
        [].forEach.call(root.querySelectorAll('input[type=password]:not([autocomplete])'), function (i) { i.setAttribute('autocomplete', 'current-password'); });
        [].forEach.call(root.querySelectorAll('input[type=email]:not([autocomplete])'), function (i) { i.setAttribute('autocomplete', 'username'); });
      } catch (e) {}
    }
    function hookFrame(f) {
      var go = function () { try { patch(f.contentWindow); } catch (e) {} };
      f.addEventListener('load', go); go();
    }
    function scan(node) {
      if (!node || node.nodeType !== 1) return;
      if (node.tagName === 'IFRAME') hookFrame(node);
      [].forEach.call(node.querySelectorAll ? node.querySelectorAll('iframe') : [], hookFrame);
      autofill(node);
    }
    var start = function () {
      scan(win.document.documentElement);
      new win.MutationObserver(function (ms) {
        ms.forEach(function (m) { [].forEach.call(m.addedNodes, scan); });
      }).observe(win.document.documentElement, { childList: true, subtree: true });
    };
    if (win.document.documentElement) start(); else win.addEventListener('DOMContentLoaded', start);
  }
  patch(W);
})();
