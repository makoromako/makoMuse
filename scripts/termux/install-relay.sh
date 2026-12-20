#!/data/data/com.termux/files/usr/bin/bash
# makoMuse: install the relay on a spare Android phone, in Termux.
#
#   curl -fsSL https://raw.githubusercontent.com/makoromako/makoMuse/main/scripts/termux/install-relay.sh -o install-relay.sh
#   bash install-relay.sh
#
# The relay comes from makoMuse's main branch, the same code the app is built from, so the relay
# and the app speak the same version of the protocol.
#
# What it does, in order (docs/relay-on-android.md explains each step):
#   1. upgrades every Termux package, then installs Python and the tools from Termux's own
#      packages (cryptography comes prebuilt);
#   2. installs the relay's Python packages, with pydantic-core as a prebuilt wheel from the
#      Termux User Repository's pip index, so nothing is compiled on the phone;
#   3. fetches makoMuse's main branch to ~/relay and installs the relay from cloud/ without its
#      extras;
#   4. writes cloud/.env with private settings and two fresh secrets (an existing .env is kept);
#   5. writes the boot script to ~/.termux/boot/relay.sh.
# Running it again upgrades Termux, moves the code to the latest main, reinstalls the Python
# packages and leaves .env and data/ alone.
#
# Settings can be given up front instead of being asked:
#   RELAY_NAME=relay-phone.tail1234.ts.net RELAY_EMAILS=me@example.com,you@example.com bash install-relay.sh

set -euo pipefail

REPO="${RELAY_REPO:-https://github.com/makoromako/makoMuse.git}"
# A branch, tag or commit hash; set RELAY_REF to hold the relay at one version.
REF="${RELAY_REF:-main}"
DIR="${RELAY_SRC:-$HOME/relay}"
PORT="${RELAY_PORT:-8787}"
TUR_INDEX="https://termux-user-repository.github.io/pypi/"

say() { printf '\n== %s\n' "$*"; }

if [ -z "${PREFIX:-}" ] || [ ! -d "$PREFIX" ] || ! command -v pkg >/dev/null 2>&1; then
    echo "Run this in Termux on the phone that will host the relay." >&2
    exit 1
fi

say "Keeping the phone awake while this runs"
termux-wake-lock || true

say "Upgrading every Termux package"
# Termux is a rolling release and doesn't support partial upgrades: installing new packages on
# top of old ones breaks them (a new libcurl on an old OpenSSL stops git with "cannot locate
# symbol"). Changed config files take the new version too (the old one is kept as .dpkg-old),
# so nothing stops to ask. apt rather than pkg: pkg picks a mirror with curl, which is exactly
# what a partial upgrade breaks, while apt downloads on its own.
export DEBIAN_FRONTEND=noninteractive
APT_OPTS=(-y -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confnew)
apt-get update
apt-get "${APT_OPTS[@]}" full-upgrade

say "Installing Termux packages"
apt-get "${APT_OPTS[@]}" install python python-pip python-cryptography git curl procps nano sqlite
python --version
# Termux refuses `pip install --upgrade pip`; pip is updated with Termux's packages.

say "Installing the relay's Python packages (pydantic-core prebuilt from the Termux User Repository)"
pip install --upgrade \
    --extra-index-url "$TUR_INDEX" \
    --only-binary pydantic-core \
    fastapi uvicorn httpx python-multipart websockets
python -c "import fastapi, pydantic; print('fastapi', fastapi.__version__, '/ pydantic', pydantic.VERSION)"

say "Getting the relay's code: makoMuse at ${REF:0:12}"
[ -d "$DIR/.git" ] || git init -q "$DIR"
git -C "$DIR" fetch -q --depth 1 "$REPO" "$REF"
# .env, data/ and the logs are untracked, so moving to another commit leaves them in place.
git -C "$DIR" -c advice.detachedHead=false checkout -q --detach FETCH_HEAD
git -C "$DIR" log -1 --format='%h %cd %s' --date=short
cd "$DIR/cloud"
# --no-deps: the relay declares uvicorn[standard], whose extras are C extensions; the plain
# packages above are all it needs.
pip install . --no-deps
mkdir -p data
nanomuse-cloud --help >/dev/null

if [ -f .env ]; then
    say "Keeping the existing cloud/.env"
