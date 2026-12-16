[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$TvIp,

    [Parameter(Mandatory = $true)]
    [string]$ImdbId,

    [ValidateSet('movie', 'series')]
    [string]$Type = 'movie',

    [int]$Season = -1,

    [int]$Episode = -1,

    [string]$Name = '',

    [int]$WaitSeconds = 60,

    [switch]$SkipBuild,

    [switch]$Install
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$apkPath = Join-Path $repoRoot 'app\build\outputs\apk\full\release\app-full-armeabi-v7a-release.apk'

function Fail([string]$Message) {
    throw $Message
}

function Escape-AdbShellArg([string]$Value) {
    if ($null -eq $Value) { return "''" }
    return "'" + ($Value -replace "'", "'\''") + "'"
}

function Get-ProviderBudget([string]$Provider) {
    if ([string]::IsNullOrWhiteSpace($Provider)) { return 30 }
    switch ($Provider.Trim().ToLowerInvariant()) {
        'torbox' { return 30 }
        'realdebrid' { return 15 }
        'real-debrid' { return 15 }
        'rd' { return 15 }
        'premiumize' { return 20 }
        'http' { return 30 }
        default { return 30 }
    }
}

function Capture-AdbBinary([string]$AdbExe, [string[]]$Arguments, [string]$OutFile) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $AdbExe
    $psi.Arguments = ($Arguments | ForEach-Object {
        if ($_ -match '[\s"]') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ }
    }) -join ' '
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true

    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    [void]$proc.Start()
    $fs = [System.IO.File]::Create($OutFile)
    try {
        $proc.StandardOutput.BaseStream.CopyTo($fs)
    } finally {
        $fs.Dispose()
    }
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    if ($proc.ExitCode -ne 0) {
        Fail "adb $($Arguments -join ' ') falló (exit $($proc.ExitCode)): $stderr"
    }
}

if ($Type -eq 'series' -and ($Season -lt 0 -or $Episode -lt 0)) {
    Fail "Para -Type series debes pasar -Season y -Episode (enteros >= 0)."
}

$videoId = if ($Type -eq 'series') { "${ImdbId}:${Season}:${Episode}" } else { $ImdbId }
$displayName = if ([string]::IsNullOrWhiteSpace($Name)) { $ImdbId } else { $Name }

if (-not $env:JAVA_HOME) {
    $candidateJbr = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path $candidateJbr) { $env:JAVA_HOME = $candidateJbr }
}

$adbCmd = Get-Command adb -ErrorAction SilentlyContinue
$adbExe = if ($null -ne $adbCmd) {
    $adbCmd.Source
} else {
    $fallbackAdb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
    if (Test-Path $fallbackAdb) { $fallbackAdb } else { $null }
}
if (-not $adbExe) {
    Fail "No encontré adb en PATH ni en $env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe."
}

$adbTarget = if ($TvIp.Contains(':')) { $TvIp } else { "${TvIp}:5555" }

