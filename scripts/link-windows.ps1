#requires -Version 7.0
[CmdletBinding()]
param(
    [string]$NativeDir = (Join-Path $PSScriptRoot '..\build\native'),
    [string]$LlvmBin = $env:BLOOD4J_LLVM_BIN
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$NativeDir = (Resolve-Path -LiteralPath $NativeDir).Path
$ir = Join-Path $NativeDir 'windows-ir'
$manifest = Get-Content -LiteralPath (Join-Path $ir 'MANIFEST.txt')
if ($manifest -notcontains 'target: x86_64-pc-windows-msvc' -or $manifest -notcontains 'entry: mathops') {
    throw 'Expected the mathops Windows x64 IR manifest'
}
$out = (New-Item -ItemType Directory -Path (Join-Path $NativeDir 'windows-x86_64') -Force).FullName
$obj = (New-Item -ItemType Directory -Path (Join-Path $out 'obj') -Force).FullName
if ($LlvmBin) { $env:PATH = "$LlvmBin;$env:PATH" }
$clang = (Get-Command clang.exe -CommandType Application).Source
$linker = (Get-Command lld-link.exe -CommandType Application).Source
if (!$env:VCToolsInstallDir -or $env:VSCMD_ARG_TGT_ARCH -ne 'x64') {
    $vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
    $vs = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    if (!$vs) { throw 'Install Visual Studio C++ x64 tools and a Windows SDK.' }
    & (Join-Path $vs 'Common7\Tools\Launch-VsDevShell.ps1') -Arch amd64 -HostArch amd64 -SkipAutomaticLocation | Out-Host
}
# Read only the files listed by this compilation, even if an earlier build left shards behind.
$checksums = @{}
foreach ($line in (Get-Content -LiteralPath (Join-Path $ir 'SHA256SUMS'))) {
    if ($line -match '^([0-9a-f]{64})  (.+)$') { $checksums[$Matches[2]] = $Matches[1] }
}
$units = foreach ($line in $manifest) {
    if ($line -match '^([0-9]+-[a-zA-Z0-9_]+\.ll) [0-9]+ [0-9a-f]{64}$') {
        $path = Join-Path $ir $Matches[1]
        if ((Get-FileHash -LiteralPath $path).Hash -ne $checksums[$Matches[1]]) { throw "Changed IR file: $path" }
        $path
    }
}
if (!$units) { throw 'Empty IR manifest' }
# The IR mode does not emit a Windows .h. Check each manual Java descriptor against Win64 IR.
$signatures = @('i32 @add(i32 %p0, i32 %p1)', 'i32 @element_at(i64 %p0)',
    'i32 @blood_thread_enter()', 'void @blood_thread_leave()', 'i32 @blood_last_trap_code()',
    'ptr @blood_last_trap_msg()', 'i32 @blood_cdylib_last_trap()')
$exports = (Select-String -LiteralPath $units -Pattern '^define dllexport ').Line
foreach ($signature in $signatures) {
    if (!($exports | Select-String -SimpleMatch $signature)) { throw "Missing Win64 signature: $signature" }
}
$exports | Set-Content -LiteralPath (Join-Path $out 'exports.txt')
$objects = foreach ($unit in $units) {
    $file = Join-Path $obj ([IO.Path]::GetFileNameWithoutExtension($unit) + '.obj')
    & $clang -c -O2 -Wno-override-module -fms-runtime-lib=dll --target=x86_64-pc-windows-msvc $unit -o $file
    if ($LASTEXITCODE -ne 0) { throw "Failed compiling $unit" }
    $file
}
$dll = Join-Path $out 'mathops.dll'
& $linker /NOLOGO /DLL /Brepro /MACHINE:X64 /NODEFAULTLIB:libcmt "/OUT:$dll" @objects msvcrt.lib ucrt.lib vcruntime.lib legacy_stdio_definitions.lib kernel32.lib synchronization.lib bcrypt.lib ws2_32.lib
if ($LASTEXITCODE -ne 0) { throw 'Link failed' }
@(
    Get-Content -LiteralPath (Join-Path $NativeDir 'linux-x86_64/toolchain.txt') -TotalCount 1
    & $clang --version | Select-Object -First 2
    & $linker --version
    "MSVC $env:VCToolsVersion"
    "Windows SDK $($env:WindowsSDKVersion.TrimEnd('\'))"
) | Set-Content -LiteralPath (Join-Path $out 'toolchain.txt')
Write-Output "Linked $dll from $($objects.Count) Blood IR files."
