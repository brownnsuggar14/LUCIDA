"""E-mail over STARTTLS and SSL (certificate verified), wrong mail password, untrusted certificate, bad or missing settings.
The TLS scenarios need openssl and keytool on your PATH; they are skipped (not failed) if those are missing."""
from harness import *
TRUST = make_tls()

def scenario(label, mode, props_extra, jvm, user='mailuser', pw='s3cret!', expect_mail=True):
    port, smtp = free_port(), free_port()
    sink = Sink(smtp, mode, user, pw)
    props = {'host': 'localhost', 'port': smtp, 'security': {'plain': 'none'}.get(mode, mode), 'from': 'noreply@example.com', 'baseUrl': f'http://localhost:{port}', 'username': user or '', 'password': pw or ''}
    props.update(props_extra)
    srv = start(port, label, props, jvm); B = f'http://localhost:{port}'
    try:
        adm = Client(B); register(adm, 'alice', 'Passw0rd!x', 'alice@example.com'); login(adm, 'alice', 'Passw0rd!x')
        Client(B).post('/forgot/email', {'identifier': 'alice'}, '/forgot')
        got = wait_msgs(sink, 1, 8); time.sleep(0.5); t = adm.get('/audit')[1]
        if expect_mail:
            check(f'{label}: reset e-mail delivered', got and sink.msgs[0]['to'] == 'alice@example.com')
            check(f'{label}: link in the e-mail', bool(re.search(r'/reset\?token=[0-9a-f]{64}', sink.msgs[0]['body'])) if got else False)
            check(f'{label}: audit shows RESET_EMAIL_SENT', 'RESET_EMAIL_SENT' in t)
        else:
            check(f'{label}: no e-mail delivered', not got)
            check(f'{label}: failure recorded in audit', 'RESET_EMAIL_FAILED' in t, t[-300:])
        return t
    finally: srv.terminate(); sink.close()

scenario('plain_noauth', 'plain', {'username': '', 'password': ''}, [], user=None, pw=None)
if TRUST is None:
    print('SKIP TLS scenarios: openssl and/or keytool not found on PATH')
else:
    scenario('starttls_auth', 'starttls', {}, TRUST)
    scenario('ssl_auth', 'ssl', {}, TRUST)
    t = scenario('wrong_password', 'starttls', {'password': 'WRONG'}, TRUST, expect_mail=False); check('wrong mail password: refusal visible (535)', '535' in t)
    scenario('untrusted_cert', 'ssl', {}, [], expect_mail=False)

port = free_port(); srv = start(port, 'badcfg', {'host': 'localhost', 'security': 'wrong', 'from': 'a@b.com', 'baseUrl': f'http://localhost:{port}'}); B = f'http://localhost:{port}'
try:
    adm = Client(B); register(adm, 'alice', 'Passw0rd!x', 'alice@example.com'); login(adm, 'alice', 'Passw0rd!x')
    check('bad smtp.properties: forgot page says e-mail is not set up', 'not set up' in Client(B).get('/forgot')[1])
    check('bad smtp.properties: admin sees the problem', 'security must be' in adm.get('/admin/users')[1])
finally: srv.terminate()
port = free_port(); srv = start(port, 'nocfg'); B = f'http://localhost:{port}'
try:
    check('no smtp.properties: forgot page still works', Client(B).get('/forgot')[0] == 200 and 'not set up' in Client(B).get('/forgot')[1])
    check('security-question page still reachable', "name='username'" in Client(B).get('/forgot?method=question')[1])
finally: srv.terminate()
summary('E-mail transport and settings')
