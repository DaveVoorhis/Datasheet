<#
.SYNOPSIS
Creates full, SHA-256 verified .dsbackup.zip backups of one, several, or all Datasheets.
Supports online mode (Site API) and offline mode (Datasheet CLI).
#>
[CmdletBinding()]
param(
    [string[]]$Datasheet = @(),
    [switch]$Active,
    [switch]$All,
    [string]$Url = $(if ($env:DATASHEET_URL) { $env:DATASHEET_URL } else { "http://127.0.0.1:8080" }),
    [switch]$Offline,
    [string]$DataDir = $env:DATASHEET_DATA_DIR,
    [string]$JarPath = $env:DATASHEET_JAR,
    [Alias("CellId")] [string]$SiteId = $(if ($env:DATASHEET_SITE_ID) { $env:DATASHEET_SITE_ID } elseif ($env:DATASHEET_CELL_ID) { $env:DATASHEET_CELL_ID } else { "local-site" }),
    [string]$Token = $env:DATASHEET_AUTH_TOKEN,
    [string]$TokenFile = "",
    [string]$Output = "",
    [string]$OutputDir = ".",
    [switch]$NoTimestamp,
    [switch]$NoChecksum,
    [switch]$Verify,
    [int]$Retain = 0,
    [switch]$IncludeSecrets,
    [switch]$NoDatabases,
    [switch]$NoExternalDbs,
    [switch]$NoExternalFiles,
    [switch]$NoDerived,
    [switch]$NoMigrations,
    [switch]$IncludeUiState,
    [switch]$WarnOnDbError,
    [int]$TimeoutSec = 600,
    [switch]$Quiet
)

$ErrorActionPreference = "Stop"

function Write-Log([string]$Msg) {
    if (-not $Quiet) { Write-Host $Msg }
}

