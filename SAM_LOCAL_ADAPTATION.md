# Local adaptation in Sam

Open **Prism Settings → Intelligence & Messaging → Sam → Brain on top**. The default is **None**. Switching back to None selects the original GGUF. It keeps the private checkpoints available for later use. Cloud and Ollama calls do not use these adapters.

## What Sam stores

Each adapter has a separate checkpoint for each local model path, size and modification time. Replacing or moving the source starts a different checkpoint. Sam stores the prompts, answers, ratings, numerical factors and weight changes in the app data directory under `sam-brain`. The data includes readable personal information.

A supported model can use up to one extra GGUF copy per adapter. Qwen2.5-1.5B-Instruct Q4_K_M needs about 1.12 GB per copy. The first save can take much longer than a normal reply. Keep the original model available because edits rebuild affected rows from it.

Tap a completed Sam reply to show the voting buttons. A vote changes that memory's contribution. A negative vote also excludes the example from retrieval. **Memories** lets you review, edit and delete saved pairs. Deletion removes that pair's contribution and restores affected rows from the original plus any remaining contributions. Removing the last pair discards the private model copy. Chat history, summaries and other saved answers can still contain the same information.

## Inference

The native bridge reads the embedding and final normalized hidden vectors through llama.cpp's evaluation callback. The top adapter modifies the final hidden vector before the output projection. Sandwich mode also applies the same factors to the input embedding. Input and output spike traces are separate. The adapter uses sequential decoding so rejected speculative branches cannot change its state.

* **Spiking neural network** uses leaky membrane potentials, pre- and postsynaptic traces, signed eligibility, and a reward-controlled threshold. Rates and prediction errors are tracked over a window of eight states.
* **LoRA** uses additive low-rank key/value products derived from the model's activations. This is an online adaptation of the low-rank idea. It needs no separately trained adapter or gradient optimizer.
* **Same parameter count** uses the full embedding width and a sparse parameter space sized from llama.cpp's model count. Unfilled rank slots are zero. Only populated columns and residual gates participate in computation. The size of the sparse space does not imply that all weights are learned or materialized.
* **Consolidation** uses 70% transformer signal and 30% adapter stability. The target defaults to 70% and moves in five-point steps. A lock also requires eligibility, at least 70% transformer signal and at least 70% stability. Locked factors take priority when slots are limited. Explicit corrections can still change them.

Prism uses mean sampled-token probability as a confidence estimate until the user votes. This does not establish factual correctness. Consolidation controls retention priority. It does not block every low-confidence reply from appearing in chat.

## Model updates

On models with a compatible F32 output normalization tensor, Sam applies bounded changes to that tensor on the private GGUF. If the copy cannot be created, the normalization changes can run in memory. Separate F32 and Q6_K output heads support a further closed-form update for short, confident question/answer pairs and explicit corrections. This update replays up to 32 answer tokens in a fresh context, solves a regularized linear system, then requantizes only the affected rows. A neutral greeting and two unrelated questions constrain the update to reduce interference. Tied embedding tables are left alone. Longer answers still use the checkpoint and retrieval.

The adapter, retrieval and weight changes can each affect the result. To test a weight change independently, open the private GGUF in a fresh context with retrieval and both adapters disabled. Repeat the learned question, try a paraphrase, and ask unrelated questions. Exact recall alone does not establish generalization.

## Background

* [Reward-modulated spike-timing-dependent plasticity](https://pubmed.ncbi.nlm.nih.gov/17444757/)
* [Low-Rank Adaptation of Large Language Models](https://arxiv.org/abs/2106.09685)
* [Linear Transformers Are Secretly Fast Weight Programmers](https://arxiv.org/abs/2102.11174)
* [Locating and Editing Factual Associations in GPT](https://arxiv.org/abs/2202.05262)

The Prism implementation uses its own update rules. The papers do not validate this implementation or establish an accuracy guarantee.
