# Performance research and optimization gates

The objective is competitive native execution of supported Java-authored workloads, not a blanket claim that native code is faster than HotSpot. A fair comparison must report correctness, startup, warmup, steady-state throughput, peak resident memory, build time, and filesystem or boundary costs independently.

## Existing approaches and lessons

| Reference | Implication for Blood4J |
| --- | --- |
| [OpenJDK `ArraysSupport`](https://github.com/openjdk/jdk/blob/master/src/java.base/share/classes/jdk/internal/util/ArraysSupport.java) and [VM intrinsics](https://github.com/openjdk/jdk/blob/master/src/hotspot/share/classfile/vmIntrinsics.hpp) | The JVM has specialized vectorized array comparisons. Compare against the production API, not just a slow hand-written Java loop. A reverse intrinsic should match an attributed library symbol and preserve the exact return value and boundary semantics. |
| [LLVM loop and SLP vectorization](https://llvm.org/docs/Vectorizers.html) | Diagnose missed vectorization, use counted ranges and bounded tails where the language guarantees them, and test short and long inputs. Cost models and target CPUs matter; do not force every loop into SIMD. |
| [LLVM ThinLTO](https://clang.llvm.org/docs/ThinLTO.html) | Cross-unit optimization can improve generated calls, but evaluate compilation cost and holdout performance before enabling it. |
| [GraalVM Native Image](https://www.graalvm.org/latest/reference-manual/native-image/) and [PGO](https://www.graalvm.org/jdk25/reference-manual/native-image/optimizations-and-performance/PGO/) | AOT compilers benefit from closed-world analysis and representative profile data. Full Java support also requires explicit runtime, reachability and dynamic-feature semantics; a scalar kernel translator is not equivalent to a Java VM. |
| [JDK 25 Java command, AOT cache](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html) and [OpenJDK Leyden](https://cr.openjdk.org/~jrose/leyden/premain-design.html) | A trained HotSpot cache is a stronger alternative to default cold JVM startup. Include it as a separate comparator and disclose profile construction cost, not as the default JVM run. |
| [HotSpot GC tuning guide](https://docs.oracle.com/en/java/javase/25/gctuning/index.html) | Object allocation, memory retention and collection policy can affect footprint and latency. A kernel avoiding objects may have a smaller runtime, but an arbitrary Java application has different constraints. Measure rather than infer GC overhead. |
| [Blood performance guide](https://github.com/anomalyco/blood/blob/dev/docs/guide/perf.md) and [Blood benchmarks](https://github.com/anomalyco/blood-benchmarks) | Investigate the actually installed compiler's optimization flags, static proof/check diagnostics, PGO, LTO and native SIMD. The current upstream guide may describe features newer than a pinned release; verify locally. |
| [OpenJDK JMH](https://github.com/openjdk/jmh/) and [dead-code-elimination sample](https://github.com/openjdk/jmh/blob/master/jmh-samples/src/main/java/org/openjdk/jmh/samples/JMHSample_08_DeadCode.java) | Use independent forks, warmups, observable checksums and varied runtime inputs; never benchmark constant-folded work or alter one competitor's correctness constraints. |

## Promotion criteria

1. Keep the existing O3 reference and the unoptimized semantic frontend as independent correctness references.
2. Use the same source-level operation, runtime inputs, return/checksum, input ownership and bounds on both variants. Include null/exception behavior only in profiles that implement it.
3. Separate training inputs from unseen holdout inputs. Include equal, early, middle, late, prefix and differently aligned byte comparisons; include small, medium and large working sets.
4. Compare on the same host with counterbalanced forks. Keep cold process timing distinct from warmed compute and peak process memory. Do not promote results recorded under materially different load or toolchains.
5. Require native output verification, repeated improvement across the intended workload, negative controls, and platform gates before automatic selection. Keep uncertain CPU-specific or input-specific optimizations opt-in. Report losses as well as wins.
6. Preserve backward compatibility and explicit unsupported constructs. A successful benchmark cannot override a failed semantic or ABI gate.

The reproducible byte benchmark lives in [`benchmarks/reverse`](../benchmarks/reverse/README.md). Future wider language/runtime work is tracked in the [architecture](java-to-blood-architecture.md), not implied by benchmark wins.
