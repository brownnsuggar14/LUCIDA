"""Several people at once: live change notices, "someone else changed it" protection, and many simultaneous saves."""
from harness import *
from urllib.parse import unquote_plus
port = free_port(); B = f'http://localhost:{port}'
start(port, 'live')
adm = Client(B); register(adm, 'alice', 'Passw0rd!x'); login(adm, 'alice', 'Passw0rd!x')
bob = Client(B); register(bob, 'bob', 'Bobpass1234'); login(bob, 'bob', 'Bobpass1234')

# ---------- live notices ----------
check('signed-out visitors cannot open the live stream', Client(B).get('/events')[0] == 303)
sse = SSE(B, bob); check('live stream opens for a signed-in user', sse.status == 200)
time.sleep(0.4)
t0 = time.time()
adm.post('/charge/add', {'ref': 'BSW141', 'type': 'Terminal', 'amount': '12.50', 'taxable': '0', 'source': 'Manual', 'status': 'Paid'}, '/job?ref=BSW141')
got = sse.wait_for(lambda e: e['type'] == 'charge' and e['by'] == 'alice' and e['ref'] == 'BSW141' and 'added' in e['text'], 3)
check('another user is told at once about a new charge', got); check('...within about a second', got and time.time() - t0 < 1.5, f'{time.time() - t0:.2f}s')
adm.post('/job/update', job_form(adm, 'BSW141', notes='live test'), '/job?ref=BSW141')
check('job edits are announced', sse.wait_for(lambda e: e['type'] == 'job' and 'updated' in e['text']))
adm.post('/tran/add', {'ref': 'BSW141', 'date': '2026-11-13', 'type': 'TRANSFER', 'reference': 'T', 'bl': 'X', 'debit': '0', 'credit': '5'}, '/job?ref=BSW141')
check('statement changes are announced', sse.wait_for(lambda e: e['type'] == 'tran'))
adm.post('/job/new', {'ref': 'LIVE1', 'order': '', 'bl': '', 'goods': 'X', 'containers': '1', 'size': '20ft'}, '/job/new')
check('new jobs are announced', sse.wait_for(lambda e: e['type'] == 'job' and e['ref'] == 'LIVE1'))
check('notices never contain amounts or notes', not any('12.50' in str(e) or 'live test' in str(e) for e in sse.events))
streams = [sse]
for i in range(13): streams.append(SSE(B, bob))
check('opening many pages is never refused: all 14 connections were accepted', all(x.status == 200 for x in streams), str([x.status for x in streams]))
time.sleep(1.5)
check("...the oldest ones are retired so a fast clicker keeps live updates (limit 12 per person)", sum(1 for x in streams if x.ended) >= 2 and not streams[-1].ended, str([x.ended for x in streams]))
for x in streams: x.close()

# ---------- page markup the live script relies on ----------
jp = adm.get('/job?ref=BSW141')[1]
check('job page has live regions and the version field', all(k in jp for k in ("data-live='job-charges'", "data-live='job-totals'", "data-live='job-form'", "data-live='job-history'")) and "name='version'" in jp)
d = adm.get('/')[1]
check('dashboard, jobs, status and statement are live regions', "data-live='dash'" in d and "data-live='jobs'" in adm.get('/jobs')[1] and "data-live='status'" in adm.get('/status')[1] and "data-live='stmt'" in adm.get('/statement')[1])
check('script and user marker are on the page', "src='/app.js'" in d and "name='live-user' content='alice'" in d)
check('login page loads no script', "app.js" not in Client(B).get('/login')[1])
check('script is served with a script policy that allows only same-origin', "script-src 'self'" in adm.get('/')[2].get('Content-Security-Policy', ''))

