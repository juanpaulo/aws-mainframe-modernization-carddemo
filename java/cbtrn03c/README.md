# CBTRN03C transaction report

Use Java 21, Maven, and the Linux/Python 3 tools for the [batch input harness](../../docs/batch/README.md#contract-for-independent-java-tests). From the repository root:

```sh
work=$(mktemp -d)
scripts/local/run_cbtrn03c.sh --prepare-only "$work"
mvn -f java/cbtrn03c/pom.xml test
mvn -f java/cbtrn03c/pom.xml compile exec:java -Dexec.args="$work/inputs $work/outputs"
```

The Java command accepts the prepared DD directory and an output directory. It creates `TRANREPT.jsonl`, refusing to overwrite an existing report. Each JSON string represents one physical `TRANREPT` record of exactly 133 ISO-8859-1 bytes, including trailing spaces; JSON escaping and the terminating LF are export framing. The report does not read any golden files. The harness performs the separate JCL unload, date filter and card sort and provides the 80-byte `DATEPARM`. The equivalence test compares the complete output inventory and every ordered record to `golden/CBTRN03C`.

The port retains the original card break, modulo-20 page counter, and edited decimal fields. At ordinary EOF it includes the last amount a second time and emits no final account subtotal. If a prepared transaction is outside `DATEPARM`, the original program's `NEXT SENTENCE` exits the reporting loop without writing end totals. Neither case changes the input.

This module covers logical report records, not z/OS blocking, VSAM storage or COBOL console diagnostics. The supplied sample and synthetic checks do not establish equivalence on production data.
