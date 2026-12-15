"""Runs every test file and prints a short report. Usage:  python run_all.py   (Windows: py run_all.py)
Needs Python 3 and Java. Uses ../twellium.jar unless TWELLIUM_JAR is set. Exit code 0 = everything passed."""
import os, re, subprocess, sys, time
HERE = os.path.dirname(os.path.abspath(__file__))
FILES = ['test_core.py', 'test_email_audit_charts.py', 'test_tls_smtp.py', 'test_branding.py', 'test_live_concurrency.py', 'test_database.py', 'test_session_timeout.py', 'test_js_live.py']
passed = failed = 0; t0 = time.time()
for f in FILES:
    r = subprocess.run([sys.executable, os.path.join(HERE, f)], capture_output=True, text=True)
    out = (r.stdout or '') + (r.stderr or '')
    p = len(re.findall(r'^PASS ', out, re.M)); bad = [l for l in out.splitlines() if l.startswith('FAIL')]
    skipped = [l for l in out.splitlines() if l.startswith('SKIP')]
    crashed = r.returncode != 0 and not bad and 'Traceback' in out
    passed += p; failed += len(bad) + (1 if crashed else 0)
    print(f"{'OK  ' if r.returncode == 0 else 'FAIL'} {f:32} {p} passed" + (f", {len(bad)} failed" if bad else ''))
    for l in bad + skipped: print('     ', l)
    if crashed: print('      The test file crashed:\n' + '\n'.join('        ' + x for x in out.strip().splitlines()[-8:]))
print(f"\n{passed} checks passed, {failed} failed  ({time.time() - t0:.0f}s)")
sys.exit(1 if failed else 0)
