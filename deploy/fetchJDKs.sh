#!/bin/bash

# Downloads and verifies Eclipse Temurin JDK binaries from the Adoptium v3 API
# (with JEP 493 separate jmods support and Azul Zulu Community fallback when
# Adoptium has no asset for a target, e.g. windows-aarch64 on JDK 25)
# into ~/Documents/OpenJDKs/<os>-<arch>/ (or --openjdks-dir).
#
# Default targets: macos-aarch64, macos-x64, linux-x64, linux-aarch64,
#                  windows-x64, windows-aarch64
# Optional targets: linux-musl-x64, linux-musl-aarch64

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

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

DEFAULT_FEATURE_VERSION="$(read_pom_java_release)"
if [ -z "$DEFAULT_FEATURE_VERSION" ]; then
    DEFAULT_FEATURE_VERSION="25"
fi

OPENJDKS_DIR="${JRE_DIR:-$HOME/Documents/OpenJDKs}"
FEATURE_VERSION="${JAVA_FEATURE_VERSION:-$DEFAULT_FEATURE_VERSION}"
TARGETS="default"
JMODS_ONLY="false"
FORCE="false"
LIST_ONLY="false"
PARALLEL="3"

usage() {
    cat <<EOF
Usage: $(basename "$0") [options]

Downloads Eclipse Temurin JDK binaries via the Adoptium v3 API (handling
JEP 493 separate jmods archives automatically and falling back to Azul Zulu
Community JDK when Adoptium has no asset for a target) and extracts them under
<openjdks-dir>/<os>-<arch>/ for cross-platform jlink builds.

Options:
  --openjdks-dir <path>      Destination directory (default: $OPENJDKS_DIR)
  --feature-version <n>      JDK feature version (default: $FEATURE_VERSION)
  --targets <list>           Targets to fetch: default (6 core targets),
                             all (core 6 + linux-musl-*), host, or
                             comma-separated targets/aliases (default: default)
  --jmods-only               Keep only jmods/ and release for non-host targets
                             (host target always keeps the full JDK)
  --force                    Re-download even if already up to date
  --list                     List latest matching Adoptium releases and exit
  --parallel <n>             Maximum concurrent downloads (default: 3)
  -h, --help                 Show this help message

Core targets:
  macos-aarch64, macos-x64, linux-x64, linux-aarch64, windows-x64, windows-aarch64

Optional targets:
  linux-musl-x64, linux-musl-aarch64
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --openjdks-dir)
            if [ $# -lt 2 ]; then echo "Error: --openjdks-dir requires a value" >&2; exit 2; fi
            OPENJDKS_DIR="$2"; shift 2 ;;
        --feature-version)
            if [ $# -lt 2 ]; then echo "Error: --feature-version requires a value" >&2; exit 2; fi
            FEATURE_VERSION="$2"; shift 2 ;;
        --targets)
            if [ $# -lt 2 ]; then echo "Error: --targets requires a value" >&2; exit 2; fi
            TARGETS="$2"; shift 2 ;;
        --jmods-only) JMODS_ONLY="true"; shift ;;
        --force) FORCE="true"; shift ;;
        --list) LIST_ONLY="true"; shift ;;
        --parallel)
            if [ $# -lt 2 ]; then echo "Error: --parallel requires a value" >&2; exit 2; fi
            PARALLEL="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

case "$FEATURE_VERSION" in
    ''|*[!0-9]*)
        echo "Error: --feature-version must be a positive integer: $FEATURE_VERSION" >&2
        exit 2
        ;;
esac

case "$PARALLEL" in
    ''|*[!0-9]*|0)
        echo "Error: --parallel must be a positive integer: $PARALLEL" >&2
        exit 2
        ;;
esac

if ! command -v python3 >/dev/null 2>&1; then
    echo "Error: python3 is required." >&2
    exit 1
fi

CURL_BIN="/usr/bin/curl"
if [ ! -x "$CURL_BIN" ]; then
    if command -v curl >/dev/null 2>&1; then
        CURL_BIN="$(command -v curl)"
    else
        echo "Error: curl is required." >&2
        exit 1
    fi
fi

exec python3 - "$OPENJDKS_DIR" "$FEATURE_VERSION" "$TARGETS" "$JMODS_ONLY" "$FORCE" "$LIST_ONLY" "$PARALLEL" "$CURL_BIN" <<'PY'
import concurrent.futures
import glob
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import threading
import uuid
import zipfile
from typing import Dict, List, Optional, Tuple

