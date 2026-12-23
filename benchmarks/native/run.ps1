#requires -Version 7.0
param([string]$LlvmBin = $env:BLOOD4J_LLVM_BIN)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$native = (Resolve-Path "$PSScriptRoot/../build/blood4j/native").Path
$bin = Join-Path $native 'windows-x86_64'
if ($LlvmBin) { $env:PATH = "$LlvmBin;$env:PATH" }
$cc = (Get-Command clang.exe -CommandType Application | Select-Object -First 1).Source
if (!$env:VCToolsInstallDir -or $env:VSCMD_ARG_TGT_ARCH -ne 'x64') {
    $finder = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
    $vs = & $finder -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    & "$vs/Common7/Tools/Launch-VsDevShell.ps1" -Arch amd64 -HostArch amd64 -SkipAutomaticLocation | Out-Host
}
$out = New-Item -ItemType Directory -Force -Path "$PSScriptRoot/../build/native-control"
Copy-Item -LiteralPath "$bin/bytes.dll" -Destination $out.FullName -Force
Push-Location -LiteralPath $out.FullName
try {
    & java "$PSScriptRoot/WriteInput.java" input.bin
    & $cc -std=c11 -O3 -I $native -fms-runtime-lib=dll -fuse-ld=lld "$PSScriptRoot/count.c" "$bin/bytes.lib" -lkernel32 -llegacy_stdio_definitions -o count.exe
    & .\count.exe | Tee-Object -FilePath native.csv
} finally {
    Pop-Location
}
