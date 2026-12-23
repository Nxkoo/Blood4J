# Native embedding contract

The runtime binds five hooks supplied by Blood 0.0.19. The [native fixture](../fixtures/blood/mathops/src/math.blood) also exports `add` and `element_at` for the low-level tests.

| Hook | When it is used |
| --- | --- |
| `blood_thread_enter` | Attach the current platform thread. |
| `blood_cdylib_last_trap` | Check the thread's trap record immediately after a call. |
| `blood_last_trap_code` | Identify a trapped operation. |
| `blood_last_trap_msg` | Copy the message before another call changes the thread-local buffer. |
| `blood_thread_leave` | Release the session's native thread state. |

A failed bounds check and a successful sum can both return zero. The [probe](../runtime/src/test/java/dev/nxkoo/blood/NativeProbe.java) checks both outcomes, takes a snapshot of the error and calls the same library again. A separate test runs 500 failures and recoveries on each of eight threads. Each worker checks the index in its own exception.

The JUnit harness starts one JVM per scenario with a 45-second timeout. It checks the exit status and the final success marker. A VM crash fails the scenario. The runtime does not attempt to recover from arbitrary native faults.

On Windows, Blood emits LLVM IR for the MSVC target. The build checks the manifest, verifies SHA-256 for each input and links against the dynamic Microsoft CRT. The generated binding path also checks the exported Win64 IR signatures against the C declarations parsed for each target.

See the upstream [FFI guide](https://github.com/anomalyco/blood/blob/dev/docs/guide/ffi.md) and [embedding implementation](https://github.com/anomalyco/blood/blob/408777ef2fc17fc285a18f0c6c8a6479e03aefd1/compiler/llvm/ffi/cdylib_embed.blood).
