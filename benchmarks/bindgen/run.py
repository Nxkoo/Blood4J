"""Run deterministic paired ABI-generator and typed-binding session measurements."""
import argparse
import hashlib
import json
import os
import platform
from pathlib import Path
import re
import shutil
import statistics
import subprocess


def sha(path):
    with Path(path).open("rb") as stream:
        hash_ = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            hash_.update(chunk)
        return hash_.hexdigest()


def classpath_hash(cp):
    """Order-sensitive byte snapshot, without publishing machine-specific paths."""
    digest = hashlib.sha256()
    def frame(text):
        raw = text.encode("utf-8")
        digest.update(len(raw).to_bytes(8, "big"))
        digest.update(raw)
    for entry in cp.split(os.pathsep):
        path = Path(entry)
        if path.is_file():
            frame("file")
            frame(sha(path))
        elif path.is_dir():
            frame("directory")
            for item in sorted(p for p in path.rglob("*") if p.is_file()):
                frame(item.relative_to(path).as_posix())
                frame(sha(item))
        else:
            raise RuntimeError("Missing classpath entry; use explicit local paths")
        frame("end")
    return digest.hexdigest()


def checked(command, env):
    result = subprocess.run([str(x) for x in command], env=env, capture_output=True,
                            encoding="utf-8", errors="replace", timeout=180)
    if result.returncode:
        raise RuntimeError(f"Benchmark process exited {result.returncode}: {result.stderr[-4000:]}")
    return result.stdout.strip()


def abi_run(java, cp, fixture, mode, args, env):
    result = checked([java, "-cp", cp, "AbiBench", fixture / "ast.json",
                      fixture / "exports.txt", mode, args.warmups, args.samples], env)
    m = re.fullmatch(r"ABI ([0-9a-f]{64}) SOURCE ([0-9a-f]{64}) CHECK ([0-9]+) NS ([0-9]+)", result)
    if not m or int(m[3]) <= 0 or int(m[4]) <= 0:
        raise RuntimeError(f"Malformed ABI benchmark output: {result}")
    return dict(abi=m[1], source=m[2], check=int(m[3]), ns=int(m[4]))


def session_run(java, cp, mode, args, env):
    result = checked([java, "--enable-native-access=ALL-UNNAMED", "-cp", cp,
                      "GroupedSessionBench", mode, args.call_warmups, args.calls,
                      args.native_dll], env)
    m = re.fullmatch(r"CHECK ([0-9]+) NS ([0-9]+)", result)
    expected = sum(((i ^ 417) & 1023) != 0 for i in range(args.calls))
    if not m or int(m[1]) != expected or int(m[2]) <= 0:
        raise RuntimeError(f"Wrong session result: {result}")
    return dict(check=int(m[1]), ns=int(m[2]))


