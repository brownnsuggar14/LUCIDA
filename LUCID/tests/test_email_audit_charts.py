"""E-mailed reset links, the audit trail (including tamper detection) and the dashboard charts."""
from harness import *
PORT, DATA, SMTP = free_port(), 'mail', free_port()
sink = Sink(SMTP, 'plain')
srv = start(PORT, DATA, {'host': 'localhost', 'port': SMTP, 'security': 'none', 'from': 'Twellium Tracker <noreply@example.com>', 'baseUrl': f'http://localhost:{PORT}'})
B = f'http://localhost:{PORT}'
try:
    adm = Client(B); anon = Client(B)
    check('admin registers with e-mail', register(adm, 'alice', 'Passw0rd!x', 'alice@example.com')[0] == 303)
    check('user registers with e-mail', register(anon, 'dave', 'Davepass123', 'dave@example.com')[0] == 303)
    s, html, _ = register(Client(B), 'erin', 'Erinpass123', 'DAVE@example.com'); check('duplicate e-mail rejected at registration', 'already used' in html)
    s, html, _ = register(Client(B), 'frank', 'Frankpass123', 'not-an-email'); check('invalid e-mail rejected', 'valid e-mail' in html)
    check('admin signs in', login(adm, 'alice', 'Passw0rd!x')[0] == 303)

    # --- forgot page offers e-mail when configured
    c = Client(B); s, html, _ = c.get('/forgot'); check('forgot page offers e-mail reset', 'E-mail me a reset link' in html and 'name=\'identifier\'' in html)
    s, html, _ = c.post('/forgot/email', {'identifier': 'dave'}, '/forgot'); check('reset request shows generic confirmation', s == 200 and 'Check your e-mail' in html)
    check('reset e-mail delivered', wait_msgs(sink, 1)); m = sink.msgs[-1] if sink.msgs else {'to': '', 'body': '', 'subject': ''}
    check('mail went to the account address', m['to'] == 'dave@example.com')
    link = re.search(r'(http://localhost:%d/reset\?token=[0-9a-f]{64})' % PORT, m['body']); check('mail contains a 64-hex token link', link is not None)
    token_path = link.group(1).replace(B, '') if link else '/reset?token=x'
    n0 = len(sink.msgs)
    s, html, _ = c.post('/forgot/email', {'identifier': 'nobody-here'}, '/forgot'); check('unknown account gets the same confirmation', s == 200 and 'Check your e-mail' in html); time.sleep(1)
    s, html, _ = c.post('/forgot/email', {'identifier': 'carol@nowhere.org'}, '/forgot'); time.sleep(1); check('no mail sent for unknown account/e-mail', len(sink.msgs) == n0)
    s, html, _ = c.post('/forgot/email', {'identifier': 'dave@example.com'}, '/forgot'); check('request by e-mail address accepted', s == 200)
    check('second link e-mailed', wait_msgs(sink, n0 + 1)); link2 = re.search(r'(/reset\?token=[0-9a-f]{64})', sink.msgs[-1]['body']).group(1)
    check('new link differs from the first', link2 != token_path)
    d = Client(B); s, html, _ = d.get(token_path); check('first link is cancelled by the second request', s == 400 and 'not valid' in html)
    s, html, _ = d.get('/reset?token=' + 'a' * 64); check('made-up token rejected', s == 400)
    s, html, _ = d.get('/reset?token=abc'); check('malformed token rejected', s == 400)
    s, html, _ = d.get(link2); check('valid link shows the new-password form', s == 200 and 'Choose a new password' in html and 'dave' in html)
    tok = re.search(r'token=([0-9a-f]{64})', link2).group(1)
    s, html, _ = d.req('/reset', {'token': tok, 'password': 'Brandnew123', 'confirm': 'Brandnew123'}); check('reset without form token is blocked', 'expired' in html or s in (200, 400))
    s, html, _ = d.post('/reset', {'token': tok, 'password': 'weak', 'confirm': 'weak'}, link2); check('weak password rejected on reset', 'at least 8' in html)
    s, html, _ = d.post('/reset', {'token': tok, 'password': 'Brandnew123', 'confirm': 'Mismatch123'}, link2); check('mismatch rejected on reset', 'do not match' in html)
    # session of dave should end when password is reset
    dave_sess = Client(B); login(dave_sess, 'dave', 'Davepass123'); check('dave has an active session', dave_sess.get('/jobs')[0] == 200)
    s, html, hd = d.post('/reset', {'token': tok, 'password': 'Brandnew123', 'confirm': 'Brandnew123'}, link2); check('reset succeeds and sends to login', s == 303 and '/login' in loc(hd), html[:200])
    check('existing session ended after reset', dave_sess.get('/jobs')[0] == 303)
    check('token cannot be reused', Client(B).get(link2)[0] == 400)
    check('new password works', login(Client(B), 'dave', 'Brandnew123')[0] == 303)
    check('old password no longer works', 'Incorrect' in login(Client(B), 'dave', 'Davepass123')[1])
    check('"password changed" notice e-mailed', wait_msgs(sink, n0 + 2) and 'changed' in sink.msgs[-1]['subject'])
    # rate limit: 3 per hour per account (2 already used)
    before = len(sink.msgs)
    for _ in range(4): Client(B).post('/forgot/email', {'identifier': 'dave'}, '/forgot'); 
    time.sleep(2)
    sent = len(sink.msgs) - before; check('reset e-mails per account are rate-limited (max 3/hour)', 1 <= sent <= 2, f'sent={sent}')
    # account e-mail management + admin test mail
    s, html, hd = adm.post('/account/email', {'email': 'alice@example.com', 'current': 'wrong'}, '/account'); check('changing e-mail needs the password', 'incorrect' in html)
    s, html, hd = adm.post('/account/email', {'email': 'dave@example.com', 'current': 'Passw0rd!x'}, '/account'); check('cannot take another account\'s e-mail', 'already used' in html)
    s, html, hd = adm.post('/account/email', {'email': 'alice2@example.com', 'current': 'Passw0rd!x'}, '/account'); check('e-mail updated', s == 303)
    n1 = len(sink.msgs); s, html, hd = adm.post('/admin/testmail', {}, '/admin/users'); check('admin test e-mail works', s == 303 and 'msg=' in loc(hd) and wait_msgs(sink, n1 + 1) and sink.msgs[-1]['to'] == 'alice2@example.com', loc(hd))
    s, html, _ = adm.get('/admin/users'); check('users page lists e-mails and mail status', 'alice2@example.com' in html and f'localhost:{SMTP}' in html)

    # --- jobs/charges so the audit trail has content
    adm.post('/job/update', {'ref': 'BSW141', 'bl': 'MEDUSB229335', 'goods': 'WHEAT FLOUR', 'containers': '10', 'size': '20ft', 'status': 'Invoiced', 'invoiceNo': '11/FI201126_12', 'invoiceDate': '2026-11-27', 'advance': '371567.37', 'onStatement': '0', 'notes': '', 'version': job_version(adm, 'BSW141')}, '/job?ref=BSW141')
    adm.post('/charge/add', {'ref': 'BSW141', 'type': 'Terminal', 'amount': '1000', 'taxable': '0', 'source': 'Manual', 'status': 'Paid'}, '/job?ref=BSW141')
    tid, tver = charge_forms(adm, 'BSW141')[-1]
    adm.post('/charge/update', {'id': tid, 'ref': 'BSW141', 'amount': '1500', 'status': 'Unpaid', 'version': tver}, '/job?ref=BSW141')
    adm.post('/charge/delete', {'id': tid, 'ref': 'BSW141', 'version': tver + 1}, '/job?ref=BSW141')
    adm.post('/tran/add', {'ref': 'BSW141', 'date': '2026-11-13', 'type': 'TRANSFER', 'reference': 'TRANSFER', 'bl': 'MEDUSB229335', 'debit': '0', 'credit': '371567.37'}, '/job?ref=BSW141')
    adm.get('/export/jobs.csv')
    t = audit_text(adm)
    for act in ('REGISTER', 'LOGIN_OK', 'LOGIN_FAIL', 'RESET_REQUEST', 'RESET_EMAIL_SENT', 'PASSWORD_RESET_DONE', 'EMAIL_CHANGE', 'EMAIL_TEST', 'JOB_UPDATE', 'CHARGE_ADD', 'CHARGE_UPDATE', 'CHARGE_DELETE', 'TRAN_ADD', 'EXPORT'):
        check('audit records ' + act, act in t)
    check('audit shows what changed on the job', 'status: Open -&gt; Invoiced' in t and 'invoice no:' in t)
    check('audit shows charge amount change', 'amount 1000.00 -&gt; 1500.00' in t)
    check('audit never contains a password or token', 'Passw0rd' not in t and 'Brandnew' not in t and tok not in t)
    check('integrity check passes', 'Integrity check passed' in t)
    s, html, _ = adm.get('/job?ref=BSW141'); check('job page shows its history', 'History' in html and 'CHARGE_ADD' in html)
    s, html, _ = adm.get('/audit?action=LOGIN_FAIL'); check('audit filter by action works', 'LOGIN_FAIL' in html and 'REGISTER' not in html.split('<table>')[1])
    s, html, hd = adm.get('/audit.csv'); check('audit CSV download', s == 200 and html.startswith('id,time,user') and 'attachment' in hd.get('Content-Disposition', ''))
    bob = Client(B); register(bob, 'bob', 'Bobpass1234', ''); login(bob, 'bob', 'Bobpass1234')
    check('non-admin cannot read the audit trail (403)', bob.get('/audit')[0] == 403 and bob.get('/audit.csv')[0] == 403)
    # tamper detection (edit the database directly, as an attacker or a mistake would)
    import sqlite3
    db = sqlite3.connect(os.path.join(datadir(DATA), 'twellium.db'), timeout=15)
    row3 = db.execute('SELECT details FROM audit WHERE id=3').fetchone()[0]
    db.execute("UPDATE audit SET details='tampered' WHERE id=3"); db.commit()
    t2 = audit_text(adm); check('tampering with an entry is detected', 'Integrity check FAILED' in t2 and 'altered' in t2)
    db.execute('UPDATE audit SET details=? WHERE id=3', (row3,)); db.commit()
    saved = db.execute('SELECT * FROM audit WHERE id=4').fetchone()
    db.execute('DELETE FROM audit WHERE id=4'); db.commit()
    t3 = audit_text(adm); check('deleting an entry is detected', 'Integrity check FAILED' in t3)
    db.execute('INSERT INTO audit VALUES (?,?,?,?,?,?,?,?,?)', saved); db.commit(); db.close()
    check('restored data passes again', 'Integrity check passed' in audit_text(adm))
    # dashboard charts
    s, html, _ = adm.get('/'); check('dashboard shows 3 charts', html.count("<svg viewBox") == 3 and 'Statement by month' in html and 'Jobs by type' in html and 'Largest sheet balances' in html)
    check('charts include data (bars and month labels)', "class='c1'" in html and 'Oct 2026' in html and 'Nov 2026' in html)
    check('CSP still blocks scripts', "default-src 'none'" in adm.get('/')[2].get('Content-Security-Policy', ''))
finally:
    srv.terminate(); sink.close()
summary('E-mail reset, audit trail and charts')
