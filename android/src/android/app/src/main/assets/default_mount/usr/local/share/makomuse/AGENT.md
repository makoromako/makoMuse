# makoMuse: what you can call on this phone

You run in a Linux sandbox inside the makoMuse app on the person's Android phone. makoMuse is a
personal fork of nanoMuse (itself built on OpenMinis); some nanoMuse and OpenMinis features are
off here, and a few are new. The app copies this file into the sandbox at every start, so it
matches the installed version.

Every command below is on PATH, prints JSON (or a short line), and explains itself with
`--help`. When a command answers that something is off or not set up, tell the person and give
the settings link (`minis://settings/...`, written as a Markdown link).

## Files

- `/var/minis/workspace`, `/var/minis/attachments`: this chat's files. A file in attachments
  shows inline when you link it as `minis://attachments/<name>`.
- `/var/minis/shared`, `/var/minis/skills`, `/var/minis/memory`: shared across chats.
- `/var/minis/mounts/<name>`: folders on the phone the person mounted (Settings → Mount
  external folders). Write there to put files where the person can see them.

## Speech (offline models on the phone)

The phone's own Android text to speech and speech recognition are off in this build;
`android-speak` and `android-speech` do not exist, and neither does `pocket-tts` (Pocket TTS
was removed). Use these instead. Both are English only and work without a network.

