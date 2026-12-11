$ErrorActionPreference = "Stop"

# Build the embedded Rust Axum HTTP/SSE JNI library (libfrontserver.so) for Android.
# Prerequisites:
#   - Rust toolchain with targets: aarch64-linux-android, x86_64-linux-android
#   - Android NDK (set ANDROID_NDK_HOME or ANDROID_HOME / ANDROID_SDK_ROOT)

$launcherRoot = $PSScriptRoot
$ndkHome = $env:ANDROID_NDK_HOME
if (-not $ndkHome) {
    $sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $null }
    if ($sdkRoot -and (Test-Path "$sdkRoot\ndk")) {
        $latestNdk = Get-ChildItem -Path "$sdkRoot\ndk" -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($latestNdk) { $ndkHome = $latestNdk.FullName }
    }
}
if (-not $ndkHome -or -not (Test-Path $ndkHome)) {
    throw "Android NDK not found. Set ANDROID_NDK_HOME or ANDROID_HOME before running this script."
}

$ndkBin = Join-Path $ndkHome "toolchains\llvm\prebuilt\windows-x86_64\bin"
if (-not (Test-Path $ndkBin)) {
    throw "NDK LLVM toolchain bin directory not found at: $ndkBin"
}

$env:PATH = "$ndkBin;$env:PATH"

$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = "$ndkBin\aarch64-linux-android29-clang.cmd"
$env:CC_aarch64_linux_android = "$ndkBin\aarch64-linux-android29-clang.cmd"
$env:AR_aarch64_linux_android = "$ndkBin\llvm-ar.exe"

$env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = "$ndkBin\x86_64-linux-android29-clang.cmd"
$env:CC_x86_64_linux_android = "$ndkBin\x86_64-linux-android29-clang.cmd"
$env:AR_x86_64_linux_android = "$ndkBin\llvm-ar.exe"

Set-Location (Join-Path $launcherRoot "rust-server")
& cargo build --release --target aarch64-linux-android
& cargo build --release --target x86_64-linux-android

$armDst = Join-Path $launcherRoot "app\src\main\jniLibs\arm64-v8a"
$x64Dst = Join-Path $launcherRoot "app\src\main\jniLibs\x86_64"
New-Item -ItemType Directory -Force -Path $armDst, $x64Dst | Out-Null
Copy-Item (Join-Path $launcherRoot "rust-server\target\aarch64-linux-android\release\libfrontserver.so") (Join-Path $armDst "libfrontserver.so") -Force
Copy-Item (Join-Path $launcherRoot "rust-server\target\x86_64-linux-android\release\libfrontserver.so") (Join-Path $x64Dst "libfrontserver.so") -Force

Get-Item (Join-Path $armDst "libfrontserver.so"), (Join-Path $x64Dst "libfrontserver.so") | Select-Object FullName, Length
