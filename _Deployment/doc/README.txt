The Datasheet -- Distributed, database-agnostic, editable grid and polyglot logic platform.

*** GETTING STARTED ***

1. Download or extract the package for your platform:

   Datasheet-<version>.dmg             macOS application disk image
   Datasheet-<version>.linux.tar.gz    Linux archive
   Datasheet-<version>.windows.zip     Windows archive

2. Launch the application:

   - On macOS: drag Datasheet.app to Applications and open it.
   - On Linux: extract the archive and run ./Datasheet
   - On Windows: extract the archive and run Datasheet.exe

   Starting Datasheet launches the Cell Engine HTTP server and opens the
   Grid UI in your default web browser (http://localhost:8080 by default).
   User workspaces are persisted under ~/.datasheet-data unless overridden
   with --data-dir or DATASHEET_DATA_DIR.

3. Command-line flags supported by the launcher and server scripts:

   --data-dir <path>    Use a specific workspace data directory
   --seed-dir <path>    Seed initial datasheet data on first launch
   --host <addr>        HTTP bind address (default: 0.0.0.0)
   --port <port>        HTTP listen port (default: 8080)
   --cell-id <id>       Cell identifier (default: local-cell)
   --noopen             Start headless without opening a browser
   --daemon             Keep the backend running after the frontend closes
   --mcp-stdio          Run as a local MCP JSON-RPC 2.0 server over stdio
   --help               Display CLI options

*** USING THE STAND-ALONE DATASHEET SERVER ***

For headless server deployments or MCP stdio integrations, use the scripts in
the StandAloneServer archive:

   Datasheet.sh / Datasheet.cmd             Launch engine + open browser
   DatasheetServer.sh / DatasheetServer.cmd Headless daemon server (--noopen --daemon)
   DatasheetMcp.sh / DatasheetMcp.cmd       MCP stdio server (--mcp-stdio)

Drop additional JDBC driver JARs into the lib/ directory to make them
available on the Cell Engine classpath automatically.
