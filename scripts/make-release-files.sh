#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Makes the Linux files for a release in dist/: BerryBurstRadio-Linux.tar.gz (the source, with the starter
# "berry-burst-radio" at the top) and BerryBurstRadio-Linux-Installer.sh.  bash scripts/make-release-files.sh [REF]
set -euo pipefail
cd "$(dirname "$0")/.."
REF=${1:-HEAD}
mkdir -p dist
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
git archive --prefix=BerryBurstRadio/ "$REF" | tar x -C "$W"
rm -rf "$W/BerryBurstRadio/android"
find "$W/BerryBurstRadio" -type f ! -name '*.sh' -exec chmod a-x {} +
chmod +x "$W/BerryBurstRadio/berry-burst-radio"
tar czf dist/BerryBurstRadio-Linux.tar.gz --owner=0 --group=0 --sort=name -C "$W" BerryBurstRadio
cp scripts/linux-installer.sh dist/BerryBurstRadio-Linux-Installer.sh
echo "Made dist/BerryBurstRadio-Linux.tar.gz and dist/BerryBurstRadio-Linux-Installer.sh from $REF."
