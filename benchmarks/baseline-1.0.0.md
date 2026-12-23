# Blood4J 1.0.0 measurements

One thread, Windows 11 x64, AMD Ryzen 5 8500G, JDK 25.0.2, Blood 0.0.19, Clang 21.1.8 and JMH 1.37. The machine was also running builds during parts of the measurement. Treat the numbers as a local baseline. The [full table](results.csv) includes throughput, the 99.9% error estimates and Java allocations per operation.

Mean time in microseconds per input, rounded to three decimals.

| Bytes | Java loop | Blood per byte | Array copy | Native buffer | Prepare and call |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 0 | 0.001 | 0.001 | 0.205 | 0.095 | 0.256 |
| 1,024 | 0.430 | 81.060 | 1.306 | 1.037 | 0.968 |
| 65,536 | 29.005 | 5,904.351 | 38.336 | 45.164 | 48.293 |
| 1,048,576 | 426.677 | 100,638.763 | 887.145 | 641.188 | 1,179.012 |

The Java loop had the lowest mean latency for all nonempty inputs. At 1 MiB, a single call on an existing native buffer took about 0.64 ms. One scalar call per byte took about 101 ms. For this operation, keep Java data in Java. If the operation must run in Blood, transfer a batch.

The two empty loops perform zero downcalls. The array path copies from the Java heap. The borrowed path reuses a populated native segment. The last column includes allocation, copy, call and arena cleanup. JMH's GC profiler observes Java allocation, not all memory used by native code.

Each steady-state case used two forks, three 300 ms warmups and five 300 ms measurements per fork. A separate single-shot test measured the first call on 1 KiB across five fresh JVMs, including class initialization, extraction and linking. Its mean was 135.9 ms, excluding JVM startup.

## Reproduce

Use the [build prerequisites](../docs/building.md). Run the following commands from the root on Windows.

```powershell
.\gradlew.bat -p benchmarks installDist
.\benchmarks\build\install\benchmarks\bin\benchmarks.bat -foe true -prof gc -rf json -rff results.json
```

For these historical measurements, check out tag `v1.0.0`. The corresponding Linux launcher is `benchmarks/build/install/benchmarks/bin/benchmarks`. Use an idle machine and compare runs with the same CPU, JVM flags and compiler revisions.
