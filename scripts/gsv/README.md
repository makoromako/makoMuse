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

The decoder graphs sample with top_k 15, temperature 1 and a repetition penalty of 1.35, and
the VITS graph uses a noise scale of 0.5, the same as GPT-SoVITS's web app defaults. Every
take is sampled afresh, so two takes of one sentence differ a little.

## Rebuilding what is checked in

`graphs/` comes from Genie TTS at commit `276da5c73bfa7aee58a3da1f2f785c53adf43979`:

```sh
python make_graphs.py GENIE/src/genie_tts graphs
```

After a rebuild, update the SHA-256 values in `export_voice.py` (`GRAPHS`), or the
export refuses the new files.

The English data and the test cases follow each script's usage line:

```sh
python make_en_assets.py GSV_TEXT G2P_EN TAGGER_DIR WORDSEGMENT OUT_DIR
python make_en_fixtures.py GSV_ROOT NLTK_DATA OUT.json
```

## Licences

The graphs are Genie TTS's work under the MIT licence, kept in `graphs/LICENSE`. The English
data's sources and licences are listed in `android/THIRD_PARTY_LICENSES.md`. A voice made with
these scripts is the person's own file and stays out of this repository.
