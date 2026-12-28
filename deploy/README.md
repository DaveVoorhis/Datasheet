# deploy

This directory contains documentation and packaging scripts 
for building standalone, launchable `Datasheet` applications and
standalone applications built as datasheets.

## Scripts

- `fetchJDKs.sh`: Downloads and SHA-256 verifies Eclipse Temurin JDK binaries (matching `<maven.compiler.release>` in `pom.xml`) from the Adoptium API into `~/Documents/OpenJDKs/<os>-<arch>/` in one command (handling JEP 493 separate `jmods` archives automatically and falling back to Azul Zulu Community JDK when Adoptium has no asset for a target, such as `windows-aarch64`).
- `buildProduct.sh`: Runs a full `mvn clean install` across all modules (`sdk`, `worker`, and `datasheet`, including the test suite; pass `--skip-tests` to skip tests or `--skip-build` to reuse an existing shaded engine JAR), generates stripped custom JREs
  via `MakeJRE` (`jlink`), compiles/bundles native launchers, and packages per-target
  `<os>-<arch>` distributions:
  - Launchable desktop applications:
    - macOS: `<AppName>-<version>-macos-{aarch64,x64}.dmg` (built via `diskutil image` with automatic `hdiutil` fallback; or `.tar.gz` with `--no-dmg`)
    - Linux: `<AppName>-<version>-linux-{x64,aarch64}.tar.gz` (and optional `linux-musl-{x64,aarch64}`)
    - Windows: `<AppName>-<version>-windows-{x64,aarch64}.zip`
  - Standalone server/CLI/MCP archives in `product/StandAloneServer/` (includes `scripts/datasheet-{backup,restore,migrate}.{sh,ps1}` and `scripts/README.md`):
    - Unix: `<AppName>-<version>-<target>-server.tar.gz`
    - Windows: `<AppName>-<version>-<target>-server.zip`
- `clearProduct.sh`: Deletes previously generated packages in `product/`.
- `updateVersion.sh <new-version>`: Validates strict SemVer 2.0.0 syntax and updates the Maven project version across all modules (propagating into Engine & SDK runtime/UI version metadata).
- `incrementVersion.sh [--dry-run]`: Reads the current `datasheet-parent` version from `pom.xml`, increments its minor version by 1 (e.g. `0.6.0` -> `0.7.0`), and invokes `updateVersion.sh`.
- `uploadRelease.sh`: Generates `product/SHA256SUMS.txt` (with flat basenames) for matching `<AppName>-<version>-*` desktop and `StandAloneServer` archives, renders `RELEASE_NOTES.md`, and creates or updates a GitHub Release via the `gh` CLI.
- `release.sh [--dry-run]`: Runs the full release workflow in sequence (`clearProduct.sh`, `buildProduct.sh`, `uploadRelease.sh`, `incrementVersion.sh`, commits the updated `pom.xml` files with `"Bump up version after release."`, and runs `git push`), stopping immediately if any step fails (pass `--dry-run` to preview the steps without executing them).
- `RELEASE_NOTES.md`: Markdown release notes template expanded by `uploadRelease.sh` (`{{APP_NAME}}`, `{{VERSION}}`, `{{TAG}}`).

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

By default, `./buildProduct.sh` runs a full `mvn clean install` (including tests) before packaging; pass `--skip-tests` or `--skip-build` for faster local iteration.

By default (`--targets auto`), `buildProduct.sh` builds packages for every `<os>-<arch>` JDK found under `~/Documents/OpenJDKs/<os>-<arch>/`, automatically falling back to the host JDK for the running platform so it works out of the box without extra JDK downloads. Use `--targets` to select specific targets (`host`, `default`, `all`, or a comma-separated list such as `--targets macos-aarch64,linux-x64`).

Deprecated legacy folders (`~/Documents/OpenJDKs/{linux,osx,windows}`) are still recognized when their `release` file confirms the exact target OS and architecture.

## Deploying a Standalone Application Built as a Datasheet

To package an exported `.dsapp.zip` application bundle as a native launchable form-only
desktop application and standalone server archive (metadata like `--app-name`, `--version`,
`--app-id`, and bundled icons `icon.png`/`icon.ico` -> macOS `.icns` / Windows `.ico` are
picked up automatically from the archive unless overridden on the command line):

