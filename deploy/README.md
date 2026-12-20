# deploy

This directory contains documentation and packaging scripts 
for building standalone, launchable `CellEngineMain` Datasheet applications and
standalone applications built as datasheets.

## Scripts

- `fetchJDKs.sh`: Downloads and SHA-256 verifies Eclipse Temurin JDK binaries (matching `<maven.compiler.release>` in `pom.xml`) from the Adoptium API into `~/Documents/OpenJDKs/<os>-<arch>/` in one command (handling JEP 493 separate `jmods` archives automatically and falling back to Azul Zulu Community JDK when Adoptium has no asset for a target, such as `windows-aarch64`).
- `buildProduct.sh`: Builds the shaded engine JAR, generates stripped custom JREs
  via `MakeJRE` (`jlink`), compiles/bundles native launchers, and packages per-target
  `<os>-<arch>` distributions:
  - Launchable desktop applications:
    - macOS: `<AppName>-<version>-macos-{aarch64,x64}.dmg` (or `.tar.gz` with `--no-dmg`)
    - Linux: `<AppName>-<version>-linux-{x64,aarch64}.tar.gz` (and optional `linux-musl-{x64,aarch64}`)
    - Windows: `<AppName>-<version>-windows-{x64,aarch64}.zip`
  - Standalone server/CLI/MCP archives in `product/StandAloneServer/`:
    - Unix: `<AppName>-<version>-<target>-server.tar.gz`
    - Windows: `<AppName>-<version>-<target>-server.zip`
- `clearProduct.sh`: Deletes previously generated packages in `product/`.
- `updateVersion.sh <new-version>`: Validates strict SemVer 2.0.0 syntax and updates the Maven project version across all modules (propagating into Engine & SDK runtime/UI version metadata).

## Fetching JDK Targets (`fetchJDKs.sh`)

To populate `~/Documents/OpenJDKs/<os>-<arch>/` with matching JDK builds (using the release configured in `pom.xml`) for all 6 core targets (`macos-aarch64`, `macos-x64`, `linux-x64`, `linux-aarch64`, `windows-x64`, `windows-aarch64`):

```bash
cd deploy
./fetchJDKs.sh
```

Useful options:
- `./fetchJDKs.sh --jmods-only` — Keeps only `jmods/` and `release` for non-host targets to reduce disk usage (the host target always keeps the full JDK so `javac`/`jlink` are available).
- `./fetchJDKs.sh --targets all` — Includes optional Alpine/musl targets (`linux-musl-x64`, `linux-musl-aarch64`).
- `./fetchJDKs.sh --targets host` or `--targets macos-aarch64,linux-x64` — Fetches a subset (accepts aliases such as `osx-arm64`, `win-x64`, `linux-amd64`, `alpine-x64`).
- `./fetchJDKs.sh --list` — Shows latest Adoptium release names, sizes, modes, and local status without downloading.
- `./fetchJDKs.sh --force` — Re-downloads even when local targets are already up to date.
- `./fetchJDKs.sh --openjdks-dir <path>` — Uses a custom JDK cache directory.

Subsequent runs skip targets whose installed release name, SHA-256 checksum, and mode already match.

## Building Default Datasheet Packages

```bash
cd deploy
./buildProduct.sh
```

By default (`--targets auto`), `buildProduct.sh` builds packages for every `<os>-<arch>` JDK found under `~/Documents/OpenJDKs/<os>-<arch>/`, automatically falling back to the host JDK for the running platform so it works out of the box without extra JDK downloads. Use `--targets` to select specific targets (`host`, `default`, `all`, or a comma-separated list such as `--targets macos-aarch64,linux-x64`).

Deprecated legacy folders (`~/Documents/OpenJDKs/{linux,osx,windows}`) are still recognized when their `release` file confirms the exact target OS and architecture.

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
