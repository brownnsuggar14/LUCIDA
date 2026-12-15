@echo off
cd /d "%~dp0"
where java >nul 2>nul
if errorlevel 1 (
  echo Java is not installed. Install Java 17 or newer from https://adoptium.net and run this again.
  pause
  exit /b 1
)
start "" cmd /c "timeout /t 3 >nul & start http://localhost:8080"
java -jar twellium.jar
pause
