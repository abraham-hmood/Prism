"""
Tests for the LittleBit trainer.

Run on a PC:

    python -m pytest tools/littlebit/test_littlebit.py -q
    # or, without pytest:
    python tools/littlebit/test_littlebit.py

The end-to-end test is deliberately a *memorisation* test. It builds a tiny
parent, teaches it a handful of objective facts, distils that parent into a
LittleBit student and then asks the student for the same facts. The point is to
prove that gradients reach the factors and that the distilled student reproduces
the teacher -- not that a 0.3-bit model is truthful about the world. On this
tiny corpus the bar is 90% exact answers, which is the bar the request sets for
the pipeline itself.
"""

from __future__ import annotations

import json
import sys
import tempfile
from pathlib import Path

import torch

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import datasets as prism_datasets
from littlebit_core import (
    LittleBitLinear,
    materialize,
    pack_signs,
    rank_for,
    unpack_signs,
    dual_svid,
)
from train import TrainConfig, build_student, distill_step, export, token_stream


# ── a tiny deterministic parent ──────────────────────────────────────────────


class TinyTokenizer:
    """A word-level tokenizer just large enough for the test corpus."""

    def __init__(self, words: list[str]):
        self.words = ["<pad>", "<eos>"] + sorted(set(words))
        self.index = {word: i for i, word in enumerate(self.words)}
        self.pad_token_id = 0
        self.eos_token_id = 1

    def __call__(self, text, add_special_tokens=True, return_tensors=None):
        ids = [self.index.get(word, 0) for word in text.lower().split()]
        if add_special_tokens:
            ids = ids + [self.eos_token_id]
        if return_tensors == "pt":
            return {"input_ids": torch.tensor([ids], dtype=torch.long)}
        return {"input_ids": ids}

    def decode(self, ids, skip_special_tokens=True):
        words = []
        for index in ids:
            index = int(index)
            if skip_special_tokens and index in (self.pad_token_id, self.eos_token_id):
                continue
            if 0 <= index < len(self.words):
                words.append(self.words[index])
        return " ".join(words)


FACTS = [
    ("what is the capital of france", "paris"),
    ("what is two plus two", "four"),
    ("what colour is grass", "green"),
    ("how many legs does a spider have", "eight"),
    ("what is the boiling point of water in celsius", "one hundred"),
    ("what planet is closest to the sun", "mercury"),
    ("what is the chemical symbol for gold", "au"),
    ("how many days are in a week", "seven"),
    ("what is the largest ocean", "pacific"),
    ("what gas do plants breathe in", "carbon dioxide"),
    ("what is the square root of sixty four", "eight"),
    ("how many minutes are in an hour", "sixty"),
    ("what is the capital of japan", "tokyo"),
    ("what is three times three", "nine"),
    ("what is the freezing point of water in celsius", "zero"),
    ("what is the largest planet", "jupiter"),
    ("what is the chemical symbol for water", "h2o"),
    ("how many sides does a triangle have", "three"),
    ("what is the fastest land animal", "cheetah"),
    ("what is ten minus four", "six"),
]


def corpus() -> list[str]:
    lines = []
    for question, answer in FACTS:
        line = f"{question} ? {answer} ."
        lines.extend([line] * 8)
    return lines


def tiny_parent():
    from transformers import LlamaConfig, LlamaForCausalLM

    words = [word for question, answer in FACTS for word in (question + " ? " + answer + " .").split()]
    vocab = len(set(words)) + 8
    # Prism's GGML_TYPE_LB tiles 256 weights per row, so the widths have to be
    # 256-divisible even in a test model -- the real constraint is in the format,
    # not in the test.
    config = LlamaConfig(
        vocab_size=vocab,
        hidden_size=256,
        intermediate_size=512,
        num_hidden_layers=2,
        num_attention_heads=4,
        num_key_value_heads=2,
        max_position_embeddings=128,
    )
    model = LlamaForCausalLM(config)
    tokenizer = TinyTokenizer(words)
    # The test tokenizer's ids must line up with the model's vocabulary.
    assert len(tokenizer.words) <= vocab
    return model, tokenizer


def memorise_teacher(model, tokenizer, steps: int = 600, seq: int = 48) -> None:
    stream = token_stream(corpus(), tokenizer, seq)
    optimizer = torch.optim.AdamW(model.parameters(), lr=5e-3)
    generator = torch.Generator().manual_seed(7)
    model.train()
    for _ in range(steps):
        starts = torch.randint(0, len(stream) - seq - 1, (8,), generator=generator)
        block = torch.stack([stream[s:s + seq + 1] for s in starts])
        # Hugging Face shifts labels internally, so they are the inputs here --
        # passing an already-shifted tensor trains the model one token ahead.
        loss = model(input_ids=block[:, :-1], labels=block[:, :-1]).loss
        optimizer.zero_grad()
        loss.backward()
        optimizer.step()
    model.eval()
    for parameter in model.parameters():
        parameter.requires_grad_(False)