# ---------- two people edit the same job ----------
fa = job_form(adm, 'BSW145', notes='written by alice'); fb = job_form(bob, 'BSW145', notes='written by bob')
s, _, hd = adm.post('/job/update', fa, '/job?ref=BSW145'); check('first save is accepted', s == 303 and 'msg=' in loc(hd))
s, _, hd = bob.post('/job/update', fb, '/job?ref=BSW145'); q = unquote_plus(loc(hd))
check('second save from a stale page is refused', s == 303 and 'err=' in q and 'alice' in q and 'NOT saved' in q, q[:160])
page = adm.get('/job?ref=BSW145')[1]; check("nothing was overwritten: alice's text is still there", 'written by alice' in page and 'written by bob' not in page)
check('version went up by one', job_version(adm, 'BSW145') == int(fa['version']) + 1)
s, _, hd = bob.post('/job/update', job_form(bob, 'BSW145', notes='bob after reading'), '/job?ref=BSW145'); check('after reloading, bob can save', s == 303 and 'msg=' in loc(hd))
check('the clash is recorded in the audit trail', 'EDIT_CONFLICT' in audit_text(adm))
# same for charges
adm.post('/charge/add', {'ref': 'BSW152', 'type': 'FDA', 'amount': '300', 'taxable': '0', 'source': 'Manual', 'status': 'Paid'}, '/job?ref=BSW152')
cid, cv = charge_forms(adm, 'BSW152')[-1]
s, _, hd = adm.post('/charge/update', {'id': cid, 'ref': 'BSW152', 'amount': '310', 'status': 'Paid', 'version': cv}, '/job?ref=BSW152'); check('charge edit accepted', 'msg=' in loc(hd))
s, _, hd = bob.post('/charge/update', {'id': cid, 'ref': 'BSW152', 'amount': '999', 'status': 'Unpaid', 'version': cv}, '/job?ref=BSW152'); check('stale charge edit refused', 'err=' in loc(hd))
s, _, hd = bob.post('/charge/delete', {'id': cid, 'ref': 'BSW152', 'version': cv}, '/job?ref=BSW152'); check('stale charge delete refused', 'err=' in loc(hd))
check('charge kept the first edit', '310.00' in adm.get('/job?ref=BSW152')[1])
s, _, hd = bob.post('/charge/delete', {'id': cid, 'ref': 'BSW152', 'version': cv + 1}, '/job?ref=BSW152'); check('delete with the current version works', 'msg=' in loc(hd))

# ---------- many people at the same moment ----------
users = []
for i in range(6):
    c = Client(B); register(c, f'user{i}', 'Passw0rd!x'); login(c, f'user{i}', 'Passw0rd!x'); users.append(c)
before = len(charge_forms(adm, 'BSW162')); results = []
def adder(c):
    for _ in range(5):
        r = c.post('/charge/add', {'ref': 'BSW162', 'type': 'Veterinary', 'amount': '1', 'taxable': '0', 'source': 'Manual', 'status': 'Paid'}, '/job?ref=BSW162'); results.append(r[0] == 303 and 'msg=' in loc(r[2]))
th = [threading.Thread(target=adder, args=(c,)) for c in users]; [t.start() for t in th]; [t.join() for t in th]
check('30 simultaneous charge additions all succeeded', len(results) == 30 and all(results), str(results.count(True)))
check('and all 30 were saved (none lost)', len(charge_forms(adm, 'BSW162')) == before + 30)
forms = [job_form(c, 'BSW159', notes=f'by {i}') for i, c in enumerate(users)]; barrier = threading.Barrier(len(users)); outcome = []
def saver(c, f):
    barrier.wait(); r = c.post('/job/update', f, '/job?ref=BSW159'); outcome.append('msg=' in loc(r[2]))
th = [threading.Thread(target=saver, args=(c, f)) for c, f in zip(users, forms)]; [t.start() for t in th]; [t.join() for t in th]
check('6 people saving the same job at the same instant: exactly one wins', outcome.count(True) == 1 and outcome.count(False) == 5, str(outcome))
check('audit trail is still intact after all that', 'Integrity check passed' in audit_text(adm))

# ---------- many open pages must not starve normal use ----------
crowd = []
for i in range(8):
    c = Client(B); register(c, f'crowd{i}', 'Passw0rd!x'); login(c, f'crowd{i}', 'Passw0rd!x'); crowd.append(c)
streams = [SSE(B, c) for c in crowd for _ in range(7)]
check('56 live pages open at once', sum(1 for x in streams if x.status == 200) == 56)
t0 = time.time(); r = [adm.get('/jobs')[0] for _ in range(10)]; el = time.time() - t0
check('normal pages stay fast while 56 live pages are open', all(x == 200 for x in r) and el < 5, f'{el:.1f}s')
adm.post('/charge/add', {'ref': 'BSW137', 'type': 'FDA', 'amount': '2', 'taxable': '0', 'source': 'Manual', 'status': 'Paid'}, '/job?ref=BSW137')
check('one change reaches all 56 pages within 3 seconds', all(x.wait_for(lambda e: e['ref'] == 'BSW137', 3) for x in streams))
for x in streams: x.close()
summary('Live updates and simultaneous users')
