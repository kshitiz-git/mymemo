param (
    [string]$TargetDir = "$PSScriptRoot\..\models"
)

$ErrorActionPreference = "Stop"

Write-Host "== M0 Default Model Provisioning ==" -ForegroundColor Cyan
Write-Host "Target directory: $TargetDir"

if (-not (Test-Path $TargetDir)) {
    New-Item -ItemType Directory -Path $TargetDir -Force | Out-Null
}

$Models = @(
    @{
        Name = "embeddinggemma-300M-qat-Q4_0.gguf"
        Url  = "https://huggingface.co/ggml-org/embeddinggemma-300M-qat-q4_0-GGUF/resolve/main/embeddinggemma-300M-qat-Q4_0.gguf"
        MinBytes = 250000000
    },
    @{
        Name = "gemma-3-1b-it-Q4_K_M.gguf"
        Url  = "https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf"
        MinBytes = 800000000
    }
)

foreach ($model in $Models) {
    $outFile = Join-Path $TargetDir $model.Name
    Write-Host "`nChecking $($model.Name)..." -ForegroundColor Yellow

    $needsDownload = $true
    if (Test-Path $outFile) {
        $len = (Get-Item $outFile).Length
        if ($len -ge $model.MinBytes) {
            # Check magic bytes
            $magic = [System.Text.Encoding]::ASCII.GetString([System.IO.File]::ReadAllBytes($outFile)[0..3])
            if ($magic -eq "GGUF") {
                Write-Host "$($model.Name) already present and valid ($([math]::Round($len/1MB, 2)) MB)." -ForegroundColor Green
                $needsDownload = $false
            } else {
                Write-Warning "Existing file has invalid GGUF magic header. Re-downloading."
            }
        } else {
            Write-Host "Existing file is incomplete ($([math]::Round($len/1MB, 2)) MB). Resuming download..."
        }
    }

    if ($needsDownload) {
        Write-Host "Downloading from $($model.Url)..." -ForegroundColor Cyan
        & curl.exe -L -C - --fail --retry 5 --retry-delay 3 -o $outFile $model.Url
        if ($LASTEXITCODE -ne 0) {
            throw "Failed to download $($model.Name) (exit code $LASTEXITCODE)"
        }

        # Verify header
        $magic = [System.Text.Encoding]::ASCII.GetString([System.IO.File]::ReadAllBytes($outFile)[0..3])
        if ($magic -ne "GGUF") {
            Remove-Item $outFile -Force
            throw "Downloaded file $($model.Name) does not have valid GGUF magic header!"
        }
        $finalSize = (Get-Item $outFile).Length
        Write-Host "Successfully verified $($model.Name) ($([math]::Round($finalSize/1MB, 2)) MB)." -ForegroundColor Green
    }
}

Write-Host "`nAll default models verified successfully." -ForegroundColor Green
