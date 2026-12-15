"""Tests the browser script (app.js) in a simulated browser. Optional: needs Node.js and 'npm install' inside tests/js (jsdom).
Skipped, not failed, when those are not available."""
from harness import *
JS = os.path.join(HERE, 'js')
node = shutil.which('node')
if not node or not os.path.isdir(os.path.join(JS, 'node_modules', 'jsdom')):
    print('SKIP browser-script tests: install Node.js, then run "npm install" in the tests/js folder')
    sys.exit(0)
port = free_port(); B = f'http://localhost:{port}'; start(port, 'js')
code = Client(B).get('/app.js')[1]; path = os.path.join(TMP, 'app.js'); open(path, 'w').write(code)
check('app.js is served and non-empty', len(code) > 500)
r = subprocess.run([node, os.path.join(JS, 'live_script_test.js'), path], capture_output=True, text=True, cwd=JS)
for line in (r.stdout + r.stderr).splitlines():
    if line.startswith('PASS '): check(line[5:], True)
    elif line.startswith('FAIL '): check(line[5:], False)
    elif line.strip(): print(line)
if r.returncode not in (0, 1): check('browser-script test ran without crashing', False, (r.stderr or '')[-300:])
summary('Browser script')
