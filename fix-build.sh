#!/usr/bin/env bash
# fix-build.sh - get `make build` past :app:packageDebug.
# Run inside the nix dev shell, from the project root:  bash fix-build.sh
set -euo pipefail
cd "$(dirname "$0")"
say() { printf '\n== %s\n' "$*"; }

# -- 1. kill daemons: they cache the environment from when they were started
say "stopping stale Gradle daemons"
gradle --stop >/dev/null 2>&1 || true
pkill -f GradleDaemon >/dev/null 2>&1 || true
sleep 1

# -- 2. keystore, at an absolute path
say "debug keystore"
export ANDROID_USER_HOME="$HOME/.android"
mkdir -p "$ANDROID_USER_HOME"
KS="$ANDROID_USER_HOME/debug.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -noprompt \
    -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi
chmod 600 "$KS"
echo "  $KS"
# belt and braces: satisfy any relative '.android' resolution anyway
for d in . app; do
  mkdir -p "$d/.android"
  cp -f "$KS" "$d/.android/debug.keystore"
done

# -- 3. Makefile owns the variable, so it wins over the environment
say "Makefile: force absolute ANDROID_USER_HOME"
if grep -q '^export ANDROID_USER_HOME' Makefile; then
  echo "  already patched"
else
  cp Makefile Makefile.bak
  { printf '%s\n' \
      '# --- debug keystore: must be absolute, relative breaks :app:packageDebug ---' \
      'ANDROID_USER_HOME := $(HOME)/.android' \
      'export ANDROID_USER_HOME' \
      '';
    cat Makefile; } > Makefile.new
  mv Makefile.new Makefile
  echo "  prepended 2 lines (backup: Makefile.bak)"
fi

# -- 4. remove the relative assignment from the dev shell
if [ -f flake.nix ]; then
  say "flake.nix: neutralise the relative assignment"
  if grep -qE 'ANDROID_USER_HOME[[:space:]]*=[[:space:]]*"\./?\.android"' flake.nix; then
    cp flake.nix flake.nix.bak
    sed -i -E 's|^([[:space:]]*)ANDROID_USER_HOME[[:space:]]*=[[:space:]]*"\./?\.android";.*$|\1# ANDROID_USER_HOME is exported by the Makefile (absolute)|' flake.nix
    echo "  neutralised (backup: flake.nix.bak)"
  else
    echo "  nothing to change"
  fi
fi

# -- 5. clear state left by the failed runs
say "clearing stale build state"
rm -rf build/reports/problems app/build/outputs
make clean >/dev/null 2>&1 || true

# -- 6. build
say "make build"
make build

APK="app/build/outputs/apk/debug/app-debug.apk"
if [ -f "$APK" ]; then
  say "done"
  ls -lh "$APK"
  echo
  echo "install:  adb install -r \"$APK\""
else
  echo "build claimed success but $APK is missing" >&2
  exit 1
fi
