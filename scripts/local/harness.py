#!/usr/bin/env python3
"""Prepare inputs and run the original CardDemo batch programs."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
ASCII = ROOT / "app/data/ASCII"
POST = "CBTRN02C"
INTEREST = "CBACT04C"
REPORT = "CBTRN03C"
ACCOUNT = "CBACT01C"
PROGRAMS = (POST, INTEREST, REPORT, ACCOUNT)
POST_CLOCK = "2022/07/06 12:34:56.00"
INTEREST_CLOCK = "2022/07/18 00:00:00.00"
START, END = b"2022-01-01", b"2022-07-06"

# DD name: width, ASCII basename, indexed key (and optional alternate key).
FILES = {
    "DALYTRAN": (350, "dailytran", ()),
    "ACCTFILE": (300, "acctdata", ((0, 11),)),
    "XREFFILE": (50, "cardxref", ((0, 16),)),
    "TCATBALF": (50, "tcatbal", ((0, 17),)),
    "DISCGRP": (50, "discgrp", ((0, 16),)),
    "TRANTYPE": (60, "trantype", ((0, 2),)),
    "TRANCATG": (60, "trancatg", ((0, 6),)),
    "CARDXREF": (50, "cardxref", ((0, 16),)),
    "TRANFILE": (350, None, ((0, 16),)),
}
SEEDS = {
    POST: ("DALYTRAN", "XREFFILE", "ACCTFILE", "TCATBALF"),
    INTEREST: ("TCATBALF", "XREFFILE", "ACCTFILE", "DISCGRP"),
    REPORT: ("CARDXREF", "TRANTYPE", "TRANCATG"),
    ACCOUNT: ("ACCTFILE",),
}


def records(data, width):
    if len(data) % width:
        raise ValueError(f"{len(data)} bytes do not divide into {width}-byte records")
    return (data[i:i + width] for i in range(0, len(data), width))


def variable_records(data):
    while data:
        size = int.from_bytes(data[:2], "big")
        if size not in (12, 39) or data[2:4] != b"\0\0" or len(data) < 4 + size:
            raise ValueError("Invalid GnuCOBOL variable account record")
        yield data[4:4 + size]
        data = data[4 + size:]


def export(path, rows):
    with path.open("w", encoding="ascii", newline="\n") as file:
        for row in rows:
            file.write(json.dumps(row.decode("latin-1"), ensure_ascii=True) + "\n")


def golden_post(dd):
    path = ROOT / "golden" / POST / f"{dd}.jsonl"
    width = FILES[dd][0]
    with path.open(encoding="ascii") as file:
        rows = [json.loads(line).encode("latin-1") for line in file]
    if any(len(row) != width for row in rows):
        raise ValueError(f"{path} does not contain {width}-byte records")
    return b"".join(rows)


def seed(dd):
    width, basename, _ = FILES[dd]
    path = ASCII / f"{basename}.txt"
    data = path.read_bytes()
    lines = data.removesuffix(b"\n").split(b"\n")
    normalized = []
    for i, row in enumerate(lines, 1):
        row = row.removesuffix(b"\r")
        if basename == "cardxref" and len(row) == 36:
            row += b" " * 14
        if len(row) != width:
            raise ValueError(f"{path}:{i}: got {len(row)} bytes, expected {width}")
        normalized.append(row)
    return b"".join(normalized)


def prepare(program, inputs, posted=None):
    inputs.mkdir(parents=True)
    for dd in SEEDS[program]:
        if program != INTEREST or posted is None or dd not in ("ACCTFILE", "TCATBALF"):
            (inputs / dd).write_bytes(seed(dd))
        else:
            (inputs / dd).write_bytes(posted(dd))
    if program == REPORT:
        selected = (row for row in records(posted("TRANFILE"), 350)
                    if START <= row[304:314] <= END)
        # The unload is in transaction-key order; stable sort preserves it for equal cards.
        (inputs / "TRANFILE").write_bytes(b"".join(sorted(selected, key=lambda row: int(row[262:278]))))
        (inputs / "DATEPARM").write_bytes((START + b" " + END).ljust(80))


def bridge_source(width, keys):
    fields = []
    cursor = 0
    for i, (offset, count) in enumerate(keys, 1):
        if cursor < offset:
            fields.append(f"   02 filler pic x({offset - cursor}).")
        fields.append(f"   02 key-{i} pic x({count}).")
        cursor = offset + count
    if cursor < width:
        fields.append(f"   02 filler pic x({width - cursor}).")
    alternate = "alternate record key key-2" if len(keys) == 2 else ""
    return f"""identification division.
