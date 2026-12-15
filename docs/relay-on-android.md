# Running your relay on a spare Android phone

The relay (`cloud/`) gives your devices one account, the hub that lets them reach each other, and chat sync. In makoMuse it is the only server the app talks to besides your own model providers, and there is no default one: you run it yourself. This page sets it up on a spare Android phone with Termux, reached through Tailscale, so nothing is exposed to the internet.

It is an unofficial path: upstream documents the relay with Docker on a server. These steps were checked against the relay's source and current Termux, Tailscale and package pages; run the go/no-go test in step 5 before relying on it.

## What you need

- A spare phone on Android 8 or later, on power all the time.
- A Tailscale account (the free plan is enough).
- A model provider key, already working in makoMuse. The relay hosts no models (no `UPSTREAM_KEY`), so chat always goes from the app straight to your provider.
- The e-mail addresses of everyone who will sign in.
- Your everyday phone with Tailscale, for the checks in step 5. A computer is needed only on Android 12, 12L or 13, for `adb` in step 2.

## 1. Prepare the phone

1. Factory reset if you can, then install Android updates.
2. Keep it on a charger. Turn on a charging limit if the phone has one (*Protect battery*, *Adaptive charging*, an 80% cap), or use a smart plug. Keep it ventilated.
3. Set the screen lock to **None** or **Swipe**. With a PIN, pattern or password, Android keeps app data locked after a restart until someone unlocks the phone, so the relay stays down after a power cut. The cost: anyone holding the phone can open Termux and read the relay's database. If you keep a PIN, unlock the phone after every restart.
4. Turn on Developer options: Settings → About phone → tap *Build number* seven times.

## 2. Termux and Android's limits

1. Install **Termux** and **Termux:Boot** from F-Droid, each in the version F-Droid marks as suggested (Termux 0.118.3, Termux:Boot 0.8.1). The old version numbers are expected: the app is only the terminal, and the script fetches current Python and tools from Termux's package repository. Skip the 0.119 betas and the Google Play build, which is made from a different code base, has Termux:Boot built in and doesn't match these steps. Both apps must come from the same place.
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

1. Install Tailscale on the spare phone, sign in and switch it on; allow Android's connection request. Use the account you'll use on every other device (for example *Sign in with Google* with the same Google account): a device signed in with another account lands on a separate tailnet and can't see the relay.
2. Settings → Network & internet → VPN (Samsung: Connections → More connection settings → VPN). Tailscale is listed only after it has connected once; *Add VPN profile* is for typing in a work VPN, not this. Tap the gear next to Tailscale → **Always-on VPN** on. Leave *Block connections without VPN* off, and on a Pixel 7 or later leave *VPN by Google* off.
3. Set Tailscale's battery use to **Unrestricted**.
4. In the Tailscale admin console, Machines → the spare phone's ⋯ menu:
   - **Edit machine name**, for example `relay-phone`.
   - **Disable key expiry**, or the phone drops off your tailnet after 180 days.
5. Check that MagicDNS is on. The phone's page shows its full name, `relay-phone.<your-tailnet>.ts.net`. The relay's address is that name with `http://` in front and `:8787` after it. If a device cannot resolve the name, the phone's `100.x` Tailscale address works too; the app accepts both over `http://`.
6. Install Tailscale on every device that will use the relay, signed in with the same account, and switch it on. Android runs one VPN at a time.

People with their own Tailscale accounts can join too: invite them to your tailnet (the free Personal plan allows 6 users) or share only the spare phone with them from its ⋯ menu. Their addresses also go in `ALLOWED_IDENTIFIERS`.

Never forward port 8787 on your router. Traffic inside the tailnet is already encrypted.

## 4. Install the relay

In Termux on the spare phone:

```sh
curl -fsSL https://raw.githubusercontent.com/makoromako/makoMuse/main/scripts/termux/install-relay.sh -o install-relay.sh
bash install-relay.sh
```

[`scripts/termux/install-relay.sh`](../scripts/termux/install-relay.sh) asks for the phone's Tailscale name and the e-mail addresses that may sign in, then:

