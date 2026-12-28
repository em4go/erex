#!/usr/bin/env bash
# Publishes one Erex APK from this Mac to GitHub Releases.
#
#   android/scripts/release-apk.sh 0.3.0
#   android/scripts/release-apk.sh 0.3.0 --notes release-notes.md --yes
#
# No GitHub Actions are used. The script builds and tests the APK locally,
# verifies its package, label and Faro model, installs it on a connected
# phone when there is one, bumps versionName and versionCode, commits the
# bump on dev, and creates a GitHub Release with the APK and its SHA-256.
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: android/scripts/release-apk.sh <version> [options]

<version>  X.Y.Z, greater than the current versionName.

Options:
  --notes FILE       Release notes to use instead of generated notes.
  --yes              Publish without asking.
  --no-install       Do not install on a connected phone.
  --remote NAME      Git remote to push to (default: erex).
  --repo OWNER/NAME  GitHub repository (default: derived from the remote).
  --dry-run          Build and verify, then stop without committing or publishing.
  --help             Show this help.

The APK is ARM64, Android 12 or later, and signed with the Erex upload key
(~/.config/hex-android/keystore.properties). It installs beside the official Hex app.
EOF
}

die() { echo "error: $*" >&2; exit 1; }

version=""
notes_file=""
assume_yes=no
install=yes
remote=erex
repo=""
dry_run=no

while [ $# -gt 0 ]; do
  case "$1" in
    --notes) [ $# -ge 2 ] || die "--notes needs a file"; notes_file=$2; shift 2 ;;
    --yes|-y) assume_yes=yes; shift ;;
    --no-install) install=no; shift ;;
    --remote) [ $# -ge 2 ] || die "--remote needs a name"; remote=$2; shift 2 ;;
    --repo) [ $# -ge 2 ] || die "--repo needs owner/name"; repo=$2; shift 2 ;;
    --dry-run) dry_run=yes; shift ;;
    --help|-h) usage; exit 0 ;;
    -*) die "unknown option: $1" ;;
    *) [ -z "$version" ] || die "only one version is allowed"; version=$1; shift ;;
  esac
done

[ -n "$version" ] || { usage >&2; exit 2; }
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "version must be X.Y.Z"

root=$(git rev-parse --show-toplevel 2>/dev/null) || die "run inside the repository"
cd "$root"

[ "$(git branch --show-current)" = dev ] || die "release from dev"
[ -z "$(git status --porcelain --untracked-files=no)" ] || die "commit or discard tracked changes first"

command -v gh >/dev/null || die "gh is required"
command -v unzip >/dev/null || die "unzip is required"
gh auth status >/dev/null 2>&1 || die "run gh auth login first"

keystore_props=${HEX_ANDROID_KEYSTORE_PROPERTIES:-$HOME/.config/hex-android/keystore.properties}
[ -f "$keystore_props" ] || die "upload keystore properties not found at $keystore_props"

git remote get-url "$remote" >/dev/null 2>&1 || die "remote $remote not found"
if [ -z "$repo" ]; then
  repo=$(git remote get-url "$remote" | sed -E 's#^git@github.com:##; s#^https://github.com/##; s#^ssh://git@github.com/##; s#\.git$##')