Push-Location $repoRoot
try {
    if (-not $SkipBuild) {
        $env:CI_USE_DEBUG_SIGNING = 'true'
        Write-Host "Compilando release armeabi-v7a (-PtvAbi=armeabi-v7a)..." -ForegroundColor Cyan
        $prevPref = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        & .\gradlew.bat :app:assembleFullRelease -PtvAbi=armeabi-v7a --console=plain
        $gradleExit = $LASTEXITCODE
        $ErrorActionPreference = $prevPref
        if ($gradleExit -ne 0) {
            Fail "Gradle falló con código $gradleExit."
        }
    }

    if ($Install -and -not (Test-Path $apkPath)) {
        Fail "No existe el APK esperado: $apkPath"
    }

    Write-Host "Conectando por ADB a $adbTarget ..." -ForegroundColor Cyan
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & $adbExe connect $adbTarget
    $connectExit = $LASTEXITCODE
    $ErrorActionPreference = $prevPref
    if ($connectExit -ne 0) {
        Fail "adb connect $adbTarget falló (exit $connectExit)."
    }

    if ($Install) {
        Write-Host "Instalando release com.nuviolatam.tv ..." -ForegroundColor Cyan
        $prevPref = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        & $adbExe -s $adbTarget install -r $apkPath
        $installExit = $LASTEXITCODE
        $ErrorActionPreference = $prevPref
        if ($installExit -ne 0) {
            Fail "adb install -r falló (exit $installExit)."
        }
    } else {
        Write-Host "Omitiendo instalación (usa -Install para instalar la APK release)." -ForegroundColor Yellow
    }

    & $adbExe -s $adbTarget shell setprop log.tag.NUVIO_EVT DEBUG
    if ($LASTEXITCODE -ne 0) { Fail "No se pudo activar log.tag.NUVIO_EVT DEBUG." }

    & $adbExe -s $adbTarget logcat -c
    if ($LASTEXITCODE -ne 0) { Fail "No se pudo limpiar logcat." }

    $amArgs = @(
        '-s', $adbTarget, 'shell', 'am', 'start',
        '-n', 'com.nuviolatam.tv/com.nuvio.tv.MainActivity',
        '--es', 'contentId', (Escape-AdbShellArg $ImdbId),
        '--es', 'contentType', (Escape-AdbShellArg $Type),
        '--es', 'launchMode', 'stream',
        '--es', 'videoId', (Escape-AdbShellArg $videoId),
        '--es', 'name', (Escape-AdbShellArg $displayName)
    )
    if ($Type -eq 'series') {
        $amArgs += @('--ei', 'season', "$Season", '--ei', 'episode', "$Episode")
    }

    Write-Host "Abriendo fuentes en el TV para $videoId ($Type)..." -ForegroundColor Cyan
    & $adbExe @amArgs
    if ($LASTEXITCODE -ne 0) {
        Fail "am start falló al abrir MainActivity."
    }

    Write-Host "Esperando $WaitSeconds s antes de capturar pantalla y logcat..." -ForegroundColor Cyan
    Start-Sleep -Seconds $WaitSeconds

    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $outDir = Join-Path $repoRoot "build\tv-verify\$stamp"
    New-Item -ItemType Directory -Path $outDir -Force | Out-Null
    $screenPath = Join-Path $outDir 'screen.png'
    $eventsPath = Join-Path $outDir 'events.log'
    $reportPath = Join-Path $outDir 'report.md'

    Capture-AdbBinary -AdbExe $adbExe -Arguments @('-s', $adbTarget, 'exec-out', 'screencap', '-p') -OutFile $screenPath

    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $logLines = & $adbExe -s $adbTarget logcat -d -s NUVIO_EVT:I
    $logExit = $LASTEXITCODE
    $ErrorActionPreference = $prevPref
    if ($logExit -ne 0) {
        Fail "No se pudo leer logcat NUVIO_EVT:I."
    }
    [System.IO.File]::WriteAllLines($eventsPath, @($logLines), (New-Object System.Text.UTF8Encoding($false)))

    $parsedEvents = New-Object System.Collections.ArrayList
    foreach ($line in @($logLines)) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        $braceIdx = $line.IndexOf('{')
        if ($braceIdx -lt 0) { continue }
        $jsonPart = $line.Substring($braceIdx)
        try {
            $obj = $jsonPart | ConvertFrom-Json
            if ($null -ne $obj -and $null -ne $obj.ev) {
                [void]$parsedEvents.Add($obj)
            }
        } catch {
            # Ignorar líneas truncadas o no JSON
        }
    }

    $eventsArray = @($parsedEvents.ToArray())
    if ($eventsArray.Count -eq 0) {
        $msg = "No hay eventos NUVIO_EVT: ¿la build incluye la Fase 1? ¿el TV está en la pantalla de perfiles?"
        Write-Host $msg -ForegroundColor Red
        $noEventReport = @"
# TV Verify — FALLA ($stamp)

- **Target:** $adbTarget
- **Contenido:** $videoId ($Type) — $displayName
- **Error:** $msg
- **Captura:** $screenPath
- **Log:** $eventsPath
"@
        [System.IO.File]::WriteAllText($reportPath, $noEventReport, (New-Object System.Text.UTF8Encoding($true)))
        exit 1
    }

    $hasLoaded = @($eventsArray | Where-Object { $_.ev -eq 'screen_streams_loaded' }).Count -gt 0
    $invariantViolations = @($eventsArray | Where-Object { $_.ev -eq 'invariant_violation' })
    $hasBatchStart = @($eventsArray | Where-Object { $_.ev -eq 'batch_start' }).Count -gt 0
    $chipCountEvents = @($eventsArray | Where-Object { $_.ev -eq 'chip_counts' })
    $audioHintEvents = @($eventsArray | Where-Object { $_.ev -like 'audio_hint_*' })
    $autoplayWarning = ($audioHintEvents.Count -gt 0 -and $chipCountEvents.Count -eq 0)
    if ($autoplayWarning) {
        Write-Host "Aviso: hay eventos audio_hint_* sin chip_counts (el autoplay pudo haber saltado directo al reproductor)." -ForegroundColor Yellow
    }

    $lastChip = if ($chipCountEvents.Count -gt 0) { $chipCountEvents[$chipCountEvents.Count - 1] } else { $null }
    $chipMatchesCards = if ($null -ne $lastChip) {
        [int]$lastChip.latinoChip -eq [int]$lastChip.latinoCards
    } else {
        $false
    }

    # Ventana deslizante de 60 s por proveedor para probe_start
    $budgetOk = $true
    $budgetDetails = New-Object System.Collections.ArrayList
    $probeStarts = @($eventsArray | Where-Object { $_.ev -eq 'probe_start' })
    $providers = @($probeStarts | ForEach-Object { [string]$_.provider } | Select-Object -Unique)
    foreach ($prov in $providers) {
        $timestamps = @($probeStarts | Where-Object { [string]$_.provider -eq $prov } | ForEach-Object { [long]$_.t } | Sort-Object)
        $limit = Get-ProviderBudget $prov
        $maxInWindow = 0
        $left = 0
        for ($right = 0; $right -lt $timestamps.Count; $right++) {
            while (($timestamps[$right] - $timestamps[$left]) -gt 60000) {
                $left++
            }
            $windowSize = $right - $left + 1
            if ($windowSize -gt $maxInWindow) { $maxInWindow = $windowSize }
        }
        $provOk = ($maxInWindow -le $limit)
        if (-not $provOk) { $budgetOk = $false }
        $provLabel = if ([string]::IsNullOrWhiteSpace($prov)) { 'unknown' } else { $prov }
        [void]$budgetDetails.Add("${provLabel}: máx ${maxInWindow}/${limit} en 60s")
    }

    $mismatchSkips = @($eventsArray | Where-Object { $_.ev -eq 'audio_hint_skipped' -and $_.reason -eq 'mismatch' })
    $audioHintOk = ($mismatchSkips.Count -eq 0)

    $checks = @(
        @{ Name = 'screen_streams_loaded'; Pass = $hasLoaded; Detail = $(if ($hasLoaded) { 'Presente' } else { 'Ausente' }) },
        @{ Name = 'sin invariant_violation'; Pass = ($invariantViolations.Count -eq 0); Detail = "$($invariantViolations.Count) violaciones" },
        @{ Name = 'batch_start'; Pass = $hasBatchStart; Detail = $(if ($hasBatchStart) { 'Presente' } else { 'Ausente' }) },
        @{ Name = 'latinoChip == latinoCards'; Pass = $chipMatchesCards; Detail = $(if ($null -ne $lastChip) { "latinoChip=$($lastChip.latinoChip), latinoCards=$($lastChip.latinoCards)" } else { 'Sin evento chip_counts' }) },
        @{ Name = 'presupuesto probe_start (60s)'; Pass = $budgetOk; Detail = $(if ($budgetDetails.Count -gt 0) { $budgetDetails -join '; ' } else { 'Sin sondas ejecutadas' }) },
        @{ Name = 'audio_hint sin mismatch'; Pass = $audioHintOk; Detail = $(if ($audioHintEvents.Count -eq 0) { 'No se reprodujo (sin eventos audio_hint_*)' } else { "mismatch=$($mismatchSkips.Count)" }) }
    )

    $allPassed = $true
    foreach ($c in $checks) {
        if (-not $c.Pass) { $allPassed = $false }
    }
    $overall = if ($allPassed) { 'APROBADO' } else { 'FALLA' }

    $sb = New-Object System.Text.StringBuilder
    [void]$sb.AppendLine("# TV Verify — $overall ($stamp)")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("- **Target:** $adbTarget")
    [void]$sb.AppendLine("- **Contenido:** $videoId ($Type) — $displayName")
    [void]$sb.AppendLine("- **Eventos leídos:** $($eventsArray.Count)")
    [void]$sb.AppendLine("- **Captura:** $screenPath")
    [void]$sb.AppendLine("- **Log:** $eventsPath")
    if ($autoplayWarning) {
        [void]$sb.AppendLine("- **Aviso:** El autoplay saltó al reproductor (hay audio_hint_* sin chip_counts).")
    }
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("| Comprobación | Resultado | Detalle |")
    [void]$sb.AppendLine("|---|---|---|")
    foreach ($c in $checks) {
        $statusWord = if ($c.Pass) { 'APROBADO' } else { 'FALLA' }
        [void]$sb.AppendLine("| $($c.Name) | $statusWord | $($c.Detail) |")
    }

    [System.IO.File]::WriteAllText($reportPath, $sb.ToString(), (New-Object System.Text.UTF8Encoding($true)))
    Write-Host "Informe escrito en $reportPath -> $overall" -ForegroundColor $(if ($allPassed) { 'Green' } else { 'Red' })

    if ($allPassed) { exit 0 } else { exit 1 }
} finally {
    Pop-Location
}
