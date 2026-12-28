# Experimental byte-array equality comparison

Compare `Arrays.equals(byte[], byte[])` on HotSpot, its `equals-simd-v1` translation, and a native `mismatch-simd-tail-v1` baseline that returns `Arrays.mismatch(a,b) == -1`. The operation is defined for non-null read-only buffers. This benchmark uses synthetic, non-secret input and is not a constant-time comparison test.

Use Python 3.11+, Blood 0.0.23, a full JDK 25 and host linker tools. Build the candidate first with `./gradlew :reverse:jar` (Windows: `./gradlew.bat`). Pass explicit paths and choose a new output directory:

```sh
python benchmarks/reverse/equality/run.py \
  --frontend reverse/build/libs/reverse-1.2.0.jar \
  --java /path/to/jdk/bin/java --javac /path/to/jdk/bin/javac \
  --blood /path/to/blood --output equality-holdout --seed 8675309
```

Use `--qualify-only` to validate all three implementations without recording timing. Use a different seed for timing after qualification. No benchmark files come from outside the checkout.

The two native builds use the same Blood compiler and release `--opt 3` flags. The harness times already loaded data after one full untimed training pass and an additional untimed lead-in for each scenario. The largest first-byte and proper-prefix comparisons use more repetitions so their early-exit path is not measured over only a handful of calls. Both loops deliberately modify and restore the same byte positions and check every boolean against the expected outcome. Timings thus include caller-side bookkeeping, bounds checks and the checksum, not exclusively the kernel. File input, setup and untimed work are excluded from the per-call timer; whole-process wall time is recorded separately and includes them. Small early-exit comparisons are particularly sensitive to this overhead and runtime noise.

`report.json` records all raw samples, input/toolchain identity, medians and paired comparisons. A ratio greater than 1 favors the listed candidate; always inspect losses and variation as well. The default runs seven counterbalanced fresh-process groups. Scenarios are equal, first-byte mismatch, middle mismatch, last-byte mismatch and a proper prefix. This test does not establish a default selection or performance on every CPU, runtime, input distribution or application.
