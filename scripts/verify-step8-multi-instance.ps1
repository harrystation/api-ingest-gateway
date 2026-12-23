param(
    [Parameter(Mandatory = $true)][string]$ConfigPath,
    [int]$PortA = 3341,
    [int]$PortB = 3342,
    [string]$Label = 'multi-instance',
    [string]$NodePath = 'node',
    [string]$ResultRoot = 'target\step8-multi-instance'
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
foreach ($port in @($PortA, $PortB)) {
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
$metaSchema = "gateway_step8_multi_meta_$suffix"
$targetSchema = "gateway_step8_multi_target_$suffix"
$resultDir = Join-Path $repoRoot (Join-Path $ResultRoot "$Label-$suffix")
New-Item -ItemType Directory -Force -Path $resultDir | Out-Null
$markerDir = Join-Path $resultDir 'markers'
New-Item -ItemType Directory -Force -Path $markerDir | Out-Null
$storageA = Join-Path $resultDir 'storage-a'
$storageB = Join-Path $resultDir 'storage-b'
$outA = Join-Path $resultDir 'app-a.out.log'
$errA = Join-Path $resultDir 'app-a.err.log'
$outB = Join-Path $resultDir 'app-b.out.log'
$errB = Join-Path $resultDir 'app-b.err.log'
$lockOut = Join-Path $resultDir 'lock.out.log'
$lockErr = Join-Path $resultDir 'lock.err.log'
$nodeLog = Join-Path $resultDir 'client.log'
$nodeErr = Join-Path $resultDir 'client.err.log'
$result = Join-Path $resultDir 'multi-instance-result.json'

$saved = @{}
$names = @(
    'MYSQL_HOST', 'MYSQL_PORT', 'MYSQL_USER', 'MYSQL_PASSWORD',
    'SPRING_DATASOURCE_URL', 'SPRING_DATASOURCE_USERNAME', 'SPRING_DATASOURCE_PASSWORD',
    'SPRING_DATASOURCE_DRIVER_CLASS_NAME', 'APP_ADMIN_PASSWORD',
    'MULTI_BASE_A', 'MULTI_BASE_B', 'MULTI_TARGET_SCHEMA', 'MULTI_OUTPUT',
    'MULTI_ADMIN_PASSWORD', 'MULTI_MARKER_DIR'
)
foreach ($name in $names) { $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$classpath = $null
$appA = $null
$appB = $null
$lockHelper = $null

function Wait-Ready([int]$Port, $Process) {
    for ($i = 0; $i -lt 120; $i++) {
        if ($Process.HasExited) { break }
        try {
            $probe = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/api/auth/public-config" -UseBasicParsing -TimeoutSec 2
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

    & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin create $metaSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not create multi-instance meta schema' }
    & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin create $targetSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not create multi-instance target schema' }
    & $java -cp $classpath com.harrystation.ingest.tools.Step8PerfTarget create-target $targetSchema
    if ($LASTEXITCODE -ne 0) { throw 'Could not seed multi-instance target' }

    $env:SPRING_DATASOURCE_URL = "jdbc:mysql://$($env:MYSQL_HOST):$($env:MYSQL_PORT)/${metaSchema}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000"
    $env:SPRING_DATASOURCE_USERNAME = $env:MYSQL_USER
    $env:SPRING_DATASOURCE_PASSWORD = $env:MYSQL_PASSWORD
    $env:SPRING_DATASOURCE_DRIVER_CLASS_NAME = 'com.mysql.cj.jdbc.Driver'
    $env:APP_ADMIN_PASSWORD = 'admin'

    $argsA = @('-jar', $jar, "--server.port=$PortA", "--app.storage.root=$storageA",
        "--app.security.allowed-origins=http://127.0.0.1:$PortA,http://localhost:$PortA")
    $argsB = @('-jar', $jar, "--server.port=$PortB", "--app.storage.root=$storageB",
        "--app.security.allowed-origins=http://127.0.0.1:$PortB,http://localhost:$PortB")
    $appA = Start-Process -FilePath $java -ArgumentList $argsA -WorkingDirectory $backend `
        -RedirectStandardOutput $outA -RedirectStandardError $errA -PassThru -WindowStyle Hidden
    if (-not (Wait-Ready $PortA $appA)) { throw 'Instance A did not become ready' }
    $appB = Start-Process -FilePath $java -ArgumentList $argsB -WorkingDirectory $backend `
        -RedirectStandardOutput $outB -RedirectStandardError $errB -PassThru -WindowStyle Hidden
    if (-not (Wait-Ready $PortB $appB)) { throw 'Instance B did not become ready' }

    $lockArgs = @('-cp', $classpath, 'com.harrystation.ingest.tools.Step8PerfTarget',
        'hold-lock', $targetSchema, '120')
    $lockHelper = Start-Process -FilePath $java -ArgumentList $lockArgs -WorkingDirectory $backend `
        -RedirectStandardOutput $lockOut -RedirectStandardError $lockErr -PassThru -WindowStyle Hidden
    Start-Sleep -Seconds 2

    $env:MULTI_BASE_A = "http://127.0.0.1:$PortA"
    $env:MULTI_BASE_B = "http://127.0.0.1:$PortB"
    $env:MULTI_TARGET_SCHEMA = $targetSchema
    $env:MULTI_OUTPUT = $result
    $env:MULTI_ADMIN_PASSWORD = 'Step8MultiAdmin-9!'
    $env:MULTI_MARKER_DIR = $markerDir
    $nodeProcess = Start-Process -FilePath $NodePath -ArgumentList @((Join-Path $PSScriptRoot 'step8-multi-instance.mjs')) `
        -WorkingDirectory $repoRoot -RedirectStandardOutput $nodeLog -RedirectStandardError $nodeErr -PassThru -WindowStyle Hidden
    if (-not (Wait-Marker 'multi-active' 30)) {
        throw 'Both instances did not reach the simultaneous-active state'
    }
    Set-Content -LiteralPath (Join-Path $markerDir 'lock-released') -Value '1' -NoNewline
    if ($lockHelper -and -not $lockHelper.HasExited) {
        Stop-Process -Id $lockHelper.Id -Force -ErrorAction SilentlyContinue
    }
    if (-not $nodeProcess.WaitForExit(120000)) { throw 'Multi-instance client did not finish' }
    if ($nodeProcess.ExitCode -ne 0) { throw 'Multi-instance client failed' }

    $payload = Get-Content -LiteralPath $result -Raw | ConvertFrom-Json
    Write-Output "MULTI_INSTANCE_RESULT_DIR=$resultDir"
    Write-Output "MULTI_INSTANCE_CLIENT=$(($payload | ConvertTo-Json -Depth 8 -Compress))"
} finally {
    if ($nodeProcess -and -not $nodeProcess.HasExited) { Stop-Process -Id $nodeProcess.Id -Force -ErrorAction SilentlyContinue }
    if ($lockHelper -and -not $lockHelper.HasExited) { Stop-Process -Id $lockHelper.Id -Force -ErrorAction SilentlyContinue }
    if ($appA -and -not $appA.HasExited) { Stop-Process -Id $appA.Id -Force -ErrorAction SilentlyContinue }
    if ($appB -and -not $appB.HasExited) { Stop-Process -Id $appB.Id -Force -ErrorAction SilentlyContinue }
    if ($targetSchema -and $targetSchema.StartsWith('gateway_step8_multi_target_') -and $classpath) {
        & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin drop $targetSchema | Out-Null
    }
    if ($metaSchema -and $metaSchema.StartsWith('gateway_step8_multi_meta_') -and $classpath) {
        & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin drop $metaSchema | Out-Null
    }
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
    Remove-Item -LiteralPath $storageA,$storageB -Recurse -Force -ErrorAction SilentlyContinue
    Pop-Location
}
