# Java-to-Blood architecture

## The contract today

The primary artifact is a native executable built from supported Java source. It has a build-time JDK dependency but no JVM or Gradle dependency at execution time. It is an ahead-of-time path for the documented source profile, not a JVM emulator, general Java compiler, bytecode translator, or plug-in replacement for another AOT tool.

1. **Attribute.** A restricted `JavacTask` parses the source, resolves names and types, and rejects Java compile errors without running annotation processors or application code.
2. **Lower.** The compiler validates `scalar-v1` or the opt-in `read-only-bytes-v1` before returning output. It lowers the attributed tree into Blood, making Java-specific behavior explicit, including integer promotion, wrapping arithmetic, masked shift counts, and signed byte loads within proven array bounds. It emits a typed public method table alongside source. There is no standalone IR optimizer yet.
3. **Build.** The native runner prepares a temporary Blood package and invokes the pinned Blood toolchain for the current host. `build` gives ownership of the executable to the caller. `export` exposes the generated source/package without running the linker.
4. **Verify.** Frontend tests check rejection and source stability. The native gate compares the real Blood executable to the JVM on deterministic edge cases and seeded inputs. A passing source test, a successful build, and equivalent results are separate checks.

## What a wider Java implementation would require

| Step | Design work | Readiness check |
| --- | --- | --- |
| More compute per compilation | Add a typed, testable IR and closed-world lowering. Define when inlining, constant folding and dead-code elimination preserve arithmetic, evaluation order, failure behavior and termination. Do not duplicate optimization that Blood already performs well. | Compare unoptimized and optimized outputs with the JVM, then identify a measured improvement. |
| Work on more data | Extend the initial read-only byte profile to more primitive buffers or writes only with specified length, bounds, aliasing and ownership. Keep allocation and data-copy costs explicit. | Differential tests include empty, boundary, overlapping and large buffers; measure a whole workload against its current implementation. |
| Represent more language behavior | Specify exception propagation and cleanup before adding mutable objects. Define one class model covering initialization, dispatch, identity and boxing. | Expand conformance fixtures by behavior, not by number of syntax forms accepted. Where a construct is not supported, reject it. |
| Run applications | Define the runtime and memory model, garbage collection and threading, then deliberately add JDK APIs and platform services. Decide how reflection, class loading and native calls fit a closed-world build. | Demonstrate useful applications on each claimed host, with resource and semantic regressions tracked. This is substantially larger than adding Java syntax. |

## The performance decision

Measure native cold startup without Gradle or JVM, cold JVM startup, warmed JVM and repeatedly invoked native kernels. Compare equivalent outputs on the same inputs and host. Report compile time, output size, per-process overhead, memory, useful work, data movement, and run-to-run variance separately. A native CLI spawned once per tiny operation can lose to a running JVM, even if its kernel is fast. A long-lived JVM can use profile-guided JIT optimization and already provides the Java runtime and libraries; the standalone binary is a tradeoff, not a promised speedup.

The first useful integration is an isolated compute batch with enough work to amortize process and data costs, a JVM implementation that acts as the oracle, and a path back to the current implementation. Do not swap a full application or quality gate on a microbenchmark alone.
