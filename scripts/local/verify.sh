#!/bin/sh
set -eu
root=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)
run=${1:?Usage: verify.sh NEW_WORK_DIRECTORY}
for pass in first second; do
    mkdir -p "$run/$pass"
    for pair in cbtrn02c:CBTRN02C cbact04c:CBACT04C cbtrn03c:CBTRN03C cbact01c:CBACT01C; do
        job=${pair%:*}
        program=${pair#*:}
        log="$run/$pass/$job.log"
        printf '%s: %s\n' "$pass" "$program"
        if ! "$root/scripts/local/run_$job.sh" "$run/$pass/$job" 2>"$log"; then
            printf 'Runner failed; see %s\n' "$log" >&2
            exit 1
        fi
        diff -r "$root/golden/$program" "$run/$pass/$job/outputs"
        case "$program" in
            CBTRN02C) grep -Fx 'CBTRN02C (CBTRN02C): COBOL return code 4' "$log" ;;
            CBACT04C)
                grep -Fx 'CBTRN02C (posting): COBOL return code 4' "$log"
                grep -Fx 'CBACT04C (sample): COBOL return code 0' "$log"
                grep -Fx 'CBACT04C (after-posting): COBOL return code 0' "$log"
                ;;
            CBTRN03C)
                grep -Fx 'CBTRN02C (posting): COBOL return code 4' "$log"
                grep -Fx 'CBTRN03C (CBTRN03C): COBOL return code 0' "$log"
                ;;
            CBACT01C) grep -Fx 'CBACT01C (CBACT01C): COBOL return code 0' "$log" ;;
        esac
    done
    python3 "$root/scripts/local/check_sample.py" "$run/$pass"
done

mkdir -p "$run/prepared"
for job in cbtrn02c cbact04c cbtrn03c cbact01c; do
    diff -r "$run/first/$job/outputs" "$run/second/$job/outputs"
    COBC=/does-not-exist "$root/scripts/local/run_$job.sh" --prepare-only "$run/prepared/$job"
    diff -r "$run/first/$job/inputs" "$run/prepared/$job/inputs"
    diff -r "$run/second/$job/inputs" "$run/prepared/$job/inputs"
done
printf '%s\n' 'All complete output trees and prepared inputs match.'
