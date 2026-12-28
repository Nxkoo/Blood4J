# Write Java, execute Blood

`reverse` is a separate Blood4J module for Java-authored compute kernels. A full JDK parses and type-checks a `.java` file. Blood4J emits inspectable Blood source and a typed export description. For a native run, the pinned Blood compiler builds a host executable; that executable does not start Java or Gradle. No Java source, class files, annotation processors or application dependencies are executed during translation.

Use `build` when the JVM-free executable is the product. `run` is a convenience for experimentation, not the fast path for repeated calls. See the [architecture and expansion criteria](java-to-blood-architecture.md) before considering a larger migration.

Choose the output you need:

| Goal | Command | Result |
| --- | --- | --- |
| Inspect or version the translation | `export --output FILE` | Deterministic `.blood` source. |
| Continue in an ordinary Blood project | `export --package-dir DIR` | Blood library package with a manifest and explicit FFI export allow-list. |
| Try an input immediately | `run --method NAME --arg VALUE …` | Compile a native executable for that method, run it, and print its result. |
| Run repeatedly without invoking Java | `build --method NAME --output EXE` | Standalone host executable, accepting positional scalar inputs. |

Every command takes `--source` and `--class`. Use a fully qualified class name for packaged sources. Scalar inputs are signed decimal integers or `true`/`false`; the optional byte profile also accepts files. Use one `--arg` per input, in declaration order. Choose new output paths under an existing parent directory; outputs never overwrite existing files or directories.

## Example

Use the project's JDK 25 toolchain to build the CLI. The frontend type-checks against Java 22 and then applies the narrower profile below. The [sample](../examples/reverse/Score.java) advances an integer score in a loop. From the repository root, generate source and run it:

```sh
./gradlew :reverse:run --args='export --source examples/reverse/Score.java --class Score --output reverse/build/score.blood'
./gradlew :reverse:run --args='run --source examples/reverse/Score.java --class Score --method advance --arg 10 --arg 12'
```

The native result is `42`. On Windows use `./gradlew.bat` in PowerShell. `export` needs only a full JDK. `run` and `build` additionally require Blood 0.0.23 and its native linker toolchain. Pass an explicit executable using `--blood PATH` or set `BLOOD4J_BLOOD` to it. On Windows, use an x64 Developer PowerShell with the Visual C++ tools and a complete Windows SDK selected. Set `BLOOD4J_LLVM_BIN` if Clang is outside `PATH`. The reverse path uses a host Blood executable; it does not require Docker.

Create an installed CLI and build once for repeated execution:

```sh
./gradlew :reverse:installDist
reverse/build/install/blood4j-reverse/bin/blood4j-reverse build \
  --source examples/reverse/Score.java --class Score --method advance --output reverse/build/score
./reverse/build/score 10 12
```

On Windows, use `reverse/build/install/blood4j-reverse/bin/blood4j-reverse.bat` and output `reverse/build/score.exe`. Distribute the full CLI installation when using it on another machine. Distribute the built executable separately when the destination only needs to run the kernel and shares a compatible host/toolchain target. Running it needs no JVM; it still has the native target's operating-system and runtime dependencies.

Applications using a JDK can also use the library from local Maven staging:

```java
String blood = JavaToBlood.translate(Path.of("Score.java"), "Score");
JavaToBlood.Translation translated = JavaToBlood.compile(Path.of("Score.java"), "Score");
```

Import `dev.nxkoo.blood.reverse.JavaToBlood`. `compile` returns immutable export metadata, including the generated symbol and its Java parameter and result types. The module is staged as `dev.nxkoo.blood:reverse:1.2.0`; it was not part of the 1.1.0 release.

## Optional trusted AOT cache for repeated builds

Do not enable a cache if you do not trust its entire toolchain and filesystem. The default remains an uncached build. The optional `--cache-dir DIR` and `--cache-toolchain-id LOWERCASE_SHA256` must be supplied together for `build` or `run`; they are not accepted by `export`. Create a dedicated local directory first and make it private to your user (for example `mkdir -m 700 aot-cache` on Linux). On Windows use a directory whose ACL and ancestors cannot be modified by untrusted users. Do not use a shared, synchronized or network filesystem, or an untrusted cache copied from another machine. The cache does not execute its entry in place.

The toolchain identity is a **caller-maintained SHA-256 of an independently recorded manifest** of the selected, trusted native compiler, linker, Blood standard library/runtime and target SDK/sysroot files and their content hashes. Include toolchain configuration and implicit linker inputs; rotate this pin after any toolchain update. The Blood executable itself and its full version banner are always independently checked and hashed by Blood4J. Blood4J also incorporates the complete effective child environment, selected host/architecture, actual build flags, generated Blood source (including profile and entry), package manifest, and ordered Java ABI into a framed content key. Environment values are **only hashed**, not retained or printed. If your environment varies, reuse is conservatively missed.

