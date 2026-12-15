#!/bin/bash

# Constructs distributable Datasheet (or standalone datasheet-based) application packages.
#
# Output archives are written to $PROD_DIR (default: _Deployment/product).
# Run `./buildProduct.sh --help` for options, including packaging custom standalone
# applications built as datasheets (`--app-name`, `--seed-dir`, `--icon-icns`, etc.).

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$SCRIPT_DIR"

pushd () {
    command pushd "$@" > /dev/null
}

popd () {
    command popd "$@" > /dev/null
}

read_pom_version() {
    awk '
        /<artifactId>datasheet-parent<\/artifactId>/ { found=1; next }
        found && /<version>/ {
            gsub(/.*<version>|<\/version>.*/, "")
            gsub(/^[ \t]+|[ \t]+$/, "")
            print
            exit
        }
    ' "$REPO_ROOT/pom.xml"
}

POM_VERSION="$(read_pom_version)"

APP_NAME="${APP_NAME:-Datasheet}"
APP_VERSION="${APP_VERSION:-$POM_VERSION}"
BUNDLE_ID="${BUNDLE_ID:-}"
SEED_DIR="${SEED_DIR:-}"
ICON_ICNS="${ICON_ICNS:-}"
ICON_ICO="${ICON_ICO:-}"
JVM_OPTS="${JVM_OPTS:-}"
APP_ARGS="${APP_ARGS:-}"
PROD_DIR="${PROD_DIR:-$SCRIPT_DIR/product}"
JRE_DIR="${JRE_DIR:-$HOME/Documents/OpenJDKs}"
JAVA_VERSION="${JAVA_VERSION:-}"
SKIP_BUILD="${SKIP_BUILD:-false}"
WITH_TESTS="${WITH_TESTS:-false}"
NO_DMG="${NO_DMG:-false}"

usage() {
    cat <<EOF
Usage: $(basename "$0") [options]

Options:
  --app-name <name>       Application display and executable name (default: Datasheet)
  --version <ver>         Package version string (default: $POM_VERSION from pom.xml)
  --bundle-id <id>        macOS CFBundleIdentifier (default: org.reldb.datasheet[.app])
  --seed-dir <path>       Datasheet directory (manifest.json) or .datasheet-data dir to bundle
  --icon-icns <path>      Custom macOS .icns icon file
  --icon-ico <path>       Custom Windows .ico icon file
  --jvm-opts <opts>       Additional JVM options to include in .ini files
  --app-args <args>       Additional CellEngineMain CLI arguments
  --product-dir <path>    Output directory (default: _Deployment/product)
  --openjdks-dir <path>   Directory with linux/, osx/, windows/ JDKs for cross-platform jlink
  --java-version <dir>    Specific JDK folder name inside OpenJDKs (optional)
  --skip-build            Skip Maven build step (reuse existing shaded engine JAR)
  --with-tests            Run full Maven test suite during build (default skips tests)
  --no-dmg                Produce .macos.tar.gz instead of .dmg on macOS
  -h, --help              Show this help message
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --app-name) APP_NAME="$2"; shift 2 ;;
        --version) APP_VERSION="$2"; shift 2 ;;
        --bundle-id) BUNDLE_ID="$2"; shift 2 ;;
        --seed-dir) SEED_DIR="$2"; shift 2 ;;
        --icon-icns) ICON_ICNS="$2"; shift 2 ;;
        --icon-ico) ICON_ICO="$2"; shift 2 ;;
        --jvm-opts) JVM_OPTS="$2"; shift 2 ;;
        --app-args) APP_ARGS="$2"; shift 2 ;;
        --product-dir) PROD_DIR="$2"; shift 2 ;;
        --openjdks-dir) JRE_DIR="$2"; shift 2 ;;
        --java-version) JAVA_VERSION="$2"; shift 2 ;;
        --skip-build) SKIP_BUILD="true"; shift ;;
        --with-tests) WITH_TESTS="true"; shift ;;
        --no-dmg) NO_DMG="true"; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

