#pragma once

// LLAMA_API on the encoder entry points below, because gguf_bridge calls them from its own translation unit. On
// Windows that links against llama.dll, which only exports what it marks; Android exports everything by default,
// which is why the missing export only ever showed up in a desktop build.
#include "llama.h"

struct llama_model;
struct llama_model_loader;

// LittleBit / LittleBit-2 weights (GGML_TYPE_LB): reads each stub's factors from the loader's lb_weights, converts the
// scales to f32 and registers the layer with ggml (ggml_lb_register), which is what the CPU matmul reads. Throws when
// a stub has no factors or does not live in host memory.
void llama_littlebit_attach(llama_model_loader & ml, llama_model & model);
void llama_littlebit_detach(const llama_model * model);

#include <cstdint>
#include <vector>

// ── Encoding (llama-quant) ──────────────────────────────────────────────────────────────────────────────────────────

// The latent rank for a [d_out x d_in] weight at `bpw` bits per weight with the residual path (LittleBit-2, Eq. 26:
// r = (B*N - 32(d_in+d_out)) / (2(d_in+d_out+16))), times `factor` (4 for K/V of grouped-query models, LittleBit A.2.3),
// truncated to a multiple of 8 as the reference implementation does, at least 8 and at most min(d_in, d_out).
LLAMA_API int llama_littlebit_rank(int64_t d_in, int64_t d_out, double bpw, double factor);

// The factors of one weight W (row-major d_out x d_in), initialised as the papers specify: Dual-SVID (truncated
// randomized SVD, U = U_r S^1/2, V = V_r S^1/2, signs, rank-1 scale extraction) for the primary path, then the same on
// the residual W - W_pri. itq_iters > 0 is LittleBit-2: Joint-ITQ rotation of [U; V] before binarisation.
// out[0..4] = path 0 v, u, g, l, h; out[5..9] = path 1 (v/u packed uint32 words, g/l/h f16). Returns the relative
// Frobenius error ||W - W_hat|| / ||W||.
LLAMA_API double llama_littlebit_encode(const float * w, int64_t d_in, int64_t d_out, int rank, int itq_iters, int nthread,
                              std::vector<uint8_t> out[10]);

// Process-wide encoder settings (set by the app before llama_model_quantize).
void llama_littlebit_set_params(double bpw, int itq_iters, double kv_factor);
LLAMA_API void llama_littlebit_get_params(double * bpw, int * itq_iters, double * kv_factor);