program-id. bridgeio.
environment division.
input-output section.
file-control.
    select indexed-file assign to HARNESSINDEX
        organization indexed access mode dynamic
        record key key-1 {alternate}
        file status index-status.
    select flat-file assign to HARNESSFLAT
        organization sequential file status flat-status.
data division.
file section.
fd indexed-file.
01 index-row.
{os.linesep.join(fields)}
fd flat-file recording mode F.
01 flat-row pic x({width}).
working-storage section.
01 index-status pic xx.
01 flat-status pic xx.
01 operation-mode pic x(4).
procedure division.
    accept operation-mode from environment 'HARNESS_MODE'
    evaluate operation-mode
      when 'load'
        open input flat-file
        open output indexed-file
        perform check-io
        perform until flat-status = '10'
            read flat-file
            if flat-status = '00' write index-row from flat-row end-if
            perform check-io
        end-perform
      when 'dump'
        open input indexed-file
        open output flat-file
        perform check-io
        perform until index-status = '10'
            read indexed-file next record
            if index-status = '00' write flat-row from index-row end-if
            perform check-io
        end-perform
      when other
        stop run returning 99
    end-evaluate
    close flat-file indexed-file
    perform check-io
    stop run returning 0.
check-io.
    if (index-status not = '00' and not = '10') or
       (flat-status not = '00' and not = '10')
        display operation-mode ' index=' index-status ' flat=' flat-status
            upon syserr
        stop run returning 99
    end-if.
