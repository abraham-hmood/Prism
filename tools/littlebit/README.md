# LittleBit / LittleBit-2 training

This directory is the training half of Prism's LittleBit support. The quantiser in
`core/src/main/kotlin/com/prism/launcher/quant/PrismQuantizer.kt` performs the papers'
*initialisation* -- Dual-SVID, or Dual-SVID plus Joint-ITQ -- and writes a GGUF that runs. What it
cannot do on its own is the step that makes a sub-1-bit model worth using: quantisation-aware
training with distillation from the full-precision parent.

`train.py` does that step, in PyTorch, and writes the reference checkpoint Prism's importer reads.

## What is implemented

- **Both residual paths.** Each factored projection is
  `diag(h) · (S_U diag(l)) · S_Vᵀ · diag(g)` on sign bits, plus a second path fitted to the residual.
  The layout, bit order and scale names match `llama_littlebit_encode` and
  `llama_littlebit_import` exactly.
- **Dual-SVID and Joint-ITQ.** The same rank formula as the native encoder, including the 4× rank
  for K/V on grouped-query models and the 8-weight truncation.
- **SmoothSign.** Hard signs forward, `tanh(βx)` derivative backward, so gradients reach the
  latents.
- **Distillation.** KL between the student's and parent's temperature-scaled logits, plus 10× the
  MSE between every pair of hidden states -- the papers' objective.
- **AdamW, cosine schedule, 2% linear warm-up**, gradient clipping.
- **Every dataset type Prism imports.** Text, Markdown, subtitles, JSON/JSONL, CSV/TSV, parquet;
  audio and speech via sidecar transcripts; video via sidecar captions; images via sidecar captions
  or a folder label.
- **Distillation without a dataset.** `--distill` generates the corpus from the parent itself.
- **Objective-truth evaluation** (`evaluate_truth` in `train.py`) and an end-to-end test that
  requires 90% exact answers on a memorised fact set.
- **Any transformer family, not just Llama.** Blocks are found by shape and position
  (`layers.N.`, `h.N.`, `blocks.N.`, `decoder.layers.N.`) rather than by a list of module names,
  so an architecture whose projections are called something else still trains. What is factored is
  every 2-D projection inside a numbered block whose input width is a multiple of 256 -- the width
  `GGML_TYPE_LB` tiles -- and never an embedding, an output head or an expert router.

## Published checkpoints are directories, not files

The checkpoints on Hugging Face are sharded. `Haverbex/Qwen3.8-27B-LittleBit-0.1bit` holds 229
files named `model-00000.safetensors` … `model-00152.safetensors`, with
`model.safetensors.index.json` mapping 4,640 tensors across them: only 192 of those tensors are
LittleBit factors (64 layers × 3 MLP projections × 2 paths × 6 tensors), and everything else --
norms, embeddings, the LM head, the vision tower -- stays at full precision in the same file.

Importing one of these therefore means importing every shard the index names. Prism's checkpoint
import reads the folder and the index (`LittleBitCheckpoint.kt`), reports `n of m shards` while a
download is unfinished, and refuses to apply a partial repo: a single shard would leave every other
projection at the parent's precision while looking like a finished LittleBit model. The metadata
the repo carries (`littlebit_*.json`: `scope`, `eff_bit`, `use_itq`, `itq_n_iter`,
`provenance.model_id`) is shown with the import rather than used as instructions, because the
factors in the shards are the truth.

The importer also ignores the wrapper in a checkpoint's tensor names. A bare export is
`model.layers.N.…`; a multimodal one is `model.language_model.layers.N.…` or
`model.language_model.model.layers.N.…`. It keys on the layer ordinal and the module path, so all
three work, and a checkpoint whose scope is narrower than a whole block (`decoder_mlp`, as the
published Qwen3.8 files record) leaves the attention projections at the base model's precision
instead of failing.

## What is deliberately honest

