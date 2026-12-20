#!/usr/bin/env bash
# makoMuse: eSpeak NG for Piper voices.
#
# sherpa-onnx 2.x no longer turns text into phonemes (its 2.0.0 removed espeak-ng and
# piper-phonemize), and Piper voices need eSpeak NG's phonemes. So the app carries eSpeak NG
# itself, GPL-3.0-or-later like the app:
#   - its source, at a pinned commit (the first release with espeak_TextToPhonemesWithTerminator,
#     which Piper uses, is not out yet), goes to app/src/main/cpp/espeak-ng, where the app's
#     CMake builds the library for the phone;
#   - its English data, compiled here with a build of eSpeak NG for this machine, goes to
#     app/src/main/assets/mako/espeak-ng-data (about 1 MB).
# Both are git-ignored. Needs git, cmake and a C compiler. A second run with both in place does
# nothing.
set -euo pipefail

COMMIT="fe4ad0aa63a91d1ba3b90bb634e6aead00cd8aba"
REPO="https://github.com/espeak-ng/espeak-ng"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP="$ROOT/android/src/android/app"
SRC="$APP/src/main/cpp/espeak-ng"
DATA="$APP/src/main/assets/mako/espeak-ng-data"
STAMP="$APP/src/main/assets/mako/espeak-ng-data.version"

if [ -f "$SRC/.mako-commit" ] && [ "$(cat "$SRC/.mako-commit")" = "$COMMIT" ] &&
   [ -f "$STAMP" ] && [ "$(cat "$STAMP")" = "$COMMIT" ] && [ -f "$DATA/en_dict" ]; then
  echo "== espeak-ng: present (${COMMIT:0:12})"
  exit 0
fi

echo "== espeak-ng: source at ${COMMIT:0:12}"
rm -rf "$SRC"
mkdir -p "$SRC"
git -C "$SRC" init -q
git -C "$SRC" remote add origin "$REPO"
git -C "$SRC" fetch -q --depth 1 origin "$COMMIT"
git -C "$SRC" checkout -q FETCH_HEAD
got="$(git -C "$SRC" rev-parse HEAD)"
if [ "$got" != "$COMMIT" ]; then
  echo "espeak-ng: got commit $got, expected $COMMIT" >&2
  exit 1
fi
rm -rf "$SRC/.git"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
echo "== espeak-ng: a build for this machine, to compile the data"
cmake -S "$SRC" -B "$WORK/host" -DCMAKE_BUILD_TYPE=Release \
  -DENABLE_TESTS=OFF -DCOMPILE_INTONATIONS=OFF -DESPEAK_BUILD_MANPAGES=OFF \
  -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF \
  -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF >/dev/null
cmake --build "$WORK/host" --target espeak-ng-bin -j "$(nproc 2>/dev/null || echo 2)" >"$WORK/build.log" 2>&1 ||
  { cat "$WORK/build.log" >&2; exit 1; }
BIN="$WORK/host/src/espeak-ng"

echo "== espeak-ng: English data"
mkdir -p "$WORK/data/espeak-ng-data" "$WORK/data/dict"
cp -r "$SRC/espeak-ng-data/lang" "$WORK/data/espeak-ng-data/"
cp -r "$SRC/phsource" "$WORK/data/phsource"
(cd "$WORK/data/phsource" && ESPEAK_DATA_PATH="$WORK/data" "$BIN" --compile-intonations >>"$WORK/data.log" 2>&1)
(cd "$WORK/data/phsource" && ESPEAK_DATA_PATH="$WORK/data" "$BIN" --compile-phonemes >>"$WORK/data.log" 2>&1)
cp "$SRC/dictsource/en_rules" "$SRC/dictsource/en_list" "$WORK/data/dict/"
[ -f "$SRC/dictsource/en_emoji" ] && cp "$SRC/dictsource/en_emoji" "$WORK/data/dict/"
(cd "$WORK/data/dict" && ESPEAK_DATA_PATH="$WORK/data" "$BIN" --compile=en >>"$WORK/data.log" 2>&1)

OUT="$WORK/data/espeak-ng-data"
rm -rf "$DATA"
mkdir -p "$DATA/lang/gmw"
for f in phontab phonindex phondata intonations en_dict; do
  [ -s "$OUT/$f" ] || { echo "espeak-ng: $f was not compiled" >&2; exit 1; }
  cp "$OUT/$f" "$DATA/"
done
cp "$OUT"/lang/gmw/en* "$DATA/lang/gmw/"
echo "$COMMIT" > "$STAMP"
echo "$COMMIT" > "$SRC/.mako-commit"
du -sh "$DATA"
