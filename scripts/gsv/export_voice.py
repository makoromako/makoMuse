#!/usr/bin/env python3
"""Export a trained GPT-SoVITS v2ProPlus voice as a makoMuse voice file.

Run it inside the GPT-SoVITS container, from /workspace/GPT-SoVITS:

    python output/export_voice.py --name Johnny --exp johnny

It finds the newest GPT and SoVITS weights of the experiment and the reference clips: one per
mood, each in its own folder under output/moods (output/moods/calm/<clip>.wav,
output/moods/joking/<clip>.wav, ...), or a single clip asked for when there is no such folder.
A clip's words come from a .txt file beside it when there is one, else from GPT-SoVITS's
transcript list.
It writes output/makomuse/<name>.gsv.zip for the phone and a test file per mood to listen to
first. The phone needs nothing else: each clip is measured here, once.

The model graphs are Genie TTS's ONNX traces of GPT-SoVITS (MIT licence), relinked by
make_graphs.py; this script downloads them from the makoMuse repository and checks their
SHA-256. The reference steps follow GPT-SoVITS's own inference_webui.py.
"""

from __future__ import annotations

import argparse
import glob
import hashlib
import io
import json
import os
import re
import shutil
import sys
import tempfile
import time
import urllib.request
import wave
import zipfile

import numpy as np

FORMAT_VERSION = 2
BASE_URL = "https://raw.githubusercontent.com/makoromako/makoMuse/main/scripts/gsv/graphs/"
GRAPHS = {
    "layout.json": "6e6a40abf02b8e2db6abec323e68899cd5af25dcdd4d5affe0380ebb62fd68ba",
    "t2s_encoder_fp32.onnx": "f6eb1acd47c8e6d36b777886981a49122e8e070a5eb9888d458fb188dc139f75",
    "t2s_first_stage_decoder_fp32.onnx": "948afcfb76bf89ea86280ceb87587e4c747d2b166f0769bb185bd600df03a7c7",
    "t2s_stage_decoder_fp32.onnx": "f31da53ce099c8af19bad2f355b13f05d94af47eae99b720e3c59fce01c84752",
    "vits_fp32.onnx": "2f918e08a1bfecc568de4cc5dc96135cb8baf37a07f4eb4ec9258a4854fcd3f3",
}
SPLITS = set("，。？！,.?!~:：—…")
SAMPLE_RATE = 32000
PAUSE = 0.3
MAX_STEPS = 500
EOS = 1024
TEST_TEXT = "So this is how I sound in this mood. Not bad for a phone with no connection, right?"
MOOD_ORDER = ["calm", "friendly", "joking", "sarcastic", "serious", "excited", "angry", "soft"]


def fail(message: str) -> None:
    print(f"\nStopped: {message}", file=sys.stderr)
    sys.exit(1)


def step(message: str) -> None:
    print(f"* {message}", flush=True)


def find_root(script_dir: str) -> str:
    for cand in (os.getcwd(), "/workspace/GPT-SoVITS", os.path.dirname(script_dir)):
        if os.path.isdir(os.path.join(cand, "GPT_SoVITS")):
            return os.path.abspath(cand)
    fail(
        "run this inside the GPT-SoVITS container (the folder with GPT_SoVITS in it was not found)."
    )
    return ""


def newest(pattern: str, regex: str) -> str | None:
    best, best_key = None, None
    for path in glob.glob(pattern):
        m = re.search(regex, os.path.basename(path))
        if not m:
            continue
        key = tuple(int(g) for g in m.groups())
        if best_key is None or key > best_key:
            best, best_key = path, key
    return best


def fetch_graphs(cache: str, local: str | None) -> str:
    os.makedirs(cache, exist_ok=True)
    for name, digest in GRAPHS.items():
        dest = os.path.join(cache, name)
        if local:
            shutil.copyfile(os.path.join(local, name), dest)
        elif not (os.path.exists(dest) and sha256(dest) == digest):
            step(f"downloading {name}")
            with urllib.request.urlopen(BASE_URL + name, timeout=120) as r, open(dest, "wb") as f:
                shutil.copyfileobj(r, f)
        if sha256(dest) != digest:
            fail(f"{name} does not match the expected checksum. Delete {cache} and run again.")
    return cache


