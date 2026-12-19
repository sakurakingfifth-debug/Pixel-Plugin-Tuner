$ErrorActionPreference = 'Stop'
$root = 'D:\DualQuickPanel'
$jdk = 'C:\Users\sakur\.jdks\jbr-17.0.14'
$sdk = 'C:\Users\sakur\AppData\Local\Android\Sdk'

if (-not (Test-Path "$jdk\bin\java.exe")) { throw "JDK 17 not found at $jdk" }
if (-not (Test-Path "$sdk\platforms\android-37.0")) { throw "Android SDK 37 not found at $sdk" }

foreach ($d in @("$root\gradle-home", "$root\android-user-home", "$root\tmp", "$root\.home", "$root\.android")) {
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}

$env:JAVA_HOME = $jdk
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:GRADLE_USER_HOME = "$root\gradle-home"
$env:ANDROID_USER_HOME = "$root\android-user-home"
$env:ANDROID_SDK_HOME = $null
$env:ANDROID_PREFS_ROOT = $null
$env:TMP = "$root\tmp"
$env:TEMP = "$root\tmp"
$env:PATH = "$jdk\bin;$root\tools;" + $env:PATH

Set-Location $root
$ErrorActionPreference = 'Continue'
& "$root\gradlew.bat" @args
exit $LASTEXITCODE
