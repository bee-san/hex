#!/usr/bin/env python3
"""Converts efwkjn/whisper-ja-760M (a Japanese Whisper large-v3-turbo finetune) to whisper.cpp's ggml format.

The model was trained on a pruned vocabulary of 10,240 tokens; its mapping.txt gives each one's id in Whisper's own
51,866-token vocabulary. whisper.cpp expects Whisper's ids, so the token embedding is padded back to 51,866 rows (the
model card suggests this for engines with a fixed vocabulary): each kept token goes to its original id, every other row
is zero, and those tokens are named [_HEX_PRUNED_] in the file, which hexspeech.cpp never lets the decoder pick.

No PyTorch: the weights are read with safetensors' NumPy loader and written as whisper.cpp's convert-h5-to-ggml.py
writes them (f16 matrices, f32 vectors, biases and positional embeddings).

Usage: convert-whisper-ja.py MODEL_DIR TURBO_TOKENIZER_DIR MEL_FILTERS_NPZ OUT_FILE
  MODEL_DIR             whisper-ja-760M: config.json, model.safetensors, mapping.txt
  TURBO_TOKENIZER_DIR   openai/whisper-large-v3-turbo's vocab.json and added_tokens.json
  MEL_FILTERS_NPZ       openai/whisper's whisper/assets/mel_filters.npz
"""
import json
import struct
import sys
from pathlib import Path

import numpy as np
from safetensors.numpy import load_file

PRUNED = b"[_HEX_PRUNED_]"
FULL_VOCAB = 51866

CONV = {
    "self_attn.k_proj": "attn.key", "self_attn.q_proj": "attn.query", "self_attn.v_proj": "attn.value",
    "self_attn.out_proj": "attn.out", "self_attn_layer_norm": "attn_ln", "encoder_attn.q_proj": "cross_attn.query",
    "encoder_attn.v_proj": "cross_attn.value", "encoder_attn.out_proj": "cross_attn.out",
    "encoder_attn_layer_norm": "cross_attn_ln", "fc1": "mlp.0", "fc2": "mlp.2", "final_layer_norm": "mlp_ln",
    "encoder.layer_norm.bias": "encoder.ln_post.bias", "encoder.layer_norm.weight": "encoder.ln_post.weight",
    "encoder.embed_positions.weight": "encoder.positional_embedding",
    "decoder.layer_norm.bias": "decoder.ln.bias", "decoder.layer_norm.weight": "decoder.ln.weight",
    "decoder.embed_positions.weight": "decoder.positional_embedding",
    "decoder.embed_tokens.weight": "decoder.token_embedding.weight",
}


def bytes_to_unicode():
    bs = list(range(ord("!"), ord("~") + 1)) + list(range(ord("¡"), ord("¬") + 1)) + list(range(ord("®"), ord("ÿ") + 1))
    cs = bs[:]
    n = 0
    for b in range(2 ** 8):
        if b not in bs:
            bs.append(b)
            cs.append(2 ** 8 + n)
            n += 1
    return dict(zip(bs, [chr(c) for c in cs]))


def ggml_name(name):
    parts = name.split(".")[1:]  # drop "model."
    if parts[1] == "layers":
        parts[1] = "blocks"
        inner = ".".join(parts[3:-1])
        if inner == "encoder_attn.k_proj":
            mapped = "attn.key" if parts[0] == "encoder" else "cross_attn.key"
        else:
            mapped = CONV[inner]
        return ".".join(parts[:3] + [mapped] + parts[-1:])
    joined = ".".join(parts)
    return CONV.get(joined, joined)


def main():
    model_dir, turbo_dir, mel_npz, out = (Path(a) for a in sys.argv[1:5])
    config = json.loads((model_dir / "config.json").read_text())
    mapping = [int(line) for line in (model_dir / "mapping.txt").read_text().split()]
    assert len(mapping) == config["vocab_size"], (len(mapping), config["vocab_size"])
    assert max(mapping) == FULL_VOCAB - 1 and len(set(mapping)) == len(mapping)
    kept = set(mapping)

    vocab = json.loads((turbo_dir / "vocab.json").read_text(encoding="utf8"))
    vocab.update(json.loads((turbo_dir / "added_tokens.json").read_text(encoding="utf8")))
    by_id = {i: t for t, i in vocab.items()}
    assert sorted(by_id) == list(range(FULL_VOCAB)), "turbo's tokenizer should name every one of 51,866 ids"
    decoder = {v: k for k, v in bytes_to_unicode().items()}

    weights = load_file(str(model_dir / "model.safetensors"))
    with np.load(mel_npz) as f:
        filters = f[f"mel_{config['num_mel_bins']}"].astype(np.float32)

    with open(out, "wb") as fout:
        hp = [FULL_VOCAB, config["max_source_positions"], config["d_model"], config["encoder_attention_heads"],
              config["encoder_layers"], config["max_target_positions"], config["d_model"],
              config["decoder_attention_heads"], config["decoder_layers"], config["num_mel_bins"], 1]
        fout.write(struct.pack("i", 0x67676D6C))
        fout.write(struct.pack("11i", *hp))
        fout.write(struct.pack("ii", *filters.shape))
        fout.write(filters.tobytes())

        fout.write(struct.pack("i", FULL_VOCAB))
        for i in range(FULL_VOCAB):
            token = by_id[i]
            if i not in kept:
                text = PRUNED
            elif token.startswith("<|") and token.endswith("|>"):
                text = token.encode("utf-8")  # special tokens are written as they are named
            else:
                text = bytes(decoder[c] for c in token)
            fout.write(struct.pack("i", len(text)))
            fout.write(text)

        for src, data in weights.items():
            if src == "proj_out.weight":
                continue  # tied to the token embedding
            name = ggml_name(src)
            data = data.astype(np.float32)
            if name == "decoder.token_embedding.weight":
                padded = np.zeros((FULL_VOCAB, data.shape[1]), dtype=np.float32)
                padded[np.array(mapping)] = data
                data = padded
            data = data.squeeze()
            if name in ("encoder.conv1.bias", "encoder.conv2.bias"):
                data = data.reshape(data.shape[0], 1)
            n_dims = len(data.shape)
            f32 = n_dims < 2 or name in ("encoder.conv1.bias", "encoder.conv2.bias",
                                         "encoder.positional_embedding", "decoder.positional_embedding")
            data = data.astype(np.float32 if f32 else np.float16)
            encoded = name.encode("utf-8")
            fout.write(struct.pack("iii", n_dims, len(encoded), 0 if f32 else 1))
            for i in range(n_dims):
                fout.write(struct.pack("i", data.shape[n_dims - 1 - i]))
            fout.write(encoded)
            data.tofile(fout)
            print(src, "->", name, data.shape, data.dtype)
    print("wrote", out, f"({FULL_VOCAB - len(kept)} pruned tokens marked)")


if __name__ == "__main__":
    main()
