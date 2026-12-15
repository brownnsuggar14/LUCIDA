"""Shared test helpers: start the app, drive it over HTTP, and run a throw-away mail server.
Needs only Python 3 and Java. Nothing here touches your real data folder."""
import atexit, base64, http.cookiejar, os, re, shutil, socket, ssl, subprocess, sys, tempfile, threading, time, urllib.parse, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
JAR = os.environ.get('TWELLIUM_JAR') or os.path.abspath(os.path.join(HERE, '..', 'twellium.jar'))
JAVA = os.environ.get('JAVA', 'java')
TMP = tempfile.mkdtemp(prefix='twellium_test_')
atexit.register(lambda: shutil.rmtree(TMP, ignore_errors=True))
STATS = {'ok': 0, 'bad': 0}
_procs = []
atexit.register(lambda: [p.terminate() for p in _procs])

def check(name, cond, extra=''):
    if cond: STATS['ok'] += 1; print('PASS', name)
    else: STATS['bad'] += 1; print('FAIL', name, extra)

def summary(title):
    print(f"\n{title}: {STATS['ok']} passed, {STATS['bad']} failed")
    sys.exit(1 if STATS['bad'] else 0)

def free_port():
    s = socket.socket(); s.bind(('127.0.0.1', 0)); p = s.getsockname()[1]; s.close(); return p

def datadir(name): return os.path.join(TMP, name)

def start(port, name, props=None, jvm=(), files=None, keep=False):
    """Start the app on a fresh data folder (keep=True reuses the folder as it is). props -> smtp.properties, files -> {filename: text} written first."""
    d = datadir(name)
    if not keep: shutil.rmtree(d, ignore_errors=True)
    os.makedirs(d, exist_ok=True)
    if props: open(os.path.join(d, 'smtp.properties'), 'w').write('\n'.join(f'{k}={v}' for k, v in props.items()))
    for fn, text in (files or {}).items(): open(os.path.join(d, fn), 'w').write(text)
    p = subprocess.Popen([JAVA, *jvm, '-jar', JAR, '--port', str(port), '--data', d], stdout=subprocess.DEVNULL, stderr=open(d + '.log', 'w'))
    _procs.append(p)
    for _ in range(80):
        try: urllib.request.urlopen(f'http://localhost:{port}/health', timeout=1); return p
        except Exception: time.sleep(0.3)
    raise RuntimeError('The app did not start. See ' + d + '.log')

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k): return None

class Client:
    """A browser stand-in with its own cookies. Redirects are NOT followed so tests can inspect them."""
    def __init__(self, base):
        self.base = base; self.jar = http.cookiejar.CookieJar()
        self.op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar), NoRedirect)
    def req(self, path, data=None, headers=None):
        body = urllib.parse.urlencode(data).encode() if data is not None else None
        try:
            r = self.op.open(urllib.request.Request(self.base + path, data=body, headers=headers or {}))
            return r.status, r.read().decode(), {k.title(): v for k, v in r.headers.items()}
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode(), {k.title(): v for k, v in e.headers.items()}
    def get(self, p, headers=None): return self.req(p, headers=headers)
    def getb(self, path):
        """Like get() but returns the body as raw bytes (for file downloads)."""
        try:
            r = self.op.open(urllib.request.Request(self.base + path)); return r.status, r.read(), {k.title(): v for k, v in r.headers.items()}
        except urllib.error.HTTPError as e:
            return e.code, e.read(), {k.title(): v for k, v in e.headers.items()}
    def token(self, path):
        html = self.get(path)[1]; m = re.search(r"name='_csrf' value='([0-9a-f]+)'", html); return m.group(1) if m else None
    def post(self, path, data, csrf_from=None):
        """Post a form. csrf_from = a page to read the security token from first (as a browser would)."""
        if csrf_from: data = dict(data, _csrf=self.token(csrf_from))
        return self.req(path, data)

loc = lambda headers: headers.get('Location', '')

