param(
    [string]$Ndk = $env:ANDROID_NDK_HOME,
    [int]$Api = 26,
    [string[]]$Abis = @("arm64-v8a", "armeabi-v7a", "x86_64")
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

if (-not $Ndk) {
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
    $ndkRoot = Join-Path $sdk "ndk"
    if (Test-Path $ndkRoot) {
        $latest = Get-ChildItem $ndkRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($latest) { $Ndk = $latest.FullName }
    }
}
if (-not $Ndk -or -not (Test-Path $Ndk)) {
    throw "Android NDK not found. Set ANDROID_NDK_HOME or pass -Ndk <path>."
}

$hostTag = if ($IsWindows -or $env:OS -eq "Windows_NT") { "windows-x86_64" }
    elseif ($IsMacOS) { "darwin-x86_64" }
    else { "linux-x86_64" }
$bin = Join-Path $Ndk "toolchains\llvm\prebuilt\$hostTag\bin"
$clang = Join-Path $bin $(if ($env:OS -eq "Windows_NT") { "clang.exe" } else { "clang" })
if (-not (Test-Path $clang)) { throw "clang not found: $clang" }

$targets = @(
    @{ Triple = "aarch64-linux-android";   Abi = "arm64-v8a";   ClangTarget = "aarch64-linux-android$Api";   Out = "libchibi_runtime.so" },
    @{ Triple = "armv7-linux-androideabi"; Abi = "armeabi-v7a"; ClangTarget = "armv7a-linux-androideabi$Api"; Out = "libchibi_runtime.so" },
    @{ Triple = "x86_64-linux-android";    Abi = "x86_64";      ClangTarget = "x86_64-linux-android$Api";    Out = "libchibi_runtime.so" }
)

foreach ($t in $targets) {
    if ($Abis -notcontains $t.Abi) { continue }
    $envName = ($t.Triple -replace "-", "_").ToUpperInvariant()
    Set-Item -Path "Env:CARGO_TARGET_${envName}_LINKER" -Value $clang
    # Passing the NDK target triple through the linker lets the plain clang.exe
    # driver pick the right Android sysroot on every host OS.
    Set-Item -Path "Env:CARGO_TARGET_${envName}_RUSTFLAGS" -Value "-C link-arg=--target=$($t.ClangTarget)"
    Write-Host "Building $($t.Triple) ($($t.Abi))..."
    Push-Location $root
    try {
        & cargo build --release --locked --target $t.Triple -p chibi-runtime-bridge
        if ($LASTEXITCODE -ne 0) { throw "cargo build failed for $($t.Triple)" }
    } finally {
        Pop-Location
    }
    $dest = Join-Path $root "android\src\main\jniLibs\$($t.Abi)"
    New-Item -ItemType Directory -Force $dest | Out-Null
    Copy-Item (Join-Path $root "target\$($t.Triple)\release\$($t.Out)") (Join-Path $dest $t.Out) -Force
    Write-Host "  -> android/src/main/jniLibs/$($t.Abi)/$($t.Out)"
}