"""


class Runner:
    def __init__(self, root):
        self.root = root
        self.build = root / "build"
        self.build.mkdir()
        self.env = {k: v for k, v in os.environ.items()
                    if not k.upper().startswith("DD_")}
        self.env.update(TZ="UTC", LC_ALL="C", COB_VARSEQ_FORMAT="0",
                        COB_FILE_PATH=str(root), COB_LIBRARY_PATH=str(self.build))
        self.compiler = os.environ.get("COBC", "cobc")

    def compile(self, output, *arguments):
        if not output.exists():
            subprocess.run([self.compiler, "-std=ibm", "-fsign=ebcdic",
                            "-I", ROOT / "app/cpy", "-o", output, *arguments],
                           cwd=self.build, env=self.env, check=True)
        return output

    def transfer(self, mode, indexed, flat, dd, alternate=False):
        width, _, keys = FILES[dd]
        if alternate:
            keys += ((25, 11),)
        token = f"bridge-{width}-" + "-".join(f"{offset}_{count}" for offset, count in keys)
        source = self.build / f"{token}.cob"
        if not source.exists():
            source.write_text(bridge_source(width, keys), encoding="ascii")
        binary = self.compile(self.build / token, "-free", "-x", source)
        env = dict(self.env, HARNESS_MODE=mode, DD_HARNESSINDEX=str(indexed),
                   DD_HARNESSFLAT=str(flat))
        subprocess.run([binary], cwd=self.root, env=env, check=True)

    def run(self, program, inputs, outputs, case):
        work = self.root / case
        work.mkdir()
        outputs.mkdir(parents=True)
        dds = {}
        for path in sorted(inputs.iterdir()):
            _, _, keys = FILES.get(path.name, (None, None, ()))
            if keys and not (program == REPORT and path.name == "TRANFILE"):
                index = work / path.name
                self.transfer("load", index, path, path.name,
                              alternate=(program == INTEREST and path.name == "XREFFILE"))
                dds[path.name] = index
            else:
                dds[path.name] = path

        fixed = {
            POST: {"DALYREJS": 430},
            INTEREST: {"TRANSACT": 350},
            REPORT: {"TRANREPT": 133},
            ACCOUNT: {"OUTFILE": 107, "ARRYFILE": 110},
        }[program]
        indexed = {POST: ("TRANFILE", "ACCTFILE", "TCATBALF"),
                   INTEREST: ("ACCTFILE",)}.get(program, ())
        for dd in set(fixed) | set(indexed) | ({"VBRCFILE"} if program == ACCOUNT else set()):
            dds.setdefault(dd, work / dd)
        source = ROOT / f"app/cbl/{program}.cbl"
        abend = HERE / "cee3abd.cob"
        if program == INTEREST:
            self.compile(self.build / f"{program}.so", "-m", source)
            binary = self.compile(self.build / "interest", "-x", HERE / "interest.cob", abend)
        else:
            adapters = [abend] + ([HERE / "cobdatft.cob"] if program == ACCOUNT else [])
            binary = self.compile(self.build / program, "-x", source, *adapters)
        env = self.env | {f"DD_{dd}": str(path) for dd, path in dds.items()}
        if program in (POST, INTEREST):
            env["COB_CURRENT_DATE"] = POST_CLOCK if program == POST else INTEREST_CLOCK
        result = subprocess.run([binary], cwd=work, env=env, capture_output=True)
        warnings = result.stderr.splitlines()
        if program == ACCOUNT:
            # READACCT closes only its input; GnuCOBOL closes the three outputs on exit.
            implicit_closes = {f"libcob: warning: implicit CLOSE of {name} ('{dd}')".encode()
                               for name, dd in (("VBRC-FILE", "VBRCFILE"),
                                                ("ARRY-FILE", "ARRYFILE"), ("OUT-FILE", "OUTFILE"))}
            warnings = [line for line in warnings if line not in implicit_closes]
        if result.returncode not in ((0, 4) if program == POST else (0,)) or warnings:
            for warning in warnings:
                sys.stderr.buffer.write(warning + b"\n")
            raise RuntimeError(f"{program} ({case}) failed (return code {result.returncode})")

        for dd, width in fixed.items():
            export(outputs / f"{dd}.jsonl", records(dds[dd].read_bytes(), width))
        dumps = {}
        for dd in indexed:
            flat = work / f"{dd}.flat"
            self.transfer("dump", dds[dd], flat, dd)
            width = FILES[dd][0]
            export(outputs / f"{dd}.jsonl", records(flat.read_bytes(), width))
            dumps[dd] = flat
        if program == POST:
            count = dds["DALYREJS"].stat().st_size // fixed["DALYREJS"]
            if result.returncode != (4 if count else 0):
                raise RuntimeError(f"{program} reject file and return code disagree")
        if program == ACCOUNT:
            export(outputs / "VBRCFILE.jsonl", variable_records(dds["VBRCFILE"].read_bytes()))
            export(outputs / "stdout.jsonl", result.stdout.removesuffix(b"\n").split(b"\n"))
        print(f"{program} ({case}): COBOL return code {result.returncode}", file=sys.stderr)
        return dumps


def execute(program, directory, prepare_only):
    if any(directory.is_relative_to(ROOT / protected) for protected in ("app", "golden")):
        raise ValueError(f"Run directory must be outside app/ and golden/: {directory}")
    if directory.exists() and (not directory.is_dir() or any(directory.iterdir())):
        raise ValueError(f"Run directory must be new or empty: {directory}")
    inputs = directory / "inputs"
    outputs = directory / "outputs"
    if prepare_only:
        if program == INTEREST:
            prepare(program, inputs / "sample")
            prepare(program, inputs / "after-posting", golden_post)
        else:
            prepare(program, inputs, golden_post if program == REPORT else None)
        return
    with TemporaryDirectory(prefix="carddemo-cobol-") as temp:
        runner = Runner(Path(temp))
        posted = None
        if program in (INTEREST, REPORT):
            seed_input = runner.root / "posting-inputs"
            prepare(POST, seed_input)
            dumps = runner.run(POST, seed_input, runner.root / "posting-outputs", "posting")
            posted = lambda dd: dumps[dd].read_bytes()
        if program == INTEREST:
            prepare(program, inputs / "sample")
            prepare(program, inputs / "after-posting", posted)
            runner.run(program, inputs / "sample", outputs / "sample", "sample")
            runner.run(program, inputs / "after-posting", outputs / "after-posting", "after-posting")
        else:
            prepare(program, inputs, posted)
            runner.run(program, inputs, outputs, program)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("program", choices=PROGRAMS)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--prepare-only", action="store_true",
                        help="write prepared inputs only, using frozen posting exports")
    args = parser.parse_args()
    try:
        execute(args.program, args.directory.resolve(), args.prepare_only)
    except (OSError, ValueError, RuntimeError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
