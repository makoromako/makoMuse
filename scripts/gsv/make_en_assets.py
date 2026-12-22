"""Write the English text data the phone's GPT-SoVITS voices read.

GPT-SoVITS turns English text into phones with g2p_en, NLTK's tagger and wordsegment; the
app reimplements that pipeline in Kotlin (io.github.nanomuse.speech.gsv) and reads the same
data from these files:

  cmudict.tsv     GPT-SoVITS's merged CMU dictionary (engdict_cache + engdict-hot), first
                  pronunciation, minus the six abbreviations GPT-SoVITS deletes
  names.tsv       GPT-SoVITS's name dictionary (namedict_cache)
  homographs.tsv  g2p_en's homographs with GPT-SoVITS's two corrections
  g2p_en.bin      g2p_en's checkpoint20 network, float32 little endian
  tagger.tsv      NLTK averaged_perceptron_tagger_eng weights, tagdict.tsv, classes.txt
  unigrams.tsv, bigrams.tsv  wordsegment's counts

Every .tsv is key TAB value per line, sorted by the key's UTF-8 bytes, so the app can binary
search the file without building a map.

usage: python make_en_assets.py GSV_TEXT G2P_EN TAGGER_DIR WORDSEGMENT OUT_DIR
  GSV_TEXT     GPT_SoVITS/text in a GPT-SoVITS checkout
  G2P_EN       the g2p_en package folder (checkpoint20.npz, homographs.en)
  TAGGER_DIR   nltk_data/taggers/averaged_perceptron_tagger_eng
  WORDSEGMENT  the wordsegment package folder (unigrams.txt, bigrams.txt)
"""

import json
import os
import pickle
import sys

import numpy as np

DELETED = ["ae", "ai", "ar", "ios", "hud", "os"]
G2P_ORDER = [
    "enc_emb",
    "enc_w_ih",
    "enc_w_hh",
    "enc_b_ih",
    "enc_b_hh",
    "dec_emb",
    "dec_w_ih",
    "dec_w_hh",
    "dec_b_ih",
    "dec_b_hh",
    "fc_w",
    "fc_b",
]


class DataOnly(pickle.Unpickler):
    """The caches hold plain dicts, lists and strings; refuse anything else."""

    def find_class(self, module, name):
        raise pickle.UnpicklingError(f"unexpected object {module}.{name}")


def load_pickle(path):
    with open(path, "rb") as f:
        return DataOnly(f).load()


def write_table(path, rows):
    seen = set()
    lines = []
    for key, value in rows.items():
        if "\t" in key or "\n" in key or "\n" in value:
            raise SystemExit(f"{path}: bad key {key!r}")
        seen.add(key)
        lines.append((key.encode("utf-8"), f"{key}\t{value}\n"))
    lines.sort(key=lambda kv: kv[0])
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for _, line in lines:
            f.write(line)
    print(f"{os.path.basename(path)}: {len(lines)} rows, {os.path.getsize(path)} bytes")


def main():
    gsv_text, g2p_dir, tagger_dir, ws_dir, out = sys.argv[1:6]
    os.makedirs(out, exist_ok=True)

    cmu = load_pickle(os.path.join(gsv_text, "engdict_cache.pickle"))
    with open(os.path.join(gsv_text, "engdict-hot.rep")) as f:
        for line in f:
            parts = line.strip().split(" ")
            if parts and parts[0]:
                cmu[parts[0].lower()] = [parts[1:]]
    for word in DELETED:
        del cmu[word]
    write_table(os.path.join(out, "cmudict.tsv"), {w: " ".join(p[0]) for w, p in cmu.items()})

    names = load_pickle(os.path.join(gsv_text, "namedict_cache.pickle"))
    write_table(os.path.join(out, "names.tsv"), {w: " ".join(p[0]) for w, p in names.items()})

    homographs = {}
    with open(os.path.join(g2p_dir, "homographs.en"), encoding="utf-8") as f:
        for line in f.read().splitlines():
            if line.startswith("#"):
                continue
            head, p1, p2, pos = line.strip().split("|")
            homographs[head.lower()] = (p1.split(), p2.split(), pos)
    homographs["read"] = (["R", "IY1", "D"], ["R", "EH1", "D"], "VBP")
    homographs["complex"] = (
        ["K", "AH0", "M", "P", "L", "EH1", "K", "S"],
        ["K", "AA1", "M", "P", "L", "EH0", "K", "S"],
        "JJ",
    )
    write_table(
        os.path.join(out, "homographs.tsv"),
        {w: f"{' '.join(a)}\t{' '.join(b)}\t{pos}" for w, (a, b, pos) in homographs.items()},
    )

    z = np.load(os.path.join(g2p_dir, "checkpoint20.npz"))
    with open(os.path.join(out, "g2p_en.bin"), "wb") as f:
        for name in G2P_ORDER:
            f.write(z[name].astype("<f4").tobytes())
    print("g2p_en.bin:", {n: list(z[n].shape) for n in G2P_ORDER})

    base = os.path.join(tagger_dir, "averaged_perceptron_tagger_eng")
    with open(base + ".weights.json") as f:
        weights = json.load(f)
    with open(base + ".tagdict.json") as f:
        tagdict = json.load(f)
    with open(base + ".classes.json") as f:
        classes = json.load(f)
    write_table(
        os.path.join(out, "tagger.tsv"),
        {
            feat: " ".join(f"{tag} {repr(float(w))}" for tag, w in tags.items())
            for feat, tags in weights.items()
        },
    )
    write_table(os.path.join(out, "tagdict.tsv"), dict(tagdict))
    with open(os.path.join(out, "classes.txt"), "w") as f:
        f.write("\n".join(sorted(classes)) + "\n")

    for name in ("unigrams", "bigrams"):
        rows = {}
        with open(os.path.join(ws_dir, f"{name}.txt"), encoding="utf-8") as f:
            for line in f:
                word, number = line.rstrip("\n").split("\t")
                rows[word] = number
        write_table(os.path.join(out, f"{name}.tsv"), rows)


if __name__ == "__main__":
    main()
