# Run the CardDemo COBOL batch sample locally

Run from the repository root on Linux with Python 3.9+, a C toolchain, and GnuCOBOL with Berkeley DB support. The reference run used GnuCOBOL 3.1.2.0 (Ubuntu Noble `gnucobol3` package `3.1.2-5.1ubuntu1`). Check `cobc -info` for `indexed file handler: BDB`. An existing `cobc` on `PATH` works, or set `COBC` to the path to the compiler and configure its runtime/include/library paths for your installation. No Java or Maven is needed to run the COBOL jobs.

```sh
work=$(mktemp -d)
scripts/local/run_cbtrn02c.sh "$work/posting"
scripts/local/run_cbact04c.sh "$work/interest"
scripts/local/run_cbtrn03c.sh "$work/report"
scripts/local/run_cbact01c.sh "$work/accounts"
diff -r golden/CBTRN02C "$work/posting/outputs"

# Run all four jobs twice and compare the full output trees and prepared inputs.
scripts/local/verify.sh "$(mktemp -d)"
```

Each runner requires a new or empty directory, writes `inputs/` and `outputs/`, and puts binaries and indexed files in a disposable temporary directory. It never writes into `app/` or `golden/`. On success it prints the original program exit status to stderr and returns 0 to the shell. A COBOL status 4 from posting is success only if there are rejects; other unexpected statuses or runtime diagnostics fail the runner. READACCT closes only the input explicitly. The runner accepts GnuCOBOL's three known implicit-close warnings for the outputs, without hiding other stderr.

## Contract for independent Java tests

Invoke your runner with `--prepare-only` and a new directory. This mode uses only Python and the checked-in inputs, including the immutable posting goldens for interest and report. It does not compile or call COBOL, run another Java port or write `outputs/`. `verify.sh` checks byte-for-byte equivalence to the prepared files from fresh COBOL runs.

```sh
scripts/local/run_cbtrn03c.sh --prepare-only "$work/report-for-java"
```

- `inputs/` contains files named after the DDs, without an extension. They contain concatenated fixed-width records with **no delimiters or header**, including for the indexed DDs. Use the keys shown in [record layouts](layouts.md) to emulate indexed organization. The card cross-reference is padded to its copybook width. Use the source dates and fixed run clocks below, not the current date. CBACT04C has separate `inputs/sample/` and `inputs/after-posting/` trees and produces separate output trees with those same names under `outputs/`.
- Each output has exactly the name shown in `golden/<PROGRAM>/`: `<DD>.jsonl`, plus `stdout.jsonl` for CBACT01C. Each line is **one JSON string**, whose characters correspond byte-for-byte to the record's ISO-8859-1 representation. Decode it, then use `getBytes(StandardCharsets.ISO_8859_1)` for comparison. This preserves trailing spaces, packed bytes, quoted characters and record boundaries. LF separates JSON lines, is not part of the record, and terminates the last line. For account stdout the encoded strings hold entire display lines without their LF. For VB, each line holds the actual 12- or 39-byte payload without its platform-specific prefix. Empty files mean zero records.
- Compare the exact file inventory and every record as an **ordered list of bytes** (including duplicate records). Indexed outputs are in ascending primary-key order. Sequential outputs are in write order; account VB types stay interleaved and the report's repeated lines and blanks stay in place. A Java test may compare parsed records rather than requiring the exact Python JSON escape spelling, but must not trim, sort sequential records, drop duplicates, or omit an output.

## Local reproduction choices

- The source authority is `app/data/ASCII/`. Remove LF or CRLF delimiters only. `cardxref.txt` omits 14 filler spaces on each row; add them back. The other ASCII input widths are intact. The EBCDIC exports are not interchangeable: one account ZIP and one disclosure rate differ.
- All original sources compile unchanged with `cobc -std=ibm -fsign=ebcdic`. Signed DISPLAY fields are IBM zoned decimals represented in ASCII, not EBCDIC files. GnuCOBOL builds its own indexed stores from the input byte records. Readable exports do not include Berkeley DB pages, z/OS block descriptors or local variable-file prefixes.
- POSTTRAN uses `TZ=UTC` and `COB_CURRENT_DATE='2022/07/06 12:34:56.00'`, producing `2022-07-06-12.34.56.000000`. The report unloads POSTTRAN's transaction output in key order, filters the **processed** date from January 1 through July 6, 2022 (inclusive), then sorts by numeric card number. The harness keeps unload order for equal card numbers; the JCL names only the card sort key. The runner generates the 80-byte `DATEPARM` with the same range. There is no checked-in posted transaction or date dataset.
- `INTCALC.jcl` supplies `PARM='2022071800'`. The [launcher](../../scripts/local/interest.cob) passes a by-reference COBOL group with `PIC S9(04) COMP` set to 10 and `PIC X(10)` set to `2022071800`; COBOL uses the date as the first ten bytes of each transaction ID. Separately, freeze `CURRENT-DATE` at `2022/07/18 00:00:00.00` UTC, producing `2022-07-18-00.00.00.000000`. Both frozen clocks include hundredths because GnuCOBOL otherwise reads that part from the live clock.
- CBACT01C calls the z/OS assembler `COBDATFT` with type `2` input/output. The [local adapter](../../scripts/local/cobdatft.cob) copies `YYYY`, `MM`, `DD` into the first eight output bytes and leaves the remaining output bytes and error field unchanged. The assembler branches directly to `EXITL` on success; it does not validate calendar dates. The [CEE3ABD adapter](../../scripts/local/cee3abd.cob) exits nonzero on an unexpected program failure.

The fixtures record the behavior of the unchanged COBOL on this sample. They are not a byte-for-byte z/OS file comparison or a claim about production data.
