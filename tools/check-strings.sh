#!/bin/sh
# Build gate: no user-facing text in the Java code, and every translation complete.
set -e
cd "$(dirname "$0")/.."
python3 tools/check-strings.py
python3 tools/check-translations.py
