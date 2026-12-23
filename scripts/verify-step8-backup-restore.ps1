param(
    [Parameter(Mandatory = $true)][string]$ConfigPath,
    [int]$Port = 3416
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $repoRoot 'backend'
. (Join-Path $PSScriptRoot 'verification-common.ps1')
if (-not (Test-Path -LiteralPath $ConfigPath)) {
    throw "MySQL test config not found: $ConfigPath"
}
if (-not $env:JAVA_HOME) {
    throw 'JAVA_HOME must point to a JDK 17 installation'
}
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) {
    throw 'JAVA_HOME does not contain bin\java.exe'
}
$mvnw = Join-Path $backend 'mvnw.cmd'
if (-not (Test-Path -LiteralPath $mvnw)) {
    throw "Maven wrapper not found under $backend"
}
$jar = Get-GatewayArtifactPath -BackendPath $backend
$config = Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json
if (-not ([string]$config.host) -or -not ([string]$config.port) `
        -or -not ([string]$config.username) -or -not ([string]$config.password)) {
    throw 'MySQL test config is missing host/port/username/password'
}
if ($Port -lt 1024 -or $Port -gt 65535) {
    throw 'Port must be between 1024 and 65535'
}

$driverJar = Get-ChildItem (Join-Path $env:USERPROFILE '.m2\repository\com\mysql\mysql-connector-j') `
        -Recurse -Filter 'mysql-connector-j-*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch 'sources|javadoc' } |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1
if (-not $driverJar) {
    throw 'MySQL Connector/J jar not found in the local Maven repository'
}

$runId = [guid]::NewGuid().ToString('N').Substring(0, 12)
$metaSchema = "gateway_step8_meta_$runId"
$backupSchema = "gateway_step8_bak_$runId"
$restoreSchema = "gateway_step8_rst_$runId"
$targetSchema = "gateway_step8_target_$runId"
$workRoot = Join-Path $backend "target\step8-drill-$runId"
$sourceStorage = Join-Path $workRoot 'storage-source'
$backupDir = Join-Path $workRoot 'backup'
$backupStorage = Join-Path $backupDir 'storage'
$restoreStorage = Join-Path $workRoot 'storage-restored'
$lostSourceStorage = Join-Path $workRoot 'storage-source-lost'
$logDir = Join-Path $workRoot 'logs'
New-Item -ItemType Directory -Force -Path $workRoot, $logDir, $sourceStorage | Out-Null
$baseUrl = "http://127.0.0.1:$Port"
$classpath = $null
$script:activeProcess = $null
$appCryptoKey = $env:APP_CRYPTO_KEY
$appJwtSecret = $env:APP_JWT_SECRET
$cryptoKeySource = 'application-default'
if (-not [string]::IsNullOrEmpty($appCryptoKey)) {
    $cryptoKeySource = 'environment'
}
$jwtSecretSource = 'application-default'
if (-not [string]::IsNullOrEmpty($appJwtSecret)) {
    $jwtSecretSource = 'environment'
}

$envNames = @(
    'MYSQL_HOST', 'MYSQL_PORT', 'MYSQL_USER', 'MYSQL_PASSWORD',
    'SPRING_DATASOURCE_URL', 'SPRING_DATASOURCE_USERNAME', 'SPRING_DATASOURCE_PASSWORD',
    'SPRING_DATASOURCE_DRIVER_CLASS_NAME', 'APP_ADMIN_PASSWORD', 'APP_STORAGE_ROOT', 'SERVER_PORT',
    'APP_CRYPTO_KEY', 'APP_JWT_SECRET'
)
$savedEnv = @{}
foreach ($name in $envNames) {
    $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

function Assert-PortFree([int]$Port) {
    if (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue) {
        throw "Port $Port is already in use; choose a dedicated port with -Port"
    }
}

function Stop-Gateway($Process) {
    if ($null -eq $Process) {
        return
    }
    if (-not $Process.HasExited) {
        Stop-Process -Id $Process.Id -Force -ErrorAction SilentlyContinue
        try { $Process.WaitForExit(15000) | Out-Null } catch { }
    }
    if ($script:activeProcess -eq $Process) {
        $script:activeProcess = $null
    }
    for ($i = 0; $i -lt 40; $i++) {
        if (-not (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)) {
            return
        }
        Start-Sleep -Milliseconds 250
    }
    throw "Port $Port still has a listener after stopping the gateway process"
}

function Start-Gateway {
    param(
        [string]$Tag,
        [string]$Schema,
        [string]$StorageRoot,
        [string]$AdminPassword
    )
    Assert-PortFree $Port
    $out = Join-Path $logDir ("app-$Tag.out.log")
    $err = Join-Path $logDir ("app-$Tag.err.log")
    Remove-Item -LiteralPath $out, $err -ErrorAction SilentlyContinue
    $env:SPRING_DATASOURCE_URL = "jdbc:mysql://$($env:MYSQL_HOST):$($env:MYSQL_PORT)/${Schema}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000"
    $env:SPRING_DATASOURCE_USERNAME = $env:MYSQL_USER
    $env:SPRING_DATASOURCE_PASSWORD = $env:MYSQL_PASSWORD
    $env:SPRING_DATASOURCE_DRIVER_CLASS_NAME = 'com.mysql.cj.jdbc.Driver'
    $env:SERVER_PORT = [string]$Port
    $env:APP_ADMIN_PASSWORD = $AdminPassword
    $env:APP_STORAGE_ROOT = $StorageRoot
    if ($null -ne $appCryptoKey) {
        $env:APP_CRYPTO_KEY = $appCryptoKey
    }
    if ($null -ne $appJwtSecret) {
        $env:APP_JWT_SECRET = $appJwtSecret
    }
    $process = Start-Process -FilePath $java -ArgumentList @('-jar', $jar) `
        -WorkingDirectory $backend -RedirectStandardOutput $out -RedirectStandardError $err `
        -PassThru -WindowStyle Hidden
    $script:activeProcess = $process
    $ready = $false
    for ($i = 0; $i -lt 180; $i++) {
        if ($process.HasExited) {
            break
        }
        try {
            $probe = Invoke-WebRequest -Uri "$baseUrl/api/auth/public-config" -UseBasicParsing -TimeoutSec 2
            if ($probe.StatusCode -eq 200) {
                $ready = $true
                break
            }
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    if (-not $ready) {
        Stop-Gateway $process
        $tail = (Get-Content -LiteralPath $out, $err -ErrorAction SilentlyContinue | Select-Object -Last 15) -join "`n"
        throw "Gateway ($Tag) did not become ready. Last log lines:`n$tail"
    }
    $listener = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if (-not $listener -or $listener.OwningProcess -ne $process.Id) {
        Stop-Gateway $process
        throw "Port $Port is not owned by the started gateway ($Tag)"
    }
    return $process
}

function Invoke-Step8Tool {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $log = Join-Path $logDir ("tool-$($Arguments[0])-$([guid]::NewGuid().ToString('N').Substring(0, 6)).log")
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $output = & $java -cp $classpath com.harrystation.ingest.tools.Step8BackupRestore @Arguments 2>&1
    $exitCode = $LASTEXITCODE
    $ErrorActionPreference = $previous
    $output | Set-Content -LiteralPath $log -Encoding UTF8
    if ($exitCode -ne 0) {
        throw "Step8 backup tool '$($Arguments[0])' failed with exit code $exitCode; details are in $log"
    }
    return $output
}

function Get-TablesFromList([string[]]$Output) {
    $tables = @{}
    foreach ($line in $Output) {
        if ($line -match '^table=(.+?) rows=(\d+)$') {
            $tables[$Matches[1]] = [long]$Matches[2]
        }
    }
    return $tables
}

function Get-FlywayValue([string[]]$Output, [string]$Key) {
    foreach ($line in $Output) {
        if ($line -match ("^" + [regex]::Escape($Key) + "=(.+)$")) {
            return $Matches[1]
        }
    }
    return $null
}

function Get-ToolNumber([string[]]$Output, [string]$Key) {
    $value = Get-FlywayValue $Output $Key
    if ($null -eq $value) {
        throw "Tool output is missing $Key"
    }
    return [long]$value
}

function Assert-SameTables([hashtable]$Expected, [hashtable]$Actual, [string]$Label) {
    $expectedKeys = @($Expected.Keys | Sort-Object)
    $actualKeys = @($Actual.Keys | Sort-Object)
    if (($expectedKeys -join ',') -ne ($actualKeys -join ',')) {
        throw "$Label table list differs"
    }
    foreach ($key in $expectedKeys) {
        if ([long]$Expected[$key] -ne [long]$Actual[$key]) {
            throw "$Label row count differs for table $key"
        }
    }
}

function Get-RowTotal([hashtable]$Tables) {
    $total = [long]0
    foreach ($value in $Tables.Values) {
        $total += [long]$value
    }
    return $total
}

function Get-RelativeFileHashes([string]$Root) {
    $hashes = @{}
    $files = @(Get-ChildItem -LiteralPath $Root -Recurse -File -ErrorAction SilentlyContinue)
    foreach ($file in $files) {
        $relative = $file.FullName.Substring($Root.Length).TrimStart('\', '/')
        $hashes[$relative] = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash
    }
    return $hashes
}

function Assert-SameFileHashes([hashtable]$Expected, [hashtable]$Actual, [string]$Label) {
    $expectedKeys = @($Expected.Keys | Sort-Object)
    $actualKeys = @($Actual.Keys | Sort-Object)
    if (($expectedKeys -join ',') -ne ($actualKeys -join ',')) {
        throw "$Label file list differs"
    }
    foreach ($key in $expectedKeys) {
        if ($Expected[$key] -ne $Actual[$key]) {
            throw "$Label file hash differs for $key"
        }
    }
}

function Count-LogMatches([string]$Path, [string]$Pattern) {
    if (-not (Test-Path -LiteralPath $Path)) {
        return 0
    }
    return @(Select-String -LiteralPath $Path -Pattern $Pattern -SimpleMatch -ErrorAction SilentlyContinue).Count
}

function Invoke-GatewayJson {
    param([string]$Method, [string]$Path, $Body, [string]$Token)
    $headers = @{}
    if ($Token) {
        $headers['Authorization'] = "Bearer $Token"
    }
    $request = @{
        Uri = "$baseUrl$Path"
        Method = $Method
        Headers = $headers
        UseBasicParsing = $true
        TimeoutSec = 30
    }
    if ($null -ne $Body) {
        $request['ContentType'] = 'application/json'
        $request['Body'] = ($Body | ConvertTo-Json -Compress -Depth 10)
    }
    return Invoke-RestMethod @request
}

function Invoke-GatewayLogin {
    param([string]$Password)
    try {
        $response = Invoke-RestMethod -Uri "$baseUrl/api/auth/login" -Method Post `
            -ContentType 'application/json' `
            -Body (@{ username = 'admin'; password = $Password } | ConvertTo-Json -Compress) `
            -UseBasicParsing -TimeoutSec 30
        return @{ Status = 200; Body = $response }
    } catch {
        $status = 0
        if ($null -ne $_.Exception.Response) {
            $status = [int]$_.Exception.Response.StatusCode
        }
        return @{ Status = $status; Body = $null }
    }
}

function Invoke-DataRequest {
    param([string]$Token, $Body)
    return Invoke-RestMethod -Uri "$baseUrl/api/v1/data" -Method Post `
        -Headers @{ Authorization = "Bearer $Token" } -ContentType 'application/json' `
        -Body ($Body | ConvertTo-Json -Compress -Depth 10) -UseBasicParsing -TimeoutSec 30
}

function Invoke-DriverUpload {
    param(
        [string]$Token,
        [string]$JarPath,
        [string]$Code,
        [string]$Name,
        [string]$DriverClass,
        [string]$VersionLabel
    )
    $boundary = '----Step8Boundary' + [guid]::NewGuid().ToString('N')
    $encoding = [System.Text.Encoding]::UTF8
    $stream = New-Object System.IO.MemoryStream
    try {
        $parts = @(
            @{ Name = 'code'; Value = $Code },
            @{ Name = 'name'; Value = $Name },
            @{ Name = 'driverClass'; Value = $DriverClass },
            @{ Name = 'versionLabel'; Value = $VersionLabel },
            @{ Name = 'file'; FilePath = $JarPath; FileName = [System.IO.Path]::GetFileName($JarPath) }
        )
        foreach ($part in $parts) {
            if ($part.ContainsKey('FilePath')) {
                $header = "--$boundary`r`nContent-Disposition: form-data; name=`"$($part.Name)`"; filename=`"$($part.FileName)`"`r`nContent-Type: application/java-archive`r`n`r`n"
                $headerBytes = $encoding.GetBytes($header)
                $stream.Write($headerBytes, 0, $headerBytes.Length)
                $fileBytes = [System.IO.File]::ReadAllBytes($part.FilePath)
                $stream.Write($fileBytes, 0, $fileBytes.Length)
            } else {
                $header = "--$boundary`r`nContent-Disposition: form-data; name=`"$($part.Name)`"`r`n`r`n"
                $headerBytes = $encoding.GetBytes($header)
                $stream.Write($headerBytes, 0, $headerBytes.Length)
                $valueBytes = $encoding.GetBytes([string]$part.Value)
                $stream.Write($valueBytes, 0, $valueBytes.Length)
            }
            $crlf = $encoding.GetBytes("`r`n")
            $stream.Write($crlf, 0, $crlf.Length)
        }
        $closing = $encoding.GetBytes("--$boundary--`r`n")
        $stream.Write($closing, 0, $closing.Length)
        $response = Invoke-WebRequest -Uri "$baseUrl/api/admin/jdbc-drivers/upload" -Method Post `
            -Headers @{ Authorization = "Bearer $Token" } `
            -ContentType "multipart/form-data; boundary=$boundary" `
            -Body $stream.ToArray() -UseBasicParsing -TimeoutSec 120
        return $response.Content | ConvertFrom-Json
    } finally {
        $stream.Dispose()
    }
}

Assert-PortFree $Port
"dedicated_port=$Port free=true"

Push-Location $backend
try {
    $env:MYSQL_HOST = [string]$config.host
    $env:MYSQL_PORT = [string]$config.port
    $env:MYSQL_USER = [string]$config.username
    $env:MYSQL_PASSWORD = [string]$config.password

    & $mvnw -q -DskipTests package
    if ($LASTEXITCODE -ne 0) {
        throw 'Maven package failed'
    }
    & $mvnw -q -DskipTests test-compile dependency:build-classpath "-Dmdep.outputFile=target\classpath.txt"
    if ($LASTEXITCODE -ne 0) {
        throw 'Maven test-compile/dependency:build-classpath failed'
    }
    $dependencies = (Get-Content -LiteralPath 'target\classpath.txt' -Raw).Trim()
    $classpath = "$backend\target\test-classes;$backend\target\classes;$dependencies"
    if (-not (Test-Path -LiteralPath $jar)) {
        throw "Packaged jar not found: $jar"
    }

    "crypto_key_source=$cryptoKeySource jwt_secret_source=$jwtSecretSource"
    Invoke-Step8Tool create $metaSchema | Out-Null
    Invoke-Step8Tool create $targetSchema | Out-Null
    $targetFixture = Invoke-Step8Tool fixture $targetSchema
    "target_fixture_rows=$(Get-ToolNumber $targetFixture 'fixture_rows')"

    $initialPassword = 'Init-' + [guid]::NewGuid().ToString('N')
    $newPassword = 'Verify-' + [guid]::NewGuid().ToString('N')

    $first = Start-Gateway 'first' $metaSchema $sourceStorage $initialPassword
    "first_app_started=true"

    $firstLogin = Invoke-GatewayLogin $initialPassword
    if ($firstLogin.Status -ne 200) {
        throw "Initial admin login failed with status $($firstLogin.Status)"
    }
    if (-not $firstLogin.Body.user.mustChangePassword) {
        throw 'Fresh schema admin should require a password change'
    }
    Invoke-GatewayJson 'Post' '/api/auth/change-password' `
        @{ oldPassword = $initialPassword; newPassword = $newPassword } `
        $firstLogin.Body.accessToken | Out-Null
    $oldPasswordLogin = Invoke-GatewayLogin $initialPassword
    if ($oldPasswordLogin.Status -ne 401) {
        throw 'Old admin password should be rejected after the password change'
    }
    $relogin = Invoke-GatewayLogin $newPassword
    if ($relogin.Status -ne 200 -or $relogin.Body.user.mustChangePassword) {
        throw 'New admin password login failed after the password change'
    }
    $adminToken = $relogin.Body.accessToken
    "admin_password_changed=true old_password_status=401"

    $uploaded = Invoke-DriverUpload $adminToken $driverJar.FullName 'step8mysql' `
        'Step8 MySQL Connector' 'com.mysql.cj.jdbc.Driver' $driverJar.BaseName
    $driverId = [long]$uploaded.id
    if ($uploaded.code -ne 'step8mysql' -or $uploaded.builtin) {
        throw 'Uploaded driver response is unexpected'
    }
    "driver_uploaded=true code=step8mysql"

    $targetJdbcUrl = "jdbc:mysql://$($env:MYSQL_HOST):$($env:MYSQL_PORT)/${targetSchema}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000"
    $dataSource = Invoke-GatewayJson 'Post' '/api/admin/datasources' @{
        name = "step8-ds-$runId"
        driverId = $driverId
        jdbcUrl = $targetJdbcUrl
        username = $env:MYSQL_USER
        password = $env:MYSQL_PASSWORD
        writePolicy = 'REQUIRE_TRANSACTION'
        poolMax = 2
        poolMin = 0
        maxConcurrency = 1
        connectionTimeoutMs = 5000
        timezone = 'UTC'
        enabled = $true
    } $adminToken
    $dataSourceId = [long]$dataSource.id
    $firstTest = Invoke-GatewayJson 'Post' "/api/admin/datasources/$dataSourceId/test" $null $adminToken
    if ($firstTest.productName -ne 'MySQL') {
        throw 'First connection test did not return MySQL'
    }
    "datasource_created=true first_connection_test=PASS product=MySQL"

    $createdToken = Invoke-GatewayJson 'Post' '/api/admin/tokens' @{
        name = "step8-token-$runId"
        dataSourceId = $dataSourceId
        inputPluginCode = 'json'
        allowedTables = @(@{ table = 'STEP8_TARGET_ITEMS' })
        allowedOperations = @('INSERT', 'SELECT')
        enabled = $true
    } $adminToken
    $machineToken = [string]$createdToken.token
    if (-not $machineToken) {
        throw 'Token creation did not return a token'
    }
    "machine_token_created=true"

    $beforeCode = "BEFORE-$runId"
    $before = Invoke-DataRequest $machineToken @{
        operation = 'INSERT'
        table = 'STEP8_TARGET_ITEMS'
        rows = @(@{ CODE = $beforeCode; NOTE = 'inserted before backup' })
    }
    if ($before.code -ne 'OK' -or [int]$before.data.affectedRows -ne 1) {
        throw 'First data call did not insert one row'
    }
    "first_data_call=OK affectedRows=1"

    $targetBeforeBackup = Invoke-Step8Tool list $targetSchema
    $targetTables = Get-TablesFromList $targetBeforeBackup
    if ([long]$targetTables['STEP8_TARGET_ITEMS'] -ne 2) {
        throw 'Target fixture + first data call should leave two rows'
    }
    "target_rows_before_backup=2"

    Stop-Gateway $first
    $first = $null
    "first_app_stopped=true"

    $metaList = Invoke-Step8Tool list $metaSchema
    $metaTables = Get-TablesFromList $metaList
    $metaFlywayRows = Get-ToolNumber $metaList 'flyway_history_rows'
    $metaFlywayVersion = Get-FlywayValue $metaList 'flyway_version'
    if ($metaFlywayRows -lt 1 -or -not $metaTables.ContainsKey('flyway_schema_history')) {
        throw 'Fresh metadata schema has no migration history'
    }
    if ($metaTables.ContainsKey('STEP8_TARGET_ITEMS')) {
        throw 'Target business table must not be in the metadata schema'
    }
    "meta_schema_before_backup tables=$($metaTables.Count) rows=$(Get-RowTotal $metaTables) flyway_rows=$metaFlywayRows flyway_version=$metaFlywayVersion"

    Invoke-Step8Tool backup $metaSchema $backupSchema | Out-Null
    $backupList = Invoke-Step8Tool list $backupSchema
    $backupTables = Get-TablesFromList $backupList
    Assert-SameTables $metaTables $backupTables 'backup-vs-meta'
    if ($backupTables.ContainsKey('STEP8_TARGET_ITEMS')) {
        throw 'Target business table was copied into the metadata backup'
    }
    "meta_backup_tables=$($backupTables.Count) meta_backup_rows=$(Get-RowTotal $backupTables) backup_matches_meta=true flyway_schema_history_in_backup=true"

    if (Test-Path -LiteralPath $backupStorage) {
        if (-not [IO.Path]::GetFullPath($backupStorage).StartsWith([IO.Path]::GetFullPath($workRoot).TrimEnd([char[]]'\/') + [IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) { throw 'Unsafe backup cleanup path' }
        Remove-Item -LiteralPath $backupStorage -Recurse -Force
    }
    Copy-Item -LiteralPath $sourceStorage -Destination $backupStorage -Recurse -Force
    $sourceHashes = Get-RelativeFileHashes $sourceStorage
    $backupHashes = Get-RelativeFileHashes $backupStorage
    if ($sourceHashes.Count -lt 1) {
        throw 'Source storage directory contains no files'
    }
    Assert-SameFileHashes $sourceHashes $backupHashes 'storage-backup'
    "plugin_backup_files=$($backupHashes.Count) file_hashes_match=true"

    if (-not (Test-Path -LiteralPath $sourceStorage)) {
        throw 'Source storage directory is missing before simulating its loss'
    }
    Rename-Item -LiteralPath $sourceStorage -NewName (Split-Path -Leaf $lostSourceStorage)
    if (Test-Path -LiteralPath $sourceStorage) {
        throw 'Source storage path still exists after the simulated loss'
    }
    "source_storage_path_removed=true"

    Invoke-Step8Tool restore $backupSchema $restoreSchema | Out-Null
    if (Test-Path -LiteralPath $restoreStorage) {
        if (-not [IO.Path]::GetFullPath($restoreStorage).StartsWith([IO.Path]::GetFullPath($workRoot).TrimEnd([char[]]'\/') + [IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) { throw 'Unsafe backup cleanup path' }
        Remove-Item -LiteralPath $restoreStorage -Recurse -Force
    }
    Copy-Item -LiteralPath $backupStorage -Destination $restoreStorage -Recurse -Force
    $restoredHashes = Get-RelativeFileHashes $restoreStorage
    Assert-SameFileHashes $backupHashes $restoredHashes 'storage-restore'
    "plugin_restore_files=$($restoredHashes.Count) file_hashes_match=true"

    $relocated = Invoke-Step8Tool relocate $restoreSchema $sourceStorage $restoreStorage
    $relocatedRows = Get-ToolNumber $relocated 'relocated_rows'
    if ($relocatedRows -lt 1) {
        throw 'Restored plugin_file paths were not relocated to the restored storage root'
    }
    $pluginVerification = Invoke-Step8Tool verify-plugins $restoreSchema $restoreStorage
    $pluginFiles = Get-ToolNumber $pluginVerification 'plugin_files'
    if ($pluginFiles -lt 1 `
            -or (Get-ToolNumber $pluginVerification 'plugin_files_under_root') -ne $pluginFiles `
            -or (Get-ToolNumber $pluginVerification 'plugin_files_existing') -ne $pluginFiles `
            -or (Get-ToolNumber $pluginVerification 'plugin_files_hash_match') -ne $pluginFiles) {
        throw 'Restored plugin files are missing, outside the restored storage root, or hash-mismatched'
    }
    "plugin_paths_relocated=$relocatedRows plugin_files_verified=$pluginFiles"

    $restoreListBeforeStart = Invoke-Step8Tool list $restoreSchema
    $restoreTables = Get-TablesFromList $restoreListBeforeStart
    Assert-SameTables $backupTables $restoreTables 'restore-vs-backup'
    if ($restoreTables.ContainsKey('STEP8_TARGET_ITEMS')) {
        throw 'Target business table was copied into the restored metadata schema'
    }
    $restoreFlywayRowsBeforeStart = Get-ToolNumber $restoreListBeforeStart 'flyway_history_rows'
    if ($restoreFlywayRowsBeforeStart -ne $metaFlywayRows) {
        throw 'Restored migration history row count differs from the source'
    }
    "meta_restore_tables=$($restoreTables.Count) meta_restore_rows=$(Get-RowTotal $restoreTables) restore_matches_backup=true"

    $second = Start-Gateway 'restored' $restoreSchema $restoreStorage $initialPassword
    "restored_app_started=true"

    $oldLogin = Invoke-GatewayLogin $initialPassword
    if ($oldLogin.Status -ne 401) {
        throw 'Initial admin password unexpectedly works on the restored schema'
    }
    $newLogin = Invoke-GatewayLogin $newPassword
    if ($newLogin.Status -ne 200 -or $newLogin.Body.user.mustChangePassword) {
        throw 'Changed admin password does not work on the restored schema'
    }
    $restoredAdminToken = $newLogin.Body.accessToken
    "restored_admin_login=true restored_old_password_status=401"

    $driverRecord = Invoke-GatewayJson 'Get' "/api/admin/jdbc-drivers/$driverId" $null $restoredAdminToken
    if ($driverRecord.code -ne 'step8mysql' -or $driverRecord.dataSourceCount -ne 1 `
            -or $driverRecord.jarSha256 -ne $uploaded.jarSha256) {
        throw 'Restored uploaded driver record is not intact'
    }
    $restoredTest = Invoke-GatewayJson 'Post' "/api/admin/datasources/$dataSourceId/test" $null $restoredAdminToken
    if ($restoredTest.productName -ne 'MySQL') {
        throw 'Restored data source connection test did not return MySQL'
    }
    "restored_driver_record=true restored_connection_test=PASS product=MySQL"

    $targetBeforeRestoredCall = Invoke-Step8Tool list $targetSchema
    $targetTablesRestored = Get-TablesFromList $targetBeforeRestoredCall
    if ([long]$targetTablesRestored['STEP8_TARGET_ITEMS'] -ne 2) {
        throw 'Target business rows changed during backup/restore'
    }
    "target_rows_after_restore_before_call=2 target_not_in_meta_backup=true target_not_in_meta_restore=true"

    $afterCode = "AFTER-$runId"
    $after = Invoke-DataRequest $machineToken @{
        operation = 'INSERT'
        table = 'STEP8_TARGET_ITEMS'
        rows = @(@{ CODE = $afterCode; NOTE = 'inserted after restore' })
    }
    if ($after.code -ne 'OK' -or [int]$after.data.affectedRows -ne 1) {
        throw 'Machine token data call failed on the restored instance'
    }
    $targetAfterRestoredCall = Invoke-Step8Tool list $targetSchema
    $targetTablesFinal = Get-TablesFromList $targetAfterRestoredCall
    if ([long]$targetTablesFinal['STEP8_TARGET_ITEMS'] -ne 3) {
        throw 'Restored data call did not add exactly one target row'
    }
    "restored_token_data_call=OK affectedRows=1 target_rows_after_call=3"

    $restoreListAfterStart = Invoke-Step8Tool list $restoreSchema
    $restoreFlywayRowsAfterStart = Get-ToolNumber $restoreListAfterStart 'flyway_history_rows'
    if ($restoreFlywayRowsAfterStart -ne $restoreFlywayRowsBeforeStart) {
        throw 'Migration history changed during the restored startup'
    }
    $secondOut = Join-Path $logDir 'app-restored.out.log'
    $applied = Count-LogMatches $secondOut 'Successfully applied'
    if ($applied -ne 0) {
        throw 'The restored startup applied migrations'
    }
    if ((Count-LogMatches $secondOut 'Failed to load JDBC driver') -ne 0) {
        throw 'The restored startup logged a JDBC driver load failure'
    }
    "restored_migrations_applied=0 flyway_rows_before=$restoreFlywayRowsBeforeStart flyway_rows_after=$restoreFlywayRowsAfterStart"

    Stop-Gateway $second
    $second = $null
    "restored_app_stopped=true"
} finally {
    if ($script:activeProcess) {
        try { Stop-Gateway $script:activeProcess } catch { }
    }
    if ($classpath) {
        $cleanupSchemas = @($targetSchema, $restoreSchema, $backupSchema, $metaSchema)
        foreach ($schema in $cleanupSchemas) {
            if (-not ($schema -match '^gateway_step8_[a-z0-9_]+$')) {
                throw "Refusing cleanup of unexpected schema name: $schema"
            }
        }
        $cleanupOutput = Invoke-Step8Tool drop-batch $targetSchema $restoreSchema $backupSchema $metaSchema
        if ((Get-FlywayValue $cleanupOutput 'remaining') -ne '0') {
            throw 'Schema cleanup left drill schemas behind'
        }
        "schemas_dropped=true remaining=0"
    }
    foreach ($name in $envNames) {
        if ($null -eq $savedEnv[$name]) { Remove-Item -LiteralPath ("Env:" + $name) -ErrorAction SilentlyContinue } else { [Environment]::SetEnvironmentVariable($name, $savedEnv[$name], 'Process') }
    }
    Pop-Location
}

"RESULT=PASS"
