param([Parameter(Mandatory = $true)][string]$ConfigPath)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $repoRoot 'backend'
if (-not (Test-Path -LiteralPath $ConfigPath)) {
    throw "MySQL test config not found: $ConfigPath"
}
$config = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json
$saved = @{}
$names = @(
    'MYSQL_HOST', 'MYSQL_PORT', 'MYSQL_USER', 'MYSQL_PASSWORD',
    'SPRING_DATASOURCE_URL', 'SPRING_DATASOURCE_USERNAME', 'SPRING_DATASOURCE_PASSWORD',
    'SPRING_DATASOURCE_DRIVER_CLASS_NAME', 'MYSQL_STEP8_META_TEST', 'APP_STORAGE_ROOT'
)
foreach ($name in $names) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
$env:MYSQL_HOST = [string]$config.host
$env:MYSQL_PORT = [string]$config.port
$env:MYSQL_USER = [string]$config.username
$env:MYSQL_PASSWORD = [string]$config.password
if (-not $env:MYSQL_HOST -or -not $env:MYSQL_PORT -or -not $env:MYSQL_USER -or -not $env:MYSQL_PASSWORD) {
    throw 'MySQL test config is missing host/port/username/password'
}
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) {
    throw 'JAVA_HOME must point to a JDK 17 installation'
}
$schema = 'gateway_step8_meta_' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$tempRoot = [System.IO.Path]::GetTempPath()
$tempStorage = [System.IO.Path]::GetFullPath((Join-Path $tempRoot ('ai-ingest-step8-' + [guid]::NewGuid().ToString('N'))))
$tempRootFull = [System.IO.Path]::GetFullPath($tempRoot)
if (-not $tempStorage.StartsWith($tempRootFull, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw 'Temporary storage path is outside the system temp directory'
}
$classpath = $null
Push-Location $backend
try {
    New-Item -ItemType Directory -Path $tempStorage -Force | Out-Null
    & ./mvnw.cmd -q -DskipTests test-compile dependency:build-classpath "-Dmdep.outputFile=target\classpath.txt"
    if ($LASTEXITCODE -ne 0) {
        throw 'Maven test-compile/dependency:build-classpath failed'
    }
    $dependencies = (Get-Content -LiteralPath 'target\classpath.txt' -Raw).Trim()
    $classpath = "target\test-classes;target\classes;$dependencies"

    & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin create $schema
    if ($LASTEXITCODE -ne 0) {
        throw 'Could not create the isolated Step 8 MySQL schema'
    }

    $env:SPRING_DATASOURCE_URL = "jdbc:mysql://$($env:MYSQL_HOST):$($env:MYSQL_PORT)/${schema}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000"
    $env:SPRING_DATASOURCE_USERNAME = $env:MYSQL_USER
    $env:SPRING_DATASOURCE_PASSWORD = $env:MYSQL_PASSWORD
    $env:SPRING_DATASOURCE_DRIVER_CLASS_NAME = 'com.mysql.cj.jdbc.Driver'
    $env:MYSQL_STEP8_META_TEST = 'true'
    $env:APP_STORAGE_ROOT = $tempStorage

    & ./mvnw.cmd -q '-Dtest=MySqlStep8IT' test
    if ($LASTEXITCODE -ne 0) {
        throw 'MySQL Step 8 verification failed'
    }
    'RESULT=PASS'
} finally {
    if ($classpath) {
        & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin drop $schema | Out-Null
    }
    foreach ($name in $names) {
        if ($null -eq $saved[$name]) { Remove-Item -LiteralPath ("Env:" + $name) -ErrorAction SilentlyContinue } else { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
    }
    if (Test-Path -LiteralPath $tempStorage) {
        Remove-Item -LiteralPath $tempStorage -Recurse -Force -ErrorAction SilentlyContinue
    }
    Pop-Location
}
