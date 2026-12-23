param(
    [Parameter(Mandatory = $true)][string]$ConfigPath,
    [int]$AppPort = 3331,
    [int]$JmxPort = 3332,
    [string]$Label = 'shutdown',
    [string]$NodePath = 'node',
    [string]$ResultRoot = 'target\step8-shutdown'
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $repoRoot 'backend'
. (Join-Path $PSScriptRoot 'verification-common.ps1')
$jar = Get-GatewayArtifactPath -BackendPath $backend
if (-not (Test-Path -LiteralPath $jar)) { throw "Backend jar not found: $jar" }
if (-not (Get-Command $NodePath -ErrorAction SilentlyContinue)) { throw "Node executable not found: $NodePath" }
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) { throw 'JAVA_HOME must point to a JDK 17 installation' }
if (-not (Test-Path -LiteralPath $ConfigPath)) { throw "MySQL test config not found: $ConfigPath" }
foreach ($port in @($AppPort, $JmxPort)) {
    if (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) {
        throw "Port $port is already in use; refusing to stop an existing service"
    }
}

$config = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json
$env:MYSQL_HOST = [string]$config.host
$env:MYSQL_PORT = [string]$config.port
$env:MYSQL_USER = [string]$config.username
$env:MYSQL_PASSWORD = [string]$config.password

$suffix = [guid]::NewGuid().ToString('N').Substring(0, 12)
$targetSchema = "gateway_step8_shutdown_target_$suffix"
$resultDir = Join-Path $repoRoot (Join-Path $ResultRoot "$Label-$suffix")
New-Item -ItemType Directory -Force -Path $resultDir | Out-Null
$markerDir = Join-Path $resultDir 'markers'
New-Item -ItemType Directory -Force -Path $markerDir | Out-Null
$outLog = Join-Path $resultDir 'app.out.log'
$errLog = Join-Path $resultDir 'app.err.log'
$nodeLog = Join-Path $resultDir 'client.log'
$jmxLog = Join-Path $resultDir 'jmx.log'
$lockOut = Join-Path $resultDir 'lock.out.log'
$lockErr = Join-Path $resultDir 'lock.err.log'
$nodeResult = Join-Path $resultDir 'shutdown-result.json'
$lockStop = Join-Path $resultDir 'lock.stop'
$storageRoot = Join-Path $resultDir 'storage'

