<#
.SYNOPSIS
Inspects or restores a .dsbackup.zip Datasheet backup archive.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [string]$Archive,
    [string]$Url = $(if ($env:DATASHEET_URL) { $env:DATASHEET_URL } else { "http://127.0.0.1:8080" }),
    [switch]$Offline,
    [string]$DataDir = $env:DATASHEET_DATA_DIR,
    [string]$JarPath = $env:DATASHEET_JAR,
    [Alias("CellId")] [string]$SiteId = $(if ($env:DATASHEET_SITE_ID) { $env:DATASHEET_SITE_ID } elseif ($env:DATASHEET_CELL_ID) { $env:DATASHEET_CELL_ID } else { "local-site" }),
    [string]$Token = $env:DATASHEET_AUTH_TOKEN,
    [string]$TokenFile = "",
    [switch]$InspectOnly,
    [string]$TargetId = "",
    [switch]$Overwrite,
    [switch]$Activate,
    [switch]$NoDatabases,
    [string]$ExternalDbStrategy = "CONVERT_TO_SQLITE",
    [string[]]$DatasourceOverride = @(),
    [string]$OverridesFile = "",
    [switch]$NoPreserveExistingSecrets,
    [switch]$NoRestoreUiState,
    [Alias("NoRewriteCellRefs")] [switch]$NoRewriteSiteRefs,
    [switch]$NoVerify,
    [int]$TimeoutSec = 600
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path -LiteralPath $Archive)) {
    throw "Backup archive not found: $Archive"
}
if ($TokenFile) {
    $Token = (Get-Content -Raw -Path $TokenFile).Trim()
}

$sidecarSha = ""
$sidecarPath = $Archive + ".sha256"
if (-not $NoVerify -and (Test-Path -LiteralPath $sidecarPath)) {
    $expected = ((Get-Content -Path $sidecarPath -TotalCount 1) -split '\s+')[0].Trim().ToLowerInvariant()
    $actual = (Get-FileHash -Path $Archive -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($expected -ne $actual) {
        throw "Sidecar SHA-256 mismatch: expected=$expected, actual=$actual"
    }
    $sidecarSha = $actual
    Write-Host "Verified sidecar SHA-256: $actual"
}

function Invoke-DatasheetCli([string[]]$CliArgs) {
    $scriptDir = Split-Path -Parent $MyInvocation.PSCommandPath
    $javaBin = "java"
    $cpArg = ""
    $bundledJava = Join-Path $scriptDir "..\jre\bin\java.exe"
    $bundledLib = Join-Path $scriptDir "..\lib"
    if ((Test-Path $bundledJava) -and (Test-Path $bundledLib)) {
        $javaBin = $bundledJava
        $cpArg = (Join-Path $bundledLib "*")
    } elseif ($JarPath) {
        $cpArg = $JarPath
    } else {
        $candidates = Get-ChildItem -Path (Join-Path $scriptDir "..\datasheet\target") -Filter "datasheet-*-all.jar" -ErrorAction SilentlyContinue
        if ($candidates) { $cpArg = $candidates[0].FullName }
    }
    if (-not $cpArg) { throw "Could not locate Datasheet JAR. Pass -JarPath or set DATASHEET_JAR." }
    & $javaBin --enable-native-access=ALL-UNNAMED -cp $cpArg org.reldb.datasheet.Datasheet @CliArgs
    if ($LASTEXITCODE -ne 0) { throw "Datasheet CLI exited with code $LASTEXITCODE" }
}

if ($Offline) {
    if (-not $DataDir) { throw "-Offline requires -DataDir." }
    if ($InspectOnly) {
        $cliArgs = @("--data-dir", $DataDir, "--inspect-backup", $Archive)
        if ($NoVerify) { $cliArgs += "--restore-no-verify" }
        Invoke-DatasheetCli $cliArgs
        exit 0
    }
    $cliArgs = @("--data-dir", $DataDir, "--site-id", $SiteId, "--restore-datasheet", $Archive, "--external-db-strategy", $ExternalDbStrategy)
    if ($TargetId) { $cliArgs += @("--target-datasheet-id", $TargetId) }
    if ($Overwrite) { $cliArgs += "--restore-overwrite" }
    if ($Activate) { $cliArgs += "--restore-activate" }
    if ($NoDatabases) { $cliArgs += "--restore-no-databases" }
    if ($NoVerify) { $cliArgs += "--restore-no-verify" }
    Invoke-DatasheetCli $cliArgs
    exit 0
}

$baseUrl = $Url.TrimEnd("/")
$headers = @{}
if ($Token) { $headers["Authorization"] = "Bearer $Token" }
$headers["Content-Type"] = "application/zip"

if ($InspectOnly) {
    $res = Invoke-RestMethod -Method Post -Uri "$baseUrl/api/v1/datasheets/backup/inspect?verify=$(-not $NoVerify)" -Headers $headers -InFile $Archive -TimeoutSec $TimeoutSec
    $res | ConvertTo-Json -Depth 12
    if (-not $res.valid) { exit 1 }
    exit 0
}

$overrides = @{}
if ($OverridesFile) {
    $loaded = Get-Content -Raw -Path $OverridesFile | ConvertFrom-Json
    $loaded.PSObject.Properties | ForEach-Object { $overrides[$_.Name] = $_.Value }
}
foreach ($entry in $DatasourceOverride) {
    if ($entry -match '^([^=]+)=(.+)$') {
        $overrides[$matches[1].Trim()] = @{ jdbcUrl = $matches[2].Trim() }
    }
}

$opts = @{
    targetDatasheetId = $(if ($TargetId) { $TargetId } else { $null })
    overwrite = $Overwrite.IsPresent
    activate = $Activate.IsPresent
    restoreDatabases = (-not $NoDatabases)
    externalDbStrategy = $ExternalDbStrategy
    datasourceOverrides = $overrides
    preserveExistingSecrets = (-not $NoPreserveExistingSecrets)
    restoreUiState = (-not $NoRestoreUiState)
    rewriteSiteReferences = (-not $NoRewriteSiteRefs)
    verifyChecksums = (-not $NoVerify)
}
$optsJson = $opts | ConvertTo-Json -Depth 10 -Compress
$headers["X-Datasheet-Restore-Options"] = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($optsJson))
if ($sidecarSha) { $headers["X-Backup-Sha256"] = $sidecarSha }

$result = Invoke-RestMethod -Method Post -Uri "$baseUrl/api/v1/datasheets/restore" -Headers $headers -InFile $Archive -TimeoutSec $TimeoutSec
$result | ConvertTo-Json -Depth 12
