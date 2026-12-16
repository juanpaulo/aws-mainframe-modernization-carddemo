# Batch datasets and record layouts

All positions are one-based and inclusive. `X` is a byte field, digits are DISPLAY unless noted, and `S` fields have an implied decimal point. For signed DISPLAY fields the last byte encodes both the sign and the final digit: `{ABCDEFGHI` for +0 through +9, `}JKLMNOPQR` for −0 through −9. COMP-3 uses two digit nibbles per byte except for the final low sign nibble (`C` positive, `D` negative here). See the source [copybooks](../../app/cpy/) and [JCL](../../app/jcl/).

## Shared datasets

| DD | Organization and access | Copybook, logical width and layout |
| --- | --- | --- |
| `DALYTRAN` | Sequential fixed input | `CVTRA06Y`, 350, same layout as the transaction record below. |
| `TRANFILE` | POSTTRAN output is indexed, random access, key `1–16`; TRANREPT input is sequential fixed after unload and sort | `CVTRA05Y`, 350. `1–16` ID, `17–18` type, `19–22` category, `23–32` source, `33–132` description, `133–143` amount (`S9(09)V99`), `144–152` merchant ID, `153–202` merchant name, `203–252` city, `253–262` ZIP, `263–278` card, `279–304` original timestamp, `305–330` processed timestamp, `331–350` filler. |
| `ACCTFILE` | Indexed `1–11` account; random in posting/interest, sequential in account read | `CVACT01Y`, 300. `1–11` ID, `12` status, `13–24` balance, `25–36` credit limit, `37–48` cash limit, `49–58` open date, `59–68` expiry date, `69–78` reissue date, `79–90` cycle credit, `91–102` cycle debit, `103–112` ZIP, `113–122` group, `123–300` filler. Amount fields are `S9(10)V99`. |
| `XREFFILE` / `CARDXREF` | Indexed random on `1–16` card; interest uses alternate key `26–36` account (`XREFFIL1` path in the JCL) | `CVACT03Y`, 50. `1–16` card, `17–25` customer, `26–36` account, `37–50` filler. The sample's alternate keys are unique. The JCL defines a nonunique alternate index; the CBACT04C SELECT does not declare duplicates. |
| `TCATBALF` | Indexed `1–17` composite; posting random I/O, interest sequential read | `CVTRA01Y`, 50. `1–11` account, `12–13` type, `14–17` category, `18–28` balance (`S9(09)V99`), `29–50` filler. |
| `DISCGRP` | Indexed random `1–16` composite | `CVTRA02Y`, 50. `1–10` group, `11–12` type, `13–16` category, `17–22` rate (`S9(04)V99`), `23–50` filler. |
| `TRANTYPE` | Indexed random key `1–2` type | `CVTRA03Y`, 60. `1–2` type, `3–52` description, `53–60` filler. |
| `TRANCATG` | Indexed random `1–6` composite | `CVTRA04Y`, 60. `1–2` type, `3–6` category, `7–56` description, `57–60` filler. |

## POSTTRAN (`CBTRN02C`)

The program reads `DALYTRAN` in input order and looks up `XREFFILE` and `ACCTFILE`. It checks credit using cycle credit minus cycle debit plus transaction amount, and checks expiry against the original transaction date. It writes `TRANFILE` from empty (`OPEN OUTPUT`), updates `ACCTFILE` and inserts or updates `TCATBALF`. Rejected rows go to fixed sequential `DALYREJS` (430): `1–350` original daily record, `351–354` numeric reason, `355–430` reason text. The ASCII sample posts 262 rows and rejects 38 as overlimit (status 4).

## INTCALC (`CBACT04C`)

The program walks `TCATBALF` by its composite key, uses `ACCTFILE`, `XREFFILE` and `DISCGRP`, then writes fixed sequential `TRANSACT` (`SYSTRAN` dataset), 350 bytes in `CVTRA05Y` layout. It falls back to `DEFAULT` when there is no group-specific rate. For nonzero rates it computes balance × rate ÷ 1200, truncates to cents, and generates an interest transaction. `1400-COMPUTE-FEES` does nothing. The reference includes zero-liability standalone input and nonzero input from posting's two updated masters.

Account changes are applied when switching to the next account, with cycle credit/debit reset. The EOF rewrite falls under the outer `ELSE` (see source around `CBACT04C.cbl:188–222`), so it is not reached by the loop. The final account's generated interest transaction is present but its account balance and cycles remain unchanged. The chained sample demonstrates this with 1,877 cents for the final account.

## TRANREPT (`CBTRN03C`)

The runner reproduces the JCL unload/filter/sort (see [input preparation](README.md#local-reproduction-choices)). COBOL reads `DATEPARM` as fixed sequential 80: `1–10` start date, `11` spacer, `12–21` end date, `22–80` padding. It reads fixed sequential `TRANFILE` already sorted by card, looks up account/type/category, and writes fixed sequential `TRANREPT` in `CVTRA07Y` layouts, each padded to 133.

- Report header: `1–38` short name, `39–79` title, `80–91` date label, `92–101` start, `102–105` separator, `106–115` end.
- Detail: `1–16` transaction ID, `18–28` account, `30–31` type, `33–47` type description, `49–52` category, `54–82` category description, `84–93` source, `98–112` edited amount. Intervening columns are spacers or hyphens; the remaining columns are padding.
- Page/account/grand totals: label plus dots through `97`, edited amount `98–112`, padding to `133`. Also preserve blank lines, column headings, and all-dash rules. The original adds the final amount again at EOF and does not print an account total for the final card. Do not correct the report in the port.

## READACCT (`CBACT01C`)

The program reads `ACCTFILE` by account key and writes three sequential files as well as stdout:

| DD | Logical payload |
| --- | --- |
| `OUTFILE` | Fixed 107. Same `1–90` fields as `CVACT01Y`, but `69–78` holds `YYYYMMDD` plus two spaces. `91–97` signed `S9(10)V99 COMP-3` cycle debit, `98–107` account group. The program places `2525.00` in the packed debit when the source debit is zero. |
| `ARRYFILE` | Fixed 110. `1–11` account, five 19-byte pairs from `12–106` (`S9(10)V99` balance then the 7-byte signed packed debit), `107–110` filler. First two balances come from the input; third is `-1025.00`; last two are zero. Packed debits are `1005.00`, `1525.00`, `-2500.00`, then two zeros. |
| `VBRCFILE` | Variable, two rows per account, in order: 12 bytes of ID/status, then 39 bytes (`1–11` ID, `12–23` balance, `24–35` credit limit, `36–39` reissue year). The JCL's 84 includes the maximum 80-byte payload and a 4-byte RDW. GnuCOBOL's local mode 0 uses two big-endian **payload length** bytes and two zero bytes; the JSONL export drops those framing bytes but preserves the sequence and lengths. |
| `stdout.jsonl` | Start marker, per-account individual fields, separator, both VB payloads with prefixes, full account record, then end marker. Logical display lines preserve padding. |