SAFE_APP_SLUG="$(printf '%s' "$APP_NAME" | tr ' ' '-' | tr -cd 'A-Za-z0-9._-')"
[ -n "$SAFE_APP_SLUG" ] || SAFE_APP_SLUG="Datasheet"

if [ -z "$BUNDLE_ID" ]; then
    LOWER_SLUG="$(printf '%s' "$SAFE_APP_SLUG" | tr '[:upper:]' '[:lower:]')"
    if [ "$LOWER_SLUG" = "datasheet" ]; then
        BUNDLE_ID="org.reldb.datasheet"
    else
        BUNDLE_ID="org.reldb.datasheet.${LOWER_SLUG}"
    fi
fi

# Resolve SEED_DIR to an absolute path if supplied
if [ -n "$SEED_DIR" ]; then
    if [ ! -d "$SEED_DIR" ]; then
        echo "Error: --seed-dir does not exist or is not a directory: $SEED_DIR" >&2
        exit 1
    fi
    SEED_DIR="$(cd "$SEED_DIR" && pwd)"
fi

# Locate host JDK (prefer Java 21 if available, else JAVA_HOME, else javac on PATH)
detect_host_jdk() {
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ] && [ -x "$JAVA_HOME/bin/jlink" ]; then
        echo "$JAVA_HOME"
        return
    fi
    if [ -x /usr/libexec/java_home ]; then
        local j21
        j21=$(/usr/libexec/java_home -v 21 2>/dev/null || true)
        if [ -n "$j21" ] && [ -x "$j21/bin/javac" ] && [ -x "$j21/bin/jlink" ]; then
            echo "$j21"
            return
        fi
        local jany
        jany=$(/usr/libexec/java_home 2>/dev/null || true)
        if [ -n "$jany" ] && [ -x "$jany/bin/javac" ] && [ -x "$jany/bin/jlink" ]; then
            echo "$jany"
            return
        fi
    fi
    if command -v javac >/dev/null 2>&1; then
        local jc
        jc="$(command -v javac)"
        jc="$(cd "$(dirname "$jc")/.." && pwd)"
        if [ -x "$jc/bin/jlink" ]; then
            echo "$jc"
            return
        fi
    fi
    echo ""
}

HOST_JDK="$(detect_host_jdk)"
if [ -z "$HOST_JDK" ]; then
    echo "Error: No JDK with javac and jlink found. Set JAVA_HOME." >&2
    exit 1
fi
JAVAC="$HOST_JDK/bin/javac"
JLINK="$HOST_JDK/bin/jlink"
HOST_OS="$(uname -s)"

find_jmods_dir() {
    local platform_dir="$1"
    local base="$JRE_DIR/$platform_dir"
    if [ -d "$base" ]; then
        if [ -n "$JAVA_VERSION" ]; then
            for candidate in \
                "$base/$JAVA_VERSION/jmods" \
                "$base/$JAVA_VERSION.jdk/Contents/Home/jmods" \
                "$base/$JAVA_VERSION/Contents/Home/jmods"; do
                if [ -d "$candidate" ]; then
                    echo "$candidate"
                    return
                fi
            done
        else
            local found
            found=$(find "$base" -maxdepth 4 -type d -name "jmods" 2>/dev/null | sort | head -n 1 || true)
            if [ -n "$found" ]; then
                echo "$found"
                return
            fi
        fi
    fi
    echo ""
}

MODS_MACOS="$(find_jmods_dir osx)"
MODS_LINUX="$(find_jmods_dir linux)"
MODS_WINDOWS="$(find_jmods_dir windows)"

if [ -z "$MODS_MACOS" ] && [ "$HOST_OS" = "Darwin" ] && [ -d "$HOST_JDK/jmods" ]; then
    MODS_MACOS="$HOST_JDK/jmods"
fi
if [ -z "$MODS_LINUX" ] && [ "$HOST_OS" = "Linux" ] && [ -d "$HOST_JDK/jmods" ]; then
    MODS_LINUX="$HOST_JDK/jmods"
