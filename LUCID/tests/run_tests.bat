@echo off
rem Runs all automated tests against ..\twellium.jar. Needs Python 3 and Java.
cd /d "%~dp0"
where py >nul 2>nul
if %errorlevel%==0 ( py run_all.py ) else ( python run_all.py )
pause
