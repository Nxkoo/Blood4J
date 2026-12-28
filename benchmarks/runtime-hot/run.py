#!/usr/bin/env python3
"""Pair exact BloodLibrary variants against the same actual native fixture."""
import argparse
import csv
import hashlib
import json
import os
import pathlib
import random
import statistics
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--java", default="java")
parser.add_argument("--baseline-classpath", required=True)
parser.add_argument("--candidate-classpath", required=True)
parser.add_argument("--baseline-id", required=True)
parser.add_argument("--candidate-id", required=True)
parser.add_argument("--dll", required=True, type=pathlib.Path)
parser.add_argument("--out", required=True, type=pathlib.Path)
parser.add_argument("--pairs", type=int, default=7)
args = parser.parse_args()
if args.pairs < 7:
    parser.error("at least seven interleaved process pairs are required")
dll = args.dll.resolve(strict=True)
args.out.mkdir(parents=True, exist_ok=False)
env = dict(os.environ)
for key in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"):
    env.pop(key, None)
flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
jflags = ["--enable-native-access=ALL-UNNAMED", "-Xms128m", "-Xmx256m"]
modes = {
    "group-bound": (250000, 1000000),
    "group-raw": (250000, 1000000),
    "attach-raw": (30000, 150000),
    "bind-each": (8000, 40000),
    "attach-bind": (8000, 40000),
    "trap-recover": (2000, 8000),
}
rng = random.Random(0xFF0B100D)


def run(which, mode, seed):
    warm, n = modes[mode]
    classpath = args.baseline_classpath if which == "baseline" else args.candidate_classpath
    command = [
        args.java, *jflags, "-cp", classpath, "RuntimeHotBenchmark",
        str(dll), mode, str(warm), str(n), str(seed),
    ]
    result = subprocess.run(
        command, check=True, env=env, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, creationflags=flags, timeout=90,
    )
    if result.stderr:
        raise RuntimeError((which, mode, result.stderr.decode(errors="replace")))
    warmhash, result_hash, nanos = result.stdout.decode().strip().split(",")
    nanos = int(nanos)
    if nanos <= 0:
        raise AssertionError("invalid timer")
    return warmhash, result_hash, nanos


rows = []
with (args.out / "times.csv").open("w", newline="") as out:
    columns = [
        "pair", "mode", "order", "operations", "seed", "digest",
        "baseline_ns_op", "candidate_ns_op", "speedup",
    ]
    writer = csv.DictWriter(out, fieldnames=columns)
    writer.writeheader()
    for i in range(args.pairs):
        order = list(modes)
        rng.shuffle(order)
        for mode in order:
            seed = rng.randrange(100, 1 << 29)
            first = (i + list(modes).index(mode)) % 2 == 0
            if first:
                baseline = run("baseline", mode, seed)
                candidate = run("candidate", mode, seed)
            else:
                candidate = run("candidate", mode, seed)
                baseline = run("baseline", mode, seed)
            if baseline[:2] != candidate[:2]:
                raise RuntimeError(("different checked outputs", mode, baseline, candidate))
            operations = modes[mode][1]
            row = dict(
                pair=i + 1, mode=mode, order="BC" if first else "CB",
                operations=operations, seed=seed,
                digest=hashlib.sha256(",".join(baseline[:2]).encode()).hexdigest(),
                baseline_ns_op=baseline[2] / operations,
                candidate_ns_op=candidate[2] / operations,
                speedup=baseline[2] / candidate[2],
            )
            writer.writerow(row)
            out.flush()
            rows.append(row)
        print(f"pair {i+1}/{args.pairs}; {len(rows)} exact checks", flush=True)

summary = []
for mode in modes:
    cell = [row for row in rows if row["mode"] == mode]
    summary.append(dict(
        mode=mode,
        baseline_ns_op=statistics.median(x["baseline_ns_op"] for x in cell),
        candidate_ns_op=statistics.median(x["candidate_ns_op"] for x in cell),
        paired_speedup=statistics.median(x["speedup"] for x in cell),
        wins=sum(x["speedup"] > 1 for x in cell),
        pairs=len(cell),
        min_speedup=min(x["speedup"] for x in cell),
        max_speedup=max(x["speedup"] for x in cell),
    ))
version = subprocess.run(
    [args.java, "-version"], check=True, env=env,
    stdout=subprocess.PIPE, stderr=subprocess.PIPE, creationflags=flags,
).stderr.decode(errors="replace").splitlines()
report = dict(
    baseline=args.baseline_id, candidate=args.candidate_id,
    dll_sha256=hashlib.sha256(dll.read_bytes()).hexdigest(), jdk=version,
    jvm_flags=jflags, operations=modes, warmup_samples_per_process=3,
    timed_samples_per_process=3, paired_checks=len(rows), summary=summary,
    benchmark_sha256=hashlib.sha256(pathlib.Path(__file__).with_name("RuntimeHotBenchmark.java").read_bytes()).hexdigest(),
)
(args.out / "summary.json").write_text(json.dumps(report, indent=2) + "\n")
print(json.dumps(summary, indent=2), flush=True)
