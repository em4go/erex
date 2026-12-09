# Erex

Erex is an unofficial Android fork of Hex. It is not affiliated with Anomaly or the official Hex app. Only the Android app in `android/` is changed by this fork; the Rust, desktop and site code is an unmodified mirror of Hex. The fork also removes the upstream GitHub Actions workflows, so nothing deploys or publishes automatically.

The Android app adds the Faro NWP ES Spanish next-word model: https://huggingface.co/emagodev/faro-nwp-es

## Android

- applicationId: `dev.em4go.erex`
- app name: Erex
- launcher mark: Hex's for now
- build and keyboard setup: [android/README.md](android/README.md)

## Releases

GitHub Actions are disabled in this fork. There are no automatic builds, deploys or releases. To publish an APK:

```sh
android/scripts/release-apk.sh 0.3.0
```

The script builds and tests the APK locally, checks the package, label and Faro model, installs it on a connected phone if there is one, bumps `versionName` and `versionCode`, and creates a GitHub Release tagged `erex-v0.3.0` with the APK and its SHA-256. It uses no Actions minutes. The APK is ARM64, Android 12 or later and debug-signed. It installs beside the official Hex app.

## Keeping up with Hex

The code outside `android/` mirrors upstream Hex, except this README and `.github/workflows`, which this fork removes. Inside `android/`, this fork adds the Spanish keyboard and dictation work, the Erex applicationId and app name, the fork notice, the Faro NWP ES model, the Spanish UI translation and the build-time rebrand. The UI strings stay upstream except `values-es`, which holds the fork's Spanish translation; a Gradle task copies the resources and replaces `Hex` with `Erex` at build time, so new upstream strings are rebranded automatically.

```sh
git fetch upstream
git merge upstream/dev
```

If an upstream merge brings workflow files back, they stay inert because Actions is disabled in the repository settings. Use the release script above instead of re-enabling them.

The upstream is https://github.com/anomalyco/hex. The desktop app described upstream is Hex's, not Erex's; this repository mirrors its code.