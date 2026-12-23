# Counting nonzero bytes

For the 1 MiB input, the main cost of the original borrowed-buffer call was the counting loop. Replacing that loop also helped when the exact same DLL was called from a C executable with no JVM. The cost of moving a Java array across the boundary is a separate question.

## Results

Median microseconds per 1 MiB input. The repeat restricted the benchmark processes to logical CPUs 2 and 3. Each cell is the median of ten JMH iteration scores. Lower is better.

| Method | All CPUs | Repeat (0xC) |
| --- | ---: | ---: |
| Java loop | 384 | 388 |
| Generated binding, original loop | 631 | 521 |
| Generated binding, optimized loop | **196** | **210** |
| Prepare a segment, copy and call | 339 | 346 |
| Generated binding with a Java array | 1,368 | 368 |
| Direct FFM, original loop | 506 | 1,943 |
| Direct FFM, optimized loop | 94 | 254 |

The generated calls above use the same Blood4J 1.0.1 runtime and the same DLL. The original loop is preserved as [checked_count](src/main/blood/reference.blood). Both generated methods use the same descriptor, trap handling and input buffer.

The [1.0.0 binary](baseline-1.0.0.md) was also measured separately in this comparison. Its borrowed-buffer medians were 525 and 626 µs. The [raw scores](comparison.csv) include both versions, all sizes, error estimates and JVM allocations. Individual forks varied considerably on this shared machine. Subtracting the direct FFM time from the generated time would give an unreliable estimate of wrapper cost.

## What changed

The old Blood loop emitted a checked addition and a branch per nonzero byte. The optimized counter sums a zero or one per element. Its only accumulator is bounded by the input length, which fits in a signed 64-bit integer. Wrapping arithmetic is local to this function. Win64 compilation now honors the x86-64-v3 CPU target in Blood's IR manifest. The resulting loop uses vector byte comparisons and packed additions.

An empty borrowed slice took a median 130 ns through the generated method, including thread attachment, trap checks and cleanup. The direct FFM control kept a session open and took 37 ns including the trap check. Reusing the thread marker and avoiding the list for a single slice removed about 112 bytes of measured Java allocation on this empty call. The timings do not establish an improvement for empty calls.

If the data is already in a Java array, measure the entire operation. The copy path varied from much slower than Java to roughly tied. For repeated operations, keep data in a native segment when the surrounding application already uses native memory.

## Without Java

The [native control](native/count.c) calls both exports in the same DLL from C. It checks every output and trap state and alternates which loop runs first. The input is the same 1 MiB byte sequence used by JMH.

| Median across ten batches | Original | Optimized |
| --- | ---: | ---: |
| [All CPUs](native/unrestricted.csv) | 1,230 µs | 357 µs |
| [CPU mask 0xC](native/affinity-0xc.csv) | 1,749 µs | 471 µs |

These are wall-clock samples taken separately from JMH under different system load. Compare the two loops within each run. The C control shows that the loop improvement survives removal of the Java bridge.

## Reproduce

Windows 11 x64, Ryzen 5 8500G, JDK 25.0.2, Clang 21.1.8, Blood 0.0.19 and JMH 1.37. One benchmark thread, two forks, three warmups and five measurements per fork. Data comes from `new Random(417).nextBytes(...)`.

From the repository root, with [build prerequisites](../docs/building.md) installed, use PowerShell 7.

```powershell
.\gradlew.bat -p benchmarks installDist
$filter = '.*Benchmark\.(arrayCopy|borrowed|checkedLoop|direct|directChecked|javaLoop|prepareAndCall)$'
& "$env:JAVA_HOME\bin\java.exe" --enable-native-access=ALL-UNNAMED `
    -cp "benchmarks/build/install/benchmarks/lib/*" org.openjdk.jmh.Main $filter `
    -p size=0,1024,65536,1048576 -bm avgt -tu us -f 2 -wi 3 -w 200ms `
    -i 5 -r 250ms -prof gc -foe true -rf json -rff comparison.json
.\benchmarks\native\run.ps1
```

For the affinity repeat, use a dedicated shell with mask `0xC`, size `1048576`, warmups of 250 ms and measurements of 350 ms. The [historical report](baseline-1.0.0.md) also covers throughput, first-call latency and the cost of one downcall per byte.
