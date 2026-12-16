# CBACT01C (READACCT) on Java 21

From the repository root, with Java 21, Maven and Python 3.9+:

```sh
work=$(mktemp -d)
scripts/local/run_cbact01c.sh --prepare-only "$work"
mvn -f java/cbact01c/pom.xml test
mvn -q -f java/cbact01c/pom.xml compile exec:java \
  -Dexec.args="\"$work/inputs\" \"$work/outputs\"" > "$work/account.stdout"
```

The program reads `inputs/ACCTFILE` as concatenated 300-byte `CVACT01Y` records
and visits them in ascending order of the 11-digit primary key. `outputs/`
uses the [batch harness contract](../../docs/batch/README.md#contract-for-independent-java-tests):
`OUTFILE.jsonl` has 107-byte records, `ARRYFILE.jsonl` has 110-byte records,
`VBRCFILE.jsonl` has alternating 12- and 39-byte payloads, and `stdout.jsonl`
records the same ordered display lines that the job writes to stdout. Use a
fresh output directory for each run.

Amounts use `BigDecimal` at scale two. IBM zoned signs, including negative zero,
remain distinct, and COMP-3 fields use the COBOL widths and sign nibbles. The
last two array balances use the bare ASCII zeroes set by `INITIALIZE`. The
type-2 `COBDATFT` call copies date bytes without validating the date, touching
the remaining output bytes, or setting an error. A nonzero input cycle debit
does not assign the packed debit in `OUTFILE`. In the local GnuCOBOL program
this buffer starts as seven zero bytes and retains the last value set by a
zero-debit account (`2525.00`).

`mvn test` invokes the public harness in preparation-only mode and runs the Java
CLI in a separate process. It checks the complete frozen output inventory, all
decoded records in sequence, and bytes written to stdout. It needs no COBOL
compiler or other Java module. The port covers local logical records, not VSAM
storage, physical FB/VB descriptors, or z/OS file-status and abend handling.