```bash
curl -fL "http://127.0.0.1:8080/datasheets/default/api/v1/applications/operations-portal/package/bundle" \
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
when `--app-id` / `--app-bundle` is configured; pass `--datasheet <id>` or
`DATASHEET_STANDALONE_DATASHEET=<id>` when targeting a non-default datasheet inside a
multi-datasheet seed directory).

## Licensing and Redistribution Notes

The Datasheet and `datasheet-sdk` are licensed under **Apache-2.0** with **no pure GPL or AGPL dependencies**, so packaged applications (`lib/seed-data/`) are not obligated to be GPL-licensed. When redistributing generated packages, note the following:

- **Shaded engine & worker JARs (`datasheet-<version>-all.jar`, `datasheet-worker-<version>-all.jar`):** `maven-shade-plugin` currently merges the **LGPL-2.1-or-later** reporting libraries (`org.jfree:jfreechart` and `io.github.openhtmltopdf:openhtmltopdf-*`) into `datasheet-<version>-all.jar`, along with dual-licensed components: **`logback`** (`ch.qos.logback:logback-*`, EPL-2.0 / LGPL-2.1-only — elected under **EPL-2.0**, in both the engine and JVM worker JARs), **`h2`** (`com.h2database:h2`, MPL-2.0 / EPL-1.0 — elected under **MPL-2.0**), and **`jaxb-api`** (`javax.xml.bind:jaxb-api`, transitive via Liquibase, CDDL-1.1 / GPL-2.0 w/ CPE — elected under **CDDL-1.1**). This does not impose GPL or LGPL on packaged datasheet applications, but redistributors of standalone or proprietary packages should satisfy **LGPL 2.1 §6 / LGPL 3 §4(d)**: preserve `THIRD-PARTY-NOTICES.txt`, `doc/licenses/`, and `META-INF/LICENSE-*.txt` notices (bundled automatically in every package and shaded JAR) and ensure recipients can replace or relink those LGPL libraries (for example, via the Apache-2.0 engine source/build or by excluding them from shading and placing them as separate JARs in `lib/`, since generated `.ini` and server scripts already launch with `-cp "lib/*"`).
- **Bundled custom JREs and native launchers:** `jlink` runtimes built from Eclipse Temurin or Azul Zulu Community are licensed under **GPL-2.0 with the Classpath Exception** (retain `jre/legal/` notices; does not impose GPL on packaged apps). Windows launchers cross-compiled with `Makefile.mingw` statically link GCC's runtime under **GPL-3.0 with the GCC Runtime Library Exception 3.1**, which likewise does not impose GPL on the packaged application.
- **External JDBC drivers added to `lib/`:** Only SQLite and H2 are bundled. Third-party JDBC drivers carry their own licenses — notably, **Oracle's MySQL Connector/J** (`mysql-connector-j`) is licensed under **GPL-2.0 with the FOSS License Exception**, which does **not** cover closed-source distributions without a commercial license. For closed-source distributions connecting to MySQL, use **MariaDB Connector/J** (LGPL-2.1, kept as a separate JAR in `lib/`) or a commercial MySQL driver license.

## Publishing a Release to GitHub

Prerequisite: install the [GitHub CLI](https://cli.github.com/) (`gh`) and sign in with `gh auth login`.

### Automated Release

To run the full release workflow in order (`clearProduct.sh`, `buildProduct.sh`, `uploadRelease.sh`, `incrementVersion.sh`, committing the updated `pom.xml` files with `"Bump up version after release."`, and pushing to the remote repository), stopping immediately if any step fails:

```bash
cd deploy
./release.sh --dry-run          # preview the release steps without executing them
./release.sh                    # clear, build, upload GitHub release, bump minor version, commit & push pom.xml files
```

### Manual Steps (Drafts & Custom Options)

```bash
cd deploy
./updateVersion.sh 0.4.0        # bump pom.xml version across all modules (avoid -SNAPSHOT)
./buildProduct.sh               # run full mvn clean install and build desktop + StandAloneServer archives into deploy/product/
./uploadRelease.sh --dry-run    # generate SHA256SUMS.txt and preview notes + gh commands
./uploadRelease.sh --draft      # upload all matching archives + SHA256SUMS.txt as a draft release
```

`uploadRelease.sh` reads the version from `pom.xml` by default (tag `v<version>`), rejects `-SNAPSHOT` versions unless `--allow-snapshot` is passed, auto-marks SemVer pre-releases (versions containing `-`) as GitHub pre-releases, and writes flat-basename checksums to `deploy/product/SHA256SUMS.txt`. Pass `--clobber` to replace assets and update notes on an existing release, or run `./uploadRelease.sh --help` for all options.
