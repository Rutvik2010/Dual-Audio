# Creates the permanent key that signs Dual Audio releases. Run once; type a password when asked.
# The key and its password stay in your user folder, outside this project, and never go to GitHub.
param([string]$Folder = "$env:USERPROFILE\DualAudio-signing")
$ErrorActionPreference = 'Stop'

$keyFile = Join-Path $Folder 'dualaudio-release.jks'
$settingsFile = Join-Path $Folder 'keystore.properties'
if (Test-Path $keyFile) { throw "A key already exists at $keyFile. Keep it: replacing it would block updates for everyone." }

$keytool = @("$env:JAVA_HOME\bin\keytool.exe", "$env:ProgramFiles\Android\Android Studio\jbr\bin\keytool.exe") |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $keytool) { $keytool = (Get-Command keytool -ErrorAction Stop).Source }

function ConvertTo-Text([securestring]$secure) { (New-Object Net.NetworkCredential('', $secure)).Password }
$password = ConvertTo-Text (Read-Host 'Choose a password for the key (12 or more characters)' -AsSecureString)
if ($password.Length -lt 12) { throw 'The password needs at least 12 characters. Nothing was created.' }
if ($password -notmatch '^[\x21-\x7E]+$') { throw 'Use only English letters, numbers and symbols, without spaces. Nothing was created.' }
if ($password -cne (ConvertTo-Text (Read-Host 'Type it again' -AsSecureString))) { throw 'The passwords do not match. Nothing was created.' }

New-Item -ItemType Directory -Force $Folder | Out-Null
$env:DUALAUDIO_KEY_PASSWORD = $password
try {
    & $keytool -genkeypair -keystore $keyFile -storetype PKCS12 -alias dualaudio -keyalg RSA -keysize 4096 `
        -validity 10000 -dname 'CN=Dual Audio' -storepass:env DUALAUDIO_KEY_PASSWORD
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $keyFile)) { throw 'keytool could not create the key.' }
} finally {
    Remove-Item Env:DUALAUDIO_KEY_PASSWORD
}
# A backslash is an escape character in .properties files.
Set-Content $settingsFile "password=$($password.Replace('\', '\\'))" -Encoding ascii

Write-Host "`nDone. Your key is in $Folder" -ForegroundColor Green
Write-Host 'Back up that whole folder now (USB stick or private cloud). If it is lost, nobody can update the app.'
