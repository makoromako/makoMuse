#!/data/data/com.termux/files/usr/bin/bash
# makoMuse: install the relay on a spare Android phone, in Termux.
#
#   curl -fsSL https://raw.githubusercontent.com/makoromako/makoMuse/main/scripts/termux/install-relay.sh -o install-relay.sh
#   bash install-relay.sh
#
# What it does, in order (docs/relay-on-android.md explains each step):
#   1. installs Python and the tools from Termux's own packages (cryptography comes prebuilt);
#   2. installs the relay's Python packages, with pydantic-core as a prebuilt wheel from the
#      Termux User Repository's pip index, so nothing is compiled on the phone;
#   3. clones makoMuse to ~/makoMuse and installs the relay from cloud/ without its extras;
#   4. writes cloud/.env with private settings and two fresh secrets (an existing .env is kept);
#   5. puts the boot script in ~/.termux/boot/.
# Running it again updates the code and the packages and leaves .env and data/ alone.
#
# Settings can be given up front instead of being asked:
#   RELAY_NAME=relay-phone.tail1234.ts.net RELAY_EMAILS=me@example.com,you@example.com bash install-relay.sh

set -euo pipefail

REPO="${MAKOMUSE_REPO:-https://github.com/makoromako/makoMuse.git}"
DIR="${MAKOMUSE_DIR:-$HOME/makoMuse}"
PORT="${RELAY_PORT:-8787}"
TUR_INDEX="https://termux-user-repository.github.io/pypi/"

say() { printf '\n== %s\n' "$*"; }

if [ -z "${PREFIX:-}" ] || [ ! -d "$PREFIX" ] || ! command -v pkg >/dev/null 2>&1; then
    echo "Run this in Termux on the phone that will host the relay." >&2
    exit 1
fi

say "Keeping the phone awake while this runs"
termux-wake-lock || true

say "Installing Termux packages"
pkg update -y
pkg install -y python python-pip python-cryptography git curl procps nano sqlite
python --version
# Termux refuses `pip install --upgrade pip`; pip is updated with pkg.

say "Installing the relay's Python packages (pydantic-core prebuilt from the Termux User Repository)"
pip install --upgrade \
    --extra-index-url "$TUR_INDEX" \
    --only-binary pydantic-core \
    fastapi uvicorn httpx python-multipart websockets
python -c "import fastapi, pydantic; print('fastapi', fastapi.__version__, '/ pydantic', pydantic.VERSION)"

say "Getting makoMuse"
if [ -d "$DIR/.git" ]; then
    git -C "$DIR" pull --ff-only
else
    git clone --depth 1 "$REPO" "$DIR"
fi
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

say "Installing the boot script"
mkdir -p "$HOME/.termux/boot"
sed "s#^RELAY_DIR=.*#RELAY_DIR=\"\${RELAY_DIR:-$DIR/cloud}\"#" "$DIR/scripts/termux/relay-boot.sh" > "$HOME/.termux/boot/relay.sh"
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
