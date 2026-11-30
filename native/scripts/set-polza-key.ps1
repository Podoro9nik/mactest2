$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Security.Cryptography.ProtectedData
$secureKey = Read-Host 'Polza API key (hidden)' -AsSecureString
$keyPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureKey)
$keyBytes = $null
try {
    $keyText = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($keyPointer)
    if ($keyText -notmatch '^pza_[A-Za-z0-9_-]{16,}$') { throw 'Invalid Polza key format' }
    $keyBytes = [Text.Encoding]::UTF8.GetBytes($keyText)
    $keyText = $null
    $encrypted = [Security.Cryptography.ProtectedData]::Protect($keyBytes,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
    $privateDir = Join-Path $env:LOCALAPPDATA 'ChiikawizatorBuild'
    [IO.Directory]::CreateDirectory($privateDir) | Out-Null
    [IO.File]::WriteAllBytes((Join-Path $privateDir 'polza.dpapi'),$encrypted)
    Write-Output 'Private build credential saved with Windows user-bound encryption.'
} finally {
    if ($keyBytes) { [Array]::Clear($keyBytes,0,$keyBytes.Length) }
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($keyPointer)
    $secureKey.Dispose()
}

