# Copies the default GGUF models from S:\M0\models to a connected device's app-specific external
# directory. On next launch M0 moves them into private storage and deletes these copies, so only
# one copy stays on the phone. No storage permission is involved.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [string]$PackageId = 'app.m0.personal',
    [string]$ModelsDir = (Join-Path (Split-Path -Parent $PSScriptRoot) 'models')
)

$ErrorActionPreference = 'Stop'
$adb = 'S:\android_studio\Sdk\platform-tools\adb.exe'
$models = @(Get-ChildItem -Path $ModelsDir -Filter *.gguf -File -ErrorAction SilentlyContinue)
if ($models.Count -eq 0) {
    throw "No .gguf files in $ModelsDir. Run .\scripts\download-default-models.ps1 first."
}

$remoteDir = "/sdcard/Android/data/$PackageId/files/models"
& $adb -s $Serial shell mkdir -p $remoteDir
if ($LASTEXITCODE -ne 0) { throw "Could not create $remoteDir on $Serial." }

foreach ($model in $models) {
    # Skip a model M0 already adopted: it is gone from the external directory but present privately.
    & $adb -s $Serial shell run-as $PackageId test -f "files/local_models/$($model.Name)" 2>$null
    if ($LASTEXITCODE -eq 0) {
        Write-Host "$($model.Name) is already installed on $Serial; skipped."
        continue
    }
    Write-Host "Pushing $($model.Name) ($([math]::Round($model.Length / 1MB)) MB)..."
    & $adb -s $Serial push $model.FullName "$remoteDir/$($model.Name)"
    if ($LASTEXITCODE -ne 0) { throw "adb push failed for $($model.Name)." }
}
# The Gemma Terms require the NOTICE to accompany distributed weights; it stays in this directory.
$notice = Join-Path $ModelsDir 'NOTICE'
if (Test-Path $notice) {
    & $adb -s $Serial push $notice "$remoteDir/NOTICE" | Out-Null
}
Write-Host "Models are on $Serial. Open M0 once; it moves them into private storage."