- The teacher must be a **Hugging Face model directory** (`config.json` plus safetensors shards).
  A quantised GGUF has lost the logits and hidden states that distillation transfers, so it cannot
  teach. Prism passes the active model's own folder, so the two never diverge; the base GGUF is
  still what the finished checkpoint is grafted onto.
- The paper trains on about a billion tokens with data-centre GPUs. This trainer is the same
  algorithm at a size a PC can run; `--steps`, `--seq` and `--max-hours` are the budget. A 90%
  score on a small memorisation set proves the pipeline learns from the teacher, not that a 0.3-bit
  model is truthful about the world.
- Media without a transcript or caption contributes no text. The dataset report says how many files
  were skipped for that reason.
- LittleBit weights run where the loader registers their factors. Two loaders do:
  `llama_littlebit_attach` for llama.cpp (text, and multimodal bases whose vision/audio towers live
  in the same graph) and `ggml_lb_attach` in stable-diffusion.cpp's `ModelLoader` for image and
  video checkpoints, which reads each stub's factors while it converts that tensor and expands them
  into the model's declared dtype. The generic encoder (`generic_littlebit` in gguf_bridge.cpp)
  writes those files weight by weight, because llama.cpp's quantiser needs a `llama_model` it cannot
  build for a diffusion graph.
- Whisper and ONNX are not covered by either. Prism's whisper runtime reads the legacy whisper
  container (not GGUF, and it has no factor tensors), and a whisper model in Prism is downloaded
  already converted rather than produced here; the ONNX runtime has no ggml at all, so there is no
  kernel to register a factor set with. Their datasets still train a LittleBit *text* model.

## Running it

```bash
python tools/littlebit/train.py \
  --parent /models/Qwen2.5-Coder-3B \
  --out /models/littlebit-out \
  --dataset /data/my-corpus \
  --bpw 0.3 --itq 50 --steps 2000 --device cpu
```

Distillation with no dataset:

```bash
python tools/littlebit/train.py \
  --parent /models/Qwen2.5-Coder-3B \
  --out /models/littlebit-out \
  --distill --steps 2000
```

The output is `littlebit.safetensors`, in the layout
`project/littlebit` produced by the SamsungLabs reference training. In Prism:

1. Settings → Intelligence & Messaging → import the **base GGUF** (Text AI).
2. Import the checkpoint through the same Text AI picker, or use Models → Quantisation →
   LittleBit checkpoints. Choose the base model when asked.

The GGUF that results runs on Prism's CPU LittleBit kernels.

## Tests

```bash
python -m pytest tools/littlebit/test_littlebit.py -q
# or:
python tools/littlebit/test_littlebit.py
```

The end-to-end test builds a tiny Llama parent, teaches it twenty objective facts, distils it into
a LittleBit student, and requires the student to answer at least 90% of the same questions
exactly. It also checks the checkpoint names, shapes and bit order against what Prism's importer
expects.

## Prism UI

Models → Quantisation, with a LittleBit or LittleBit-2 level selected:

- **Train after quantising (QAT + distillation)** starts the trainer after the quantised GGUF is
  written.
- **Distill from the active model (no dataset)** appears with it. Ticking it disables the dataset
  button, because the two are alternative sources of training text.
- **Import text / parquet / audio / speech / video / image dataset…** copies a multi-file selection
  into Prism's dataset folder.
- **Distillation** needs no separate picker: it trains against the active model, the one being
  quantised. Prism finds that model's full-precision folder (`config.json` and the shards) beside
  the GGUF, in the folders above it, or under Prism's Models folder, and the training panel shows
  the folder it picked; a quantised file can no longer teach.

On the desktop build the trainer runs, its log appears under the button, and the finished
checkpoint is grafted onto the base GGUF automatically. On Android the same controls write the job
(and its exact command) to the model's folder; the phone does the quantising and importing, and the
training runs on a PC, where PyTorch exists. `LittleBitTraining.isAvailable()` reports which of the
two will happen before a run starts.
