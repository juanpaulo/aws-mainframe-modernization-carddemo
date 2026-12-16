#!/bin/sh
set -eu
exec python3 "$(dirname "$0")/harness.py" CBACT04C "$@"
