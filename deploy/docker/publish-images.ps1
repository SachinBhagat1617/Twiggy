[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[a-z0-9]+(?:[._-][a-z0-9]+)*$', Options = 'None')]
    [string]$DockerHubNamespace
)

$ErrorActionPreference = 'Stop'

$projectRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$composePath = Join-Path $projectRoot 'compose.yaml'
$dockerCommand = if ($env:OS -eq 'Windows_NT') { 'docker.exe' } else { 'docker' }
$docker = (Get-Command $dockerCommand -CommandType Application | Select-Object -First 1).Source

# Publishing only needs image names, so Compose must not require runtime env files.
$imageOnlyOverride = @'
services:
  user-service:
    env_file: !reset []
  catalogue-service:
    env_file: !reset []
  ordering-service:
    env_file: !reset []
  gateway-server:
    env_file: !reset []
  genie:
    env_file: !reset []
'@
$sourceImages = @($imageOnlyOverride | & $docker compose -f $composePath -f - config --no-env-resolution --images)
if ($LASTEXITCODE -ne 0) {
    throw 'Could not read the image tags from compose.yaml.'
}

$images = [ordered]@{}
$imagePattern = '-(?<service>eureka-server|config-server|user-service|catalogue-service|ordering-service|gateway-server|genie):(?<tag>[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})$'
foreach ($source in $sourceImages) {
    if ($source -cnotmatch $imagePattern) {
        throw "Unrecognized Twiggy image in compose.yaml: $source"
    }
    $service = $Matches['service']
    if ($images.Contains($service)) {
        throw "More than one Compose image matches $service."
    }
    $images[$service] = @{
        Source = $source
        Target = "$DockerHubNamespace/twiggy-${service}:$($Matches['tag'])"
    }
}
if ($images.Count -ne 7) {
    throw "Expected seven Twiggy images in compose.yaml, found $($images.Count)."
}

$missing = foreach ($image in $images.Values) {
    & $docker image inspect --format '{{.Id}}' $image.Source | Out-Null
    if ($LASTEXITCODE -ne 0) { $image.Source }
}
if ($missing) {
    throw "Build or load these images locally before publishing: $($missing -join ', ')"
}

foreach ($image in $images.Values) {
    if ($image.Source -cne $image.Target) {
        & $docker image tag $image.Source $image.Target
        if ($LASTEXITCODE -ne 0) { throw "Could not tag $($image.Source) as $($image.Target)." }
    }

    Write-Host "Publishing $($image.Target)"
    & $docker image push $image.Target
    if ($LASTEXITCODE -ne 0) { throw "Docker Hub push failed for $($image.Target)." }
}
