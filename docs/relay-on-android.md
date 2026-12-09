# Running your relay on a spare Android phone

The relay (`cloud/`) gives your devices one account, the hub that lets them reach each other, and chat sync. In makoMuse it is the only server the app talks to besides your own model providers, and there is no default one: you run it yourself. This page sets it up on a spare Android phone with Termux, reached through Tailscale, so nothing is exposed to the internet.

It is an unofficial path: upstream documents the relay with Docker on a server. These steps were checked against the relay's source and current Termux, Tailscale and package pages; run the go/no-go test in step 5 before relying on it.

## What you need

- A spare phone on Android 8 or later, on power all the time.
- A Tailscale account (the free plan is enough).
- A model provider key, already working in makoMuse. The relay hosts no models (no `UPSTREAM_KEY`), so chat always goes from the app straight to your provider.
- The e-mail addresses of everyone who will sign in.

## 1. Prepare the phone

1. Factory reset if you can, then install Android updates.
2. Keep it on a charger. Turn on a charging limit if the phone has one (*Protect battery*, *Adaptive charging*, an 80% cap), or use a smart plug. Keep it ventilated.
3. Set the screen lock to **None** or **Swipe**. With a PIN, pattern or password, Android keeps app data locked after a restart until someone unlocks the phone, so the relay stays down after a power cut. The cost: anyone holding the phone can open Termux and read the relay's database. If you keep a PIN, unlock the phone after every restart.
4. Turn on Developer options: Settings → About phone → tap *Build number* seven times.

## 2. Termux and Android's limits

1. Install **Termux** and **Termux:Boot** from F-Droid, or both from their GitHub releases. They must come from the same place; don't mix in the Google Play build.
2. Settings → Apps → Termux → Battery → **Unrestricted**; the same for Termux:Boot. On Samsung, Xiaomi, OnePlus and similar phones, also allow autostart and keep both off any "sleeping apps" list.
3. Turn off Android's child process limit, which kills Termux with `[Process completed (signal 9)]`:
   - Android 14 and later: Settings → System → Developer options → **Disable child process restrictions**.
   - Android 12, 12L and 13, from a computer with `adb` (Android 12 needs only the first two):

     ```sh
     adb shell "/system/bin/device_config set_sync_disabled_for_tests persistent"
     adb shell "/system/bin/device_config put activity_manager max_phantom_processes 2147483647"
     adb shell "settings put global settings_enable_monitor_phantom_procs false"
     ```

## 3. Tailscale

1. Install Tailscale on the spare phone and sign in.
2. Settings → Network & internet → VPN (Samsung: Connections → More connection settings → VPN) → the gear next to Tailscale → **Always-on VPN** on. Leave *Block connections without VPN* off.
3. Set Tailscale's battery use to **Unrestricted**.
4. In the Tailscale admin console, Machines → the spare phone's ⋯ menu:
   - **Edit machine name**, for example `relay-phone`.
   - **Disable key expiry**, or the phone drops off your tailnet after 180 days.
5. Check that MagicDNS is on. The phone's page shows its full name, `relay-phone.<your-tailnet>.ts.net`. The relay's address is that name with `http://` in front and `:8787` after it. If a device cannot resolve the name, the phone's `100.x` Tailscale address works too; the app accepts both over `http://`.
6. Install Tailscale on every device that will use the relay, signed in to the same tailnet. Android runs one VPN at a time.

Never forward port 8787 on your router. Traffic inside the tailnet is already encrypted.

## 4. Install the relay

makoMuse is a private repository, so the phone can't download from it without signing in. Save [`scripts/termux/install-relay.sh`](../scripts/termux/install-relay.sh) to the spare phone's Downloads folder: open it on GitHub in a browser signed in to your account and download the raw file, or send it to the phone any other way. Then, in Termux:

```sh
termux-setup-storage            # once; allow access when Android asks
cp ~/storage/downloads/install-relay.sh ~/
bash ~/install-relay.sh
```

The script asks for the phone's Tailscale name and the e-mail addresses that may sign in, then:

- installs Python, `python-cryptography` (prebuilt by Termux) and the tools from Termux's packages;
- installs FastAPI, Uvicorn, HTTPX, python-multipart and websockets, taking `pydantic-core` as a prebuilt wheel from the [Termux User Repository's pip index](https://termux-user-repository.github.io/pypi/), so nothing is compiled on the phone (`--only-binary` makes pip stop with an error instead of building Rust if no wheel matches);
- fetches the relay's code to `~/relay` from the public upstream nanoMuse repository, at the commit makoMuse is built on (`RELAY_REF` in the script; makoMuse doesn't change `cloud/`), and installs it from `cloud/` with `--no-deps` (its declared `uvicorn[standard]` pulls C extensions);
- writes `cloud/.env` with two fresh secrets and the private settings below, readable only by Termux;
- writes the boot script to `~/.termux/boot/relay.sh`. It restarts the relay whenever it stops and won't start it unless `RECORD_TURNS=0`.

