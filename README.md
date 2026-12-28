<p align="center">
  <img src="docs/assets/blood4j.svg" width="100%" alt="Blood4J — Native Blood and Java interoperability">
</p>

<p align="center">
  <a href="https://github.com/Nxkoo/Blood4J/actions/workflows/verify.yml"><img alt="Build and tests" src="https://github.com/Nxkoo/Blood4J/actions/workflows/verify.yml/badge.svg?branch=main"></a>
  <a href="https://github.com/Nxkoo/Blood4J/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/Nxkoo/Blood4J?color=e14855&amp;label=release"></a>
  <a href="LICENSE"><img alt="Apache 2.0" src="https://img.shields.io/badge/license-Apache_2.0-48515c"></a>
</p>

<p align="center">
  <a href="#quick-start">Quick start</a> ·
  <a href="#installation">Installation</a> ·
  <a href="examples">Examples</a> ·
  <a href="docs/compatibility.md">Compatibility</a> ·
  <a href="benchmarks">Benchmarks</a>
</p>

Blood4J turns [Blood](https://github.com/anomalyco/blood) exports into typed Java methods. Its Gradle plugin compiles the native code, checks the ABI with Clang and packages the libraries in your application JAR. Calls use Java's Foreign Function & Memory API.

Blood4J 1.2 adds the reverse direction: [write a Java kernel, export Blood source, or build a standalone executable](docs/java-to-blood.md). It supports strict scalar and read-only byte-kernel profiles. It is not a compiler for arbitrary Java applications, a bytecode translator, or a replacement for the entire JVM.

**Write one function in Blood.**

```blood
@export("add")
pub fn add(a: i32, b: i32) -> i32 { a + b }
```

**Call it from Java.**

```java
int answer = MathOps.add(20, 22);  // 42
```

## Quick start

Build with JDK 25 and Gradle 9.2–9.9. Run the application on Java 22 or later. The [build guide](docs/building.md) covers LLVM, Docker and the Windows SDK.

<details open>
<summary><b>Windows x64</b> · PowerShell 7</summary>

```powershell
git clone https://github.com/Nxkoo/Blood4J.git
cd Blood4J
docker build -t blood4j-compiler:0.0.23 scripts
.\gradlew.bat -p examples/hello run
```

If Clang and LLD are outside your PATH, set `$env:BLOOD4J_LLVM_BIN` to the directory containing both executables.

</details>

<details>
<summary><b>Linux x64</b> · glibc</summary>

With Blood 0.0.23 and Clang 18 on your PATH, run the same example.

```sh
git clone https://github.com/Nxkoo/Blood4J.git
cd Blood4J
./gradlew -p examples/hello run
```

</details>

The [hello application](examples/hello) prints `42`. The [bytes application](examples/bytes) shows how to pass arrays and native memory to Blood.

### Java to Blood

With a full JDK and the pinned native toolchain, build the standalone kernel in the repository example:

```sh
./gradlew :reverse:installDist
reverse/build/install/blood4j-reverse/bin/blood4j-reverse build \
  --source examples/reverse/Score.java --class Score --method advance --output reverse/build/score
./reverse/build/score 10 12
```

The executable prints `42`. It does not start the JVM. On Windows, use the installed `.bat` launcher and an `.exe` output path. The [reverse compiler guide](docs/java-to-blood.md) explains required tools, supported Java constructs, source/package export, and the optional native profiles. The installed CLI itself needs a full JDK to translate Java; only the compiled kernel is JVM-free.

## Installation

Download the [local Maven repository for 1.2.0](https://github.com/Nxkoo/Blood4J/releases/download/v1.2.0/Blood4J-1.2.0-maven.zip) and its [SHA-256 checksum](https://github.com/Nxkoo/Blood4J/releases/download/v1.2.0/Blood4J-1.2.0-maven.zip.sha256). Verify the archive, then extract it into `vendor/blood4j` in your project. The directory should contain `dev/nxkoo/blood`. To use the version from a source checkout, run `./gradlew stage`, use `build/staging`, and match `gradle.properties` to the version in your consumer build.

This release uses Blood 0.0.23. Rebuild native libraries and generated bindings together. The [1.0.1 archive](https://github.com/Nxkoo/Blood4J/releases/download/v1.0.1/Blood4J-1.0.1-maven.zip) remains available for Blood 0.0.19. Use matching plugin, bindgen and runtime versions.

In `settings.gradle.kts`, make the plugin and its runtime available to Gradle.

```kotlin
pluginManagement {
    repositories {
        maven { url = uri("vendor/blood4j") }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        maven { url = uri("vendor/blood4j") }
        mavenCentral()
    }
}
```

In `build.gradle.kts`, choose the package and class name for the generated bindings.

```kotlin
plugins {
    application
    id("dev.nxkoo.blood") version "1.2.0"
}

application { mainClass.set("demo.Main") }
tasks.withType<JavaCompile>().configureEach { options.release.set(22) }

blood4j {
    moduleName.set("mathops")
    packageName.set("demo.bindings")
    className.set("MathOps")
}
```

Run `./gradlew initBlood` to create the starter package in `src/main/blood`. It exports `add`. Create `src/main/java/demo/Main.java` and run `./gradlew run`.

```java
package demo;

import demo.bindings.MathOps;

public class Main {
    public static void main(String[] args) {
        System.out.println(MathOps.add(20, 22));
    }
}
```

## Passing data

A Blood function named `count_non_zero` becomes `countNonZero`. For byte slices the generator creates two overloads, one for Java arrays and one for native memory.

```java
byte[] pixels = {0, 7, 0, -1};
long count = ByteOps.countNonZero(pixels);  // 2
ByteOps.invert(pixels);
```

| Blood type | Java type | Behavior |
| --- | --- | --- |
| `bool` (1.2+) | `boolean` | C `_Bool`; checked against the native ABI, not exposed as an integer. |
| `i32`, `i64` | `int`, `long` | Signed integers |
| `f32`, `f64` | `float`, `double` | Floating point |
| `[u8]` | `byte[]` or `MemorySegment` | Arrays are copied. Native segments are borrowed for the call. |
| `mut [u8]` | `byte[]` or `MemorySegment` | Arrays commit on success. Native writes are immediate. |

Reverse exports use the `j2b_` prefix. Java bindings camelize only this prefix before a lowercase initial, preserving the rest of the source method name. For example, `fooBar` and `foo_bar` generate distinct `j2bFooBar` and `j2bFoo_bar` wrappers. An uppercase or underscore initial keeps the separator. Ordinary non-prefixed Blood exports retain the original snake-to-camel mapping.

Keep the arena alive until the call returns. Blood functions must never retain or free a borrowed pointer. The runtime rejects overlapping mutable slices, inaccessible segments and read-only destinations.

## Shipping an application

| Command | Purpose |
| --- | --- |
| `./gradlew bloodDoctor` | Check native build tools |
| `./gradlew check` | Run Java and Blood tests |
| `./gradlew installDist` | Assemble the application, runtime and launch scripts |

The default target is the host. To include both Windows and Linux x64 libraries, [build a portable distribution on Windows](docs/building.md#distribution). End users need a compatible JVM and the target system libraries.

Use platform threads. Recoverable failures throw `BloodTrapException` with the native symbol and trap code. The Gradle application plugin enables native access for the classpath. Custom launchers need `--enable-native-access=ALL-UNNAMED`. Load only trusted native code.

[Diagnostics](docs/compatibility.md#diagnostics) · [Changelog](CHANGELOG.md) · [Apache License 2.0](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)
