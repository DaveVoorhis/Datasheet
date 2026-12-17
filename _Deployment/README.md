# _Deployment

This directory contains documentation and packaging scripts 
for building standalone, launchable `CellEngineMain` Datasheet applications and
standalone applications built as datasheets.

## Scripts

- `buildProduct.sh`: Builds the shaded engine JAR, generates stripped custom JREs
  via `MakeJRE` (`jlink`), compiles/bundles native launchers, and packages:
  - Launchable desktop applications (`.dmg` / `.app` on macOS, `.linux.tar.gz` on Linux, `.windows.zip` on Windows)
  - Standalone server/CLI/MCP archives in `product/StandAloneServer/`
- `clearProduct.sh`: Deletes previously generated packages in `product/`.
- `updateVersion.sh <new-version>`: Validates strict SemVer 2.0.0 syntax and updates the Maven project version across all modules (propagating into Engine & SDK runtime/UI version metadata).

## Building Default Datasheet Packages

```bash
cd _Deployment
./buildProduct.sh
```

By default, `buildProduct.sh` builds packages for every platform JDK found under
`~/Documents/OpenJDKs/{linux,osx,windows}`, automatically falling back to the host
JDK for the current OS so it works out of the box without extra JDK downloads.

## Deploying a Standalone Application Built as a Datasheet

To package an exported `.dsapp.zip` application bundle as a native launchable form-only
desktop application and standalone server archive (metadata like `--app-name`, `--version`,
`--app-id`, and bundled icons `icon.png`/`icon.ico` -> macOS `.icns` / Windows `.ico` are
picked up automatically from the archive unless overridden on the command line):

```bash
curl -fL "http://127.0.0.1:8080/api/v1/applications/operations-portal/package/bundle" \
  -o /tmp/operations-portal.dsapp.zip

./buildProduct.sh \
  --app-bundle /tmp/operations-portal.dsapp.zip \
  --no-dmg
```

You can also package a custom datasheet directory directly (`manifest.json`, `.datasheet-data`,
or extracted application bundle directory containing `application.json`) and optionally lock it
to form-only standalone mode with `--app-id`:

```bash
./buildProduct.sh \
  --app-name "InventoryApp" \
  --version "1.0.0" \
  --seed-dir "/path/to/my-datasheet" \
  --app-id "operations-portal" \
  --no-dmg
```

On first launch, the packaged application copies the bundled `lib/seed-data` into a
writable user workspace (`~/.datasheet-apps/<AppName>` unless `--data-dir` or
`DATASHEET_DATA_DIR` is specified), disables demo bootstrapping, and opens the Web UI
in the user's default web browser (or opens directly at `/` into the form-only player
when `--app-id` / `--app-bundle` is configured).
