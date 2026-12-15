"""Branding file (name, tagline, colour), output escaping of branding, and accessibility landmarks."""
from harness import *
port = free_port(); B = f'http://localhost:{port}'
srv = start(port, 'brand', files={'brand.properties': 'name=Acme <script>alert(1)</script> Shipping\ntagline=Clearing & forwarding\ncolor=#0f766e\n'})
try:
    c = Client(B); html = c.get('/login')[1]
    check('custom name shown on sign-in', 'Acme' in html and 'Shipping' in html)
    check('brand name is escaped (no script injection)', '<script>alert(1)' not in html and '&lt;script&gt;' in html)
    check('custom accent colour applied', '#0f766e' in html)
    check('custom tagline shown', 'Clearing &amp; forwarding' in html)
    register(c, 'alice', 'Passw0rd!x'); login(c, 'alice', 'Passw0rd!x'); d = c.get('/')[1]
    check('brand shown in the app sidebar', 'Acme' in d and "class='logo'" in d)
    check('skip link and landmarks present', "class='skip'" in d and '<main' in d and 'aria-label' in d)
finally: srv.terminate()
port2 = free_port(); srv = start(port2, 'brand2', files={'brand.properties': 'name=OK Co\ncolor=red;}body{display:none}\n'})
try:
    html = Client(f'http://localhost:{port2}').get('/login')[1]
    check('invalid colour is ignored (CSS injection blocked)', 'body{display:none}' not in html and '#2563eb' in html)
finally: srv.terminate()
summary('Branding and accessibility')
