# CBTRN02C: daily transaction posting

The Java 21 job reads the four fixed-width DDs prepared by the [local harness](../../docs/batch/README.md).
It exports the transaction master, rejects, and both updated masters as JSONL logical records. It does not
read the frozen output as job input or require a COBOL compiler or another Java module.

From the repository root, with Java 21, Maven, and Python 3.9+:

```sh
mvn -f java/cbtrn02c/pom.xml test
mvn -f java/cbtrn02c/pom.xml -DskipTests package
work=$(mktemp -d)
scripts/local/run_cbtrn02c.sh --prepare-only "$work"
rc=0
java -jar java/cbtrn02c/target/cbtrn02c-1.0.0-SNAPSHOT.jar "$work/inputs" "$work/outputs" || rc=$?
test "$rc" -eq 4  # expected for the supplied sample
```

The job requires a new or empty output directory and does not modify the inputs. Status `0` means
no rejects; `4` means one or more rejects; `99` denotes a local job failure. A third argument can
override the default sample UTC clock with an ISO-8601 instant. The processed timestamp uses
COBOL's two centisecond digits followed by four zeroes.

| DD export | Sample records × bytes | Order |
| --- | ---: | --- |
| `TRANFILE.jsonl` | 262 × 350 | Transaction ID |
| `DALYREJS.jsonl` | 38 × 430 | Daily input order |
| `ACCTFILE.jsonl` | 50 × 300 | Account ID |
| `TCATBALF.jsonl` | 100 × 50 | Account, type, category |

The tests launch the Java command on a fresh `--prepare-only` run and compare the entire export inventory
and ordered Latin-1 record bytes with `golden/CBTRN02C`. Separate synthetic cases check validation
precedence, shared-account links, sign encoding, category filler, receiving-field overflow, empty output,
and failure on duplicate indexed keys or partial records.

This implements the logical record behavior in the local reproduction, not VSAM storage, z/OS
file-status diagnostics, or persistence and recovery after an abend.