$saved = @{}
$names = @(
    'MYSQL_HOST', 'MYSQL_PORT', 'MYSQL_USER', 'MYSQL_PASSWORD',
    'SPRING_DATASOURCE_URL', 'SPRING_DATASOURCE_USERNAME', 'SPRING_DATASOURCE_PASSWORD',
    'SPRING_DATASOURCE_DRIVER_CLASS_NAME', 'APP_ADMIN_PASSWORD',
    'SHUTDOWN_BASE_URL', 'SHUTDOWN_TARGET_SCHEMA', 'SHUTDOWN_MARKER_DIR',
    'SHUTDOWN_OUTPUT', 'SHUTDOWN_ADMIN_PASSWORD'
)
foreach ($name in $names) { $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$classpath = $null
$app = $null
$lockHelper = $null
$nodeProcess = $null
$jmxProcess = $null

function Stop-LockHelper {
    if ($lockHelper -and -not $lockHelper.HasExited) {
        Set-Content -LiteralPath $lockStop -Value 'stop' -NoNewline
        if (-not $lockHelper.WaitForExit(10000)) {
            Stop-Process -Id $lockHelper.Id -Force -ErrorAction SilentlyContinue
            throw 'Lock helper failed to release gracefully; verify owned test schema cleanup'
        }
    }
}

function Wait-Ready {
    for ($i = 0; $i -lt 120; $i++) {
        if ($app.HasExited) { break }
        try {
            $probe = Invoke-WebRequest -Uri "http://127.0.0.1:$AppPort/api/auth/public-config" -UseBasicParsing -TimeoutSec 2
            if ($probe.StatusCode -eq 200) { return $true }
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    return $false
}

function Wait-Marker([string]$name, [int]$timeoutSeconds) {
    $deadline = (Get-Date).AddSeconds($timeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-Path -LiteralPath (Join-Path $markerDir $name)) { return $true }
        Start-Sleep -Milliseconds 100
    }
    return $false
}

Push-Location $backend
try {
    & ./mvnw.cmd -q -DskipTests test-compile dependency:build-classpath "-Dmdep.outputFile=target\classpath.txt"
    if ($LASTEXITCODE -ne 0) { throw 'Maven test-compile/dependency:build-classpath failed' }
    $dependencies = (Get-Content -LiteralPath 'target\classpath.txt' -Raw).Trim()
    $classpath = "target\test-classes;target\classes;$dependencies"

    & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin create $targetSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not create shutdown target schema' }
    & $java -cp $classpath com.harrystation.ingest.tools.Step8PerfTarget create-target $targetSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not seed shutdown target' }

    $h2 = "jdbc:h2:mem:step8shutdown_${suffix};MODE=MySQL;DB_CLOSE_DELAY=-1"
    $env:APP_ADMIN_PASSWORD = 'admin'
    $appArgs = @(
        "-Dcom.sun.management.jmxremote.port=$JmxPort",
        '-Dcom.sun.management.jmxremote.authenticate=false',
        '-Dcom.sun.management.jmxremote.ssl=false',
        '-Dcom.sun.management.jmxremote.local.only=true',
        '-Dcom.sun.management.jmxremote.host=127.0.0.1',
        '-Djava.rmi.server.hostname=127.0.0.1',
        '-jar', $jar,
        "--server.port=$AppPort",
        '--server.address=127.0.0.1',
        '--spring.application.admin.enabled=true',
        "--spring.datasource.url=$h2",
        '--spring.datasource.username=sa',
        '--spring.datasource.password=',
        '--spring.datasource.driver-class-name=org.h2.Driver',
        "--app.storage.root=$storageRoot",
        "--app.security.allowed-origins=http://127.0.0.1:$AppPort,http://localhost:$AppPort"
    )
    $app = Start-Process -FilePath $java -ArgumentList $appArgs -WorkingDirectory $backend `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru -WindowStyle Hidden
    if (-not (Wait-Ready)) {
        throw 'Shutdown test gateway did not become ready'
    }
    $startedAt = Get-Date

    $lockArgs = @('-cp', $classpath, 'com.harrystation.ingest.tools.Step8PerfTarget',
        'hold-lock', $targetSchema, '300', $lockStop)
    $lockHelper = Start-Process -FilePath $java -ArgumentList $lockArgs -WorkingDirectory $backend `
        -RedirectStandardOutput $lockOut -RedirectStandardError $lockErr -PassThru -WindowStyle Hidden
    Start-Sleep -Seconds 2

    $env:SHUTDOWN_BASE_URL = "http://127.0.0.1:$AppPort"
    $env:SHUTDOWN_TARGET_SCHEMA = $targetSchema
    $env:SHUTDOWN_MARKER_DIR = $markerDir
    $env:SHUTDOWN_OUTPUT = $nodeResult
    $env:SHUTDOWN_ADMIN_PASSWORD = 'Step8ShutdownAdmin-9!'
    $nodeProcess = Start-Process -FilePath $NodePath -ArgumentList @((Join-Path $PSScriptRoot 'step8-shutdown-client.mjs')) `
        -WorkingDirectory $repoRoot -RedirectStandardOutput $nodeLog -RedirectStandardError (Join-Path $resultDir 'client.err.log') `
        -PassThru -WindowStyle Hidden
    if (-not (Wait-Marker 'inflight-ready' 20)) {
        throw 'In-flight and queued requests did not reach the expected state'
    }

    # Announce the shutdown while the active/queued probes are live, then ask
    # the packaged app's SpringApplicationAdmin MXBean to close gracefully.
    Set-Content -LiteralPath (Join-Path $markerDir 'shutdown-requested') -Value '1' -NoNewline
    $jmxArgs = @('-cp', $classpath, 'com.harrystation.ingest.tools.Step8JmxShutdown', [string]$JmxPort)
    $jmxProcess = Start-Process -FilePath $java -ArgumentList $jmxArgs -WorkingDirectory $backend `
        -RedirectStandardOutput $jmxLog -RedirectStandardError (Join-Path $resultDir 'jmx.err.log') `
        -PassThru -WindowStyle Hidden

    # Release the target row lock after the drain has started so the in-flight
    # request can finish within the configured data-plane budget.
    Start-Sleep -Seconds 2
    Stop-LockHelper

    if (-not $nodeProcess.WaitForExit(90000)) {
        throw 'Shutdown client did not finish'
    }
    $nodeProcess.Refresh()
    $nodeExit = if ($nodeProcess.HasExited) { $nodeProcess.ExitCode } else { $null }
    if (-not $app.WaitForExit(90000)) {
        throw 'Measured gateway did not stop within 90 seconds'
    }
    $app.Refresh()
    $appExit = if ($app.HasExited) { $app.ExitCode } else { $null }
    $stoppedAt = Get-Date
    if ($jmxProcess) { $jmxProcess.WaitForExit(10000) | Out-Null }

    $stopSeconds = [math]::Round(($stoppedAt - $startedAt).TotalSeconds, 2)
    $result = Get-Content -LiteralPath $nodeResult -Raw -ErrorAction SilentlyContinue | ConvertFrom-Json
    Write-Output "SHUTDOWN_RESULT_DIR=$resultDir"
    Write-Output "SHUTDOWN_NODE_EXIT=$nodeExit"
    Write-Output "SHUTDOWN_APP_EXIT=$appExit"
    Write-Output "SHUTDOWN_ELAPSED_SECONDS=$stopSeconds"
    Write-Output "SHUTDOWN_CLIENT=$(if ($result) { ($result | ConvertTo-Json -Depth 6 -Compress) } else { 'missing' })"
} finally {
    if ($nodeProcess -and -not $nodeProcess.HasExited) { Stop-Process -Id $nodeProcess.Id -Force -ErrorAction SilentlyContinue }
    if ($jmxProcess -and -not $jmxProcess.HasExited) { Stop-Process -Id $jmxProcess.Id -Force -ErrorAction SilentlyContinue }
    Stop-LockHelper
    if ($app -and -not $app.HasExited) { Stop-Process -Id $app.Id -Force -ErrorAction SilentlyContinue }
    if ($targetSchema -and $targetSchema.StartsWith('gateway_step8_shutdown_target_') -and $classpath) {
        & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin drop $targetSchema | Out-Null
    }
    foreach ($name in $names) { if ($null -eq $saved[$name]) { Remove-Item -LiteralPath ("Env:" + $name) -ErrorAction SilentlyContinue } else { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') } }
    $resolvedDelete = [IO.Path]::GetFullPath($storageRoot)
    $allowedDeleteRoot = [IO.Path]::GetFullPath($repoRoot).TrimEnd([char[]]'\/') + [IO.Path]::DirectorySeparatorChar
    if (-not $resolvedDelete.StartsWith($allowedDeleteRoot,[StringComparison]::OrdinalIgnoreCase)) { throw 'Refusing cleanup outside verification workspace' }
    Remove-Item -LiteralPath $storageRoot -Recurse -Force -ErrorAction SilentlyContinue
    Pop-Location
}
