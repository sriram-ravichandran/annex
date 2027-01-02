param([string]$Sdk = $env:ANDROID_HOME)
$ErrorActionPreference = 'Stop'
if (-not $Sdk) { throw 'Set ANDROID_HOME to the Android SDK directory.' }
$annexRoot = Split-Path -Parent $PSScriptRoot
$annexNdk = Join-Path $Sdk 'ndk/27.2.12479018/toolchains/llvm/prebuilt/windows-x86_64/bin'
if (-not (Test-Path -LiteralPath $annexNdk)) { throw 'Install ndk;27.2.12479018 with sdkmanager.' }
Push-Location $annexRoot
try {
    $env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = Join-Path $annexNdk 'aarch64-linux-android30-clang.cmd'
    $env:CC_aarch64_linux_android = $env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER
    $env:AR_aarch64_linux_android = Join-Path $annexNdk 'llvm-ar.exe'
    $env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER = Join-Path $annexNdk 'armv7a-linux-androideabi30-clang.cmd'
    $env:CC_armv7_linux_androideabi = $env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER
    $env:AR_armv7_linux_androideabi = Join-Path $annexNdk 'llvm-ar.exe'
    & rustup target add aarch64-linux-android armv7-linux-androideabi
    if ($LASTEXITCODE -ne 0) { throw 'Rust target installation failed.' }
    foreach ($entry in @(@('aarch64-linux-android','arm64-v8a'),@('armv7-linux-androideabi','armeabi-v7a'))) {
        & cargo build --locked --release -p annex-core --target $entry[0]
        if ($LASTEXITCODE -ne 0) { throw 'Native build failed. Review compiler/policy output; no plaintext fallback is permitted.' }
        $destination = Join-Path $annexRoot "apps/wear/app/src/main/jniLibs/$($entry[1])"
        New-Item -ItemType Directory -Path $destination -Force | Out-Null
        Copy-Item -LiteralPath "target/$($entry[0])/release/libannex_core.so" -Destination $destination
    }
} finally { Pop-Location }