def median_ratio(pairs, left, right):
    return statistics.median(row[left]["ns"] / row[right]["ns"] for row in pairs)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--fixture", required=True, type=Path)
    p.add_argument("--baseline-cp", required=True)
    p.add_argument("--candidate-cp", required=True)
    p.add_argument("--grouped-cp", required=True)
    p.add_argument("--native-dll", required=True, type=Path)
    p.add_argument("--output", required=True, type=Path)
    p.add_argument("--java", default=shutil.which("java") or "java")
    p.add_argument("--pairs", type=int, choices=range(3, 20), default=5)
    p.add_argument("--warmups", type=int, default=4)
    p.add_argument("--samples", type=int, default=10)
    p.add_argument("--call-warmups", type=int, default=50000)
    p.add_argument("--calls", type=int, default=200000)
    a = p.parse_args()
    if min(a.warmups, a.samples, a.call_warmups, a.calls) < 1:
        p.error("positive counts required")
    if a.output.exists():
        p.error("output JSON must not exist")
    env = os.environ.copy()
    for k in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS"):
        env.pop(k, None)
    java = a.java
    version = subprocess.run([java, "-version"], env=env, capture_output=True,
                             text=True, encoding="utf-8", errors="replace", timeout=30, check=True)
    java_version = (version.stderr or version.stdout).splitlines()[:3]
    classpaths = dict(baseline=a.baseline_cp, candidate=a.candidate_cp, grouped=a.grouped_cp)
    cp_hashes = {name: classpath_hash(cp) for name, cp in classpaths.items()}
    hashes = {str(path.name): sha(path) for path in [a.fixture / "ast.json", a.fixture / "exports.txt",
                                                     a.native_dll]}
    abi, sessions = [], []
    source_hashes = {}
    for pair in range(a.pairs):
        for mode in ("read", "verify", "legacy-source") if pair % 2 == 0 else ("legacy-source", "verify", "read"):
            order = ("baseline", "candidate") if pair % 2 == 0 else ("candidate", "baseline")
            row = dict(pair=pair + 1, mode=mode, order=list(order))
            for who in order:
                cp = a.baseline_cp if who == "baseline" else a.candidate_cp
                row[who] = abi_run(java, cp, a.fixture, mode, a, env)
            if row["baseline"]["abi"] != row["candidate"]["abi"]:
                raise RuntimeError("Canonical ABI hash changed")
            # Fixture must fit one handle shard for a strict legacy-source identity comparison.
            if row["baseline"]["source"] != row["candidate"]["source"]:
                raise RuntimeError("Legacy generated source changed; use a fixture with <=256 exports for comparison")
            if row["baseline"]["check"] != row["candidate"]["check"]:
                raise RuntimeError("ABI operation checksum changed")
            source_hashes[mode] = row["candidate"]["source"]
            abi.append(row)
        modes = ("static", "grouped", "manual")
        order = modes[pair % 3:] + modes[:pair % 3]
        row = dict(pair=pair + 1, order=list(order))
        for mode in order:
            row[mode] = session_run(java, a.grouped_cp, mode, a, env)
        sessions.append(row)
    if any(sha(path) != hashes[path.name] for path in
           [a.fixture / "ast.json", a.fixture / "exports.txt", a.native_dll]):
        raise RuntimeError("Benchmark inputs changed")
    if any(classpath_hash(cp) != cp_hashes[name] for name, cp in classpaths.items()):
        raise RuntimeError("Benchmark classpaths changed")
    summary = {}
    for mode in ("read", "verify", "legacy-source"):
        rows = [r for r in abi if r["mode"] == mode]
        summary[mode] = dict(baseline_median_ns_per_op=statistics.median(r["baseline"]["ns"] / a.samples for r in rows),
                             candidate_median_ns_per_op=statistics.median(r["candidate"]["ns"] / a.samples for r in rows),
                             paired_baseline_over_candidate=median_ratio(rows, "baseline", "candidate"))
    summary["sessions"] = {f"{mode}_median_ns_per_call": statistics.median(r[mode]["ns"] / a.calls for r in sessions)
                           for mode in ("static", "grouped", "manual")}
    summary["sessions"]["paired_static_over_grouped"] = median_ratio(sessions, "static", "grouped")
    summary["sessions"]["paired_manual_over_grouped"] = median_ratio(sessions, "manual", "grouped")
    report = dict(format=1, settings=dict(pairs=a.pairs, warmups=a.warmups, samples=a.samples,
                                          call_warmups=a.call_warmups, calls=a.calls),
                  input_sha256=hashes, source_sha256=source_hashes, classpath_sha256=cp_hashes,
                  metadata=dict(java=java_version, platform=platform.system(), architecture=platform.machine(),
                                python=platform.python_version()),
                  raw_generator=abi, raw_sessions=sessions, summary=summary,
                  methodology="Fresh counterbalanced JVMs; in-process warmups/timed operations; "
                              "generator legacy API bytes identical, generated grouping explicitly opted in; "
                              "same Blood export, target and trap checks, grouped attaches once.",
                  qualification="Synthetic ABI scale plus real portable Blood bytes.non_zero; not a whole-application benchmark.")
    a.output.parent.mkdir(parents=True, exist_ok=True)
    with a.output.open("x", encoding="utf-8") as out:
        json.dump(report, out, indent=2)
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
