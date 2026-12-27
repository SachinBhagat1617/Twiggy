[CmdletBinding()]
param(
    [ValidateSet('eureka-server', 'config-server', 'user-service', 'catalogue-service', 'ordering-service', 'gateway-server', 'genie')]
    [string]$Service
)

$ErrorActionPreference = 'Stop'

$dockerCommand = if ($env:OS -eq 'Windows_NT') { 'docker.exe' } else { 'docker' }
$mavenCommand = if ($env:OS -eq 'Windows_NT') { 'mvn.cmd' } else { 'mvn' }
$docker = Get-Command $dockerCommand -CommandType Application | Select-Object -First 1
$engine = & $docker.Source info --format '{{.OSType}}'
if ($LASTEXITCODE -ne 0) {
    throw 'Could not connect to Docker. Start Rancher Desktop with Moby or Docker Desktop and check the selected Docker context.'
}
if ($engine -ne 'linux') {
    throw 'Twiggy images require Docker to use Linux containers.'
}

$projectRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$projects = [ordered]@{
    'eureka-server'     = 'eurekaServer/pom.xml'
    'config-server'     = 'configServer/pom.xml'
    'user-service'      = 'userService/pom.xml'
    'catalogue-service' = 'catalogueService/pom.xml'
    'ordering-service'  = 'orderingService/pom.xml'
    'gateway-server'    = 'gatewayServer/pom.xml'
}
$imagePrefix = if ($env:TWIGGY_IMAGE_PREFIX) { $env:TWIGGY_IMAGE_PREFIX } else { 'twiggy' }
$imageTag = if ($env:TWIGGY_IMAGE_TAG) { $env:TWIGGY_IMAGE_TAG } else { '1.0' }
$services = if ($Service) { $Service.ToLowerInvariant() } else { @($projects.Keys) + 'genie' }
if ($services | Where-Object { $_ -ne 'genie' }) {
    $maven = Get-Command $mavenCommand -CommandType Application | Select-Object -First 1
}

foreach ($name in $services) {
    $image = "${imagePrefix}-${name}:${imageTag}"
    Write-Host "Building $image"
    if ($name -eq 'genie') {
        $dockerfile = Join-Path $projectRoot 'mcp_server/Dockerfile'
        & $docker.Source build --file $dockerfile --tag $image $projectRoot
        if ($LASTEXITCODE -ne 0) {
            throw "Docker failed to build $image (exit code $LASTEXITCODE)."
        }
        continue
    }

    $pom = Join-Path $projectRoot $projects[$name]
    # Give build-image a fresh plain JAR so it can package its own archive.
    $buildArguments = @(
        '-f', $pom,
        '-DskipTests',
        '-Dmaven.jar.forceCreation=true',
        '-Dspring-boot.repackage.skip=true',
        "-Dspring-boot.build-image.imageName=$image",
        'spring-boot:build-image'
    )
    & $maven.Source @buildArguments
    if ($LASTEXITCODE -ne 0) {
        throw "Maven failed to build $image (exit code $LASTEXITCODE)."
    }
}