- upgrades every Termux package first (Termux doesn't support partly upgraded packages), then installs Python, `python-cryptography` (prebuilt by Termux) and the tools from Termux's packages;
- installs FastAPI, Uvicorn, HTTPX, python-multipart and websockets, taking `pydantic-core` as a prebuilt wheel from the [Termux User Repository's pip index](https://termux-user-repository.github.io/pypi/), so nothing is compiled on the phone (`--only-binary` makes pip stop with an error instead of building Rust if no wheel matches);
- fetches makoMuse's `main` branch to `~/relay`, the same code the app is built from, and installs the relay from `cloud/` with `--no-deps` (its declared `uvicorn[standard]` pulls C extensions);
- writes `cloud/.env` with two fresh secrets and the private settings below, readable only by Termux;
- writes the boot script to `~/.termux/boot/relay.sh`. It restarts the relay whenever it stops and won't start it unless `RECORD_TURNS=0`.

Don't run `pip install --upgrade pip`: Termux refuses it, and pip is updated with Termux's packages. The upgrade and installs take several minutes; leave Termux open until it prints *Done*. To let more people sign in later, add their addresses to `ALLOWED_IDENTIFIERS` in `~/relay/cloud/.env`, then run `pkill -f nanomuse-cloud`.

### The settings in `.env`

| Setting | What it does |
| --- | --- |
| `RECORD_TURNS=0` | Keeps no record of chat turns, and no files: pictures and media in synced chats stay on the device they were made on, while their text and file names sync. The relay's default is 1. The boot script refuses to start the relay unless this is 0. |
| `SIGNUP_OPEN=0`, `ALLOWED_IDENTIFIERS` | Only the listed addresses can sign in. A misspelled but valid-looking address is accepted silently and locks that person out. |
| `CODE_SENDER=log` | Sign-in codes go to `relay.log` on the phone instead of e-mail. |
| `GITHUB_COLLECT=0`, `CLOUD_GEOIP=0` | Turn off the only calls the relay makes by itself: GitHub repository stats every six hours, and a one-time download of an IP-location database. |
| `IMPROVE_DEFAULT=0`, `CLOUD_MEDIA_ENABLED=0` | Already off in this setup; written out so the file says so. |
| `CLOUD_SECRET` | Keys the hashes and encryption of sign-in addresses, and the encryption of synced API keys. A new secret orphans every account and its synced keys, so back it up with the database. |
| `PUBLIC_BASE` | The relay's own address. If you skipped the name during the install, put it in now. |

Sync is not set here. Each account switches it in makoMuse under Settings → Relay: **Sync conversations between my devices** keeps the text of your chats in `cloud.db`, and **Sync API providers between my devices** keeps your providers, models and keys there, encrypted with a key derived from `CLOUD_SECRET`. Your SOUL, USER and memory documents sync whenever you are signed in. **Sync images and media** has no effect on this relay while `RECORD_TURNS=0`.

## 5. Test, then let it start by itself

```sh
cd ~/relay/cloud && set -a && . ./.env && set +a && nanomuse-cloud --port 8787
```

While it runs by hand, its log prints in this Termux window, sign-in codes included; `relay.log` only fills when the boot script starts the relay.

On your everyday phone, with Tailscale on and signed in to the same account, open `http://relay-phone.<your-tailnet>.ts.net:8787/healthz` in Chrome. It should show `{"ok":true,"version":"0.33.0",...}`. From a computer on the tailnet, `curl` with the same address does the same. Stop the relay with Ctrl+C.

Open the Termux:Boot app once so Android lets it run at startup.

**Go/no-go:** restart the spare phone and don't touch it. After three minutes, reload the `/healthz` page on your everyday phone. If it answers, the relay comes back on its own after a power cut. If it doesn't, `~/relay/cloud/boot.log` shows whether the boot script ran.

After editing `.env`, `pkill -f nanomuse-cloud` restarts the relay with the new settings within 10 seconds.

## 6. Connect your devices

- **makoMuse:** Settings → Relay → enter `http://relay-phone.<your-tailnet>.ts.net:8787` → **Set server**, which checks the address and saves it; the line under the box changes from "No relay yet" to `Server: …`. Then enter one of the allowed addresses → **Send code**, and read the code on the spare phone with `grep "verification code" ~/relay/cloud/relay.log | tail -5` (a line like `verification code for y…@gmail.com (email): 123456`). If the relay is running by hand, the code prints in its Termux window instead. A code lasts 10 minutes. Sign in before your first chat: signing in hides chats made while signed out.
- **nanoMuse Desktop:** set `NANOMUSE_CLOUD_URL=http://relay-phone.<your-tailnet>.ts.net:8787` in the environment it starts in.
- **Web console:** `http://relay-phone.<your-tailnet>.ts.net:8787/app/` from any tailnet device.
- **Admin page:** `http://relay-phone.<your-tailnet>.ts.net:8787/app/admin/`. The first time, enter `CLOUD_ADMIN_TOKEN` with a username and a password of at least 10 characters to create the first admin account. From then on the page asks for that username and password, and the token no longer opens it.

## 7. Backups and updates

- **Backups:** `cloud.db` holds the accounts, the synced text of your chats, your synced documents and the encrypted API keys; `.env` holds the secret that unlocks the addresses and keys. Keep copies together and private:

  ```sh
  cd ~/relay/cloud && sqlite3 data/cloud.db ".backup data/cloud-backup.db"
  ```

- **Updating the relay:** after you install a new makoMuse build on your phones, run `bash install-relay.sh` again on the spare phone (it moves the code to the latest `main`, reinstalls and keeps `.env` and `data/`), then `pkill -f nanomuse-cloud`. Updating both from the same `main` keeps the relay and the app on the same version of the protocol.
- **What comes back after a reinstall:** sign in to the same account and the app takes back your chats, your providers with their keys, SOUL, USER and MEMORY, the model layout (groups, the picks on Settings → Models, hidden models) and the avatar's clip library (its conditions and the clips themselves, kept even with `RECORD_TURNS=0`). These two need a relay installed or updated on or after 15 December 2026; an older relay refuses them, and the app keeps working without them.
- **Termux upgrades:** upgrade Termux by running `install-relay.sh` again rather than `pkg upgrade` alone. When Termux moves Python to a new minor version, it removes pip-installed packages and the relay stops; the script upgrades everything, then puts the relay's packages back. Run the go/no-go test afterwards.
- **Logs:** `: > ~/relay/cloud/relay.log` empties the log while the relay runs.

## Troubleshooting

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| `[Process completed (signal 9)]`, or the relay stops at random | Child process limit or battery restrictions | Step 2 |
| Nothing answers after a restart | Secure screen lock, Termux:Boot never opened, or autostart blocked | Steps 1 and 5; no new line in `boot.log` means the script never ran |
| `/healthz` answers on the spare phone, not from another device | Tailscale off on one side, the other device signed in to a different Tailscale account, or the name doesn't resolve | Check both devices in Tailscale; try the `100.x` address |
| Settings → VPN shows only *Add VPN profile* | Tailscale has never connected on that phone | Switch Tailscale on and allow the connection request (step 3) |
| **Send code** does nothing | The relay address was not saved | Tap **Set server** (step 6) and wait for `Server: …` under the box |
| No code in `relay.log` after Send code | The relay is running by hand, so its log goes to that Termux window | Look there, or restart the spare phone so the boot script runs it |
| pip starts compiling `pydantic-core`, or finds no matching version | No Termux wheel for that version yet | Try again later, or `pkg install rust` and install without the extra index (slow) |
| `ModuleNotFoundError` after `pkg upgrade` | Python moved to a new minor version | Run `install-relay.sh` again |
| `CANNOT LINK EXECUTABLE` ... `cannot locate symbol`, for example when git or curl runs | Termux's packages are partly upgraded | `apt update && apt full-upgrade -y` (`pkg` needs curl, so it fails too), then run `install-relay.sh` again |
| An allowed person can't sign in | Typo in `ALLOWED_IDENTIFIERS` | Fix `.env`, then `pkill -f nanomuse-cloud` |
| Pictures in synced chats show only as file names on other devices | `RECORD_TURNS=0` keeps no files | Expected with this setup |
| Chat fails with "no model key configured" | The app is using one of the relay's listed models | Pick your own provider for chat |