Don't run `pip install --upgrade pip`: Termux refuses it, and pip is updated with `pkg`.

### The settings in `.env`

| Setting | What it does |
| --- | --- |
| `RECORD_TURNS=0` | Keeps no record of chat turns. The relay's default is 1. The boot script refuses to start the relay unless this is 0. |
| `SIGNUP_OPEN=0`, `ALLOWED_IDENTIFIERS` | Only the listed addresses can sign in. A misspelled but valid-looking address is accepted silently and locks that person out. |
| `CODE_SENDER=log` | Sign-in codes go to `relay.log` on the phone instead of e-mail. |
| `GITHUB_COLLECT=0`, `CLOUD_GEOIP=0` | Turn off the only calls the relay makes by itself: GitHub repository stats every six hours, and a one-time download of an IP-location database. |
| `IMPROVE_DEFAULT=0`, `CLOUD_MEDIA_ENABLED=0` | Already off in this setup; written out so the file says so. |
| `CLOUD_SECRET` | Keys the hashes and encryption of sign-in addresses. A new secret orphans every account, so back it up with the database. |
| `PUBLIC_BASE` | The relay's own address. If you skipped the name during the install, put it in now. |

Conversation sync is not a setting here: it keeps the text of your chats in `cloud.db` so your devices show the same history, and each account switches it under Settings → Relay in the app.

## 5. Test, then let it start by itself

```sh
cd ~/relay/cloud && set -a && . ./.env && set +a && nanomuse-cloud --port 8787
```

In a second Termux session (swipe in from the left edge, *New session*), `curl http://127.0.0.1:8787/healthz` should answer `{"ok":true,...}`. From your laptop on the tailnet, `curl http://relay-phone.<your-tailnet>.ts.net:8787/healthz` should answer the same. Stop it with Ctrl+C.

Open the Termux:Boot app once so Android lets it run at startup.

**Go/no-go:** restart the phone and don't touch it. After three minutes, run the same `curl` from your laptop. If it answers, the relay comes back on its own after a power cut. If it doesn't, `~/relay/cloud/boot.log` shows whether the boot script ran.

After editing `.env`, `pkill -f nanomuse-cloud` restarts the relay with the new settings within 10 seconds.

## 6. Connect your devices

- **makoMuse:** Settings → Relay → enter `http://relay-phone.<your-tailnet>.ts.net:8787` → **Check** → **Use this server**, then sign in with one of the allowed addresses. The code is in the log: `grep "verification code" ~/relay/cloud/relay.log | tail -5`.
- **nanoMuse Desktop:** set `NANOMUSE_CLOUD_URL=http://relay-phone.<your-tailnet>.ts.net:8787` in the environment it starts in.
- **Web console:** `http://relay-phone.<your-tailnet>.ts.net:8787/app/` from any tailnet device.
- **Admin page:** `http://relay-phone.<your-tailnet>.ts.net:8787/app/admin/`; paste `CLOUD_ADMIN_TOKEN` into the page's token field.

## 7. Backups and updates

- **Backups:** `cloud.db` holds the accounts and the synced text of your chats; `.env` holds the secret. Keep copies together and private:

  ```sh
  cd ~/relay/cloud && sqlite3 data/cloud.db ".backup data/cloud-backup.db"
  ```

- **Updating the relay:** when makoMuse takes in a newer nanoMuse, `RELAY_REF` in the script moves with it. Copy the new script to the phone the same way, run `bash ~/install-relay.sh` (it moves the code to that commit, reinstalls and keeps `.env` and `data/`), then `pkill -f nanomuse-cloud`. Keeping the relay on the same commit as the app means both speak the same version of the protocol.
- **Termux upgrades:** don't run `pkg upgrade` as routine on this phone. When Termux moves Python to a new minor version, it removes pip-installed packages and the relay stops. After an upgrade that changes `python --version`, run `install-relay.sh` again, then the go/no-go test.
- **Logs:** `: > ~/relay/cloud/relay.log` empties the log while the relay runs.

## Troubleshooting

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| `[Process completed (signal 9)]`, or the relay stops at random | Child process limit or battery restrictions | Step 2 |
| Nothing answers after a restart | Secure screen lock, Termux:Boot never opened, or autostart blocked | Steps 1 and 5; no new line in `boot.log` means the script never ran |
| `/healthz` answers on the phone, not from the laptop | Tailscale off on one side, or the name doesn't resolve | Check both devices in Tailscale; try the `100.x` address |
| pip starts compiling `pydantic-core`, or finds no matching version | No Termux wheel for that version yet | Try again later, or `pkg install rust` and install without the extra index (slow) |
| `ModuleNotFoundError` after `pkg upgrade` | Python moved to a new minor version | Run `install-relay.sh` again |
| An allowed person can't sign in | Typo in `ALLOWED_IDENTIFIERS` | Fix `.env`, then `pkill -f nanomuse-cloud` |
| Chat fails with "no model key configured" | The app is using one of the relay's listed models | Pick your own provider for chat |
