param(
    [int]$Port = 3318,
    [string]$ScreenshotDir = 'docs/step8-screenshots'
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$target = Join-Path $PSScriptRoot 'verify-step7-browser.ps1'
if (-not (Test-Path -LiteralPath $target)) {
    throw "Browser verification script not found: $target"
}
& $target -Port $Port -ScreenshotDir $ScreenshotDir
exit $LASTEXITCODE