function Get-FileSha256([string]$Path) {
    return (Get-FileHash -Path $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Prune-OldBackups([string]$DsId, [string]$Dir, [int]$Keep) {
    if ($Keep -lt 1 -or -not (Test-Path $Dir)) { return }
    $files = Get-ChildItem -Path $Dir -Filter "$DsId-*.dsbackup.zip" -File | Sort-Object LastWriteTimeUtc -Descending
    if ($files.Count -gt $Keep) {
        $files | Select-Object -Skip $Keep | ForEach-Object {
            Remove-Item -LiteralPath $_.FullName -Force -ErrorAction SilentlyContinue
            Remove-Item -LiteralPath ($_.FullName + ".sha256") -Force -ErrorAction SilentlyContinue
            Write-Log "Pruned old backup: $($_.FullName)"
        }
    }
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

if ($TokenFile) {
    $Token = (Get-Content -Raw -Path $TokenFile).Trim()
}

if ($Offline) {
    if (-not $DataDir) { throw "-Offline requires -DataDir." }
    New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
    $baseArgs = @("--data-dir", $DataDir, "--site-id", $SiteId)
    if ($IncludeSecrets) { $baseArgs += "--backup-include-secrets" }
    if ($NoDatabases) { $baseArgs += "--backup-no-databases" }
    if ($NoExternalDbs) { $baseArgs += "--backup-no-external-dbs" }
    if ($NoExternalFiles) { $baseArgs += "--backup-no-external-files" }
    if ($IncludeUiState) { $baseArgs += "--backup-include-ui-state" }
    if ($NoTimestamp) { $baseArgs += "--backup-no-timestamp" }

    if ($All) {
        Invoke-DatasheetCli ($baseArgs + @("--backup-all-datasheets", "--backup-output", $OutputDir))
        Get-ChildItem -Path (Join-Path $DataDir "datasheets") -Directory | Where-Object { Test-Path (Join-Path $_.FullName "manifest.json") } | ForEach-Object {
            $dsId = $_.Name
            $latest = Get-ChildItem -Path $OutputDir -Filter "$dsId*.dsbackup.zip" -File | Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
            if ($latest) {
                if (-not $NoChecksum) {
                    $sha = Get-FileSha256 $latest.FullName
                    "$sha  $($latest.Name)" | Set-Content -Path ($latest.FullName + ".sha256") -Encoding Ascii
                }
                if ($Verify) {
                    Invoke-DatasheetCli @("--data-dir", $DataDir, "--inspect-backup", $latest.FullName) | Out-Null
                }
                Prune-OldBackups -DsId $dsId -Dir $OutputDir -Keep $Retain
            }
        }
        exit 0
    }

    if ($Datasheet.Count -eq 0) { $Datasheet = @("active") }
    foreach ($dsId in $Datasheet) {
        $targetOut = if ($Output) { $Output } else { $OutputDir }
        Invoke-DatasheetCli ($baseArgs + @("--backup-datasheet", $dsId, "--backup-output", $targetOut))
    }
    exit 0
}

$baseUrl = $Url.TrimEnd("/")
$headers = @{}
if ($Token) { $headers["Authorization"] = "Bearer $Token" }

if ($All) {
    $listResp = Invoke-RestMethod -Method Get -Uri "$baseUrl/api/v1/datasheets" -Headers $headers -TimeoutSec $TimeoutSec
    $Datasheet = @($listResp.datasheets | ForEach-Object { $_.id })
}
if ($Datasheet.Count -eq 0 -or $Active) {
    $Datasheet = @("active")
}
if ($Output -and $Datasheet.Count -gt 1) {
    throw "-Output can only be used with a single datasheet. Use -OutputDir instead."
}
if (-not $Output) {
    New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
}

$query = "includeDatabases=$(-not $NoDatabases)&includeExternalDatabases=$(-not $NoExternalDbs)&includeExternalFiles=$(-not $NoExternalFiles)&includeDerived=$(-not $NoDerived)&includeMigrations=$(-not $NoMigrations)&includeUiState=$($IncludeUiState.IsPresent)&includeSecrets=$($IncludeSecrets.IsPresent)&failOnDatabaseError=$(-not $WarnOnDbError)&timestamp=$(-not $NoTimestamp)"
$ts = [DateTime]::UtcNow.ToString("yyyyMMdd-HHmmss")

foreach ($dsId in $Datasheet) {
    $tmp = [System.IO.Path]::GetTempFileName()
    try {
        $resp = Invoke-WebRequest -Method Get -Uri "$baseUrl/api/v1/datasheets/$dsId/backup?$query" -Headers $headers -OutFile $tmp -PassThru -TimeoutSec $TimeoutSec -UseBasicParsing
        $resolvedId = if ($resp.Headers["X-Datasheet-Id"]) { [string]$resp.Headers["X-Datasheet-Id"] } else { $dsId }
        $hdrSha = if ($resp.Headers["X-Backup-Sha256"]) { ([string]$resp.Headers["X-Backup-Sha256"]).Trim().ToLowerInvariant() } else { "" }

        $finalFile = if ($Output) {
            $Output
        } elseif (-not $NoTimestamp) {
            Join-Path $OutputDir "$resolvedId-$ts.dsbackup.zip"
        } else {
            Join-Path $OutputDir "$resolvedId.dsbackup.zip"
        }

        $actualSha = Get-FileSha256 $tmp
        if (-not $NoChecksum -and $hdrSha -and $hdrSha -ne $actualSha) {
            throw "SHA-256 mismatch for '$resolvedId': header=$hdrSha, local=$actualSha"
        }
        Move-Item -Force -LiteralPath $tmp -Destination $finalFile
        if (-not $NoChecksum) {
            "$actualSha  $(Split-Path -Leaf $finalFile)" | Set-Content -Path ($finalFile + ".sha256") -Encoding Ascii
        }
        $size = (Get-Item -LiteralPath $finalFile).Length
        Write-Log "Backed up '$resolvedId' -> $finalFile ($size bytes, sha256=$actualSha)"

        if ($Verify) {
            $inspHeaders = $headers.Clone()
            $inspHeaders["Content-Type"] = "application/zip"
            $insp = Invoke-RestMethod -Method Post -Uri "$baseUrl/api/v1/datasheets/backup/inspect?verify=true" -Headers $inspHeaders -InFile $finalFile -TimeoutSec $TimeoutSec
            if (-not $insp.valid) {
                throw "Backup verification failed for '$finalFile'."
            }
            Write-Log "Verified integrity of $finalFile"
        }
        if (-not $Output) {
            Prune-OldBackups -DsId $resolvedId -Dir $OutputDir -Keep $Retain
        }
    } finally {
        if (Test-Path -LiteralPath $tmp) {
            Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
        }
    }
}
