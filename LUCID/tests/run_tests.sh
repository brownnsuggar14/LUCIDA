#!/bin/sh
# Runs all automated tests against ../twellium.jar. Needs Python 3 and Java.
cd "$(dirname "$0")"
exec python3 run_all.py