For example, prepare a local manifest by enumerating the files in the exact selected toolchain roots and hashing them in a stable path order. The portable script below may be saved as `pin_toolchain.py` and executed with the actual, complete toolchain roots/files as arguments; it is a one-time toolchain qualification step, not part of the runtime or a dependency of Blood4J. Any implicitly selected input outside those roots must be added separately.

```python
from pathlib import Path
import hashlib
import sys

# Provide all actual input roots/files in argv, including the linker and SDK.
inputs = set()
for value in sys.argv[1:]:
    root = Path(value).resolve(strict=True)
    if root.is_dir():
        inputs.update(str(p.resolve(strict=True)) for p in root.rglob("*") if p.is_file())
    elif root.is_file():
        inputs.add(str(root))
    else:
        raise SystemExit("Cannot qualify a non-file linker input")
if not inputs:
    raise SystemExit("No toolchain files selected")
for name in sorted(inputs):
    with open(name, "rb") as source:
        sha = hashlib.file_digest(source, "sha256").hexdigest()
    print(f"{sha}  {name}")
```

For example, run `python pin_toolchain.py <BLOOD_INSTALL> <LLVM_INSTALL> <SDK_OR_SYSROOT> > trusted-toolchain.sha256` using the real selected roots rather than placeholder values; include additional linker/library tools if outside those roots. The manifest is your private local evidence and may contain filesystem paths. On Linux use `sha256sum trusted-toolchain.sha256` to get the pin; in PowerShell use `(Get-FileHash -Algorithm SHA256 -LiteralPath trusted-toolchain.sha256).Hash.ToLowerInvariant()`.

```sh
reverse/build/install/blood4j-reverse/bin/blood4j-reverse run \
  --source examples/reverse/Score.java --class Score --method advance \
  --cache-dir aot-cache --cache-toolchain-id "$PIN" --arg 10 --arg 12
```

On a hit, the entry's embedded key, bounded length and SHA-256 of the binary are checked while copying to a new private build path; the ordinary native executable validation still runs. The cache cannot authenticate an artifact if an attacker controls both the entry and its digest. An owner check, link restrictions and POSIX group/other-write checks are safeguards, not a hostile-filesystem sandbox or signed artifact store. On Windows the caller must configure a private ACL, including the ancestor directories; never grant untrusted writers access. A corrupted entry is rejected without rebuilding from or modifying it. Inspect and remove that invalid entry manually before trying again.

This cache admits at most 256 containers or orphan staging files, 1 GiB aggregate and 64 MiB native binaries. No automatic eviction or deletion of other entries occurs. The dedicated directory must support local file locks and atomic same-filesystem moves; a bounded publication lock serializes admission and a concurrent compiler either reserves a new, never-replacing content-address directory and atomically publishes its payload or uses the verified existing winner. Readers acquire the lock before copying the binary. A crashed publication can leave a bounded temporary file or an incomplete reserved directory; incomplete addresses are refused. Remove them manually when no cache operations are active. Unexpected files block new admissions. Preserve or delete the dedicated cache directory separately from exported executables. The Java API accepts the same explicit trusted directory and pin through `new NativeRunner(compiler, cacheDirectory, toolchainPin)`. `Kernel.cacheHit()` distinguishes a verified reuse from a cold build.

Caching skips a native compilation, not the Java source parsing/attribution, compiler identity validation, integrity checking or actual native process startup. For many calls with the same kernel, a standalone binary or a prepared `Kernel` still avoids more work. Measure those segments separately; a cache hit is not a claim that cold compilation or every JVM workload is faster.
## Language contract: `scalar-v1` (default)

- One ordinary top-level class with at least one `public static` kernel. A utility class may declare attributed `static final int/long/boolean` compile-time constant fields and one written, syntactically empty private no-arg constructor. Constants are inlined from javac attribution, not evaluated at runtime. Methods have scalar parameters and scalar returns (`int`, `long`, `boolean`). Static helpers in the same class are allowed; overloads and recursive call graphs are not. Public exports are named `j2b_<method>`.
- Initialized scalar locals, assignments, blocks, `if`/`else`, `while`, basic `for`, unlabeled `break`/`continue`, and `return`. Increment/decrement can be standalone, not embedded in expressions.
- Integer arithmetic, bit operations, signed/unsigned shifts, comparisons, short-circuit boolean expressions, conditional expressions and `int`/`long` casts. Operators are lowered for Java's wraparound, integer promotion and masked shifts. Division/remainder require a recognized nonzero integer constant instead of depending on native divide-by-zero behavior.
- Unsupported constructs fail with a source location where available. Examples include mutable or nonconstant fields, initializers, objects, arrays in this profile, `char`/`float`/`double`, generics, other constructors, exceptions, and external calls except explicitly listed intrinsics. Exact attributed `java.lang.Integer.numberOfTrailingZeros(int)` and `Long.numberOfTrailingZeros(long)` lower to native 32/64-bit operations, including the Java results 32/64 for zero. JVM/library I/O remains unsupported. The kernel does not gain access to the JDK at runtime. This is not a Java bytecode translator or a replacement for Gradle/JVM application startup.

