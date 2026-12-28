# Changelog

## 1.2.0

### Java to Blood

- Add the separate `reverse` module to translate supported Java scalar and read-only byte kernels into inspectable Blood source, export a Blood package, run a kernel natively, or build a standalone host executable.
- Type-check source with the JDK before lowering it; reject unsupported constructs instead of silently interpreting or changing them. The standalone executable does not start a JVM.
- Preserve Java integer overflow, promotion, masked shifts, short-circuit booleans and the documented kernel ABI. Support attributed compile-time constants and selected intrinsics.
- Offer opt-in scalar branchless and read-only byte-array mismatch/equality profiles; the SIMD paths are workload-specific, not default or universal speedups.
- Offer an explicit trusted AOT cache with bounded admission and native artifact integrity checks. Contain Windows native child processes in a Job object.

### Blood to Java

- Add boolean ABI support and deterministic reverse-export binding names for the generated FFM bindings.
- Offer explicit bounded byte-slice workspace reuse for eligible repeated calls; ordinary calls retain their existing contract.
- Keep the plugin and runtime on the pinned Blood 0.0.23 toolchain and include the new reverse library in local Maven staging. Package the reverse CLI separately.

See the [Java-to-Blood contract](docs/java-to-blood.md) and [compatibility matrix](docs/compatibility.md). Version 1.2.0 is not a general JVM replacement; native kernel support and performance depend on the selected profile and platform.

## 1.1.0

- Build native libraries with pinned Blood 0.0.23 instead of 0.0.19. Rebuild application native libraries and generated bindings together.
- Record the checked compiler identity in binding sources and packaged manifests. An older or missing compiler record fails before packing.
- The runtime preserves the loader entry point for existing 1.0.x generated classes and their original 0.0.19 artifacts. It does not treat unrelated native compiler builds as interchangeable.

## 1.0.1

- Use the Blood target's x86-64-v3 settings when compiling Windows IR. Select the first LLVM executable on the configured path when multiple installations are available.
- Avoid allocating a list for a single byte slice and reuse the per-thread attachment marker. Session ownership and trap checks are unchanged.
- Vectorize the byte-counting example and add direct FFM and native C controls to the benchmark suite.

## 1.0.0

- Ship Windows x64 and Linux x64 libraries together. Reject mismatched target signatures, missing resources and corrupt binaries before loading.
- Check compiler and linker identities when deciding whether to rebuild a package.
- Support Java 22 and 25 applications built with JDK 25. The plugin was exercised on Gradle 9.2.0 and 9.9.4.
- Include sources, Javadoc, checksums and optional OpenPGP signatures in local Maven staging.

The runtime accepts manifest format 1 from 0.1.0 and 0.2.0. To rebuild an application, update the plugin version and run a clean build. The plugin selects the matching runtime.

## 0.2.0

- Add a portable byte-processing example and cross-platform tests for array copy-back, native buffers and two libraries in one JVM.
- Measure scalar calls, copied batches and borrowed memory with JMH.

## 0.1.0

- Compile Blood packages with Gradle and generate typed Java bindings from Clang declarations.
- Load packaged libraries through Java FFM and expose recoverable failures as `BloodTrapException`.
