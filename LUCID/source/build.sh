#!/bin/sh
# Rebuilds ../twellium.jar from the source in this folder. Needs a full JDK 17 or newer (javac + jar).
# The database driver in ../lib is packed into the jar so the program stays a single file.
set -e
cd "$(dirname "$0")"
command -v javac >/dev/null 2>&1 || { echo "javac not found. Install a full JDK 17 or newer from https://adoptium.net"; exit 1; }
command -v jar   >/dev/null 2>&1 || { echo "jar not found. Install a full JDK 17 or newer from https://adoptium.net"; exit 1; }
[ -f ../lib/sqlite-jdbc-3.42.0.0.jar ] || { echo "Missing ../lib/sqlite-jdbc-3.42.0.0.jar"; exit 1; }
rm -rf build
mkdir build
find src -name '*.java' > build_sources.txt
javac -encoding UTF-8 --release 17 -d build @build_sources.txt
cp -r resources/seed build/seed
(cd build && jar xf ../../lib/sqlite-jdbc-3.42.0.0.jar && rm -f META-INF/MANIFEST.MF)
printf 'Main-Class: com.twellium.App\n' > build_manifest.txt
jar cfm ../twellium.jar build_manifest.txt -C build .
rm -rf build build_sources.txt build_manifest.txt
echo "Built ../twellium.jar"
