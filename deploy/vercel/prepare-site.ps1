[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$BackendUrl
)

$ErrorActionPreference = 'Stop'

[Uri]$origin = $null
if ($BackendUrl -notmatch '^https://[^/?#\\@\s]+/?$' -or
    -not [Uri]::TryCreate($BackendUrl, [UriKind]::Absolute, [ref]$origin) -or
    -not $origin.Host -or $origin.IsLoopback) {
    throw 'Supply a public HTTPS origin such as https://api.example.com, with the hostname and optional port only.'
}

function Initialize-SiteDirectory([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) {
        New-Item -ItemType Directory -Path $Path | Out-Null
    }
    $directory = Get-Item -LiteralPath $Path -Force
    if (-not $directory.PSIsContainer -or ($directory.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Expected an ordinary directory at $Path"
    }
}

$projectRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$gateway = Join-Path $projectRoot 'gatewayServer'
$source = Join-Path $gateway 'src/main/resources/static'
$assets = @('group-orders.html', 'group-orders.css', 'group-orders.js')
$sources = foreach ($name in $assets) {
    $file = Get-Item -LiteralPath (Join-Path $source $name) -Force
    if ($file.PSIsContainer -or ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Expected a static file at $($file.FullName)"
    }
    $file
}

$target = Join-Path $gateway 'target'
$site = Join-Path $target 'vercel-site'
$public = Join-Path $site 'public'
foreach ($directory in @($gateway, $target, $site)) {
    Initialize-SiteDirectory $directory
}

# Keep deployments limited to this page, its routing config, and local Vercel project metadata.
foreach ($entry in Get-ChildItem -LiteralPath $site -Force) {
    $isDirectory = $entry.Name -cin @('public', '.vercel')
    if ($entry.Name -cnotin @('public', '.vercel', '.gitignore', 'vercel.json') -or
        $entry.PSIsContainer -ne $isDirectory -or ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Unexpected entry in the Vercel deployment folder: $($entry.FullName)"
    }
}

Initialize-SiteDirectory $public
foreach ($entry in Get-ChildItem -LiteralPath $public -Force) {
    if ($entry.Name -cnotin $assets -or $entry.PSIsContainer -or
        ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Unexpected entry in the Vercel public folder: $($entry.FullName)"
    }
}

foreach ($file in $sources) {
    Copy-Item -LiteralPath $file.FullName -Destination $public -Force
}

$backend = $origin.GetLeftPart([UriPartial]::Authority)
$config = [ordered]@{
    '$schema' = 'https://openapi.vercel.sh/vercel.json'
    outputDirectory = 'public'
    redirects = @(@{ source = '/'; destination = '/group-orders.html'; permanent = $false })
    rewrites = @(@{ source = '/api/:path*'; destination = "$backend/api/:path*" })
    headers = @(@{
        source = '/api/:path*'
        headers = @(
            @{ key = 'Cache-Control'; value = 'no-store' }
            @{ key = 'Vercel-CDN-Cache-Control'; value = 'no-store' }
        )
    })
}

$json = ConvertTo-Json -InputObject $config -Depth 8
[IO.File]::WriteAllText((Join-Path $site 'vercel.json'), $json, [Text.UTF8Encoding]::new($false))
Write-Output "Prepared $site for Vercel. API requests will go to $backend."