DEFAULT_TARGETS = [
    "macos-aarch64",
    "macos-x64",
    "linux-x64",
    "linux-aarch64",
    "windows-x64",
    "windows-aarch64",
]

OPTIONAL_TARGETS = [
    "linux-musl-x64",
    "linux-musl-aarch64",
]

ALL_TARGETS = DEFAULT_TARGETS + OPTIONAL_TARGETS

TARGET_TO_ADOPTIUM = {
    "macos-aarch64": ("mac", "aarch64"),
    "macos-x64": ("mac", "x64"),
    "linux-x64": ("linux", "x64"),
    "linux-aarch64": ("linux", "aarch64"),
    "windows-x64": ("windows", "x64"),
    "windows-aarch64": ("windows", "aarch64"),
    "linux-musl-x64": ("alpine-linux", "x64"),
    "linux-musl-aarch64": ("alpine-linux", "aarch64"),
}

TARGET_TO_ZULU = {
    "macos-aarch64": ("macos", "aarch64", "tar.gz", None),
    "macos-x64": ("macos", "x64", "tar.gz", None),
    "linux-x64": ("linux", "x64", "tar.gz", "glibc"),
    "linux-aarch64": ("linux", "aarch64", "tar.gz", "glibc"),
    "windows-x64": ("windows", "x64", "zip", None),
    "windows-aarch64": ("windows", "aarch64", "zip", None),
    "linux-musl-x64": ("linux", "x64", "tar.gz", "musl"),
    "linux-musl-aarch64": ("linux", "aarch64", "tar.gz", "musl"),
}

TARGET_RELEASE_META = {
    "macos-aarch64": ("Darwin", "aarch64", None),
    "macos-x64": ("Darwin", "x86_64", None),
    "linux-x64": ("Linux", "amd64", "gnu"),
    "linux-aarch64": ("Linux", "aarch64", "gnu"),
    "linux-musl-x64": ("Linux", "amd64", "musl"),
    "linux-musl-aarch64": ("Linux", "aarch64", "musl"),
    "windows-x64": ("Windows", "amd64", None),
    "windows-aarch64": ("Windows", "aarch64", None),
}

METADATA_FILENAME = ".adoptium-release.json"


def detect_host_target() -> str:
    sys_name = platform.system().lower()
    if sys_name == "darwin":
        os_name = "macos"
    elif sys_name == "linux":
        os_name = "linux"
        try:
            proc = subprocess.run(
                ["ldd", "--version"],
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                check=False,
            )
            if "musl" in (proc.stdout or "").lower():
                os_name = "linux-musl"
        except OSError:
            pass
        if os_name == "linux" and glob.glob("/lib/ld-musl-*.so*"):
            os_name = "linux-musl"
    elif sys_name.startswith(("mingw", "msys", "cygwin", "windows")):
        os_name = "windows"
    else:
        os_name = sys_name

    machine = platform.machine().lower()
    if machine in ("arm64", "aarch64"):
        arch = "aarch64"
    elif machine in ("x86_64", "amd64", "x64"):
        arch = "x64"
    else:
        arch = machine

    return f"{os_name}-{arch}"


def normalize_target(raw: str, host_target: str) -> str:
    t = raw.strip().lower()
    if t == "host":
        return host_target

    if t.startswith("osx-"):
        t = "macos-" + t[len("osx-"):]
    elif t.startswith("darwin-"):
        t = "macos-" + t[len("darwin-"):]
    elif t.startswith("win-"):
        t = "windows-" + t[len("win-"):]
    elif t.startswith("alpine-linux-"):
        t = "linux-musl-" + t[len("alpine-linux-"):]
    elif t.startswith("alpine-"):
        t = "linux-musl-" + t[len("alpine-"):]

    if t.endswith("-arm64"):
        t = t[:-len("-arm64")] + "-aarch64"
    elif t.endswith("-x86_64"):
        t = t[:-len("-x86_64")] + "-x64"
    elif t.endswith("-amd64"):
        t = t[:-len("-amd64")] + "-x64"

    if t not in TARGET_TO_ADOPTIUM:
        raise ValueError(
            f"Unknown target '{raw}' (normalized: '{t}'). "
            f"Valid targets: {', '.join(ALL_TARGETS)}"
        )
    return t


