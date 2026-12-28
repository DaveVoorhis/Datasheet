#!/bin/bash

# Constructs distributable Datasheet (or standalone datasheet-based) application packages.
#
# Output archives are written to $PROD_DIR (default: deploy/product).
# Run `./buildProduct.sh --help` for options, including packaging custom standalone
# applications built as datasheets (`--app-name`, `--seed-dir`, `--icon-icns`, etc.).

set -euo pipefail

ORIG_PWD="$PWD"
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

read_pom_java_release() {
    if [ -f "$REPO_ROOT/pom.xml" ]; then
        awk '
            /<maven\.compiler\.release>/ {
                gsub(/.*<maven\.compiler\.release>|<\/maven\.compiler\.release>.*/, "")
                gsub(/^[ \t]+|[ \t]+$/, "")
                print
                exit
            }
        ' "$REPO_ROOT/pom.xml"
    fi
}

POM_VERSION="$(read_pom_version)"
TARGET_JAVA_MAJOR="$(read_pom_java_release)"
if [ -z "$TARGET_JAVA_MAJOR" ]; then
    TARGET_JAVA_MAJOR="25"
fi

DEFAULT_TARGETS="macos-aarch64 macos-x64 linux-x64 linux-aarch64 windows-x64 windows-aarch64"
ALL_TARGETS="macos-aarch64 macos-x64 linux-x64 linux-aarch64 windows-x64 windows-aarch64 linux-musl-x64 linux-musl-aarch64"

APP_NAME="${APP_NAME:-Datasheet}"
APP_VERSION="${APP_VERSION:-$POM_VERSION}"
APP_ID="${APP_ID:-}"
APP_BUNDLE="${APP_BUNDLE:-}"
APP_NAME_EXPLICIT="false"
APP_VERSION_EXPLICIT="false"
BUNDLE_ID="${BUNDLE_ID:-}"
SEED_DIR="${SEED_DIR:-}"
ICON_ICNS="${ICON_ICNS:-}"
ICON_ICO="${ICON_ICO:-}"
SPLASH_PNG="${SPLASH_PNG:-}"
SPLASH_PNG_2X="${SPLASH_PNG_2X:-}"
JVM_OPTS="${JVM_OPTS:-}"
APP_ARGS="${APP_ARGS:-}"
PROD_DIR="${PROD_DIR:-$SCRIPT_DIR/product}"
JRE_DIR="${JRE_DIR:-$HOME/Documents/OpenJDKs}"
JAVA_VERSION="${JAVA_VERSION:-}"
TARGETS="${TARGETS:-}"
SKIP_BUILD="${SKIP_BUILD:-false}"
SKIP_TESTS="${SKIP_TESTS:-false}"
NO_DMG="${NO_DMG:-false}"
TEMP_BUNDLE_DIR=""
TEMP_SPLASH_DIR=""
TEMP_WIN_BUILD_DIR=""

cleanup_temp_bundle() {
    if [ -n "${TEMP_BUNDLE_DIR:-}" ] && [ -d "$TEMP_BUNDLE_DIR" ]; then
        rm -rf "$TEMP_BUNDLE_DIR"
    fi
    if [ -n "${TEMP_SPLASH_DIR:-}" ] && [ -d "$TEMP_SPLASH_DIR" ]; then
        rm -rf "$TEMP_SPLASH_DIR"
    fi
    if [ -n "${TEMP_WIN_BUILD_DIR:-}" ] && [ -d "$TEMP_WIN_BUILD_DIR" ]; then
        rm -rf "$TEMP_WIN_BUILD_DIR"
    fi
}
trap cleanup_temp_bundle EXIT

require_opt_arg() {
    if [ "$2" -lt 2 ]; then
        echo "Error: $1 requires a value" >&2
        exit 2
    fi
}

