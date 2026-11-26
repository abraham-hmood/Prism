"""
LittleBit and LittleBit-2, as Prism stores them.

This module is the reference implementation of the representation that
`app/src/main/cpp/llama.cpp/src/llama-littlebit.cpp` encodes and that
`PrismQuantizer.importLittleBit` reads back:

    W_hat = diag(h) . (S_U diag(l)) . S_V^T . diag(g)

with a second, residual path fitted to `W - W_hat_0`. S_U and S_V are sign
matrices; only their bits are stored. The two paths together are the paper's
"residual binary factorisation" (LittleBit-2, Eq. 26).

The checkpoint Prism imports is the reference SamsungLabs/LittleBit format:

    <module>.U_packed      int32 [d_out, ceil(r/32)]   bit = 1 when sign < 0
    <module>.V_packed      int32 [r,     ceil(d_in/32)]
    <module>.u1            float32 [d_out]             h
    <module>.u2            float32 [r]                 l_u
    <module>.v1            float32 [r]                 l_v
    <module>.v2            float32 [d_in]              g

and the residual path repeats every tensor with an `_R` suffix. Prism combines
`u2 * v1` into `l`, which is why both are written rather than one.

Bit packing is the part that has to match exactly: word `j // 32`, bit
`j % 32`, set when the sign is negative. Packing the other way round produces a
model that loads, runs and answers nonsense, because every sign is inverted.
"""

from __future__ import annotations

import json
import math
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Sequence

import torch
import torch.nn as nn
import torch.nn.functional as F


# ── ranking ──────────────────────────────────────────────────────────────────


