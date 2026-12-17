#!/usr/bin/env bash
# makoMuse: fetches the sherpa-onnx Android library (Apache-2.0) into app/libs/, pinned by
# version and SHA-256. It is the build with ONNX Runtime linked in, so it brings no
# libonnxruntime.so of its own to clash with the voice activity detector's. The app uses it for
# speech models on the phone; the models themselves download in the app.
#
#   bash scripts/android/fetch-sherpa.sh
set -euo pipefail

VERSION="2.0.4"
SHA256="0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"
NAME="sherpa-onnx-static-link-onnxruntime-${VERSION}.aar"
URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${VERSION}/${NAME}"

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
LIBS="$ROOT/android/src/android/app/libs"
DEST="$LIBS/$NAME"

sha() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }

mkdir -p "$LIBS"
if [ -f "$DEST" ] && [ "$(sha "$DEST")" = "$SHA256" ]; then
  echo "== $NAME: present"
  exit 0
fi

echo "== $NAME: downloading"
tmp="$DEST.part"
curl -fsSL --retry 3 -o "$tmp" "$URL"
got="$(sha "$tmp")"
if [ "$got" != "$SHA256" ]; then
  rm -f "$tmp"
  echo "$NAME: checksum mismatch (got $got)" >&2
  exit 1
fi
mv "$tmp" "$DEST"
# older versions left behind would be picked up by nothing, but they take space
find "$LIBS" -maxdepth 1 -name 'sherpa-onnx-*.aar' ! -name "$NAME" -delete
echo "== $NAME: ready"
