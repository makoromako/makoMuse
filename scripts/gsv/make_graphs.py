"""Build the model graphs a makoMuse GPT-SoVITS voice runs on.

The graphs come from Genie TTS (https://github.com/High-Logic/Genie-TTS, MIT licence), which
traced GPT-SoVITS v2 and v2ProPlus to ONNX. This relinks each graph so its weights are read
from one float32 file, tensor after tensor in a fixed order, and writes that order to
layout.json. export_voice.py fills the files in that order from a trained voice.

usage: python make_graphs.py GENIE_SRC OUT_DIR
GENIE_SRC is src/genie_tts in a Genie checkout (commit 276da5c73bfa7aee58a3da1f2f785c53adf43979).
Needs numpy and onnx.
"""

import json
import os
import sys

import numpy as np
import onnx

ENCODER_KEYS = [
    "encoder.ar_text_embedding.word_embeddings.weight",
    "encoder.bert_proj.weight",
    "encoder.bert_proj.bias",
    "encoder.ar_text_position.alpha",
    "vits.ssl_proj.weight",
    "vits.ssl_proj.bias",
    "vits.quantizer.vq.layers.0._codebook.embed",
]


def read_keys(path):
    with open(path) as f:
        return [line.strip() for line in f if line.strip()]


def relink(template, key_order, bin_name, dest):
    model = onnx.load(template, load_external_data=False)
    by_name = {t.name: t for t in model.graph.initializer}
    if set(by_name) != set(key_order):
        raise SystemExit(f"{template}: keys differ: {sorted(set(by_name) ^ set(key_order))[:5]}")
    offset = 0
    table = []
    for key in key_order:
        tensor = by_name[key]
        if tensor.data_type != onnx.TensorProto.FLOAT:
            raise SystemExit(f"{template}: {key} is not float32")
        count = int(np.prod(tensor.dims)) if len(tensor.dims) else 1
        tensor.ClearField("raw_data")
        tensor.data_location = onnx.TensorProto.EXTERNAL
        del tensor.external_data[:]
        for k, v in (("location", bin_name), ("offset", str(offset)), ("length", str(count * 4))):
            entry = tensor.external_data.add()
            entry.key, entry.value = k, v
        table.append({"key": key, "shape": [int(d) for d in tensor.dims], "count": count})
        offset += count * 4
    onnx.save(model, dest)
    return table, offset


def main():
    src, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    data = os.path.join(src, "Data")
    t2s = read_keys(os.path.join(data, "v2/Keys/t2s_onnx_keys.txt"))
    vits = read_keys(os.path.join(data, "v2ProPlus/Keys/vits_weights.txt"))
    layout = {}
    jobs = [
        ("v2/Models/t2s_encoder_fp32.onnx", ENCODER_KEYS, "t2s_encoder_fp32.bin"),
        ("v2/Models/t2s_first_stage_decoder_fp32.onnx", t2s, "t2s_shared_fp32.bin"),
        ("v2/Models/t2s_stage_decoder_fp32.onnx", t2s, "t2s_shared_fp32.bin"),
        ("v2ProPlus/Models/vits_fp32.onnx", vits, "vits_fp32.bin"),
    ]
    for template, keys, bin_name in jobs:
        dest = os.path.join(out, os.path.basename(template))
        table, size = relink(os.path.join(data, template), keys, bin_name, dest)
        entry = {"bytes": size, "tensors": table}
        if bin_name in layout and layout[bin_name] != entry:
            raise SystemExit(f"{bin_name}: the two decoders disagree")
        layout[bin_name] = entry
    with open(os.path.join(out, "layout.json"), "w") as f:
        json.dump(layout, f, indent=0)
        f.write("\n")
    for name, entry in layout.items():
        print(name, entry["bytes"], len(entry["tensors"]))


if __name__ == "__main__":
    main()
