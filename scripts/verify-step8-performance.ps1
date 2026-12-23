param(
    [Parameter(Mandatory = $true)][string]$ConfigPath,
    [int]$DurationMinutes = 30,
    [int]$Port = 3323,
    [string]$Label = 'stability',
    [int]$SaturatedWorkers = 1,
    [string]$NodePath = 'node',
    [string]$ResultRoot = 'target\step8-performance'
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $repoRoot 'backend'
. (Join-Path $PSScriptRoot 'verification-common.ps1')
$jar = Get-GatewayArtifactPath -BackendPath $backend
if (-not (Test-Path -LiteralPath $jar)) {
    throw "Backend jar not found: $jar. Run mvnw -DskipTests package first."
}
if (-not (Get-Command $NodePath -ErrorAction SilentlyContinue)) {
    throw "Node executable not found: $NodePath"
}
if (-not (Test-Path -LiteralPath (Join-Path $backend 'mvnw.cmd'))) {
    throw 'Maven wrapper not found under backend'
}
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) {
    throw 'JAVA_HOME must point to a JDK 17 installation'
}
if (-not (Test-Path -LiteralPath $ConfigPath)) {
    throw "MySQL test config not found: $ConfigPath"
}
if (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue) {
    throw "Port $Port is already in use; refusing to stop an existing service"
}

$config = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json
$env:MYSQL_HOST = [string]$config.host
$env:MYSQL_PORT = [string]$config.port
$env:MYSQL_USER = [string]$config.username
$env:MYSQL_PASSWORD = [string]$config.password
if (-not $env:MYSQL_HOST -or -not $env:MYSQL_PORT -or -not $env:MYSQL_USER -or -not $env:MYSQL_PASSWORD) {
    throw 'MySQL test config is missing host/port/username/password'
}

$suffix = [guid]::NewGuid().ToString('N').Substring(0, 12)
$metaSchema = "gateway_step8_perf_meta_$suffix"
$targetSchema = "gateway_step8_perf_target_$suffix"
$resultDir = Join-Path $repoRoot (Join-Path $ResultRoot "$Label-$suffix")
New-Item -ItemType Directory -Force -Path $resultDir | Out-Null
$appOut = Join-Path $resultDir 'app.out.log'
$appErr = Join-Path $resultDir 'app.err.log'
$setupOut = Join-Path $resultDir 'setup-app.out.log'
$setupErr = Join-Path $resultDir 'setup-app.err.log'
$lockOut = Join-Path $resultDir 'lock-helper.out.log'
$lockErr = Join-Path $resultDir 'lock-helper.err.log'
$clientResult = Join-Path $resultDir 'client-result.json'
$logStats = Join-Path $resultDir 'log-stats.json'
$monitorFile = Join-Path $resultDir 'process-samples.csv'
$nodeLog = Join-Path $resultDir 'node.log'
$storageRoot = Join-Path $resultDir 'storage'
$lockStop = Join-Path $resultDir 'lock.stop'

$saved = @{}
$names = @(
    'MYSQL_HOST', 'MYSQL_PORT', 'MYSQL_USER', 'MYSQL_PASSWORD',
    'SPRING_DATASOURCE_URL', 'SPRING_DATASOURCE_USERNAME', 'SPRING_DATASOURCE_PASSWORD',
    'SPRING_DATASOURCE_DRIVER_CLASS_NAME', 'APP_ADMIN_PASSWORD',
    'PERF_BASE_URL', 'PERF_DURATION_SECONDS', 'PERF_TARGET_SCHEMA', 'PERF_OUTPUT',
    'PERF_ADMIN_PASSWORD', 'PERF_LABEL', 'PERF_SATURATED_WORKERS'
)
foreach ($name in $names) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
$classpath = $null
$setupApp = $null
$app = $null
$lockHelper = $null
$monitorJob = $null