resolve_caller_path() {
    local p="$1"
    if [ -z "$p" ]; then
        return 0
    fi
    case "$p" in
        /*) printf '%s\n' "$p" ;;
        *) printf '%s/%s\n' "$ORIG_PWD" "$p" ;;
    esac
}

usage() {
    cat <<EOF
Usage: $(basename "$0") [options]

Options:
  --app-name <name>       Application display and executable name (default: Datasheet)
  --version <ver>         Package version string (default: $POM_VERSION from pom.xml)
  --app-id <id>           Standalone form-only application ID to launch at / (sets --app)
  --app-bundle <path>     Exported .dsapp.zip bundle to unpack and package as a standalone app
  --bundle-id <id>        macOS CFBundleIdentifier (default: org.reldb.datasheet[.app])
  --seed-dir <path>       Datasheet directory, app bundle dir, or .datasheet-data dir to bundle
  --icon-icns <path>      Custom macOS .icns icon file
  --icon-ico <path>       Custom Windows .ico icon file
  --splash-png <path>     Custom splash screen PNG (auto-uses sibling @2x PNG if present)
  --jvm-opts <opts>       Additional JVM options to include in .ini files
  --app-args <args>       Additional Datasheet CLI arguments
  --product-dir <path>    Output directory (default: deploy/product)
  --openjdks-dir <path>   Directory with <os>-<arch>/ JDKs for cross-platform jlink
                          (populate with ./fetchJDKs.sh; default: ~/Documents/OpenJDKs)
  --java-version <dir>    Specific JDK folder name inside <openjdks-dir>/<target>/ (optional)
  --targets <list>        Targets to build: auto (all available JDKs + host fallback),
                          host, default (6 core targets), all (core 6 + linux-musl-*),
                          or comma-separated <os>-<arch> targets/aliases
  --skip-build            Skip Maven build step (reuse existing shaded engine JAR)
  --skip-tests            Skip Maven test suite during 'mvn clean install' (default runs tests)
  --no-dmg                Produce .tar.gz instead of .dmg on macOS
  -h, --help              Show this help message

Core targets:
  macos-aarch64, macos-x64, linux-x64, linux-aarch64, windows-x64, windows-aarch64

Optional targets:
  linux-musl-x64, linux-musl-aarch64
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --app-name) require_opt_arg "$1" $#; APP_NAME="$2"; APP_NAME_EXPLICIT="true"; shift 2 ;;
        --version) require_opt_arg "$1" $#; APP_VERSION="$2"; APP_VERSION_EXPLICIT="true"; shift 2 ;;
        --app-id) require_opt_arg "$1" $#; APP_ID="$2"; shift 2 ;;
        --app-bundle) require_opt_arg "$1" $#; APP_BUNDLE="$(resolve_caller_path "$2")"; shift 2 ;;
        --bundle-id) require_opt_arg "$1" $#; BUNDLE_ID="$2"; shift 2 ;;
        --seed-dir) require_opt_arg "$1" $#; SEED_DIR="$(resolve_caller_path "$2")"; shift 2 ;;
        --icon-icns) require_opt_arg "$1" $#; ICON_ICNS="$(resolve_caller_path "$2")"; shift 2 ;;
        --icon-ico) require_opt_arg "$1" $#; ICON_ICO="$(resolve_caller_path "$2")"; shift 2 ;;
        --splash-png) require_opt_arg "$1" $#; SPLASH_PNG="$(resolve_caller_path "$2")"; shift 2 ;;
        --jvm-opts) require_opt_arg "$1" $#; JVM_OPTS="$2"; shift 2 ;;
        --app-args) require_opt_arg "$1" $#; APP_ARGS="$2"; shift 2 ;;
        --product-dir) require_opt_arg "$1" $#; PROD_DIR="$(resolve_caller_path "$2")"; shift 2 ;;
        --openjdks-dir) require_opt_arg "$1" $#; JRE_DIR="$(resolve_caller_path "$2")"; shift 2 ;;
        --java-version) require_opt_arg "$1" $#; JAVA_VERSION="$2"; shift 2 ;;
        --targets) require_opt_arg "$1" $#; TARGETS="$2"; shift 2 ;;
        --skip-build) SKIP_BUILD="true"; shift ;;
        --skip-tests) SKIP_TESTS="true"; shift ;;
        --with-tests) SKIP_TESTS="false"; shift ;;
        --no-dmg) NO_DMG="true"; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

if [ -n "$APP_ID" ] && ! printf '%s' "$APP_ID" | grep -Eq '^[A-Za-z0-9._-]+$'; then
    echo "Error: Invalid --app-id '$APP_ID' (allowed characters: letters, digits, '.', '_', '-')" >&2
    exit 2
fi

if [ -n "$APP_BUNDLE" ]; then
    if [ ! -f "$APP_BUNDLE" ]; then
        echo "Error: --app-bundle file does not exist: $APP_BUNDLE" >&2
        exit 1
    fi
    TEMP_BUNDLE_DIR="$(mktemp -d)"
    python3 -m zipfile -e "$APP_BUNDLE" "$TEMP_BUNDLE_DIR"
    BUNDLE_META="$(python3 - "$TEMP_BUNDLE_DIR" <<'PY'
import json, os, sys

root = sys.argv[1]
manifest_path = os.path.join(root, "application.json")
bundle_dir = root
if not os.path.isfile(manifest_path):
    for entry in sorted(os.listdir(root)):
        cand = os.path.join(root, entry, "application.json")
        if os.path.isfile(cand):
            manifest_path = cand
            bundle_dir = os.path.join(root, entry)
            break

if not os.path.isfile(manifest_path):
    print("Error: application.json not found inside --app-bundle archive", file=sys.stderr)
    sys.exit(1)

with open(manifest_path, "r", encoding="utf-8") as f:
    data = json.load(f)

app = data.get("application") if isinstance(data.get("application"), dict) else data
def clean(val):
    return str(val or "").replace("\r", " ").replace("\n", " ")

print(clean(bundle_dir))
print(clean(app.get("id")))
print(clean(app.get("name") or app.get("id")))
print(clean(app.get("version")))
PY
)"
    {
        IFS= read -r BUNDLE_SEED_DIR || true
        IFS= read -r BUNDLE_APP_ID || true
        IFS= read -r BUNDLE_APP_NAME || true
        IFS= read -r BUNDLE_APP_VERSION || true
    } <<EOF
$BUNDLE_META
EOF
    if [ -z "$SEED_DIR" ] && [ -n "${BUNDLE_SEED_DIR:-}" ]; then
        SEED_DIR="$BUNDLE_SEED_DIR"
    fi
    if [ -z "$APP_ID" ] && [ -n "${BUNDLE_APP_ID:-}" ]; then
        APP_ID="$BUNDLE_APP_ID"
    fi
    if [ "$APP_NAME_EXPLICIT" != "true" ] && [ -n "${BUNDLE_APP_NAME:-}" ]; then
        APP_NAME="$BUNDLE_APP_NAME"
    fi
    if [ "$APP_VERSION_EXPLICIT" != "true" ] && [ -n "${BUNDLE_APP_VERSION:-}" ]; then
        APP_VERSION="$BUNDLE_APP_VERSION"
    fi
    if [ -n "$APP_ID" ] && ! printf '%s' "$APP_ID" | grep -Eq '^[A-Za-z0-9._-]+$'; then
        echo "Error: Invalid application id '$APP_ID' inside --app-bundle" >&2
        exit 2
    fi
fi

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

    if [ -z "$ICON_ICNS" ] && [ -f "$SEED_DIR/icon.png" ] && command -v sips >/dev/null 2>&1 && command -v iconutil >/dev/null 2>&1; then
        if [ -z "$TEMP_BUNDLE_DIR" ]; then
            TEMP_BUNDLE_DIR="$(mktemp -d)"
        fi
        ICONSET_DIR="$TEMP_BUNDLE_DIR/AppIcon.iconset"
        mkdir -p "$ICONSET_DIR"
        for sz in 16 32 128 256 512; do
            sips -z "$sz" "$sz" "$SEED_DIR/icon.png" --out "$ICONSET_DIR/icon_${sz}x${sz}.png" >/dev/null
            sz2=$((sz * 2))
            sips -z "$sz2" "$sz2" "$SEED_DIR/icon.png" --out "$ICONSET_DIR/icon_${sz}x${sz}@2x.png" >/dev/null
        done
        if iconutil -c icns "$ICONSET_DIR" -o "$TEMP_BUNDLE_DIR/AppIcon.icns"; then
            ICON_ICNS="$TEMP_BUNDLE_DIR/AppIcon.icns"
        fi
    fi

    if [ -z "$ICON_ICO" ] && [ -f "$SEED_DIR/icon.ico" ]; then
        ICON_ICO="$SEED_DIR/icon.ico"
    fi

    if [ -z "$SPLASH_PNG" ] && [ -f "$SEED_DIR/splash.png" ]; then
        SPLASH_PNG="$SEED_DIR/splash.png"
        if [ -f "$SEED_DIR/splash@2x.png" ]; then
            SPLASH_PNG_2X="$SEED_DIR/splash@2x.png"
        fi
    fi
fi

if [ -n "$SPLASH_PNG" ]; then
    if [ ! -f "$SPLASH_PNG" ]; then
        echo "Error: --splash-png file does not exist: $SPLASH_PNG" >&2
        exit 1
    fi
    if [ -z "$SPLASH_PNG_2X" ]; then
        SPLASH_DIR="$(dirname "$SPLASH_PNG")"
        SPLASH_BASE="$(basename "$SPLASH_PNG" .png)"
        if [ -f "$SPLASH_DIR/${SPLASH_BASE}@2x.png" ]; then
            SPLASH_PNG_2X="$SPLASH_DIR/${SPLASH_BASE}@2x.png"
        fi
    fi
fi

# Detect host OS, arch, and canonical target
HOST_OS="$(uname -s)"
HOST_RAW_ARCH="$(uname -m)"

case "$HOST_OS" in
    Darwin)
        HOST_OS_NORM="macos"
        ;;
    Linux)
        if command -v ldd >/dev/null 2>&1 && ldd --version 2>&1 | grep -qi musl; then
            HOST_OS_NORM="linux-musl"
        elif ls /lib/ld-musl-*.so* >/dev/null 2>&1; then
            HOST_OS_NORM="linux-musl"
        else
            HOST_OS_NORM="linux"
        fi
        ;;
    MINGW*|MSYS*|CYGWIN*)
        HOST_OS_NORM="windows"
        ;;
    *)
        HOST_OS_NORM="$(printf '%s' "$HOST_OS" | tr '[:upper:]' '[:lower:]')"
        ;;
esac

case "$HOST_RAW_ARCH" in
    arm64|aarch64) HOST_ARCH_NORM="aarch64" ;;
    x86_64|amd64|x64) HOST_ARCH_NORM="x64" ;;
    *) HOST_ARCH_NORM="$(printf '%s' "$HOST_RAW_ARCH" | tr '[:upper:]' '[:lower:]')" ;;
esac

HOST_TARGET="${HOST_OS_NORM}-${HOST_ARCH_NORM}"

normalize_target() {
    local raw="$1"
    local t
    t="$(printf '%s' "$raw" | tr '[:upper:]' '[:lower:]' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
    if [ "$t" = "host" ]; then
        printf '%s\n' "$HOST_TARGET"
        return 0
    fi

    case "$t" in
        osx-*) t="macos-${t#osx-}" ;;
        darwin-*) t="macos-${t#darwin-}" ;;
        win-*) t="windows-${t#win-}" ;;
        alpine-linux-*) t="linux-musl-${t#alpine-linux-}" ;;
        alpine-*) t="linux-musl-${t#alpine-}" ;;
    esac

    case "$t" in
        *-arm64) t="${t%-arm64}-aarch64" ;;
        *-x86_64) t="${t%-x86_64}-x64" ;;
        *-amd64) t="${t%-amd64}-x64" ;;
    esac

    case "$t" in
        macos-aarch64|macos-x64|linux-x64|linux-aarch64|windows-x64|windows-aarch64|linux-musl-x64|linux-musl-aarch64)
            printf '%s\n' "$t"
            return 0
            ;;
        *)
            echo "Error: Unknown target '$raw' (normalized: '$t'). Valid targets: $ALL_TARGETS" >&2
            return 1
            ;;
    esac
}

target_os_family() {
    case "$1" in
        macos-*) echo "macos" ;;
        linux-musl-*|linux-*) echo "linux" ;;
        windows-*) echo "windows" ;;
        *) echo "unknown" ;;
    esac
}

target_arch() {
    case "$1" in
        *-aarch64) echo "aarch64" ;;
        *-x64) echo "x64" ;;
        *) echo "unknown" ;;
    esac
}

jdk_major_version() {
    local jdk_home="$1"
    if [ -f "$jdk_home/release" ]; then
        local ver
        ver="$(sed -n 's/^JAVA_VERSION="\([^"]*\)".*/\1/p' "$jdk_home/release" | head -n 1 || true)"
        if [ -n "$ver" ]; then
            local lead
            lead="$(printf '%s' "$ver" | sed -E 's/^([0-9]+).*/\1/')"
            if [ "$lead" = "1" ]; then
                printf '%s\n' "$ver" | sed -E 's/^1\.([0-9]+).*/\1/'
            else
                printf '%s\n' "$lead"
            fi
            return 0
        fi
    fi
    if [ -x "$jdk_home/bin/javac" ]; then
        local out
        out="$("$jdk_home/bin/javac" -version 2>&1 | head -n 1 || true)"
        printf '%s\n' "$out" | sed -E 's/^javac ([0-9]+).*/\1/'
        return 0
    fi
    echo ""
}