The optional [scalar branchless profile](scalar-branchless.md) keeps the scalar language and ABI unchanged while selectively converting pure, complete assignment branches.

## Opt-in profile: `read-only-bytes-v1`

This profile adds non-null `byte[]` method parameters as read-only borrowed slices. Use `data.length` and read `data[i]` only in a statically tracked loop of the form `for (int i = 0; i < data.length; i++)` over that same array. Reads preserve Java's signed byte promotion. Array allocation, writes, aliases, reassigning the parameter, changing the induction variable inside the body, and array escape are not supported. Returns remain scalar. The Java API selects the profile with `JavaToBlood.compile(source, className, JavaToBlood.Profile.READ_ONLY_BYTES_V1)`.

Run the [byte sample](../examples/reverse/ByteStats.java) on an existing binary file:

```sh
./gradlew :reverse:run --args='run --source examples/reverse/ByteStats.java --class ByteStats --profile read-only-bytes-v1 --method countNonZero --arg @path/to/input.bin'
```

The managed CLI accepts a regular file up to 64 MiB; it passes a path and the native process reads the file. That is not a zero-copy Java heap binding. For a standalone executable made with `build`, pass the bare file path in the array argument position, without `@`. The native entry enforces the same file size limit and rejects non-regular files and link inputs. Each array parameter in a library export expands in place to a read-only pointer followed by its length; use the header generated by Blood to bind that exact ABI.

The supported subset still allows loops. Run code you trust and validate inputs before distributing an executable. CLI supervision bounds its own subprocesses; it is not a sandbox for arbitrary native code. An independently run executable has no Java launcher timeout.

## Verification

```sh
./gradlew :reverse:test :reverse:nativeTest :reverse:installDist
```

`:reverse:test` exercises the source frontend without invoking Blood. `:reverse:nativeTest` is an explicit native qualification gate; it requires the selected Blood compiler and linker and executes fresh rather than reusing a cached test result. Qualify each host independently before claiming native support there. A Windows test cannot establish Linux behavior, and a successful export alone is not native execution.

Use `:reverse:distZip` to package the CLI and `stage` to write the `reverse` library, sources and Javadoc to local Maven staging. For performance claims, compare the same validated kernel and input. Measure translation/compilation, process startup, boundary transfer (if any), and hot computation separately. A compiled scalar kernel is a candidate for isolated, compute-heavy validation work; this tool does not accelerate unrelated test setup, rendering, I/O or orchestration by itself.

The [reproducible byte-scan benchmark](../benchmarks/reverse/README.md) computes two ordinary Java kernels against both HotSpot and the translated native binaries, separates build time, fresh-process wall time and warmed in-process work, and publishes no hard-coded performance figures.

### Experimental byte-array mismatch

The optional profiles `mismatch-simd-v1` and `mismatch-simd-tail-v1` add strictly validated `java.util.Arrays.mismatch(byte[], byte[])` for declared read-only parameter pairs.
Choose a profile explicitly with the existing CLI `--profile` option or the Java API. The default remains unchanged.
See [experimental mismatch profiles](experimental-byte-mismatch.md) for the semantic contract, algorithm choices and performance caveats.

### Experimental byte-array equality

The explicit `equals-simd-v1` profile adds `java.util.Arrays.equals(byte[], byte[])` on the [non-null, immutable slices](#opt-in-profile-read-only-bytes-v1) of declared byte-array parameters. It is independent of the mismatch profiles: it returns only whether inputs are equal, not a differing index. Java `null`, other overloads and computed operands are outside the profile. Qualify the exact target and workload before choosing it; it is not used by default and is not a constant-time primitive.

The [reproducible equality comparison](../benchmarks/reverse/equality/README.md) verifies and times the same boolean operation using HotSpot, the native mismatch-tail profile with a boolean result, and the native equality profile.

### Windows native process containment

On Windows x64, the reverse launcher uses an unnamed private Windows Job
Object, with kill-on-close. The child is created suspended and assigned before
it is resumed, eliminating discovery/termination by recycled process IDs.
Only the intended standard handles are inherited; descendants remain within
the Job. Completion is established by both the root process handle and the
Job's active-member count, with bounded output draining. Timeout, oversized
output, or an orphan is an explicit failure followed by cleanup of the Job.
If Windows prevents nested Job assignment, the exact suspended child is
terminated and the launcher fails without a weaker fallback. Programmatic
Java callers should enable native access for their reverse module
(`--enable-native-access=ALL-UNNAMED` on the class path); the supplied
application launch scripts include it. Linux uses its existing launcher.
