{
  description = "OpenFilm - a film-look camera with no paywall (Android app + look-pack extractor)";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs = { self, nixpkgs }:
    let
      # Only Linux is wired to the Android toolchain (that is what has been exercised).
      # `devShells.tools` is the portable subset: python3 + glslang, works on darwin too.
      linuxSystems = [ "x86_64-linux" "aarch64-linux" ];
      allSystems = linuxSystems ++ [ "x86_64-darwin" "aarch64-darwin" ];

      mkPkgs = system: import nixpkgs {
        inherit system;
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;   # required by androidenv
        };
      };

      # Android SDK assembled from nixpkgs, so nothing is downloaded by hand and no
      # GitHub API call is involved. Bump the versions here when you move to a new
      # compileSdk.
      androidFor = pkgs: pkgs.androidenv.composeAndroidPackages {
        platformVersions = [ "34" ];
        buildToolsVersions = [ "34.0.0" ];
        includeEmulator = false;
        includeSystemImages = false;
        includeSources = false;
        includeNDK = false;
      };

      sdkPath = sdk: "${sdk}/libexec/android-sdk";

      # Gradle 8 is what AGP 8.5 wants; fall back to the default attribute on
      # nixpkgs revisions that do not expose gradle_8.
      gradleFor = pkgs: pkgs.gradle_8 or pkgs.gradle;

      # numpy + pillow for tools/gen_looks.py, inside the shell so that
      # `make derive` never has to spawn a nix shell of its own.
      pythonFor = pkgs: pkgs.python3.withPackages (ps: [ ps.numpy ps.pillow ]);

      commonShell = pkgs: pkgs.mkShell {
        packages = [ (pythonFor pkgs) pkgs.glslang pkgs.nixpkgs-fmt ];
        shellHook = ''
          echo "OpenFilm tools - python $(python3 -V 2>&1 | cut -d' ' -f2), glslang from nixpkgs"
          echo "  make extract PKG=path/to/ProCCD.apkm"
          echo "  make verify"
        '';
      };

      androidShell = pkgs:
        let
          android = androidFor pkgs;
          sdk = android.androidsdk;
          gradle = gradleFor pkgs;
          buildTools = "${sdkPath sdk}/build-tools/34.0.0";
        in
        pkgs.mkShell {
          packages = [
            pkgs.jdk17
            gradle
            (pythonFor pkgs)
            pkgs.glslang
            pkgs.nixpkgs-fmt
            sdk
          ];

          JAVA_HOME = pkgs.jdk17.home;
          ANDROID_HOME = sdkPath sdk;
          ANDROID_SDK_ROOT = sdkPath sdk;
          # SDK lives in the nix store (read-only); keep Gradle's own state writable.
          # ANDROID_USER_HOME is exported by the Makefile (absolute)
          GRADLE_USER_HOME = "./.gradle-home";
          # Stop AGP from fetching aapt2 from Maven - use the one in the SDK.
          GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${buildTools}/aapt2";

          shellHook = ''
            echo "OpenFilm dev shell"
            echo "  java    $(java -version 2>&1 | head -1)"
            echo "  gradle  $(gradle --version 2>/dev/null | sed -n 's/^Gradle //p' | head -1)"
            echo "  android ${sdkPath sdk}"
            if [ ! -f local.properties ]; then
              echo "sdk.dir=${sdkPath sdk}" > local.properties
              echo "  wrote local.properties"
            fi
            echo ""
            echo "  make extract PKG=... | make verify | make build | make install"
          '';
        };

      eachSystem = systems: f:
        nixpkgs.lib.genAttrs systems (system: f (mkPkgs system));
    in
    {
      devShells = eachSystem linuxSystems (pkgs: {
        default = androidShell pkgs;
        tools = commonShell pkgs;
      }) // eachSystem [ "x86_64-darwin" "aarch64-darwin" ] (pkgs: {
        # macOS: build with Android Studio's SDK, use this shell for python/glslang.
        tools = commonShell pkgs;
      });

      formatter = eachSystem allSystems (pkgs: pkgs.nixpkgs-fmt);

      # `nix run .#doctor` - same environment, answered without a shell.
      apps = eachSystem linuxSystems (pkgs:
        let
          env = androidShell pkgs;
          wrapped = pkgs.writeShellApplication {
            name = "openfilm-doctor";
            runtimeInputs = env.nativeBuildInputs ++ env.buildInputs;
            text = ''
              cd "$(git rev-parse --show-toplevel 2>/dev/null || echo .)"
              export JAVA_HOME="${pkgs.jdk17.home}"
              export ANDROID_HOME="${sdkPath (androidFor pkgs).androidsdk}"
              export ANDROID_SDK_ROOT="$ANDROID_HOME"
              echo "java    $(java -version 2>&1 | head -1)"
              echo "android $ANDROID_HOME"
              echo "python3 $(python3 -V 2>&1 | cut -d' ' -f2)"
              echo "glslang $(glslangValidator --version 2>/dev/null | head -1)"
              test -f looks/index.json && echo "looks   $(python3 tools/verify_looks.py looks | head -1)" \
                || echo "looks   none yet - run: make extract PKG=path/to/ProCCD.apkm"
            '';
          };
        in {
          doctor = {
            type = "app";
            program = "${wrapped}/bin/openfilm-doctor";
          };
        });
    };
}
