"""Build the model graphs a makoMuse GPT-SoVITS voice runs on.

The graphs come from Genie TTS (https://github.com/High-Logic/Genie-TTS, MIT licence), which
traced GPT-SoVITS v2 and v2ProPlus to ONNX. This relinks each graph so its weights are read
from one float32 file, tensor after tensor in a fixed order, and writes that order to
layout.json. export_voice.py fills the files in that order from a trained voice.

The two decoders also get two inputs in place of constants Genie traced in: top_k (int64,
was 15) and temperature (float32, was 1.0); and a third, top_p (float32), with GPT-SoVITS's
top_p filter, which Genie left out because the web app's default of 1 turns it off. So the app
can change how a voice samples.

usage: python make_graphs.py GENIE_SRC OUT_DIR
GENIE_SRC is src/genie_tts in a Genie checkout (commit 276da5c73bfa7aee58a3da1f2f785c53adf43979).
Needs numpy and onnx.
"""

import json
import os
import sys

import numpy as np
import onnx
import onnx.numpy_helper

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


def constant_value(graph, name):
    for node in graph.node:
        if node.op_type == "Constant" and name in node.output:
            return onnx.numpy_helper.to_array(node.attribute[0].t)
    return None


def expose_sampling(model, template):
    """Makes the decoder's top_k and temperature graph inputs instead of constants."""
    graph = model.graph
    producer = {out: node for node in graph.node for out in node.output}
    topk = [n for n in graph.node if n.op_type == "TopK"]
    if len(topk) != 1:
        raise SystemExit(f"{template}: expected one TopK, found {len(topk)}")
    reshape = producer[topk[0].input[1]]
    divide = producer[topk[0].input[0]]
    if reshape.op_type != "Reshape" or divide.op_type != "Div":
        raise SystemExit(f"{template}: TopK is not fed by Reshape and Div")
    if (
        constant_value(graph, reshape.input[0]) != 15
        or constant_value(graph, divide.input[1]) != 1.0
    ):
        raise SystemExit(f"{template}: top_k or temperature is not the traced 15 and 1.0")
    for node, slot, name in ((reshape, 0, "top_k"), (divide, 1, "temperature")):
        old = node.input[slot]
        node.input[slot] = name
        if not any(old in n.input for n in graph.node):
            graph.node.remove(producer[old])
    add_top_p(graph, divide)
    graph.input.append(onnx.helper.make_tensor_value_info("top_k", onnx.TensorProto.INT64, []))
    graph.input.append(
        onnx.helper.make_tensor_value_info("temperature", onnx.TensorProto.FLOAT, [])
    )


def add_top_p(graph, divide):
    """Puts GPT-SoVITS's top_p filter on the logits [divide] takes (after the repetition penalty,
    before the temperature, as AR/models/utils.py's sample() orders them). Rank 0 always stays;
    a top_p of 1 or more passes the logits through untouched."""
    h, tp = onnx.helper, onnx.TensorProto
    p = "/mk_top_p/"
    logits = divide.input[0]

    def const(name, dtype, value):
        return h.make_node(
            "Constant",
            [],
            [p + name],
            name=p + name,
            value=h.make_tensor(p + name, dtype, [], [value]),
        )

    nodes = [
        const("axis", tp.INT64, 0),
        const("one", tp.INT64, 1),
        const("half", tp.FLOAT, 0.5),
        const("one_f", tp.FLOAT, 1.0),
        const("neg_inf", tp.FLOAT, float("-inf")),
        h.make_node("Shape", [logits], [p + "k"], name=p + "Shape"),
        h.make_node(
            "TopK", [logits, p + "k"], [p + "sorted", p + "order"], name=p + "Sort", axis=-1
        ),
        h.make_node("Softmax", [p + "sorted"], [p + "probs"], name=p + "Softmax", axis=-1),
        h.make_node("CumSum", [p + "probs", p + "axis"], [p + "cum"], name=p + "CumSum"),
        h.make_node("Greater", [p + "cum", "top_p"], [p + "over"], name=p + "Over"),
        h.make_node(
            "ConstantOfShape",
            [p + "k"],
            [p + "ones"],
            name=p + "Ones",
            value=h.make_tensor(p + "ones_value", tp.INT64, [1], [1]),
        ),
        h.make_node("CumSum", [p + "ones", p + "axis"], [p + "rank"], name=p + "Rank"),
        h.make_node("Greater", [p + "rank", p + "one"], [p + "not_first"], name=p + "NotFirst"),
        h.make_node("And", [p + "over", p + "not_first"], [p + "drop_sorted"], name=p + "Drop"),
        h.make_node(
            "Cast", [p + "drop_sorted"], [p + "drop_sorted_f"], name=p + "Cast", to=tp.FLOAT
        ),
        h.make_node(
            "ConstantOfShape",
            [p + "k"],
            [p + "zeros"],
            name=p + "Zeros",
            value=h.make_tensor(p + "zeros_value", tp.FLOAT, [1], [0.0]),
        ),
        h.make_node(
            "ScatterElements",
            [p + "zeros", p + "order", p + "drop_sorted_f"],
            [p + "drop_f"],
            name=p + "Unsort",
            axis=0,
        ),
        h.make_node("Greater", [p + "drop_f", p + "half"], [p + "drop"], name=p + "DropMask"),
        h.make_node("Where", [p + "drop", p + "neg_inf", logits], [p + "kept"], name=p + "Filter"),
        h.make_node("Less", ["top_p", p + "one_f"], [p + "on"], name=p + "On"),
        h.make_node("Where", [p + "on", p + "kept", logits], [p + "out"], name=p + "Out"),
    ]
    at = list(graph.node).index(divide)
    for i, node in enumerate(nodes):
        graph.node.insert(at + i, node)
    divide.input[0] = p + "out"
    graph.input.append(h.make_tensor_value_info("top_p", tp.FLOAT, []))


def relink(template, key_order, bin_name, dest):
    model = onnx.load(template, load_external_data=False)
    if "decoder" in os.path.basename(template):
        expose_sampling(model, template)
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
