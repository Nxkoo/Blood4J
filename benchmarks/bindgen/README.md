# Binding generation and repeated native calls

This opt-in path keeps the original static bindings, including their attach/leave,
trap check, and transactional array-copy behavior. It only amortizes repeated
calls when requested explicitly.

```java
try (var calls = ByteOps.openSession()) {
    long count = calls.countNonZero(data);
    calls.invert(data);
}
try (var workspace = new dev.nxkoo.blood.ByteSliceWorkspace(1 << 20);
     var calls = ByteOps.openSession()) {
    long count = calls.countNonZero(workspace, data);
    calls.invert(workspace, data);
}
```

A grouped session is thread-confined and must be closed on the owning platform
thread. A call checks ownership/open state before invoking native code and checks
the trap record immediately afterward, even for a valid zero result. Do not call
the original static wrapper for the same library while its grouped session is
attached; use the session's typed method instead. A workspace is optional and
only adds a leading parameter to heap-array overloads. Its single-call lease
closes before the session; heap-array writes commit only after a successful trap
check. Native MemorySegment writes retain their existing immediate behavior.

Generator additions are deterministic. If a native zero-argument export already
maps to `openSession`, the session factory becomes `openSession$`; an exported
native zero-argument `close` remains unchanged in the static API and is named
`close$` inside the session to avoid conflicting with AutoCloseable. A generated
outer class named Session uses nested type `Session$`. The six-argument
`BindingGenerator.source(abi, module, packageName, className, typedSessions, workspaces)`
lets callers omit either new API; disable both for static-only source compatible
with the previous runtime API. Default static signatures and eager resolution
remain intact; large ABIs above 256 exports distribute static handle initialization
across eagerly initialized private holder classes to stay within JVM initializer
bytecode limits.

## Reproducible checks

Use the exact pinned portable Blood compiler and host linkers, JDK 22+,
Python 3.10+, and Gson 2.11.0. Build the existing bytes example with the normal
Blood4J pipeline to obtain its Clang AST, Win64 definition file and both native
libraries. Supply the **actual** build-native directory containing
`linux-x86_64.json`, `windows-x86_64.json`, toolchain records and native
libraries. No compiler identity is overridden.

1. Compile `GenerateProbe.java` with the candidate bindgen/runtime/Gson classes,
   and run it with the bytes-native directory and a new output class/resource
   directory. It validates both target ABIs and packages the actual native images.
2. Compile the generated `ByteOps.java`, `GroupedSessionProof.java` and
   `GroupedSessionBench.java` against the candidate runtime. Run
   `GroupedSessionProof` with `java --enable-native-access=ALL-UNNAMED`.
   It checks zero returns, trap recovery, byte-array rollback, native writes,
   workspace reuse, alias and busy-lease rejection, wrong-thread use/close,
   and session lifetime. The candidate runtime must include the typed session
   guard and ByteSliceWorkspace.
3. Run `python fixture.py NEW_DIR --clang <clang> --exports 192 --include-declarations 400`
   to generate an actual Clang JSON AST (primary C declarations plus included
   inline bodies), and a separate synthetic Win64 signature list. The latter
   scales the signature-verifier workload; it is **not** a linked binary.
4. Compile `AbiBench.java` with baseline and candidate bindgen/Gson classes on
   separate classpaths. The harness uses the same timed method-handle adapter
   for both, selecting static-only output on the candidate. The adapter lookup,
   output equality, canonical ABI checks, and hashes occur outside the
   measured sections.
5. Run `python run.py --fixture FIXTURE --baseline-cp BASELINE_CP --candidate-cp CANDIDATE_CP --grouped-cp GROUPED_CP --native-dll PORTABLE_BYTES_DLL_OR_SO --output NEW_JSON`.
   Both generator classpaths contain AbiBench and their respective bindgen/Gson.
   GROUPED_CP contains the generated probe, native resources, candidate runtime,
   and GroupedSessionBench. The session benchmark uses the same real
   `non_zero(int)` native export for one-shot static, grouped typed and manually
   guarded FFM calls. Every timed run validates its checksum; the report pairs
   fresh processes, alternates order, and preserves raw durations and hashes.

This is a synthetic large-ABI generator workload and a real but tiny native
function. It measures neither a full application nor general JVM performance.
Report losses and parity as well as wins; long native computations amortize FFI
overhead differently. A separate 1,800-export generation test compiles actual
generated Java, including grouped and workspace overloads, without loading a
fabricated native image.
