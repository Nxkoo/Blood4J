# Blood4J release history

| Milestone | Result | Evidence |
| --- | --- | --- |
| 1. Native calls | Windows DLL and Linux shared object, typed downcalls and recoverable traps | [Native contract](docs/phase-1.md) |
| 2. Binding generation | Clang declarations, Java source generation and Win64 signature checks | [Generator tests](bindgen/src/test/java/dev/nxkoo/blood/bindgen/AbiTest.java) |
| 3. Gradle integration | Plugin marker, package initialization, incremental builds and installed applications | [Consumer test](gradle-plugin/src/test/java/dev/nxkoo/blood/gradle/ConsumerTest.java) |
| 4. Byte slices | Read-only and mutable slices, array copy-back and native segments | [Measurement report](benchmarks/README.md) |
| 5. Distribution | One set of JARs for Windows and Linux, compatibility checks, signed staging and upgrade policy | [Contract suite](verification/Contract.java) · [Release procedure](docs/releasing.md) |
| 6. Java authoring (unreleased) | `scalar-v1` and `read-only-bytes-v1`, source/package export and standalone native execution | [Java-to-Blood guide](docs/java-to-blood.md) |

## Support boundaries

Version 1 targets Windows x64 and Linux x64 with glibc. A new platform requires a native runner, ABI fixtures, packaging tests and a documented minimum toolchain. A cross-compiled binary alone does not qualify.

## Future proposals

- macOS arm64 after the native test matrix is available.
- Strings and structures with explicit ownership, alignment and encoding rules.
- Java 17 and 21 through a separate JNI backend if a downstream application requires it.
- WebAssembly for portable workloads with a defined import and memory policy.
- Hot reload after the thread-exit hooks and library lifecycle can be isolated safely.
- Additional Java kernel profiles only when data layout, arithmetic semantics and native parity can be verified. [Architecture and conformance criteria](docs/java-to-blood-architecture.md) distinguish those future capabilities from the scalar profile.

These proposals are outside the 1.x compatibility guarantee.