def sha256(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def load_sovits(path: str):
    import torch

    with open(path, "rb") as f:
        head = f.read(2)
        rest = f.read()
    if head != b"PK" and head != b"06":
        names = {
            b"05": "v2Pro",
            b"04": "v4",
            b"03": "v3 LoRA",
            b"02": "v3",
            b"01": "v2",
            b"00": "v1",
        }
        fail(
            f"{os.path.basename(path)} is a {names.get(head, 'different')} model; makoMuse takes v2ProPlus."
        )
    return torch.load(io.BytesIO(b"PK" + rest), map_location="cpu", weights_only=False)


class Attr(dict):
    """The attribute dict GPT-SoVITS builds its models from (DictToAttrRecursive)."""

    def __init__(self, data):
        super().__init__(data)
        for key, value in data.items():
            if isinstance(value, dict):
                value = Attr(value)
            self[key] = value
            dict.__setattr__(self, key, value)

    def __getattr__(self, item):
        try:
            return self[item]
        except KeyError as err:
            raise AttributeError(item) from err

    def __setattr__(self, key, value):
        if isinstance(value, dict):
            value = Attr(value)
        self[key] = value
        dict.__setattr__(self, key, value)


def write_fp16(path: str, entry: dict, lookup) -> None:
    """Write the tensors of one weight file, in layout order, as float16."""
    written = 0
    with open(path, "wb") as f:
        for t in entry["tensors"]:
            tensor = lookup(t["key"])
            if tensor is None:
                fail(f"weight {t['key']} is missing; is this a v2ProPlus model?")
            if list(tensor.shape) != t["shape"]:
                fail(f"weight {t['key']} has shape {list(tensor.shape)}, expected {t['shape']}.")
            data = tensor.detach().to("cpu").float().numpy().astype("<f2")
            f.write(data.tobytes())
            written += data.size
    if written * 4 != entry["bytes"]:
        fail(f"{os.path.basename(path)}: wrote {written} values, expected {entry['bytes'] // 4}.")


def list_entries(root: str) -> list[tuple[str, str]]:
    """(clip path, transcript) from GPT-SoVITS's transcript lists in output/asr_opt."""
    out = []
    for lst in sorted(glob.glob(os.path.join(root, "output", "asr_opt", "*.list"))):
        with open(lst, encoding="utf-8") as f:
            for line in f:
                parts = line.rstrip("\n").split("|")
                if len(parts) >= 4:
                    out.append((parts[0], parts[3].strip()))
    return out


def clip_file(path: str, root: str) -> str | None:
    base = os.path.basename(path.replace("\\", "/"))
    for cand in (path, os.path.join(root, "output", "slicer_opt", base)):
        if cand and os.path.isfile(cand):
            return os.path.abspath(cand)
    return None


def seconds_of(path: str) -> float:
    try:
        with wave.open(path) as w:
            return w.getnframes() / float(w.getframerate())
    except Exception:
        return 0.0


def find_ref(query: str, root: str) -> list[tuple[str, str | None, float]]:
    """Clips a file name, a path or a few of the words said can mean: (path, transcript, seconds)."""
    q = query.strip().strip("\"'").strip()
    if not q:
        return []
    base = os.path.basename(q.replace("\\", "/"))
    entries = list_entries(root)
    texts = {os.path.basename(p.replace("\\", "/")): t for p, t in entries}
    for cand in (
        q,
        os.path.join(root, q),
        os.path.join(root, "output", "slicer_opt", base),
        os.path.join(root, "output", "slicer_opt", base + ".wav"),
    ):
        if os.path.isfile(cand):
            path = os.path.abspath(cand)
            return [(path, texts.get(os.path.basename(path)), seconds_of(path))]
    words = " ".join(q.lower().split())
    found = []
    for path, text in entries:
        f = clip_file(path, root)
        if f and (words in " ".join(text.lower().split()) or words in os.path.basename(f).lower()):
            found.append((f, text, seconds_of(f)))
    return found


def choose_ref(query: str | None, root: str) -> tuple[str, str | None]:
    """The reference clip: from --ref, or asked for here."""
    interactive = sys.stdin.isatty()
    while True:
        if query is None:
            if not interactive:
                fail("say which clip is the reference with --ref.")
            query = input(
                "\nWhich clip is your reference? Type its file name, or a few words it says, "
                "then press Enter:\n> "
            )
        found = find_ref(query, root)
        usable = [c for c in found if 3 <= c[2] <= 10]
        if len(found) == 1 and not usable:
            fail(
                f"{os.path.basename(found[0][0])} is {found[0][2]:.1f} s long; pick a clip of 3 to 10 s."
            )
        if len(usable) == 1 or (usable and not interactive):
            return usable[0][0], usable[0][1]
        if usable:
            print(f"\n{len(usable)} clips of 3 to 10 seconds match:")
            for i, (path, text, secs) in enumerate(usable[:9], 1):
                print(f"  {i}. {os.path.basename(path)} ({secs:.1f} s): {text}")
            pick = input(
                "Type the number of your clip and press Enter (or press Enter to search again): "
            )
            if pick.strip().isdigit() and 1 <= int(pick) <= min(9, len(usable)):
                path, text, _ = usable[int(pick) - 1]
                return path, text
        else:
            msg = f'No clip of 3 to 10 seconds matches "{query.strip()}".'
            if not interactive:
                fail(msg + " Check --ref.")
            print(msg + " Try other words.")
        query = None


def find_moods(moods_dir: str) -> list[tuple[str, str]]:
    """(mood, clip) for each folder under moods_dir that holds a .wav, in a fixed order."""
    if not os.path.isdir(moods_dir):
        return []
    found = []
    for entry in sorted(os.listdir(moods_dir)):
        folder = os.path.join(moods_dir, entry)
        if not os.path.isdir(folder):
            continue
        mood = entry.strip().lower()
        wavs = sorted(f for f in os.listdir(folder) if f.lower().endswith(".wav"))
        if not wavs:
            print(f"  moods/{entry} has no .wav in it, so it is left out.")
            continue
        if not re.fullmatch(r"[a-z]{1,20}", mood):
            fail(f"rename the folder moods/{entry}: a mood name is one word in plain letters.")
        if len(wavs) > 1:
            print(f"  moods/{entry} holds {len(wavs)} clips; using {wavs[0]}.")
        found.append((mood, os.path.join(folder, wavs[0])))
    rank = {m: i for i, m in enumerate(MOOD_ORDER)}
    found.sort(key=lambda mc: (rank.get(mc[0], len(rank)), mc[0]))
    return found


def text_for(clip: str, root: str, mood: str) -> str:
    """What the clip says: a .txt beside it, else the transcript list, else typed in here."""
    base = os.path.basename(clip)
    folder = os.path.dirname(clip)
    for name in sorted(f for f in os.listdir(folder) if f.lower().endswith(".txt")):
        with open(os.path.join(folder, name), encoding="utf-8-sig", errors="replace") as f:
            words = " ".join(f.read().split())
        if words:
            return words
    for path, text in list_entries(root):
        if os.path.basename(path.replace("\\", "/")) == base and text.strip():
            return text.strip()
    if not sys.stdin.isatty():
        fail(f"{base} (mood {mood}) is not in output/asr_opt, so its words are unknown.")
    while True:
        typed = input(f"\nType exactly what {base} ({mood}) says, then press Enter:\n> ").strip()
        if typed:
            return typed


def phones_for(text: str, clean_text, to_ids) -> list[int]:
    """GPT-SoVITS get_phones_and_bert for English, as ids."""
    text = re.sub(r" {2,}", " ", text)
    phones, _, _ = clean_text(text, "en", "v2")
    if len(phones) < 6:
        phones, _, _ = clean_text("." + text, "en", "v2")
    return to_ids(phones, "v2")


def split_sentences(text: str) -> list[str]:
    """The pieces makoMuse speaks one by one (GsvSentences.split in the app): cut at full stops
    and line breaks only, as the web app's "Slice by English punct" does."""
    text = re.sub(r"[\t\u00a0\u2000-\u200b\u202f\u205f\u3000]", " ", text.replace("\r\n", "\n"))
    out, cur = [], ""
    for i, ch in enumerate(text):
        cur += ch
        decimal = (
            ch == "." and 0 < i < len(text) - 1 and text[i - 1].isdigit() and text[i + 1].isdigit()
        )
        if ch in ".。\n" and not decimal:
            if cur.strip():
                out.append(cur.strip())
            cur = ""
    if cur.strip():
        out.append(cur.strip())
    merged: list[str] = []
    held = ""
    for piece in (o for o in out if any(c.isalnum() for c in o)):
        held = f"{held} {piece}" if held else piece
        if len(held) >= 5:
            merged.append(held)
            held = ""
    if held:
        if merged:
            merged[-1] += " " + held
        else:
            merged.append(held)
    return merged


class Runner:
    """The phone's pipeline in Python: the four graphs on ONNX Runtime, on the processor."""

    def __init__(
        self, voice_dir: str, ort, top_k: int = 15, temperature: float = 1.0, top_p: float = 1.0
    ):
        so = ort.SessionOptions()
        so.log_severity_level = 3

        def session(name):
            return ort.InferenceSession(
                os.path.join(voice_dir, name), so, providers=["CPUExecutionProvider"]
            )

        self.enc = session("t2s_encoder_fp32.onnx")
        self.first = session("t2s_first_stage_decoder_fp32.onnx")
        self.stage = session("t2s_stage_decoder_fp32.onnx")
        self.vits = session("vits_fp32.onnx")
        self.past_names = [i.name for i in self.stage.get_inputs() if i.name.startswith("past_")]
        # the decoders take top_k, top_p and temperature, as the app sets them per voice
        self.sampling = {
            "top_k": np.array(top_k, dtype=np.int64),
            "top_p": np.array(top_p, dtype=np.float32),
            "temperature": np.array(temperature, dtype=np.float32),
        }

    def speak(self, ref: dict, voice_dir: str, phone_ids) -> tuple[np.ndarray, list[int]]:
        """Audio for each piece of phone ids, read in the mood of [ref]; and the prompt tokens."""
        ref_seq = np.array([ref["refSeq"]], dtype=np.int64)
        ssl = np.fromfile(os.path.join(voice_dir, ref["ssl"]), dtype="<f4").reshape(ref["sslShape"])
        ge = np.fromfile(os.path.join(voice_dir, ref["ge"]), dtype="<f4").reshape(1, 1024, 1)
        ge_adv = np.fromfile(os.path.join(voice_dir, ref["geAdvanced"]), dtype="<f4").reshape(
            1, 512, 1
        )
        pause = np.zeros(int(SAMPLE_RATE * PAUSE), dtype=np.float32)
        pieces, prompts_seen = [], []
        for ids in phone_ids:
            text_seq = np.array([ids], dtype=np.int64)
            x, prompts = self.enc.run(
                None,
                {
                    "ref_seq": ref_seq,
                    "text_seq": text_seq,
                    "ref_bert": np.zeros((ref_seq.shape[1], 1024), np.float32),
                    "text_bert": np.zeros((text_seq.shape[1], 1024), np.float32),
                    "ssl_content": ssl,
                },
            )
            prompts_seen = prompts[0].tolist()
            out = self.first.run(None, {"x": x, "prompts": prompts, **self.sampling})
            y, y_emb, kv = out[0], out[1], out[2:]
            stopped = False
            for _ in range(MAX_STEPS):
                feed = {"iy": y, "iy_emb": y_emb, **self.sampling}
                feed.update(zip(self.past_names, kv, strict=True))
                out = self.stage.run(None, feed)
                y, y_emb, stop, kv = out[0], out[1], out[2], out[3:]
                if bool(stop):
                    stopped = True
                    break
            gen = y[0, prompts.shape[1] :]
            if stopped:
                gen = gen[:-1]
            bad = np.nonzero(gen >= EOS)[0]
            if len(bad):
                gen = gen[: bad[0]]
            if len(gen) == 0:
                continue
            audio = self.vits.run(
                None,
                {
                    "text_seq": text_seq,
                    "pred_semantic": gen.reshape(1, 1, -1).astype(np.int64),
                    "ge": ge,
                    "ge_advanced": ge_adv,
                },
            )[0].reshape(-1)
            peak = float(np.abs(audio).max()) if audio.size else 0.0
            if peak > 1:
                audio = audio / peak
            pieces += [audio.astype(np.float32), pause]
        if not pieces:
            return np.zeros(0, np.float32), prompts_seen
        return np.concatenate(pieces), prompts_seen


def ort_package() -> str:
    """The onnxruntime package installed here (the GPU build in GPT-SoVITS's image)."""
    from importlib import metadata

    for name in ("onnxruntime-gpu", "onnxruntime"):
        try:
            metadata.version(name)
            return name
        except metadata.PackageNotFoundError:
            continue
    return "onnxruntime"


def write_wav(path: str, audio: np.ndarray) -> None:
    pcm = (np.clip(audio, -1, 1) * 32767).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SAMPLE_RATE)
        w.writeframes(pcm.tobytes())


