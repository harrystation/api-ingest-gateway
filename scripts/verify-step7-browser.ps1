param(
    [int]$Port = 3318,
    [string]$ScreenshotDir = 'docs/step7-screenshots',
    [string]$NodePath = 'node'
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $repoRoot 'backend'
. (Join-Path $PSScriptRoot 'verification-common.ps1')
$frontend = Join-Path $repoRoot 'frontend'
$jar = Get-GatewayArtifactPath -BackendPath $backend
$h2Jar = Get-ChildItem (Join-Path $env:USERPROFILE '.m2\repository\com\h2database\h2') -Recurse -Filter 'h2-*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch 'sources|javadoc' } |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1
if (-not (Test-Path -LiteralPath $jar)) {
    throw "Backend jar not found: $jar. Run mvnw -DskipTests package first."
}
if (-not $h2Jar) {
    throw 'H2 jar not found under the Maven repository.'
}
if (-not (Get-Command $NodePath -ErrorAction SilentlyContinue)) {
    throw "Node executable not found: $NodePath"
}
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) {
    throw 'JAVA_HOME must point to a JDK 17 installation'
}
if (-not (Test-Path -LiteralPath $frontend)) {
    throw "Frontend directory not found: $frontend"
}
$screenshotFull = if ([System.IO.Path]::IsPathRooted($ScreenshotDir)) {
    $ScreenshotDir
} else {
    Join-Path $repoRoot $ScreenshotDir
}
New-Item -ItemType Directory -Force -Path $screenshotFull | Out-Null

$targetFile = Join-Path $backend ("target\step7-browser-target-" + [guid]::NewGuid().ToString('N'))
$targetUrl = "jdbc:h2:file:$($targetFile.Replace('\', '/'))" + ";MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE"
$metaUrl = "jdbc:h2:mem:step7browser" + [guid]::NewGuid().ToString('N') + ";MODE=MySQL;DB_CLOSE_DELAY=-1"
$targetPassword = 'BrowserTarget-9!'
$outLog = Join-Path $backend 'target\step7-browser-app.out.log'
$errLog = Join-Path $backend 'target\step7-browser-app.err.log'
Remove-Item -LiteralPath $outLog, $errLog -ErrorAction SilentlyContinue
$app = $null
$saved = @{}
$names = @('BASE_URL', 'TARGET_H2_URL', 'TARGET_H2_PASSWORD', 'H2_JAR_PATH', 'SCREENSHOT_DIR', 'EDGE_PATH')
foreach ($name in $names) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

try {
    $h2Args = @(
        '-cp', $h2Jar.FullName, 'org.h2.tools.Shell',
        '-url', $targetUrl, '-user', 'sa', '-password', $targetPassword,
        '-sql', 'CREATE TABLE BROWSER_T (ID BIGINT PRIMARY KEY, CODE VARCHAR(64), NAME VARCHAR(128))'
    )
    & $java @h2Args | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw 'Could not create the target H2 browser table'
    }

    $appArgs = @(
        '-jar', $jar,
        "--server.port=$Port",
        "--spring.datasource.url=$metaUrl",
        '--spring.datasource.username=sa',
        '--spring.datasource.password=',
        '--app.admin.username=admin',
        '--app.admin.password=admin',
        "--app.security.allowed-origins=http://127.0.0.1:$Port,http://localhost:$Port",
        "--app.storage.root=$(Join-Path $backend 'target\step7-browser-storage')"
    )
    $app = Start-Process -FilePath $java -ArgumentList $appArgs -WorkingDirectory $backend `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
    $ready = $false
    for ($i = 0; $i -lt 120; $i++) {
        if ($app.HasExited) {
            $tail = (Get-Content -LiteralPath $outLog, $errLog -ErrorAction SilentlyContinue | Select-Object -Last 25) -join "`n"
            throw "Gateway exited before becoming ready:`n$tail"
        }
        try {
            $probe = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/api/auth/public-config" -UseBasicParsing -TimeoutSec 2
            if ($probe.StatusCode -eq 200) {
                $ready = $true
                break
            }
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    if (-not $ready) {
        throw 'Gateway did not become ready for the browser test'
    }

    $env:BASE_URL = "http://127.0.0.1:$Port"
    $env:TARGET_H2_URL = $targetUrl
    $env:TARGET_H2_PASSWORD = $targetPassword
    $env:H2_JAR_PATH = $h2Jar.FullName
    $env:SCREENSHOT_DIR = $screenshotFull
    $env:EDGE_PATH = 'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
    Push-Location $repoRoot
    try {
        & $NodePath (Join-Path $frontend 'tests\step7-admin.e2e.mjs')
        if ($LASTEXITCODE -ne 0) {
            throw 'Browser acceptance test failed'
        }
    } finally {
        Pop-Location
    }
    'BROWSER_RESULT=PASS'
} finally {
    if ($app -and -not $app.HasExited) {
        Stop-Process -Id $app.Id -Force -ErrorAction SilentlyContinue
        Start-Sleep -Milliseconds 800
    }
    foreach ($name in $names) {
        if ($null -eq $saved[$name]) { Remove-Item -LiteralPath ("Env:" + $name) -ErrorAction SilentlyContinue } else { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
    }
    Remove-Item -LiteralPath "$targetFile.mv.db", "$targetFile.trace.db" -ErrorAction SilentlyContinue
}
