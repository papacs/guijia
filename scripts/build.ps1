# Run with PowerShell 7 on a Windows x64 development machine.
[CmdletBinding()]
param(
    [switch]$Offline,
    [switch]$TestWebView,
    [string]$Gradle = ''
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$out = Join-Path $root 'dist'
$envBefore = $env:GOMAXPROCS

function Assert-LastBuildCommand {
    if ($LASTEXITCODE -ne 0) { throw "Build failed with exit code $LASTEXITCODE" }
}

Push-Location $root
try {
    $env:GOMAXPROCS = '2'
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    Set-Location (Join-Path $root 'desktop')
    go run ./cmd/assets
    Assert-LastBuildCommand
    go vet -tags 'desktop,production' ./...
    Assert-LastBuildCommand
    go test -count=1 -tags 'desktop,production' ./...
    Assert-LastBuildCommand
    if ($TestWebView) {
        go test -count=1 -tags 'desktop,production,webview' -run TestNativeView -timeout 90s .
        Assert-LastBuildCommand
    }
    go build -buildvcs=false -trimpath -tags 'desktop,production' -ldflags '-s -w -H windowsgui' -o (Join-Path $out 'GuiJia.exe') .
    Assert-LastBuildCommand

    Set-Location (Join-Path $root 'android')
    if (-not $Gradle) { $Gradle = Join-Path $PWD 'gradlew.bat' }
    $tasks = @('--max-workers=2','--console=plain',':app:testPreviewUnitTest',':app:lintPreview',':app:assemblePreview')
    if ($Offline) { $tasks += '--offline' }
    & $Gradle @tasks
    Assert-LastBuildCommand
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    $signer = Join-Path $sdk 'build-tools\35.0.0\apksigner.bat'
    $sourceApk = 'app\build\outputs\apk\preview\app-preview.apk'
    & $signer verify --verbose $sourceApk
    Assert-LastBuildCommand
    $metadata=Get-Content -LiteralPath 'app\build\outputs\apk\preview\output-metadata.json' -Raw | ConvertFrom-Json
    $item=$metadata.elements[0]
    $version=$item.versionName
    if($metadata.applicationId -ne 'app.guijia.preview' -or $version -notmatch '^\d+\.\d+\.\d+-preview$' -or $item.versionCode -lt 1){throw 'Unexpected APK version'}
    $apk="GuiJia-$version.apk"
    Copy-Item -LiteralPath $sourceApk -Destination (Join-Path $out $apk) -Force
    Set-Location $out
    [ordered]@{
        Code = $item.versionCode
        Version = $version
        Size = (Get-Item -LiteralPath $apk).Length
        Hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    } | ConvertTo-Json | Set-Content -LiteralPath 'GuiJia-update.json' -Encoding ascii
    Copy-Item -LiteralPath (Join-Path $root 'QUICKSTART.md') -Destination $out -Force
    $files = @('GuiJia.exe',$apk,'GuiJia-update.json','QUICKSTART.md')
    $files | ForEach-Object {
        $hash = (Get-FileHash -LiteralPath $_ -Algorithm SHA256).Hash.ToLowerInvariant()
        "$hash  $_"
    } | Set-Content -LiteralPath 'SHA256SUMS.txt' -Encoding ascii
    Compress-Archive -LiteralPath ($files + 'SHA256SUMS.txt') -DestinationPath "GuiJia-$version.zip" -CompressionLevel Fastest -Force
    Get-Content -LiteralPath 'SHA256SUMS.txt'
    Write-Output "Package ready in $out"
} finally {
    $env:GOMAXPROCS = $envBefore
    Pop-Location
}
