#!/usr/bin/env bash
# makoMuse: fetches the sherpa-onnx Android library (Apache-2.0) into app/libs/ and the Silero
# VAD model into assets/mako/, pinned by version and SHA-256. It is the build with ONNX Runtime linked in, so it brings no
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

# fetch <url> <sha256> <dest>: download unless the file is there with the right checksum
fetch() {
  local url="$1" want="$2" dest="$3" name
  name="$(basename "$dest")"
  mkdir -p "$(dirname "$dest")"
  if [ -f "$dest" ] && [ "$(sha "$dest")" = "$want" ]; then
    echo "== $name: present"
    return 0
  fi
  echo "== $name: downloading"
  curl -fsSL --retry 3 -o "$dest.part" "$url"
  local got
  got="$(sha "$dest.part")"
  if [ "$got" != "$want" ]; then
    rm -f "$dest.part"
    echo "$name: checksum mismatch (got $got)" >&2
    exit 1
  fi
  mv "$dest.part" "$dest"
  echo "== $name: ready"
}

# The Silero v5 voice activity model (MIT) the voice panel runs through sherpa-onnx.
VAD_SHA256="6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396"
VAD_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx"
fetch "$VAD_URL" "$VAD_SHA256" "$ROOT/android/src/android/app/src/main/assets/mako/silero_vad_v5.onnx"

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
