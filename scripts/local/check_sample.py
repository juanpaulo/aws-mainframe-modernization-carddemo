"""Independently check a complete round of the four original-program runners."""

from collections import Counter, defaultdict
import json
from pathlib import Path
import sys


def require(condition, check):
    if not condition:
        raise SystemExit(f"Failed: {check}")


def fixed(path, width):
    blob = path.read_bytes()
    require(len(blob) % width == 0, f"{path.name} fixed width {width}")
    return [blob[i:i + width] for i in range(0, len(blob), width)]


def lines(path, count, width=None):
    rows = [json.loads(line).encode("latin-1") for line in path.read_text("ascii").splitlines()]
    require(len(rows) == count and (width is None or all(len(row) == width for row in rows)),
            f"{path.name} count={count}, width={width}")
    return rows


def census(path, names):
    found = {str(file.relative_to(path)) for file in path.rglob("*") if file.is_file()}
    require(found == set(names.split()), f"{path.parent.name} output inventory")


def ordered(rows, key_width):
    keys = [row[:key_width] for row in rows]
    require(keys == sorted(set(keys)), f"unique ascending keys of width {key_width}")
    return dict(zip(keys, rows))


def zoned(field):
    last = field[-1:]
    for alphabet, sign in ((b"{ABCDEFGHI", 1), (b"}JKLMNOPQR", -1), (b"0123456789", 1)):
        if last in alphabet:
            return sign * (10 * int(field[:-1]) + alphabet.index(last))
    raise SystemExit("Failed: invalid zoned decimal")


def edited(field):
    text = field.replace(b" ", b"").replace(b",", b"").replace(b".", b"")
    return int(text) if text else 0


def posting(root):
    inputs = root / "cbtrn02c/inputs"
    out = root / "cbtrn02c/outputs"
    census(out, "ACCTFILE.jsonl DALYREJS.jsonl TCATBALF.jsonl TRANFILE.jsonl")
    xref = {row[:16]: row[25:36] for row in fixed(inputs / "XREFFILE", 50)}
    seed = {row[:11]: row for row in fixed(inputs / "ACCTFILE", 300)}
    cats = {row[:17]: zoned(row[17:28]) for row in fixed(inputs / "TCATBALF", 50)}
    daily = fixed(inputs / "DALYTRAN", 350)
    require(len(daily) == 300, "daily sample size")
    accounts = ordered(lines(out / "ACCTFILE.jsonl", 50, 300), 11)
    trans = ordered(lines(out / "TRANFILE.jsonl", 262, 350), 16)
    rejects = lines(out / "DALYREJS.jsonl", 38, 430)
    balances = ordered(lines(out / "TCATBALF.jsonl", 100, 50), 17)

    running = {key: [zoned(row[i:i + 12]) for i in (12, 78, 90)]
               for key, row in seed.items()}
    accepted, rejected = set(), []
    for row in daily:
        transaction = row[:16]
        key = xref[row[262:278]]
        account = seed[key]
        amount = zoned(row[132:143])
        balance, credit, debit = running[key]
        if account[58:68] < row[278:288]:
            rejected.append((row, b"0103"))
        elif credit - debit + amount > zoned(account[24:36]):
            rejected.append((row, b"0102"))
        else:
            accepted.add(transaction)
            cat = key + row[16:22]
            cats[cat] = cats.get(cat, 0) + amount
            running[key] = [balance + amount, credit + max(amount, 0), debit + min(amount, 0)]
            actual = trans.get(transaction, b"")
            require(actual[:304] == row[:304] and actual[304:330] == b"2022-07-06-12.34.56.000000",
                    "posted copybook record and timestamp")
    require(accepted == set(trans), "accepted transaction IDs")
    require(len(rejected) == len(rejects) and
            all(actual[:350] == row and reason == b"0102" and
                actual[350:] == b"0102" + b"OVERLIMIT TRANSACTION".ljust(76)
                for actual, (row, reason) in zip(rejects, rejected)),
            "reject count, original rows, order, code and reason")
    require({key: zoned(row[17:28]) for key, row in balances.items()} == cats,
            "posted category balances")
    require(set(accounts) == set(seed), "posting retains all account IDs")
    for key, row in accounts.items():
        require([zoned(row[i:i + 12]) for i in (12, 78, 90)] == running[key] and
                row[:12] + row[24:78] + row[102:] ==
                seed[key][:12] + seed[key][24:78] + seed[key][102:],
                "posted account balances and unchanged fields")
    print("CBTRN02C: 262 posted, 38 ordered reason-0102 rejects, 50 accounts, 100 categories")
    return trans, accounts, balances


