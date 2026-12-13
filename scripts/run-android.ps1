[CmdletBinding()]
param(
    [switch]$ColdBoot
)

$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $PSScriptRoot
$sdkRoot = 'S:\android_studio\Sdk'
$androidUserHome = 'S:\android_studio\AndroidUser'
$avdHome = Join-Path $androidUserHome 'avd'
$androidCli = Join-Path $sdkRoot 'cmdline-tools\latest\bin\android.exe'
$adb = Join-Path $sdkRoot 'platform-tools\adb.exe'
$packageId = 'app.m0.personal'

foreach ($requiredPath in @($sdkRoot, $androidUserHome, $avdHome, $androidCli, $adb)) {
    if (-not (Test-Path $requiredPath)) {
        throw "Required Android path is missing: $requiredPath"
    }
}

$env:ANDROID_SDK_ROOT = $sdkRoot
$env:ANDROID_USER_HOME = $androidUserHome
$env:ANDROID_AVD_HOME = $avdHome

function Get-RunningEmulatorSerial {
    (& $adb devices) | ForEach-Object {
        if ($_ -match '^(emulator-\d+)\s+device$') {
            $matches[1]
        }
    } | Select-Object -First 1
}

$serial = Get-RunningEmulatorSerial
if (-not $serial) {
    $emulatorArgs = @('--sdk', $sdkRoot, 'emulator', 'start', 'Pixel_8a')
    if ($ColdBoot) {
        $emulatorArgs += '--cold'
    }

    & $androidCli @emulatorArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Pixel_8a failed to start (exit code $LASTEXITCODE)."
    }

    $serial = Get-RunningEmulatorSerial
    if (-not $serial) {
        throw 'Pixel_8a started but was not detected by adb.'
    }
}

$env:GRADLE_USER_HOME = (Resolve-Path (Join-Path $projectRoot '.gradle-user-home')).Path
$env:GRADLE_OPTS = "-Djava.io.tmpdir=$((Resolve-Path (Join-Path $projectRoot '.tooling\tmp')).Path)"

Push-Location $projectRoot
try {
    & .\gradlew.bat :app:installPersonalDebug --no-daemon --console=plain
    if ($LASTEXITCODE -ne 0) {
        throw "Debug installation failed (exit code $LASTEXITCODE)."
    }
}
finally {
    Pop-Location
}

& (Join-Path $PSScriptRoot 'push-models.ps1') -Serial $serial -PackageId $packageId

& $adb -s $serial shell am force-stop $packageId
if ($LASTEXITCODE -ne 0) {
    throw "Could not stop the previous M0 process (exit code $LASTEXITCODE)."
}

& $adb -s $serial shell monkey -p $packageId -c android.intent.category.LAUNCHER 1
if ($LASTEXITCODE -ne 0) {
    throw "M0 launch failed (exit code $LASTEXITCODE)."
}

Write-Host "M0 is running on $serial."