def rank_for(d_in: int, d_out: int, bpw: float, factor: float = 1.0) -> int:
    """The paper's latent rank for a [d_out x d_in] weight.

    Identical to `llama_littlebit_rank`: truncated to a multiple of 8, at least
    8, at most min(d_in, d_out), and 4x for K/V on grouped-query models
    (LittleBit, Appendix A.2.3).
    """
    a, b = float(d_in), float(d_out)
    raw = (bpw * a * b - 32.0 * (a + b)) / (2.0 * (a + b + 16.0)) * factor
    ri = int(max(0.0, raw) // 8 * 8)
    ri = max(ri, 8)
    ri = min(ri, (min(d_in, d_out) // 8) * 8)
    return max(ri, 8)


# ── SmoothSign ───────────────────────────────────────────────────────────────


class SmoothSign(torch.autograd.Function):
    """sign(x) forward, tanh(beta*x) derivative.

    The papers' SmoothSign: the forward pass is a hard sign, so training sees
    exactly the quantised model, while the backward pass uses the derivative of
    a smooth surrogate. Without it the sign is piecewise constant and no
    gradient reaches the latent factors at all.

    The argument is divided by the tensor's own mean magnitude. SVD initialises
    the factors at sqrt(singular value), which is in the tens for a real layer;
    a raw tanh(4x) is saturated there and its derivative is exactly zero in
    float32, so the latents would never move -- the scales and everything else
    would train around fixed signs. Normalising makes beta mean "how sharp the
    transition is relative to this tensor", which is the quantity the paper
    anneals, and keeps the surrogate active from the first step.
    """

    @staticmethod
    def forward(ctx, x: torch.Tensor, beta: float) -> torch.Tensor:  # type: ignore[override]
        scale = x.detach().abs().mean().clamp_min(1e-6)
        ctx.save_for_backward(x, scale)
        ctx.beta = float(beta)
        return torch.sign(x)

    @staticmethod
    def backward(ctx, grad: torch.Tensor):  # type: ignore[override]
        x, scale = ctx.saved_tensors
        t = torch.tanh(ctx.beta * x / scale)
        return grad * (ctx.beta / scale * (1.0 - t * t)), None


def smooth_sign(x: torch.Tensor, beta: float = 4.0) -> torch.Tensor:
    return SmoothSign.apply(x, beta)


# ── initialisation ───────────────────────────────────────────────────────────


def _dominant_factors(matrix: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor]:
    """Rank-one fit of a non-negative matrix, as sqrt(s)*|u| and sqrt(s)*|v|.

    `rank_one` in the native encoder is a power iteration for the same pair of
    vectors; using the exact SVD here removes the iteration count from the
    result, which matters because a checkpoint made by this trainer and one made
    by the encoder must agree on the same weight.
    """
    m = matrix.to(torch.float64)
    u, s, vh = torch.linalg.svd(m, full_matrices=False)
    scale = s[0].clamp_min(0.0).sqrt()
    return (u[:, 0].abs() * scale).float(), (vh[0, :].abs() * scale).float()


def _polar(matrix: torch.Tensor) -> torch.Tensor:
    """The orthogonal polar factor U V^T of a matrix."""
    u, _, vh = torch.linalg.svd(matrix.to(torch.float64), full_matrices=False)
    return (u @ vh).float()


def joint_itq(
    ut: torch.Tensor, vt: torch.Tensor, iterations: int, seed: int = 42
) -> tuple[torch.Tensor, torch.Tensor]:
    """LittleBit-2, Algorithm 1: Joint-ITQ rotation of [U; V].

    `ut` is r x d_out and `vt` is r x d_in, both as rows. A random orthogonal
    rotation is refined by alternating binarisation and polar re-alignment, so
    the shared latent space rotates to where the signs carry the most
    information. It is applied to the concatenated factors, which is what makes
    it *joint* -- rotating U alone would leave V in the old basis.
    """
    r = ut.shape[0]
    if iterations <= 0 or r == 0:
        return ut, vt

    zt = torch.cat([ut, vt], dim=1).to(torch.float64)  # r x n, factors as rows
    gen = torch.Generator().manual_seed(seed)
    rot = torch.linalg.qr(torch.randn(r, r, generator=gen, dtype=torch.float64)).Q

    for _ in range(int(iterations)):
        # (Z R)^T is R^T Z^T: r x n. Binarising it gives B^T, and the polar
        # factor of B^T Z re-aligns the rotation with the signs actually taken.
        b_t = torch.sign(rot.T @ zt)       # r x n
        m = b_t @ zt.T                     # r x r, B^T Z
        rot = _polar(m).T.to(torch.float64)

    aligned = rot.T @ zt                   # r x n, aligned factors as rows
    return aligned[:, : ut.shape[1]].float(), aligned[:, ut.shape[1] :].float()


@dataclass
class PathInit:
    u: torch.Tensor          # d_out x r, continuous latent (rows are outputs)
    v: torch.Tensor          # d_in x r, continuous latent
    h: torch.Tensor          # d_out
    lu: torch.Tensor         # r
    lv: torch.Tensor         # r
    g: torch.Tensor          # d_in


@dataclass
class LittleBitInit:
    paths: list[PathInit]
    rank: int
    relative_error: float


def _path_from_factors(
    u_rows: torch.Tensor, v_rows: torch.Tensor
) -> PathInit:
    """Dual-SVID step 2: extract the four scale vectors from |U| and |V|.

    |U| is fitted as h * l_u^T and |V| as l_v * g^T, then l = l_u * l_v. The
    native encoder does exactly this, including the f16 rounding of the scales
    before it measures its own reconstruction error.
    """
    h, lu = _dominant_factors(u_rows.abs().T.contiguous())
    lv, g = _dominant_factors(v_rows.abs())
    return PathInit(u=u_rows.T.contiguous(), v=v_rows.T.contiguous(), h=h, lu=lu, lv=lv, g=g)


def materialize(
    u: torch.Tensor,
    v: torch.Tensor,
    h: torch.Tensor,
    lu: torch.Tensor,
    lv: torch.Tensor,
    g: torch.Tensor,
    beta: float = 0.0,
    differentiable: bool = True,
) -> torch.Tensor:
    """W_hat for one path, shape [d_out, d_in].

    With `differentiable` the signs go through SmoothSign so the latents get
    gradients; otherwise they are hard signs, which is what the exporter writes
    and what the file will contain.
    """
    # The signs are stored as int8 when they are not trained (`--scales-only`):
    # 2.6G of them cost 10.4 GB as float32 and 2.6 GB as int8, which is the
    # difference between fitting beside a 6.2 GB teacher and swapping. The cast
    # is per call and costs a few ms against the matmul below.
    if u.dtype != torch.float32:
        u = u.float()
    if v.dtype != torch.float32:
        v = v.float()
    su = smooth_sign(u, beta) if differentiable else torch.sign(u)
    sv = smooth_sign(v, beta) if differentiable else torch.sign(v)
    l = lu * lv
    w = (su * l.unsqueeze(0)) @ sv.T
    return w * h.unsqueeze(1) * g.unsqueeze(0)


def dual_svid(
    weight: torch.Tensor, rank: int, itq_iterations: int = 0, seed: int = 42
) -> LittleBitInit:
    """The papers' initialisation of both residual paths.

    Path 0 is a truncated SVD of W, split as U S^1/2 and V S^1/2, binarised and
    rescaled by the rank-1 fits of |U| and |V|. Path 1 repeats that on
    `W - W_hat_0`. LittleBit-2 inserts Joint-ITQ between the split and the
    binarisation.
    """
    w = weight.detach().float().to(torch.float64)
    d_out, d_in = w.shape
    r = min(int(rank), min(d_in, d_out))
    u, s, vh = torch.linalg.svd(w, full_matrices=False)
    sqrt_s = s[:r].clamp_min(0.0).sqrt()
    u_rows = (u[:, :r] * sqrt_s).T.contiguous().float()   # r x d_out
    v_rows = (vh[:r, :] * sqrt_s[:, None]).contiguous().float()  # r x d_in

    if itq_iterations > 0:
        u_rows, v_rows = joint_itq(u_rows, v_rows, itq_iterations, seed=seed)

    path0 = _path_from_factors(u_rows, v_rows)
    w0 = materialize(path0.u, path0.v, path0.h, path0.lu, path0.lv, path0.g,
                     differentiable=False)
    residual = (w.float() - w0).to(torch.float64)

    u2, s2, vh2 = torch.linalg.svd(residual, full_matrices=False)
    sqrt_s2 = s2[:r].clamp_min(0.0).sqrt()
    u2_rows = (u2[:, :r] * sqrt_s2).T.contiguous().float()
    v2_rows = (vh2[:r, :] * sqrt_s2[:, None]).contiguous().float()
    if itq_iterations > 0:
        u2_rows, v2_rows = joint_itq(u2_rows, v2_rows, itq_iterations, seed=seed + 1)

    path1 = _path_from_factors(u2_rows, v2_rows)
    approx = w0 + materialize(path1.u, path1.v, path1.h, path1.lu, path1.lv, path1.g,
                              differentiable=False)
    error = float(torch.linalg.norm(approx.double() - w) / torch.linalg.norm(w).clamp_min(1e-12))
    return LittleBitInit(paths=[path0, path1], rank=r, relative_error=error)


# ── the layer students are trained through ───────────────────────────────────


class LittleBitPath(nn.Module):
    """One residual path, with every tensor the checkpoint stores as a parameter."""

    def __init__(self, init: PathInit, signs_int8: bool = False):
        super().__init__()
        if signs_int8:
            # Only the sign of a latent matters in the forward pass, so an untrained
            # sign matrix is exactly representable as int8. `export` packs by sign
            # and `materialize` casts, so nothing downstream sees the difference.
            self.u = nn.Parameter(init.u.sign().to(torch.int8), requires_grad=False)
            self.v = nn.Parameter(init.v.sign().to(torch.int8), requires_grad=False)
        else:
            self.u = nn.Parameter(init.u.clone())
            self.v = nn.Parameter(init.v.clone())
        self.h = nn.Parameter(init.h.clone())
        self.lu = nn.Parameter(init.lu.clone())
        self.lv = nn.Parameter(init.lv.clone())
        self.g = nn.Parameter(init.g.clone())

    def weight(self, beta: float = 4.0) -> torch.Tensor:
        return materialize(self.u, self.v, self.h, self.lu, self.lv, self.g,
                           beta=beta, differentiable=True)

    @torch.no_grad()
    def hard_weight(self) -> torch.Tensor:
        return materialize(self.u, self.v, self.h, self.lu, self.lv, self.g,
                           differentiable=False)

    def export(self, prefix: str, suffix: str = "") -> dict[str, torch.Tensor]:
        """The six tensors the importer reads, in the reference layout."""
        u_sign = torch.sign(self.u.detach())          # d_out x r
        v_sign = torch.sign(self.v.detach())          # d_in x r
        return {
            f"{prefix}.U{suffix}_packed": pack_signs(u_sign),  # d_out x ceil(r/32)
            f"{prefix}.V{suffix}_packed": pack_signs(v_sign.T.contiguous()),  # r x ceil(d_in/32)
            f"{prefix}.u1{suffix}": self.h.detach().float().cpu().contiguous(),
            f"{prefix}.u2{suffix}": self.lu.detach().float().cpu().contiguous(),
            f"{prefix}.v1{suffix}": self.lv.detach().float().cpu().contiguous(),
            f"{prefix}.v2{suffix}": self.g.detach().float().cpu().contiguous(),
        }


class LittleBitLinear(nn.Module):
    """A linear layer whose every path is a residual binary factorisation.

    `d_in`/`d_out` and the bias are kept from the parent, so replacing a dense
    `nn.Linear` with this one changes only the weight representation.
    """

    def __init__(self, weight: torch.Tensor, rank: int, itq_iterations: int = 0,
                 bias: torch.Tensor | None = None, seed: int = 42,
                 signs_int8: bool = False):
        super().__init__()
        self.d_out, self.d_in = int(weight.shape[0]), int(weight.shape[1])
        init = dual_svid(weight, rank, itq_iterations, seed=seed)
        self.rank = init.rank
        self.initial_error = init.relative_error
        self.paths = nn.ModuleList([LittleBitPath(p, signs_int8=signs_int8) for p in init.paths])
        if bias is None:
            self.bias = None
        else:
            self.bias = nn.Parameter(bias.detach().clone().float())

    @classmethod
    def from_paths(cls, d_in: int, d_out: int, paths: list, bias: torch.Tensor | None = None,
                   rank: int = 0, initial_error: float = 0.0):
        """Rebuilds a layer from factors that were already computed.

        The factorisation is the expensive half of a run (~3 minutes per wide
        projection), so a finished one is cached and replayed through here
        instead of being recomputed after a crash. Nothing is decomposed and no
        seed is involved: the stored factors are the layer.
        """
        layer = cls.__new__(cls)
        nn.Module.__init__(layer)
        layer.d_out, layer.d_in = int(d_out), int(d_in)
        layer.rank = int(rank)
        layer.initial_error = float(initial_error)
        layer.paths = nn.ModuleList(paths)
        layer.bias = None if bias is None else nn.Parameter(bias.detach().clone().float())
        return layer

    def weight(self, beta: float = 4.0) -> torch.Tensor:
        out = self.paths[0].weight(beta)
        for path in self.paths[1:]:
            out = out + path.weight(beta)
        return out

    @torch.no_grad()
    def hard_weight(self) -> torch.Tensor:
        out = self.paths[0].hard_weight()
        for path in self.paths[1:]:
            out = out + path.hard_weight()
        return out

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        return F.linear(x, self.weight(), self.bias)

    @torch.no_grad()
    def export(self, prefix: str) -> dict[str, torch.Tensor]:
        tensors: dict[str, torch.Tensor] = {}
        for index, path in enumerate(self.paths):
            tensors.update(path.export(prefix, "" if index == 0 else "_R"))
        return tensors


# ── packing ──────────────────────────────────────────────────────────────────


def pack_signs(signs: torch.Tensor) -> torch.Tensor:
    """Packs a sign matrix into int32 words in Prism's bit order.

    bit (row, col) is set when the value is negative. Words are little-endian
    within the row: column j lives in word j // 32 at bit j % 32. This is
    `pack_rows` in the native encoder and `ggml_cpu_lb_rows` reads it back the
    same way.
    """
    if signs.dim() != 2:
        raise ValueError("pack_signs expects a 2-D [rows x cols] matrix")
    rows, cols = signs.shape
    words = (cols + 31) // 32
    out = torch.zeros((rows, words), dtype=torch.int32)
    negative = (signs.detach().cpu() < 0).to(torch.int64)
    for bit in range(cols):
        word = bit // 32
        shift = bit % 32
        out[:, word] |= (negative[:, bit] << shift).to(torch.int32)
    return out.contiguous()


def unpack_signs(packed: torch.Tensor, cols: int) -> torch.Tensor:
    """The inverse of [pack_signs]: +1 / -1 as float32."""
    rows = packed.shape[0]
    out = torch.ones((rows, cols), dtype=torch.float32)
    for bit in range(cols):
        word = bit // 32
        shift = bit % 32
        out[:, bit] = torch.where(((packed[:, word] >> shift) & 1) != 0, -1.0, 1.0)
    return out


# ── checkpoint metadata ──────────────────────────────────────────────────────


def write_metadata(path: str | Path, **fields) -> None:
    """A sidecar the trainer and Prism's UI can both read without the weights."""
    Path(path).write_text(json.dumps(fields, indent=2, sort_keys=True), encoding="utf-8")


def describe(paths: Iterable[LittleBitLinear]) -> dict:
    layers = list(paths)
    if not layers:
        return {"layers": 0}
    return {
        "layers": len(layers),
        "rank_min": min(layer.rank for layer in layers),
        "rank_max": max(layer.rank for layer in layers),
        "initial_relative_error_mean": sum(layer.initial_error for layer in layers) / len(layers),
    }