def interest(root, posted_accounts, posted_balances):
    path = root / "cbact04c"
    census(path / "outputs", "sample/ACCTFILE.jsonl sample/TRANSACT.jsonl "
           "after-posting/ACCTFILE.jsonl after-posting/TRANSACT.jsonl")
    for case, cents in (("sample", 0), ("after-posting", 127916)):
        inputs = path / "inputs" / case
        out = path / "outputs" / case
        clauses = fixed(inputs / "DISCGRP", 50)
        rates = {row[:16]: zoned(row[16:22]) for row in clauses}
        cards = {row[25:36]: row[:16] for row in fixed(inputs / "XREFFILE", 50)}
        seed = {row[:11]: row for row in fixed(inputs / "ACCTFILE", 300)}
        cats = sorted(fixed(inputs / "TCATBALF", 50))
        if case == "after-posting":
            require(seed == posted_accounts and cats == list(posted_balances.values()),
                    "chained interest inputs match posting after-images")
        generated = ordered(lines(out / "TRANSACT.jsonl", 50, 350), 16)
        accounts = ordered(lines(out / "ACCTFILE.jsonl", 50, 300), 11)
        expected = []
        totals = defaultdict(int)
        for cat in cats:
            key, suffix = cat[:11], cat[11:17]
            rate = rates.get(seed[key][112:122] + suffix)
            if rate is None:
                rate = rates[b"DEFAULT   " + suffix]
            if rate:
                product = rate * zoned(cat[17:28])
                amount = (abs(product) // 120000) * (-1 if product < 0 else 1)
                expected.append((key, amount))
                totals[key] += amount
        require(len(expected) == len(generated) and sum(totals.values()) == cents,
                f"{case} interest computation")
        for i, (row, (key, amount)) in enumerate(zip(generated.values(), expected), 1):
            require(row[:16] == f"2022071800{i:06d}".encode() and
                    row[16:32] == b"010005System    " and zoned(row[132:143]) == amount and
                    row[32:132] == (b"Int. for a/c " + key).ljust(100) and
                    row[143:262] == b"000000000" + b" " * 110 and
                    row[262:278] == cards[key] and
                    row[278:330] == b"2022-07-18-00.00.00.000000" * 2,
                    f"{case} interest record fields")
        require(set(accounts) == set(seed), f"{case} retained interest account IDs")
        last_key = cats[-1][:11]
        # The EOF update is in the outer IF's ELSE, which the loop cannot enter.
        require(accounts[last_key] == seed[last_key], f"{case} last interest account is not flushed")
        require(case != "after-posting" or totals[last_key] == 1877,
                "last chained interest transaction is generated but not applied")
        for key, row in accounts.items():
            if key == last_key:
                continue
            original = seed[key]
            require(zoned(row[12:24]) == zoned(original[12:24]) + totals[key] and
                    zoned(row[78:90]) == zoned(row[90:102]) == 0 and
                    row[:12] + row[24:78] + row[102:] ==
                    original[:12] + original[24:78] + original[102:],
                    f"{case} updated interest accounts")
        print(f"CBACT04C {case}: 50 transactions, 50 accounts, sum {cents} cents")


def report(root, trans):
    inputs = root / "cbtrn03c/inputs"
    out = root / "cbtrn03c/outputs"
    census(out, "TRANREPT.jsonl")
    start, end = b"2022-01-01", b"2022-07-06"
    expected = sorted((row for row in trans.values() if start <= row[304:314] <= end),
                      key=lambda row: (row[262:278], row[:16]))
    require(fixed(inputs / "TRANFILE", 350) == expected and
            (inputs / "DATEPARM").read_bytes() == (start + b" " + end).ljust(80),
            "report input sort, dataset and date card")
    rows = lines(out / "TRANREPT.jsonl", 451, 133)
    details = [row for row in rows if row[:16] in trans]
    require([row[:16] for row in details] == [row[:16] for row in expected],
            "report detail order and multiplicity")
    xref = {row[:16]: row[25:36] for row in fixed(inputs / "CARDXREF", 50)}
    types = {row[:2]: row[2:17] for row in fixed(inputs / "TRANTYPE", 60)}
    cats = {row[:6]: row[6:35] for row in fixed(inputs / "TRANCATG", 60)}
    for row, transaction in zip(details, expected):
        require(row[17:28] == xref[transaction[262:278]] and
                row[29:31] == transaction[16:18] and row[32:47] == types[transaction[16:18]] and
                row[48:52] == transaction[18:22] and row[53:82] == cats[transaction[16:22]] and
                row[83:93] == transaction[22:32] and
                edited(row[97:112]) == zoned(transaction[132:143]), "report detail fields")
    markers = Counter(row[:11].rstrip() for row in rows if row[:16] not in trans)
    require(markers == {b"DALYREPT": 15, b"": 15, b"Transaction": 15, b"-----------": 79,
                        b"Account Tot": 49, b"Page Total": 15, b"Grand Total": 1},
            "report pagination and total line count")
    require(all(row[91:115] == start + b" to " + end
                for row in rows if row.startswith(b"DALYREPT")), "report header dates")
    amounts = [zoned(row[132:143]) for row in expected]
    require(rows[-1].startswith(b"Grand Total") and
            edited(rows[-1][97:112]) == sum(amounts) + amounts[-1],
            "report source adds the final amount again at EOF")
    print("CBTRN03C: 451 lines, 262 ordered details, 15 pages, 49 account totals, 1 grand total")


def account(root):
    path = root / "cbact01c"
    out = path / "outputs"
    census(out, "ARRYFILE.jsonl OUTFILE.jsonl VBRCFILE.jsonl stdout.jsonl")
    seed = sorted(fixed(path / "inputs/ACCTFILE", 300))
    main = ordered(lines(out / "OUTFILE.jsonl", 50, 107), 11)
    array = ordered(lines(out / "ARRYFILE.jsonl", 50, 110), 11)
    variable = lines(out / "VBRCFILE.jsonl", 100)
    console = lines(out / "stdout.jsonl", 752)
    require(console[0] == b"START OF EXECUTION OF PROGRAM CBACT01C" and
            console[-1] == b"END OF EXECUTION OF PROGRAM CBACT01C",
            "account stdout boundaries")
    for i, row in enumerate(seed):
        first, second = variable[i * 2:i * 2 + 2]
        key = row[:11]
        rendered = main[key]
        require(rendered[:68] == row[:68] and
                rendered[68:78] == row[68:72] + row[73:75] + row[76:78] + b"  " and
                rendered[78:90] == row[78:90] and
                rendered[90:97].hex() == "0000000252500c" and rendered[97:107] == row[112:122],
                "account OUTFILE fields, date and packed debit")
        require(first == row[:12] and second == key + row[12:36] + row[68:72],
                "account VB payload lengths, fields and order")
        printed = console[i * 15 + 1:i * 15 + 16]
        require(printed[-3:] == [b"VBRC-REC1:" + first, b"VBRC-REC2:" + second, row],
                "account stdout preserves record and VB displays")
        arr = array[key]
        require([zoned(arr[i:i + 12]) for i in range(11, 106, 19)] ==
                [zoned(row[12:24]), zoned(row[12:24]), -102500, 0, 0] and
                [arr[i:i + 7].hex() for i in range(23, 106, 19)] ==
                ["0000000100500c", "0000000152500c", "0000000250000d",
                 "0000000000000c", "0000000000000c"], "account array fields and packed signs")
    print("CBACT01C: 50 main, 50 array, 100 interleaved 12/39-byte VB, 752 stdout lines")


if __name__ == "__main__":
    root = Path(sys.argv[1])
    trans, accounts, balances = posting(root)
    interest(root, accounts, balances)
    report(root, trans)
    account(root)
