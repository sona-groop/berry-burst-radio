#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Berry Burst Radio Linux installer. Download it from the GitHub release page, then run:
#   bash BerryBurstRadio-Linux-Installer.sh
# It downloads the newest BerryBurstRadio-Linux.tar.gz and installs Berry Burst Radio for you, with a
# menu entry. It works on Arch, Debian, Ubuntu, Fedora and NixOS (Sona). It asks for your password
# with sudo only if something the build needs is missing.
set -euo pipefail
ASSET=BerryBurstRadio-Linux.tar.gz
say() { printf '%s\n' "$*"; }
[ "$(uname -s)" = Linux ] || { say "This installer is for Linux. Windows has BerryBurstRadio-Windows.zip on the release page."; exit 1; }
command -v curl >/dev/null || { say "curl is missing. Install curl, then run this again."; exit 1; }
WORK=$(mktemp -d "${TMPDIR:-/tmp}/berry-burst-radio-install.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
say "Downloading the newest Berry Burst Radio for Linux."
got=""
for repo in jhdrummer3/berry-burst-radio sona-groop/berry-burst-radio; do
  if curl -fsSL --retry 3 -o "$WORK/$ASSET" "https://github.com/$repo/releases/latest/download/$ASSET"; then got=$repo; break; fi
done
[ -n "$got" ] || { say "Could not download $ASSET from GitHub. Check the internet connection and try again."; exit 1; }
tar xzf "$WORK/$ASSET" -C "$WORK"
bash "$WORK/BerryBurstRadio/scripts/build-linux.sh"
