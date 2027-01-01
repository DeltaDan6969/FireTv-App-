#!/bin/sh
# Copies the TV screens and the background service from the LG TV app (cinestash-ios/webos), so
# the Fire TV app gets the same features. Keeps web/firetv (the Fire TV's own files).
#   ./sync-web.sh /path/to/cinestash-ios
set -e
cd "$(dirname "$0")"
SRC="${1:?Give the path of a cinestash-ios checkout}/webos"
[ -f "$SRC/index.html" ] || { echo "No webos app at $SRC"; exit 1; }
for f in index.html icon.png largeIcon.png splash.png; do cp "$SRC/$f" web/; done
rm -rf web/css web/js web/img web/services
cp -r "$SRC/css" "$SRC/js" "$SRC/img" "$SRC/services" web/
rm -f web/js/config.js web/js/quest.js
echo "Copied from $SRC ($(git -C "$SRC/.." log -1 --format=%h 2>/dev/null))"
