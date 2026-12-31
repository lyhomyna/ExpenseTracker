$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$output=Join-Path $root 'app/build/outputs/apk/release'
$unsigned=Join-Path $output 'app-release-unsigned.apk'
$signer=Join-Path $root '.sdk/build-tools/37.0.0/apksigner.bat'
$folder=Join-Path $env:LOCALAPPDATA 'ExpenseTrackerSigning'
$key=Join-Path $folder 'release.p12'
$secret=Join-Path $folder 'password.dpapi'
if(!(Test-Path -LiteralPath $unsigned)){throw 'Build release first'}
if(!(Test-Path $folder)){
 New-Item -ItemType Directory $folder |Out-Null
 $bytes=New-Object byte[] 36
 [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
 $pass=[Convert]::ToBase64String($bytes)
 ConvertTo-SecureString $pass -AsPlainText -Force | ConvertFrom-SecureString | Set-Content $secret
}
$secure=Get-Content $secret |ConvertTo-SecureString
$env:EXPENSE_SIGN_PASSWORD=[System.Net.NetworkCredential]::new('',$secure).Password
try {
 if(!(Test-Path $key)){
  keytool.exe -genkeypair -alias expense -keystore $key -storetype PKCS12 -keyalg RSA -keysize 3072 -validity 12000 -storepass:env EXPENSE_SIGN_PASSWORD -dname "CN=Tracker"
  if($LASTEXITCODE){throw 'Key generation failed'}
 }
 $apk=Join-Path $output 'Tracker-0.15.apk'
 & $signer sign --ks $key --ks-pass env:EXPENSE_SIGN_PASSWORD --out $apk $unsigned
 if($LASTEXITCODE){throw 'Signing failed'}
 & $signer verify --verbose --print-certs $apk
 if($LASTEXITCODE){throw 'Verification failed'}
} finally {Remove-Item Env:EXPENSE_SIGN_PASSWORD}





