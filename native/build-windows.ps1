param([switch]$SkipTests, [switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$nativeRoot = $PSScriptRoot
$repoRoot = Split-Path -Parent $nativeRoot
$desktopRoot = Join-Path $nativeRoot 'desktop'
if (-not $env:CARGO_BUILD_JOBS) { $env:CARGO_BUILD_JOBS = '3' }
if (-not $env:CHIIKAWIZATOR_SECRET_FILE) {
    $env:CHIIKAWIZATOR_SECRET_FILE = Join-Path $env:LOCALAPPDATA 'ChiikawizatorBuild\polza.dpapi'
}
if (-not (Test-Path -LiteralPath $env:CHIIKAWIZATOR_SECRET_FILE)) {
    throw 'Missing private Polza credential file. See native/README.md; never place the key in source.'
}
Push-Location $nativeRoot
try {
    if (-not $SkipBuild) {
        & npm.cmd ci
        if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' }
        & node scripts/bundle-anime.mjs
        if ($LASTEXITCODE -ne 0) { throw 'Bundling Anime.js failed' }
        & node scripts/stage-ui.mjs
        if ($LASTEXITCODE -ne 0) { throw 'Staging interface failed' }
        if (-not $SkipTests) {
            & node scripts/test-ui-v5.mjs
            if ($LASTEXITCODE -ne 0) { throw 'Interface checks failed' }
        }
        Push-Location $desktopRoot
        try {
            if (-not $SkipTests) {
                & cargo test --locked -- --test-threads=1
                if ($LASTEXITCODE -ne 0) { throw 'Rust checks failed' }
            }
            & ..\node_modules\.bin\tauri.cmd build --no-bundle --ci
            if ($LASTEXITCODE -ne 0) { throw 'Desktop release build failed' }
        } finally { Pop-Location }
    }
    $package = Get-Content -LiteralPath (Join-Path $nativeRoot 'package.json') -Raw | ConvertFrom-Json
    $version = $package.version
    $releaseExe = Join-Path $desktopRoot 'target\release\chiikawizator.exe'
    if (-not (Test-Path -LiteralPath $releaseExe)) { throw 'Release executable missing' }
    $selfTest = & $releaseExe --self-test | ConvertFrom-Json
    if (-not $selfTest.ok -or $selfTest.version -ne $version -or -not $selfTest.hasConfiguredKey) { throw 'Release self-test failed' }
    $nsis = Join-Path $env:LOCALAPPDATA 'tauri\nsis-3.11\makensis.exe'
    $bootstrapper = Join-Path $env:LOCALAPPDATA 'tauri\MicrosoftEdgeWebview2Setup.exe'
    if (-not (Test-Path -LiteralPath $bootstrapper)) {
        Invoke-WebRequest -Uri 'https://go.microsoft.com/fwlink/p/?LinkId=2124703' -OutFile $bootstrapper
    }
    $signature = Get-AuthenticodeSignature -LiteralPath $bootstrapper
    if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch 'Microsoft Corporation') {
        throw 'WebView2 bootstrapper signature verification failed'
    }
    $releaseDir = Join-Path $repoRoot 'releases'
    [IO.Directory]::CreateDirectory($releaseDir) | Out-Null
    $installer = Join-Path $releaseDir "Chiikawizator_$($version)_windows-x64-setup.exe"
    & $nsis '/V2' "/DAPP_ROOT=$(Join-Path $repoRoot 'rune-app')" "/DNATIVE_ROOT=$nativeRoot" "/DAPP_VERSION=$version" "/DEXE_PATH=$releaseExe" "/DWEBVIEW2_BOOTSTRAPPER=$bootstrapper" "/DOUTPUT_PATH=$installer" (Join-Path $desktopRoot 'installer\windows.nsi')
    if ($LASTEXITCODE -ne 0) { throw 'Installer packaging failed' }
    $hash = (Get-FileHash -LiteralPath $installer -Algorithm SHA256).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText("$installer.sha256", "$hash  $([IO.Path]::GetFileName($installer))" + [Environment]::NewLine)
    Write-Output "Installer ready: $installer"
} finally { Pop-Location }

