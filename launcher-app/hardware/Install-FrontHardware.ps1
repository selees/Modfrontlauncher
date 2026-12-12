param(
    [Parameter(Mandatory = $true)]
    [string]$Serial,
    [string]$PcHost = "",
    [string]$Token = ""
)

$ErrorActionPreference = "Stop"
$here = $PSScriptRoot

$sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $null }
$adb = if ($sdkRoot -and (Test-Path (Join-Path $sdkRoot "platform-tools\adb.exe"))) {
    Join-Path $sdkRoot "platform-tools\adb.exe"
} else {
    "adb"
}

$ndkHome = $env:ANDROID_NDK_HOME
if (-not $ndkHome -and $sdkRoot -and (Test-Path (Join-Path $sdkRoot "ndk"))) {
    $latestNdk = Get-ChildItem -Path (Join-Path $sdkRoot "ndk") -Directory | Sort-Object Name -Descending | Select-Object -First 1
    if ($latestNdk) { $ndkHome = $latestNdk.FullName }
}
if (-not $ndkHome -or -not (Test-Path $ndkHome)) {
    throw "Android NDK not found. Set ANDROID_NDK_HOME or ANDROID_HOME before running this script."
}

$ndkClang = Join-Path $ndkHome "toolchains\llvm\prebuilt\windows-x86_64\bin\armv7a-linux-androideabi29-clang.cmd"
$readerOut = Join-Path $here "front_nfc_reader"

function Convert-ToLf([string]$path) {
    $text = [IO.File]::ReadAllText($path) -replace "`r`n", "`n" -replace "`r", "`n"
    $utf8 = New-Object System.Text.UTF8Encoding $false
    [IO.File]::WriteAllText($path, $text, $utf8)
}

Convert-ToLf (Join-Path $here "front_hw_helper.sh")
Convert-ToLf (Join-Path $here "front_hw_boot.sh")
Convert-ToLf (Join-Path $here "front_hw_kill.sh")

if (-not (Test-Path $readerOut) -or ((Get-Item (Join-Path $here "front_nfc_reader.c")).LastWriteTime -gt (Get-Item $readerOut).LastWriteTime)) {
    & $ndkClang "-o" $readerOut (Join-Path $here "front_nfc_reader.c") "-ldl" "-fPIE" "-pie"
    if ($LASTEXITCODE -ne 0) { throw "NFC reader compile failed" }
}

& $adb -s $Serial shell "mkdir -p /data/local/tmp/front-hw /data/data/com.tossfront.launcher/files/front_hw"
& $adb -s $Serial push (Join-Path $here "front_hw_helper.sh") /data/local/tmp/front-hw/front_hw_helper.sh
& $adb -s $Serial push (Join-Path $here "front_hw_boot.sh") /data/local/tmp/front-hw/front_hw_boot.sh
& $adb -s $Serial push $readerOut /data/local/tmp/front-hw/front_nfc_reader
& $adb -s $Serial push (Join-Path $here "front_hw_kill.sh") /data/local/tmp/front-hw/front_hw_kill.sh

& $adb -s $Serial shell "chmod 755 /data/local/tmp/front-hw/front_nfc_reader /data/local/tmp/front-hw/front_hw_helper.sh /data/local/tmp/front-hw/front_hw_boot.sh /data/local/tmp/front-hw/front_hw_kill.sh; ln -sf /dev/ttyS3 /dev/ttyMT1; appuid=`$(stat -c %u /data/data/com.tossfront.launcher); mkdir -p /data/data/com.tossfront.launcher/files/front_hw; chmod 777 /data/data/com.tossfront.launcher/files/front_hw; chown `$appuid /data/data/com.tossfront.launcher/files/front_hw"

if ($PcHost) {
    $tmpTarget = Join-Path $env:TEMP "nfc.target"
    [IO.File]::WriteAllText($tmpTarget, $PcHost)
    & $adb -s $Serial push $tmpTarget /data/data/com.tossfront.launcher/files/front_hw/nfc.target
}
if ($Token) {
    $tmpToken = Join-Path $env:TEMP "nfc.token"
    [IO.File]::WriteAllText($tmpToken, $Token)
    & $adb -s $Serial push $tmpToken /data/data/com.tossfront.launcher/files/front_hw/nfc.token
}

& $adb -s $Serial shell "sh /data/local/tmp/front-hw/front_hw_kill.sh; setsid /system/bin/sh /data/local/tmp/front-hw/front_hw_helper.sh </dev/null >/data/local/tmp/front-hw/helper.stdout 2>&1 & echo started"
Start-Sleep -Seconds 1
& $adb -s $Serial shell "ps -A | grep -E 'front_hw|front_nfc' ; cat /data/local/tmp/front-hw/helper.pid; cat /data/data/com.tossfront.launcher/files/front_hw/hw.status 2>/dev/null"
