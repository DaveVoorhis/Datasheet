The Datasheet -- Distributed, database-agnostic data workbench and multi-language programming platform.

*** GETTING STARTED ***

1. Download or extract the package for your platform:

   Datasheet-<version>-macos-aarch64.dmg        macOS Apple Silicon disk image
   Datasheet-<version>-macos-x64.dmg            macOS Intel disk image
   Datasheet-<version>-linux-x64.tar.gz         Linux x86_64 archive
   Datasheet-<version>-linux-aarch64.tar.gz     Linux ARM64 archive
   Datasheet-<version>-windows-x64.zip          Windows x86_64 archive
   Datasheet-<version>-windows-aarch64.zip      Windows ARM64 archive
   Datasheet-<version>-linux-musl-*.tar.gz      Optional Alpine/musl Linux archive

2. Launch the application:

   - On macOS: drag Datasheet.app to Applications and open it.
   - On Linux: extract the archive and run ./Datasheet
   - On Windows: extract the archive and run Datasheet.exe

   Starting Datasheet launches the Site Engine HTTP server and opens the
   Grid UI in your default web browser (http://localhost:8080 by default).
   User workspaces are persisted under ~/.datasheet-data unless overridden
   with --data-dir or DATASHEET_DATA_DIR.

   On first launch with an empty data directory, The Datasheet seeds an
   instructional demo datasheet (a sample inventory, finance, and
   fulfillment workspace) to demonstrate what the platform can do and help
   users learn how to use it. The Datasheet is a general-purpose platform,
   not an inventory or finance product; create a blank Datasheet in the
   sidebar for your own domain or pass --no-bootstrap to start empty.

3. Command-line flags supported by the launcher and server scripts:

   Core & Standalone:
   --data-dir <path>                 Use a specific workspace data directory
   --seed-dir <path>                 Seed initial datasheet/app data on first launch
   --app, --standalone-app <id>      Run in form-only standalone app mode at /
   --datasheet, --standalone-datasheet <id>
                                     Target datasheet for standalone app or --deploy-app
   --deploy-app <path>               Deploy a .dsapp.zip bundle on startup
   --host <addr>                     HTTP bind address (default: 127.0.0.1; use 0.0.0.0 for remote access)
   --port <port>                     HTTP listen port (default: 8080)
   --site-id <id>                    Site identifier (default: local-site; alias: --cell-id)
   --cors-origins <list>             Comma-separated allowed CORS and MCP HTTP origins
   --bootstrap / --no-bootstrap      Enable or disable seeding the demo workspace when empty
   --noopen / --open                 Disable or force opening the default web browser
   --no-splash                       Disable native splash screen and early startup page
   --daemon / --no-daemon            Keep backend running after frontend closes
   --mcp-stdio                       Run as a local MCP JSON-RPC 2.0 server over stdio
   --version, -V                     Print Engine and SDK versions and exit
   --help, -h                        Display full CLI options

   IAM Storage & Migration:
   --iam-db-url <jdbcUrl>            External IAM database JDBC URL (default: <dataDir>/iam.db)
   --iam-db-user <user>              IAM database username
   --iam-db-password <pass>          IAM database password
   --iam-db-driver <class>           IAM database JDBC driver class
   --bootstrap-admin <id>            Bootstrap site-admin email or provider:sub
   --public-base-url <url>           External base URL for OAuth/OIDC callbacks
   --migrate-iam-db                  Migrate current IAM DB into --iam-target-url and exit
   --iam-target-url <url>            Target JDBC URL for --migrate-iam-db
   --iam-target-user <user>          Target JDBC username for --migrate-iam-db
   --iam-target-password <pass>      Target JDBC password for --migrate-iam-db
   --iam-target-driver <class>       Target JDBC driver class for --migrate-iam-db
   --iam-include-sessions            Copy active iam_sessions rows during --migrate-iam-db
   --iam-replace                     Overwrite a non-empty target IAM DB during --migrate-iam-db

   Offline Backup, Inspect & Restore:
   --backup-datasheet <id>           Create a .dsbackup.zip for <id> (or 'active') and exit
   --backup-all-datasheets           Back up all datasheets into --backup-output dir
   --backup-output <path>            Output file or directory for offline backups
   --backup-include-secrets          Include unredacted credentials in backup
   --backup-no-databases             Exclude SQL databases from backup
   --backup-no-external-dbs          Exclude external non-SQLite/managed-H2 JDBC snapshots
   --backup-no-external-files        Exclude external file datasources from backup
   --backup-include-ui-state         Include per-user ui-state.json in backup
   --backup-no-timestamp             Omit UTC timestamp from generated backup filename(s)
   --inspect-backup <zip>            Inspect and verify SHA-256 checksums of a .dsbackup.zip
   --restore-datasheet <zip>         Restore a .dsbackup.zip offline into --data-dir
   --target-datasheet-id <id>        Override destination datasheet ID on restore
   --external-db-strategy <s>        CONVERT_TO_SQLITE (default), RESTORE_TO_TARGET, or SKIP_DATA
   --restore-overwrite               Overwrite existing datasheet ID on restore
   --restore-activate                Mark restored datasheet as default in default.txt
   --restore-no-databases            Skip database restoration on restore
   --restore-no-verify               Skip SHA-256 checks on inspect/restore

*** USING THE STAND-ALONE DATASHEET SERVER ***

For headless server deployments or MCP stdio integrations, use the scripts in
the StandAloneServer archive:

   Datasheet.sh / Datasheet.cmd             Launch engine + open browser
   DatasheetServer.sh / DatasheetServer.cmd Headless daemon server (--noopen --daemon)
   DatasheetMcp.sh / DatasheetMcp.cmd       MCP stdio server (--mcp-stdio)
   scripts/datasheet-backup.{sh,ps1}        Online/offline backup & retention scripts
   scripts/datasheet-restore.{sh,ps1}       Checksum inspection & restore scripts
   scripts/datasheet-migrate.{sh,ps1}       Site-to-Site copy & migration scripts

Drop additional JDBC driver JARs into the lib/ directory to make them
available on the Site Engine classpath automatically.

*** AUTHORSHIP ***

The Datasheet is produced by Dave Voorhis, with code and documentation
co-authored by Google Gemini.

*** LICENSING NOTES ***

The Datasheet is licensed under the Apache License, Version 2.0 and contains
no pure GPL or AGPL dependencies. Applications built with The Datasheet are
not obligated to be GPL-licensed.

- Engine JAR (lib/datasheet-*-all.jar) and embedded JVM worker JAR: bundle
  LGPL-2.1-or-later reporting libraries (jfreechart and openhtmltopdf) and
  dual-licensed components — logback (EPL-2.0 / LGPL-2.1-only, elected under
  EPL-2.0, in both engine and worker JARs), h2 (MPL-2.0 / EPL-1.0, elected
  under MPL-2.0), and jaxb-api (CDDL-1.1 / GPL-2.0 with the Classpath
  Exception, elected under CDDL-1.1, transitive via Liquibase). Full
  attributions and license texts are provided in THIRD-PARTY-NOTICES.txt,
  doc/licenses/, and META-INF/LICENSE-*.txt inside the JARs.
- Bundled JRE (jre/): OpenJDK runtime licensed under GPL-2.0 with the
  Classpath Exception; notices are preserved under jre/legal/.
- External JDBC drivers added to lib/: third-party drivers carry their own
  licenses. In particular, Oracle MySQL Connector/J (GPL-2.0 with the FOSS
  License Exception) does not cover closed-source distributions without a
  commercial license; use MariaDB Connector/J (LGPL-2.1, kept as a separate
  JAR in lib/) or a commercial license for closed-source MySQL distributions.
