# --- debug keystore: must be absolute, relative breaks :app:packageDebug ---
ANDROID_USER_HOME := $(HOME)/.android
export ANDROID_USER_HOME

# OpenFilm — a film-look camera you own.
#
# Every recipe does ONE thing. Chain them yourself, or use the aliases at the bottom.
#
#   look packs:  extract  rextract  verify  pull-cache
#   android:     bundle   apk  apk-release  install  run  logs  push-looks
#   composed:    build (= bundle + apk)      go (= everything, in order)
#   nix:         shell  fmt
#   housekeeping: doctor  clean  distclean
#
# Usage:
#   make extract PKG=~/Downloads/ProCCD.apkm
#   (or drop the .apkm in this directory and just run `make extract`)

SHELL      := /bin/bash
PKG        ?= $(firstword $(wildcard *.apkm *.apk))
APP_ID     ?= com.openfilm.cam
SRC_ID     ?= com.cerdillac.proccd
LOOKS      ?= looks
ASSETS     := app/src/main/assets/looks
DEVICE_LUTS:= build/device-luts
APK_OUT    := app/build/outputs/apk/debug/app-debug.apk
GRADLE     ?= $(if $(wildcard gradlew),./gradlew,gradle)
ADB        ?= adb

.DEFAULT_GOAL := help
.PHONY: help doctor extract rextract verify pull-cache bundle apk apk-release \
        install run logs push-looks build go shell fmt clean distclean \
        x v b a i

help:
	@echo "OpenFilm — one target, one job"
	@echo ""
	@echo "  look packs"
	@echo "    make extract PKG=path/to/ProCCD.apkm   ->  $(LOOKS)/"
	@echo "    make rextract      same, ignoring the cache"
	@echo "    make verify        validate packs (+ shaders when glslang is present)"
	@echo "    make pull-cache    adb pull the original app's cubes, then re-extract with them"
	@echo ""
	@echo "  android"
	@echo "    make bundle        $(LOOKS)/  ->  $(ASSETS)/"
	@echo "    make apk           :app:assembleDebug only"
	@echo "    make apk-release   :app:assembleRelease (minified)"
	@echo "    make install       adb install -r  (does not rebuild)"
	@echo "    make run           launch the activity"
	@echo "    make logs          logcat for this app"
	@echo "    make push-looks    refresh packs on the device, no rebuild"
	@echo ""
	@echo "  composed"
	@echo "    make build         bundle + apk"
	@echo "    make go            extract + verify + bundle + apk + install + run"
	@echo ""
	@echo "  nix"
	@echo "    make shell         nix develop (android SDK, jdk17, gradle, python, glslang)"
	@echo "    make fmt           format the flake"
	@echo ""
	@echo "  aliases: x=extract  v=verify  b=bundle  a=apk  i=install"
	@echo "  housekeeping: doctor  clean  distclean"

doctor:
	@echo "python3 : $$(python3 -V 2>&1)"
	@echo "java    : $$(java -version 2>&1 | head -1 || echo missing)"
	@echo "gradle  : $(GRADLE)"
	@echo "nix     : $$(command -v nix || echo missing)"
	@echo "adb     : $$(command -v $(ADB) || echo missing)"
	@echo "sdk     : $${ANDROID_HOME:-$$ANDROID_SDK_ROOT}"
	@echo "package : $(if $(PKG),$(PKG) $$(test -f '$(PKG)' && echo present || echo MISSING),not given - use PKG=path/to/ProCCD.apkm)"
	@echo -n "looks   : "
	@test -f $(LOOKS)/index.json && python3 tools/verify_looks.py $(LOOKS) | tr '\n' ' ' && echo \
	  || echo "none yet - run: make extract PKG=path/to/ProCCD.apkm"

# ------------------------------------------------------------------ look packs
extract-raw: $(LOOKS)/index.json

.PHONY: extract
extract: extract-raw
	@$(MAKE) --no-print-directory derive
$(LOOKS)/index.json:
	@test -n "$(PKG)" || { echo 'no package given. try:  make extract PKG="path/to/ProCCD.apkm"'; exit 2; }
	@test -f "$(PKG)" || { echo "not found: $(PKG)"; exit 2; }
	python3 tools/extract_looks.py --apk "$(PKG)" --out "$(LOOKS)"
	@echo "looks -> $(LOOKS)/   (report: $(LOOKS)/_report.json)"