def ask(model, tokenizer, question: str, limit: int = 8) -> str:
    # No EOS after the prompt: the corpus has the answer where the EOS would go,
    # so appending one asks the model for a continuation after the end of a line.
    encoded = tokenizer(question + " ?", add_special_tokens=False, return_tensors="pt")
    with torch.no_grad():
        output = model.generate(**encoded, max_new_tokens=limit, do_sample=False,
                                pad_token_id=tokenizer.pad_token_id)
    return tokenizer.decode(output[0][encoded["input_ids"].shape[1]:])


def accuracy(model, tokenizer) -> float:
    correct = 0
    for question, answer in FACTS:
        text = ask(model, tokenizer, question).lower()
        correct += int(answer in text)
    return correct / len(FACTS)


# ── unit tests ───────────────────────────────────────────────────────────────


def test_rank_matches_native_formula():
    assert rank_for(2560, 2560, 0.3) % 8 == 0
    assert rank_for(2560, 2560, 0.3) >= 8
    assert rank_for(256, 256, 0.1) == 8
    assert rank_for(4096, 4096, 1.0) > rank_for(4096, 4096, 0.1)
    # K/V on grouped-query models gets 4x.
    assert rank_for(2560, 2560, 0.3, 4.0) >= 4 * rank_for(2560, 2560, 0.3) - 8


def test_pack_round_trip():
    signs = torch.tensor([[1.0, -1.0, 1.0], [-1.0, -1.0, 1.0]])
    packed = pack_signs(signs)
    assert packed.shape == (2, 1)
    assert packed.dtype == torch.int32
    # bit 0 = +, bit 1 = -, bit 2 = +
    assert int(packed[0, 0]) == 0b010
    back = unpack_signs(packed, 3)
    assert torch.equal(back, signs)


def test_levels_are_lossy_but_close():
    torch.manual_seed(0)
    # A weight that actually has the low-rank structure the rank formula budgets
    # for. A white-noise matrix at rank 8 would be expected to keep almost none
    # of its energy, and asserting otherwise would be testing the wrong thing.
    left = torch.randn(256, 8)
    right = torch.randn(8, 256)
    weight = left @ right + 0.01 * torch.randn(256, 256)
    init = dual_svid(weight, rank_for(256, 256, 0.3))
    approx = sum(
        materialize(p.u, p.v, p.h, p.lu, p.lv, p.g, differentiable=False)
        for p in init.paths
    )
    relative = float(torch.linalg.norm(approx - weight) / torch.linalg.norm(weight))
    assert relative < 0.7, f"initialisation lost the low-rank structure: {relative}"
    assert abs(init.relative_error - relative) < 1e-6


