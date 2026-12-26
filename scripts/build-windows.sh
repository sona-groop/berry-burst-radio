#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds the Windows version on Linux with Nix (MinGW-w64 cross compiler):
#   bash scripts/build-windows.sh   ->   dist/BerryBurstRadio-Windows.zip
# The zip holds a "Berry Burst Radio" folder: the exe (no installer needed), Self-test.cmd and Read Me.txt.
set -euo pipefail
cd "$(dirname "$0")/.."
command -v nix-shell >/dev/null || { echo "This needs Nix. On a Mac or on Windows, see README.md." >&2; exit 1; }
nix-shell -E 'let pkgs = import <nixpkgs> {}; in pkgs.mkShell {
  packages = [ pkgs.pkgsCross.mingwW64.buildPackages.gcc pkgs.gnumake pkgs.python3 pkgs.zip ]; }' \
  --run 'make -j"$(nproc)" -o build/icons/BerryBurstRadio.ico win-zip'
mkdir -p dist
cp "build/win/Berry Burst Radio for Windows.zip" dist/BerryBurstRadio-Windows.zip
echo "Made dist/BerryBurstRadio-Windows.zip"
