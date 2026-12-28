#requires -Version 7.0
[CmdletBinding()]
param(
    [string]$Java22Home,
    [switch]$SkipBuild,
    [string]$ReportDir,
    [ValidateNotNullOrEmpty()][string]$StagingDir = 'staging',
    [string]$Blood4JVersion
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = (Resolve-Path "$PSScriptRoot/..").Path
if (!$ReportDir) { $ReportDir = Join-Path $root 'build/contract' }
$out = (New-Item -ItemType Directory -Force -Path $ReportDir).FullName
$build = if ($env:BLOOD4J_BUILD_ROOT) {
    Join-Path ([IO.Path]::GetFullPath($env:BLOOD4J_BUILD_ROOT, $root)) 'blood4j/build'
} else {
    Join-Path $root 'build'
}
$repo = [IO.Path]::GetFullPath($StagingDir, $build)
$versionArgs = if ($Blood4JVersion) { @("-Pblood4jVersion=$Blood4JVersion") }

if (!$SkipBuild) {
    & "$root/gradlew.bat" -p $root "-PstagingDir=$repo" @versionArgs stage
    foreach ($sample in @('hello','bytes')) {
        & "$root/gradlew.bat" -p "$root/examples/$sample" "-Pstaging=$repo" @versionArgs -Pportable installDist check
    }
}
$hello = "$root/examples/hello/build/install/hello/lib"
$bytes = "$root/examples/bytes/build/install/bytes/lib"
$libs = (New-Item -ItemType Directory -Force -Path "$out/lib").FullName
$runtime = @(Get-ChildItem -Path "$hello/runtime-*.jar")
if ($runtime.Count -ne 1) { throw 'Expected exactly one runtime JAR' }
Copy-Item -LiteralPath "$hello/hello.jar", "$bytes/bytes.jar" -Destination $libs -Force
Copy-Item -LiteralPath $runtime[0].FullName -Destination "$libs/runtime.jar" -Force
& javac --release 22 -cp "$libs/*" -d $out "$root/verification/Contract.java"
$homes = @($env:JAVA_HOME)
if ($Java22Home) { $homes += $Java22Home }
foreach ($homeDir in $homes) {
    if (!$homeDir) { throw 'Set JAVA_HOME to a JDK 25 installation' }
    $version = (& "$homeDir/bin/java" --version | Select-Object -First 1).Split(' ')[1]
    & "$homeDir/bin/java" --enable-native-access=ALL-UNNAMED -XX:MaxDirectMemorySize=32m -cp "$out;$libs/*" Contract |
        Tee-Object -FilePath "$out/windows-$version.log"
    if ($LASTEXITCODE -ne 0) { throw "Contract failed on Java $version" }
}
Get-ChildItem "$libs/*.jar" | Get-FileHash -Algorithm SHA256 | ForEach-Object {
    $_.Hash.ToLowerInvariant() + '  lib/' + (Split-Path -Leaf $_.Path)
} | Set-Content -Encoding ascii -LiteralPath "$out/SHA256SUMS"
