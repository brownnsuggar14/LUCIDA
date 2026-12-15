#!/bin/sh
cd "$(dirname "$0")"
command -v java >/dev/null 2>&1 || { echo "Install Java 17 or newer first (https://adoptium.net)"; exit 1; }
echo "Open http://localhost:8080 in your browser"
exec java -jar twellium.jar "$@"
