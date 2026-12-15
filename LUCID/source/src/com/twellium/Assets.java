package com.twellium;

/** The one small script the app serves (/app.js). It only listens for change notices and refreshes the parts of the page marked data-live. */
final class Assets {
    private Assets() {}

    static final String APP_JS = """
        (function () {
          'use strict';
          var meta = document.querySelector('meta[name="live-user"]');
          var me = meta ? meta.getAttribute('content') : '';
          var dot = document.getElementById('live');
          var timer = null, banner = null;

          function el(tag, cls, text) { var e = document.createElement(tag); if (cls) e.className = cls; if (text) e.textContent = text; return e; }
          var stack = el('div', 'toasts'); document.body.appendChild(stack);
          function toast(text) {
            var t = el('div', 'toast', text); stack.appendChild(t);
            setTimeout(function () { t.classList.add('out'); setTimeout(function () { if (t.parentNode) t.parentNode.removeChild(t); }, 400); }, 4500);
            while (stack.children.length > 4) stack.removeChild(stack.firstChild);
          }
          function showBanner(text) {
            if (banner) return;
            banner = el('div', 'livebanner'); banner.appendChild(el('span', '', text + ' '));
            var a = el('a', '', 'Reload'); a.href = location.href; banner.appendChild(a); document.body.appendChild(banner);
          }
          function status(on) { if (dot) { dot.className = on ? 'live on' : 'live'; dot.title = on ? 'Live: changes appear automatically' : 'Reconnecting...'; } }

          document.addEventListener('input', function (e) {
            var z = e.target.closest ? e.target.closest('[data-live]') : null;
            if (z) z.setAttribute('data-dirty', '1');
          }, true);
          function busy(zone) {
            var a = document.activeElement;
            return zone.getAttribute('data-dirty') === '1' || (a && zone.contains(a) && /^(INPUT|SELECT|TEXTAREA)$/.test(a.tagName));
          }

          function refresh() {
            var zones = document.querySelectorAll('[data-live]');
            if (!zones.length) return;
            fetch(location.href, { credentials: 'same-origin', headers: { 'X-Live': '1' } }).then(function (r) {
              if (!r.ok || r.redirected) { showBanner('Your session ended or this page moved.'); return null; }
              return r.text();
            }).then(function (html) {
              if (!html) return;
              var doc = new DOMParser().parseFromString(html, 'text/html'), blocked = false;
              Array.prototype.forEach.call(zones, function (z) {
                var n = doc.querySelector('[data-live="' + z.getAttribute('data-live') + '"]');
                if (!n || z.innerHTML === n.innerHTML) return;
                if (busy(z)) { blocked = true; return; }
                z.innerHTML = n.innerHTML; z.classList.remove('flash'); void z.offsetWidth; z.classList.add('flash');
              });
              if (blocked) showBanner('Someone changed this page while you were editing.');
            }).catch(function () { });
          }
          function later() { clearTimeout(timer); timer = setTimeout(refresh, 300); }

          if (!window.EventSource) { status(false); setInterval(refresh, 20000); return; }
          var es = new EventSource('/events');
          es.onopen = function () { status(true); };
          es.onerror = function () { status(false); };
          es.addEventListener('bye', function () { es.close(); status(false); showBanner('Your session has ended.'); });
          es.onmessage = function (m) {
            var d; try { d = JSON.parse(m.data); } catch (x) { return; }
            if (d.by && d.by !== me) toast(d.by + ' ' + d.text + (d.ref ? ' (' + d.ref + ')' : ''));
            later();
          };
        })();
        """;
}
