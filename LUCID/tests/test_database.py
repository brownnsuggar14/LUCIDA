"""Database behaviour: first-run data, move-in from the old CSV files, restarts, and backups."""
from harness import *
import sqlite3, shutil, glob
FIX = os.path.join(HERE, 'fixtures', 'old_csv_data')
def count_jobs(c): return len(re.findall(r"href='/job\?ref=", c.get('/jobs')[1]))

# ---------- fresh install ----------
port = free_port(); B = f'http://localhost:{port}'; start(port, 'fresh')
a = Client(B); register(a, 'alice', 'Passw0rd!x'); login(a, 'alice', 'Passw0rd!x')
check('fresh install holds the 28 starting jobs', count_jobs(a) == 28)
check('database file was created', os.path.exists(os.path.join(datadir('fresh'), 'twellium.db')))
check('no CSV data files are written any more', not glob.glob(os.path.join(datadir('fresh'), '*.csv')))
a.post('/job/new', {'ref': 'KEEP1', 'order': '', 'bl': 'BLK', 'goods': 'KEEP', 'containers': '1', 'size': '20ft'}, '/job/new')
subprocess_p = None

# ---------- move in from the old CSV format ----------
mig = datadir('mig'); shutil.rmtree(mig, ignore_errors=True); shutil.copytree(FIX, mig)
port = free_port(); B = f'http://localhost:{port}'; start(port, 'mig', keep=True)
a = Client(B); b = Client(B)
check('migrated account signs in with the same password', login(a, 'alice', 'Passw0rd!x')[0] == 303)
check('second migrated account signs in too', login(b, 'bob', 'Bobpass1234')[0] == 303)
check('administrator role was kept', a.get('/admin/users')[0] == 200 and b.get('/admin/users')[0] == 403)
check('all jobs came across (28 + the one added in the old build)', count_jobs(a) == 29)
jp = a.get('/job?ref=BSW141')[1]
check('edits made in the old build are there', '11/FI201126_12' in jp and 'migrated note' in jp and '1000.00' in jp)
check('statement lines came across', '371,567.37' in a.get('/statement?job=BSW141')[1])
t = audit_text(a); check('audit trail came across and its chain still verifies', 'Integrity check passed' in t and 'JOB_UPDATE' in t and 'REGISTER' in t)
check('old CSV files were moved aside, not deleted', os.path.exists(os.path.join(mig, 'old-csv-files', 'jobs.csv')) and not os.path.exists(os.path.join(mig, 'jobs.csv')))
c = Client(B); s, html, _ = c.post('/forgot/reset', {'username': 'bob', 'answer': ' rex ', 'password': 'Newpass456', 'confirm': 'Newpass456'}, '/forgot?method=question')
check('security answer survived the move (reset works)', s == 303 and login(Client(B), 'bob', 'Newpass456')[0] == 303)
a.post('/job/new', {'ref': 'AFTER1', 'order': '', 'bl': '', 'goods': 'X', 'containers': '1', 'size': '20ft'}, '/job/new')

# ---------- restart: nothing is lost, nothing is imported twice ----------
for p in list(__import__('harness')._procs): p.terminate()
time.sleep(1.5)
port = free_port(); B = f'http://localhost:{port}'; start(port, 'mig', keep=True)
a = Client(B); check('after a restart the account still works', login(a, 'alice', 'Passw0rd!x')[0] == 303)
check('after a restart: same data, no duplicates (30 jobs)', count_jobs(a) == 30)
check('after a restart: the new password and new job persisted', login(Client(B), 'bob', 'Newpass456')[0] == 303 and a.get('/job?ref=AFTER1')[0] == 200)

# ---------- backups ----------
bk = os.path.join(TMP, 'drive_backups', 'nested'); port = free_port(); B = f'http://localhost:{port}'
start(port, 'bk', files={'backup.properties': f'folder={bk}\nkeep=2\ntime=03:30\n', 'smtp.properties': 'host=x\nfrom=a@b.c\nbaseUrl=http://x\npassword=SECRET-MAIL-PASSWORD\n'})
a = Client(B); register(a, 'alice', 'Passw0rd!x'); login(a, 'alice', 'Passw0rd!x'); u = Client(B); register(u, 'bob', 'Bobpass1234'); login(u, 'bob', 'Bobpass1234')
pg = a.get('/admin/backup')[1]; check('backup page shows folder, time and retention', bk in pg and '03:30' in pg and 'keeping the newest 2' in pg)
check('non-admins cannot open or run backups', u.get('/admin/backup')[0] == 403 and u.post('/admin/backup/run', {}, '/account')[0] == 403 and u.get('/admin/backup/download')[0] == 403)
stop = threading.Event(); writes = []
def writer():
    while not stop.is_set():
        r = a.post('/charge/add', {'ref': 'BSW160', 'type': 'FDA', 'amount': '1', 'taxable': '0', 'source': 'Manual', 'status': 'Paid'}, '/job?ref=BSW160'); writes.append(r[0] == 303)
w = threading.Thread(target=writer); w.start()
for i in range(3):
    s, _, hd = a.post('/admin/backup/run', {}, '/admin/backup'); time.sleep(1.1)
    check(f'backup {i + 1} reported success while people were saving', s == 303 and 'msg=' in loc(hd), loc(hd))
stop.set(); w.join()
files = sorted(os.listdir(bk)); check('old copies are pruned (keeping 2)', len(files) == 2 and all(re.match(r'twellium-\d{8}-\d{6}(-\d+)?\.db$', f) for f in files), str(files))
check('only the database is copied (no mail password file)', all(f.endswith('.db') for f in files) and not any('smtp' in f for f in os.listdir(bk)))
con = sqlite3.connect(os.path.join(bk, files[-1])); ok_ = con.execute('PRAGMA integrity_check').fetchone()[0]; nj = con.execute('SELECT count(*) FROM jobs').fetchone()[0]; sec = con.execute("SELECT count(*) FROM users").fetchone()[0]; con.close()
check('backup passes the database integrity check and holds the data', ok_ == 'ok' and nj == 28 and sec == 2)
check('no data was lost while backing up (all background saves succeeded)', len(writes) > 0 and all(writes), f'{len(writes)} saves')
check('backups are recorded in the audit trail', 'BACKUP_OK' in audit_text(a))
s, body, hd = a.getb('/admin/backup/download'); check('download gives a real database file', s == 200 and body[:15] == b'SQLite format 3' and 'attachment' in hd.get('Content-Disposition', ''))
pg = a.get('/admin/backup')[1]; check('page lists the copies and last result', files[-1] in pg and 'OK:' in pg)
port = free_port(); B2 = f'http://localhost:{port}'; start(port, 'nobk'); x = Client(B2); register(x, 'alice', 'Passw0rd!x'); login(x, 'alice', 'Passw0rd!x')
check('without settings the page explains how to set up', 'Not set up yet' in x.get('/admin/backup')[1])
s, _, hd = x.post('/admin/backup/run', {}, '/admin/backup'); check('running without a folder reports a clear error', 'err=' in loc(hd))
summary('Database, migration and backups')
