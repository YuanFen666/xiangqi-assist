# Fetch Pikafish Android binary + NNUE weights into the app assets.
# Usage:  powershell -ExecutionPolicy Bypass -File scripts\fetch-engine.ps1
$ErrorActionPreference = "Stop"

$ver   = "2026-09-06"
$url   = "https://github.com/official-pikafish/Pikafish/releases/download/Pikafish-$ver/Pikafish.$ver.7z"
$root  = Split-Path -Parent $PSScriptRoot
$work  = Join-Path $root "build\pik"
$dest  = Join-Path $root "app\src\main\assets\pik"
$sevenZip = @("C:\Program Files\7-Zip\7z.exe", "C:\Program Files (x86)\7-Zip\7z.exe") |
            Where-Object { Test-Path $_ } | Select-Object -First 1

New-Item -ItemType Directory -Force -Path $work, $dest | Out-Null
$archive = Join-Path $work "pik.7z"

if (-not (Test-Path $archive) -or (Get-Item $archive).Length -lt 50000000) {
    Write-Host "downloading $url"
    curl.exe -L --retry 3 -C - -o $archive $url
}

if (-not $sevenZip) { throw "7-Zip not found. Install 7-Zip or extract $archive manually." }

& $sevenZip x -y "-o$work" $archive | Out-Null

$bin  = Get-ChildItem $work -Recurse -Filter "*Android-arm64*" | Select-Object -First 1
$nnue = Get-ChildItem $work -Recurse -Filter "*.nnue" | Select-Object -First 1
if (-not $bin)  { throw "android arm64 binary not found in archive" }
if (-not $nnue) { throw "nnue weights not found in archive" }

Copy-Item $bin.FullName  (Join-Path $dest "pikafish") -Force
Copy-Item $nnue.FullName (Join-Path $dest "pikafish.nnue") -Force
Write-Host ("ok: pikafish " + (Get-Item (Join-Path $dest "pikafish")).Length + " bytes")
Write-Host ("ok: nnue     " + (Get-Item (Join-Path $dest "pikafish.nnue")).Length + " bytes")
