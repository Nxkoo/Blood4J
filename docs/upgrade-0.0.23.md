# Blood 0.0.23 compatibility check

**Scope:** Blood4J 1.1.0, x86-64, two shipped example libraries. Qualification was performed locally, not in hosted CI. These results are not a general guarantee for other compiler revisions.

## Compiler and ABI

- [Official release](https://github.com/anomalyco/blood/releases/tag/v0.0.23): the Linux x86-64 archive is 134,322,005 bytes; SHA-256 `22bc7b4896607dfc0d69dab91db54416b94367b81646e77d12054f682866ec9a`.
- The Linux archive reports `blood 0.0.23 (#304e45c1, store vintage #ce5d0f30)`. This is the compiler for the Linux shared object **and** the Win64 IR compiled/linked by Clang 21.1.8, LLD 21.1.8, MSVC 14.50.35717 and Windows SDK 10.0.26100. The published OS-specific toolchain binaries do not share a build identifier.
- The [tagged embedding source](https://github.com/anomalyco/blood/blob/v0.0.23/compiler/llvm/ffi/cdylib_embed.blood) still specifies five thread/trap hooks and a 1 KiB thread-local error message. The Win64 build compared the actual emitted exports against the Clang declarations; the Linux runtime was exercised, not merely cross-compiled.
- The official native Windows-host executable independently reported `#5451f8f8` (same vintage). A separate Windows-host DLL passed the four low-level probes (lifecycle, missing symbol/path, trap/recovery and concurrency). This does **not** change the portable build's compiler pin.

## Executed checks

| Runtime | Platform | Portable application contract |
| --- | --- | --- |
| Java 22.0.2+9 | Windows 11 x64 | Passed |
| Java 25.0.2+10 | Windows 11 x64 | Passed |
| Temurin 22.0.2+9 | Ubuntu 24.04 Linux x64 container | Passed |
| Temurin 25.0.5.1+2 | Ubuntu 24.04 Linux x64 container | Passed |

The same portable JARs were tested on all four combinations. Bundle SHA-256 values from that run:

```text
3463791202c7a947f67cf9d5d97332acfe0804ee45e3cced1ee5a079e6fa7643  lib/bytes.jar
5827e07f61002249bedd0b1166c258c0da1782148d0438e39ccdf83af1e3f83a  lib/hello.jar
215721c1b0d591c738dabe5b39a53b4e855676722545a0e72fb1c36914b4f1de  lib/runtime.jar
```

The contract loads both libraries, runs 4,000 recovered bounds traps across eight platform threads, checks 214 inputs with copied arrays and borrowed segments, and runs 20,000 copied calls (0 B growth in the observed direct-buffer pool). It distinguishes a valid zero result from a trap. Old 1.0.1 application/native JARs also passed their original contract with the new runtime on Windows Java 25.

Gradle 9.9.4 built and staged the plugin from source. All 14 JUnit cases passed (no skips), including a Gradle TestKit consumer starting with an empty project, cache reuse, building an installed application and rejecting mismatched compiler metadata before native load. No hosted CI run is implied. An isolated Gradle 9.2.0 consumer also built and ran its generated binding, returning the expected value (42).

## Performance smoke (exploratory)

Seeded 1 MiB byte count; the same DLL and deterministic input were used for Java bindings and the C control. Windows 11 x64, Ryzen 5 8500G, JDK 25.0.2, one benchmark thread, process affinity `0x4`. JMH used two forks, each with three 200 ms warmups and five 250 ms measurement iterations; C ran ten batches separately. Each harness checked results before or during measurement. [Raw numeric samples](../benchmarks/upgrade-0.0.23.csv) contain no host paths.

| Path | Median µs per call | Observed range µs |
| --- | ---: | ---: |
| Java loop | 349.5 | 340.1–387.8 |
| Generated binding, borrowed native segment | 105.2 | 103.8–182.5 |
| Generated binding, copied Java array | 357.8 | 343.2–472.7 |
| Direct FFM, long-lived session | 238.1 | 128.8–1602.5 |
| C control, optimized loop | 257.1 | 130.6–443.0 |

This shared machine ran other work during sampling; the direct-control spread in particular is large. This checks the benchmark is usable with the new ABI, not a release speedup claim. It does not measure start-up, native compilation or an application's total latency. Historical 0.0.19 results were not collected in this run.

## Reproduce

1. Follow [Building Blood4J](building.md) to build the pinned Docker image, then run `gradlew build stage`.
2. On Windows run `scripts/verify-portable.ps1 -Java22Home <22-runtime-home>` with a JDK 25 set in `JAVA_HOME`.
3. Copy `build/contract` unchanged to Ubuntu and run `bash verification/run-linux.sh build/contract` on Java 22 and 25. It checks the exported bundle's SHA-256 before execution.
4. For benchmarking, [use the seeded benchmark](../benchmarks/README.md); do not treat historical Blood 0.0.19 measurements as current numbers.
