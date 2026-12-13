<#
.SYNOPSIS
Runs the golden-set evaluation on a phone or emulator and pulls the report.

.DESCRIPTION
One command, no UI: builds the :eval test APK, installs it, pushes the corpus to the test package's
own storage, runs the instrumented evaluation (ingest every document, ask every query through the
real RetrievalPipeline, score the answers), pulls latest.md / latest.json into eval\report, and
removes the corpus and the test APK from the device again.

The corpus is real, private data and lives outside the repository (S:\M0-eval by default). The
report holds only ids, failure codes and 8-character hashes, never a value, so it can be pasted into
DAILY_LOG.md. The evaluation uses the test package's own database; the installed M0 app is untouched.

Corpus layout (see docs\07-quality\EVAL_GOLDEN_SET.md):
    <Corpus>\manifest.json    documents and the identifiers each one contains
    <Corpus>\queries.json     queries with route, state and expected answer
    <Corpus>\docs\...         the files the manifest points at

Exit code: 0 every threshold met, 1 a hard gate failed (false answer or must-not-answer),
2 a threshold missed with the hard gates intact, 3 the run itself failed.

.EXAMPLE
.\scripts\run-eval.ps1 -Sample
Runs the synthetic corpus in eval\sample (a harness check, not a quality measurement).

.EXAMPLE
.\scripts\run-eval.ps1
Runs S:\M0-eval and writes eval\report\latest.md and latest.json (the previous latest becomes previous.*).
#>
[CmdletBinding()]
param(
    [string]$Corpus = 'S:\M0-eval',
    [switch]$Sample,
    # Query file inside the corpus folder (default queries.json).
    [string]$Queries = 'queries.json',
    [string]$Report,
    [string]$Serial,
    # Reuse an already built test APK (for example one built through the serialised build wrapper).
    [switch]$SkipBuild,
    [switch]$KeepOnDevice
)

$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

$projectRoot = Split-Path -Parent $PSScriptRoot
$testPackage = 'app.m0.eval.test'
$runner = "$testPackage/app.m0.eval.EvalInstrumentation"
$apk = Join-Path $projectRoot 'eval\build\outputs\apk\androidTest\debug\eval-debug-androidTest.apk'
$deviceHome = "/sdcard/Android/data/$testPackage/files"

if ($Sample) { $Corpus = Join-Path $projectRoot 'eval\sample' }
if ([string]::IsNullOrWhiteSpace($Report)) {
    # The sample gets its own folder so it never becomes the "previous run" of a real evaluation.
    $Report = if ($Sample) { Join-Path $projectRoot 'eval\report\sample' } else { Join-Path $projectRoot 'eval\report' }
}

function Fail([string]$message) {
    Write-Host "run-eval: $message" -ForegroundColor Red
    exit 3
}

# ---- corpus --------------------------------------------------------------------------------------
if (-not (Test-Path (Join-Path $Corpus 'manifest.json'))) {
    Fail @"
No corpus at '$Corpus' (manifest.json is missing).

The golden-set corpus is real documents plus two hand-written files, and nothing in the repository
can stand in for it. Create:
    $Corpus\manifest.json     see eval\manifest.example.json
    $Corpus\queries.json      see eval\queries.example.json
    $Corpus\docs\             the files the manifest lists
Steps and the full format: docs\07-quality\EVAL_GOLDEN_SET.md. To check the harness itself
without a corpus, run:  .\scripts\run-eval.ps1 -Sample
"@
}
if (-not (Test-Path (Join-Path $Corpus $Queries))) { Fail "Query file not found: $(Join-Path $Corpus $Queries)" }

