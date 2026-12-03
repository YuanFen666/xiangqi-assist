# Build + publish a release to GitHub.
# Usage:
#   powershell -ExecutionPolicy Bypass -File scripts\release.ps1 -Ver 0.3 -Notes "fix xxx"
# Requires: gh auth login (repo scope), JDK, Android SDK, engine assets present.
param(
    [Parameter(Mandatory = $true)][string]$Ver,
    [string]$Notes = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

# 1. bump version in gradle
$gradle = Join-Path $root "app\build.gradle.kts"
$text = Get-Content $gradle -Raw
$code = [int]([regex]::Match($text, 'versionCode\s*=\s*(\d+)').Groups[1].Value) + 1
$text = [regex]::Replace($text, 'versionCode\s*=\s*\d+', "versionCode = $code")
$text = [regex]::Replace($text, 'versionName\s*=\s*"[^"]*"', "versionName = `"$Ver`"")
Set-Content -Path $gradle -Value $text -Encoding UTF8 -NoNewline

# 2. build
Push-Location $root
& cmd.exe /c "set GRADLE_USER_HOME=$root\.gradlehome && dl\g\gradle-8.9\bin\gradle.bat --no-daemon :app:assembleRelease -q --console=plain"
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "build failed" }

$apk = Join-Path $root "app\build\outputs\apk\release\app-release.apk"
$out = Join-Path $root "build\release\xiangqi-assist-$Ver.apk"
New-Item -ItemType Directory -Force -Path (Split-Path $out) | Out-Null
Copy-Item $apk $out -Force
$hash = (Get-FileHash $out -Algorithm SHA256).Hash.ToLower()
Set-Content -Path "$out.sha256" -Value "$hash  xiangqi-assist-$Ver.apk" -Encoding ASCII

# 3. commit + tag
git add -A
git commit -m "v$Ver" --allow-empty | Out-Null
git tag -f "v$Ver" | Out-Null
git push origin HEAD --tags

# 4. release
$body = if ($Notes) { $Notes } else { "v$Ver" }
gh release create "v$Ver" $out "$out.sha256" --title "v$Ver" --notes $body
Pop-Location
Write-Host "released v$Ver"