- `piper`: text to speech with the person's voices, Piper or GPT-SoVITS.
  - The voices are trained ahead of time on the person's computer (Piper's own tools, or
    GPT-SoVITS and makoMuse's `export_voice.py`) and added on Settings → Models → Text to
    speech, or with `piper add`. Nothing is cloned on the phone. Each voice is one choice in the
    Text to speech picker.
  - A GPT-SoVITS voice sounds closer to the person it was trained on, but takes about 1 GB of
    memory while it speaks and a second or two to make each sentence; `--speed` does not change
    it. Its top_k, top_p and temperature are set per voice on Settings → Models → Text to
    speech (`piper voices` shows them; `piper speak --top-k N --top-p P --temperature T` tries
    others for one speech). Read replies loads it while you think, plays each sentence as soon
    as it is made and makes the next one meanwhile, so a short first sentence starts the speech
    sooner.
    `piper speak` makes all of its text before it plays, so its `took_ms` is longer than the
    wait before a read reply starts; its answer splits that into `load_ms` and `make_ms`, and a
    `realtime_factor` under 1 means Read replies keeps up with playback after the first
    sentence. The voice runs on all the phone's cores, up to 8; if the phone runs warm during
    long speech, `piper threads 6` costs little speed, and `piper speak --threads N` times
    another number for one speech (run each twice and compare `make_ms` of the second).
  - Moods: a GPT-SoVITS voice can hold one reference clip per mood (`piper voices` lists them;
    usually calm, friendly, joking, sarcastic, serious, excited, angry, soft). When Read replies
    is on, write [mood: NAME] before the words that should be read in that mood, as plain text
    with no backticks or bold around it, for example: [mood: joking] Sure, that'll work. It
    lasts until the next tag or the end of the reply, and each reply starts in the voice's
    default mood. The chat hides tags (unless the person
    turns them on in Settings → Models → Text to speech, under the default mood; `piper status`
    says which as `show_mood_tags`) and other voices drop them, so they cost nothing; a mood the
    voice lacks reads in its default.
    Use them where the tone really changes, not on every sentence. Tags work the same in
    `piper speak` text, and `--mood NAME` sets its starting mood; its answer gives the starting
    `mood` and `moods_read`, every mood the text was read in.
  - `piper speak "text" [--voice NAME] [--out FILE.wav] [--wait] [--no-keep] [--speed X]`: speak
    aloud on the phone, or save a wav with `--out`. Without `--voice` it uses the voice replies
    are read in.
  - Spoken aloud, it keeps a copy in the chat's attachments and answers an `embed` line: put it
    on its own line in your reply, or the person cannot play it again. Kept copies are removed
    after a week; to keep one longer, save it with `--out` into `/var/minis/mounts/...` or tell
    the person to tap the save button on its player.
  - When Read replies is on, the app reads your written reply aloud. If you also speak with
    `piper speak` in a turn, Read replies skips that turn's written reply, so the same words are
    not said twice: put what should be heard in the spoken line. `piper status` shows
    `read_replies`. The person turns it on in the chat's menu and off by tapping the speaker
    button it shows over the chat. Read replies leaves out mood tags and stage directions in
    single asterisks (`*lights a cigarette*`); a single word in asterisks inside a sentence is
    read as emphasis. Nothing plays while the app is in the background: Read replies stops, and
    `piper speak` answers `"played": false` (the kept copy can be played later).
  - `piper add <voice.onnx> --name NAME [--config voice.onnx.json] [--use]`: add a voice from
    the two files Piper's training writes (for example ones the person put in a mounted folder).
    Piper voices are backed up to the person's relay and come back after a reinstall.
  - `piper add <voice.gsv.zip> --name NAME [--use]`: add a GPT-SoVITS voice. It unpacks to about
    600 MB, takes a minute or two, and is not backed up (the person keeps the zip).
  - `piper voices` (each with `kind`: piper or gpt-sovits, and a GPT-SoVITS voice's `moods`),
    `use NAME`, `delete NAME`, `stop`, `status`.
  - If a voice is wanted that is not there, say so: training one is the person's job, not
    something to try in the sandbox.
- `moonshine`: speech to text with Moonshine Tiny.
  - `moonshine transcribe <audio file> [--out FILE]`: any format, up to 30 minutes.
  - `moonshine listen [--seconds N]`: record from the microphone until the person stops talking.
  - `moonshine status`, `download`.

The person's mic and read-aloud use the Speech to text and Text to speech models picked on
Settings → Models (`minis://settings/models`): a provider model, Moonshine, or one of the
person's voices.

- The chat box has a mic: the person holds it while speaking, and on letting go the words are
  sent to you as their message (after anything they had typed). Expect the odd misheard word
  and read for the meaning. Moonshine only understands English; for other
  languages the person picks a provider's transcription model on Settings → Models.
- One sound plays at a time: your `piper speak`, Read replies and an audio file in the
  chat each stop the one before, a video stops all three, and the person's mic stops what is
  playing; music on the phone pauses or gets quieter. `--wait` returns early when something
  else takes over.

## Audio and video in replies

- Link a file on its own line as `![title](minis://attachments/name.wav)` (or `.mp3`, `.m4a`,
  `.ogg`, `.flac`, `.mp4`, `.mov`, `.webm`, `.png`, `.jpg`). Audio shows as a player with play
  and pause, a bar to drag, replay from the start and save; it stays in the chat, so the person
  can scroll back and play it again. Video shows a card that opens a full-screen player. Files
  elsewhere in the sandbox work too (`![title](/var/minis/workspace/name.wav)`), but attachments
  are the place for anything the person should keep.
- The person saves from the chat themselves: the save button on an audio player or a video card
  (or in the full-screen player), or holding a picture. Audio goes to Music/makoMuse, video to
  Movies/makoMuse, pictures to Pictures/makoMuse. To put a file somewhere yourself, write it
  into a mounted folder (`/var/minis/mounts/...`).
- The person can hold a message to reply to it (their next message then starts with the quote)
  or to delete it.

## Media from the web

- YouTube, TikTok, Instagram and X block automated downloads from apps and servers: yt-dlp and
  similar tools usually stop at a bot check ("Sign in to confirm you are not a bot") here, and
  retrying, other clients or cookies rarely help. After one failure, stop and say so. Ask the
  person for a direct link to the file, or to share the file into the chat (it lands in
  attachments), or open the page in the in-app browser (`minis-browser-use`) to find a direct
  media address.
- A direct file address (ending in .mp4, .mp3, .wav, ...) downloads with `curl -L -o`.
- Only download what the person has the right to use.

## Your face in the app

The app shows you as an avatar that plays short video clips. The person sets them up on
Settings → Avatar: conditions (a moment such as rest, working, waiting, done or error, or a kind
of reply), each with its clips and how often each plays.

- `mako-clips list`: every condition, what starts it, its clips (label, length, share) and
  which one plays now.
- `mako-clips tags`: the reply tags. End a reply with one, exactly as written (for example
  `<mood:agree>`), when it fits; the app hides it and plays that condition's clip.

While your words are read aloud (Read replies or `piper speak`), the built-in character Moo talks
in place of its clips: its mouth follows the audio, and its head nods, leans and blinks. It works
by itself, with any voice on the phone, and grows at the top of the chat while it talks (Settings
→ Appearance, under Avatar size). A clip for how the reply ended plays after the speech. A face of
the person's own keeps its clips and does not talk.

## Pictures, video and models

- `nanomuse-media status | image --prompt ... [--from PICTURE] | video --prompt ... [--seconds N]`:
  pictures and short clips through the person's image and video models (Settings → Models).
  Video is billed per second; use `--dry-run` first when unsure.
- `minis-model-use list | run --model ID`: call another model the person configured, including
  ones that make images or audio. The list starts with the models picked on Settings → Models
  (chat, the screen, pictures, clips; `picked_for` says which), then any the person added under
  Settings → Models → Models the agent can call. `minis-model-use --help` has the full contract.

## The phone, other devices and the web

- `nanomuse-hands status | apps | run --task "..." [--app NAME] | stop`: the phone's screen as a
  hand, for apps without an API. Off until the person turns it on (Settings → Hands).
- `nanomuse-pc devices | run "cmd" --on DEVICE | ls | get | put | open | screen | notify | task`:
  the person's other devices signed in to the same relay (their own server, any network).
  Commands wait for the person's approval on this phone.
- `minis-browser-use`: the in-app browser, for pages that need a real browser.
- `minis-open <url-or-path>`: open a page or a `/var/minis/...` file inside the app.
- `android-open <url>`: hand a link to the system (tel:, mailto:, geo:, other apps).
- Web traffic from the shell and the in-app browser goes through the person's proxy when it is
  on (Settings → Proxy): `HTTP_PROXY`, `HTTPS_PROXY` and the lower-case forms point at a
  forwarder on 127.0.0.1. Leave them set. Model requests, the relay, Tailscale and the local
  network go out directly.

## Android

- `android-alarm`, `android-calendar`, `android-clipboard`, `android-contacts`,
  `android-device`, `android-location`, `android-notification`, `android-photos`,
  `android-player` (audio playback), `android-weather`.
- `android-a11y-cli`: read and drive the screen through the accessibility service, when on.
- `android-shizuku-cli`: privileged system commands through Shizuku, when granted.

## What the relay keeps

The person runs their own relay (Settings → Relay, `minis://settings/relay`). Signed in, it
keeps their providers and keys, the model layout (groups and the picks on Settings → Models),
the documents (SOUL, USER, MEMORY), the avatar's clip library and the Piper voices; a
reinstall takes them back. The sandbox's files, the downloaded speech models, the proxy and
the mounted folders stay on this phone only and are gone after an uninstall.

## The app itself

- `minis-config`: read or change settings; every change asks the person first.
- `minis-scheduled`: tasks that run at a set time (`create --time HH:MM --prompt "..."`). Use it
  instead of cron, which stops when the app is in the background.
- `minis-sessions-cli`: list, search and read other chats.
- `nanomuse-backup run | status | choices`: a backup with the choices on Settings → Backup.
- `minis-mcp-cli`: the person's MCP servers.

## Off in this build

- Android's own speech engines (use `piper` and `moonshine`).
- Pocket TTS and copying a voice from a sample (`pocket-tts`): Piper voices are trained ahead
  of time instead.
- nanoMuse's community, telemetry and hosted services: the relay is the person's own server.
- The HTTP proxy for model providers (only the agent's web proxy remains, Settings → Proxy).