def main() -> None:
    ap = argparse.ArgumentParser(description="Export a GPT-SoVITS v2ProPlus voice for makoMuse.")
    ap.add_argument("--name", required=True, help="the voice's name in makoMuse, e.g. Johnny")
    ap.add_argument(
        "--exp", help="experiment name used in training (default: the name in lower case)"
    )
    ap.add_argument(
        "--moods",
        help="folder with one subfolder per mood, each holding one clip (default: output/moods)",
    )
    ap.add_argument("--default", help="the mood used when no other is asked for (default: calm)")
    ap.add_argument(
        "--ref",
        help="without mood folders: the one reference clip, as a file name in output/slicer_opt, "
        "a path, or words it says (default: asked for when the script starts)",
    )
    ap.add_argument("--ref-text", help="with --ref: what the clip says")
    ap.add_argument("--gpt", help="a GPT .ckpt (default: the newest of the experiment)")
    ap.add_argument("--sovits", help="a SoVITS .pth (default: the newest of the experiment)")
    ap.add_argument("--text", default=TEST_TEXT, help="what the test files say")
    ap.add_argument(
        "--top-k",
        type=int,
        default=15,
        help="top_k for the test files only; the phone's is set in the app (default: 15)",
    )
    ap.add_argument(
        "--top-p",
        type=float,
        default=1.0,
        help="top_p for the test files only; the phone's is set in the app (default: 1)",
    )
    ap.add_argument(
        "--temperature",
        type=float,
        default=1.0,
        help="temperature for the test files only; the phone's is set in the app (default: 1)",
    )
    ap.add_argument("--out", help="output folder (default: output/makomuse)")
    ap.add_argument("--graphs", help="folder with the graph files instead of downloading them")
    ap.add_argument("--no-test", action="store_true", help="skip the test files")
    args = ap.parse_args()

    root = find_root(os.path.dirname(os.path.abspath(__file__)))
    os.chdir(root)
    sys.path.insert(0, root)
    sys.path.insert(0, os.path.join(root, "GPT_SoVITS"))
    exp = args.exp or args.name.lower()
    out_dir = os.path.abspath(args.out or os.path.join(root, "output", "makomuse"))
    os.makedirs(out_dir, exist_ok=True)
    safe = re.sub(r"[^A-Za-z0-9 ._-]", "", args.name).strip() or "voice"

    gpt = args.gpt or newest(
        os.path.join(root, "GPT_weights_v2ProPlus", f"{exp}-e*.ckpt"), r"-e(\d+)\.ckpt$"
    )
    sovits = args.sovits or newest(
        os.path.join(root, "SoVITS_weights_v2ProPlus", f"{exp}_e*.pth"), r"_e(\d+)_s(\d+)"
    )
    if not gpt or not os.path.isfile(gpt):
        fail(f"no GPT weights named {exp}-e*.ckpt in GPT_weights_v2ProPlus. Check --exp.")
    if not sovits or not os.path.isfile(sovits):
        fail(f"no SoVITS weights named {exp}_e*_s*.pth in SoVITS_weights_v2ProPlus. Check --exp.")
    step(f"GPT weights:    {os.path.basename(gpt)}")
    step(f"SoVITS weights: {os.path.basename(sovits)}")

    moods_dir = os.path.abspath(args.moods or os.path.join(root, "output", "moods"))
    refs: list[tuple[str, str, str]] = []  # (mood, clip, words)
    if args.ref is None:
        for mood, clip in find_moods(moods_dir):
            refs.append((mood, clip, text_for(clip, root, mood)))
    if not refs:
        clip, listed_text = choose_ref(args.ref, root)
        refs.append(("default", clip, (args.ref_text or listed_text or "").strip()))
    for mood, clip, words in refs:
        if not words:
            fail(
                f'the words of {os.path.basename(clip)} are unknown; pass them with --ref-text "...".'
            )
        secs = seconds_of(clip)
        if secs and not 3 <= secs <= 10:
            fail(
                f"{os.path.basename(clip)} ({mood}) is {secs:.1f} s long; pick a clip of 3 to 10 s."
            )
    refs = [(m, c, w if w[-1] in SPLITS else w + ".") for m, c, w in refs]
    names = [m for m, _, _ in refs]
    default = (args.default or ("calm" if "calm" in names else names[0])).lower()
    if default not in names:
        fail(f"--default {default} is not one of the moods: {', '.join(names)}.")
    for mood, clip, words in refs:
        mark = "  (default)" if mood == default else ""
        step(f"{mood + ':':<11} {os.path.basename(clip)}{mark}\n             says: {words}")

    graphs = fetch_graphs(os.path.join(out_dir, ".graphs"), args.graphs)
    with open(os.path.join(graphs, "layout.json")) as f:
        layout = json.load(f)

    import librosa
    import torch
    import torchaudio

    torch.set_grad_enabled(False)
    from feature_extractor import cnhubert
    from module import commons
    from module.mel_processing import spectrogram_torch
    from module.models import SynthesizerTrn
    from sv import SV
    from text import cleaned_text_to_sequence, symbols2
    from text.cleaner import clean_text

    step("loading the weights")
    gpt_dict = torch.load(gpt, map_location="cpu", weights_only=False)
    s1 = gpt_dict["weight"]
    s2 = load_sovits(sovits)
    w2 = s2["weight"]
    if "sv_emb.weight" not in w2 or "ge_to512.weight" not in w2:
        fail(f"{os.path.basename(sovits)} is not a v2ProPlus model.")

    work = tempfile.mkdtemp(prefix="makomuse-gsv-", dir=out_dir)
    try:
        step("writing the weights")

        def encoder_key(key):
            if key.startswith("encoder."):
                return s1.get("model." + key[len("encoder.") :])
            return w2.get(key[len("vits.") :])

        write_fp16(
            os.path.join(work, "t2s_encoder_fp16.bin"), layout["t2s_encoder_fp32.bin"], encoder_key
        )
        write_fp16(
            os.path.join(work, "t2s_shared_fp16.bin"),
            layout["t2s_shared_fp32.bin"],
            lambda k: s1.get("model." + k.replace("transformer_encoder", "h")),
        )
        write_fp16(
            os.path.join(work, "vits_fp16.bin"),
            layout["vits_fp32.bin"],
            lambda k: w2.get(k[len("vq_model.") :] if k.startswith("vq_model.") else k),
        )

        hps = Attr(s2["config"])
        hps.model.semantic_frame_rate = "25hz"
        hps.model.version = "v2ProPlus"
        vq = SynthesizerTrn(
            hps.data.filter_length // 2 + 1,
            hps.train.segment_size // hps.data.hop_length,
            n_speakers=hps.data.n_speakers,
            **hps.model,
        )
        if hasattr(vq, "enc_q"):
            del vq.enc_q
        vq.load_state_dict(w2, strict=False)
        vq.eval()
        cnhubert.cnhubert_base_path = os.environ.get(
            "cnhubert_base_path", "GPT_SoVITS/pretrained_models/chinese-hubert-base"
        )
        ssl_model = cnhubert.get_model()
        sv_model = SV("cpu", False)
        sr1 = int(hps.data.sampling_rate)

        def measure(clip: str):
            """GPT-SoVITS's reading of a reference clip: HuBERT features, tokens, speaker vectors."""
            wav16, _ = librosa.load(clip, sr=16000)
            wav16_t = torch.from_numpy(wav16).float()
            wav16_t = torch.cat([wav16_t, torch.zeros(int(SAMPLE_RATE * PAUSE))])
            ssl = ssl_model.model(wav16_t.unsqueeze(0))["last_hidden_state"].transpose(1, 2)
            codes = vq.extract_latent(ssl)[0, 0].tolist()
            audio, sr0 = torchaudio.load(clip)
            audio = audio.float()
            if audio.shape[0] > 1:
                audio = audio.mean(0, keepdim=True)
            if sr0 != sr1:
                audio = torchaudio.functional.resample(audio, sr0, sr1)
            peak = audio.abs().max()
            if peak > 1:
                audio = audio / min(2, float(peak))
            spec = spectrogram_torch(
                audio,
                hps.data.filter_length,
                hps.data.sampling_rate,
                hps.data.hop_length,
                hps.data.win_length,
                center=False,
            )
            sv_emb = sv_model.compute_embedding3(torchaudio.functional.resample(audio, sr1, 16000))
            mask = torch.unsqueeze(
                commons.sequence_mask(torch.LongTensor([spec.size(2)]), spec.size(2)), 1
            ).to(spec.dtype)
            ge = vq.ref_enc(spec[:, :704] * mask, mask)
            ge = vq.prelu(ge + vq.sv_emb(sv_emb).unsqueeze(-1))
            ge_adv = vq.ge_to512(ge.transpose(2, 1)).transpose(2, 1)
            if list(ge.shape) != [1, 1024, 1] or list(ge_adv.shape) != [1, 512, 1]:
                fail(f"unexpected speaker vector shapes {list(ge.shape)} {list(ge_adv.shape)}.")
            return ssl.float().numpy().astype("<f4"), codes, ge, ge_adv

        moods, codes_of = {}, {}
        for mood, clip, words in refs:
            step(f"measuring the {mood} clip")
            ssl_np, codes, ge, ge_adv = measure(clip)
            files = {
                "ssl": f"ref_{mood}_ssl.f32",
                "ge": f"ref_{mood}_ge.f32",
                "geAdvanced": f"ref_{mood}_geadv.f32",
            }
            ssl_np.tofile(os.path.join(work, files["ssl"]))
            ge.float().numpy().astype("<f4").tofile(os.path.join(work, files["ge"]))
            ge_adv.float().numpy().astype("<f4").tofile(os.path.join(work, files["geAdvanced"]))
            # the web app puts a full stop after words that end without one
            words = words if words[-1] in SPLITS else words + "."
            moods[mood] = {
                "refText": words,
                "refSeq": phones_for(words, clean_text, cleaned_text_to_sequence),
                "sslShape": list(ssl_np.shape),
                **files,
                "clip": os.path.basename(clip),
            }
            codes_of[mood] = codes

        for name in GRAPHS:
            if name.endswith(".onnx"):
                shutil.copyfile(os.path.join(graphs, name), os.path.join(work, name))
        meta = {
            "format": "makomuse-gsv",
            "formatVersion": FORMAT_VERSION,
            "name": args.name,
            "modelVersion": "v2ProPlus",
            "language": "en",
            "sampleRate": SAMPLE_RATE,
            "pauseSeconds": PAUSE,
            "maxSteps": MAX_STEPS,
            "defaultMood": default,
            "moods": moods,
            "graphs": [n for n in GRAPHS if n.endswith(".onnx")],
            "weights": {
                "t2s_encoder_fp32.bin": {
                    "fp16": "t2s_encoder_fp16.bin",
                    "bytes": layout["t2s_encoder_fp32.bin"]["bytes"],
                },
                "t2s_shared_fp32.bin": {
                    "fp16": "t2s_shared_fp16.bin",
                    "bytes": layout["t2s_shared_fp32.bin"]["bytes"],
                },
                "vits_fp32.bin": {
                    "fp16": "vits_fp16.bin",
                    "bytes": layout["vits_fp32.bin"]["bytes"],
                },
            },
            "symbols": list(symbols2.symbols),
            "source": {"gpt": os.path.basename(gpt), "sovits": os.path.basename(sovits)},
            "exported": time.strftime("%Y-%m-%d"),
        }
        with open(os.path.join(work, "gsv.json"), "w", encoding="utf-8") as f:
            json.dump(meta, f, ensure_ascii=False)
        mood_files = [m[k] for m in moods.values() for k in ("ssl", "ge", "geAdvanced")]

        tests = []
        if not args.no_test:
            for old in glob.glob(os.path.join(out_dir, "test*.wav")):
                os.remove(old)
            try:
                import onnxruntime as ort
            except ImportError:
                ort = None
                print("  onnxruntime is not installed here, so there are no test files.")
                print("  To get them, run this in Ubuntu, then the export again:")
                print('  docker exec -it gsv bash -ic "pip install onnxruntime"')
            if ort is not None:
                run_dir = os.path.join(work, "run")
                os.makedirs(run_dir)
                for name in meta["graphs"] + mood_files:
                    shutil.copyfile(os.path.join(work, name), os.path.join(run_dir, name))
                for full, info in meta["weights"].items():
                    np.fromfile(os.path.join(work, info["fp16"]), dtype="<f2").astype("<f4").tofile(
                        os.path.join(run_dir, full)
                    )
                ids = [
                    phones_for(
                        s if s[-1] in SPLITS else s + ".", clean_text, cleaned_text_to_sequence
                    )
                    for s in split_sentences(args.text)
                ]
                try:
                    runner = Runner(run_dir, ort, args.top_k, args.temperature, args.top_p)
                except Exception as e:  # an onnxruntime too old for the graphs, say
                    runner = None
                    print(
                        f"  No test files: onnxruntime {ort.__version__} could not load the graphs ({e})."
                    )
                    print("  To get them, run this in Ubuntu, then the export again:")
                    print(f'  docker exec -it gsv bash -ic "pip install -U {ort_package()}"')
                for mood in moods if runner else []:
                    step(f"making test_{mood}.wav the way the phone will")
                    started = time.time()
                    audio_out, prompts = runner.speak(moods[mood], run_dir, ids)
                    took = time.time() - started
                    codes = codes_of[mood]
                    same = sum(1 for a, b in zip(prompts, codes, strict=False) if a == b)
                    if len(prompts) != len(codes) or same < 0.98 * len(codes):
                        fail(
                            f"the converted model reads the {mood} clip differently "
                            f"({same}/{len(codes)} tokens match)."
                        )
                    path = os.path.join(out_dir, f"test_{mood}.wav")
                    write_wav(path, audio_out)
                    tests.append(path)
                    print(f"  {audio_out.size / SAMPLE_RATE:.1f} s of speech in {took:.1f} s")
                shutil.rmtree(run_dir)

        step("packing the voice file")
        zip_path = os.path.join(out_dir, f"{safe}.gsv.zip")
        names = (
            ["gsv.json"]
            + meta["graphs"]
            + [w["fp16"] for w in meta["weights"].values()]
            + mood_files
        )
        partial = zip_path + ".part"
        with zipfile.ZipFile(partial, "w", zipfile.ZIP_STORED, allowZip64=True) as z:
            for name in names:
                z.write(os.path.join(work, name), name)
        os.replace(partial, zip_path)
    finally:
        shutil.rmtree(work, ignore_errors=True)
    size = os.path.getsize(zip_path) / 1e6
    print(f"\nDone: {zip_path} ({size:.0f} MB, {len(moods)} mood{'s' if len(moods) != 1 else ''})")
    if tests:
        print(f"Listen first: the test_*.wav files in {out_dir}")


if __name__ == "__main__":
    main()
