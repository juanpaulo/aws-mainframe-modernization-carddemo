# CBACT04C interest calculation

Requires Java 21, Maven, and Python 3.9+ on Linux for the fixture preparation test.
From the repository root:

```sh
mvn -f java/cbact04c/pom.xml test
mvn -f java/cbact04c/pom.xml -DskipTests package
work=$(mktemp -d)
scripts/local/run_cbact04c.sh --prepare-only "$work/prepared"
java -jar java/cbact04c/target/cbact04c-1.0-SNAPSHOT.jar "$work/prepared/inputs" "$work/outputs"
diff -rq golden/CBACT04C "$work/outputs"
```

The Java entry point accepts the prepared `inputs` directory and a new output
directory whose parent exists. It uses the reference run defaults: ten-byte
JCL `PARM-DATE` (`2022071800`) for the transaction ID prefix and a separate
UTC runtime instant (`2022-07-18T00:00:00Z`) for both transaction timestamps.
Pass a ten-byte `PARM-DATE` and an ISO-8601 UTC instant as the optional third
and fourth arguments to override those defaults.

The four prepared DDs per case are fixed-width Latin-1 byte records without
separators. Java holds the indexed DDs in memory and unloads `ACCTFILE` in
primary-key order; `TRANSACT` retains the write sequence. Both outputs use the
[harness JSONL format](../../docs/batch/README.md#contract-for-independent-java-tests).
`mvn test` runs the unchanged `--prepare-only` harness with COBOL disabled, then
compares every output byte (including JSON escapes, padding, and line breaks)
and the entire directory inventory for both cases. The port does not read
golden files. Only the harness reads the posting goldens to prepare the
chained input. The final account's interest transaction is kept; its account
record is not rewritten, as in the original COBOL.

The port is for the local logical DD contract. It does not implement VSAM
storage, z/OS job control, COBOL console messages or abend codes, or production
restart and recovery behavior. As in the local harness, the account alternate
index must contain unique keys.

This is a Java port of [`CBACT04C.cbl`](../../app/cbl/CBACT04C.cbl),
copyright Amazon.com, Inc. or its affiliates, under the repository's
[Apache 2.0 license](../../LICENSE).
