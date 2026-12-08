#!/data/data/com.termux/files/usr/bin/sh
# makoMuse: starts the relay when the phone boots, and again whenever it stops.
#
# install-relay.sh copies this to ~/.termux/boot/relay.sh; Termux:Boot runs it at startup
# (open the Termux:Boot app once so Android lets it). Each start reads .env afresh in a
# subshell, so after editing .env, `pkill -f nanomuse-cloud` applies it within 10 seconds.
# The relay refuses to start unless RECORD_TURNS=0, so a missing or broken .env can never
# leave it keeping your chats.

PREFIX=/data/data/com.termux/files/usr
export PATH="$PREFIX/bin:$PATH"
RELAY_DIR="${RELAY_DIR:-/data/data/com.termux/files/home/makoMuse/cloud}"
PORT="${RELAY_PORT:-8787}"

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
