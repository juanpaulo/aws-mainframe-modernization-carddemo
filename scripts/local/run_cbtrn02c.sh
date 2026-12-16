#!/bin/sh
set -eu
exec python3 "$(dirname "$0")/harness.py" CBTRN02C "$@"