function Wait-Ready([string]$tag) {
    for ($i = 0; $i -lt 120; $i++) {
        try {
            $probe = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/api/auth/public-config" -UseBasicParsing -TimeoutSec 2
            if ($probe.StatusCode -eq 200) {
                return $true
            }
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    throw "Gateway ($tag) did not become ready on port $Port"
}

function Stop-StartedProcess($process, [string]$tag) {
    if ($process -and -not $process.HasExited) {
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        for ($i = 0; $i -lt 40; $i++) {
            if (-not (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)) {
                break
            }
            Start-Sleep -Milliseconds 250
        }
    }
}

function Stop-LockHelper {
    if (-not $lockHelper) {
        return
    }
    if (-not $lockHelper.HasExited) {
        Set-Content -LiteralPath $lockStop -Value 'stop' -Encoding ascii -Force
        for ($i = 0; $i -lt 50; $i++) {
            if ($lockHelper.HasExited) {
                break
            }
            Start-Sleep -Milliseconds 200
        }
    }
    if (-not $lockHelper.HasExited) {
        Stop-Process -Id $lockHelper.Id -Force -ErrorAction SilentlyContinue
        $lockHelper.WaitForExit(5000) | Out-Null
    }
}

function Start-Gateway([string]$tag, [string]$outLog, [string]$errLog) {
    $appArgs = @(
        '-jar', $jar,
        "--server.port=$Port",
        "--app.storage.root=$storageRoot",
        "--app.security.allowed-origins=http://127.0.0.1:$Port,http://localhost:$Port"
    )
    $process = Start-Process -FilePath $java -ArgumentList $appArgs -WorkingDirectory $backend `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
    if (-not (Wait-Ready $tag)) {
        Stop-StartedProcess $process $tag
        throw "Gateway ($tag) did not become ready"
    }
    return $process
}

Push-Location $backend
try {
    & ./mvnw.cmd -q -DskipTests test-compile dependency:build-classpath "-Dmdep.outputFile=target\classpath.txt"
    if ($LASTEXITCODE -ne 0) {
        throw 'Maven test-compile/dependency:build-classpath failed'
    }
    $dependencies = (Get-Content -LiteralPath 'target\classpath.txt' -Raw).Trim()
    $classpath = "target\test-classes;target\classes;$dependencies"

    & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin create $metaSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not create meta schema' }
    & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin create $targetSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not create target schema' }
    & $java -cp $classpath com.harrystation.ingest.tools.Step8PerfTarget create-target $targetSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not seed target schema' }

    $env:SPRING_DATASOURCE_URL = "jdbc:mysql://$($env:MYSQL_HOST):$($env:MYSQL_PORT)/${metaSchema}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000"
    $env:SPRING_DATASOURCE_USERNAME = $env:MYSQL_USER
    $env:SPRING_DATASOURCE_PASSWORD = $env:MYSQL_PASSWORD
    $env:SPRING_DATASOURCE_DRIVER_CLASS_NAME = 'com.mysql.cj.jdbc.Driver'
    $env:APP_ADMIN_PASSWORD = 'admin'

    # First start runs Flyway and creates the initial admin. Stop it, tune the
    # startup-only scheduler sizes, then start the measured instance.
    $setupApp = Start-Gateway 'setup' $setupOut $setupErr
    Stop-StartedProcess $setupApp 'setup'
    $setupApp = $null

    & $java -cp $classpath com.harrystation.ingest.tools.Step8PerfTarget set-meta-config $metaSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not set meta performance configuration' }

    $app = Start-Gateway 'measured' $appOut $appErr

    $lockSeconds = $DurationMinutes * 60 + 180
    $lockArgs = @('-cp', $classpath, 'com.harrystation.ingest.tools.Step8PerfTarget',
        'hold-lock', $targetSchema, [string]$lockSeconds, $lockStop)
    $lockHelper = Start-Process -FilePath $java -ArgumentList $lockArgs -WorkingDirectory $backend `
        -RedirectStandardOutput $lockOut -RedirectStandardError $lockErr -PassThru -WindowStyle Hidden

    Start-Sleep -Seconds 2

    $monitorJob = Start-Job -ArgumentList $app.Id, $monitorFile, $env:JAVA_HOME -ScriptBlock {
        param($AppPid, $Path, $Jdk)
        while (Get-Process -Id $AppPid -ErrorAction SilentlyContinue) {
            $p = Get-Process -Id $AppPid
            $line = "{0},{1},{2},{3},{4}" -f (Get-Date -Format o), [math]::Round($p.CPU, 2), $p.WorkingSet64, $p.Threads.Count, $p.HandleCount
            Add-Content -LiteralPath $Path -Value $line
            & (Join-Path $Jdk 'bin\jstat.exe') -gc $AppPid 2>$null | Select-Object -Last 1 | Add-Content -LiteralPath $Path
            Start-Sleep -Seconds 10
        }
    }

    $env:PERF_BASE_URL = "http://127.0.0.1:$Port"
    $env:PERF_DURATION_SECONDS = [string]($DurationMinutes * 60)
    $env:PERF_TARGET_SCHEMA = $targetSchema
    $env:PERF_OUTPUT = $clientResult
    $env:PERF_ADMIN_PASSWORD = 'Step8PerfAdmin-9!'
    $env:PERF_LABEL = $Label
    $env:PERF_SATURATED_WORKERS = [string]$SaturatedWorkers
    & $NodePath (Join-Path $PSScriptRoot 'step8-performance-load.mjs') 2>&1 | Tee-Object -FilePath $nodeLog
    if ($LASTEXITCODE -ne 0) {
        throw 'Performance load generator failed'
    }

    $client = Get-Content -LiteralPath $clientResult -Raw | ConvertFrom-Json
    # PowerShell 7 may deserialize ISO dates as DateTime; never pass its locale-dependent ToString().
    $sinceIso = ([datetimeoffset]$client.startedAt).UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'", [Globalization.CultureInfo]::InvariantCulture)
    & $java -cp $classpath com.harrystation.ingest.tools.Step8PerfTarget stats $metaSchema $sinceIso $logStats
    if ($LASTEXITCODE -ne 0) { throw 'Could not aggregate data call logs' }

    $logged = Get-Content -LiteralPath $logStats -Raw | ConvertFrom-Json
    if ([long]$logged.total -ne [long]$client.runtimeAfter.metrics.executedCount) {
        throw 'Data-call log count does not match completed data executions'
    }
    "PERF_LOG_COUNT_MATCH=$($logged.total)"
    Stop-LockHelper
    if ($monitorJob) {
        Stop-Job -Job $monitorJob -ErrorAction SilentlyContinue
        Remove-Job -Job $monitorJob -Force -ErrorAction SilentlyContinue
        $monitorJob = $null
    }
    Stop-StartedProcess $app 'measured'
    $app = $null

    Get-Content -LiteralPath $monitorFile -ErrorAction SilentlyContinue | Select-Object -First 4
    Write-Output "PERF_RESULT_DIR=$resultDir"
    Write-Output "PERF_CLIENT_RESULT=$clientResult"
    Write-Output "PERF_LOG_STATS=$logStats"
} finally {
    if ($monitorJob) {
        Stop-Job -Job $monitorJob -ErrorAction SilentlyContinue
        Remove-Job -Job $monitorJob -Force -ErrorAction SilentlyContinue
    }
    Stop-LockHelper
    if ($app -and -not $app.HasExited) { Stop-Process -Id $app.Id -Force -ErrorAction SilentlyContinue }
    if ($setupApp -and -not $setupApp.HasExited) { Stop-Process -Id $setupApp.Id -Force -ErrorAction SilentlyContinue }
    if ($metaSchema -and $metaSchema.StartsWith('gateway_step8_perf_meta_') -and $classpath) {
        & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin drop $metaSchema | Out-Null
    }
    if ($targetSchema -and $targetSchema.StartsWith('gateway_step8_perf_target_') -and $classpath) {
        & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin drop $targetSchema | Out-Null
    }
    foreach ($name in $names) {
        if ($null -eq $saved[$name]) { Remove-Item -LiteralPath ("Env:" + $name) -ErrorAction SilentlyContinue } else { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
    }
    $resolvedDelete = [IO.Path]::GetFullPath($storageRoot)
    $allowedDeleteRoot = [IO.Path]::GetFullPath($repoRoot).TrimEnd([char[]]'\/') + [IO.Path]::DirectorySeparatorChar
    if (-not $resolvedDelete.StartsWith($allowedDeleteRoot,[StringComparison]::OrdinalIgnoreCase)) { throw 'Refusing cleanup outside verification workspace' }
    Remove-Item -LiteralPath $storageRoot -Recurse -Force -ErrorAction SilentlyContinue
    Pop-Location
}
