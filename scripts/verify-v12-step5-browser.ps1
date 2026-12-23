param(
    [int]$Port = 3320,
    [string]$JarPath = '',
    [string]$TestFile = 'frontend/tests/v12-step5.e2e.mjs',
    [string]$ScreenshotDir = 'docs/step5-screenshots',
    [string]$NodePath = 'node',
    [string]$EdgePath = 'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $repoRoot 'backend'
$frontend = Join-Path $repoRoot 'frontend'
$h2Jar = Get-ChildItem (Join-Path $env:USERPROFILE '.m2\repository\com\h2database\h2') -Recurse -Filter 'h2-*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch 'sources|javadoc' } |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1
if (-not $h2Jar) {
    throw 'H2 jar not found under the Maven repository.'
}
if (-not (Get-Command $NodePath -ErrorAction SilentlyContinue)) {
    throw "Node executable not found: $NodePath"
}
if (-not (Test-Path -LiteralPath $EdgePath)) {
    throw "Edge executable not found: $EdgePath"
}
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) {
    throw 'JAVA_HOME must point to a JDK 17 installation'
}
$screenshotFull = if ([System.IO.Path]::IsPathRooted($ScreenshotDir)) {
    $ScreenshotDir
} else {
    Join-Path $repoRoot $ScreenshotDir
}
New-Item -ItemType Directory -Force -Path $screenshotFull | Out-Null

$tempRoot = Join-Path $env:TEMP ('aig-v12-step5-browser-' + [guid]::NewGuid().ToString('N').Substring(0, 10))
$tempSource = $null
$targetFile = Join-Path $backend ("target\step5-browser-target-" + [guid]::NewGuid().ToString('N'))
$targetUrl = "jdbc:h2:file:$($targetFile.Replace('\', '/'))" + ";MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE"
$metaUrl = "jdbc:h2:mem:step5browser" + [guid]::NewGuid().ToString('N') + ";MODE=MySQL;DB_CLOSE_DELAY=-1"
$targetPassword = 'Step5Target-9!'
$outLog = Join-Path $env:TEMP ("aig-v12-step5-app-" + [guid]::NewGuid().ToString('N') + '.out.log')
$errLog = Join-Path $env:TEMP ("aig-v12-step5-app-" + [guid]::NewGuid().ToString('N') + '.err.log')
$app = $null
$saved = @{}
$names = @('BASE_URL', 'TARGET_H2_URL', 'TARGET_H2_PASSWORD', 'H2_JAR_PATH', 'SCREENSHOT_DIR', 'EDGE_PATH')
foreach ($name in $names) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

try {
    if ($JarPath) {
        $jar = (Resolve-Path -LiteralPath $JarPath).Path
    } else {
        New-Item -ItemType Directory -Path $tempRoot | Out-Null
        $tempSource = Join-Path $tempRoot 'backend'
        New-Item -ItemType Directory -Path $tempSource | Out-Null
        Get-ChildItem -LiteralPath $backend -Force |
            Where-Object {
                $_.Name -ne 'target' -and $_.Name -ne 'data' -and $_.Name -ne 'storage' -and
                $_.Name -notlike '*.mv.db' -and $_.Name -notlike '*.trace.db'
            } |
            Copy-Item -Destination $tempSource -Recurse -Force
        Push-Location $tempSource
        try {
            & .\mvnw.cmd -q -DskipTests package
            if ($LASTEXITCODE -ne 0) {
                throw 'Isolated Step 5 package failed'
            }
        } finally {
            Pop-Location
        }
        $candidate = Get-ChildItem -LiteralPath (Join-Path $tempSource 'target') -Filter 'ai-ingest-gateway-*.jar' |
            Where-Object { $_.Name -notmatch 'original' } |
            Select-Object -First 1
        if (-not $candidate) {
            throw 'Isolated Step 5 jar not found'
        }
        $jar = $candidate.FullName
    }

    & $java -cp $h2Jar.FullName org.h2.tools.Shell `
        -url $targetUrl -user sa -password $targetPassword `
        -sql "CREATE TABLE AI_SCORE (ID BIGINT AUTO_INCREMENT PRIMARY KEY, CODE VARCHAR(64) NOT NULL, USER_ID BIGINT NOT NULL); CREATE TABLE OTHER_TABLE (ID BIGINT AUTO_INCREMENT PRIMARY KEY, CODE VARCHAR(64) NOT NULL); INSERT INTO AI_SCORE (CODE, USER_ID) VALUES ('seed-1', 1), ('seed-2', 2), ('seed-3', 3), ('seed-4', 4), ('seed-5', 5), ('seed-6', 6), ('seed-7', 7), ('seed-8', 8), ('seed-9', 9), ('seed-10', 10), ('seed-11', 11);" | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw 'Could not create the Step 5 H2 target tables'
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
        "--app.storage.root=$(Join-Path $tempRoot 'storage')"
    )
    $app = Start-Process -FilePath $java -ArgumentList $appArgs -WorkingDirectory $repoRoot `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
    $ready = $false
    for ($i = 0; $i -lt 120; $i++) {
        if ($app.HasExited) {
            $tail = (Get-Content -LiteralPath $outLog, $errLog -ErrorAction SilentlyContinue | Select-Object -Last 30) -join "`n"
            throw "Isolated Step 5 gateway exited before becoming ready:`n$tail"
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
        throw 'Isolated Step 5 gateway did not become ready'
    }

    $env:BASE_URL = "http://127.0.0.1:$Port"
    $env:TARGET_H2_URL = $targetUrl
    $env:TARGET_H2_PASSWORD = $targetPassword
    $env:H2_JAR_PATH = $h2Jar.FullName
    $env:SCREENSHOT_DIR = $screenshotFull
    $env:EDGE_PATH = $EdgePath
    Push-Location $repoRoot
    try {
        & $NodePath (Join-Path $repoRoot $TestFile)
        if ($LASTEXITCODE -ne 0) {
            throw 'V1.2 Step 5 browser acceptance failed'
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
        if ($null -eq $saved[$name]) {
            Remove-Item -LiteralPath ("Env:" + $name) -ErrorAction SilentlyContinue
        } else {
            [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process')
        }
    }
    Remove-Item -LiteralPath "$targetFile.mv.db", "$targetFile.trace.db" -ErrorAction SilentlyContinue
    if ($tempSource -and (Test-Path -LiteralPath $tempRoot)) {
        $resolved = (Resolve-Path -LiteralPath $tempRoot).Path
        if ($resolved.StartsWith([IO.Path]::GetTempPath(), [StringComparison]::OrdinalIgnoreCase) -and $resolved -like '*aig-v12-step5-browser-*') {
            Remove-Item -LiteralPath $resolved -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
    Remove-Item -LiteralPath $outLog, $errLog -ErrorAction SilentlyContinue
}