def expand_targets(spec: str, host_target: str) -> List[str]:
    result: List[str] = []
    seen = set()

    def add(item: str) -> None:
        if item not in seen:
            seen.add(item)
            result.append(item)

    for raw_part in spec.split(","):
        part = raw_part.strip()
        if not part:
            continue
        low = part.lower()
        if low == "default":
            for t in DEFAULT_TARGETS:
                add(t)
        elif low == "all":
            for t in ALL_TARGETS:
                add(t)
        elif low == "host":
            if host_target not in TARGET_TO_ADOPTIUM:
                raise ValueError(f"Detected host target '{host_target}' is not supported by Adoptium mapping.")
            add(host_target)
        else:
            add(normalize_target(part, host_target))

    if not result:
        raise ValueError("No valid targets specified.")
    return result


def human_size(num_bytes: int) -> str:
    mb = float(num_bytes) / (1024.0 * 1024.0)
    return f"{mb:.1f} MB"


def find_jmods_dir(base_dir: str) -> Optional[str]:
    for root, dirs, _files in os.walk(base_dir):
        if "jmods" in dirs:
            candidate = os.path.join(root, "jmods")
            if os.path.isfile(os.path.join(candidate, "java.base.jmod")):
                return candidate
        # Keep search shallow to avoid scanning large trees needlessly
        rel = os.path.relpath(root, base_dir)
        depth = 0 if rel == "." else rel.count(os.sep) + 1
        if depth >= 4:
            dirs[:] = []
    return None


def find_jmod_files_dir(base_dir: str) -> Optional[str]:
    """Locate any directory containing java.base.jmod (handles JEP 493 *-jmods/ archives)."""
    for root, dirs, files in os.walk(base_dir):
        if "java.base.jmod" in files:
            return root
        rel = os.path.relpath(root, base_dir)
        depth = 0 if rel == "." else rel.count(os.sep) + 1
        if depth >= 4:
            dirs[:] = []
    return None


def find_jdk_home_in_extracted(base_dir: str) -> Optional[str]:
    for root, dirs, _files in os.walk(base_dir):
        if "bin" in dirs:
            for rel_bin in (os.path.join("bin", "javac"), os.path.join("bin", "javac.exe")):
                path = os.path.join(root, rel_bin)
                if os.path.isfile(path) and (rel_bin.endswith(".exe") or os.access(path, os.X_OK)):
                    return root
        rel = os.path.relpath(root, base_dir)
        depth = 0 if rel == "." else rel.count(os.sep) + 1
        if depth >= 4:
            dirs[:] = []
    return None


def extract_java_version_from_release(release_name: str) -> str:
    m = re.search(r"jdk-([0-9][0-9.]*)", release_name)
    if m:
        return m.group(1)
    m2 = re.search(r"([0-9]+(?:\.[0-9]+)*)", release_name)
    return m2.group(1) if m2 else release_name


