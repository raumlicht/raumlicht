{
  description = "Raumlicht: Android app for LED strips (for WLED) with camera-based LED mapping";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-26.05";
    flake-utils.url = "github:numtide/flake-utils";
  };

  outputs = { self, nixpkgs, flake-utils }:
    flake-utils.lib.eachSystem [ "x86_64-linux" "aarch64-linux" "x86_64-darwin" "aarch64-darwin" ] (system:
      let
        pkgs = import nixpkgs {
          inherit system;
          config = {
            android_sdk.accept_license = true;
            allowUnfree = true;
          };
        };

        # Keep in sync with compileSdk / buildToolsVersion in app/build.gradle.kts.
        compileSdk = "37.0";
        buildTools = "37.0.0";

        androidComposition = pkgs.androidenv.composeAndroidPackages {
          platformVersions = [ compileSdk ];
          buildToolsVersions = [ buildTools ];
          includeEmulator = false;
          includeSystemImages = false;
          includeNDK = false;
        };
        androidSdk = androidComposition.androidsdk;
        sdkRoot = "${androidSdk}/libexec/android-sdk";
        jdk = pkgs.jdk21;
      in
      {
        devShells.default = pkgs.mkShell {
          packages = [ androidSdk jdk pkgs.git pkgs.curl pkgs.jq ];

          ANDROID_HOME = sdkRoot;
          ANDROID_SDK_ROOT = sdkRoot;
          JAVA_HOME = jdk.home;
          # aapt2 downloaded from Maven is a generic Linux binary that does not run on NixOS;
          # point AGP at the SDK's (patched) aapt2 instead.
          GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdkRoot}/build-tools/${buildTools}/aapt2";

          shellHook = ''
            # A stray LD_LIBRARY_PATH from the outer shell can break nix-built binaries.
            unset LD_LIBRARY_PATH
            echo "sdk.dir=${sdkRoot}" > local.properties
          '';
        };
      });
}
