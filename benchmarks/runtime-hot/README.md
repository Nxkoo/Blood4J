# Runtime hot-path benchmark

The executable harness compares two BloodLibrary implementations using **the same qualified mathops native fixture**. It does not substitute a synthetic C library, omit trap checks, measure only startup, or claim Java heap allocations from wall time.

Compile the exact same RuntimeHotBenchmark.java against each runtime implementation in separate output directories using JDK 25 with --release 22. For example, in PowerShell, with variables pointing to separate checkouts and empty output directories:

    javac --release 22 -d $BASE_CLASSES @(Get-ChildItem "$BASE/runtime/src/main/java" -Recurse -Filter *.java | Select-Object -ExpandProperty FullName) benchmarks/runtime-hot/RuntimeHotBenchmark.java
    javac --release 22 -d $CANDIDATE_CLASSES @(Get-ChildItem "$CANDIDATE/runtime/src/main/java" -Recurse -Filter *.java | Select-Object -ExpandProperty FullName) benchmarks/runtime-hot/RuntimeHotBenchmark.java

Then run the same JDK and fixture for both:

    python benchmarks/runtime-hot/run.py --baseline-classpath $BASE_CLASSES --candidate-classpath $CANDIDATE_CLASSES --baseline-id BASE_COMMIT --candidate-id CANDIDATE_COMMIT --dll $FIXTURE_DLL --out $NEW_EVIDENCE_DIR

Use the platform-appropriate library from the native test suite (mathops.dll or libmathops.so). Build and qualify it first; do not silently swap compilers or libraries between variants. Use an idle machine, avoid unrelated timed work, and preserve raw evidence.

The harness isolates repeated binding, combined attachment and binding, one attachment per raw downcall, scoped bound/checked raw calls, and recovered traps. Every call's result (and every trap's symbol, code and thread-local diagnostic) is checked. Each fresh process uses three warmup samples and three separately timed samples, reporting the median. Pair order alternates for each lane and the input seeds are identical in each pair. The runner requires at least seven process pairs per lane.

Read both median per-variant timings and median of paired speedups; they need not agree under variability. A gain in repeated method-handle binding does not establish a gain in large native kernels or in already-bound callers. Do not promote a default change based on isolated wins while other measured workloads regress.
