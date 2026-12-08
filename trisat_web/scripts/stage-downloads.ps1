<#
.SYNOPSIS
  Builds the Android APK and the Windows portable ZIP, copies them into
  trisat_web/public/downloads/ and writes release-info.json (sizes and SHA-256)
  that the website's Downloads page reads at runtime.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File trisat_web/scripts/stage-downloads.ps1
  powershell -ExecutionPolicy Bypass -File trisat_web/scripts/stage-downloads.ps1 -SkipAndroid
#>
param(
    [switch]$SkipAndroid,
    [switch]$SkipWindows,
    [string]$JavaHome = "C:\Program Files\Android\openjdk\jdk-21.0.8",
    [string]$AndroidHome = "C:\Program Files (x86)\Android\android-sdk"
)

$ErrorActionPreference = 'Stop'
$repo = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$downloads = Join-Path $repo 'trisat_web\public\downloads'
New-Item -ItemType Directory -Force $downloads | Out-Null

$gradle = Get-Content (Join-Path $repo 'trisat_android\build.gradle.kts') -Raw
$androidVersion = [regex]::Match($gradle, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
$apkName = "TRISAT-v$androidVersion-debug.apk"
$winVersion = '2.5.0'
$zipName = "TRISAT-Windows-v2.5-x64.zip"

if (-not $SkipAndroid) {
    $env:JAVA_HOME = $JavaHome
    $env:ANDROID_HOME = $AndroidHome
    Push-Location $repo
    try {
        & .\gradlew.bat :trisat_android:testDebugUnitTest :trisat_android:assembleDebug --console=plain
        if ($LASTEXITCODE -ne 0) { throw "Gradle build failed ($LASTEXITCODE)" }
    } finally { Pop-Location }
    Get-ChildItem $downloads -Filter 'TRISAT-v*-debug.apk' | Remove-Item
    Copy-Item (Join-Path $repo 'trisat_android\build\outputs\apk\debug\trisat_android-debug.apk') (Join-Path $downloads $apkName)
}

if (-not $SkipWindows) {
    $publish = Join-Path $env:TEMP 'trisat_win_publish'
    if (Test-Path $publish) { Remove-Item -Recurse -Force $publish }
    dotnet publish (Join-Path $repo 'trisat_win\Trisat.Win\Trisat.Win.csproj') -c Release -r win-x64 --self-contained true "-p:Version=$winVersion" -o $publish --nologo
    if ($LASTEXITCODE -ne 0) { throw "dotnet publish failed ($LASTEXITCODE)" }
    $zip = Join-Path $downloads $zipName
    if (Test-Path $zip) { Remove-Item $zip }
    Compress-Archive -Path (Join-Path $publish '*') -DestinationPath $zip -CompressionLevel Optimal
}

function Get-ReleaseEntry([string]$name, [string]$version) {
    $path = Join-Path $downloads $name
    if (-not (Test-Path $path)) { return $null }
    $item = Get-Item $path
    [ordered]@{
        url      = "/downloads/$name"
        fileName = $name
        version  = $version
        bytes    = $item.Length
        sha256   = (Get-FileHash $path -Algorithm SHA256).Hash.ToLower()
        builtAt  = $item.LastWriteTimeUtc.ToString('yyyy-MM-ddTHH:mm:ssZ')
    }
}

$apk = Get-ChildItem $downloads -Filter 'TRISAT-v*-debug.apk' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
$info = [ordered]@{
    generatedAt = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    android     = if ($apk) { Get-ReleaseEntry $apk.Name ([regex]::Match($apk.Name, 'v([\d.]+)').Groups[1].Value) } else { $null }
    windows     = Get-ReleaseEntry $zipName $winVersion
}
$json = $info | ConvertTo-Json -Depth 4
[IO.File]::WriteAllText((Join-Path $downloads 'release-info.json'), $json, (New-Object Text.UTF8Encoding($false)))
Write-Host $json
Write-Host "Now run: cd trisat_web; npm run build   and upload dist/ to the server."
