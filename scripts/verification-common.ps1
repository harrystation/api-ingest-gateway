function Get-GatewayArtifactPath {
    param([Parameter(Mandatory = $true)][string]$BackendPath)
    if ($env:GATEWAY_VERIFY_JAR) {
        if (-not (Test-Path -LiteralPath $env:GATEWAY_VERIFY_JAR)) { throw 'Frozen verification JAR is missing' }
        return (Resolve-Path -LiteralPath $env:GATEWAY_VERIFY_JAR).Path
    }
    [xml]$project = Get-Content -LiteralPath (Join-Path $BackendPath 'pom.xml') -Raw
    $artifact = [string]$project.project.artifactId
    $version = [string]$project.project.version
    if (-not $artifact -or -not $version) { throw 'Missing application artifact/version in pom.xml' }
    return Join-Path $BackendPath ("target/{0}-{1}.jar" -f $artifact, $version)
}