def register(c, name, pw, email='', q='2', a='Rex'):
    return c.post('/register', {'username': name, 'email': email, 'password': pw, 'confirm': pw, 'question': q, 'answer': a}, '/register')
def login(c, name, pw): return c.post('/login', {'username': name, 'password': pw}, '/login')

# ---------------- mock mail server (plain | starttls | ssl) ----------------
def make_tls():
    """Self-signed certificate + Java trust store. Needs openssl and keytool on PATH; returns the JVM flags or None."""
    if not (shutil.which('openssl') and shutil.which('keytool')): return None
    d = os.path.join(TMP, 'tls'); os.makedirs(d, exist_ok=True)
    try:
        subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', os.path.join(d, 'key.pem'), '-out', os.path.join(d, 'cert.pem'),
                        '-days', '2', '-subj', '/CN=localhost', '-addext', 'subjectAltName=DNS:localhost,IP:127.0.0.1'], check=True, capture_output=True)
        subprocess.run(['keytool', '-importcert', '-noprompt', '-alias', 't', '-file', os.path.join(d, 'cert.pem'), '-keystore', os.path.join(d, 'ts.jks'), '-storepass', 'changeit'], check=True, capture_output=True)
    except Exception: return None
    return [f"-Djavax.net.ssl.trustStore={os.path.join(d, 'ts.jks')}", '-Djavax.net.ssl.trustStorePassword=changeit']

class Sink:
    """Tiny SMTP server that records the messages it receives. mode: plain | starttls | ssl"""
    def __init__(self, port, mode='plain', user=None, pw=None):
        self.msgs = []; self.port = port; self.mode = mode; self.user = user; self.pw = pw; self.ctx = None
        if mode != 'plain':
            self.ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            self.ctx.load_cert_chain(os.path.join(TMP, 'tls', 'cert.pem'), os.path.join(TMP, 'tls', 'key.pem'))
        self.srv = socket.socket(); self.srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); self.srv.bind(('127.0.0.1', port)); self.srv.listen(5)
        threading.Thread(target=self.loop, daemon=True).start()
    def loop(self):
        while True:
            try: c, _ = self.srv.accept()
            except OSError: return
            threading.Thread(target=self.session, args=(c,), daemon=True).start()
    def close(self): self.srv.close()
    def session(self, sock):
        try:
            if self.mode == 'ssl': sock = self.ctx.wrap_socket(sock, server_side=True)
            st = {'s': sock, 'buf': b''}
            def send(t): st['s'].sendall((t + '\r\n').encode())
            def fill():
                d = st['s'].recv(4096)
                if not d: raise EOFError
                st['buf'] += d
            def line():
                while b'\n' not in st['buf']: fill()
                l, st['buf'] = st['buf'].split(b'\n', 1); return l.decode().rstrip('\r')
            tls = self.mode == 'ssl'; authed = self.user is None; mail_from = rcpt = None
            send('220 test ready')
            while True:
                l = line(); u = l.upper()
                if u.startswith('EHLO'):
                    send('250-localhost')
                    if self.mode == 'starttls' and not tls: send('250-STARTTLS')
                    if self.user: send('250-AUTH PLAIN LOGIN')
                    send('250 8BITMIME')
                elif u == 'STARTTLS':
                    send('220 go ahead'); st['s'] = self.ctx.wrap_socket(st['s'], server_side=True); st['buf'] = b''; tls = True
                elif u.startswith('AUTH PLAIN'):
                    if self.mode == 'starttls' and not tls: send('530 Must issue STARTTLS first'); continue
                    parts = base64.b64decode(l.split(' ', 2)[2]).split(b'\0')
                    if parts[1].decode() == self.user and parts[2].decode() == self.pw: authed = True; send('235 ok')
                    else: send('535 bad credentials')
                elif u.startswith('MAIL FROM'):
                    if not authed: send('530 auth required'); continue
                    mail_from = l; send('250 ok')
                elif u.startswith('RCPT TO'): rcpt = l[l.index('<') + 1:l.index('>')]; send('250 ok')
                elif u == 'DATA':
                    send('354 go'); data = b''
                    while not data.endswith(b'\r\n.\r\n'):
                        if not st['buf']: fill()
                        data += st['buf']; st['buf'] = b''
                    head, _, body = data[:-5].partition(b'\r\n\r\n')
                    text = base64.b64decode(body.replace(b'\r\n', b'')).decode('utf-8', 'replace')
                    subj = re.search(r'Subject: =\?UTF-8\?B\?([^?]+)\?=', head.decode())
                    self.msgs.append({'to': rcpt, 'from': mail_from, 'subject': base64.b64decode(subj.group(1)).decode() if subj else '', 'body': text})
                    send('250 queued')
                elif u == 'QUIT': send('221 bye'); break
                else: send('250 ok')
        except Exception: pass
        finally:
            try: sock.close()
            except Exception: pass