def test_export_layout_is_what_prism_reads():
    torch.manual_seed(1)
    layer = LittleBitLinear(torch.randn(256, 256), rank_for(256, 256, 0.3), 4)
    tensors = layer.export("model.layers.0.self_attn.q_proj")
    rank = layer.rank
    assert tensors["model.layers.0.self_attn.q_proj.U_packed"].shape == (256, (rank + 31) // 32)
    assert tensors["model.layers.0.self_attn.q_proj.V_packed"].shape == (rank, 8)
    assert tensors["model.layers.0.self_attn.q_proj.u1"].shape == (256,)
    assert tensors["model.layers.0.self_attn.q_proj.u2"].shape == (rank,)
    assert tensors["model.layers.0.self_attn.q_proj.v1"].shape == (rank,)
    assert tensors["model.layers.0.self_attn.q_proj.v2"].shape == (256,)
    assert "model.layers.0.self_attn.q_proj.U_R_packed" in tensors
    # Prism's detector looks for this exact header key.
    assert any(name.endswith(".U_packed") for name in tensors)


def test_packing_is_identical_to_native_word_order():
    # 40 columns means two words; the second word must hold columns 32..39 at
    # bits 0..7, not at bits 32..39 of the first word.
    signs = torch.ones(1, 40)
    signs[0, 32] = -1
    packed = pack_signs(signs)
    assert packed.shape == (1, 2)
    assert int(packed[0, 0]) == 0
    assert int(packed[0, 1]) == 1


# ── dataset readers ──────────────────────────────────────────────────────────


def test_every_dataset_type_contributes_text(tmp_path: Path):
    (tmp_path / "notes").mkdir()
    (tmp_path / "notes" / "a.txt").write_text("the quick brown fox", encoding="utf-8")
    (tmp_path / "records.jsonl").write_text(
        json.dumps({"messages": [{"role": "user", "content": "hi"},
                                 {"role": "assistant", "content": "hello there"}]}) + "\n",
        encoding="utf-8",
    )
    (tmp_path / "table.csv").write_text("text,label\nfirst row,1\nsecond row,0\n", encoding="utf-8")
    (tmp_path / "audio").mkdir()
    (tmp_path / "audio" / "take.wav").write_bytes(b"RIFF")
    (tmp_path / "audio" / "take.txt").write_text("a spoken sentence", encoding="utf-8")
    (tmp_path / "video").mkdir()
    (tmp_path / "video" / "clip.mp4").write_bytes(b"\x00")
    (tmp_path / "video" / "clip.txt").write_text("a caption for the clip", encoding="utf-8")
    (tmp_path / "images" / "cats").mkdir(parents=True)
    (tmp_path / "images" / "cats" / "one.png").write_bytes(b"\x89PNG")
    (tmp_path / "images" / "cats" / "one.txt").write_text("a cat on a mat", encoding="utf-8")

    try:
        import pyarrow as pa
        import pyarrow.parquet as pq
        pq.write_table(pa.table({"text": ["a parquet paragraph"]}), tmp_path / "data.parquet")
    except ImportError:
        pass

    report = prism_datasets.collect(tmp_path)
    joined = "\n".join(report.documents)
    for expected in [
        "quick brown fox", "hello there", "first row", "a spoken sentence",
        "a caption for the clip", "a cat on a mat",
    ]:
        assert expected in joined, expected
    assert report.counts.get("text", 0) >= 1
    assert report.counts.get("audio", 0) >= 1
    assert report.counts.get("video", 0) >= 1
    assert report.counts.get("image", 0) >= 1


# ── end to end ───────────────────────────────────────────────────────────────


def test_distillation_reaches_the_factors():
    """One step must change the latent factors, not only the scales."""
    torch.manual_seed(3)
    parent, tokenizer = tiny_parent()
    config = TrainConfig(parent=Path("."), out=Path("."), distill=True, bpw=0.3,
                         steps=2, batch=2, seq=24, device="cpu")
    student = build_student(parent, config)
    before = [p.detach().clone() for n, p in student.named_parameters() if n.endswith(".u")]
    stream = token_stream(corpus(), tokenizer, 24)
    input_ids = stream[:24].unsqueeze(0).repeat(2, 1)
    labels = stream[1:25].unsqueeze(0).repeat(2, 1)
    loss, _ = distill_step(student, parent, input_ids, labels, config)
    loss.backward()
    changed = sum(
        1 for (n, p), old in zip(
            [(n, p) for n, p in student.named_parameters() if n.endswith(".u")], before
        )
        if p.grad is not None and torch.any(p.grad != 0)
    )
    assert changed > 0, "no gradient reached any LittleBit latent"
    assert torch.isfinite(loss)


def test_end_to_end_reaches_the_truth_bar(tmp_path: Path):
    """Teach a parent facts, distil it, and ask the student the same questions."""
    torch.manual_seed(11)
    parent, tokenizer = tiny_parent()
    memorise_teacher(parent, tokenizer)

    config = TrainConfig(
        parent=Path("."), out=tmp_path, dataset=tmp_path / "corpus", distill=False,
        bpw=0.5, itq=8, steps=240, batch=8, seq=48, lr=3e-3, device="cpu",
        log_every=40, seed=13, hidden_weight=10.0,
    )
    (tmp_path / "corpus").mkdir()
    (tmp_path / "corpus" / "facts.txt").write_text("\n".join(corpus()), encoding="utf-8")

    # The trainer loads its parent from a directory; the tiny parent is passed in
    # memory here, so replicate the two steps train() performs around it.
    student = build_student(parent, config)
    stream = token_stream(corpus(), tokenizer, 48)
    params = [p for n, p in student.named_parameters() if ".paths." in n]
    optimizer = torch.optim.AdamW(params, lr=config.lr)
    generator = torch.Generator().manual_seed(config.seed)
    student.train()
    for step in range(config.steps):
        starts = torch.randint(0, len(stream) - 49, (8,), generator=generator)
        block = torch.stack([stream[s:s + 49] for s in starts])
        loss, _ = distill_step(student, parent, block[:, :-1], block[:, 1:], config)
        optimizer.zero_grad()
        loss.backward()
        torch.nn.utils.clip_grad_norm_(params, 1.0)
        optimizer.step()

    student.eval()
    score = accuracy(student, tokenizer)
    print(f"student accuracy on the objective questions: {score:.0%}")
    assert score >= 0.9, f"student answered {score:.0%}, below the 90% bar"

    checkpoint = export(student, config, tokenizer)
    assert checkpoint.is_file() and checkpoint.stat().st_size > 0
    from safetensors import safe_open

    with safe_open(str(checkpoint), framework="pt") as handle:
        keys = list(handle.keys())
    assert any(key.endswith(".U_packed") for key in keys)
    assert any(key.endswith(".U_R_packed") for key in keys)


def main() -> int:
    tests = [value for name, value in sorted(globals().items()) if name.startswith("test_")]
    failures = 0
    for test in tests:
        try:
            if test.__code__.co_argcount:
                with tempfile.TemporaryDirectory() as directory:
                    test(Path(directory))
            else:
                test()
            print(f"PASS {test.__name__}")
        except Exception as error:  # noqa: BLE001 - a runner, not library code
            failures += 1
            print(f"FAIL {test.__name__}: {error}")
            import traceback
            traceback.print_exc()
    print(f"\n{len(tests) - failures}/{len(tests)} passed")
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