def write_synthetic_release_file(dest_jdk_dir: str, target: str, release_name: str, vendor: str) -> None:
    os_name, os_arch, libc = TARGET_RELEASE_META[target]
    java_ver = extract_java_version_from_release(release_name)
    implementor = "Eclipse Adoptium" if vendor == "eclipse" else "Azul Systems, Inc." if vendor == "zulu" else vendor
    lines = [
        f'IMPLEMENTOR="{implementor}"',
        f'JAVA_VERSION="{java_ver}"',
        f'JAVA_RUNTIME_VERSION="{release_name}"',
        f'OS_NAME="{os_name}"',
        f'OS_ARCH="{os_arch}"',
    ]
    if libc:
        lines.append(f'LIBC="{libc}"')
    with open(os.path.join(dest_jdk_dir, "release"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def compute_effective_plan(asset: dict, mode: str) -> Tuple[str, str, str, int]:
    jmods_asset = asset.get("jmods_asset")
    if mode == "jmods-only" and jmods_asset:
        return (
            jmods_asset["checksum"],
            "",
            jmods_asset["name"],
            int(jmods_asset["size"]),
        )
    if mode == "full":
        jmods_sha = jmods_asset["checksum"] if jmods_asset else ""
        total_size = int(asset["size"]) + (int(jmods_asset["size"]) if jmods_asset else 0)
        return asset["checksum"], jmods_sha, asset["name"], total_size
    return asset["checksum"], "", asset["name"], int(asset["size"])


def has_jlink_binary(jdk_home: str) -> bool:
    for rel in (os.path.join("bin", "jlink"), os.path.join("bin", "jlink.exe")):
        path = os.path.join(jdk_home, rel)
        if os.path.isfile(path) and (rel.endswith(".exe") or os.access(path, os.X_OK)):
            return True
    return False


def check_target_status(
    openjdks_dir: str,
    target: str,
    release_name: str,
    vendor: str,
    checksum: str,
    jmods_checksum: str,
    required_mode: str,
    is_host: bool,
) -> Tuple[bool, str]:
    target_dir = os.path.join(openjdks_dir, target)
    meta_path = os.path.join(target_dir, METADATA_FILENAME)
    if not os.path.isfile(meta_path):
        return False, "missing"

    try:
        with open(meta_path, "r", encoding="utf-8") as f:
            meta = json.load(f)
    except Exception:
        return False, "corrupt metadata"

    installed_rel = str(meta.get("release_name") or "")
    installed_vendor = str(meta.get("vendor") or "eclipse")
    installed_sha = str(meta.get("checksum") or "").lower()
    installed_jmods_sha = str(meta.get("jmods_checksum") or "").lower()
    installed_mode = str(meta.get("mode") or "")

    if (
        installed_rel != release_name
        or installed_vendor != vendor
        or installed_sha != checksum.lower()
        or installed_jmods_sha != jmods_checksum.lower()
    ):
        if installed_rel:
            return False, f"update {installed_rel} -> {release_name}"
        return False, "outdated"

    if required_mode == "full" and installed_mode != "full":
        return False, f"mode {installed_mode} -> full"

    jmods_dir = find_jmods_dir(target_dir)
    if not jmods_dir:
        return False, "missing jmods"

    if is_host and required_mode == "full":
        jdk_home = os.path.dirname(jmods_dir)
        if not has_jlink_binary(jdk_home):
            return False, "missing jlink"

    return True, f"up to date ({installed_rel}, {installed_mode})"


def fetch_jmods_assets(curl_bin: str, feature_version: str) -> Dict[Tuple[str, str], dict]:
    url = (
        f"https://api.adoptium.net/v3/assets/latest/{feature_version}/hotspot"
        f"?image_type=jmods&vendor=eclipse"
    )
    proc = subprocess.run(
        [curl_bin, "-fsSL", "--proto", "=https", "--tlsv1.2", "--connect-timeout", "30", "--max-time", "120", "--retry", "2", "--retry-delay", "2", url],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        return {}

    try:
        items = json.loads(proc.stdout)
    except json.JSONDecodeError:
        return {}

    assets: Dict[Tuple[str, str], dict] = {}
    for item in items:
        binary = item.get("binary") or {}
        if binary.get("heap_size") != "normal":
            continue
        if binary.get("image_type") != "jmods":
            continue
        os_name = binary.get("os")
        arch = binary.get("architecture")
        pkg = binary.get("package") or {}
        if not os_name or not arch or not pkg.get("link") or not pkg.get("checksum"):
            continue
        key = (os_name, arch)
        if key not in assets:
            assets[key] = {
                "release_name": str(item.get("release_name") or ""),
                "os": str(os_name),
                "arch": str(arch),
                "name": str(pkg.get("name") or ""),
                "link": str(pkg.get("link") or ""),
                "size": int(pkg.get("size") or 0),
                "checksum": str(pkg.get("checksum") or "").lower(),
            }
    return assets


def fetch_assets(curl_bin: str, feature_version: str) -> Dict[Tuple[str, str], dict]:
    url = (
        f"https://api.adoptium.net/v3/assets/latest/{feature_version}/hotspot"
        f"?image_type=jdk&vendor=eclipse"
    )
    proc = subprocess.run(
        [curl_bin, "-fsSL", "--proto", "=https", "--tlsv1.2", "--connect-timeout", "30", "--max-time", "120", "--retry", "3", "--retry-delay", "2", url],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        err = (proc.stderr or "").strip()
        raise RuntimeError(f"Failed to query Adoptium API ({url}): {err}")

    try:
        items = json.loads(proc.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"Invalid JSON returned by Adoptium API: {exc}")

    jmods_assets = fetch_jmods_assets(curl_bin, feature_version)

    assets: Dict[Tuple[str, str], dict] = {}
    for item in items:
        binary = item.get("binary") or {}
        if binary.get("heap_size") != "normal":
            continue
        if binary.get("image_type") != "jdk":
            continue
        os_name = binary.get("os")
        arch = binary.get("architecture")
        pkg = binary.get("package") or {}
        if not os_name or not arch or not pkg.get("link") or not pkg.get("checksum"):
            continue
        key = (os_name, arch)
        if key not in assets:
            rel_name = str(item.get("release_name") or "")
            jmods_match = jmods_assets.get(key)
            if jmods_match and jmods_match.get("release_name") and jmods_match["release_name"] != rel_name:
                jmods_match = None
            assets[key] = {
                "vendor": "eclipse",
                "release_name": rel_name,
                "os": str(os_name),
                "arch": str(arch),
                "name": str(pkg.get("name") or ""),
                "link": str(pkg.get("link") or ""),
                "size": int(pkg.get("size") or 0),
                "checksum": str(pkg.get("checksum") or "").lower(),
                "jmods_asset": jmods_match,
            }
    return assets


def curl_json(curl_bin: str, url: str) -> object:
    proc = subprocess.run(
        [curl_bin, "-fsSL", "--proto", "=https", "--tlsv1.2", "--connect-timeout", "30", "--max-time", "120", "--retry", "3", "--retry-delay", "2", url],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        err = (proc.stderr or "").strip()
        raise RuntimeError(f"Failed to query API ({url}): {err}")
    try:
        return json.loads(proc.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"Invalid JSON returned by API ({url}): {exc}")


def fetch_zulu_fallback_asset(curl_bin: str, feature_version: str, target: str) -> Optional[dict]:
    if target not in TARGET_TO_ZULU:
        return None
    os_name, arch, ext, libc = TARGET_TO_ZULU[target]
    url = (
        f"https://api.azul.com/metadata/v1/zulu/packages/"
        f"?java_version={feature_version}&os={os_name}&arch={arch}"
        f"&archive_type={ext}&java_package_type=jdk&javafx_bundled=false"
        f"&crac_supported=false&latest=true&release_status=ga"
    )
    if libc is not None:
        url += f"&lib_c_type={libc}"

    try:
        items = curl_json(curl_bin, url)
    except RuntimeError:
        return None
    if not isinstance(items, list):
        return None

    target_major = int(feature_version)
    candidates = []
    for item in items:
        if not isinstance(item, dict):
            continue
        jv = item.get("java_version") or []
        if not isinstance(jv, list) or not jv or int(jv[0]) != target_major:
            continue
        if item.get("crac_supported") is True:
            continue
        pkg_name = str(item.get("name") or "")
        if "-crac-" in pkg_name.lower() or "-fx-" in pkg_name.lower():
            continue
        if not item.get("package_uuid"):
            continue
        build_num = int(item.get("openjdk_build_number") or 0)
        candidates.append((tuple(int(x) for x in jv), build_num, item))

    if not candidates:
        return None

    candidates.sort(key=lambda entry: (entry[0], entry[1]), reverse=True)
    for _jv_tuple, _build_num, cand in candidates:
        detail_url = f"https://api.azul.com/metadata/v1/zulu/packages/{cand['package_uuid']}"
        try:
            detail = curl_json(curl_bin, detail_url)
        except RuntimeError:
            continue
        if not isinstance(detail, dict):
            continue
        if detail.get("crac_supported") is True:
            continue
        sha = str(detail.get("sha256_hash") or "").strip().lower()
        dl_url = str(detail.get("download_url") or cand.get("download_url") or "").strip()
        pkg_name = str(detail.get("name") or cand.get("name") or "").strip()
        size = int(detail.get("size") or 0)
        jv = detail.get("java_version") or cand.get("java_version") or []
        build = detail.get("openjdk_build_number") or cand.get("openjdk_build_number")
        if not sha or not dl_url or not pkg_name or not jv:
            continue
        ver_str = ".".join(str(x) for x in jv)
        rel_name = f"zulu-jdk-{ver_str}+{build}" if build else f"zulu-jdk-{ver_str}"
        return {
            "vendor": "zulu",
            "release_name": rel_name,
            "os": os_name,
            "arch": arch,
            "name": pkg_name,
            "link": dl_url,
            "size": size,
            "checksum": sha,
            "jmods_asset": None,
        }
    return None


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest().lower()


def extract_archive(archive_path: str, dest_dir: str) -> None:
    lower = archive_path.lower()
    if lower.endswith((".tar.gz", ".tgz")):
        tar_bin = shutil.which("tar")
        if tar_bin:
            proc = subprocess.run(
                [tar_bin, "-xzf", archive_path, "-C", dest_dir],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                check=False,
            )
            if proc.returncode != 0:
                raise RuntimeError(f"tar extraction failed: {(proc.stderr or '').strip()}")
            return
        with tarfile.open(archive_path, "r:gz") as tf:
            dest_real = os.path.realpath(dest_dir)
            for member in tf.getmembers():
                if os.path.isabs(member.name):
                    raise RuntimeError(f"Unsafe absolute path in tar archive: {member.name}")
                member_path = os.path.realpath(os.path.join(dest_real, member.name))
                if member_path != dest_real and not member_path.startswith(dest_real + os.sep):
                    raise RuntimeError(f"Unsafe path traversal in tar archive: {member.name}")
                if member.issym() or member.islnk():
                    link_target = member.linkname
                    if os.path.isabs(link_target):
                        raise RuntimeError(f"Unsafe absolute link in tar archive: {member.name} -> {link_target}")
                    base_dir = dest_real if member.islnk() else os.path.dirname(member_path)
                    resolved_target = os.path.realpath(os.path.join(base_dir, link_target))
                    if resolved_target != dest_real and not resolved_target.startswith(dest_real + os.sep):
                        raise RuntimeError(f"Unsafe link target in tar archive: {member.name} -> {link_target}")
            try:
                tf.extractall(dest_dir, filter="data")
            except TypeError:
                tf.extractall(dest_dir)
    elif lower.endswith(".zip"):
        unzip_bin = shutil.which("unzip")
        if unzip_bin:
            proc = subprocess.run(
                [unzip_bin, "-q", archive_path, "-d", dest_dir],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                check=False,
            )
            if proc.returncode != 0:
                raise RuntimeError(f"unzip extraction failed: {(proc.stderr or '').strip()}")
            return
        with zipfile.ZipFile(archive_path, "r") as zf:
            zf.extractall(dest_dir)
    else:
        raise RuntimeError(f"Unsupported archive format: {archive_path}")


def safe_dir_slug(name: str) -> str:
    cleaned = name.replace("+", "_").replace("/", "_").replace(" ", "_")
    return cleaned or "jdk"


def download_and_verify(
    curl_bin: str,
    url: str,
    archive_path: str,
    expected_sha: str,
    archive_name: str,
) -> None:
    proc = subprocess.run(
        [curl_bin, "-fSL", "--proto", "=https", "--tlsv1.2", "--connect-timeout", "30", "--max-time", "600", "--retry", "3", "--retry-delay", "2", "-o", archive_path, url],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"Download failed for {archive_name}: {(proc.stderr or '').strip()}")

    actual_sha = sha256_file(archive_path)
    if actual_sha != expected_sha.lower():
        raise RuntimeError(
            f"SHA-256 mismatch for {archive_name}: expected {expected_sha}, got {actual_sha}"
        )


def install_target(
    curl_bin: str,
    openjdks_dir: str,
    target: str,
    asset: dict,
    mode: str,
    print_lock: threading.Lock,
) -> Tuple[str, bool, str]:
    release_name = asset["release_name"]
    vendor = asset.get("vendor", "eclipse")
    jmods_asset = asset.get("jmods_asset")
    expected_sha, expected_jmods_sha, effective_archive_name, effective_size = compute_effective_plan(asset, mode)
    size_str = human_size(effective_size)

    def log(msg: str) -> None:
        with print_lock:
            print(msg, flush=True)

    os.makedirs(openjdks_dir, exist_ok=True)
    staging_parent = tempfile.mkdtemp(prefix=f".fetch-{target}-", dir=openjdks_dir)
    extract_dir = os.path.join(staging_parent, "extracted")
    extract_jmods_dir = os.path.join(staging_parent, "extracted-jmods")
    content_dir = os.path.join(staging_parent, "content")
    target_dir = os.path.join(openjdks_dir, target)
    backup_dir = None

    try:
        os.makedirs(content_dir, exist_ok=True)

        if mode == "jmods-only" and jmods_asset:
            jmods_archive_path = os.path.join(staging_parent, jmods_asset["name"])
            log(f"[{target}] Downloading {release_name} jmods ({size_str})...")
            download_and_verify(
                curl_bin,
                jmods_asset["link"],
                jmods_archive_path,
                jmods_asset["checksum"],
                jmods_asset["name"],
            )
            log(f"[{target}] Verified SHA-256. Extracting (jmods-only)...")
            os.makedirs(extract_jmods_dir, exist_ok=True)
            extract_archive(jmods_archive_path, extract_jmods_dir)

            jmod_files_dir = find_jmod_files_dir(extract_jmods_dir)
            if not jmod_files_dir:
                raise RuntimeError(f"Extracted jmods archive for {target} does not contain java.base.jmod")

            dest_jdk_dir = os.path.join(content_dir, safe_dir_slug(release_name))
            os.makedirs(dest_jdk_dir, exist_ok=True)
            shutil.move(jmod_files_dir, os.path.join(dest_jdk_dir, "jmods"))
            write_synthetic_release_file(dest_jdk_dir, target, release_name, vendor)
        else:
            archive_path = os.path.join(staging_parent, asset["name"])
            log(f"[{target}] Downloading {release_name} ({size_str}, {vendor})...")
            download_and_verify(
                curl_bin,
                asset["link"],
                archive_path,
                asset["checksum"],
                asset["name"],
            )
            log(f"[{target}] Verified SHA-256. Extracting ({mode})...")
            os.makedirs(extract_dir, exist_ok=True)
            extract_archive(archive_path, extract_dir)

            if mode == "jmods-only":
                jmods_dir = find_jmods_dir(extract_dir)
                if not jmods_dir:
                    raise RuntimeError(f"Extracted archive for {target} does not contain jmods/java.base.jmod")
                jdk_home = os.path.dirname(jmods_dir)
                dest_jdk_dir = os.path.join(content_dir, safe_dir_slug(release_name))
                os.makedirs(dest_jdk_dir, exist_ok=True)
                shutil.move(jmods_dir, os.path.join(dest_jdk_dir, "jmods"))
                release_file = os.path.join(jdk_home, "release")
                if os.path.isfile(release_file):
                    shutil.copy2(release_file, os.path.join(dest_jdk_dir, "release"))
                else:
                    write_synthetic_release_file(dest_jdk_dir, target, release_name, vendor)
            else:
                jmods_dir = find_jmods_dir(extract_dir)
                if not jmods_dir:
                    if not jmods_asset:
                        raise RuntimeError(
                            f"Extracted archive for {target} does not contain jmods/java.base.jmod "
                            f"and no separate jmods archive is available"
                        )
                    jdk_home = find_jdk_home_in_extracted(extract_dir)
                    if not jdk_home:
                        raise RuntimeError(f"Extracted archive for {target} does not contain bin/javac")
                    jmods_archive_path = os.path.join(staging_parent, jmods_asset["name"])
                    log(f"[{target}] Downloading {release_name} separate jmods ({human_size(jmods_asset['size'])})...")
                    download_and_verify(
                        curl_bin,
                        jmods_asset["link"],
                        jmods_archive_path,
                        jmods_asset["checksum"],
                        jmods_asset["name"],
                    )
                    log(f"[{target}] Verified jmods SHA-256. Merging into JDK home...")
                    os.makedirs(extract_jmods_dir, exist_ok=True)
                    extract_archive(jmods_archive_path, extract_jmods_dir)
                    jmod_files_dir = find_jmod_files_dir(extract_jmods_dir)
                    if not jmod_files_dir:
                        raise RuntimeError(f"Extracted jmods archive for {target} does not contain java.base.jmod")
                    shutil.move(jmod_files_dir, os.path.join(jdk_home, "jmods"))
                for entry in os.listdir(extract_dir):
                    shutil.move(os.path.join(extract_dir, entry), os.path.join(content_dir, entry))

        metadata = {
            "target": target,
            "vendor": vendor,
            "release_name": release_name,
            "checksum": expected_sha,
            "jmods_checksum": expected_jmods_sha,
            "mode": mode,
            "archive_name": effective_archive_name,
        }
        meta_path = os.path.join(content_dir, METADATA_FILENAME)
        with open(meta_path, "w", encoding="utf-8") as f:
            json.dump(metadata, f, indent=2, sort_keys=True)
            f.write("\n")

        # Swap into place atomically so interrupted runs do not leave broken JDKs.
        if os.path.exists(target_dir):
            backup_dir = os.path.join(openjdks_dir, f".old-{target}-{os.getpid()}-{uuid.uuid4().hex[:8]}")
            os.rename(target_dir, backup_dir)
        try:
            os.rename(content_dir, target_dir)
        except Exception:
            if backup_dir and os.path.exists(backup_dir) and not os.path.exists(target_dir):
                os.rename(backup_dir, target_dir)
                backup_dir = None
            raise

        if backup_dir and os.path.exists(backup_dir):
            shutil.rmtree(backup_dir, ignore_errors=True)
            backup_dir = None

        log(f"[{target}] Ready: {target_dir} ({release_name}, {mode})")
        return target, True, f"{release_name} ({mode})"
    except Exception as exc:
        if backup_dir and os.path.exists(backup_dir) and not os.path.exists(target_dir):
            try:
                os.rename(backup_dir, target_dir)
            except OSError:
                pass
        return target, False, str(exc)
    finally:
        shutil.rmtree(staging_parent, ignore_errors=True)


def main() -> int:
    openjdks_dir = os.path.abspath(os.path.expanduser(sys.argv[1]))
    feature_version = sys.argv[2]
    target_spec = sys.argv[3]
    jmods_only = sys.argv[4] == "true"
    force = sys.argv[5] == "true"
    list_only = sys.argv[6] == "true"
    parallel = int(sys.argv[7])
    curl_bin = sys.argv[8]

    host_target = detect_host_target()
    try:
        targets = expand_targets(target_spec, host_target)
    except ValueError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2

    print(f"Querying Eclipse Adoptium API for Temurin JDK {feature_version} (host: {host_target})...")
    try:
        assets = fetch_assets(curl_bin, feature_version)
    except RuntimeError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1

    plan = []
    missing_targets = []
    for target in targets:
        api_key = TARGET_TO_ADOPTIUM[target]
        asset = assets.get(api_key)
        if not asset:
            print(f"[{target}] No Adoptium JDK {feature_version} asset; checking Azul Zulu fallback...")
            asset = fetch_zulu_fallback_asset(curl_bin, feature_version, target)
        if not asset:
            missing_targets.append(target)
            continue
        is_host = (target == host_target)
        mode = "jmods-only" if (jmods_only and not is_host) else "full"
        expected_sha, expected_jmods_sha, _eff_name, eff_size = compute_effective_plan(asset, mode)
        up_to_date, status_msg = check_target_status(
            openjdks_dir,
            target,
            asset["release_name"],
            asset.get("vendor", "eclipse"),
            expected_sha,
            expected_jmods_sha,
            mode,
            is_host,
        )
        plan.append((target, asset, mode, is_host, eff_size, up_to_date, status_msg))

    if list_only:
        print(f"\n{'TARGET':<20} {'RELEASE':<24} {'SIZE':>10} {'MODE':<11} STATUS")
        print("-" * 92)
        for target, asset, mode, _is_host, eff_size, _up_to_date, status_msg in plan:
            print(
                f"{target:<20} {asset['release_name']:<24} "
                f"{human_size(eff_size):>10} {mode:<11} {status_msg}"
            )
        for target in missing_targets:
            api_os, api_arch = TARGET_TO_ADOPTIUM[target]
            print(f"{target:<20} {'<unavailable>':<24} {'-':>10} {'-':<11} no asset for {api_os}/{api_arch}")
        if missing_targets:
            return 1
        return 0

    if missing_targets:
        print(
            f"Error: No JDK {feature_version} assets found (Adoptium or Azul Zulu) for: "
            f"{', '.join(missing_targets)}",
            file=sys.stderr,
        )
        return 1

    os.makedirs(openjdks_dir, exist_ok=True)
    to_download = []
    skipped = []
    for entry in plan:
        target, asset, mode, _is_host, _eff_size, up_to_date, status_msg = entry
        if up_to_date and not force:
            skipped.append((target, status_msg))
            print(f"[{target}] Up to date: {status_msg}")
        else:
            to_download.append((target, asset, mode))

    if not to_download:
        print(f"All {len(skipped)} requested JDK target(s) are already up to date in {openjdks_dir}.")
        return 0

    print_lock = threading.Lock()
    failures: List[Tuple[str, str]] = []
    succeeded: List[Tuple[str, str]] = []

    with concurrent.futures.ThreadPoolExecutor(max_workers=min(parallel, len(to_download))) as pool:
        futures = [
            pool.submit(install_target, curl_bin, openjdks_dir, target, asset, mode, print_lock)
            for target, asset, mode in to_download
        ]
        for fut in concurrent.futures.as_completed(futures):
            target, ok, info = fut.result()
            if ok:
                succeeded.append((target, info))
            else:
                failures.append((target, info))
                with print_lock:
                    print(f"[{target}] ERROR: {info}", file=sys.stderr, flush=True)

    print(
        f"\nSummary: {len(succeeded)} downloaded, {len(skipped)} up to date, "
        f"{len(failures)} failed (directory: {openjdks_dir})."
    )
    if failures:
        for target, err in failures:
            print(f"  FAILED {target}: {err}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
PY
