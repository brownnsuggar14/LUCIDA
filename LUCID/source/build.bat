@echo off
rem Rebuilds ..\twellium.jar from the source in this folder. Needs a full JDK 17 or newer (javac and jar).
rem The database driver in ..\lib is packed into the jar so the program stays a single file.
setlocal
cd /d "%~dp0"
where javac >nul 2>nul
if errorlevel 1 (
  echo javac not found. Install a full JDK 17 or newer from https://adoptium.net and open a NEW command window.
  exit /b 1
)
where jar >nul 2>nul
if errorlevel 1 (
  echo jar not found. Install a full JDK 17 or newer from https://adoptium.net and open a NEW command window.
  exit /b 1
)
if not exist ..\lib\sqlite-jdbc-3.42.0.0.jar (
  echo Missing ..\lib\sqlite-jdbc-3.42.0.0.jar
  exit /b 1
)
if exist build rmdir /s /q build
mkdir build
dir /s /b src\*.java > build_sources.txt
javac -encoding UTF-8 --release 17 -d build @build_sources.txt
if errorlevel 1 (
  echo Compile failed - see the messages above.
  del build_sources.txt
  exit /b 1
)
xcopy /e /i /q /y resources\seed build\seed >nul
pushd build
jar xf ..\..\lib\sqlite-jdbc-3.42.0.0.jar
del /q META-INF\MANIFEST.MF >nul 2>nul
popd
> build_manifest.txt echo Main-Class: com.twellium.App
jar cfm ..\twellium.jar build_manifest.txt -C build .
rmdir /s /q build
del build_sources.txt build_manifest.txt
echo Built ..\twellium.jar
