param(
    [Parameter(Mandatory = $true)]
    [string]$ConfigPath,
    [switch]$WithAppStartup,
    [int]$AppPort = 3317
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $repoRoot 'backend'
. (Join-Path $PSScriptRoot 'verification-common.ps1')
if (-not (Test-Path -LiteralPath $ConfigPath)) {
    throw "MySQL test config not found: $ConfigPath"
}
if (-not (Test-Path -LiteralPath (Join-Path $backend 'mvnw.cmd'))) {
    throw "Maven wrapper not found under $backend"
}
if (-not $env:JAVA_HOME) {
    throw 'JAVA_HOME must point to a JDK 17 installation'
}

$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$mvnw = Join-Path $backend 'mvnw.cmd'
$savedEnv = @{}
$envNames = @(
    'MYSQL_HOST', 'MYSQL_PORT', 'MYSQL_USER', 'MYSQL_PASSWORD',
    'SPRING_DATASOURCE_URL', 'SPRING_DATASOURCE_USERNAME', 'SPRING_DATASOURCE_PASSWORD',
    'SPRING_DATASOURCE_DRIVER_CLASS_NAME', 'SERVER_PORT', 'APP_ADMIN_PASSWORD'
)
foreach ($name in $envNames) {
    $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
$config = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json
$env:MYSQL_HOST = [string]$config.host
$env:MYSQL_PORT = [string]$config.port
$env:MYSQL_USER = [string]$config.username
$env:MYSQL_PASSWORD = [string]$config.password
if (-not $env:MYSQL_HOST -or -not $env:MYSQL_PORT -or -not $env:MYSQL_USER -or -not $env:MYSQL_PASSWORD) {
    throw 'MySQL test config is missing host/port/username/password'
}

function Wait-Port([int]$Port, [int]$TimeoutSeconds = 60) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue) {
            return $true
        }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

function Assert-PortFree([int]$Port) {
    if (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue) {
        throw "Port $Port is already in use"
    }
}

function Start-TestApp([string]$Tag, [string]$Schema, [string]$AdminPassword, [string]$LogDir) {
    $out = Join-Path $LogDir "mysql-verify-$Tag.out.log"
    $err = Join-Path $LogDir "mysql-verify-$Tag.err.log"
    Remove-Item -LiteralPath $out, $err -ErrorAction SilentlyContinue
    $env:SPRING_DATASOURCE_URL = "jdbc:mysql://$($env:MYSQL_HOST):$($env:MYSQL_PORT)/${Schema}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000"
    $env:SPRING_DATASOURCE_USERNAME = $env:MYSQL_USER
    $env:SPRING_DATASOURCE_PASSWORD = $env:MYSQL_PASSWORD
    $env:SPRING_DATASOURCE_DRIVER_CLASS_NAME = 'com.mysql.cj.jdbc.Driver'
    $env:SERVER_PORT = [string]$AppPort
    $env:APP_ADMIN_PASSWORD = $AdminPassword
    $process = Start-Process -FilePath $java `
        -ArgumentList @('-jar', (Get-GatewayArtifactPath -BackendPath $backend), '--server.address=127.0.0.1') `
        -WorkingDirectory $backend `
        -RedirectStandardOutput $out `
        -RedirectStandardError $err `
        -PassThru `
        -WindowStyle Hidden
    if (-not (Wait-Port $AppPort)) {
        $tail = (Get-Content -LiteralPath $out, $err -ErrorAction SilentlyContinue | Select-Object -Last 20) -join "`n"
        if (-not $process.HasExited) {
            Stop-Process -Id $process.Id -Force
        }
        throw "Application ($Tag) did not listen on port $AppPort. Last log lines: $tail"
    }
    $script:activeApp = [pscustomobject]@{ Process = $process; StdOut = $out; StdErr = $err }
    return $script:activeApp
}

function Stop-TestApp($App) {
    if ($App -and $App.Process -and -not $App.Process.HasExited) {
        Stop-Process -Id $App.Process.Id -Force
        Start-Sleep -Milliseconds 800
    }
    $script:activeApp = $null
    for ($i = 0; $i -lt 20; $i++) {
        if (-not (Get-NetTCPConnection -LocalPort $AppPort -State Listen -ErrorAction SilentlyContinue)) {
            return
        }
        Start-Sleep -Milliseconds 250
    }
}

Push-Location $backend
$script:activeApp = $null
$schema = $null
$schemaCreated = $false
try {
    & $mvnw -q -DskipTests test-compile dependency:build-classpath "-Dmdep.outputFile=target\classpath.txt"
    if ($LASTEXITCODE -ne 0) {
        throw 'Maven test-compile/dependency:build-classpath failed'
    }
    $dependencies = (Get-Content -LiteralPath 'target\classpath.txt' -Raw).Trim()
    $classpath = "target\test-classes;target\classes;$dependencies"

    & $java -cp $classpath com.harrystation.ingest.tools.MySqlMigrationVerifier
    if ($LASTEXITCODE -ne 0) {
        throw 'MySQL migration verification failed'
    }

    if ($WithAppStartup) {
        Assert-PortFree $AppPort
        & $mvnw -q -DskipTests package
        if ($LASTEXITCODE -ne 0) {
            throw 'Maven package failed'
        }
        $schema = 'ingest_verify_' + [guid]::NewGuid().ToString('N').Substring(0, 10)
        $initialPassword = 'Init-' + [guid]::NewGuid().ToString('N')
        $newPassword = 'Verify-' + [guid]::NewGuid().ToString('N')
        & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin create $schema
        if ($LASTEXITCODE -ne 0) {
            throw 'Could not create isolated verification schema'
        }
        $schemaCreated = $true

        $first = Start-TestApp 'first' $schema $initialPassword 'target'
        $loginBody = @{ username = 'admin'; password = $initialPassword } | ConvertTo-Json -Compress
        $firstLogin = Invoke-RestMethod -Uri "http://127.0.0.1:$AppPort/api/auth/login" -Method Post `
            -ContentType 'application/json' -Body $loginBody -UseBasicParsing -TimeoutSec 20
        if ($firstLogin.user.username -ne 'admin' -or -not $firstLogin.user.mustChangePassword) {
            throw 'Initial admin login/forced-password-change check failed'
        }
        $changeBody = @{ oldPassword = $initialPassword; newPassword = $newPassword } | ConvertTo-Json -Compress
        $change = Invoke-WebRequest -Uri "http://127.0.0.1:$AppPort/api/auth/change-password" -Method Post `
            -ContentType 'application/json' -Headers @{ Authorization = "Bearer $($firstLogin.accessToken)" } `
            -Body $changeBody -UseBasicParsing -TimeoutSec 20
        if ($change.StatusCode -ne 200) {
            throw 'Admin password change failed'
        }
        Stop-TestApp $first

        $second = Start-TestApp 'second' $schema $initialPassword 'target'
        $oldStatus = $null
        try {
            $oldLogin = Invoke-WebRequest -Uri "http://127.0.0.1:$AppPort/api/auth/login" -Method Post `
                -ContentType 'application/json' -Body $loginBody -UseBasicParsing -TimeoutSec 20
            $oldStatus = $oldLogin.StatusCode
        } catch {
            $oldStatus = $_.Exception.Response.StatusCode.value__
        }
        $newBody = @{ username = 'admin'; password = $newPassword } | ConvertTo-Json -Compress
        $newLogin = Invoke-RestMethod -Uri "http://127.0.0.1:$AppPort/api/auth/login" -Method Post `
            -ContentType 'application/json' -Body $newBody -UseBasicParsing -TimeoutSec 20
        $secondMigrations = (Get-Content -LiteralPath $second.StdOut | Select-String -Pattern 'Successfully applied').Count
        if ($oldStatus -ne 401 -or $newLogin.user.username -ne 'admin' -or $newLogin.user.mustChangePassword -or $secondMigrations -ne 0) {
            throw 'Repeated startup check failed'
        }
        "app_startup=PASS repeated_startup=PASS second_start_migrations=$secondMigrations"
    }
    "RESULT=PASS"
} finally {
    if ($script:activeApp) {
        Stop-TestApp $script:activeApp
    }
    if ($schemaCreated) {
        if (-not $classpath) {
            $dependencies = (Get-Content -LiteralPath 'target\classpath.txt' -ErrorAction SilentlyContinue -Raw)
            $classpath = "target\test-classes;target\classes;$($dependencies.Trim())"
        }
        & $java -cp $classpath com.harrystation.ingest.tools.MySqlSchemaAdmin drop $schema | Out-Null
    }
    Pop-Location
    foreach ($name in $envNames) {
        if ($null -eq $savedEnv[$name]) {
            Remove-Item -LiteralPath ("Env:" + $name) -ErrorAction SilentlyContinue
        } else {
            [Environment]::SetEnvironmentVariable($name, $savedEnv[$name], 'Process')
        }
    }
}
