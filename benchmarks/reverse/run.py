"""Reproducible, local Java-vs-Blood AOT method benchmark (Python 3.10+)."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import random
import re
import shutil
import signal
import statistics
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
METHODS = ("countNonZero", "signedSum")
MASK = (1 << 64) - 1
WARM_MANIFEST = '''Package {
    name: "j2b"
    version: "0.1.0"
    src: "src"
    entry: "j2b.main"
    caps: [.Env, .Stdio, .Fs, .Clock]
    ffi: Ffi { symbols: ["j2b_countNonZero", "j2b_signedSum"] }
}
'''


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest() if hasattr(hashlib, "file_digest") else hashlib.sha256(stream.read()).hexdigest()


def signed(octet):
    return octet if octet < 128 else octet - 256


def base_results(data):
    return {"countNonZero": len(data) - data.count(0),
            "signedSum": sum(data) - 256 * sum(byte >= 128 for byte in data)}


def expected_warm(data, method, base, warmups, measured):
    check = 0
    at = 314159 % len(data)
    for i in range(warmups + measured):
        if i == warmups:
            check = 0
        original = data[at]
        changed = original ^ 1
        delta = ((changed != 0) - (original != 0) if method == "countNonZero"
                 else signed(changed) - signed(original))
        result = base + delta
        check = (check * 33 + result) & MASK
        at = (at + 104729 + (result & 7)) % len(data)
    return check


def run(command, cwd, env, timeout=180):
    start = time.perf_counter_ns()
    completed = subprocess.run([str(x) for x in command], cwd=cwd, env=env,
                               timeout=timeout, capture_output=True, encoding="utf-8", errors="replace")
    wall = time.perf_counter_ns() - start
    if completed.returncode:
        raise RuntimeError(f"{Path(command[0]).name} exited {completed.returncode}:\n"
                           + (completed.stderr + completed.stdout)[-8000:])
    return completed.stdout.strip(), completed.stderr.strip(), wall


def memory_backend(cwd, env):
    """Select a real process high-water measurement, or state why it is absent."""
    system = platform.system()
    if system == "Windows" and sys.implementation.name == "cpython":
        return "windows_peak_working_set_bytes", "GetProcessMemoryInfo(PeakWorkingSetSize)", None
    if system == "Linux":
        # GNU time forks a tiny monitor rather than inheriting the benchmark
        # Python process's sizeable fixture/heap accounting before exec.
        tool = Path("/usr/bin/time")
        if tool.is_file():
            try:
                probe = subprocess.run([str(tool), "--version"], cwd=cwd,
                                       env={**env, "LC_ALL": "C"}, timeout=10,
                                       capture_output=True, text=True, encoding="utf-8", errors="replace")
                if probe.returncode == 0 and "gnu time" in (probe.stdout + probe.stderr).lower():
                    return "linux_max_rss_bytes", "GNU /usr/bin/time %M (KiB)", None
            except (OSError, subprocess.TimeoutExpired):
                pass
        return None, None, "GNU /usr/bin/time is not available on this Linux host"
    return None, None, "Peak-resident measurement is supported on CPython Windows and Linux with GNU time"


def checked_peak(value):
    if type(value) is not int or value <= 0:
        raise RuntimeError(f"Invalid peak-resident byte count: {value!r}")
    return value


def linux_peak(report):
    text = report.strip()
    if not re.fullmatch(r"[0-9]+", text):
        raise RuntimeError(f"Malformed GNU time peak-RSS measurement: {report!r}")
    return checked_peak(int(text) * 1024)


def windows_peak(child):
    import ctypes
    from ctypes import wintypes

    class Counters(ctypes.Structure):
        # PROCESS_MEMORY_COUNTERS, size_t fields on both Win32 and Win64.
        _fields_ = [
            ("cb", wintypes.DWORD), ("PageFaultCount", wintypes.DWORD),
            *[(name, ctypes.c_size_t) for name in (
                "PeakWorkingSetSize", "WorkingSetSize", "QuotaPeakPagedPoolUsage",
                "QuotaPagedPoolUsage", "QuotaPeakNonPagedPoolUsage", "QuotaNonPagedPoolUsage",
                "PagefileUsage", "PeakPagefileUsage")]
        ]

    get = ctypes.WinDLL("psapi", use_last_error=True).GetProcessMemoryInfo
    get.argtypes = [wintypes.HANDLE, ctypes.POINTER(Counters), wintypes.DWORD]
    get.restype = wintypes.BOOL
    counters = Counters()
    counters.cb = ctypes.sizeof(counters)
    # CPython Popen retains the original Windows process HANDLE after wait.
    # A PID lookup here could measure a replacement process if the PID was reused.
    handle = getattr(child, "_handle", None)
    if handle is None:
        raise RuntimeError("CPython subprocess did not retain its Windows process handle")
    if child.returncode is None:
        raise RuntimeError("Cannot certify a process high-water mark before exit")
    if not get(wintypes.HANDLE(int(handle)), ctypes.byref(counters), counters.cb):
        raise ctypes.WinError(ctypes.get_last_error())
    return checked_peak(counters.PeakWorkingSetSize)


def run_memory(command, cwd, env, metric, timeout=180):
    """Run a separate invocation; intentionally collect no elapsed timing."""
    args = [str(x) for x in command]
    options = dict(cwd=cwd, env=env, encoding="utf-8", errors="replace",
                   stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if metric == "windows_peak_working_set_bytes":
        with subprocess.Popen(args, **options) as child:
            try:
                stdout, stderr = child.communicate(timeout=timeout)
            except subprocess.TimeoutExpired:
                child.kill()
                child.communicate()
                raise
            code = child.returncode
            # Keep the Popen's exact handle alive through the query.
            peak = windows_peak(child) if code == 0 else None
    elif metric == "linux_max_rss_bytes":
        with tempfile.TemporaryDirectory(prefix="peak-", dir=cwd) as tmp:
            report = Path(tmp) / "rss"
            # The wrapper and measured child share a new process group. On
            # timeout terminate both, not just the monitor.
            with subprocess.Popen(["/usr/bin/time", "--quiet", "--format", "%M",
                                   "--output", str(report), "--", *args],
                                  start_new_session=True, **options) as wrapper:
                try:
                    stdout, stderr = wrapper.communicate(timeout=timeout)
                except subprocess.TimeoutExpired:
                    try:
                        os.killpg(wrapper.pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    wrapper.communicate()
                    raise
                code = wrapper.returncode
            peak = linux_peak(report.read_text(encoding="utf-8")) if code == 0 else None
    else:
        raise RuntimeError(f"Unsupported memory metric: {metric}")
    if code != 0:
        raise RuntimeError(f"{Path(command[0]).name} memory run exited {code}:\n"
                           + (stderr + stdout)[-8000:])
    return stdout.strip(), code, peak


def measure_memory(cwd, env, count, command_for, base, check):
    if count == 0:
        return {"status": "skipped", "reason": "--memory-pairs 0", "passed_output_checks": 0}
    metric, api, reason = memory_backend(cwd, env)
    if metric is None:
        return {"status": "unavailable", "reason": reason, "passed_output_checks": 0}
    records = []
    for pair in range(count):
        for method in (METHODS if pair % 2 == 0 else reversed(METHODS)):
            order = ("java", "native") if (pair + METHODS.index(method)) % 2 == 0 else ("native", "java")
            for mode in ("cold", "warm") if pair % 2 == 0 else ("warm", "cold"):
                row = {"pair": pair + 1, "method": method, "mode": mode, "order": list(order)}
                for impl in order:
                    stdout, code, peak = run_memory(command_for(method, mode, impl), cwd, env, metric)
                    result = {"peak_bytes": peak, "exit_code": code}
                    if mode == "cold":
                        parse_cold(stdout, base[method])
                        result["verified_result"] = stdout
                    else:
                        parse_warm(stdout, check[method])
                        result["verified_checksum_u64"] = stdout.split()[1]
                    row[impl] = result
                records.append(row)
    summary = []
    for method in METHODS:
        for mode in ("cold", "warm"):
            pairs = [r for r in records if r["method"] == method and r["mode"] == mode]
            j = [r["java"]["peak_bytes"] for r in pairs]
            b = [r["native"]["peak_bytes"] for r in pairs]
            summary.append({"method": method, "mode": mode, "pairs": len(pairs),
                            "java_median_bytes": statistics.median(j), "native_median_bytes": statistics.median(b),
                            "java_range_bytes": [min(j), max(j)], "native_range_bytes": [min(b), max(b)],
                            "paired_median_java_over_native": statistics.median(a / c for a, c in zip(j, b)),
                            "native_lower_peak_pairs": sum(a > c for a, c in zip(j, b))})
    return {"status": "measured", "metric": metric, "measurement_api": api, "pairs": count,
            "scope": "whole-process peak resident physical memory; not allocations, JVM heap or process-tree sum",
            "methodology": "separate invocations after all timing samples; same commands and checksums; no elapsed timings collected",
            "passed_output_checks": 2 * len(records), "samples": records, "summary": summary}


def parse_warm(stdout, check):
    match = re.fullmatch(r"CHECK ([0-9]+) NS ([0-9]+)", stdout)
    if not match or int(match[1]) != check or int(match[2]) <= 0:
        raise RuntimeError(f"warm timing or checksum mismatch (expected {check}): {stdout!r}")
    return int(match[2])


def parse_cold(stdout, expected):
    if stdout != str(expected):
        raise RuntimeError(f"cold result mismatch (expected {expected}): {stdout!r}")


def executable(requested, name, alternatives):
    options = [requested] if requested else list(alternatives) + [shutil.which(name)]
    for value in options:
        if value and Path(value).is_file():
            return Path(value).resolve()
    raise RuntimeError(f"No usable {name}; specify its executable explicitly")


def measure(args):
    windows = platform.system() == "Windows"
    suffix = ".exe" if windows else ""
    env = os.environ.copy()
    # Neither VM receives invisible user JVM flags, options or injected agents.
    for key in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS"):
        env.pop(key, None)
    if env.get("BLOOD4J_LLVM_BIN"):
        env["PATH"] = env["BLOOD4J_LLVM_BIN"] + os.pathsep + env.get("PATH", "")

    java_home = Path(env["JAVA_HOME"]) / "bin" if env.get("JAVA_HOME") else None
    java = executable(args.java, "java" + suffix, [java_home / ("java" + suffix)] if java_home else [])
    javac = executable(args.javac, "javac" + suffix, [java.parent / ("javac" + suffix)])
    blood = executable(args.blood or env.get("BLOOD4J_BLOOD"), "blood" + suffix,
                       [Path.home() / ".blood" / "bin" / ("blood" + suffix)])
    jars = [p for p in (ROOT / "reverse" / "build" / "libs").glob("reverse-*.jar")
            if not p.name.endswith(("-javadoc.jar", "-sources.jar"))]
    if not args.jar and len(jars) != 1:
        raise RuntimeError("Build :reverse:jar first, or specify the reverse JAR with --jar")
    jar = Path(args.jar).resolve(strict=True) if args.jar else jars[0]
    out = Path(args.output).resolve()
    out.mkdir(parents=True, exist_ok=False)
    source_hashes = {name: sha(HERE / name) for name in
                     ("ByteScan.java", "JavaBench.java", "native-warm.blood", "run.py")}
    jar_hash = sha(jar)

    java_v = run([java, "-version"], out, env)
    javac_v = run([javac, "-version"], out, env)
    blood_v = run([blood, "--version"], out, env)
    if not re.fullmatch(r"blood 0\.0\.23(?:\s.*)?", blood_v[0]):
        raise RuntimeError("This harness requires Blood 0.0.23")
    if "hotspot" not in (java_v[0] + java_v[1]).lower() and "server vm" not in (java_v[0] + java_v[1]).lower():
        raise RuntimeError("Benchmark baseline requires a HotSpot/OpenJDK Server VM")

    data = random.Random(args.seed).randbytes(args.mib << 20)
    input_hash = hashlib.sha256(data).hexdigest()
    input_file = out / "input.bin"
    input_file.write_bytes(data)
    base = base_results(data)
    check = {method: expected_warm(data, method, base[method], args.warmups, args.passes)
             for method in METHODS}
    classes = out / "classes"
    classes.mkdir()
    compiler = [java, "-cp", jar, "dev.nxkoo.blood.reverse.ReverseCli"]
    source_flags = ["--source", HERE / "ByteScan.java", "--class", "ByteScan", "--profile", "read-only-bytes-v1"]

    build = {}
    build["javac_ns"] = run([javac, "--release", "22", "-d", classes,
                              HERE / "ByteScan.java", HERE / "JavaBench.java"], out, env)[2]
    executables = {}
    for method in METHODS:
        binary = out / (method + suffix)
        build[method + "_reverse_translate_compile_copy_ns"] = run(
            compiler + ["build"] + source_flags + ["--method", method, "--blood", blood, "--output", binary],
            out, env)[2]
        executables[method] = binary
    package = out / "warm-package"
    build["reverse_export_package_ns"] = run(compiler + ["export"] + source_flags + ["--package-dir", package], out, env)[2]
    # The exported kernel is untouched. Only the benchmark entry/capabilities are added.
    generated = package / "src" / "j2b.blood"
    generated_hash = sha(generated)
    shutil.copyfile(HERE / "native-warm.blood", package / "src" / "benchmark.blood")
    (package / "package.blood").write_text(WARM_MANIFEST, encoding="utf-8", newline="\n")
    warm_binary = out / ("warm" + suffix)
    build["blood_warm_entry_compile_ns"] = run([blood, "build", "--release", "--opt", "3", "-o", warm_binary], package, env)[2]
    if sha(generated) != generated_hash:
        raise RuntimeError("Generated Blood source changed during build")
    all_binaries = list(executables.items()) + [("warm", warm_binary)]
    binary_hashes = {name: sha(path) for name, path in all_binaries}
    class_hashes = {path.name: sha(path) for path in classes.glob("*.class")}

    samples = []
    java_command = [java, "-cp", classes, "JavaBench"]
    def command_for(method, mode, impl):
        if mode == "cold":
            return (java_command + [input_file, method, "cold"] if impl == "java"
                    else [executables[method], input_file])
        repeats = [str(args.warmups), str(args.passes)]
        return (java_command + [input_file, method, "warm"] if impl == "java"
                else [warm_binary, input_file, method]) + repeats

    for pair in range(args.pairs):
        # Alternate implementation order per pair, and reverse method order in alternate pairs.
        for method in (METHODS if pair % 2 == 0 else reversed(METHODS)):
            order = ("java", "native") if (pair + METHODS.index(method)) % 2 == 0 else ("native", "java")
            for mode in ("cold", "warm") if pair % 2 == 0 else ("warm", "cold"):
                record = {"pair": pair + 1, "method": method, "mode": mode, "order": list(order)}
                for impl in order:
                    stdout, _, wall = run(command_for(method, mode, impl), out, env)
                    record[impl + "_wall_ns"] = wall
                    if mode == "cold":
                        parse_cold(stdout, base[method])
                        record["expected_result"] = str(base[method])
                    else:
                        record[impl + "_compute_ns"] = parse_warm(stdout, check[method])
                        record["expected_checksum_u64"] = str(check[method])
                samples.append(record)

    summary = []
    for method in METHODS:
        for mode in ("cold", "warm"):
            pairs = [row for row in samples if row["method"] == method and row["mode"] == mode]
            measure_key = "wall_ns" if mode == "cold" else "compute_ns"
            divisor = 1 if mode == "cold" else args.passes
            j = [row["java_" + measure_key] / divisor for row in pairs]
            b = [row["native_" + measure_key] / divisor for row in pairs]
            summary.append({"method": method, "mode": mode, "pairs": len(pairs),
                            "measure": "wall_ns_per_call" if mode == "cold" else "in_process_ns_per_pass",
                            "java_median_ns": statistics.median(j), "native_median_ns": statistics.median(b),
                            "java_range_ns": [min(j), max(j)], "native_range_ns": [min(b), max(b)],
                            "paired_median_java_over_native": statistics.median(a / c for a, c in zip(j, b)),
                            "native_faster_pairs": sum(a > c for a, c in zip(j, b))})
    peak_memory = measure_memory(out, env, args.memory_pairs, command_for, base, check)
    if sha(input_file) != input_hash or sha(generated) != generated_hash or sha(jar) != jar_hash:
        raise RuntimeError("Input or compilation artifacts changed during measurement")
    if any(sha(HERE / name) != digest for name, digest in source_hashes.items()):
        raise RuntimeError("Benchmark source changed during measurement")
    if any(sha(path) != binary_hashes[name] for name, path in all_binaries) or class_hashes != {
            path.name: sha(path) for path in classes.glob("*.class")}:
        raise RuntimeError("Executable or Java class files changed during measurement")
    metadata = {"platform": platform.system(), "os_release": platform.release(), "architecture": platform.machine(),
                "logical_cpus": os.cpu_count(), "python": platform.python_version(),
                "java": (java_v[1] or java_v[0]).splitlines()[:3], "javac": javac_v[0] or javac_v[1],
                "blood": blood_v[0], "reverse_jar_sha256": jar_hash}
    clang = env.get("BLOOD_CC") or shutil.which("clang" + suffix, path=env.get("PATH"))
    if clang:
        clang_v = run([clang, "--version"], out, env)[0].splitlines()
        metadata["clang_candidate_version"] = clang_v[0] if clang_v else "unavailable"
    report = {"format": 1, "passed_output_checks": len(samples) * 2,
              "methodology": {"order": "counterbalanced paired fresh processes", "file_cache": "not flushed; input generated once",
                              "compiler_cache": "not controlled", "vm_flags": "default; injected Java environment flags removed",
                              "native_flags": "--release --opt 3", "warm": "file load before timer; one-byte change/restore inside each iteration"},
              "settings": {"input_bytes": len(data), "seed": args.seed, "pairs": args.pairs,
                           "warmup_passes": args.warmups, "timed_passes": args.passes,
                           "requested_memory_pairs": args.memory_pairs},
              "metadata": metadata, "input_sha256": input_hash, "source_sha256": source_hashes,
              "generated_blood_sha256": generated_hash,
              "native_binary_sha256": binary_hashes, "java_class_sha256": class_hashes,
              "build_wall_ns": build, "base_results": base, "samples": samples, "summary": summary,
              "peak_memory": peak_memory}
    (out / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("All output checks passed.")
    print("Method         mode  Java ms/call  Blood ms/call  paired J/B  native wins")
    for row in summary:
        print(f'{row["method"]:14} {row["mode"]:5} {row["java_median_ns"]/1e6:12.3f} '
              f'{row["native_median_ns"]/1e6:13.3f} {row["paired_median_java_over_native"]:10.2f} '
              f'{row["native_faster_pairs"]:2}/{args.pairs}')
    if peak_memory["status"] == "measured":
        print(f'Peak resident memory (separate processes; {peak_memory["measurement_api"]})')
        print("Method         mode  Java MiB  Blood MiB  paired J/B  lower native")
        for row in peak_memory["summary"]:
            print(f'{row["method"]:14} {row["mode"]:5} {row["java_median_bytes"]/1048576:9.3f} '
                  f'{row["native_median_bytes"]/1048576:10.3f} {row["paired_median_java_over_native"]:11.2f} '
                  f'{row["native_lower_peak_pairs"]:2}/{args.memory_pairs}')
    else:
        print(f'Peak memory {peak_memory["status"]}: {peak_memory["reason"]}')
    print("Separate build, fresh-process and in-process timings with verified checksums: report.json")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, help="new directory for all local artifacts and report.json")
    parser.add_argument("--jar", help="built reverse JAR (default: unique reverse/build/libs/reverse-*.jar)")
    parser.add_argument("--blood", help="native Blood 0.0.23 executable")
    parser.add_argument("--java", help="HotSpot java executable")
    parser.add_argument("--javac", help="matching javac executable")
    parser.add_argument("--seed", type=int, default=417)
    parser.add_argument("--mib", type=int, choices=range(1, 9), default=4)
    parser.add_argument("--pairs", type=int, choices=range(3, 31), default=7)
    parser.add_argument("--memory-pairs", type=int, choices=range(16), default=3,
                        help="separate peak-resident measurement pairs per method/lane (0 disables)")
    parser.add_argument("--warmups", type=int, choices=range(1, 257), default=24)
    parser.add_argument("--passes", type=int, choices=range(1, 257), default=32)
    args = parser.parse_args()
    try:
        measure(args)
    except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
        sys.exit(f"Benchmark failed; no result report was certified: {error}")


if __name__ == "__main__":
    main()