# ---- adb and device ------------------------------------------------------------------------------
$adb = $null
foreach ($candidate in @(
        'S:\android_studio\Sdk\platform-tools\adb.exe',
        $(if ($env:ANDROID_SDK_ROOT) { Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe' }),
        $(if ($env:ANDROID_HOME) { Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe' }))) {
    if ($candidate -and (Test-Path $candidate)) { $adb = $candidate; break }
}
if (-not $adb) {
    $onPath = Get-Command adb -ErrorAction SilentlyContinue
    if ($onPath) { $adb = $onPath.Source } else { Fail 'adb was not found. Install the Android platform-tools or set ANDROID_SDK_ROOT.' }
}

$devices = @(
    (& $adb devices) | Select-Object -Skip 1 | ForEach-Object {
        if ($_ -match '^(?<serial>\S+)\s+device$') { $matches.serial }
    }
)
if ($Serial) {
    if ($devices -notcontains $Serial) { Fail "Device '$Serial' is not connected and authorized. adb devices: $($devices -join ', ')" }
    $target = $Serial
} elseif ($devices.Count -eq 1) {
    $target = $devices[0]
} elseif ($devices.Count -eq 0) {
    Fail 'No device found. Start the emulator (scripts\run-android.ps1) or connect a phone with USB debugging on.'
} else {
    Fail "More than one device is connected ($($devices -join ', ')). Pass -Serial <id>."
}
function Adb { & $adb -s $target @args }
Write-Host "run-eval: device $target, corpus $Corpus"

# ---- build and install ---------------------------------------------------------------------------
if (-not $SkipBuild) {
    $env:GRADLE_USER_HOME = (Resolve-Path (Join-Path $projectRoot '.gradle-user-home')).Path
    $env:GRADLE_OPTS = "-Djava.io.tmpdir=$((Resolve-Path (Join-Path $projectRoot '.tooling\tmp')).Path)"
    Push-Location $projectRoot
    try {
        & .\gradlew.bat :eval:assembleDebugAndroidTest --no-daemon --console=plain
        if ($LASTEXITCODE -ne 0) { Fail "Building the eval test APK failed (exit code $LASTEXITCODE)." }
    } finally { Pop-Location }
}
if (-not (Test-Path $apk)) { Fail "Test APK not found: $apk" }
Adb install -r -t $apk | Out-Host
if ($LASTEXITCODE -ne 0) { Fail 'Installing the eval test APK failed.' }

# ---- push corpus ---------------------------------------------------------------------------------
Adb shell "rm -rf $deviceHome/corpus $deviceHome/report $deviceHome/previous.json" | Out-Null
Adb shell "mkdir -p $deviceHome/corpus $deviceHome/report" | Out-Null
Adb push "$($Corpus.TrimEnd('\'))\." "$deviceHome/corpus" | Out-Host
$pushed = (Adb shell "ls $deviceHome/corpus/manifest.json 2>/dev/null") -join ''
if ($pushed -notmatch 'manifest\.json') {
    Fail "The corpus did not reach $deviceHome/corpus. On Android 11+ adb can only write there from a userdebug/emulator image or with USB debugging (Security settings) enabled."
}
$latestJson = Join-Path $Report 'latest.json'
if (Test-Path $latestJson) { Adb push $latestJson "$deviceHome/previous.json" | Out-Null }

# ---- run -----------------------------------------------------------------------------------------
$build = 'unknown'
try {
    $sha = (& git -C $projectRoot rev-parse --short HEAD 2>$null)
    if ($LASTEXITCODE -eq 0 -and $sha) {
        $dirty = (& git -C $projectRoot status --porcelain -- . ':!eval/report' 2>$null)
        $build = if ($dirty) { "$sha-dirty" } else { "$sha" }
    }
} catch { }
$corpusName = (Split-Path -Leaf $Corpus) -replace '[^A-Za-z0-9._-]', '_'

Write-Host 'run-eval: running (ingest runs OCR on every image and scanned PDF; a 200-document corpus can take many minutes) ...'
$instrumentArgs = @(
    'shell', 'am', 'instrument', '-w',
    '-e', 'corpus', "$deviceHome/corpus",
    '-e', 'report', "$deviceHome/report",
    '-e', 'previous', "$deviceHome/previous.json",
    '-e', 'queries', $Queries,
    '-e', 'build', $build,
    '-e', 'corpusName', $corpusName,
    $runner
)
# Windows PowerShell turns any adb stderr line into a terminating error under 'Stop'.
$ErrorActionPreference = 'Continue'
$output = & $adb -s $target @instrumentArgs 2>&1 | ForEach-Object { "$_" }
$ErrorActionPreference = 'Stop'
$output | Out-Host
$resultLine = $output | Where-Object { $_ -match 'M0EVAL_RESULT' } | Select-Object -Last 1
if (($output | Where-Object { $_ -match 'M0EVAL_ERROR' }) -or -not $resultLine) {
    Fail 'The evaluation did not finish. See the output above; "adb logcat -s M0Eval" has the device-side log.'
}

# ---- pull ----------------------------------------------------------------------------------------
New-Item -ItemType Directory -Force -Path $Report | Out-Null
$staging = Join-Path $Report '.pull'
Remove-Item -Recurse -Force $staging -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $staging | Out-Null
Adb pull "$deviceHome/report/latest.md" (Join-Path $staging 'latest.md') | Out-Null
Adb pull "$deviceHome/report/latest.json" (Join-Path $staging 'latest.json') | Out-Null
if (-not (Test-Path (Join-Path $staging 'latest.json'))) { Fail 'Could not pull the report from the device.' }
foreach ($extension in @('md', 'json')) {
    $old = Join-Path $Report "latest.$extension"
    if (Test-Path $old) { Move-Item -Force $old (Join-Path $Report "previous.$extension") }
    Move-Item -Force (Join-Path $staging "latest.$extension") $old
}
Remove-Item -Recurse -Force $staging -ErrorAction SilentlyContinue

if (-not $KeepOnDevice) {
    # Real documents leave the device with the test package.
    Adb uninstall $testPackage | Out-Null
}

# ---- summary -------------------------------------------------------------------------------------
$result = Get-Content -Raw -Encoding UTF8 $latestJson | ConvertFrom-Json
Write-Host ''
Write-Host "Report: $(Join-Path $Report 'latest.md')"
foreach ($metric in $result.metrics) {
    $percent = if ($null -ne $metric.value) { '{0,6:N1}%' -f ($metric.value * 100) } else { '   n/a ' }
    $status = $metric.status.ToUpper()
    $gate = if ($metric.hardGate) { ' HARD GATE' } else { '' }
    Write-Host ('[{0,-4}] {1,-44} {2}{3}' -f $status, $metric.label, $percent, $gate)
}
if (-not $result.gates.hardGatesPassed) {
    Write-Host 'HARD GATE FAILED: a wrong identifier was returned or a must-not-answer query was answered.' -ForegroundColor Red
    exit 1
}
if (-not $result.gates.thresholdsPassed) {
    Write-Host 'Hard gates intact, but at least one threshold is missed.' -ForegroundColor Yellow
    exit 2
}
Write-Host 'All thresholds met.' -ForegroundColor Green
exit 0