has_full_jdk() {
    local jdk_home="$1"
    [ -n "$jdk_home" ] && [ -x "$jdk_home/bin/javac" ] && [ -x "$jdk_home/bin/jlink" ]
}

find_jdk_home_in_dir() {
    local base_dir="$1"
    local desired_major="${2:-}"
    if [ ! -d "$base_dir" ]; then
        echo ""
        return 0
    fi
    python3 - "$base_dir" "$desired_major" "$JAVA_VERSION" <<'PY'
import os, re, sys

base = sys.argv[1]
desired_major = sys.argv[2]
java_version_dir = sys.argv[3]


def parse_version_tuple(text):
    nums = [int(n) for n in re.findall(r"\d+", text)]
    return tuple(nums) if nums else (0,)


def read_release_version(jdk_home):
    rel = os.path.join(jdk_home, "release")
    if not os.path.isfile(rel):
        return "", ""
    ver = ""
    try:
        with open(rel, "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                if line.startswith("JAVA_VERSION="):
                    ver = line.split("=", 1)[1].strip().strip('"')
                    break
    except OSError:
        return "", ""
    if not ver:
        return "", ""
    m = re.match(r"^(\d+)", ver)
    major = m.group(1) if m else ""
    if major == "1":
        m2 = re.match(r"^1\.(\d+)", ver)
        if m2:
            major = m2.group(1)
    return ver, major


def is_full_jdk(home):
    for jname, l_name in (("javac", "jlink"), ("javac.exe", "jlink.exe")):
        jc = os.path.join(home, "bin", jname)
        jl = os.path.join(home, "bin", l_name)
        if os.path.isfile(jc) and os.path.isfile(jl):
            if jname.endswith(".exe") or (os.access(jc, os.X_OK) and os.access(jl, os.X_OK)):
                return True
    return False


candidates = []
if java_version_dir:
    for rel_cand in (
        java_version_dir,
        f"{java_version_dir}.jdk/Contents/Home",
        f"{java_version_dir}/Contents/Home",
    ):
        cand = os.path.join(base, rel_cand)
        if os.path.isdir(cand) and is_full_jdk(cand):
            ver, major = read_release_version(cand)
            if not desired_major or major == desired_major:
                candidates.append((parse_version_tuple(ver or cand), cand))
else:
    for root, dirs, _files in os.walk(base):
        if "bin" in dirs and is_full_jdk(root):
            ver, major = read_release_version(root)
            if not desired_major or major == desired_major:
                candidates.append((parse_version_tuple(ver or root), root))
        rel = os.path.relpath(root, base)
        depth = 0 if rel == "." else rel.count(os.sep) + 1
        if depth >= 4:
            dirs[:] = []

if candidates:
    candidates.sort(key=lambda item: (item[0], item[1]), reverse=True)
    print(candidates[0][1])
PY
}

# Locate host JDK (preferring TARGET_JAVA_MAJOR, and preferring fetched OpenJDKs/<host> for jlink parity)
detect_host_jdk() {
    local cand=""
    if [ -n "${JAVA_HOME:-}" ] && has_full_jdk "$JAVA_HOME"; then
        if [ "$(jdk_major_version "$JAVA_HOME")" = "$TARGET_JAVA_MAJOR" ]; then
            echo "$JAVA_HOME"
            return 0
        fi
    fi

    cand="$(find_jdk_home_in_dir "$JRE_DIR/$HOST_TARGET" "$TARGET_JAVA_MAJOR")"
    if [ -n "$cand" ] && has_full_jdk "$cand"; then
        echo "$cand"
        return 0
    fi

    if [ -x /usr/libexec/java_home ]; then
        cand="$(/usr/libexec/java_home -v "$TARGET_JAVA_MAJOR" 2>/dev/null || true)"
        if [ -n "$cand" ] && has_full_jdk "$cand" && [ "$(jdk_major_version "$cand")" = "$TARGET_JAVA_MAJOR" ]; then
            echo "$cand"
            return 0
        fi
    fi

    if [ -n "${JAVA_HOME:-}" ] && has_full_jdk "$JAVA_HOME"; then
        local jh_major
        jh_major="$(jdk_major_version "$JAVA_HOME")"
        if [ "$jh_major" != "$TARGET_JAVA_MAJOR" ]; then
            echo "Warning: No JDK $TARGET_JAVA_MAJOR found; falling back to JAVA_HOME (JDK ${jh_major:-unknown}): $JAVA_HOME" >&2
        fi
        echo "$JAVA_HOME"
        return 0
    fi

    if [ -x /usr/libexec/java_home ]; then
        cand="$(/usr/libexec/java_home 2>/dev/null || true)"
        if [ -n "$cand" ] && has_full_jdk "$cand"; then
            local jany_major
            jany_major="$(jdk_major_version "$cand")"
            if [ "$jany_major" != "$TARGET_JAVA_MAJOR" ]; then
                echo "Warning: No JDK $TARGET_JAVA_MAJOR found; falling back to JDK ${jany_major:-unknown}: $cand" >&2
            fi
            echo "$cand"
            return 0
        fi
    fi

    if command -v javac >/dev/null 2>&1; then
        local jc
        jc="$(command -v javac)"
        jc="$(cd "$(dirname "$jc")/.." && pwd)"
        if has_full_jdk "$jc"; then
            local jc_major
            jc_major="$(jdk_major_version "$jc")"
            if [ "$jc_major" != "$TARGET_JAVA_MAJOR" ]; then
                echo "Warning: No JDK $TARGET_JAVA_MAJOR found; falling back to PATH javac (JDK ${jc_major:-unknown}): $jc" >&2
            fi
            echo "$jc"
            return 0
        fi
    fi
    echo ""
}

HOST_JDK="$(detect_host_jdk)"
if [ -z "$HOST_JDK" ]; then
    echo "Error: No JDK with javac and jlink found. Set JAVA_HOME or run ./fetchJDKs.sh --targets host." >&2
    exit 1
fi
HOST_JDK_MAJOR="$(jdk_major_version "$HOST_JDK")"
JAVAC="$HOST_JDK/bin/javac"
JLINK="$HOST_JDK/bin/jlink"

inspect_release_target() {
    local jmods_dir="$1"
    python3 - "$jmods_dir" <<'PY'
import os, re, sys

jmods_dir = sys.argv[1]
release_path = os.path.join(os.path.dirname(jmods_dir), "release")
if not os.path.isfile(release_path):
    sys.exit(0)

props = {}
with open(release_path, "r", encoding="utf-8", errors="ignore") as f:
    for line in f:
        line = line.strip()
        if "=" not in line:
            continue
        k, v = line.split("=", 1)
        props[k.strip()] = v.strip().strip('"')

raw_os = props.get("OS_NAME", "").lower()
raw_arch = props.get("OS_ARCH", "").lower()
raw_libc = props.get("LIBC", "").lower()
raw_ver = props.get("JAVA_VERSION", "")

if raw_os in ("darwin", "mac os x", "macos"):
    os_name = "macos"
elif raw_os == "linux":
    os_name = "linux-musl" if raw_libc == "musl" else "linux"
elif raw_os == "windows":
    os_name = "windows"
else:
    os_name = raw_os

if raw_arch in ("aarch64", "arm64"):
    arch = "aarch64"
elif raw_arch in ("x86_64", "amd64", "x64"):
    arch = "x64"
else:
    arch = raw_arch

major = ""
m = re.match(r"^(\d+)", raw_ver)
if m:
    major = m.group(1)
    if major == "1":
        m2 = re.match(r"^1\.(\d+)", raw_ver)
        if m2:
            major = m2.group(1)

if os_name and arch:
    print(f"{os_name}-{arch} {major}")
PY
}

list_jmods_candidates() {
    local base="$1"
    if [ ! -d "$base" ]; then
        return 0
    fi
    python3 - "$base" "$JAVA_VERSION" <<'PY'
import os, re, sys

base = sys.argv[1]
java_version_dir = sys.argv[2]


def parse_version_tuple(text):
    nums = [int(n) for n in re.findall(r"\d+", text)]
    return tuple(nums) if nums else (0,)


def read_ver(jmods_path):
    rel = os.path.join(os.path.dirname(jmods_path), "release")
    if os.path.isfile(rel):
        try:
            with open(rel, "r", encoding="utf-8", errors="ignore") as f:
                for line in f:
                    if line.startswith("JAVA_VERSION="):
                        return line.split("=", 1)[1].strip().strip('"')
        except OSError:
            pass
    return ""


cands = []
if java_version_dir:
    for rel_cand in (
        os.path.join(java_version_dir, "jmods"),
        os.path.join(f"{java_version_dir}.jdk", "Contents", "Home", "jmods"),
        os.path.join(java_version_dir, "Contents", "Home", "jmods"),
    ):
        cand = os.path.join(base, rel_cand)
        if os.path.isdir(cand) and os.path.isfile(os.path.join(cand, "java.base.jmod")):
            cands.append((parse_version_tuple(read_ver(cand) or cand), cand))
else:
    for root, dirs, _files in os.walk(base):
        if "jmods" in dirs:
            cand = os.path.join(root, "jmods")
            if os.path.isfile(os.path.join(cand, "java.base.jmod")):
                cands.append((parse_version_tuple(read_ver(cand) or cand), cand))
        rel = os.path.relpath(root, base)
        depth = 0 if rel == "." else rel.count(os.sep) + 1
        if depth >= 4:
            dirs[:] = []

cands.sort(key=lambda item: (item[0], item[1]), reverse=True)
for _ver, path in cands:
    print(path)
PY
}

legacy_dir_for_target() {
    case "$1" in
        macos-*) echo "osx" ;;
        linux-*) echo "linux" ;;
        windows-*) echo "windows" ;;
        *) echo "" ;;
    esac
}

