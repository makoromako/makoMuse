<!-- makoMuse: this section is the fork's; everything under the line is upstream nanoMuse's README, kept for merges. -->
<p align="center">
  <img src="assets/brand/makomuse-logo.png" alt="makoMuse" width="200">
</p>

# makoMuse

makoMuse is a personal fork of [nanoMuse](https://github.com/nano-muse/nanoMuse) for Android. It installs next to nanoMuse (its own app id, `io.github.makomuse.app`), talks to no nanoMuse service, and keeps its cross-device features on a relay you run yourself.

What is different from nanoMuse:

- **No nanoMuse Cloud.** There is no default relay. Settings → Relay takes the address of your own (see below) and signs in to it. No allowance, invitations, announcements, star prompts, release check, About, privacy or feedback rows, and no relay-hosted models.
- **Nothing is collected.** Turn events, the thumbs under replies, the question after a Stop and uploads of own-key turns are off and gone from the screens.
- **Its own logo.** Two dark triangles on the launcher icon (all three icon styles and themed icons), notifications and the sign-in screens.
- **English only.** No language pickers; other languages are left out of the APK.
- **Simpler screens.** No Ideas tab, no "Describe a new face" in the avatar studio.
- **Chat background** is any color, picked on a gradient bar.
- **Bubble colours.** Your bubbles and the agent's each take a colour from three sliders (colour, saturation, brightness) in Settings → Appearance; the words on them turn dark or light to stay readable.
- **Moo.** The agent is called Moo until you rename it, with its own character: a clip for rest, work, wait, done and wrong. A clip plays without zooming or moving, every clip but rest plays to its end before the next one, and moods change with a plain cut; the avatar page names the clip that is playing.
- **Clips and when they play.** The avatar page keeps a library of clips: as many as you like, each under a condition (nothing running, working, waiting for you, a reply finished, something went wrong, or a reply that matches). A reply condition matches by a description the agent reads (it tags its reply, and the tag is hidden) or by words in the reply. The clips of one condition split 100% between them, apart from every other condition (change one share and the rest of that condition make room), and *Test* plays one. Conditions can be added, renamed, reordered, switched off and deleted. The library and its clips are backed up to your relay.
- **Audio in replies plays like a player.** An audio file in a reply has play and pause, a bar to drag to any point, the time, and replay from the start. One player serves the whole chat, so a clip keeps playing while its message scrolls away, and every earlier clip stays playable where it was left. When the agent speaks with Pocket TTS, a copy is kept in the chat's attachments for the reply to carry. Sandbox paths (`/var/minis/...`) in a reply now find their file, as `minis://` links did.
- **Save from chat.** Hold a picture or video in a reply (or the video in the full-screen player) and tap *Save to device*: pictures go to Pictures/makoMuse, clips to Movies/makoMuse.
- **Reply to a message.** Hold a message, tap *Reply*, and the next message carries the quote. Pictures and videos in a reply can be held too; the quote names the file.
- **Delete one message.** Hold a message (or select text in a reply) and tap *Delete message*. An agent reply goes with its steps; the rest of the chat stays. Upstream's *Delete From Here* is not offered.
- **Quieter defaults.** The agent's steps are hidden and text starts at the smallest size (both in Settings → Appearance). A finished reply notifies as "Response Ready".
- **Usage over time.** Settings → Usage adds the last 24 hours and 7 days next to all time, and a trend chart per metric.
- **Relay first.** A fresh install opens on the relay sign-in; *I have my own API key* is the other way in.
- **Relay status.** While signed in, a dot on Settings → Relay and on the Relay page shows the last check, made with *Check* on the Relay page: green for 5 minutes after your relay answered, yellow until 30 minutes, red for 30 minutes after a failed check, grey otherwise. Nothing is checked on its own.
- **OpenRouter pictures and clips.** The picture picker lists every OpenRouter image model (its own list, read once a day), and OpenRouter's video models can be chosen for clips; they run through OpenRouter's picture and video APIs.
- **Models come back after a reinstall.** Besides the providers and keys, the relay keeps the model layout: model groups, the picks on Settings → Models (chat, screen, pictures, clips), hidden models and what each model can do. A fresh install signed in to the same account takes it back. It needs a relay updated after 14 December 2026; the documents (SOUL, USER, MEMORY) also come back now, which the app did not read before.
- **A proxy for the agent's web traffic.** Settings → Proxy, under Relay, takes an HTTP or SOCKS5 proxy with a user name and password (typed, or pasted as one line from the provider's page). The in-app browser and the agent's commands (curl, wget, pip, git, Python) go through it; model requests, the relay and the local network do not. *Test* shows the address websites see and sets the row's dot with the Relay dot's rules: green for 5 minutes after a good test, yellow until 30, red after a failed one, grey otherwise. Upstream's HTTP proxy for model providers is gone, and so is the Manage providers row (providers are on the Models page).
- **A guide for the agent.** The sandbox has `/usr/local/share/makomuse/AGENT.md`, refreshed at every start: every command on the phone, what each is for, what is off in this build, how to put audio in a reply, and that YouTube and similar sites stop automated downloads (ask for a direct file instead of retrying). `mako-clips` shows the agent its own clip library: each condition, its clips and shares, and the reply tags that play one.
- **Speech models on Settings → Models.** Speech to text (ASR) and text to speech (TTS) sit with the other picks, each with a picker like theirs: *Automatic*, the phone's own engine, and every provider's speech models. OpenRouter's come from its own speech and transcription lists (read once a day) and run on its `/audio/speech` and `/audio/transcriptions` endpoints; a speech model's voices can be chosen there too. The picks travel with the model layout to your relay.
- **Agent tools, fixed from use.** `android-speak speak --out <file>` saves speech with the Text to speech model (or the phone's voice) instead of playing it; `nanomuse-media` stops on `-h`, a stray word or an unknown option before anything is billed, and takes `--dry-run`; image edits through OpenRouter go to `/images` with the pictures as references; browser screenshots come in the page's CSS pixels, the same pixels a click uses; and what a command writes into a mounted folder whose bind did not take is carried to the folder on the phone, with a line in the output saying so.
- **A mic in the chat box.** Tap it and speak: it starts listening at once, and your words land in the chat box as text with the speech to text model chosen on Models (tap again to stop, the keyboard key to go back to typing). It stays beside send, so you can add speech to what you typed. Settings → Appearance can hide it. A chat's menu no longer has *Token Usage*.
- **Speech on the phone, offline.** The Speech to text and Text to speech pickers on Settings → Models offer two models that run on the phone through [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx): Moonshine Tiny (English) for the voice panel and Pocket TTS for reading replies aloud. Each downloads once when you tap it (about 30 MB and 98 MB, checked against a pinned SHA-256) and then needs no network; Automatic falls back to them when no provider model is set. Pocket speaks in the voice of a short sample: one of the three it comes with, one you record, an audio file, or a voice the agent cloned. The agent has them as `pocket-tts` (speak or save a wav, clone and pick voices) and `moonshine` (transcribe a file or a take from the microphone). The downloads live in the app's storage, so uninstalling removes them.
- **No system speech.** Android's own text to speech and speech recognition are gone: their rows in the pickers, the read-aloud fallback, and the agent's `android-speak` and `android-speech`. The voice panel's voice detection runs on sherpa-onnx too, with the same Silero v5 model, so the APK no longer carries a second ONNX Runtime and WebRTC audio processing.
- **Picture budget as a setting.** Settings → Models sets how many MB of pictures one request may carry (1 to 50, 25 by default); older pictures past it are left out without a notice. Adding a mounted folder starts the picker in DCIM/makoMuse, and the Artifacts page lists each file with its time and size only.
- **Video through DeepInfra.** Pick a DeepInfra provider as the video model (Settings → Models) and the agent's clips go through DeepInfra's video models.

The switches live in one file, [`MakoMuse.kt`](android/src/android/app/src/main/java/io/github/nanomuse/MakoMuse.kt), and every change to upstream code is marked `// makoMuse:` so new nanoMuse versions can be merged in. The logo is [`assets/brand/makomuse-mark.svg`](assets/brand/makomuse-mark.svg); `python3 scripts/makomuse-icons.py` writes every app icon and the logo above from it. Run it after each merge, since nanoMuse's own icons come back with upstream's `gen-android-icons.py`.

## Get the APK

1. Open the **Actions** tab, then the latest **Android** run (or *Run workflow* to start one).
2. When it shows a green check, download **makoMuse-debug-apk** under *Artifacts*. It is a zip; the APK is inside.
3. Open the APK on the phone and allow installs from that app when asked. Android 8 or later, 64-bit ARM.

Only the **Android** workflow is on; nanoMuse's others (tests, Docker, desktop, iOS, website) are turned off in the Actions tab because this fork doesn't use them. A workflow file that a nanoMuse merge adds starts out on, so turn it off there after merging.

## Run your relay on a spare Android phone

[docs/relay-on-android.md](docs/relay-on-android.md) sets up the relay on a spare phone with Termux and Tailscale; [`scripts/termux/install-relay.sh`](scripts/termux/install-relay.sh) does the installing.

---

<p align="center">
  <img src="https://raw.githubusercontent.com/nano-muse/nanoMuse/main/assets/brand/nanomuse-cover.png" alt="nanoMuse: an open-source personal agent for every device you own">
</p>

<p align="center">
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/README.md">English</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_zh.md">简体中文</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_zh-TW.md">繁體中文</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_es.md">Español</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_fr.md">Français</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_id.md">Bahasa Indonesia</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_ja.md">日本語</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_ko.md">한국어</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_ru.md">Русский</a> |
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/docs/readme/README_vi.md">Tiếng Việt</a>
</p>
<p align="center">
  <a href="https://trendshift.io/repositories/286894?utm_source=trendshift-badge&amp;utm_medium=badge&amp;utm_campaign=badge-trendshift-286894" target="_blank" rel="noopener noreferrer"><img src="https://trendshift.io/api/badge/trendshift/repositories/286894/daily?language=Swift" alt="nano-muse%2FnanoMuse | Trendshift" width="250" height="55"/></a>
</p>
<p align="center">
  <a href="https://github.com/nano-muse/nanoMuse/stargazers"><img src="https://img.shields.io/github/stars/nano-muse/nanoMuse?style=flat&label=stars" alt="GitHub stars"></a>
  <a href="https://github.com/nano-muse/nanoMuse/releases"><img src="https://img.shields.io/github/downloads/nano-muse/nanoMuse/total?label=downloads" alt="Downloads"></a>
  <img src="https://hits.sh/github.com/nano-muse/nanoMuse.svg?label=visitors&color=0a66e4&extraCount=16719" alt="Visitors">
  <a href="https://github.com/nano-muse/nanoMuse/actions/workflows/ci.yml"><img src="https://github.com/nano-muse/nanoMuse/actions/workflows/ci.yml/badge.svg?branch=main" alt="Test Suite"></a>
  <a href="https://github.com/nano-muse/nanoMuse/blob/main/LICENSE"><img src="https://img.shields.io/github/license/nano-muse/nanoMuse?label=license" alt="GPL-3.0-or-later"></a>
  <a href="https://arxiv.org/abs/2610.08699"><img src="https://img.shields.io/badge/arXiv-2610.08699-b31b1b" alt="Paper on arXiv"></a>
  <br>
  <a href="https://demo.nanomuse.dev/"><img src="https://img.shields.io/badge/Try_it-demo.nanomuse.dev-0a66e4" alt="Try it in the browser"></a>
  <a href="https://nanomuse.cn/"><img src="https://img.shields.io/badge/Website-nanomuse.cn-0a66e4" alt="Website"></a>
  <a href="https://discord.gg/bkTySmm28X"><img src="https://img.shields.io/badge/Discord-join-5865F2?logo=discord&logoColor=white" alt="Discord"></a>
</p>

<p align="center">
  Follow &amp; join:
  <a href="https://x.com/nanoMuse_Agent"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/community/x-dark.svg"><img src="docs/images/community/x.svg" width="18" height="18" alt=""></picture>&nbsp;X</a> ·
  <a href="https://www.xiaohongshu.com/user/profile/64a55d07000000002a03469e"><img src="docs/images/community/xiaohongshu.svg" width="18" height="18" alt="">&nbsp;Xiaohongshu</a> ·
  <a href="https://nanomuse.cn/community/#wechat"><img src="docs/images/community/wechat.svg" width="18" height="18" alt="">&nbsp;WeChat group</a> ·
  <a href="https://nanomuse.cn/community/#feishu"><img src="docs/images/community/feishu.svg" width="18" height="18" alt="">&nbsp;Feishu group</a> ·
  <a href="https://discord.gg/bkTySmm28X"><img src="docs/images/community/discord.svg" width="18" height="18" alt="">&nbsp;Discord</a>
</p>

**nanoMuse is an open-source personal agent for every device you own.** One agent with a name and a look of its own, in the style of Meta's [Muse](https://about.fb.com/news/2026/09/introducing-muse-personal-ai-agent/): it does things instead of answering questions, keeps working while the app is closed, remembers you, and stops to ask before anything you could not undo.

*nano* means the whole set, small enough to run and deploy yourself: the phone app, the desktop app, the web console and the relay that joins them are all in this repository, under GPL-3.0-or-later. **[Free, open source, non-profit. Let's build it together.](CONTRIBUTING.md)** Sign in and you get a free allowance of model use on the community relay (the developer pays for it); when it is gone, [use your own key](docs/own-key.md). The same relay runs on a server of yours, so nothing has to leave your house. Latest: **1.0.11 Lantern**, [release notes](https://github.com/nano-muse/nanoMuse/releases/tag/v1.0.11) · [try it in the browser](https://demo.nanomuse.dev/).

> [!NOTE]
> **nanoMuse keeps evolving**
>
> A personal agent should not live only in someone else's cloud, so nanoMuse is the open-source, low-cost alternative: on your own devices, with a model you choose and a relay you can host yourself. We want to build it with developers and users everywhere, so that each person truly owns a personal agent. Open an [issue](https://github.com/nano-muse/nanoMuse/issues/new/choose) or send a [pull request](CONTRIBUTING.md); either one helps nanoMuse get better.

https://github.com/user-attachments/assets/c7694d5a-9450-4f99-9254-5d70560d7565

<p align="center"><a href="https://nanomuse.cn/media/film/nanomuse-film-en-web.mp4">English</a> · <a href="https://nanomuse.cn/media/film/nanomuse-film-zh-web.mp4">中文</a> · <a href="https://nanomuse.cn/#film">nanomuse.cn</a></p>

## 🗞️ News

- `2026-12-06` 💬 Join the [nanoMuse community](https://nanomuse.cn/community/) on WeChat, Xiaohongshu, Feishu and Discord.
- `2026-12-01` 🎉 [MobileForge](https://mobile-forge.github.io/), our work on annotation-free adaptation of mobile GUI agents, was accepted to AAAI 2027!
- `2026-11-28` 🎤 We shared nanoMuse’s architecture and algorithms at [SEE Conf 2026](https://seeconf.antgroup.com/) ([slides](https://github.com/antgroup/SEEConf/blob/main/2026/%E5%8D%93%E8%B6%8A%20AI%20%E5%B7%A5%E7%A8%8B%E5%AE%9E%E8%B7%B5/3.%E5%88%98%E5%B9%BF%E4%B9%89%EF%BC%9AnanoMuse-%20Personal%20Agent%20%E7%9A%84%E7%B3%BB%E7%BB%9F%E6%9E%B6%E6%9E%84%E4%B8%8E%E7%AE%97%E6%B3%95%E5%AE%9E%E8%B7%B5.pdf)).
- `2026-10-21` ⭐ 2,000 GitHub stars and #1 on GitHub Trending’s Swift list ([Trendshift](https://trendshift.io/repositories/286894)).
- `2026-10-13` ⭐ 1,000 stars on GitHub.
- `2026-10-09` 🚀 [1.0.0 Keel](https://github.com/nano-muse/nanoMuse/releases/tag/v1.0.0) is out for phones, desktops and the web.
- `2026-10-08` 🤗 Featured as [HF Daily Paper #2](https://huggingface.co/papers/2610.08699).
- `2026-10-07` 📄 The [nanoMuse paper](https://arxiv.org/abs/2610.08699) is on arXiv.
- `2026-09-25` 🎉 nanoMuse launched on Android under GPL-3.0-or-later.

Every version: [releases](https://github.com/nano-muse/nanoMuse/releases).

## Install

| | |
|---|---|
| **Browser** | [demo.nanomuse.dev](https://demo.nanomuse.dev/): a nanoMuse on a simulated phone, after a sign-in. A demo; the apps below are the real thing |
| **Android** 8.0+, arm64 | [nanoMuse-1.0.11-arm64.apk](https://github.com/nano-muse/nanoMuse/releases/download/v1.0.11/nanoMuse-1.0.11-arm64.apk): every version is signed with the same key and installs over the last |
| **iPhone / iPad** | [TestFlight](https://testflight.apple.com/join/ZHexbDqc): a beta that passed Apple's beta review; the link installs it · [iOS](docs/ios.md) |
| **macOS** 12+ | [Apple Silicon](https://github.com/nano-muse/nanoMuse/releases/download/v1.0.11/nanoMuse-Desktop-1.0.11-mac-arm64.dmg) · [Intel](https://github.com/nano-muse/nanoMuse/releases/download/v1.0.11/nanoMuse-Desktop-1.0.11-mac-x64.dmg). Not notarised: right-click → *Open* the first time |
| **Windows** 10+ | [nanoMuse-Desktop-1.0.11-win-x64.exe](https://github.com/nano-muse/nanoMuse/releases/download/v1.0.11/nanoMuse-Desktop-1.0.11-win-x64.exe): click *Run anyway* once |
| **Linux** | [AppImage (x64)](https://github.com/nano-muse/nanoMuse/releases/download/v1.0.11/nanoMuse-Desktop-1.0.11-linux-x64.AppImage) · [.deb (x64)](https://github.com/nano-muse/nanoMuse/releases/download/v1.0.11/nanoMuse-Desktop-1.0.11-linux-x64.deb) · [.deb (arm64)](https://github.com/nano-muse/nanoMuse/releases/download/v1.0.11/nanoMuse-Desktop-1.0.11-linux-arm64.deb) · [tar.gz (x64)](https://github.com/nano-muse/nanoMuse/releases/download/v1.0.11/nanoMuse-Desktop-1.0.11-linux-x64.tar.gz) |
| **Docker** | `bash scripts/self-host.sh --local` for your own relay; `docker compose up -d app` for the web app on a server of yours; see [self-hosting](docs/self-hosting.md) |

All downloads come from the [latest release](https://github.com/nano-muse/nanoMuse/releases/latest); the same files are on [nanomuse.cn/dl](https://nanomuse.cn/dl/) when GitHub is slow where you are. Open the app, sign in with an e-mail or a mainland-China phone number, and it has a model to think with. The phone, the desktop and the web share one account and show the same conversations.

## What it does

<table>
  <tr>
    <td width="50%" valign="top"><b>Does things.</b><br>A Linux shell, a browser, MCP servers and skills, and, with <i>Hands</i> on, the apps on your phone and the windows on your computer through their screens, for everything that never had an API.</td>
    <td width="50%" valign="top"><b>Asks first.</b><br>A stop before deleting, sending or paying, remembered for once, this chat or always; passwords and codes are yours to type. A login or a CAPTCHA is handed to you, <i>Done</i> resumes.</td>
  </tr>
  <tr>
    <td width="50%" valign="top"><b>Reaches your other devices.</b><br>Say it on the phone, it runs on your PC; <code>@Mac …</code> at the start of a message sends the task there. Approvals come back to the device in your hand.</td>
    <td width="50%" valign="top"><b>Keeps going.</b><br>Goals checked on a schedule, routines that run while the app is closed, a feed written for you each morning.</td>
  </tr>
  <tr>
    <td width="50%" valign="top"><b>Remembers you.</b><br>What it is, what it knows about you and when it wakes are Markdown files you can read and edit.</td>
    <td width="50%" valign="top"><b>Lives in your chat apps.</b><br>It answers in 飞书, 钉钉, 企业微信 and Telegram.</td>
  </tr>
  <tr>
    <td width="50%" valign="top"><b>A look of its own.</b><br>Describe one, your image model draws it, a video model makes it move. A small dragon by default.</td>
    <td width="50%" valign="top"><b>Any model.</b><br>The relay's allowance, your own key at one of thirty-one providers (Bailian, OpenRouter, OpenAI, Gemini, DeepSeek and more), or a plan you already pay for: ChatGPT, Claude, Kimi. A provider without picture or video models leaves those two off, and the app says so.</td>
  </tr>
</table>

## How it works

Each device runs its own agent: the phone inside the APK (Alpine Linux under proot, a shell, a browser, MCP), the computer inside nanoMuse Desktop (DeepSeek Harness with the Python runtime for the hands). Signed in, they meet on the relay and can ask each other for things; the text of the conversations travels through it, files and screenshots stay where they were made.

<p align="center">
  <img src="https://raw.githubusercontent.com/nano-muse/nanoMuse/main/assets/brand/devices-loop.png" alt="Android, the desktop (Mac, Windows, Linux), iPhone and iPad, and the web app around one account: the relay signs the devices in and carries the conversation between them" width="92%">
</p>

[docs/every-device.md](docs/every-device.md) explains the devices, [docs/hub.md](docs/hub.md) the frames, [docs/cloud.md](docs/cloud.md) the relay, [docs/privacy.md](docs/privacy.md) what it keeps.

## Compared with Muse and OpenMinis

| | Meta Muse | OpenMinis | nanoMuse |
|---|---|---|---|
| Where the agent runs | A cloud VM per user | The phone it is installed on | Your phone, your computer, or a server of yours, one account across them |
| Apps without an API | Out of reach; the VM never touches your devices | An accessibility CLI on Android | The screen as a hand on the phone and the computer: screenshots, APIs first, you take over for logins. Not on iOS, where the system does not allow it |
| Other devices | Clients of one VM | The one it is installed on | Devices ask each other for things over the hub, with approvals where you are |
| Models | Meta's | Bring your own | The relay's free allowance, or your own |
| Licence | Closed | GPL-3.0 | GPL-3.0-or-later, built on OpenMinis |

## Docs

[nanomuse.cn/docs](https://nanomuse.cn/docs/): install per platform, every device, hands, connectors, memory, self-hosting, the protocols. The sources are in [docs/](docs/); what changed in each version is in the [CHANGELOG](CHANGELOG.md) and [docs/releases/](docs/releases/).

## Self-host

One VPS, one hour: [docs/self-hosting.md](docs/self-hosting.md). Three ways: no server at all with your own key, your own relay with `scripts/self-host.sh`, or a runtime of your own for the web app.

## Contribute

Use it for a real task, report what broke, then pick something focused: [CONTRIBUTING.md](CONTRIBUTING.md) has the setup and the conventions, [AGENTS.md](AGENTS.md) the rules a coding agent follows in this tree, and the [roadmap](docs/roadmap.md) says where to start. [Issues](https://github.com/nano-muse/nanoMuse/issues) · [Discussions](https://github.com/nano-muse/nanoMuse/discussions) · [Join the community](https://nanomuse.cn/community/).

## Maintainers

<table>
  <tr>
    <td align="center"><a href="https://github.com/lgy0404"><img src="https://avatars.githubusercontent.com/u/63797388?v=4&s=80" width="80" height="80" alt="Guangyi Liu"><br><strong>Guangyi Liu</strong></a></td>
  </tr>
</table>

## Community Contributors

Everyone whose change has landed on `main`, from GitHub's contributors list.

<!-- contributors:start -->
<p>
<a href="https://github.com/Yicheng-Mark"><img src="https://avatars.githubusercontent.com/u/250364610?v=4&s=48" width="48" height="48" alt="Yicheng-Mark"></a>
<a href="https://github.com/cutey-none"><img src="https://avatars.githubusercontent.com/u/47075002?v=4&s=48" width="48" height="48" alt="cutey-none"></a>
<a href="https://github.com/blap"><img src="https://avatars.githubusercontent.com/u/913963?v=4&s=48" width="48" height="48" alt="blap"></a>
<a href="https://github.com/Longfellow1"><img src="https://avatars.githubusercontent.com/u/53395614?v=4&s=48" width="48" height="48" alt="Longfellow1"></a>
<a href="https://github.com/Mola-maker"><img src="https://avatars.githubusercontent.com/u/229602071?v=4&s=48" width="48" height="48" alt="Mola-maker"></a>
<a href="https://github.com/wsvn53"><img src="https://avatars.githubusercontent.com/u/912204?v=4&s=48" width="48" height="48" alt="wsvn53"></a>
<a href="https://github.com/hobostay"><img src="https://avatars.githubusercontent.com/u/110803307?v=4&s=48" width="48" height="48" alt="hobostay"></a>
<a href="https://github.com/z1010223zero-pixel"><img src="https://avatars.githubusercontent.com/u/228320705?v=4&s=48" width="48" height="48" alt="z1010223zero-pixel"></a>
<a href="https://github.com/cugbtang"><img src="https://avatars.githubusercontent.com/u/34121664?v=4&s=48" width="48" height="48" alt="cugbtang"></a>
<a href="https://github.com/jiangkaiqi2005"><img src="https://avatars.githubusercontent.com/u/184961141?v=4&s=48" width="48" height="48" alt="jiangkaiqi2005"></a>
<a href="https://github.com/Battleplus"><img src="https://avatars.githubusercontent.com/u/121445871?v=4&s=48" width="48" height="48" alt="Battleplus"></a>
<a href="https://github.com/PovedaAqui"><img src="https://avatars.githubusercontent.com/u/9494679?v=4&s=48" width="48" height="48" alt="PovedaAqui"></a>
<a href="https://github.com/Lookoff-AIMLAPI"><img src="https://avatars.githubusercontent.com/u/227839683?v=4&s=48" width="48" height="48" alt="Lookoff-AIMLAPI"></a>
<a href="https://github.com/Yicheng-1218"><img src="https://avatars.githubusercontent.com/u/72242651?v=4&s=48" width="48" height="48" alt="Yicheng-1218"></a>
<a href="https://github.com/fenghaofenghao-ctrl"><img src="https://avatars.githubusercontent.com/u/306929974?v=4&s=48" width="48" height="48" alt="fenghaofenghao-ctrl"></a>
<a href="https://github.com/takiAA"><img src="https://avatars.githubusercontent.com/u/119551932?v=4&s=48" width="48" height="48" alt="takiAA"></a>
<a href="https://github.com/al-global-tech"><img src="https://avatars.githubusercontent.com/u/155616440?v=4&s=48" width="48" height="48" alt="al-global-tech"></a>
<a href="https://github.com/zzpzz009"><img src="https://avatars.githubusercontent.com/u/167040014?v=4&s=48" width="48" height="48" alt="zzpzz009"></a>
<a href="https://github.com/weare-linkrra"><img src="https://avatars.githubusercontent.com/u/355012752?v=4&s=48" width="48" height="48" alt="weare-linkrra"></a>
<a href="https://github.com/DennyHo0917"><img src="https://avatars.githubusercontent.com/u/149746199?v=4&s=48" width="48" height="48" alt="DennyHo0917"></a>
<a href="https://github.com/Ichiro786"><img src="https://avatars.githubusercontent.com/u/158778170?v=4&s=48" width="48" height="48" alt="Ichiro786"></a>
<a href="https://github.com/yatping"><img src="https://avatars.githubusercontent.com/u/15101928?v=4&s=48" width="48" height="48" alt="yatping"></a>
<a href="https://github.com/ZxlDragonDoctor"><img src="https://avatars.githubusercontent.com/u/152901610?v=4&s=48" width="48" height="48" alt="ZxlDragonDoctor"></a>
<a href="https://github.com/aliabbas6622"><img src="https://avatars.githubusercontent.com/u/193962983?v=4&s=48" width="48" height="48" alt="aliabbas6622"></a>
<a href="https://github.com/Fortune3th"><img src="https://avatars.githubusercontent.com/u/162728596?v=4&s=48" width="48" height="48" alt="Fortune3th"></a>
<a href="https://github.com/maidivh"><img src="https://avatars.githubusercontent.com/u/22905321?v=4&s=48" width="48" height="48" alt="maidivh"></a>
<a href="https://github.com/knowhycodata"><img src="https://avatars.githubusercontent.com/u/194148385?v=4&s=48" width="48" height="48" alt="knowhycodata"></a>
<a href="https://github.com/jtboy80826"><img src="https://avatars.githubusercontent.com/u/243465398?v=4&s=48" width="48" height="48" alt="jtboy80826"></a>
<a href="https://github.com/epistemedeus"><img src="https://avatars.githubusercontent.com/u/124947147?v=4&s=48" width="48" height="48" alt="epistemedeus"></a>
<a href="https://github.com/cypggs"><img src="https://avatars.githubusercontent.com/u/3694954?v=4&s=48" width="48" height="48" alt="cypggs"></a>
<a href="https://github.com/brajendrak00068"><img src="https://avatars.githubusercontent.com/u/56827534?v=4&s=48" width="48" height="48" alt="brajendrak00068"></a>
<a href="https://github.com/aiapienthusiast"><img src="https://avatars.githubusercontent.com/u/327629069?v=4&s=48" width="48" height="48" alt="aiapienthusiast"></a>
<a href="https://github.com/Specstreamai"><img src="https://avatars.githubusercontent.com/u/333137486?v=4&s=48" width="48" height="48" alt="Specstreamai"></a>
<a href="https://github.com/mongo027"><img src="https://avatars.githubusercontent.com/u/275146281?v=4&s=48" width="48" height="48" alt="mongo027"></a>
<a href="https://github.com/jasontospas"><img src="https://avatars.githubusercontent.com/u/79001000?v=4&s=48" width="48" height="48" alt="jasontospas"></a>
<a href="https://github.com/kvlshah"><img src="https://avatars.githubusercontent.com/u/41369518?v=4&s=48" width="48" height="48" alt="kvlshah"></a>
<a href="https://github.com/jperla"><img src="https://avatars.githubusercontent.com/u/3724?v=4&s=48" width="48" height="48" alt="jperla"></a>
<a href="https://github.com/ilya-bogin-keenable"><img src="https://avatars.githubusercontent.com/u/246701201?v=4&s=48" width="48" height="48" alt="ilya-bogin-keenable"></a>
<a href="https://github.com/henrikdukefoss"><img src="https://avatars.githubusercontent.com/u/76407537?v=4&s=48" width="48" height="48" alt="henrikdukefoss"></a>
<a href="https://github.com/furkanerday"><img src="https://avatars.githubusercontent.com/u/20997165?v=4&s=48" width="48" height="48" alt="furkanerday"></a>
<a href="https://github.com/Felixkw12"><img src="https://avatars.githubusercontent.com/u/151852644?v=4&s=48" width="48" height="48" alt="Felixkw12"></a>
<a href="https://github.com/isHeSatoshi"><img src="https://avatars.githubusercontent.com/u/83160620?v=4&s=48" width="48" height="48" alt="isHeSatoshi"></a>
</p>
<!-- contributors:end -->

## ⭐️ Citation

If you find nanoMuse useful, welcome to cite us.

[Our research](https://nanomuse.cn/research/).

```bibtex
@article{liu2026nanomuse,
  title={nanoMuse: An Open-Source Personal Agent for Every Device You Own},
  author={Liu, Guangyi and Liu, Yong and Zhang, Jiangning},
  journal={arXiv preprint arXiv:2610.08699},
  year={2026}
}
```

<details>
<summary>Related research citations</summary>

```bibtex
@article{liu2025llm,
  title={LLM-Powered GUI Agents in Phone Automation: Surveying Progress and Prospects},
  author={Liu, Guangyi and Zhao, Pengxiang and Liu, Liang and Guo, Yaxuan and Xiao, Han and Lin, Weifeng and Chai, Yuxiang and Han, Yue and Ren, Shuai and Wang, Hao and others},
  journal={TMLR 2025},
  year={2025}
}

@article{liu2025learnact,
  title={LearnAct: Few-Shot Mobile GUI Agent with a Unified Demonstration Benchmark},
  author={Liu, Guangyi and Zhao, Pengxiang and Liu, Liang and Chen, Zhiming and Chai, Yuxiang and Ren, Shuai and Wang, Hao and He, Shibo and Meng, Wenchao},
  journal={ACL 2026},
  year={2025}
}

@article{zhao2025mas,
  title={MAS-Bench: A Unified Benchmark for Shortcut-Augmented Hybrid Mobile GUI Agents},
  author={Zhao, Pengxiang and Liu, Guangyi and Liang, Yaozhen and He, Weiqing and Lu, Zhengxi and Huang, Yuehao and Guo, Yaxuan and Zhang, Kexin and Wang, Hao and Liu, Liang and others},
  journal={ACL 2026},
  year={2025}
}

@article{liu2026memguibench,
  title={MemGUI-Bench: Benchmarking Memory of Mobile GUI Agents in Dynamic Environments},
  author={Liu, Guangyi and Zhao, Pengxiang and Liang, Yaozhen and Luo, Qinyi and Tang, Shunye and Chai, Yuxiang and Lin, Weifeng and Xiao, Han and Wang, WenHao and Chen, Siheng and others},
  journal={ACM MM 2026},
  year={2026}
}

@article{liu2026memguiagent,
  title={MemGUI-Agent: An End-to-End Long-Horizon Mobile GUI Agent with Proactive Context Management},
  author={Liu, Guangyi and Wu, Gao and Liu, Congxiao and Zhao, Pengxiang and Liu, Liang and Li, Mading and Zhang, Qi and Wang, Mengyan and Guo, Liang and Liu, Yong},
  journal={arXiv preprint arXiv:2606.19926},
  year={2026}
}

@article{liu2026mobileforge,
  title={MobileForge: Annotation-Free Adaptation for Mobile GUI Agents with Hierarchical Feedback-Guided Policy Optimization},
  author={Liu, Guangyi and Zhao, Pengxiang and Wu, Gao and Yin, Yiwen and Li, Mading and Liu, Liang and Liu, Congxiao and Qi, Zhang and Wang, Mengyan and Guo, Liang and others},
  journal={arXiv preprint arXiv:2606.19930},
  year={2026}
}
```

</details>

## Acknowledgements

nanoMuse stands on other people's work; [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) has the terms.

- [OpenMinis](https://github.com/OpenMinis/OpenMinis): the on-device agent the phone app is built on, with [proot](https://github.com/nano-muse/proot) and [Alpine Linux](https://alpinelinux.org/) for the sandbox.
- [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness): the agent harness the desktop app is a plugin of.
- [UI-TARS-desktop](https://github.com/bytedance/UI-TARS-desktop) (ByteDance): the desktop hands' operator is a port of theirs, and the stage's markers follow their ScreenMarker.
- [Mika](https://github.com/wangzan101/Mika) by wangzan101 inspired the separate Android display, its live preview, task handoff and step replay. Its wireless debugging pairing code is adapted here under Apache-2.0.
- [MobileGym](https://github.com/Purewhiter/mobilegym), [MemGUI-Bench](https://github.com/lgy0404/MemGUI-Bench), [PhoneHarness](https://github.com/PhoneHarness/PhoneHarness), [CopilotKit/OpenMuse](https://github.com/CopilotKit/OpenMuse), [Open-AutoGLM](https://github.com/zai-org/Open-AutoGLM), [ClawGUI](https://github.com/ZJU-REAL/ClawGUI): the phone operator, the traces and the product ideas.

## Disclaimer

nanoMuse is an independent community project, not affiliated with or endorsed by Meta Platforms, Inc.; Muse is their trademark. The dragon is the project's own.

## License

[GPL-3.0-or-later](LICENSE). The phone app is based on OpenMinis 1.13 (GPL-3.0), modified since 2026-09-24; see [NOTICE](NOTICE). Earlier versions of the Python line were MIT (tag `pre-openminis`).

<p align="center">
  <em>Thanks for visiting ✨ nanoMuse.</em><br><br>
  <img src="https://hits.sh/github.com/nano-muse/nanoMuse.svg?label=visitors&color=0a66e4&extraCount=16719" alt="Visitors">
</p>
