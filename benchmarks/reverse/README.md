# Java-authored AOT versus HotSpot: byte scan

This benchmark measures two ordinary Java functions from [ByteScan.java](ByteScan.java): nonzero count and a signed byte sum. Blood4J translates the **same source checked by javac** using `read-only-bytes-v1`. The harness generates its own 4 MiB byte fixture from a fixed seed. It does not use application data or require an existing benchmark result.

## Run

Use Python 3.10+, a full HotSpot JDK 25, Blood 0.0.23 and the host native linker tools. On Windows use an x64 Developer PowerShell; if needed set `BLOOD4J_LLVM_BIN` to the LLVM executable directory. From the checkout root:

```sh
./gradlew :reverse:jar
python benchmarks/reverse/run.py --output benchmarks/reverse/build/sample-1
```

Use `./gradlew.bat` on Windows. The output path must be new. `--jar`, `--blood`, `--java` and `--javac` select explicit tools. `--pairs 7 --memory-pairs 3 --mib 4 --warmups 24 --passes 32 --seed 417` are the defaults. For a qualification replay, use the same seed and settings and compare input, source and generated Blood hashes in each report. `python -B -m unittest discover -s benchmarks/reverse` checks the independent Python oracle and parser.

## Exactly what is measured

| Lane | HotSpot | Native Blood |
| --- | --- | --- |
| Fresh process, warmed filesystem | Start `java`, load the byte file, call a javac-compiled kernel, print its result, exit. | Run the standalone executable produced by `ReverseCli build`, load the same file, call its translated kernel, print its result, exit. No JVM or Gradle is involved in this native run. |
| Warm computation | One fresh process reads the file and performs untimed warmups; `System.nanoTime()` encloses measured passes. | A separate native benchmark entry calls the unmodified exported Blood kernels; `std.sys.Clock.now()` encloses the same passes. |
| Peak resident memory | Same cold and warm commands, separate untimed launches. | Same cold and warm commands, separate untimed launches. |

In the warm lane a deterministic byte is changed and restored on each pass; the result influences the next index and an unsigned 64-bit rolling checksum. This makes the workload observable and reduces repeated-input optimizations. Both sides perform the same number of scans and bookkeeping operations. File load, startup and warmup are outside the in-process timer. It measures elapsed time, not hardware CPU cycles. The warm Blood wrapper in [native-warm.blood](native-warm.blood) contains only input setup, timing, and bookkeeping; the two actual scan functions come from the Java-to-Blood export.

The Python outer runner independently computes the original count/sum and the expected warm checksum. It rejects bad results or malformed timing output. Every implementation/method/lane runs in each of seven pairs by default, alternating order. `report.json` stores raw wall timings, in-process measurements, paired median ratios, ranges and wins; faster means lower time. A ratio greater than 1 for Java/Blood favors native. It also stores toolchain version strings, OS and architecture, synthetic input/source/translated-source/native-artifact SHA-256 hashes, and **separate** build durations. There is no fixed expected speedup.

### Memory lane

Memory collection starts only after every timing sample. By default each method and lane runs three additional counterbalanced pairs (24 extra processes total); `--memory-pairs 0` disables it. Windows (CPython) reads the terminated process's actual retained Win32 handle with `GetProcessMemoryInfo(PeakWorkingSetSize)`. Linux uses GNU `/usr/bin/time`'s maximum resident set size (`%M`, KiB converted to bytes). Other platforms or a missing Linux GNU time binary explicitly report `unavailable`, not a zero. A failed memory measurement, nonzero process exit, or wrong result/checksum fails certification.

The `peak_memory` section of `report.json` records the API and metric, per-run peak bytes, exact successful exit code and verified integer result or unsigned checksum, medians/ranges and paired memory ratios. It collects **no timing samples**. This is a whole-process resident high-water mark including code, stacks, shared pages, data mappings and runtime overhead; it is **not** total or live heap allocation, RSS summed across a process tree, reserved virtual memory or GC activity. Compare only within the same host/metric. Distinct OS memory accounting and page residency make cross-platform absolute comparisons inappropriate. A Java-over-native ratio above 1 indicates a lower native peak; differences need not imply fewer allocations.

The compiler/build cache is not controlled; compilation timings are wall time for the commands shown in `run.py`, not clean-cache measurements. The input file is generated once and filesystem caches are not flushed. No Gradle invocation or JVM bootstrap is included in the warm compute timers. The default HotSpot VM is allowed to use its own JIT optimizations; externally injected Java option variables are removed. The native builds use release optimization (`--opt 3`).

These two kernels do not represent a general Java application or establish universal superiority over a JIT, other AOT compilers, or specialized Java library intrinsics. Different CPUs, larger working sets, allocation, I/O, JDK behavior and data placement can reverse the result. Report losses, parity and variance as well as wins, and separately validate a whole application workload before replacing its implementation.
