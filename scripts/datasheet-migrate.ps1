<#
.SYNOPSIS
Copies or migrates one or all Datasheets from one Site to another (direct or -Relay).
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$SourceUrl,
    [Parameter(Mandatory = $true)]
    [string]$TargetUrl,
    [string]$SourceToken = $env:DATASHEET_SOURCE_TOKEN,
    [string]$SourceTokenFile = "",
    [string]$TargetToken = $env:DATASHEET_TARGET_TOKEN,
    [string]$TargetTokenFile = "",
    [string]$Datasheet = "active",
    [switch]$All,
    [string]$TargetId = "",
    [ValidateSet("COPY", "MIGRATE")]
    [string]$Mode = "COPY",
    [switch]$Relay,
    [switch]$Overwrite,
    [switch]$Activate,
    [switch]$IncludeSecrets,
    [switch]$NoDatabases,
    [switch]$NoExternalDbs,
    [string]$ExternalDbStrategy = "CONVERT_TO_SQLITE",
    [Alias("NoRewriteCellRefs")] [switch]$NoRewriteSiteRefs,
    [switch]$DryRun,
    [int]$TimeoutSec = 600
)

$ErrorActionPreference = "Stop"

if ($SourceTokenFile) { $SourceToken = (Get-Content -Raw -Path $SourceTokenFile).Trim() }
if ($TargetTokenFile) { $TargetToken = (Get-Content -Raw -Path $TargetTokenFile).Trim() }

$src = $SourceUrl.TrimEnd("/")
$tgt = $TargetUrl.TrimEnd("/")
$srcHeaders = @{}
$tgtHeaders = @{}
if ($SourceToken) { $srcHeaders["Authorization"] = "Bearer $SourceToken" }
if ($TargetToken) { $tgtHeaders["Authorization"] = "Bearer $TargetToken" }

if ($All -and $TargetId) { throw "-TargetId cannot be combined with -All." }

$ids = if ($All) {
    $list = Invoke-RestMethod -Method Get -Uri "$src/api/v1/datasheets" -Headers $srcHeaders -TimeoutSec $TimeoutSec
    @($list.datasheets | ForEach-Object { $_.id })
} else {
    @($Datasheet)
}

foreach ($id in $ids) {
    $destId = if ($TargetId) { $TargetId } else { $id }
    if ($DryRun) {
        Write-Host "[dry-run] $Mode $(if ($Relay) { '(relay)' } else { '(direct)' }) ${src}:$id -> ${tgt}:$destId"
        continue
    }

    if ($Relay) {
        $tmp = [System.IO.Path]::GetTempFileName()
        try {
            $query = "includeDatabases=$(-not $NoDatabases)&includeExternalDatabases=$(-not $NoExternalDbs)&includeSecrets=$($IncludeSecrets.IsPresent)"
            $dl = Invoke-WebRequest -Method Get -Uri "$src/api/v1/datasheets/$id/backup?$query" -Headers $srcHeaders -OutFile $tmp -PassThru -TimeoutSec $TimeoutSec -UseBasicParsing
            $resolvedId = if ($dl.Headers["X-Datasheet-Id"]) { [string]$dl.Headers["X-Datasheet-Id"] } else { $id }
            $hdrSha = if ($dl.Headers["X-Backup-Sha256"]) { ([string]$dl.Headers["X-Backup-Sha256"]).Trim().ToLowerInvariant() } else { "" }
            $actualSha = (Get-FileHash -Path $tmp -Algorithm SHA256).Hash.ToLowerInvariant()
            if ($hdrSha -and $hdrSha -ne $actualSha) {
                throw "Relay SHA-256 mismatch for '$resolvedId': expected=$hdrSha, actual=$actualSha"
            }

            $opts = @{
                targetDatasheetId = $(if ($TargetId) { $TargetId } else { $resolvedId })
                overwrite = $Overwrite.IsPresent
                activate = $Activate.IsPresent
                restoreDatabases = (-not $NoDatabases)
                externalDbStrategy = $ExternalDbStrategy
                preserveExistingSecrets = $true
                restoreUiState = $false
                rewriteSiteReferences = (-not $NoRewriteSiteRefs)
                verifyChecksums = $true
            } | ConvertTo-Json -Compress
            $upHeaders = $tgtHeaders.Clone()
            $upHeaders["Content-Type"] = "application/zip"
            $upHeaders["X-Backup-Sha256"] = $actualSha
            $upHeaders["X-Datasheet-Restore-Options"] = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($opts))
            $res = Invoke-RestMethod -Method Post -Uri "$tgt/api/v1/datasheets/restore" -Headers $upHeaders -InFile $tmp -TimeoutSec $TimeoutSec
            if ($Mode -eq "MIGRATE") {
                try {
                    Invoke-RestMethod -Method Delete -Uri "$src/api/v1/datasheets/$resolvedId" -Headers $srcHeaders -TimeoutSec $TimeoutSec | Out-Null
                } catch {
                    Write-Warning "Migrated '$resolvedId', but deleting source failed: $_"
                }
            }
            $res | ConvertTo-Json -Depth 10
        } finally {
            if (Test-Path -LiteralPath $tmp) {
                Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
            }
        }
        continue
    }

    $payload = @{
        targetSiteUrl = $tgt
        bearerToken = $(if ($TargetToken) { $TargetToken } else { $null })
        targetDatasheetId = $(if ($TargetId) { $TargetId } else { $null })
        mode = $Mode
        deleteSource = ($Mode -eq "MIGRATE")
        overwrite = $Overwrite.IsPresent
        activate = $Activate.IsPresent
        includeSecrets = $IncludeSecrets.IsPresent
        includeDatabases = (-not $NoDatabases)
        includeExternalDatabases = (-not $NoExternalDbs)
        externalDbStrategy = $ExternalDbStrategy
        rewriteSiteReferences = (-not $NoRewriteSiteRefs)
    } | ConvertTo-Json -Depth 6
    $postHeaders = $srcHeaders.Clone()
    $postHeaders["Content-Type"] = "application/json"
    $res = Invoke-RestMethod -Method Post -Uri "$src/api/v1/datasheets/$id/transfer" -Headers $postHeaders -Body $payload -TimeoutSec $TimeoutSec
    $res | ConvertTo-Json -Depth 10
}
