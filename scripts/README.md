# Datasheet Backup, Restore & Migration Scripts

These scripts automate full **Datasheet** backups (including SQLite databases via online `VACUUM INTO`, managed embedded H2 `.mv.db` snapshots via `BACKUP TO`, external JDBC database snapshots, local and external file datasources, Views, Updates, Forms, Reports, Applications, Lookups, Custom Types, Endpoints, Hooks, Exposed Resources, Peers, migrations, and the `code/` Git repository), integrity-checked restores, and Cell-to-Cell copy or migration.

> **Scope note:** `.dsbackup.zip` archives are **per-datasheet**. Cell-level IAM storage (`iam.db` or your external IAM database) is **not** included — back up and migrate IAM separately using `/api/v1/iam/export`, `/api/v1/iam/import`, or `--migrate-iam-db`.

> **Environment knobs:** Set `DATASHEET_MAX_BACKUP_BYTES` on the server (default `2147483648` / 2 GiB) to adjust upload and uncompressed archive limits. For `--offline` runs from a source checkout or custom install, set `DATASHEET_JAR` to point at `datasheet-<version>-all.jar`.

| Script | Purpose |
| --- | --- |
| `datasheet-backup.sh` / `.ps1` | Back up one, several, or `--all` datasheets (online via API or `--offline` against `--data-dir`), verify SHA-256 checksums, write `.sha256` sidecars, and prune older archives with `--retain <N>`. |
| `datasheet-restore.sh` / `.ps1` | Inspect/verify (`--inspect-only`) or restore a `.dsbackup.zip` archive online or `--offline`. |
| `datasheet-migrate.sh` / `.ps1` | Copy (`--mode copy`) or migrate (`--mode migrate`) one or `--all` datasheets between two Cells (direct server-to-server push or firewall-safe `--relay`). |

## Quick Examples

```bash
# Online backup of all datasheets, keeping newest 14 per datasheet and verifying checksums
./scripts/datasheet-backup.sh \
  --url https://datasheet.example.com \
  --token-file /etc/datasheet/backup.token \
  --all \
  --output-dir /var/backups/datasheet \
  --verify \
  --retain 14

# Offline backup (when the server is stopped)
./scripts/datasheet-backup.sh \
  --offline \
  --data-dir /var/lib/datasheet \
  --all \
  --output-dir /var/backups/datasheet \
  --verify \
  --retain 14

# Inspect and verify a backup archive before restoring
./scripts/datasheet-restore.sh /var/backups/datasheet/default-20261222-020000.dsbackup.zip --inspect-only

# Restore into a new datasheet ID and mark it as the Cell default
./scripts/datasheet-restore.sh /var/backups/datasheet/default-20261222-020000.dsbackup.zip \
  --url http://127.0.0.1:8080 \
  --target-id default-restored \
  --activate

# Copy a datasheet from staging to production (relay mode works across firewalls)
./scripts/datasheet-migrate.sh \
  --source-url https://staging.example.com --source-token-file ~/.ds-staging.tok \
  --target-url https://prod.example.com    --target-token-file ~/.ds-prod.tok \
  --datasheet ops-workspace \
  --mode copy \
  --relay
```

> **Note:** Backups redact passwords and API tokens as `***` by default. Pass `--include-secrets` only when storing archives in an encrypted location.

## Automated / Scheduled Backups

### Linux `cron` (nightly at 02:15 UTC)

```cron
15 2 * * * /opt/datasheet/scripts/datasheet-backup.sh --url http://127.0.0.1:8080 --token-file /etc/datasheet/backup.token --all --output-dir /var/backups/datasheet --verify --retain 30 --quiet
```

### Linux `systemd` timer

`/etc/systemd/system/datasheet-backup.service`:

```ini
[Unit]
Description=Datasheet automated backup

[Service]
Type=oneshot
User=datasheet
ExecStart=/opt/datasheet/scripts/datasheet-backup.sh --url http://127.0.0.1:8080 --token-file /etc/datasheet/backup.token --all --output-dir /var/backups/datasheet --verify --retain 30
```

`/etc/systemd/system/datasheet-backup.timer`:

```ini
[Unit]
Description=Daily Datasheet backup

[Timer]
OnCalendar=*-*-* 02:15:00 UTC
Persistent=true

[Install]
WantedBy=timers.target
```

Enable with `sudo systemctl enable --now datasheet-backup.timer`.

### macOS `launchd`

Save to `~/Library/LaunchAgents/org.reldb.datasheet.backup.plist` and load with `launchctl load`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>org.reldb.datasheet.backup</string>
  <key>ProgramArguments</key>
  <array>
    <string>/opt/datasheet/scripts/datasheet-backup.sh</string>
    <string>--url</string><string>http://127.0.0.1:8080</string>
    <string>--all</string>
    <string>--output-dir</string><string>/Users/Shared/datasheet-backups</string>
    <string>--verify</string>
    <string>--retain</string><string>14</string>
  </array>
  <key>StartCalendarInterval</key>
  <dict><key>Hour</key><integer>2</integer><key>Minute</key><integer>15</integer></dict>
</dict>
</plist>
```

### Windows Task Scheduler (PowerShell)

```powershell
$action = New-ScheduledTaskAction -Execute "powershell.exe" `
  -Argument '-NoProfile -ExecutionPolicy Bypass -File "C:\Datasheet\scripts\datasheet-backup.ps1" -Url "http://127.0.0.1:8080" -TokenFile "C:\Datasheet\backup.token" -All -OutputDir "C:\DatasheetBackups" -Verify -Retain 30'
$trigger = New-ScheduledTaskTrigger -Daily -At 2:15am
Register-ScheduledTask -TaskName "DatasheetBackup" -Action $action -Trigger $trigger -RunLevel Highest
```
