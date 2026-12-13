[CmdletBinding()]
param(
    [string]$Serial
)

$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $PSScriptRoot
$sdkRoot = 'S:\android_studio\Sdk'
$adb = Join-Path $sdkRoot 'platform-tools\adb.exe'
$apk = Join-Path $projectRoot 'app\build\outputs\apk\personal\debug\app-personal-debug.apk'
$packageId = 'app.m0.personal'

if (-not (Test-Path $adb)) {
    throw "Android Debug Bridge is missing: $adb"
}

function Get-AdbDevices {
    @(
        (& $adb devices) |
            Select-Object -Skip 1 |
            ForEach-Object {
                if ($_ -match '^(?<serial>\S+)\s+(?<state>device|offline|unauthorized)$') {
                    [pscustomobject]@{
                        Serial = $matches.serial
                        State = $matches.state
                    }
                }
            }
    )
}

$connectedDevices = Get-AdbDevices
$readyDevices = @($connectedDevices | Where-Object { $_.State -eq 'device' })

if ([string]::IsNullOrWhiteSpace($Serial)) {
    $physicalDevices = @($readyDevices | Where-Object { $_.Serial -notlike 'emulator-*' })
    if ($physicalDevices.Count -eq 0) {
        throw @"
No authorized physical Android phone was found.

Connect the phone by USB, enable Developer options > USB debugging, and tap Allow on the phone's
RSA-fingerprint prompt. Then run this script again. The emulator is deliberately ignored.

adb devices currently reports:
$($connectedDevices | Out-String)
"@
    }
    if ($physicalDevices.Count -gt 1) {
        throw "Multiple physical phones are connected. Run: .\scripts\install-phone.ps1 -Serial <phone-serial>"
    }
    $targetSerial = $physicalDevices[0].Serial
} else {
    $selectedDevice = $readyDevices | Where-Object { $_.Serial -eq $Serial } | Select-Object -First 1
    if ($null -eq $selectedDevice) {
        throw "Phone '$Serial' is not connected and authorized. Run '$adb devices' and accept the USB-debugging prompt on the phone."
    }
    if ($selectedDevice.Serial -like 'emulator-*') {
        throw "'$Serial' is an emulator. Use .\scripts\run-android.ps1 for emulator testing."
    }
    $targetSerial = $selectedDevice.Serial
}

$env:GRADLE_USER_HOME = (Resolve-Path (Join-Path $projectRoot '.gradle-user-home')).Path
$env:GRADLE_OPTS = "-Djava.io.tmpdir=$((Resolve-Path (Join-Path $projectRoot '.tooling\tmp')).Path)"

Push-Location $projectRoot
try {
    & .\gradlew.bat :app:assemblePersonalDebug --no-daemon --console=plain
    if ($LASTEXITCODE -ne 0) {
        throw "Debug APK build failed (exit code $LASTEXITCODE)."
    }
}
finally {
    Pop-Location
}

if (-not (Test-Path $apk)) {
    throw "The build reported success but APK was not found: $apk"
}

& $adb -s $targetSerial install -r $apk
if ($LASTEXITCODE -ne 0) {
    throw "M0 installation failed (exit code $LASTEXITCODE)."
}

& (Join-Path $PSScriptRoot 'push-models.ps1') -Serial $targetSerial -PackageId $packageId

# The personal flavour adds ".personal" to the package id, but the activity class stays in the
# "app.m0" namespace, so ".MainActivity" would expand to a class that does not exist.
& $adb -s $targetSerial shell am start -n "$packageId/app.m0.MainActivity"
if ($LASTEXITCODE -ne 0) {
    throw "M0 installed but could not be opened (exit code $LASTEXITCODE)."
}

Write-Host "M0 is installed and running on phone $targetSerial."
