# Release procedure

## Local qualification

Use JDK 25 and an x64 host with the [native build tools](building.md). Run the following commands on Windows from the repository root. Set `JAVA22_HOME` to a Java 22 installation.

```powershell
.\gradlew.bat clean build --warning-mode fail
.\scripts\verify-portable.ps1 -Java22Home $env:JAVA22_HOME
```

Copy `build/contract` unchanged to Linux. Use `bash verification/run-linux.sh build/contract` with Java 22 and again with Java 25 on the path. The script verifies the Windows-built JAR checksums before launching either application. Check the results against [the support matrix](compatibility.md).

`verify-portable.ps1 -StagingDir verification -Blood4JVersion <version>` uses the same version and staging location for the producer and both consumers. The default staging directory is `staging` under the root build directory.

For a compatibility rehearsal, keep a previously generated application JAR. Run it with the old runtime, then replace only the runtime on the classpath. Check identical output. Restore the original plugin version and repository, rebuild the consumer and confirm the old runtime is selected again.

## Version and repository

The Maven group and Gradle plugin ID are both `dev.nxkoo.blood`. Update `blood4jVersion` in `gradle.properties`, the two example and benchmark settings, and the README together. The example and benchmark settings also accept `-Pblood4jVersion=<version>` for deliberate comparison against an older staged version. Keep the current and previous versions in separate staging directories when testing upgrades. Use `-PstagingDir=next` to publish locally under `build/next`.

`./gradlew stage` writes a local Maven repository to `build/staging`. Inspect its POM files, plugin marker, Gradle module metadata, sources and Javadoc. The runtime has no third-party runtime dependency. The generator uses Gson at build time.

## Signing

The build reads an ASCII-armored OpenPGP private key from `BLOOD4J_SIGNING_KEY` and its passphrase from `BLOOD4J_SIGNING_PASSWORD`. Supply these through a trusted secret store only to the signing process. Use an isolated checkout after reviewing the sources. Never put signing material in the repository or in Gradle properties.

```sh
./gradlew --no-daemon --no-configuration-cache -PstagingDir=signed centralBundle
```

The archive in `build/bundles` contains the runtime, binding generator and reverse compiler in Maven layout. Verify all detached signatures against the release public key and compare the checksums with the staged files. The build signs the plugin and marker in the local repository as well. Run the [reverse qualification](java-to-blood.md#verification) on each claimed host before distributing the reverse CLI ZIP. The CLI ZIP and Maven repository archive are distinct artifacts.

## GitHub release archive

The GitHub release ZIP is a local Maven repository, not a Maven Central or Gradle Plugin Portal publication. After qualification, use a fresh staging directory containing only the release version and package the `dev` subtree at the ZIP root. Preserve the plugin marker, POMs, Gradle module metadata, JARs, sources, Javadoc and all generated checksums. Do not include logs, caches or toolchains.

For example, after staging, run the following from the repository root in PowerShell:

```powershell
$zip = "Blood4J-1.2.0-maven.zip"
Compress-Archive -LiteralPath build/staging/dev -DestinationPath $zip
$hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $zip).Hash.ToLowerInvariant()
[IO.File]::WriteAllText((Join-Path (Get-Location) "$zip.sha256"), "$hash  $zip`n")
```

Extract the archive into an empty directory and verify that its Maven layout and file hashes match staging. Attach both files to the GitHub release. Consumers can compare the SHA-256 digest of the downloaded ZIP with the sidecar before extraction; this is an integrity check, not an OpenPGP signature.

## Maven Central and Gradle Plugin Portal

Before publishing to these registries, verify ownership of the Maven namespace and plugin ID in the respective accounts, confirm the SCM URL, and check that the public key is available to consumers. Use the [Central Portal](https://central.sonatype.org/publish/publish-portal-upload/) for the library bundle. Once the generator coordinates resolve in Central, use the [Gradle Plugin Portal](https://docs.gradle.org/current/userguide/publishing_gradle_plugins.html) for the plugin.

The Portal integration is opt-in. `./gradlew -PpreparePortal :gradle-plugin:tasks --all` lists the publishing task locally. The regular build, staging tasks and CI workflow do not upload releases. Never distribute artifacts signed with a disposable rehearsal key.
