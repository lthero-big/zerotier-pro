#!/usr/bin/env bash
set -euo pipefail

BUILD_TYPE="${1:-release}"
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CORE_DIR="$REPO_ROOT/externals/core"
PATCH_FILE="$REPO_ROOT/tools/core-patches/0001-jni-1.16.2.patch"
PATCH_APPLIED=0

cleanup() {
  if [[ "$PATCH_APPLIED" -eq 1 ]]; then
    echo "Reverting ZeroTierOne submodule JNI patch..."
    git -C "$CORE_DIR" apply -R "$PATCH_FILE" || true
  fi
}
trap cleanup EXIT

cd "$REPO_ROOT"
if git -C "$CORE_DIR" apply --check "$PATCH_FILE" 2>/dev/null; then
  echo "Applying ZeroTierOne 1.16.2 JNI patch..."
  git -C "$CORE_DIR" apply "$PATCH_FILE"
  PATCH_APPLIED=1
else
  echo "JNI patch already applied, continuing..."
fi

if [[ "$BUILD_TYPE" == "debug" ]]; then
  TASK=":app:assembleDebug"
  OUT_DIR="app/build/outputs/apk/debug"
else
  TASK=":app:assembleRelease"
  OUT_DIR="app/build/outputs/apk/release"
fi

./gradlew :app:testDebugUnitTest "$TASK" --no-daemon

for apk in "$OUT_DIR"/*.apk; do
  [[ -f "$apk" ]] || continue
  echo "APK   : $apk"
  sha256sum "$apk"
done