rextract:
	@test -n "$(PKG)" || { echo 'no package given. try:  make rextract PKG="path/to/ProCCD.apkm"'; exit 2; }
	@test -f "$(PKG)" || { echo "not found: $(PKG)"; exit 2; }
	python3 tools/extract_looks.py --apk "$(PKG)" --out "$(LOOKS)" --fresh \
	  $(if $(wildcard $(DEVICE_LUTS)),--lut-dir $(DEVICE_LUTS),)
	@$(MAKE) --no-print-directory derive

verify:
	@python3 tools/verify_looks.py "$(LOOKS)"
	@if command -v glslangValidator >/dev/null 2>&1; then \
	  python3 tools/dump_glsl.py /tmp/of-glsl >/dev/null; \
	  for f in /tmp/of-glsl/*; do \
	    if glslangValidator "$$f" >/dev/null 2>&1; then echo "glsl ok   $$(basename $$f)"; \
	    else echo "glsl BAD  $$(basename $$f)"; fi; done; \
	else echo "glslangValidator not found (nix develop / apt install glslang-tools)"; fi

pull-cache:
	@test -n "$(PKG)" || { echo 'no package given. try:  make pull-cache PKG="path/to/ProCCD.apkm"'; exit 2; }
	@mkdir -p $(DEVICE_LUTS)
	@for d in \
	  /sdcard/Android/data/$(SRC_ID)/files/update_cache \
	  /sdcard/Android/data/$(SRC_ID)/files/camera_config \
	  /sdcard/Android/data/$(SRC_ID)/files ; do \
	  echo "pulling $$d"; \
	  $(ADB) pull "$$d" "$(DEVICE_LUTS)" >/dev/null 2>&1 || true; done
	@echo "pulled $$(find $(DEVICE_LUTS) -type f 2>/dev/null | wc -l) files"
	python3 tools/extract_looks.py --apk "$(PKG)" --out "$(LOOKS)" --lut-dir "$(DEVICE_LUTS)"

# ---------------------------------------------------------------------- android
bundle:
	@test -f $(LOOKS)/index.json || { echo "no $(LOOKS)/index.json - run: make extract PKG=path/to/ProCCD.apkm"; exit 2; }
	@mkdir -p "$(ASSETS)"
	@rm -rf "$(ASSETS)"/*
	@cp -R "$(LOOKS)"/. "$(ASSETS)"/
	@echo "bundled $$(find "$(ASSETS)" -type f | wc -l) files -> $(ASSETS)"

apk:
	@test -d "$(ASSETS)" && [ -n "$$(ls -A $(ASSETS) 2>/dev/null)" ] || \
	  echo "warning: $(ASSETS) is empty - run: make bundle"
	$(GRADLE) :app:assembleDebug
	@echo "apk -> $(APK_OUT)"

apk-release:
	@test -d "$(ASSETS)" && [ -n "$$(ls -A $(ASSETS) 2>/dev/null)" ] || \
	  echo "warning: $(ASSETS) is empty - run: make bundle"
	$(GRADLE) :app:assembleRelease

install:
	@test -f $(APK_OUT) || { echo "no apk at $(APK_OUT) - run: make apk"; exit 2; }
	$(ADB) install -r $(APK_OUT)

run:
	$(ADB) shell am start -n $(APP_ID)/.MainActivity

logs:
	$(ADB) logcat -s OpenFilm/GL OpenFilm/Camera AndroidRuntime

push-looks:
	@test -d $(LOOKS) || { echo "no $(LOOKS) - run: make extract"; exit 2; }
	@$(ADB) shell run-as $(APP_ID) mkdir -p files/looks
	@cd "$(LOOKS)" && for f in $$(find . -type f); do \
	  $(ADB) shell run-as $(APP_ID) mkdir -p "files/looks/$$(dirname $$f)"; \
	  $(ADB) shell run-as $(APP_ID) sh -c "cat > files/looks/$$f" < "$$f"; done
	@echo "pushed -> $(APP_ID)/files/looks (relaunch the app)"

# --------------------------------------------------------------------- composed
build: bundle apk

go: extract verify bundle apk install run

# -------------------------------------------------------------------------- nix
shell:
	nix develop

fmt:
	nix fmt

# ------------------------------------------------------------------ housekeeping
clean:
	@rm -rf build app/build
	@echo "cleaned build output (kept $(LOOKS)/)"

distclean: clean
	@rm -rf "$(ASSETS)"
	@echo "removed bundled assets (kept $(LOOKS)/ - rm -rf $(LOOKS) to drop those too)"

# short aliases
x: extract
v: verify
b: bundle
a: apk
i: install


derive:
	python3 tools/gen_looks.py --looks $(LOOKS)