# Building Blood4J

Use a 64-bit JDK 25 for Gradle. The runtime and generated bindings target Java 22. The Gradle wrapper pins 9.9.4. The compiler image uses Blood 0.0.23, build `304e45c1`, and verifies the [release archive](https://github.com/anomalyco/blood/releases/tag/v0.0.23) by SHA-256 (Linux x86-64: `22bc7b4896607dfc0d69dab91db54416b94367b81646e77d12054f682866ec9a`). The native code requires x86-64-v3. See the [upgrade verification](upgrade-0.0.23.md) for the tested runtime matrix.

## Windows x64

Install PowerShell 7, Visual Studio Build Tools with the x64 C++ workload, a Windows SDK, Clang, LLD and Docker Desktop with Linux containers. Build the compiler image once.

```powershell
docker build -t blood4j-compiler:0.0.23 scripts
.\gradlew.bat clean build
```

If LLVM is outside the path, set `BLOOD4J_LLVM_BIN` to the directory containing `clang.exe` and `lld-link.exe`. The Docker image runs the Linux compiler without network access. Blood emits LLVM IR for Win64. Clang parses the C header for both targets, and the plugin compares the Windows declarations with the exported IR signatures before packaging the DLL.

When the Blood manifest specifies `-march=x86-64-v3`, the Windows linker script compiles each shard with that same CPU target. It passes a fixed set of optimization flags to Clang. It never executes commands from the manifest.

The Gradle plugin compiles independent Win64 IR shards concurrently (up to four processes, capped by the configured Gradle worker count when the plugin is applied) and verifies their results before linking in manifest order. To reduce CPU/memory contention or diagnose an issue, set `blood4j.windowsCompilerWorkers` to an explicit value from 1 to 8. `1` is the sequential path. Standalone `scripts/link-windows.ps1` accepts the corresponding `-Workers` option. Worker width is an execution setting, not an ABI change.

For local incremental builds the plugin tracks actual compiler/linker executables, relevant environment and the fixed Windows import-library inputs in addition to the compiler banner/Docker image ID. The native compilation task still does not use Gradle's shared build cache; an installed linker or SDK is not a hermetic portable build environment.

## Linux x86-64

Use glibc, Bash, Clang 18, LLD and Blood 0.0.23. Provide `blood` and `clang` on the path. To use the compiler image instead, set `BLOOD4J_IMAGE=blood4j-compiler:0.0.23` for consumer builds. The low-level runtime tests use a separate native fixture. On Linux with Docker, prepare it before the build.

```sh
docker build -t blood4j-compiler:0.0.23 scripts
export BLOOD4J_IMAGE=blood4j-compiler:0.0.23
mkdir -p build/native
docker run --rm --network none --tmpfs /tmp:exec,size=2g \
  -v "$PWD/fixtures:/project/fixtures:ro" -v "$PWD/scripts:/project/scripts:ro" \
  -v "$PWD/build/native:/out" "$BLOOD4J_IMAGE" \
  bash /project/scripts/compile-fixture.sh /out
./gradlew build -PprebuiltFixture
```

## Plugin tasks

| Task | Output |
| --- | --- |
| `bloodDoctor` | Host, compiler and linker versions |
| `initBlood` | A starter package and a test, with overwrite protection |
| `compileBlood` | Native binaries, C header and Clang declarations under `build/blood4j/native` |
| `validateBloodAbi` | Checked canonical signatures under `build/blood4j/abi` |
| `generateBloodBindings` | Java sources under `build/generated/sources/blood4j/main` |
| `packageBloodNatives` | Platform resources and checksums under `META-INF/blood4j` |
| `bloodTest` | Results from the Blood package test suite |

The application build expects one self-contained package. Its `package.blood` name must match `moduleName`. Each exported name must be allowed by the package's FFI declaration. Keep sources and locked dependencies within `sourceDirectory`. Docker builds mount this directory read-only.

An implementation-only Blood edit still rebuilds native code and checks the raw Clang/Win64 declarations. If the validated ABI did not change, the canonical signature file and generated Java remain unchanged; Gradle can keep Java compilation up to date. Packaging follows the selected native binary and toolchain record, not unused LLVM shards. Changing a function signature updates the bindings instead. The ABI validation task is mandatory in the normal build, including when using separately built native inputs.

## Distribution

The separate source-to-native compiler is developed in `reverse`. See the [Java-to-Blood guide](java-to-blood.md) for its toolchain setup, native qualification and CLI distribution. It does not replace the plugin tasks above.

The default target is the current host. On Windows, select both targets to ship one application JAR.

```kotlin
blood4j {
    targets.set(listOf("windows-x86_64", "linux-x86_64"))
}
```

Run `./gradlew installDist` and distribute the entire directory under `build/install`. The application JAR carries the native resources. The runtime JAR is a separate dependency. A generated class loads only the matching host library. The Java runtime keeps it mapped until process exit because Blood registers native thread-exit callbacks.