fi

echo "Building $APP_NAME version $APP_VERSION (engine POM $POM_VERSION)"
echo "Using host JDK: $HOST_JDK"

# Clear previous product artifacts
mkdir -p "$PROD_DIR"
"$SCRIPT_DIR/clearProduct.sh" "$PROD_DIR"
find "$SCRIPT_DIR" -name .DS_Store -delete 2>/dev/null || true

# Maven build
if [ "$SKIP_BUILD" != "true" ]; then
    pushd "$REPO_ROOT"
    if [ "$WITH_TESTS" = "true" ]; then
        mvn clean install
    else
        mvn -pl engine -am clean package -DskipTests
    fi
    popd
fi

ENGINE_JAR="$REPO_ROOT/engine/target/datasheet-engine-${POM_VERSION}-all.jar"
if [ ! -f "$ENGINE_JAR" ]; then
    echo "Error: Engine shaded JAR not found at $ENGINE_JAR" >&2
    exit 1
fi
ENGINE_JAR_NAME="$(basename "$ENGINE_JAR")"

# Build JREs with jlink
pushd MakeJRE
MODULES="makejre.datasheet"
JLINK_OPTIONS="--strip-debug --compress=zip-6 --no-header-files --no-man-pages"
echo "Obtaining JREs..."
rm -rf out Linux Windows MacOS
"$JAVAC" -d out src/module-info.java
"$JAVAC" -d out --module-path out src/org/reldb/datasheet/makejre/*.java

build_jre() {
    local label="$1"
    local mods="$2"
    local out_dir="$3"
    if [ -z "$mods" ] || [ ! -d "$mods" ]; then
        echo "  Skipping $label JRE (no JDK jmods found)."
        return 1
    fi
    echo "  Building JRE for $label from $mods..."
    mkdir -p "$out_dir"
    "$JLINK" --module-path "$mods:out" --add-modules "$MODULES" $JLINK_OPTIONS --output "$out_dir/jre"
    return 0
}

HAVE_LINUX_JRE=false
HAVE_MACOS_JRE=false
HAVE_WINDOWS_JRE=false

if build_jre "Linux" "$MODS_LINUX" "Linux"; then HAVE_LINUX_JRE=true; fi
if build_jre "macOS" "$MODS_MACOS" "MacOS"; then HAVE_MACOS_JRE=true; fi
if build_jre "Windows" "$MODS_WINDOWS" "Windows"; then HAVE_WINDOWS_JRE=true; fi

rm -rf out
popd

if [ "$HAVE_LINUX_JRE" != "true" ] && [ "$HAVE_MACOS_JRE" != "true" ] && [ "$HAVE_WINDOWS_JRE" != "true" ]; then
    echo "Error: No target JREs could be built." >&2
    exit 1
fi

# Helper to populate lib/ with shaded JAR, optional seed-data, and generated .ini
populate_lib_dir() {
    local lib_dir="$1"
    local platform="$2" # linux | macos | windows
    local ini_name="$3"

    mkdir -p "$lib_dir"
    cp "$ENGINE_JAR" "$lib_dir/$ENGINE_JAR_NAME"

    local seed_props=""
    local bootstrap_flag=""
    if [ -n "$SEED_DIR" ]; then
        mkdir -p "$lib_dir/seed-data"
        cp -R "$SEED_DIR"/. "$lib_dir/seed-data/"
        seed_props=" -Ddatasheet.seed.dir=lib/seed-data -Ddatasheet.bootstrap.demo=false"
    fi

    local extra_jvm=""
    if [ -n "$JVM_OPTS" ]; then
        extra_jvm=" $JVM_OPTS"
    fi
    local extra_args=""
    if [ -n "$APP_ARGS" ]; then
        extra_args=" $APP_ARGS"
    fi

    case "$platform" in
        linux)
            printf 'jre/bin/java --enable-native-access=ALL-UNNAMED -Ddatasheet.packaged=true -Ddatasheet.app.name="%s"%s%s -cp "lib/*" org.reldb.datasheet.cell.engine.CellEngineMain%s\n' \
                "$APP_NAME" "$seed_props" "$extra_jvm" "$extra_args" > "$lib_dir/$ini_name"
            ;;
        macos)
            printf 'jre/bin/java --enable-native-access=ALL-UNNAMED -Ddatasheet.packaged=true -Ddatasheet.app.name="%s" -Dapple.awt.UIElement=false -Xdock:name="%s" -Xdock:icon=../Resources/DatasheetAppIcon.icns%s%s -cp "lib/*" org.reldb.datasheet.cell.engine.CellEngineMain%s\n' \
                "$APP_NAME" "$APP_NAME" "$seed_props" "$extra_jvm" "$extra_args" > "$lib_dir/$ini_name"
            ;;
        windows)
            printf 'jre\\bin\\java --enable-native-access=ALL-UNNAMED -Ddatasheet.packaged=true -Ddatasheet.app.name="%s" -Dfile.encoding=UTF-8%s%s -cp "lib\\*" org.reldb.datasheet.cell.engine.CellEngineMain%s' \
                "$APP_NAME" "$seed_props" "$extra_jvm" "$extra_args" > "$lib_dir/$ini_name"
            ;;
    esac
}

#
# Desktop / Launchable Application Packages
#

if [ "$HAVE_LINUX_JRE" = "true" ]; then
    echo "---------------------- Datasheet package (Linux) ----------------------"
    targetBase="$PROD_DIR/linux"
    target="$targetBase/$SAFE_APP_SLUG"
    mkdir -p "$target/doc"
    cp -R MakeJRE/Linux/jre "$target/jre"
    chmod +x "$target/jre/bin/"*

    linuxBin="nativeLaunchers/binaries/Linux/Datasheet"
    if [ "$HOST_OS" = "Linux" ] && command -v g++ >/dev/null 2>&1; then
        make -C nativeLaunchers/binaries/Linux
    fi
    if [ -f "$linuxBin" ]; then
        cp "$linuxBin" "$target/$SAFE_APP_SLUG"
        chmod +x "$target/$SAFE_APP_SLUG"
    else
        echo "  Prebuilt Linux launcher binary not found; creating shell launcher fallback."
        cat > "$target/$SAFE_APP_SLUG" <<EOF
#!/bin/sh
DIR="\$(cd "\$(dirname "\$0")" && pwd)"
cd "\$DIR" || exit 1
eval set -- \$(cat "lib/${SAFE_APP_SLUG}.ini") "\$@"
exec "\$@"
EOF
        chmod +x "$target/$SAFE_APP_SLUG"
    fi

    cp doc/* "$target/doc/"
    cp doc/LICENSE.txt "$target/"
    populate_lib_dir "$target/lib" "linux" "${SAFE_APP_SLUG}.ini"
    pushd "$targetBase"
    tar cfz "$PROD_DIR/${SAFE_APP_SLUG}-${APP_VERSION}.linux.tar.gz" "$SAFE_APP_SLUG"
    popd
fi

if [ "$HAVE_MACOS_JRE" = "true" ]; then
    echo "---------------------- Datasheet package (macOS) ----------------------"
    targetBase="$PROD_DIR/macos"
    appBundle="$targetBase/${APP_NAME}.app"
    binDir="$appBundle/Contents/MacOS"
    target="$appBundle/Contents/app"
    mkdir -p "$targetBase"
    cp -R nativeLaunchers/binaries/MacOS/Datasheet.app "$appBundle"
    rm -f "$binDir/README.txt"
    mkdir -p "$target"

    if [ "$HOST_OS" = "Darwin" ]; then
        make -C nativeLaunchers/binaries/MacOS/launchBinSrc
    fi
    macBin="nativeLaunchers/binaries/MacOS/launchBinSrc/Datasheet"
    if [ ! -f "$macBin" ]; then
        echo "Error: macOS native launcher binary not found at $macBin" >&2
        exit 1
    fi
    cp "$macBin" "$binDir/$APP_NAME"
    chmod +x "$binDir/$APP_NAME"

    if [ -n "$ICON_ICNS" ] && [ -f "$ICON_ICNS" ]; then
        cp "$ICON_ICNS" "$appBundle/Contents/Resources/DatasheetAppIcon.icns"
    fi

    PLIST_SHORT_VER="$(printf '%s' "$APP_VERSION" | sed 's/-SNAPSHOT//')"
    python3 - "$appBundle/Contents/Info.plist" "$APP_NAME" "$BUNDLE_ID" "$PLIST_SHORT_VER" "$APP_VERSION" <<'PY'
import plistlib, sys

plist_path, app_name, bundle_id, short_ver, full_ver = sys.argv[1:6]
with open(plist_path, "rb") as f:
    data = plistlib.load(f)
data["CFBundleExecutable"] = app_name
data["CFBundleName"] = app_name
data["CFBundleDisplayName"] = app_name
data["CFBundleIdentifier"] = bundle_id
data["CFBundleShortVersionString"] = short_ver
data["CFBundleVersion"] = full_ver
with open(plist_path, "wb") as f:
    plistlib.dump(data, f)
PY

    mkdir -p "$target/doc"
    cp doc/* "$target/doc/"
    cp doc/LICENSE.txt "$target/"
    cp -R MakeJRE/MacOS/jre "$target/jre"
    chmod +x "$target/jre/bin/"*
    populate_lib_dir "$target/lib" "macos" "${APP_NAME}.ini"

    if command -v codesign >/dev/null 2>&1; then
        codesign --force --deep --sign - "$appBundle"
    fi

    if [ "$NO_DMG" != "true" ] && [ -x /usr/bin/hdiutil ]; then
        cp OSXPackager/Background.png OSXPackager/Package.command "$targetBase/"
        pushd "$targetBase"
        ./Package.command "$APP_VERSION" "$APP_NAME"
        mv ./*.dmg "$PROD_DIR/"
        rm -f Background.png Package.command
        popd
    else
        pushd "$targetBase"
        tar cfz "$PROD_DIR/${SAFE_APP_SLUG}-${APP_VERSION}.macos.tar.gz" "${APP_NAME}.app"
        popd
    fi
fi

if [ "$HAVE_WINDOWS_JRE" = "true" ]; then
    echo "---------------------- Datasheet package (Windows) ----------------------"
    targetBase="$PROD_DIR/windows"
    target="$targetBase/$SAFE_APP_SLUG"
    mkdir -p "$target/doc"
    cp -R MakeJRE/Windows/jre "$target/jre"

    winExe="nativeLaunchers/binaries/Windows/x64/Release/Datasheet.exe"
    if [ ! -f "$winExe" ] && command -v x86_64-w64-mingw32-g++ >/dev/null 2>&1; then
        make -C nativeLaunchers/binaries/Windows -f Makefile.mingw
    fi
    if [ -f "$winExe" ]; then
        cp "$winExe" "$target/${SAFE_APP_SLUG}.exe"
    else
        echo "  Prebuilt Windows Datasheet.exe not found; creating .cmd launcher fallback."
        cat > "$target/${SAFE_APP_SLUG}.cmd" <<EOF
@echo off
cd /d "%~dp0"
set /p CMDLINE=<"lib\\${SAFE_APP_SLUG}.ini"
%CMDLINE% %*
EOF
    fi

    cp doc/* "$target/doc/"
    cp doc/LICENSE.txt "$target/"
    populate_lib_dir "$target/lib" "windows" "${SAFE_APP_SLUG}.ini"
    pushd "$targetBase"
    zip -q9r "$PROD_DIR/${SAFE_APP_SLUG}-${APP_VERSION}.windows.zip" "$SAFE_APP_SLUG"
    popd
fi

#
# Standalone Server / CLI Packages
#

echo "Preparing libraries for standalone server packaging..."
SERVER_STAGE="$PROD_DIR/server_stage"
mkdir -p "$SERVER_STAGE/lib"
cp "$ENGINE_JAR" "$SERVER_STAGE/lib/$ENGINE_JAR_NAME"
if [ -n "$SEED_DIR" ]; then
    mkdir -p "$SERVER_STAGE/lib/seed-data"
    cp -R "$SEED_DIR"/. "$SERVER_STAGE/lib/seed-data/"
fi

SERVER_DIR="$PROD_DIR/StandAloneServer"
mkdir -p "$SERVER_DIR"

package_server_unix() {
    local label="$1"
    local launcher_subdir="$2"
    local jre_subdir="$3"
    local suffix="$4"
    local stage="$PROD_DIR/server_pkg_${suffix}"

    echo "---------------------- Standalone Server package ($label) ----------------------"
    rm -rf "$stage"
    mkdir -p "$stage/doc"
    cp -R "$SERVER_STAGE/lib" "$stage/lib"
    cp -R "MakeJRE/$jre_subdir/jre" "$stage/jre"
    chmod +x "$stage/jre/bin/"*
    cp doc/* "$stage/doc/"
    cp doc/LICENSE.txt "$stage/"
    cp "nativeLaunchers/DatasheetServer/$launcher_subdir/"*.sh "$stage/"
    chmod +x "$stage/"*.sh

    if [ -n "$SEED_DIR" ]; then
        for script in "$stage/"*.sh; do
            sed -i.bak 's/org\.reldb\.datasheet\.cell\.engine\.CellEngineMain/org.reldb.datasheet.cell.engine.CellEngineMain --seed-dir lib\/seed-data --no-bootstrap/' "$script"
            rm -f "${script}.bak"
        done
    fi

    pushd "$stage"
    tar cfz "$SERVER_DIR/${SAFE_APP_SLUG}-${APP_VERSION}.${suffix}.tar.gz" ./*
    popd
    rm -rf "$stage"
}

if [ "$HAVE_LINUX_JRE" = "true" ]; then
    package_server_unix "Linux" "Linux" "Linux" "linuxServer"
fi

if [ "$HAVE_MACOS_JRE" = "true" ]; then
    package_server_unix "macOS" "MacOS" "MacOS" "macosServer"
fi

if [ "$HAVE_WINDOWS_JRE" = "true" ]; then
    echo "---------------------- Standalone Server package (Windows) ----------------------"
    stage="$PROD_DIR/server_pkg_windowsServer"
    rm -rf "$stage"
    mkdir -p "$stage/doc"
    cp -R "$SERVER_STAGE/lib" "$stage/lib"
    cp -R "MakeJRE/Windows/jre" "$stage/jre"
    cp doc/* "$stage/doc/"
    cp doc/LICENSE.txt "$stage/"
    cp nativeLaunchers/DatasheetServer/Windows/*.cmd "$stage/"

    if [ -n "$SEED_DIR" ]; then
        for script in "$stage/"*.cmd; do
            sed -i.bak 's/org\.reldb\.datasheet\.cell\.engine\.CellEngineMain/org.reldb.datasheet.cell.engine.CellEngineMain --seed-dir lib\\seed-data --no-bootstrap/' "$script"
            rm -f "${script}.bak"
        done
    fi

    pushd "$stage"
    zip -q9r "$SERVER_DIR/${SAFE_APP_SLUG}-${APP_VERSION}.windowsServer.zip" ./*
    popd
    rm -rf "$stage"
fi

# Ancillary docs
cp doc/LICENSE.txt doc/README.txt "$PROD_DIR/"

# Cleanup temporary staging directories
echo "Cleanup..."
rm -rf "$SERVER_STAGE" "$PROD_DIR/linux" "$PROD_DIR/macos" "$PROD_DIR/windows" \
       MakeJRE/Linux MakeJRE/MacOS MakeJRE/Windows

echo "*** Done. Output in $PROD_DIR ***"
ls -lh "$PROD_DIR"
