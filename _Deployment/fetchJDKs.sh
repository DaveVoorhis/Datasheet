#!/bin/bash

# Downloads and verifies Eclipse Temurin JDK binaries from the Adoptium v3 API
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
    DEFAULT_FEATURE_VERSION="21"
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

Downloads Eclipse Temurin JDK binaries via the Adoptium v3 API and extracts
them under <openjdks-dir>/<os>-<arch>/ for cross-platform jlink builds.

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
    checksum: str,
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
    installed_sha = str(meta.get("checksum") or "").lower()
    installed_mode = str(meta.get("mode") or "")

    if installed_rel != release_name or installed_sha != checksum.lower():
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


def install_target(
    curl_bin: str,
    openjdks_dir: str,
    target: str,
    asset: dict,
    mode: str,
    print_lock: threading.Lock,
) -> Tuple[str, bool, str]:
    release_name = asset["release_name"]
    archive_name = asset["name"]
    link = asset["link"]
    expected_sha = asset["checksum"]
    size_str = human_size(asset["size"])

    def log(msg: str) -> None:
        with print_lock:
            print(msg, flush=True)

    os.makedirs(openjdks_dir, exist_ok=True)
    staging_parent = tempfile.mkdtemp(prefix=f".fetch-{target}-", dir=openjdks_dir)
    archive_path = os.path.join(staging_parent, archive_name)
    extract_dir = os.path.join(staging_parent, "extracted")
    content_dir = os.path.join(staging_parent, "content")
    target_dir = os.path.join(openjdks_dir, target)
    backup_dir = None

    try:
        log(f"[{target}] Downloading {release_name} ({size_str})...")
        proc = subprocess.run(
            [curl_bin, "-fSL", "--proto", "=https", "--tlsv1.2", "--connect-timeout", "30", "--max-time", "600", "--retry", "3", "--retry-delay", "2", "-o", archive_path, link],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            check=False,
        )
        if proc.returncode != 0:
            raise RuntimeError(f"Download failed: {(proc.stderr or '').strip()}")

        actual_sha = sha256_file(archive_path)
        if actual_sha != expected_sha:
            raise RuntimeError(
                f"SHA-256 mismatch for {archive_name}: expected {expected_sha}, got {actual_sha}"
            )

        log(f"[{target}] Verified SHA-256. Extracting ({mode})...")
        os.makedirs(extract_dir, exist_ok=True)
        extract_archive(archive_path, extract_dir)

        jmods_dir = find_jmods_dir(extract_dir)
        if not jmods_dir:
            raise RuntimeError(f"Extracted archive for {target} does not contain jmods/java.base.jmod")

        os.makedirs(content_dir, exist_ok=True)
        if mode == "jmods-only":
            jdk_home = os.path.dirname(jmods_dir)
            dest_jdk_dir = os.path.join(content_dir, safe_dir_slug(release_name))
            os.makedirs(dest_jdk_dir, exist_ok=True)
            shutil.move(jmods_dir, os.path.join(dest_jdk_dir, "jmods"))
            release_file = os.path.join(jdk_home, "release")
            if os.path.isfile(release_file):
                shutil.copy2(release_file, os.path.join(dest_jdk_dir, "release"))
        else:
            for entry in os.listdir(extract_dir):
                shutil.move(os.path.join(extract_dir, entry), os.path.join(content_dir, entry))

        metadata = {
            "target": target,
            "release_name": release_name,
            "checksum": expected_sha,
            "mode": mode,
            "archive_name": archive_name,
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
            missing_targets.append(target)
            continue
        is_host = (target == host_target)
        mode = "jmods-only" if (jmods_only and not is_host) else "full"
        up_to_date, status_msg = check_target_status(
            openjdks_dir, target, asset["release_name"], asset["checksum"], mode, is_host
        )
        plan.append((target, asset, mode, is_host, up_to_date, status_msg))

    if list_only:
        print(f"\n{'TARGET':<20} {'RELEASE':<18} {'SIZE':>10} {'MODE':<11} STATUS")
        print("-" * 86)
        for target, asset, mode, _is_host, _up_to_date, status_msg in plan:
            print(
                f"{target:<20} {asset['release_name']:<18} "
                f"{human_size(asset['size']):>10} {mode:<11} {status_msg}"
            )
        for target in missing_targets:
            api_os, api_arch = TARGET_TO_ADOPTIUM[target]
            print(f"{target:<20} {'<unavailable>':<18} {'-':>10} {'-':<11} no asset for {api_os}/{api_arch}")
        if missing_targets:
            return 1
        return 0

    if missing_targets:
        print(
            f"Error: Adoptium API did not return JDK {feature_version} assets for: "
            f"{', '.join(missing_targets)}",
            file=sys.stderr,
        )
        return 1

    os.makedirs(openjdks_dir, exist_ok=True)
    to_download = []
    skipped = []
    for entry in plan:
        target, asset, mode, _is_host, up_to_date, status_msg = entry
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
