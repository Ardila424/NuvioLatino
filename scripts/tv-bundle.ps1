[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$TvUrl,

    [Parameter(Mandatory = $true)]
    [string]$Name
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$bundlesDir = Join-Path $repoRoot 'app\src\test\resources\bundles'

$safeName = ($Name.Trim() -replace '[^a-zA-Z0-9._-]', '-')
if ([string]::IsNullOrWhiteSpace($safeName)) {
    throw "El nombre de caso '$Name' no es válido."
}
if ($safeName.EndsWith('.json')) {
    $safeName = $safeName.Substring(0, $safeName.Length - 5)
}

try {
    $builder = New-Object System.UriBuilder($TvUrl.Trim())
} catch {
    throw "La URL '$TvUrl' no es válida: $($_.Exception.Message)"
}

if ([string]::IsNullOrWhiteSpace($builder.Query) -or $builder.Query -notmatch '(^|[?&])t=[^&]+') {
    throw "Falta el token '?t=...' en -TvUrl."
}
if ($builder.Path -eq '/' -or [string]::IsNullOrWhiteSpace($builder.Path)) {
    $builder.Path = '/bundle.json'
}
$bundleUrl = $builder.Uri.AbsoluteUri

Write-Host "Descargando paquete desde $bundleUrl ..." -ForegroundColor Cyan
$response = Invoke-WebRequest -Uri $bundleUrl -UseBasicParsing -TimeoutSec 20
if ($response.StatusCode -ne 200) {
    throw "El TV respondió HTTP $($response.StatusCode)."
}

$rawJson = $response.Content
if ($rawJson -is [byte[]]) {
    $rawJson = [System.Text.Encoding]::UTF8.GetString($rawJson)
}

try {
    $parsed = $rawJson | ConvertFrom-Json
} catch {
    throw "La respuesta no es un JSON válido: $($_.Exception.Message)"
}

if ($null -eq $parsed.schemaVersion) {
    throw "El JSON descargado no contiene 'schemaVersion'."
}

$forbiddenPatterns = @(
    '"clearKeys"',
    '"proxyHeaders"',
    '"magnetUri"',
    '"nzbUrl"',
    '"externalUrl"',
    '"serverTarget"',
    'apikey=',
    'token='
)
foreach ($pattern in $forbiddenPatterns) {
    if ($rawJson -match [regex]::Escape($pattern)) {
        throw "ABORTADO: se detectó un campo o patrón prohibido ('$pattern') en el JSON descargado."
    }
}

if (-not (Test-Path $bundlesDir)) {
    New-Item -ItemType Directory -Path $bundlesDir -Force | Out-Null
}
$targetPath = Join-Path $bundlesDir "$safeName.json"
[System.IO.File]::WriteAllText($targetPath, $rawJson, (New-Object System.Text.UTF8Encoding($false)))

$streamCount = if ($null -ne $parsed.streams) { @($parsed.streams).Count } else { 0 }
Write-Host "Guardado en $targetPath ($streamCount fuentes). Ejecuta StreamBundleReplayTest para validarlo." -ForegroundColor Green
