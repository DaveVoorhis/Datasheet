#!/bin/bash

# Adapted from Rel's OSXPackager/Package.command (originally by Andy Maloney)
# Usage: ./Package.command <version> [app_name] [target_suffix]

set -euo pipefail

pushd () {
    command pushd "$@" > /dev/null
}

popd () {
    command popd "$@" > /dev/null
}

dir=${0%/*}
if [ -d "$dir" ]; then
  cd "$dir"
fi

VERSION="${1:?Version argument is required}"
APP_NAME="${2:-Datasheet}"
TARGET_SUFFIX="${3:-}"
DMG_BACKGROUND_IMG="Background.png"

APP_EXE="${APP_NAME}.app/Contents/MacOS/${APP_NAME}"

if [ -n "${TARGET_SUFFIX}" ]; then
  VOL_NAME="${APP_NAME}-${VERSION}-${TARGET_SUFFIX}"
else
  VOL_NAME="${APP_NAME}-${VERSION}"
fi
DMG_TMP="${VOL_NAME}-temp.dmg"
DMG_FINAL="${VOL_NAME}.dmg"
STAGING_DIR="./Install"
DEVICE=""
_DMG_BACKGROUND_TMP=""

USE_DISKUTIL_IMAGE=false
if command -v diskutil >/dev/null 2>&1 && diskutil image --help >/dev/null 2>&1; then
  USE_DISKUTIL_IMAGE=true
fi

detach_dmg() {
    if [ -z "${DEVICE:-}" ]; then
        return 0
    fi
    if command -v diskutil >/dev/null 2>&1; then
        diskutil eject "${DEVICE}" || diskutil eject force "${DEVICE}"
    else
        hdiutil detach "${DEVICE}" || hdiutil detach -force "${DEVICE}"
    fi
}

cleanup_dmg() {
    if [ -n "${DEVICE:-}" ]; then
        detach_dmg >/dev/null 2>&1 || true
        DEVICE=""
    fi
    rm -rf "${STAGING_DIR}" "${DMG_TMP}" 2>/dev/null || true
    if [ -n "${_DMG_BACKGROUND_TMP:-}" ]; then
        rm -f "${_DMG_BACKGROUND_TMP}" 2>/dev/null || true
    fi
}
trap cleanup_dmg EXIT

_BACKGROUND_IMAGE_DPI_H=$(sips -g dpiHeight "${DMG_BACKGROUND_IMG}" | grep -Eo '[0-9]+\.[0-9]+')
_BACKGROUND_IMAGE_DPI_W=$(sips -g dpiWidth "${DMG_BACKGROUND_IMG}" | grep -Eo '[0-9]+\.[0-9]+')

if [ "$(echo " ${_BACKGROUND_IMAGE_DPI_H} != 72.0 " | bc)" -eq 1 ] || [ "$(echo " ${_BACKGROUND_IMAGE_DPI_W} != 72.0 " | bc)" -eq 1 ]; then
   echo "WARNING: The background image DPI is not 72; converting to 72 DPI."
   _DMG_BACKGROUND_TMP="${DMG_BACKGROUND_IMG%.*}"_dpifix."${DMG_BACKGROUND_IMG##*.}"
   sips -s dpiWidth 72 -s dpiHeight 72 "${DMG_BACKGROUND_IMG}" --out "${_DMG_BACKGROUND_TMP}" >/dev/null
   DMG_BACKGROUND_IMG="${_DMG_BACKGROUND_TMP}"
fi

rm -rf "${STAGING_DIR}" "${DMG_TMP}" "${DMG_FINAL}"

mkdir -p "${STAGING_DIR}"
cp -rpf "${APP_NAME}.app" "${STAGING_DIR}"

pushd "${STAGING_DIR}"
if [ -f "${APP_EXE}" ]; then
  if ! codesign -v "${APP_NAME}.app" >/dev/null 2>&1; then
    echo "Stripping ${APP_EXE}..."
    strip -u -r "${APP_EXE}" || true
    if command -v codesign >/dev/null 2>&1; then
      codesign --force --deep --sign - "${APP_NAME}.app"
    fi
  fi
fi
popd

SIZE_KB=$(du -sk "${STAGING_DIR}" | awk '{print $1}')

if [ "${USE_DISKUTIL_IMAGE}" = "true" ]; then
  SIZE_MB=$(( (SIZE_KB / 1024) + 32 ))
  diskutil image create blank --format RAW --size "${SIZE_MB}m" --volumeName "${VOL_NAME}" --fs APFS "${DMG_TMP}"
  echo "Created temporary DMG: ${DMG_TMP}"
  ATTACH_OUT=$(diskutil image attach "${DMG_TMP}")
else
  SIZE_MB=$(( (SIZE_KB / 1024) + 16 ))
  hdiutil create -srcfolder "${STAGING_DIR}" -volname "${VOL_NAME}" -fs HFS+ \
        -fsargs "-c c=64,a=16,e=16" -format UDRW -size "${SIZE_MB}m" "${DMG_TMP}"
  echo "Created temporary DMG: ${DMG_TMP}"
  ATTACH_OUT=$(hdiutil attach -readwrite -noverify "${DMG_TMP}")
fi

DEVICE=$(printf '%s\n' "$ATTACH_OUT" | grep -E '^/dev/' | head -n 1 | awk '{print $1}')
MOUNT_DIR=$(printf '%s\n' "$ATTACH_OUT" | grep -E '/Volumes/' | head -n 1 | sed -E 's/^.*(\/Volumes\/.*)$/\1/')
if [ -z "${DEVICE}" ] || [ -z "${MOUNT_DIR}" ]; then
  echo "Error: Failed to mount ${DMG_TMP}" >&2
  exit 1
fi
MOUNT_NAME="$(basename "${MOUNT_DIR}")"

sleep 2

if [ "${USE_DISKUTIL_IMAGE}" = "true" ]; then
  cp -a "${STAGING_DIR}/." "${MOUNT_DIR}/"
fi

echo "Adding link to /Applications"
pushd "${MOUNT_DIR}"
ln -sf /Applications Applications
popd

mkdir -p "${MOUNT_DIR}/.background"
cp "${DMG_BACKGROUND_IMG}" "${MOUNT_DIR}/.background/"

if ! osascript - "${MOUNT_NAME}" "${DMG_BACKGROUND_IMG}" "${APP_NAME}" <<'APPLESCRIPT'
on run argv
   set mountName to item 1 of argv
   set bgImg to item 2 of argv
   set appName to item 3 of argv
   tell application "Finder"
     tell disk mountName
           open
           set current view of container window to icon view
           set toolbar visible of container window to false
           set statusbar visible of container window to false
           set the bounds of container window to {400, 100, 920, 480}
           set viewOptions to the icon view options of container window
           set arrangement of viewOptions to not arranged
           set icon size of viewOptions to 72
           set background picture of viewOptions to file (".background:" & bgImg)
           set position of item (appName & ".app") of container window to {145, 165}
           set position of item "Applications" of container window to {375, 165}
           close
           open
           update without registering applications
           delay 2
     end tell
   end tell
end run
APPLESCRIPT
then
  echo "WARNING: Finder window styling via osascript did not complete (continuing with unstyled DMG)."
fi

sync
detach_dmg
DEVICE=""

echo "Creating compressed DMG ${DMG_FINAL}..."
if [ "${USE_DISKUTIL_IMAGE}" = "true" ]; then
  diskutil image create from --format UDZO "${DMG_TMP}" "${DMG_FINAL}"
else
  hdiutil convert "${DMG_TMP}" -format UDZO -imagekey zlib-level=9 -o "${DMG_FINAL}"
fi

echo "DMG packaging complete: ${DMG_FINAL}"