fi
[[ "$repo" == */* ]] || die "pass --repo owner/name"

git fetch --quiet "$remote" dev
[ "$(git rev-parse HEAD)" = "$(git rev-parse "$remote/dev")" ] || die "local dev and $remote/dev differ; push or pull first"

tag="erex-v$version"
if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
  die "tag $tag already exists"
fi
if gh api "repos/$repo/git/ref/tags/$tag" >/dev/null 2>&1; then
  die "tag $tag already exists on GitHub"
fi

gradle=android/app/build.gradle.kts
[ -f "$gradle" ] || die "$gradle not found"
current_code=$(sed -n 's/^ *versionCode = \([0-9][0-9]*\).*/\1/p' "$gradle" | head -1)
current_name=$(sed -n 's/^ *versionName = "\([^"]*\)".*/\1/p' "$gradle" | head -1)
[ -n "$current_code" ] && [ -n "$current_name" ] || die "cannot read versionCode and versionName"
next_code=$((current_code + 1))

if ! python3 - "$current_name" "$version" <<'PY'
import sys
old = tuple(map(int, sys.argv[1].split(".")))
new = tuple(map(int, sys.argv[2].split(".")))
raise SystemExit(0 if new > old else 1)
PY
then
  die "version $version must be greater than $current_name"
fi

python3 - "$gradle" "$next_code" "$version" <<'PY'
import re, sys
path, code, name = sys.argv[1], sys.argv[2], sys.argv[3]
text = open(path, encoding="utf-8").read()
text, one = re.subn(r'(?m)^(\s*versionCode = )\d+', r'\g<1>' + code, text, count=1)
text, two = re.subn(r'(?m)^(\s*versionName = )"[^"]*"', r'\g<1>"' + name + '"', text, count=1)
if one != 1 or two != 1:
    raise SystemExit("cannot update versionCode and versionName")
open(path, "w", encoding="utf-8").write(text)
PY

committed=no
cleanup() {
  if [ "$committed" = no ]; then
    git reset -q HEAD -- "$gradle" 2>/dev/null || true
    git checkout -- "$gradle" 2>/dev/null || true
  fi
}
trap cleanup EXIT

java_major() {
  "$1/bin/java" -version 2>&1 | sed -n 's/.* version "\([0-9][0-9]*\).*/\1/p' | head -1
}
homebrew_jdk21=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
major=""
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  major=$(java_major "$JAVA_HOME")
fi
if [ -d "$homebrew_jdk21" ] && { [ -z "$major" ] || [ "$major" -lt 21 ]; }; then
  export JAVA_HOME=$homebrew_jdk21
  major=$(java_major "$JAVA_HOME")
fi
[ -n "${JAVA_HOME:-}" ] || die "set JAVA_HOME to JDK 21"
[ -n "$major" ] || die "cannot read the Java version from $JAVA_HOME"
[ "$major" -ge 21 ] || die "JDK 21 or newer is required; JAVA_HOME is $JAVA_HOME (Java $major)"
export PATH="$JAVA_HOME/bin:$PATH"
echo "Using Java $major from $JAVA_HOME"

echo "Building Erex $version ($next_code)..."
(cd android && ./gradlew :app:assembleRelease --console=plain)

echo "Running the Android tests..."
(cd android && ./gradlew test --rerun-tasks --max-workers=1 --console=plain)

src=android/app/build/outputs/apk/release/app-release.apk
[ -f "$src" ] || die "APK not found at $src"
out="android/build/releases/$version"
mkdir -p "$out"
apk="$out/erex-$version.apk"
cp "$src" "$apk"
sha=$(shasum -a 256 "$apk" | awk '{print $1}')
printf '%s  %s\n' "$sha" "erex-$version.apk" > "$apk.sha256"

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}
aapt2=$(ls "$sdk"/build-tools/*/aapt2 2>/dev/null | tail -1 || true)
[ -n "$aapt2" ] || die "aapt2 not found under $sdk"
badging=$("$aapt2" dump badging "$apk")
printf '%s\n' "$badging" | grep -q "package: name='dev.em4go.erex' versionCode='$next_code' versionName='$version'" || die "unexpected package or version in the APK"
printf '%s\n' "$badging" | grep -q "application-label:'Erex'" || die "unexpected app label in the APK"

model_sha=$(unzip -p "$apk" assets/nwp/es.nwp.bin | shasum -a 256 | awk '{print $1}')
expected_model=$(sed -n 's/^val nwpSha256 = "\(.*\)"/\1/p' "$gradle" | head -1)
[ "$model_sha" = "$expected_model" ] || die "the APK's Faro model does not match nwpSha256"

build_tools=$(dirname "$aapt2")
apksigner="$build_tools/apksigner"
if [ -x "$apksigner" ]; then
  signer=$("$apksigner" verify --print-certs "$apk" | sed -n 's/.*SHA-256 digest: //p' | head -1)
else
  signer="unknown"
fi

size=$(wc -c < "$apk" | tr -d ' ')
echo "Checked: dev.em4go.erex, version $version ($next_code), Erex label, Faro model"
echo "APK: $apk"
echo "Size: $((size / 1000000)) MB"
echo "SHA-256: $sha"
echo "Signing certificate SHA-256: ${signer:-unknown}"

if [ "$install" = yes ] && command -v adb >/dev/null 2>&1; then
  devices=$(adb devices | awk 'NR > 1 && $2 == "device" && $1 !~ /^emulator-/ { print $1 }')
  count=$(printf '%s\n' "$devices" | grep -c . || true)
  if [ "$count" -eq 1 ]; then
    echo "Installing on $devices..."
    adb -s "$devices" install -r "$apk"
  elif [ "$count" -gt 1 ]; then
    echo "Several phones connected; skipping install. Install with: adb -s <serial> install -r $apk"
  else
    echo "No phone connected; skipping install."
  fi
fi

notes="$out/release.md"
if [ -n "$notes_file" ]; then
  [ -f "$notes_file" ] || die "notes file not found: $notes_file"
  cp "$notes_file" "$notes"
else
  previous=$(git tag --list 'erex-v*' --sort=-version:refname | head -1)
  if [ -n "$previous" ]; then
    changes=$(git log --no-merges --pretty='- %s' "$previous..HEAD" | head -40)
  else
    changes=$(git log --no-merges --pretty='- %s' -15)
  fi
  cat > "$notes" <<EOF
# Erex $version

APK for Android 12 or later, ARM64.

- Package: dev.em4go.erex. Installs beside the official Hex app.
- Signature: Erex upload key (certificate SHA-256 ${signer:-unknown}).
- License: GPL-3.0-or-later (upstream Hex is MIT; Erex builds link dkaraush/tinyasr).
- Source: https://github.com/$repo/tree/$tag
- Faro NWP ES model included.

## Changes

$changes

## Install

1. Download erex-$version.apk on your phone.
2. Open it and allow installs from that source if Android asks.
3. Install or update Erex.

SHA-256: $sha
EOF
fi

echo "Release notes: $notes"

if [ "$dry_run" = yes ]; then
  echo "Dry run: nothing committed or published."
  exit 0
fi

if [ "$assume_yes" = no ]; then
  printf "Publish Erex %s to GitHub Releases? [y/N] " "$version"
  read -r answer
  case "$answer" in
    y|Y|yes|YES) ;;
    *) echo "Cancelled; the version change was reverted."; exit 0 ;;
  esac
fi

git add "$gradle"
git commit -m "chore(android): release $version" -m "Version $version ($next_code)."
committed=yes
git push "$remote" dev

gh release create "$tag" \
  --repo "$repo" \
  --target "$(git rev-parse HEAD)" \
  --title "Erex $version" \
  --notes-file "$notes" \
  --latest \
  "$apk" "$apk.sha256"

git fetch --quiet "$remote" --tags

release_url="https://github.com/$repo/releases/tag/$tag"
apk_url="https://github.com/$repo/releases/download/$tag/erex-$version.apk"
echo "Published: $release_url"
echo "APK: $apk_url"
echo "SHA-256: $sha"