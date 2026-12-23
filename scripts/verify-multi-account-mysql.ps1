param([Parameter(Mandatory=$true)][string]$ConfigPath)
$ErrorActionPreference='Stop'
$config=Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json
$names=@('MYSQL_HOST','MYSQL_PORT','MYSQL_USER','MYSQL_PASSWORD','MYSQL_TARGET_TEST')
$saved=@{}
foreach($name in $names){$saved[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
try {
    $env:MYSQL_HOST=[string]$config.host
    $env:MYSQL_PORT=[string]$config.port
    $env:MYSQL_USER=[string]$config.username
    $env:MYSQL_PASSWORD=[string]$config.password
    $env:MYSQL_TARGET_TEST='true'
    if(-not $env:MYSQL_HOST -or -not $env:MYSQL_PORT -or -not $env:MYSQL_USER){throw 'Missing isolated test configuration'}
    Push-Location (Join-Path $PSScriptRoot '../backend')
    try { & ./mvnw.cmd -q '-Dtest=MultiAccountMysqlIT' test; if($LASTEXITCODE -ne 0){throw 'MySQL CRUD verification failed'} }
    finally {Pop-Location}
} finally {
    foreach($name in $names){
        if($null -eq $saved[$name]){Remove-Item -LiteralPath ("Env:"+$name) -ErrorAction SilentlyContinue}
        else{[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}
    }
}
