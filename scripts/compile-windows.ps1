#requires -Version 7.0
param(
    [string]$Image = 'blood4j-compiler:0.0.19',
    [string]$LlvmBin = $env:BLOOD4J_LLVM_BIN
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = (Resolve-Path "$PSScriptRoot\..").Path
$buildRoot = $env:BLOOD4J_BUILD_ROOT ?? "$root\build"
$out = (New-Item -ItemType Directory -Force -Path "$buildRoot\native").FullName
docker run --rm --pull never --network none --tmpfs /tmp:exec,size=2g --entrypoint bash `
    --mount "type=bind,src=$root\fixtures,dst=/project/fixtures,readonly" `
    --mount "type=bind,src=$root\scripts,dst=/project/scripts,readonly" `
    --mount "type=bind,src=$out,dst=/out" `
    $Image /project/scripts/compile-fixture.sh /out --windows-ir
if ($LASTEXITCODE -ne 0) { throw 'Blood fixture build failed' }
& "$PSScriptRoot\link-windows.ps1" -NativeDir $out -LlvmBin $LlvmBin
