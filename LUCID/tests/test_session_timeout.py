"""Idle sign-out: ordinary clicks keep a session alive, automatic live refreshes do not (so a forgotten open tab still signs out)."""
from harness import *
port = free_port(); B = f'http://localhost:{port}'
start(port, 'idle', jvm=['-Dtwellium.idleMs=4000'])
c = Client(B); register(c, 'alice', 'Passw0rd!x'); login(c, 'alice', 'Passw0rd!x')
check('signed in', c.get('/jobs')[0] == 200)
time.sleep(2.5); check('a normal click keeps the session alive', c.get('/jobs')[0] == 200)
time.sleep(2.5); check('...so it is still alive 5 s after sign-in', c.get('/jobs')[0] == 200)
c2 = Client(B); login(c2, 'alice', 'Passw0rd!x'); time.sleep(2.5)
check('an automatic live refresh is answered', c2.get('/jobs', headers={'X-Live': '1'})[0] == 200)
time.sleep(2.2)
check('but it did NOT extend the session: the tab is signed out after the idle time', c2.get('/jobs')[0] == 303)
summary('Idle sign-out')
