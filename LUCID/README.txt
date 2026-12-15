TWELLIUM JOB & FINANCE TRACKER  -  web application (Java, SQLite database)
=========================================================================

WHAT IT IS
  A web application for the whole team. One computer (or server) runs it; everyone else opens it in a browser.
  It tracks every clearing job by BL and invoice number, charges (Paid / Unpaid), tax and balances, and the Twellium statement.
  It starts with the data from BSW_ANALYSIS.xlsx (28 jobs: BSW, TW, PI, SK) as at 27 Nov 2026.

WHAT YOU NEED
  To RUN it   : Java 17 or newer (free) - https://adoptium.net
  To CHANGE it: a full JDK 17+ from the same site, plus Python 3 to run the tests (see DEVELOPER_GUIDE.txt)

START IT
  Windows  : double-click run.bat   (the browser opens at http://localhost:8080)
  Mac/Linux: ./run.sh               then open http://localhost:8080
  Stop it with Ctrl+C. Everything is kept in the "data" folder that appears next to the jar (mainly one file: twellium.db).

FIRST TIME
  1. Choose "Create an account". The FIRST account becomes the administrator.
  2. Give an e-mail address (for reset links) and pick a security question.

SEVERAL PEOPLE AT ONCE  (real time)
  - Everyone must use the SAME running copy (open its address in their browser). Do not give each person their own copy.
  - Changes appear on everybody's screen straight away: a small notice ("Amina updated the Terminal charge (BSW141)") and the
    affected part of the page refreshes by itself. A green dot at the bottom of the sidebar shows the live link is working.
  - If you are in the middle of typing on a page, it is NOT overwritten; a bar tells you someone changed it and offers Reload.
  - Nobody can silently overwrite someone else: every job and charge carries a version. If two people edit the same one, the
    second save is refused with "<name> changed this ... while you were editing. Your change was NOT saved", and the latest values are shown.
  - Idle sign-out (30 minutes) still works: background refreshing does not keep a forgotten tab signed in.
  - Sharing on your network:  java -jar twellium.jar --public   then colleagues open http://<computer-name-or-IP>:8080
    That is plain HTTP, fine on a trusted office network. For home/remote use put it behind an HTTPS proxy (Caddy or nginx) and,
    for live updates to work through the proxy, switch response buffering off and allow long connections. nginx example:
        location / { proxy_pass http://127.0.0.1:8080; proxy_http_version 1.1; proxy_buffering off; proxy_read_timeout 1h; }
    Set baseUrl in smtp.properties to the https address.
  - Built for a team of up to a few dozen people on one server. 200 live pages at once are supported; a person may keep 12 open.

BACKUPS  (data/backup.properties)
  Copy backup.properties.example to data/backup.properties, set folder to a folder INSIDE Google Drive for desktop, restart.
  Then every day at the chosen time (and whenever an administrator clicks "Back up now" on the Backups page) the app saves a
  verified copy of the whole database there; Drive uploads it. The newest 30 copies are kept. Copies are made while people work.
  Do NOT put the live "data" folder itself in Drive - only the backups.
  Backups page also has "Download a copy now". The mail password (smtp.properties) is never copied.
  To restore: stop the app, copy the chosen backup over data/twellium.db (delete twellium.db-wal and twellium.db-shm), start the app.

IF YOU USED THE EARLIER (CSV) VERSION
  Put the new twellium.jar in the same place and start it. The first start moves your jobs, charges, statement lines, accounts and audit trail
  into the database (passwords keep working; the audit trail still verifies). The old files are kept in data/old-csv-files.

SIGN-IN AND PASSWORDS
  - Passwords are stored only as salted PBKDF2-SHA256 hashes (120,000 rounds).
  - Forgot password: (1) an e-mailed one-time link (valid 30 minutes), (2) the security question, (3) an administrator's temporary password.
  - Sign-in locks for 5 minutes after repeated wrong passwords; reset attempts lock for 15 minutes; max 3 reset e-mails per account per hour.
  - E-mail settings: copy smtp.properties.example to data/smtp.properties and fill it in (Users page has a test button).

DASHBOARD, AUDIT TRAIL, LOOK
  - Dashboard: totals, three charts, and a "needs attention" list. Everything refreshes live.
  - Audit trail (administrators): sign-ins, password and e-mail changes, every edit with old -> new values, clashes, backups, exports.
    Entries are chained together; any changed or deleted entry is detected. Each job page shows its own history.
  - Name, tagline and accent colour: copy brand.properties.example to data/brand.properties. Light and dark mode, phones and tablets, printing.

EVERYDAY USE
  Jobs            search by BL, job, invoice or goods; filter by status/type; add a job; export CSV
  Job page        edit details, add/edit/delete charges, tax (levies 5%, VAT 15%), gross, advance, balance, statement lines, history
  Charge status   grid: green = Paid, red = Unpaid
  Statement       invoices and payments; add or delete lines
  Rates           the rate sheet
  Users, Audit trail, Backups (administrators)

SECURITY
  Hashed passwords, random session cookies (HttpOnly, SameSite=Strict), a token on every action, escaped output, parameterised database
  queries, input checks, lockouts, strict content policy (only the app's own small script is allowed), audit trail.
  Not included: built-in HTTPS (use a proxy), two-factor sign-in, sessions that survive a restart (people sign in again after a restart).

LIMITS TO KNOW
  - One server process owns the database. SQLite is excellent for a small team on one machine; when you outgrow it (many sites, heavy
    reporting, several servers) the next step is PostgreSQL - the code keeps all database access in Db.java and Store.java for that reason.
  - Live updates need the browser to stay connected; on a bad connection the dot turns grey and it reconnects by itself.

FOR DEVELOPERS
  DEVELOPER_GUIDE.txt  code map, request flow, step-by-step recipes (page, field, role, new table, live regions, audit, charts), safety rules.
  source/              full Java source.   source/build.bat (Windows) or source/build.sh (Mac/Linux) rebuilds twellium.jar (needs a full JDK 17+).
  lib/                 the SQLite driver that is packed into the jar (see THIRD_PARTY.txt).
  tests/               automated tests. Run tests\run_tests.bat or sh tests/run_tests.sh (needs Python 3 and Java; temporary data only).
                       Optional extra: Node.js + "npm install" in tests/js enables the browser-script tests.
