// Tests for the browser script (app.js) using a simulated browser (jsdom). Run by test_js_live.py.
const { JSDOM } = require('jsdom');
const fs = require('fs');
const appJs = fs.readFileSync(process.argv[2], 'utf8');
let fails = 0;
const check = (name, cond) => { console.log((cond ? 'PASS ' : 'FAIL ') + name); if (!cond) fails++; };
const wait = ms => new Promise(r => setTimeout(r, ms));

function page(opts = {}) {
  const html = `<!doctype html><html><head><meta name="live-user" content="alice"></head><body><span id="live" class="live"></span>
    <div data-live="job-charges"><input name="amount" value="1"><b>old charges</b></div><div data-live="job-totals"><b>Gross 100</b></div></body></html>`;
  const dom = new JSDOM(html, { url: 'http://localhost/job?ref=BSW141', runScripts: 'outside-only', pretendToBeVisual: true });
  const w = dom.window; const calls = []; const intervals = [];
  w.fetch = (url, init) => { calls.push({ url, init }); return Promise.resolve(opts.response || { ok: true, redirected: false, text: () => Promise.resolve(
    '<html><body><div data-live="job-charges"><input name="amount" value="1"><b>NEW charges</b></div><div data-live="job-totals"><b>Gross 200</b></div></body></html>') }); };
  w.setInterval = (f, ms) => { intervals.push(ms); return 1; };
  if (!opts.noEventSource) {
    w.EventSource = class { constructor(u) { this.url = u; this.l = {}; w.__es = this; } addEventListener(n, f) { this.l[n] = f; } close() { this.closed = true; } };
  }
  w.eval(appJs);
  return { w, calls, intervals, es: w.__es, emit: (d) => w.__es.onmessage({ data: JSON.stringify(d) }) };
}

(async () => {
  let p = page();
  check('connects to /events', p.es && p.es.url === '/events');
  p.es.onopen(); check('indicator turns green when connected', p.w.document.getElementById('live').className === 'live on');
  p.es.onerror(); check('indicator turns grey when the connection drops', p.w.document.getElementById('live').className === 'live');
  p.emit({ type: 'charge', ref: 'BSW141', by: 'bob', text: 'added a Terminal charge' });
  const toast = p.w.document.querySelector('.toast');
  check("another user's change shows a notice", toast && toast.textContent === 'bob added a Terminal charge (BSW141)');
  await wait(500);
  check('page re-fetches itself with the live marker and cookies', p.calls.length === 1 && p.calls[0].init.headers['X-Live'] === '1' && p.calls[0].init.credentials === 'same-origin');
  check('changed regions are swapped in', p.w.document.querySelector('[data-live="job-totals"]').textContent.includes('Gross 200') && p.w.document.querySelector('[data-live="job-charges"]').textContent.includes('NEW charges'));
  check('updated regions flash', p.w.document.querySelector('[data-live="job-totals"]').classList.contains('flash'));

  p = page(); p.emit({ type: 'job', ref: 'X', by: 'alice', text: 'updated the job details' });
  check('own changes do not pop a notice', !p.w.document.querySelector('.toast'));

  p = page(); const inp = p.w.document.querySelector('[data-live="job-charges"] input');
  inp.value = '5'; inp.dispatchEvent(new p.w.Event('input', { bubbles: true }));
  p.emit({ type: 'charge', ref: 'X', by: 'bob', text: 'changed something' }); await wait(500);
  check('a region being edited is NOT overwritten', p.w.document.querySelector('[data-live="job-charges"] input').value === '5' && p.w.document.querySelector('[data-live="job-charges"]').textContent.includes('old charges'));
  check('other regions still update', p.w.document.querySelector('[data-live="job-totals"]').textContent.includes('Gross 200'));
  check('a warning banner offers a reload', (p.w.document.querySelector('.livebanner') || {}).textContent.includes('Someone changed this page while you were editing.'));

  p = page({ response: { ok: true, redirected: true, text: () => Promise.resolve('') } }); p.emit({ type: 'job', ref: 'X', by: 'bob', text: 'x' }); await wait(500);
  check('an ended session is reported instead of showing a login page inside the page', (p.w.document.querySelector('.livebanner') || {}).textContent.includes('session'));

  p = page(); p.es.l['bye']({}); check('server "bye" closes the stream and warns', p.es.closed === true && !!p.w.document.querySelector('.livebanner'));
  p = page(); for (let i = 0; i < 7; i++) p.emit({ type: 'job', ref: 'R' + i, by: 'bob', text: 'x' });
  check('at most 4 notices stay on screen', p.w.document.querySelectorAll('.toast').length <= 4);
  p = page({ noEventSource: true }); check('browsers without live streams fall back to checking every 20 seconds', p.intervals.length === 1 && p.intervals[0] === 20000);
  p = page(); p.es.onmessage({ data: 'not json' }); check('garbage messages are ignored safely', true);
  p = page(); p.emit({ type: 'job', ref: 'R', by: '<img src=x onerror=1>', text: '<b>bold</b>' });
  check('notice text is inserted as text, never as HTML', !p.w.document.querySelector('.toast img') && !p.w.document.querySelector('.toast b'));
  process.exit(fails ? 1 : 0);
})();
