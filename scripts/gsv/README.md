# GPT-SoVITS voices for makoMuse

These scripts turn a GPT-SoVITS v2ProPlus voice, trained on a PC, into one file that the
Android app reads aloud with no network. Nothing is trained or cloned on the phone: the PC
measures each reference clip once, and the phone runs the four model graphs with ONNX Runtime.

| File | What it does |
|---|---|
| `export_voice.py` | Exports a trained voice as `<name>.gsv.zip`, with a test file per mood |
| `graphs/` | The four model graphs and `layout.json`, downloaded by `export_voice.py` |
| `make_graphs.py` | Rebuilds `graphs/` from Genie TTS's ONNX traces |
| `make_en_assets.py` | Rebuilds the app's English text data (`assets/makomuse/gsv_en/`) |
| `make_en_fixtures.py` | Rebuilds the unit test cases for the app's English front end |

## Exporting a voice

Run the script inside the GPT-SoVITS container, from `/workspace/GPT-SoVITS`, with the script
saved as `output/export_voice.py`:

```sh
python output/export_voice.py --name NAME --exp EXPERIMENT
```

| Option | Meaning |
|---|---|
| `--name` | The voice's name in the app (required) |
| `--exp` | The experiment name used in training; its newest weights are used (default: the name in lower case) |
| `--gpt`, `--sovits` | A GPT `.ckpt` and a SoVITS `.pth` to use instead of the newest, relative to `/workspace/GPT-SoVITS` |
| `--moods` | A folder with one subfolder per mood (default: `output/moods`) |
| `--default` | The mood used when the agent asks for none (default: calm) |
| `--ref`, `--ref-text` | Without mood folders: the one reference clip and what it says |
| `--text` | What the test files say |
| `--top-k`, `--top-p`, `--temperature` | Sampling for the test files only (default: 15, 1 and 1); the phone's is set in the app |
| `--out` | Where the voice and test files go (default: `output/makomuse`) |
| `--graphs` | A folder with the graph files, instead of downloading them |
| `--no-test` | Skip the test files |

Each mood folder holds one clip of 3 to 10 seconds as a `.wav`, and optionally a `.txt` file
with the clip's exact words; without one, the words come from GPT-SoVITS's transcript list.
A mood's name is its folder's name, 1 to 20 letters a to z. The app's agent guide suggests
calm, friendly, joking, sarcastic, serious, excited, angry and soft, but any name works.

The script checks that the exported prompts match PyTorch's on at least 98% of tokens, then
writes `test_<mood>.wav` for each mood with ONNX Runtime, as the phone would. Listen to those
before copying the voice to the phone.

On the phone, add the `.gsv.zip` on Settings → Models → Text to speech, under *Voices on this
phone*, or with `piper add` in the agent's terminal.

## The voice file

A `.gsv.zip` is stored without compression and starts with `gsv.json`:

- `formatVersion` is 2; `defaultMood` names a mood, and `moods` maps each mood to its reference words
  (`refText`), their phone ids (`refSeq`), the clip's file name and the files of its three
  measurements (`ref_<mood>_ssl.f32`, `ref_<mood>_ge.f32`, `ref_<mood>_geadv.f32`).
- `graphs` names the four graphs, and `weights` the three float16 weight files they read
  (the two decoders share one), which the app turns into float32 while it unpacks.
- `symbols` is the phone list the ids refer to.

A format 1 file (one clip, no moods) still installs, as a voice with one mood.

The two decoder graphs take `top_k` (int64), `top_p` and `temperature` (float32) as inputs,
which the app sets per voice on Settings → Models → Text to speech (default 15, 1 and 1, the
web app's). The repetition penalty of 1.35 and the VITS graph's noise scale of 0.5 stay fixed,
as in the web app. Every take is sampled afresh, so two takes of one sentence differ a little;
with a top_k of 1 the tokens are the same every time, which makes a fair comparison with the
web app at the same setting. Each token is drawn as GPT-SoVITS draws it (of the top_k, the one
whose probability divided by an exponential random number is largest), and the first token of
a piece is never the end.

The app reads text in the pieces the web app reads with "Slice by English punct": from one
full stop or line break to the next, with questions and exclamations kept inside their piece.
A clip's words get a full stop after them when they end without punctuation, as in the web app
(older exports left it out; the app adds it when it loads them).

Voices exported with older decoders still work: the first time one loads, the app swaps its
two decoder graphs for the copies in its assets (`makomuse/gsv_graphs/`). The weights stay
where they were, so the voice need not be exported again.

## Rebuilding what is checked in

`graphs/` comes from Genie TTS at commit `276da5c73bfa7aee58a3da1f2f785c53adf43979`, with
three changes to the decoders: the traced top_k and temperature turned into inputs, and
GPT-SoVITS's top_p filter added, which Genie's trace left out because a top_p of 1 skips it;
the random draw made exponential, as in GPT-SoVITS (Genie traced a normal one, which can be
negative and so picked unlikely tokens far too often); and the end token ruled out at the first
step, as the web app does:

```sh
python make_graphs.py GENIE/src/genie_tts graphs
```

After a rebuild, update the SHA-256 values in `export_voice.py` (`GRAPHS`), or the
export refuses the new files, and copy the two decoders to the app's
`assets/makomuse/gsv_graphs/`.

The English data and the test cases follow each script's usage line:

```sh
python make_en_assets.py GSV_TEXT G2P_EN TAGGER_DIR WORDSEGMENT OUT_DIR
python make_en_fixtures.py GSV_ROOT NLTK_DATA OUT.json
```

## Licences

The graphs are Genie TTS's work under the MIT licence, kept in `graphs/LICENSE`. The English
data's sources and licences are listed in `android/THIRD_PARTY_LICENSES.md`. A voice made with
these scripts is the person's own file and stays out of this repository.