def wait_msgs(sink, n, secs=6):
    t = time.time()
    while len(sink.msgs) < n and time.time() - t < secs: time.sleep(0.1)
    return len(sink.msgs) >= n

def audit_text(admin): return admin.get('/audit')[1]

# ---------------- helpers for the "someone else changed it" (version) checks ----------------
def job_version(c, ref):
    """The version number the job form on the page carries (it must be sent back when saving)."""
    html = c.get('/job?ref=' + ref)[1]
    m = re.search(r"action='/job/update'>.*?name='version' value='(\d+)'", html, re.S); return int(m.group(1)) if m else None
def charge_forms(c, ref):
    """[(charge id, version), ...] for the charges on a job page, in page order."""
    html = c.get('/job?ref=' + ref)[1]
    return [(int(i), int(v)) for i, v in re.findall(r"<form id='cf(\d+)' method='post' action='/charge/update'>.*?name='version' value='(\d+)'></form>", html, re.S)]
def job_form(c, ref, **over):
    """A complete, valid job-update form for a job, with the current version; override fields by name."""
    html = c.get('/job?ref=' + ref)[1]
    def val(name): m = re.search(r"name='%s'[^>]*value='([^']*)'" % name, html); return m.group(1) if m else ''
    f = {k: val(k) for k in ('bl', 'goods', 'containers', 'size', 'invoiceNo', 'invoiceDate', 'advance')}
    f.update({'ref': ref, 'status': 'Open' if 'value=\'Open\'' in html and 'selected>Open' in html else 'Invoiced', 'onStatement': '0', 'notes': '', 'version': str(job_version(c, ref))})
    f.update({k: str(v) for k, v in over.items()}); return f

# ---------------- live-update stream (Server-Sent Events) ----------------
import http.client, json as _json
class SSE:
    """Opens /events like a browser tab and collects the change notices it receives."""
    def __init__(self, base, client):
        host, port = base.replace('http://', '').split(':')
        self.conn = http.client.HTTPConnection(host, int(port), timeout=30)
        cookie = '; '.join(f'{c.name}={c.value}' for c in client.jar)
        self.conn.request('GET', '/events', headers={'Cookie': cookie})
        self.resp = self.conn.getresponse(); self.status = self.resp.status; self.events = []; self.ended = False; self.alive = self.status == 200
        if self.alive: threading.Thread(target=self._read, daemon=True).start()
    def _read(self):
        try:
            while True:
                line = self.resp.fp.readline()
                if not line: break
                line = line.decode().strip()
                if line == '0': break          # final (empty) chunk: the server ended the stream
                if line.startswith('data:'):
                    try: self.events.append(_json.loads(line[5:].strip()))
                    except Exception: pass
        except Exception: pass
        self.ended = True
    def wait_for(self, pred, secs=5):
        t = time.time()
        while time.time() - t < secs:
            if any(pred(e) for e in self.events): return True
            time.sleep(0.05)
        return False
    def close(self):
        """Drop the connection. (Closing the socket directly avoids a lock the reader thread holds.)"""
        try:
            s = self.conn.sock
            if s:
                try: s.shutdown(socket.SHUT_RDWR)
                except Exception: pass
                s.close()
        except Exception: pass