find_jmods_dir() {
    local target="$1"
    local base="$JRE_DIR/$target"
    local found=""

    if [ -d "$base" ]; then
        found="$(list_jmods_candidates "$base" | head -n 1 || true)"
        if [ -n "$found" ]; then
            echo "$found"
            return 0
        fi
    fi

    # Deprecated legacy layout fallback (only accepted when release file confirms exact target)
    local legacy_sub
    legacy_sub="$(legacy_dir_for_target "$target")"
    if [ -n "$legacy_sub" ] && [ -d "$JRE_DIR/$legacy_sub" ]; then
        local cand
        while IFS= read -r cand; do
            [ -n "$cand" ] || continue
            local info det_target
            info="$(inspect_release_target "$cand")"
            det_target="${info%% *}"
            if [ -n "$det_target" ] && [ "$det_target" = "$target" ]; then
                echo "Warning: Using deprecated OpenJDKs layout '$JRE_DIR/$legacy_sub' for $target. Move it to '$JRE_DIR/$target' or run ./fetchJDKs.sh." >&2
                echo "$cand"
                return 0
            fi
        done <<EOF
$(list_jmods_candidates "$JRE_DIR/$legacy_sub")
EOF
    fi

    # Host JDK fallback when target matches the running host
    if [ "$target" = "$HOST_TARGET" ]; then
        if [ -d "$HOST_JDK/jmods" ]; then
            local host_info host_det
            host_info="$(inspect_release_target "$HOST_JDK/jmods")"
            host_det="${host_info%% *}"
            if [ -z "$host_det" ] || [ "$host_det" = "$HOST_TARGET" ]; then
                echo "$HOST_JDK/jmods"
                return 0
            fi
        elif [ -n "${HOST_JDK_MAJOR:-}" ] && [ "$HOST_JDK_MAJOR" -ge 24 ] 2>/dev/null; then
            # JEP 493: JDK 24+ distributions may omit jmods/ and link directly from the host runtime image.
            echo "__HOST_RUNTIME_IMAGE__"
            return 0
        fi
    fi

    echo ""
}

validate_jmods_target() {
    local target="$1"
    local jmods_dir="$2"
    if [ "$jmods_dir" = "__HOST_RUNTIME_IMAGE__" ]; then
        return 0
    fi
    local info
    info="$(inspect_release_target "$jmods_dir")"
    if [ -z "$info" ]; then
        return 0
    fi
    local det_target det_major
    det_target="$(printf '%s' "$info" | awk '{print $1}')"
    det_major="$(printf '%s' "$info" | awk '{print $2}')"

    if [ -n "$det_target" ] && [ "$det_target" != "$target" ]; then
        echo "Error: jmods for target '$target' actually belong to '$det_target' ($jmods_dir)." >&2
        exit 1
    fi
    if [ -n "$det_major" ] && [ -n "$HOST_JDK_MAJOR" ] && [ "$det_major" != "$HOST_JDK_MAJOR" ]; then
        echo "Error: jlink major version mismatch for '$target': host jlink is JDK $HOST_JDK_MAJOR ($HOST_JDK), target jmods is JDK $det_major ($jmods_dir)." >&2
        echo "       Run ./fetchJDKs.sh or set JAVA_HOME to a JDK $det_major installation." >&2
        exit 1
    fi
}

# Resolve active target list and corresponding jmods directories
ACTIVE_TARGETS=()
ACTIVE_MODS=()

add_active_target() {
    local cand_target="$1"
    local cand_mods="$2"
    if [ "${#ACTIVE_TARGETS[@]}" -gt 0 ]; then
        local existing
        for existing in "${ACTIVE_TARGETS[@]}"; do
            if [ "$existing" = "$cand_target" ]; then
                return 0
            fi
        done
    fi
    ACTIVE_TARGETS+=("$cand_target")
    ACTIVE_MODS+=("$cand_mods")
}

