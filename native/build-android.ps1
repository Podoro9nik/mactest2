param([switch]$SkipTests, [switch]$BuildInstrumentation, [string]$SecretFile)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $SecretFile) { $SecretFile = Join-Path $env:LOCALAPPDATA 'ChiikawizatorBuild/polza.dpapi' }
if (-not (Test-Path -LiteralPath $SecretFile)) { throw 'Configure the private Polza build credential first.' }
$env:CHIIKAWIZATOR_SECRET_FILE = $SecretFile
$env:CHIIKAWIZATOR_ANDROID_CREDENTIAL_FILE = Join-Path $env:LOCALAPPDATA 'ChiikawizatorBuild/android-polza-encrypted.json'
& node (Join-Path $PSScriptRoot 'scripts/android-credential.mjs')
if ($LASTEXITCODE -ne 0) { throw 'Android credential preparation failed' }
& node (Join-Path $PSScriptRoot 'scripts/bundle-anime.mjs')
if ($LASTEXITCODE -ne 0) { throw 'Animation asset staging failed' }
& node (Join-Path $PSScriptRoot 'scripts/stage-ui.mjs')
if ($LASTEXITCODE -ne 0) { throw 'Interface staging failed' }
$signingFile = Join-Path $repoRoot 'build/android-signing.secret.json'
if (Test-Path -LiteralPath $signingFile) {
    $signing = Get-Content -LiteralPath $signingFile -Raw | ConvertFrom-Json
    $env:CHIIKAWA_ANDROID_KEYSTORE = $signing.path
    $env:CHIIKAWA_ANDROID_KEY_ALIAS = $signing.alias
    $env:CHIIKAWA_ANDROID_STORE_PASSWORD = $signing.password
    $env:CHIIKAWA_ANDROID_KEY_PASSWORD = $signing.password
}
if (-not $env:CHIIKAWA_ANDROID_KEYSTORE) { throw 'Configure the private Android signing keystore environment variables.' }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
Push-Location (Join-Path $PSScriptRoot 'android')
try {
    if (-not $SkipTests) {
        & .\gradlew.bat testDebugUnitTest --console=plain
        if ($LASTEXITCODE -ne 0) { throw 'Android tests failed' }
    }
    & .\gradlew.bat assembleRelease --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Android build failed' }
    if ($BuildInstrumentation) {
        & .\gradlew.bat -PchiikawaTestBuildType=release assembleReleaseAndroidTest --console=plain
        if ($LASTEXITCODE -ne 0) { throw 'Android release instrumentation build failed' }
    }
} finally { Pop-Location }
