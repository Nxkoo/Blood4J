# Blood4J

Blood4J generates Java methods for native functions exported by [Blood](https://github.com/anomalyco/blood). The Gradle plugin builds the shared library, checks its ABI with Clang, and packages it alongside the generated classes. Applications run on Java 22 or later with the Foreign Function & Memory API.

```blood
@export("add")
pub fn add(a: i32, b: i32) -> i32 { a + b }
```

```java
int answer = MathOps.add(20, 22);
```

## Quick start

Install JDK 25 and the [native build tools](docs/building.md) for your platform. Use Gradle 9.2.0 or later in the 9.x series. On Windows, run these commands in PowerShell from the repository root.

```powershell
docker build -t blood4j-compiler:0.0.19 scripts
.\gradlew.bat stage
.\gradlew.bat -p examples/hello "-Pstaging=$PWD/build/staging" run
```

On Linux x86-64 with Blood 0.0.19 and Clang 18 on the path, run the same example with the wrapper.

```sh
./gradlew stage
./gradlew -p examples/hello -Pstaging="$PWD/build/staging" run
```

The example prints `42`. The local Maven repository under `build/staging` contains the plugin marker, plugin, generator and runtime.

## Add Blood to a Java application

Add the local repository to both resolution blocks in `settings.gradle.kts`. Point `blood4jRepo` at the absolute path of the staging directory.

```kotlin
pluginManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("blood4jRepo").get()) }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("blood4jRepo").get()) }
        mavenCentral()
    }
}
```

Configure the binding in `build.gradle.kts`.

```kotlin
plugins {
    application
    id("dev.nxkoo.blood") version "1.0.0"
}

application { mainClass.set("demo.Main") }
tasks.withType<JavaCompile>().configureEach { options.release.set(22) }

blood4j {
    moduleName.set("mathops")
    packageName.set("demo.bindings")
    className.set("MathOps")
}
```

Run `./gradlew initBlood` to create the package in `src/main/blood`. The initial package exports `add`. Call it from `src/main/java/demo/Main.java`.

```java
package demo;

import demo.bindings.MathOps;

public class Main {
    public static void main(String[] args) {
        System.out.println(MathOps.add(20, 22));
    }
}
```

Use `./gradlew run` for development, `./gradlew check` for Java and Blood tests, and `./gradlew installDist` to create an application with launch scripts. End users need only a compatible JVM and the operating system libraries for their target.

## Native calls

The generator maps signed 32- and 64-bit integers, single and double precision floats, and void returns. A Blood export named `element_at` becomes `elementAt`. An unsupported signature stops the build.

A recoverable Blood trap throws `dev.nxkoo.blood.BloodTrapException`. Its `symbol()` and `code()` identify the failed call. Call from a platform thread. The runtime reads the trap record before returning to Java.

## Byte slices

The [bytes example](examples/bytes) exports functions that read and modify buffers. Each accepts either a Java array or a native memory segment.

```java
byte[] pixels = {0, 7, 0, -1};
long count = ByteOps.countNonZero(pixels);
ByteOps.invert(pixels);
```

| Blood parameter | `byte[]` | Native `MemorySegment` |
| --- | --- | --- |
| `[u8]` | Copied into a temporary buffer | Borrowed for the call |
| `mut [u8]` | Copied back only on success | Modified in place, including writes before a trap |

Keep the arena alive for the whole call. Blood functions must never retain or free a borrowed pointer. The runtime rejects overlapping mutable slices, inaccessible segments and read-only destinations.

## Deployment

The application plugin configures native access for the classpath. Custom launchers must pass `--enable-native-access=ALL-UNNAMED`. Only load trusted libraries. A mismatched native ABI can crash the process.

[Build instructions](docs/building.md) · [Compatibility](docs/compatibility.md) · [Benchmarks](benchmarks/README.md) · [Changelog](CHANGELOG.md) · [Apache License 2.0](LICENSE)
