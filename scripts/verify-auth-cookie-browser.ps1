param([int]$BackendPort=3443,[int]$ProxyPort=3444,[int]$CdpPort=9444)
$ErrorActionPreference='Stop'
$repoRoot=Split-Path -Parent $PSScriptRoot
$backend=Join-Path $repoRoot 'backend'
. (Join-Path $PSScriptRoot 'verification-common.ps1')
$java=Join-Path $env:JAVA_HOME 'bin/java.exe'
$edge=Join-Path ${env:ProgramFiles(x86)} 'Microsoft/Edge/Application/msedge.exe'
foreach($port in @($BackendPort,$ProxyPort,$CdpPort)) {
    if(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue){throw "Test port $port is occupied"}
}
if(-not(Test-Path -LiteralPath $edge)){throw 'Edge was not found'}
$root=Join-Path $backend ('target/cookie-race-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $root | Out-Null
$names=@('COOKIE_TEST_BACKEND','COOKIE_TEST_PROXY_PORT','COOKIE_TEST_EDGE_CDP')
$saved=@{};foreach($name in $names){$saved[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
$app=$null;$browser=$null
try {
    $args=@('-jar',(Get-GatewayArtifactPath -BackendPath $backend),"--server.port=$BackendPort",'--server.address=127.0.0.1',
        '--spring.datasource.url=jdbc:h2:mem:cookie_final;MODE=MySQL;DB_CLOSE_DELAY=-1',
        '--spring.datasource.driver-class-name=org.h2.Driver','--spring.datasource.username=sa','--spring.datasource.password=',
        '--app.admin.username=admin','--app.admin.password=admin',"--app.storage.root=$root/storage",
        "--app.security.allowed-origins=http://127.0.0.1:$ProxyPort")
    $app=Start-Process -FilePath $java -ArgumentList $args -WorkingDirectory $backend -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $root 'app.out.log') -RedirectStandardError (Join-Path $root 'app.err.log')
    $ready=$false
    for($i=0;$i -lt 90;$i++){
        if($app.HasExited){throw 'Isolated cookie-test app exited'}
        try{Invoke-RestMethod "http://127.0.0.1:$BackendPort/api/auth/public-config" -TimeoutSec 2 | Out-Null;$ready=$true;break}
        catch{Start-Sleep -Milliseconds 500}
    }
    if(-not $ready){throw 'Cookie-test app did not become ready'}
    $browser=Start-Process -FilePath $edge -ArgumentList @('--headless=new','--no-first-run',
        "--remote-debugging-port=$CdpPort",'--remote-debugging-address=127.0.0.1',"--user-data-dir=$root/edge-profile",'about:blank') `
        -WindowStyle Hidden -PassThru
    $ready=$false
    for($i=0;$i -lt 40;$i++){
        try{Invoke-RestMethod "http://127.0.0.1:$CdpPort/json/version" -TimeoutSec 2 | Out-Null;$ready=$true;break}
        catch{Start-Sleep -Milliseconds 250}
    }
    if(-not $ready){throw 'Isolated Edge did not become ready'}
    $env:COOKIE_TEST_BACKEND="http://127.0.0.1:$BackendPort"
    $env:COOKIE_TEST_PROXY_PORT=[string]$ProxyPort
    $env:COOKIE_TEST_EDGE_CDP="http://127.0.0.1:$CdpPort"
    & node (Join-Path $PSScriptRoot 'verify-step3-browser-cookie-race.mjs')
    if($LASTEXITCODE -ne 0){throw 'Cookie race browser verification failed'}
    'COOKIE_BROWSER_RESULT=PASS'
} finally {
    foreach($process in @($browser,$app)){if($process -and -not $process.HasExited){$process.Kill($true);$process.WaitForExit(10000)|Out-Null}}
    foreach($name in $names){
        if($null -eq $saved[$name]){Remove-Item -LiteralPath ("Env:"+$name) -ErrorAction SilentlyContinue}
        else{[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}
    }
}