else
    say "Writing cloud/.env"
    name="${RELAY_NAME:-}"
    if [ -z "$name" ]; then
        echo "The phone's full Tailscale name, from the Tailscale admin console's Machines page"
        echo "(for example relay-phone.tail1234.ts.net). Leave empty to fill it in later:"
        read -r name || true
    fi
    emails="${RELAY_EMAILS:-}"
    while [ -z "$emails" ]; do
        echo "The e-mail addresses that may sign in, separated by commas (check the spelling):"
        read -r emails || { echo "No addresses given; run again, or set RELAY_EMAILS." >&2; exit 1; }
    done
    secret="$(python -c 'import secrets; print(secrets.token_hex(32))')"
    admin="$(python -c 'import secrets; print(secrets.token_hex(32))')"
    base="http://${name:-relay-phone.your-tailnet.ts.net}:$PORT"
    umask 077
    cat > .env <<EOF
# makoMuse relay on this phone. Kept out of git. Back up CLOUD_SECRET with data/cloud.db.
CLOUD_SECRET=$secret
CLOUD_ADMIN_TOKEN=$admin
CLOUD_DB=$DIR/cloud/data/cloud.db
PUBLIC_BASE=$base
# Sign-in codes are written to relay.log on this phone.
CODE_SENDER=log
# Private: no record of chat turns, no training set, no media, nothing fetched on its own.
RECORD_TURNS=0
IMPROVE_DEFAULT=0
CLOUD_MEDIA_ENABLED=0
GITHUB_COLLECT=0
CLOUD_GEOIP=0
# Only these addresses may sign in.
SIGNUP_OPEN=0
ALLOWED_IDENTIFIERS=$emails
# Optional: listen on the phone's Tailscale address only (100.x.y.z) instead of every network.
# RELAY_HOST=
EOF
    chmod 600 .env
    echo "Your admin token (also in cloud/.env): $admin"
fi
# makoMuse: the app's Piper voices are about 60 MB each; the relay's own default limit is 32 MB.
if ! grep -q '^BLOB_MAX_BYTES=' .env; then
    say "Letting the relay keep files up to 128 MB (Piper voices)"
    printf '# Piper voices from the app are about 60 MB each.\nBLOB_MAX_BYTES=134217728\n' >> .env
fi

say "Writing the boot script"
mkdir -p "$HOME/.termux/boot"
{
    printf '#!/data/data/com.termux/files/usr/bin/sh\n'
    printf 'RELAY_DIR="%s"\n' "$DIR/cloud"
    printf 'PORT="%s"\n' "$PORT"
    cat <<'BOOT'
# makoMuse: starts the relay when the phone boots, and again whenever it stops.
#
# Written by install-relay.sh; Termux:Boot runs it at startup (open the Termux:Boot app once so
# Android lets it). Each start reads .env afresh in a subshell, so after editing .env,
# `pkill -f nanomuse-cloud` applies it within 10 seconds. The relay refuses to start unless
# RECORD_TURNS=0, so a missing or broken .env can never leave it keeping your chats.

PREFIX=/data/data/com.termux/files/usr
export PATH="$PREFIX/bin:$PATH"

cd "$RELAY_DIR" || exit 1
termux-wake-lock

while true; do
  (
    [ -f .env ] || { echo "$(date) missing .env" >> boot.log; exit 1; }
    set -a; . ./.env; set +a
    [ "$RECORD_TURNS" = "0" ] || { echo "$(date) RECORD_TURNS is not 0, not starting" >> boot.log; exit 1; }
    exec nanomuse-cloud --host "${RELAY_HOST:-0.0.0.0}" --port "$PORT" >> relay.log 2>&1
  )
  echo "$(date) relay stopped (exit $?), restarting in 10 s" >> boot.log
  sleep 10
done
BOOT
} > "$HOME/.termux/boot/relay.sh"
chmod +x "$HOME/.termux/boot/relay.sh"

say "Done"
cat <<EOF
Next:
  1. Test it by hand:   cd $DIR/cloud && set -a && . ./.env && set +a && nanomuse-cloud --port $PORT
     then, in a second Termux session:   curl http://127.0.0.1:$PORT/healthz
     Stop it with Ctrl+C.
  2. Open the Termux:Boot app once.
  3. Restart the phone, don't touch it, and after three minutes check from another device:
     curl http://<the phone's Tailscale name>:$PORT/healthz
  4. In makoMuse: Settings > Relay > enter http://<the phone's Tailscale name>:$PORT > Check > Use this server,
     then sign in with one of the e-mail addresses. The code is in the log:
     grep "verification code" $DIR/cloud/relay.log | tail -5
EOF