if [ -z "$TARGETS" ] || [ "$(printf '%s' "$TARGETS" | tr '[:upper:]' '[:lower:]')" = "auto" ]; then
    for t in $ALL_TARGETS; do
        mods="$(find_jmods_dir "$t")"
        if [ -n "$mods" ]; then
            add_active_target "$t" "$mods"
        fi
    done
else
    EXPANDED_TARGETS=""
    OLD_IFS="$IFS"
    IFS=','
    set -f
    for raw_item in $TARGETS; do
        set +f
        IFS="$OLD_IFS"
        low_item="$(printf '%s' "$raw_item" | tr '[:upper:]' '[:lower:]' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
        [ -n "$low_item" ] || continue
        case "$low_item" in
            default) EXPANDED_TARGETS="$EXPANDED_TARGETS $DEFAULT_TARGETS" ;;
            all) EXPANDED_TARGETS="$EXPANDED_TARGETS $ALL_TARGETS" ;;
            *)
                norm_t="$(normalize_target "$low_item")"
                EXPANDED_TARGETS="$EXPANDED_TARGETS $norm_t"
                ;;
        esac
        IFS=','
        set -f
    done
    set +f
    IFS="$OLD_IFS"

    MISSING_REQUESTED=""
    for t in $EXPANDED_TARGETS; do
        already="false"
        if [ "${#ACTIVE_TARGETS[@]}" -gt 0 ]; then
            for existing in "${ACTIVE_TARGETS[@]}"; do
                if [ "$existing" = "$t" ]; then
                    already="true"
                    break
                fi
            done
        fi
        [ "$already" = "true" ] && continue

        mods="$(find_jmods_dir "$t")"
        if [ -z "$mods" ]; then
            if [ -n "$MISSING_REQUESTED" ]; then
                MISSING_REQUESTED="${MISSING_REQUESTED},$t"
            else
                MISSING_REQUESTED="$t"
            fi
        else
            add_active_target "$t" "$mods"
        fi
    done

    if [ -n "$MISSING_REQUESTED" ]; then
        echo "Error: No JDK jmods found in '$JRE_DIR' for requested target(s): $MISSING_REQUESTED" >&2
        echo "       Run ./fetchJDKs.sh --targets $MISSING_REQUESTED" >&2
        exit 1
    fi
fi

if [ "${#ACTIVE_TARGETS[@]}" -eq 0 ]; then
    echo "Error: No target JDKs found in '$JRE_DIR' and no matching host jmods available." >&2
    echo "       Run ./fetchJDKs.sh to populate $JRE_DIR." >&2
    exit 1
fi

echo "Building $APP_NAME version $APP_VERSION (engine POM $POM_VERSION)"
echo "Host platform: $HOST_TARGET"
echo "Using host JDK $HOST_JDK_MAJOR: $HOST_JDK"
echo "Target platforms: ${ACTIVE_TARGETS[*]}"

# Validate every target jmods directory up front before running Maven / clearing artifacts
idx=0
while [ "$idx" -lt "${#ACTIVE_TARGETS[@]}" ]; do
    validate_jmods_target "${ACTIVE_TARGETS[$idx]}" "${ACTIVE_MODS[$idx]}"
    idx=$((idx + 1))
done

# Maven build (full multi-module clean install so sdk, worker, and datasheet are all built cleanly)
if [ "$SKIP_BUILD" != "true" ]; then
    pushd "$REPO_ROOT"
    if [ "$SKIP_TESTS" = "true" ]; then
        JAVA_HOME="$HOST_JDK" PATH="$HOST_JDK/bin:$PATH" mvn clean install -DskipTests
    else
        JAVA_HOME="$HOST_JDK" PATH="$HOST_JDK/bin:$PATH" mvn clean install
    fi
    popd
fi

ENGINE_JAR="$REPO_ROOT/datasheet/target/datasheet-${POM_VERSION}-all.jar"
if [ ! -f "$ENGINE_JAR" ]; then
    echo "Error: Engine shaded JAR not found at $ENGINE_JAR" >&2
    exit 1
fi
ENGINE_JAR_NAME="$(basename "$ENGINE_JAR")"

# Clear previous product artifacts
mkdir -p "$PROD_DIR"
"$SCRIPT_DIR/clearProduct.sh" "$PROD_DIR"
find "$SCRIPT_DIR" -name .DS_Store -delete 2>/dev/null || true

# Generate splash PNGs (1x and @2x) if none were supplied or bundled in SEED_DIR
if [ -z "$SPLASH_PNG" ]; then
    TEMP_SPLASH_DIR="$(mktemp -d)"
    echo "Generating splash screen assets..."
    SPLASH_GEN_ARGS=(--out-dir "$TEMP_SPLASH_DIR" --app-name "$APP_NAME" --version "$APP_VERSION")
    if [ -n "$SEED_DIR" ]; then
        SPLASH_GEN_ARGS+=(--seed-dir "$SEED_DIR")
    fi
    if [ -n "$APP_ID" ]; then
        SPLASH_GEN_ARGS+=(--app-id "$APP_ID")
    fi
    "$HOST_JDK/bin/java" -Djava.awt.headless=true -cp "$ENGINE_JAR" \
        org.reldb.datasheet.app.SplashSupport "${SPLASH_GEN_ARGS[@]}"
    if [ -f "$TEMP_SPLASH_DIR/splash.png" ]; then
        SPLASH_PNG="$TEMP_SPLASH_DIR/splash.png"
    fi
    if [ -f "$TEMP_SPLASH_DIR/splash@2x.png" ]; then
        SPLASH_PNG_2X="$TEMP_SPLASH_DIR/splash@2x.png"
    fi
fi

