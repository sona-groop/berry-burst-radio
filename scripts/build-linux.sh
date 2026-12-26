#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Berry Burst Radio for Linux: build it and install it for your user, with a menu entry.
#
# From a copy of the source:   bash scripts/build-linux.sh
# Or in one step:  curl -fsSL https://raw.githubusercontent.com/jhdrummer3/berry-burst-radio/master/scripts/build-linux.sh | bash
#
# With Nix (Sona, NixOS) it builds with Nix and adds it to your Nix profile.
# On Arch, Debian, Ubuntu and Fedora it installs what the build needs with the system's own package
# manager (it asks for your password with sudo only if something is missing), builds the app and
# installs it into ~/.local/share/berry-burst-radio-program. Your favorites and settings are not touched.
set -euo pipefail

REPO=jhdrummer3/berry-burst-radio
APP=berry-burst-radio
DATA=${XDG_DATA_HOME:-$HOME/.local/share}
BIN=$HOME/.local/bin
say() { printf '%s\n' "$*"; }
die() { say "Error: $*" >&2; exit 1; }

[ "$(uname -s)" = Linux ] || die "this script is for Linux. Windows has BerryBurstRadio-Windows.zip on the release page."

HERE=$(dirname "${BASH_SOURCE[0]:-/nonexistent/x}")
WORK=$(mktemp -d "${TMPDIR:-/tmp}/berry-burst-radio-build.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
if [ -f "$HERE/../core/app_core.cpp" ]; then
  SRC=$(cd "$HERE/.." && pwd)
else
  command -v curl >/dev/null || die "curl is missing. Install curl, then run this again."
  say "Downloading Berry Burst Radio's source from GitHub (about 10 MB)."
  curl -fsSL --retry 3 "https://github.com/$REPO/archive/refs/heads/master.tar.gz" | tar xz -C "$WORK"
  SRC=$(echo "$WORK"/*/); SRC=${SRC%/}
fi

if command -v nix-build >/dev/null && [ -z "${BBR_NO_NIX:-}" ]; then
  say "Nix found. Building with Nix (the first time takes a few minutes)."
  OUT=$(nix-build -Q "$SRC" --no-out-link)
  NIX="nix --extra-experimental-features nix-command"
  if [ -f "$HOME/.nix-profile/manifest.json" ] && command -v nix >/dev/null; then
    $NIX profile remove "$APP" >/dev/null 2>&1 || true
    $NIX profile add "$OUT" 2>/dev/null || $NIX profile install "$OUT"
  else
    nix-env -i "$OUT" >/dev/null
  fi
  say "Installed. Open Berry Burst Radio from the Sound and Video menu, or run: $APP"
  exit 0
fi

PKGS="gtk+-3.0 atk libcurl libavcodec libavutil libpulse speech-dispatcher"
ready() { command -v g++ >/dev/null && command -v make >/dev/null && command -v pkg-config >/dev/null \
          && pkg-config --exists $PKGS; }
if ! ready; then
  family=$( [ -r /etc/os-release ] && . /etc/os-release; echo " ${ID:-} ${ID_LIKE:-} " )
  case $family in
    *" arch "*)
      pm="pacman -Sy --needed --noconfirm"
      pkgs="gcc make pkgconf gtk3 at-spi2-core curl ffmpeg libpulse speech-dispatcher" ;;
    *" debian "*|*" ubuntu "*)
      pm="apt-get install -y"
      pkgs="g++ make pkg-config libgtk-3-dev libatk1.0-dev libcurl4-openssl-dev libavcodec-dev libavutil-dev libpulse-dev libspeechd-dev speech-dispatcher" ;;
    *" fedora "*|*" rhel "*)
      pm="dnf install -y"
      pkgs="gcc-c++ make pkgconf-pkg-config gtk3-devel at-spi2-core-devel libcurl-devel libavcodec-free-devel libavutil-free-devel pulseaudio-libs-devel speech-dispatcher-devel speech-dispatcher" ;;
    *) die "this Linux isn't one I know how to set up. Install a C++ compiler, make, pkg-config and the development files for: $PKGS. Then run this again." ;;
  esac
  say "Berry Burst Radio needs some programs to build. Installing them with the system's package manager:"
  say "  $pkgs"
  if [ "$(id -u)" = 0 ]; then SUDO=""
  elif { : </dev/tty; } 2>/dev/null; then SUDO="sudo"; say "It may ask for your password."
  else SUDO="sudo -n"; fi
  case $pm in apt-get*) $SUDO apt-get update -qq ;; esac
  # shellcheck disable=SC2086
  $SUDO $pm $pkgs
  ready || die "the programs needed to build are still missing: $PKGS"
fi

say "Building Berry Burst Radio (a few minutes)."
B=$WORK/build-src
mkdir -p "$B"
(cd "$SRC" && tar cf - --exclude=./build --exclude=./android --exclude=./.git .) | (cd "$B" && tar xf -)
make -C "$B" -j"$(nproc 2>/dev/null || echo 2)" linux >/dev/null

D=$DATA/berry-burst-radio-program
say "Installing into $D."
rm -rf "$D.new"
mkdir -p "$D.new" "$BIN" "$DATA/applications"
install -m755 "$B/build/linux/berry-burst-radio" "$D.new/berry-burst-radio"
install -m644 "$SRC/linux/ReadMe.txt" "$SRC/LICENSE" "$D.new/"
rm -rf "$D"; mv "$D.new" "$D"
ln -sf "$D/berry-burst-radio" "$BIN/$APP"
for s in 16 24 32 48 64 128 256; do
  mkdir -p "$DATA/icons/hicolor/${s}x${s}/apps"
  cp "$SRC/linux/icons/$s.png" "$DATA/icons/hicolor/${s}x${s}/apps/berry-burst-radio.png"
done
sed "s|^Exec=.*|Exec=$D/berry-burst-radio|" "$SRC/linux/berry-burst-radio.desktop" > "$DATA/applications/berry-burst-radio.desktop"
command -v update-desktop-database >/dev/null && update-desktop-database "$DATA/applications" 2>/dev/null || true
say "Installed. Open Berry Burst Radio from the Sound and Video menu, or run: $BIN/$APP"
case ":$PATH:" in *":$BIN:"*) ;; *) say "Note: $BIN is not on your PATH, so use the full path above or the menu." ;; esac
