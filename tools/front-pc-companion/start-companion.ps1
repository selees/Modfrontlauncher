param(
  [switch]$OpenUi
)

$ErrorActionPreference = "Stop"
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$script = Join-Path $dir "front_pc_companion.py"

$pythonw = (Get-Command pythonw.exe -ErrorAction SilentlyContinue | Select-Object -First 1).Source
if (-not $pythonw) {
  $py = (Get-Command python.exe -ErrorAction Stop | Select-Object -First 1).Source
  $candidate = Join-Path (Split-Path -Parent $py) "pythonw.exe"
  $pythonw = if (Test-Path $candidate) { $candidate } else { $py }
}

$argList = @("`"$script`"", "--tray")
if ($OpenUi) { $argList += "--open-ui" }

Start-Process -FilePath $pythonw -ArgumentList $argList -WorkingDirectory $dir -WindowStyle Hidden
Write-Host "ModFront NFC PC 리스너를 트레이 모드로 실행했습니다."
Write-Host "로컬 웹 설정 UI: http://127.0.0.1:17867/"
