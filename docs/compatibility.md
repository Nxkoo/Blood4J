# Compatibility

| Component | Tested configuration |
| --- | --- |
| Gradle consumer | 9.2.0 and 9.9.4 on JDK 25 |
| Java application | Java 22 and 25, classpath, platform threads |
| Windows | Windows 11 x64, LLVM 21.1.8, MSVC 14.50, Windows SDK 10.0.26100 |
| Linux | Ubuntu 24.04 x64, glibc 2.39, Clang 18 |
| Blood (portable build) | 0.0.23 Linux x86-64 compiler revision 304e45c1 (store vintage ce5d0f30) |

The compiler emits x86-64-v3 code. Check the virtual CPU as well as the physical one. The Windows build links the dynamic Microsoft C runtime. Linux binaries require glibc. macOS, musl, ARM and virtual threads are outside this matrix.

This matrix describes the existing Blood-to-Java path. The 1.2 [reverse compiler](java-to-blood.md#verification) has a separate host-native qualification gate and does not inherit platform coverage from a successful plugin or runtime test.

## Versioning

A major version covers the public Java API, the Gradle extension and the meaning of generated methods. A minor version may add mappings or tasks. Patch versions preserve the source and binary contracts. Upgrade the plugin and the runtime together.

Native manifest format 1 records module, target, compiler, normalized exports, ABI digest and binary SHA-256. Method descriptors and the expected ABI digest are embedded in the generated class. The loader verifies the metadata and binary before loading. The digest detects accidental mismatches. Authenticate artifacts separately.

To upgrade Blood, pin the archive digest and compiler revision together. Compare both targets' declarations and the Win64 IR. Check the trap buffer, thread hooks, integer widths and pointer conventions. Rebuild both examples and rerun the contract matrix before changing the supported version.

### Moving from 1.0.x

Use the 1.1.x plugin to compile with 0.0.23, regenerate bindings and rebuild both target libraries. The runtime still recognizes 1.0.x generated classes paired with **their original** 0.0.19 libraries. Swapping a 0.0.19 manifest for a 0.0.23 binding (or the reverse) is rejected before loading native code. The official Windows-host 0.0.23 compiler reports `5451f8f8`, not `304e45c1`. The portable pipeline builds the Linux binary and Win64 IR with the **Linux** compiler; it must not stamp its Windows DLL with the Windows-host compiler identity. Revisions outside these exact pins are not supported. Bindgen reads the real compiler output before writing a manifest.

Blood 0.0.23 moved the cache for temporary workspaces out of the checkout. Build scripts scope that cache to their temporary directory so repeated builds do not leave one cache per invocation.

## Diagnostics

| Symptom | Action |
| --- | --- |
| Missing native resource | Inspect the application JAR for the requested module and host. Rebuild with the target in `blood4j.targets`. |
| ABI or SHA-256 mismatch | Rebuild Java sources and native files from the same package. Remove stale intermediates with `clean`. |
| Cannot extract library | Set `-Djava.io.tmpdir` to a private directory where native libraries can be written and loaded. |
| Unsatisfied link | Check the architecture, UCRT or glibc, and any dynamically linked dependencies. |
| Platform thread required | Dispatch calls to an executor backed by platform threads. |
| Blood trap | Read `symbol()`, `code()` and the diagnostic message. A valid integer zero is a normal return value. |
| Unsupported ABI type | Add an exported wrapper using supported scalars or byte slices. |

## Java-to-Blood binding compatibility (1.2)

A Blood `bool` uses C `bool` (Clang's C11 spelling `_Bool`), not C `int`. Generated FFM descriptors and Java methods use `JAVA_BOOLEAN` and `boolean`. With the pinned portable compiler, Win64 IR returns `zeroext i1` and accepts `i1 zeroext`; bindgen rejects missing extensions or integer substitutions. This does not expand the list of supported compiler revisions.

The reverse export namespace is `j2b_`. Java wrapper names preserve the original method suffix, including internal underscores: `fooBar` becomes `j2bFooBar`, while `foo_bar` becomes `j2bFoo_bar`. An initial uppercase or underscore retains the prefix separator. Names do not change when more reverse exports are added. Ordinary Blood exports outside this namespace retain the existing snake-to-camel convention and reject collisions.

The same generated mixed boolean/integer fixture was called on Windows x64 / Java 25 and Linux x64 / Java 22 and 25, including all four boolean input pairs and a pair of methods with formerly colliding names. This fixture was not run on Windows Java 22.

## Manual bindings

Low-level calls to `BloodLibrary` require a descriptor that exactly matches the exported C signature. Use one session per thread and close it on that thread. Never nest sessions for the same library. Low-level callers must inspect the trap record immediately after each downcall. Generated methods handle this automatically.