# Build JREs with jlink
pushd MakeJRE
MODULES="makejre.datasheet"
JLINK_OPTIONS="--strip-debug --compress=zip-6 --no-header-files --no-man-pages"
echo "Building custom JREs with jlink..."
rm -rf out stage Linux Windows MacOS
"$JAVAC" -d out src/module-info.java
"$JAVAC" -d out --module-path out src/org/reldb/datasheet/makejre/*.java

idx=0
while [ "$idx" -lt "${#ACTIVE_TARGETS[@]}" ]; do
    t="${ACTIVE_TARGETS[$idx]}"
    mods="${ACTIVE_MODS[$idx]}"
    echo "  Building JRE for $t from $mods..."
    mkdir -p "stage/$t"
    if [ "$mods" = "__HOST_RUNTIME_IMAGE__" ]; then
        "$JLINK" --module-path "out" --add-modules "$MODULES" $JLINK_OPTIONS --output "stage/$t/jre"
    else
        "$JLINK" --module-path "$mods:out" --add-modules "$MODULES" $JLINK_OPTIONS --output "stage/$t/jre"
    fi
    idx=$((idx + 1))
done

rm -rf out
popd

# Helper to populate lib/ with shaded JAR, optional seed-data, and generated .ini
populate_lib_dir() {
    local lib_dir="$1"
    local platform="$2" # linux | macos | windows
    local ini_name="$3"

    mkdir -p "$lib_dir"
    cp "$ENGINE_JAR" "$lib_dir/$ENGINE_JAR_NAME"

    local splash_opt_unix=""
    local splash_opt_win=""
    if [ -n "$SPLASH_PNG" ] && [ -f "$SPLASH_PNG" ]; then
        cp "$SPLASH_PNG" "$lib_dir/splash.png"
        if [ -n "$SPLASH_PNG_2X" ] && [ -f "$SPLASH_PNG_2X" ]; then
            cp "$SPLASH_PNG_2X" "$lib_dir/splash@2x.png"
        fi
        splash_opt_unix=" -splash:lib/splash.png"
        splash_opt_win=" -splash:lib\\splash.png"
    fi

    local seed_props=""
    if [ -n "$SEED_DIR" ]; then
        mkdir -p "$lib_dir/seed-data"
        cp -R "$SEED_DIR"/. "$lib_dir/seed-data/"
        seed_props=" -Ddatasheet.seed.dir=lib/seed-data -Ddatasheet.bootstrap.demo=false"
    fi

    local app_props=""
    if [ -n "$APP_ID" ]; then
        app_props=" -Ddatasheet.standalone.app=\"$APP_ID\""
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
            printf 'jre/bin/java%s --enable-native-access=ALL-UNNAMED -Ddatasheet.packaged=true -Ddatasheet.app.name="%s"%s%s%s -cp "lib/*" org.reldb.datasheet.Datasheet%s\n' \
                "$splash_opt_unix" "$APP_NAME" "$seed_props" "$app_props" "$extra_jvm" "$extra_args" > "$lib_dir/$ini_name"
            ;;
        macos)
            printf 'jre/bin/java%s --enable-native-access=ALL-UNNAMED -Ddatasheet.packaged=true -Ddatasheet.app.name="%s" -Dapple.awt.UIElement=false -Xdock:name="%s" -Xdock:icon=../Resources/DatasheetAppIcon.icns%s%s%s -cp "lib/*" org.reldb.datasheet.Datasheet%s\n' \
                "$splash_opt_unix" "$APP_NAME" "$APP_NAME" "$seed_props" "$app_props" "$extra_jvm" "$extra_args" > "$lib_dir/$ini_name"
            ;;
        windows)
            printf 'jre\\bin\\java%s --enable-native-access=ALL-UNNAMED -Ddatasheet.packaged=true -Ddatasheet.app.name="%s" -Dfile.encoding=UTF-8%s%s%s -cp "lib\\*" org.reldb.datasheet.Datasheet%s' \
                "$splash_opt_win" "$APP_NAME" "$seed_props" "$app_props" "$extra_jvm" "$extra_args" > "$lib_dir/$ini_name"
            ;;
    esac
}

#
# Desktop / Launchable Application Packages
#

copy_package_docs() {
    local pkg_root="$1"
    mkdir -p "$pkg_root/doc"
    cp doc/* "$pkg_root/doc/"
    cp doc/LICENSE "$pkg_root/"
    if [ -f "$REPO_ROOT/THIRD-PARTY-NOTICES.txt" ]; then
        cp "$REPO_ROOT/THIRD-PARTY-NOTICES.txt" "$pkg_root/"
        cp "$REPO_ROOT/THIRD-PARTY-NOTICES.txt" "$pkg_root/doc/"
    fi
    if [ -d "$REPO_ROOT/licenses" ]; then
        mkdir -p "$pkg_root/doc/licenses"
        cp "$REPO_ROOT/licenses/"*.txt "$pkg_root/doc/licenses/"
    fi
}

MACOS_BIN_BUILT="false"

package_desktop_macos() {
    local target="$1"
    echo "---------------------- Datasheet package ($target) ----------------------"
    local targetBase="$PROD_DIR/stage/$target"
    local appBundle="$targetBase/${APP_NAME}.app"
    local binDir="$appBundle/Contents/MacOS"
    local appContents="$appBundle/Contents/app"
    rm -rf "$targetBase"
    mkdir -p "$targetBase"
    cp -R nativeLaunchers/binaries/MacOS/Datasheet.app "$appBundle"
    rm -f "$binDir/README.txt" "$binDir/README.md"
    mkdir -p "$appContents"

    if [ "$HOST_OS" = "Darwin" ] && [ "$MACOS_BIN_BUILT" != "true" ]; then
        make -C nativeLaunchers/binaries/MacOS/launchBinSrc
        MACOS_BIN_BUILT="true"
    fi
    local macBin="nativeLaunchers/binaries/MacOS/launchBinSrc/Datasheet"
    if [ -f "$macBin" ]; then
        cp "$macBin" "$binDir/$APP_NAME"
        chmod +x "$binDir/$APP_NAME"
    else
        echo "  Warning: macOS native launcher binary not found at $macBin; creating shell launcher fallback."
        {
            cat <<'EOF'
#!/bin/sh
DIR="$(cd "$(dirname "$0")/../app" && pwd)"
cd "$DIR" || exit 1
SUPPRESS_SPLASH=false
case "$(printf '%s' "${DATASHEET_OPEN_BROWSER:-}" | tr '[:upper:]' '[:lower:]')" in false) SUPPRESS_SPLASH=true ;; esac
case "$(printf '%s' "${DATASHEET_MCP_STDIO:-}" | tr '[:upper:]' '[:lower:]')" in true) SUPPRESS_SPLASH=true ;; esac
case "$(printf '%s' "${DATASHEET_SPLASH:-}" | tr '[:upper:]' '[:lower:]')" in false) SUPPRESS_SPLASH=true ;; esac
for arg in "$@"; do
  case "$(printf '%s' "$arg" | tr '[:upper:]' '[:lower:]')" in
    --noopen|--no-open|--no-splash|--nosplash|--mcp-stdio|--version|-v|--help|-h|"-?") SUPPRESS_SPLASH=true ;;
  esac
done
EOF
            printf 'if [ "$SUPPRESS_SPLASH" != "true" ] && [ -f "lib/splash.png" ]; then\n'
            printf '  set -- "-splash:lib/splash.png" "$@"\nfi\n'
            printf 'exec jre/bin/java --enable-native-access=ALL-UNNAMED -Ddatasheet.packaged=true -Ddatasheet.app.name=%q -Dapple.awt.UIElement=false -Xdock:name=%q -Xdock:icon=../Resources/DatasheetAppIcon.icns' "$APP_NAME" "$APP_NAME"
            if [ -n "$SEED_DIR" ]; then
                printf ' -Ddatasheet.seed.dir=lib/seed-data -Ddatasheet.bootstrap.demo=false'
            fi
            if [ -n "$APP_ID" ]; then
                printf ' -Ddatasheet.standalone.app=%q' "$APP_ID"
            fi
            if [ -n "$JVM_OPTS" ]; then
                printf ' %s' "$JVM_OPTS"
            fi
            printf ' -cp "lib/*" org.reldb.datasheet.Datasheet'
            if [ -n "$APP_ARGS" ]; then
                printf ' %s' "$APP_ARGS"
            fi
            printf ' "$@"\n'
        } > "$binDir/$APP_NAME"
        chmod +x "$binDir/$APP_NAME"
    fi

    if [ -n "$ICON_ICNS" ] && [ -f "$ICON_ICNS" ]; then
        cp "$ICON_ICNS" "$appBundle/Contents/Resources/DatasheetAppIcon.icns"
    fi

    local plist_short_ver
    plist_short_ver="$(printf '%s' "$APP_VERSION" | sed -E 's/[-+].*$//')"
    python3 - "$appBundle/Contents/Info.plist" "$APP_NAME" "$BUNDLE_ID" "$plist_short_ver" "$APP_VERSION" <<'PY'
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

    copy_package_docs "$appContents"
    cp -R "MakeJRE/stage/$target/jre" "$appContents/jre"
    chmod +x "$appContents/jre/bin/"*
    populate_lib_dir "$appContents/lib" "macos" "${APP_NAME}.ini"

    if command -v codesign >/dev/null 2>&1; then
        codesign --force --deep --sign - "$appBundle"
    fi

    if [ "$NO_DMG" != "true" ] && { [ -x /usr/sbin/diskutil ] || [ -x /usr/bin/hdiutil ]; }; then
        cp OSXPackager/Background.png OSXPackager/Package.command "$targetBase/"
        pushd "$targetBase"
        ./Package.command "$APP_VERSION" "$APP_NAME" "$target"
        mv ./*.dmg "$PROD_DIR/"
        rm -f Background.png Package.command
        popd
    else
        pushd "$targetBase"
        tar cfz "$PROD_DIR/${SAFE_APP_SLUG}-${APP_VERSION}-${target}.tar.gz" "${APP_NAME}.app"
        popd
    fi
}

package_desktop_linux() {
    local target="$1"
    local arch
    arch="$(target_arch "$target")"
    echo "---------------------- Datasheet package ($target) ----------------------"
    local targetBase="$PROD_DIR/stage/$target"
    local pkgDir="$targetBase/$SAFE_APP_SLUG"
    rm -rf "$targetBase"
    mkdir -p "$pkgDir/doc"
    cp -R "MakeJRE/stage/$target/jre" "$pkgDir/jre"
    chmod +x "$pkgDir/jre/bin/"*

    local linuxBin=""
    case "$target" in
        linux-musl-*)
            echo "  Using POSIX shell launcher for musl target $target."
            ;;
        linux-*)
            local candidate="nativeLaunchers/binaries/Linux/${arch}/Datasheet"
            if [ "$HOST_TARGET" = "$target" ] && command -v g++ >/dev/null 2>&1; then
                make -C nativeLaunchers/binaries/Linux "ARCH=$arch"
            elif [ "$HOST_OS" = "Linux" ]; then
                if [ "$arch" = "aarch64" ] && command -v aarch64-linux-gnu-g++ >/dev/null 2>&1; then
                    make -C nativeLaunchers/binaries/Linux "ARCH=$arch"
                elif [ "$arch" = "x64" ] && command -v x86_64-linux-gnu-g++ >/dev/null 2>&1; then
                    make -C nativeLaunchers/binaries/Linux "ARCH=$arch"
                fi
            fi
            if [ -f "$candidate" ]; then
                linuxBin="$candidate"
            fi
            ;;
    esac

    if [ -n "$linuxBin" ] && [ -f "$linuxBin" ]; then
        cp "$linuxBin" "$pkgDir/$SAFE_APP_SLUG"
        chmod +x "$pkgDir/$SAFE_APP_SLUG"
    else
        if [ "${target#linux-musl-}" = "$target" ]; then
            echo "  Prebuilt Linux launcher binary for $arch not found; creating shell launcher fallback."
        fi
        {
            cat <<'EOF'
#!/bin/sh
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR" || exit 1
SUPPRESS_SPLASH=false
case "$(printf '%s' "${DATASHEET_OPEN_BROWSER:-}" | tr '[:upper:]' '[:lower:]')" in false) SUPPRESS_SPLASH=true ;; esac
case "$(printf '%s' "${DATASHEET_MCP_STDIO:-}" | tr '[:upper:]' '[:lower:]')" in true) SUPPRESS_SPLASH=true ;; esac
case "$(printf '%s' "${DATASHEET_SPLASH:-}" | tr '[:upper:]' '[:lower:]')" in false) SUPPRESS_SPLASH=true ;; esac
for arg in "$@"; do
  case "$(printf '%s' "$arg" | tr '[:upper:]' '[:lower:]')" in
    --noopen|--no-open|--no-splash|--nosplash|--mcp-stdio|--version|-v|--help|-h|"-?") SUPPRESS_SPLASH=true ;;
  esac
done
EOF
            printf 'if [ "$SUPPRESS_SPLASH" != "true" ] && [ -f "lib/splash.png" ]; then\n'
            printf '  set -- "-splash:lib/splash.png" "$@"\nfi\n'
            printf 'exec jre/bin/java --enable-native-access=ALL-UNNAMED -Ddatasheet.packaged=true -Ddatasheet.app.name=%q' "$APP_NAME"
            if [ -n "$SEED_DIR" ]; then
                printf ' -Ddatasheet.seed.dir=lib/seed-data -Ddatasheet.bootstrap.demo=false'
            fi
            if [ -n "$APP_ID" ]; then
                printf ' -Ddatasheet.standalone.app=%q' "$APP_ID"
            fi
            if [ -n "$JVM_OPTS" ]; then
                printf ' %s' "$JVM_OPTS"
            fi
            printf ' -cp "lib/*" org.reldb.datasheet.Datasheet'
            if [ -n "$APP_ARGS" ]; then
                printf ' %s' "$APP_ARGS"
            fi
            printf ' "$@"\n'
        } > "$pkgDir/$SAFE_APP_SLUG"
        chmod +x "$pkgDir/$SAFE_APP_SLUG"
    fi

    copy_package_docs "$pkgDir"
    populate_lib_dir "$pkgDir/lib" "linux" "${SAFE_APP_SLUG}.ini"
    pushd "$targetBase"
    tar cfz "$PROD_DIR/${SAFE_APP_SLUG}-${APP_VERSION}-${target}.tar.gz" "$SAFE_APP_SLUG"
    popd
}

package_desktop_windows() {
    local target="$1"
    local arch
    arch="$(target_arch "$target")"
    local win_arch="x64"
    local mingw_cxx="x86_64-w64-mingw32-g++"
    if [ "$arch" = "aarch64" ]; then
        win_arch="arm64"
        mingw_cxx="aarch64-w64-mingw32-g++"
    fi

    echo "---------------------- Datasheet package ($target) ----------------------"
    local targetBase="$PROD_DIR/stage/$target"
    local pkgDir="$targetBase/$SAFE_APP_SLUG"
    rm -rf "$targetBase"
    mkdir -p "$pkgDir/doc"
    cp -R "MakeJRE/stage/$target/jre" "$pkgDir/jre"

    local winExe=""
    local nativeCandidate="nativeLaunchers/binaries/Windows/${win_arch}/Release/Datasheet.exe"

    if [ -n "$ICON_ICO" ] && [ -f "$ICON_ICO" ]; then
        cp "$ICON_ICO" "$pkgDir/DatasheetAppIcon.ico"
        if command -v "$mingw_cxx" >/dev/null 2>&1; then
            TEMP_WIN_BUILD_DIR="$(mktemp -d)"
            cp -R nativeLaunchers/binaries/Windows/. "$TEMP_WIN_BUILD_DIR/"
            cp "$ICON_ICO" "$TEMP_WIN_BUILD_DIR/Datasheet/DatasheetAppIcon.ico"
            make -C "$TEMP_WIN_BUILD_DIR" -f Makefile.mingw "ARCH=$win_arch"
            winExe="$TEMP_WIN_BUILD_DIR/${win_arch}/Release/Datasheet.exe"
        fi
    elif [ -f "$nativeCandidate" ]; then
        winExe="$nativeCandidate"
    elif command -v "$mingw_cxx" >/dev/null 2>&1; then
        make -C nativeLaunchers/binaries/Windows -f Makefile.mingw "ARCH=$win_arch"
        winExe="$nativeCandidate"
    fi

    # On windows-aarch64, fall back to the x64 stub if no native arm64 binary/toolchain is available
    if [ -z "$winExe" ] && [ "$target" = "windows-aarch64" ]; then
        local x64Candidate="nativeLaunchers/binaries/Windows/x64/Release/Datasheet.exe"
        if [ -n "$ICON_ICO" ] && [ -f "$ICON_ICO" ] && command -v x86_64-w64-mingw32-g++ >/dev/null 2>&1; then
            if [ -n "${TEMP_WIN_BUILD_DIR:-}" ] && [ -d "$TEMP_WIN_BUILD_DIR" ]; then
                rm -rf "$TEMP_WIN_BUILD_DIR"
            fi
            TEMP_WIN_BUILD_DIR="$(mktemp -d)"
            cp -R nativeLaunchers/binaries/Windows/. "$TEMP_WIN_BUILD_DIR/"
            cp "$ICON_ICO" "$TEMP_WIN_BUILD_DIR/Datasheet/DatasheetAppIcon.ico"
            make -C "$TEMP_WIN_BUILD_DIR" -f Makefile.mingw "ARCH=x64"
            winExe="$TEMP_WIN_BUILD_DIR/x64/Release/Datasheet.exe"
        elif [ -f "$x64Candidate" ]; then
            winExe="$x64Candidate"
        elif command -v x86_64-w64-mingw32-g++ >/dev/null 2>&1; then
            make -C nativeLaunchers/binaries/Windows -f Makefile.mingw "ARCH=x64"
            winExe="$x64Candidate"
        fi
        if [ -n "$winExe" ] && [ -f "$winExe" ]; then
            echo "  Info: No native Windows arm64 launcher found; using x64 stub (emulated on Windows 11 ARM64, spawns native aarch64 JRE)."
        fi
    fi

    if [ -n "$winExe" ] && [ -f "$winExe" ]; then
        cp "$winExe" "$pkgDir/${SAFE_APP_SLUG}.exe"
    else
        echo "  Prebuilt Windows launcher .exe not found for $target; creating .cmd launcher fallback."
        cat > "$pkgDir/${SAFE_APP_SLUG}.cmd" <<EOF
@echo off
setlocal
cd /d "%~dp0"
set /p CMDLINE=<"lib\\${SAFE_APP_SLUG}.ini"
set "SUPPRESS_SPLASH=0"
if /i "%DATASHEET_OPEN_BROWSER%"=="false" set "SUPPRESS_SPLASH=1"
if /i "%DATASHEET_MCP_STDIO%"=="true" set "SUPPRESS_SPLASH=1"
if /i "%DATASHEET_SPLASH%"=="false" set "SUPPRESS_SPLASH=1"
for %%A in (%*) do (
  if /i "%%~A"=="--noopen" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="--no-open" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="--no-splash" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="--nosplash" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="--mcp-stdio" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="--version" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="-V" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="--help" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="-h" set "SUPPRESS_SPLASH=1"
  if /i "%%~A"=="-?" set "SUPPRESS_SPLASH=1"
)
if "%SUPPRESS_SPLASH%"=="1" set "CMDLINE=%CMDLINE: -splash:lib\splash.png=%"
%CMDLINE% %*
EOF
    fi
    if [ -n "${TEMP_WIN_BUILD_DIR:-}" ] && [ -d "$TEMP_WIN_BUILD_DIR" ]; then
        rm -rf "$TEMP_WIN_BUILD_DIR"
        TEMP_WIN_BUILD_DIR=""
    fi

    copy_package_docs "$pkgDir"
    populate_lib_dir "$pkgDir/lib" "windows" "${SAFE_APP_SLUG}.ini"
    pushd "$targetBase"
    zip -q9r "$PROD_DIR/${SAFE_APP_SLUG}-${APP_VERSION}-${target}.zip" "$SAFE_APP_SLUG"
    popd
}

for t in "${ACTIVE_TARGETS[@]}"; do
    case "$(target_os_family "$t")" in
        macos) package_desktop_macos "$t" ;;
        linux) package_desktop_linux "$t" ;;
        windows) package_desktop_windows "$t" ;;
    esac
done

#
# Standalone Server / CLI Packages
#

echo "Preparing libraries for standalone server packaging..."
SERVER_STAGE="$PROD_DIR/stage/server_common"
mkdir -p "$SERVER_STAGE/lib"
cp "$ENGINE_JAR" "$SERVER_STAGE/lib/$ENGINE_JAR_NAME"
if [ -n "$SEED_DIR" ]; then
    mkdir -p "$SERVER_STAGE/lib/seed-data"
    cp -R "$SEED_DIR"/. "$SERVER_STAGE/lib/seed-data/"
fi

SERVER_DIR="$PROD_DIR/StandAloneServer"
mkdir -p "$SERVER_DIR"

package_server_unix() {
    local target="$1"
    local launcher_subdir="$2"
    local stage="$PROD_DIR/stage/server_${target}"

    echo "---------------------- Standalone Server package ($target) ----------------------"
    rm -rf "$stage"
    mkdir -p "$stage/doc"
    cp -R "$SERVER_STAGE/lib" "$stage/lib"
    cp -R "MakeJRE/stage/$target/jre" "$stage/jre"
    chmod +x "$stage/jre/bin/"*
    copy_package_docs "$stage"
    cp "nativeLaunchers/DatasheetServer/$launcher_subdir/"*.sh "$stage/"
    chmod +x "$stage/"*.sh
    if [ -d "$REPO_ROOT/scripts" ]; then
        mkdir -p "$stage/scripts"
        cp "$REPO_ROOT/scripts/"*.sh "$stage/scripts/"
        cp "$REPO_ROOT/scripts/README.md" "$stage/scripts/"
        chmod +x "$stage/scripts/"*.sh
    fi

    local server_args=""
    if [ -n "$SEED_DIR" ]; then
        server_args="${server_args} --seed-dir lib/seed-data --no-bootstrap"
    fi
    if [ -n "$APP_ID" ]; then
        server_args="${server_args} --app $APP_ID"
    fi
    if [ -n "$server_args" ]; then
        python3 - "$server_args" "$stage/"*.sh <<'PY'
import sys
extra = sys.argv[1]
needle = "org.reldb.datasheet.Datasheet"
for path in sys.argv[2:]:
    with open(path, "r", encoding="utf-8") as f:
        text = f.read()
    text = text.replace(needle, needle + extra)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
PY
    fi

    pushd "$stage"
    tar cfz "$SERVER_DIR/${SAFE_APP_SLUG}-${APP_VERSION}-${target}-server.tar.gz" ./*
    popd
    rm -rf "$stage"
}

package_server_windows() {
    local target="$1"
    local stage="$PROD_DIR/stage/server_${target}"

    echo "---------------------- Standalone Server package ($target) ----------------------"
    rm -rf "$stage"
    mkdir -p "$stage/doc"
    cp -R "$SERVER_STAGE/lib" "$stage/lib"
    cp -R "MakeJRE/stage/$target/jre" "$stage/jre"
    copy_package_docs "$stage"
    cp nativeLaunchers/DatasheetServer/Windows/*.cmd "$stage/"
    if [ -d "$REPO_ROOT/scripts" ]; then
        mkdir -p "$stage/scripts"
        cp "$REPO_ROOT/scripts/"*.ps1 "$stage/scripts/"
        cp "$REPO_ROOT/scripts/README.md" "$stage/scripts/"
    fi

    local win_server_args=""
    if [ -n "$SEED_DIR" ]; then
        win_server_args="${win_server_args} --seed-dir lib\\seed-data --no-bootstrap"
    fi
    if [ -n "$APP_ID" ]; then
        win_server_args="${win_server_args} --app $APP_ID"
    fi
    if [ -n "$win_server_args" ]; then
        python3 - "$win_server_args" "$stage/"*.cmd <<'PY'
import sys
extra = sys.argv[1]
needle = "org.reldb.datasheet.Datasheet"
for path in sys.argv[2:]:
    with open(path, "r", encoding="utf-8") as f:
        text = f.read()
    text = text.replace(needle, needle + extra)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
PY
    fi

    pushd "$stage"
    zip -q9r "$SERVER_DIR/${SAFE_APP_SLUG}-${APP_VERSION}-${target}-server.zip" ./*
    popd
    rm -rf "$stage"
}

for t in "${ACTIVE_TARGETS[@]}"; do
    case "$(target_os_family "$t")" in
        macos) package_server_unix "$t" "MacOS" ;;
        linux) package_server_unix "$t" "Linux" ;;
        windows) package_server_windows "$t" ;;
    esac
done

# Ancillary docs
cp doc/LICENSE doc/README.md "$PROD_DIR/"
if [ -f "$REPO_ROOT/THIRD-PARTY-NOTICES.txt" ]; then
    cp "$REPO_ROOT/THIRD-PARTY-NOTICES.txt" "$PROD_DIR/"
fi

# Cleanup temporary staging directories
echo "Cleanup..."
rm -rf "$PROD_DIR/stage" MakeJRE/stage MakeJRE/out

echo "*** Done. Output in $PROD_DIR ***"
ls -lh "$PROD_DIR"
echo "*** StandAloneServer artifacts ***"
ls -lh "$SERVER_DIR"
