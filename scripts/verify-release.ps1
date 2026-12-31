param([string]$Path)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
if(!$Path){$Path=Join-Path $root 'app/build/outputs/apk/release/Tracker-0.15.apk'}
$tools=Join-Path $root '.sdk/build-tools/37.0.0'
& "$tools/apksigner.bat" verify $Path
if($LASTEXITCODE){ throw 'Invalid signature' }
$dump=& "$tools/aapt.exe" dump xmltree $Path AndroidManifest.xml
if($LASTEXITCODE){throw 'Cannot read manifest'}
$xml=$dump -join [Environment]::NewLine
if($xml -match 'android:(debuggable|testOnly|usesCleartextTraffic|allowBackup)\(.*?\)=\(type 0x12\)0xffffffff'){ throw 'Unsafe manifest flag' }
$perms=& "$tools/aapt.exe" dump permissions $Path
if($LASTEXITCODE){throw 'Permission check failed'}
$perms
foreach($line in $perms){
 if($line -match 'uses-permission' -and $line -notmatch "name='(dev\.local\.expenses\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION|android\.permission\.(CAMERA|INTERNET))'"){throw "Review permission $line"}
}
$dump | Select-String 'E: (activity|receiver|service|provider)|android:exported|android:permission\(|android:debuggable|android:allowBackup|android:usesCleartextTraffic|android:targetSdkVersion'





