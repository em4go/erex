# Erex

Erex is an unofficial Android fork of Hex. It is not affiliated with Anomaly or the official Hex app. Only the Android app in `android/` is changed by this fork; everything else in this repository is an unmodified mirror of Hex.

The Android app adds the Faro NWP ES Spanish next-word model: https://huggingface.co/emagodev/faro-nwp-es

## Android

- applicationId: `dev.em4go.erex`
- app name: Erex
- launcher mark: Hex's for now
- build and keyboard setup: [android/README.md](android/README.md)

## Keeping up with Hex

Everything outside `android/` is upstream Hex. Inside `android/`, this fork adds the Spanish keyboard and dictation work, the Erex applicationId and app name, the fork notice, the Faro NWP ES model, the Spanish UI translation and the build-time rebrand. The UI strings stay upstream except `values-es`, which holds the fork's Spanish translation; a Gradle task copies the resources and replaces `Hex` with `Erex` at build time, so new upstream strings are rebranded automatically.

```sh
git fetch upstream
git merge upstream/dev
```

The upstream is https://github.com/anomalyco/hex. The desktop app described upstream is Hex's, not Erex's; this repository mirrors its code.