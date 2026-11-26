#include "llama-littlebit.h"

// LLAMA_API, because three of these are called from gguf_bridge's own translation unit -- which on Windows
// links against llama.dll rather than compiling these sources, and a DLL only exports what it marks. Android
// exports everything by default, which is why the missing export only ever showed up on a desktop build.
#include "llama.h"

#include "llama-impl.h"
#include "llama-model.h"
#include "llama-model-loader.h"

#include "ggml-backend.h"

#include <cstdio>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <unordered_map>
#include <vector>

namespace {

struct lb_owned {
    std::vector<std::unique_ptr<std::vector<uint8_t>>> words;
    std::vector<std::unique_ptr<std::vector<float>>> scales;
    std::vector<const void *> stubs;
};

std::mutex lb_mutex;
std::unordered_map<const llama_model *, lb_owned> lb_models;

const llama_model_loader::llama_tensor_weight * lb_find(llama_model_loader & ml, const std::string & name) {
    auto it = ml.lb_weights.find(name);
    return it == ml.lb_weights.end() ? nullptr : &it->second;
}

std::vector<uint8_t> lb_read(llama_model_loader & ml, const llama_model_loader::llama_tensor_weight & w) {
    std::vector<uint8_t> buf(ggml_nbytes(w.tensor));
    const auto & file = ml.files.at(w.idx);
    file->seek(w.offs, SEEK_SET);
    file->read_raw(buf.data(), buf.size());
    return buf;
}

std::vector<float> lb_floats(llama_model_loader & ml, const llama_model_loader::llama_tensor_weight & w, int64_t n, const std::string & name) {
    if (ggml_nelements(w.tensor) != n) {
        throw std::runtime_error(format("LittleBit factor %s has %lld values, expected %lld", name.c_str(),
            (long long) ggml_nelements(w.tensor), (long long) n));
    }
    const auto raw = lb_read(ml, w);
    std::vector<float> out((size_t) n);
    switch (w.tensor->type) {
        case GGML_TYPE_F32:  memcpy(out.data(), raw.data(), n * sizeof(float)); break;
        case GGML_TYPE_F16:  ggml_fp16_to_fp32_row((const ggml_fp16_t *) raw.data(), out.data(), n); break;
        case GGML_TYPE_BF16: ggml_bf16_to_fp32_row((const ggml_bf16_t *) raw.data(), out.data(), n); break;
        default: throw std::runtime_error(format("LittleBit scale %s has unsupported type %s", name.c_str(), ggml_type_name(w.tensor->type)));
    }
    return out;
}

} // namespace

void llama_littlebit_attach(llama_model_loader & ml, llama_model & model) {
    lb_owned own;
    int64_t layers = 0, sign_bytes = 0;
    for (auto & [name, t] : model.tensors_by_name) {
        if (t->type != GGML_TYPE_LB) continue;
        if (t->data == nullptr || t->buffer == nullptr || !ggml_backend_buffer_is_host(t->buffer)) {
            throw std::runtime_error(format("LittleBit layer %s must be in CPU memory (LittleBit runs on the CPU)", name.c_str()));
        }
        if (t->ne[2] != 1 || t->ne[3] != 1) {
            throw std::runtime_error(format("LittleBit layer %s is not a 2-D weight", name.c_str()));
        }
        ggml_lb_layer L {};
        std::vector<std::vector<uint8_t>> words;   // released after registering: the registry keeps a chunk-major copy
        words.reserve(4);
        L.d_in  = t->ne[0];
        L.d_out = t->ne[1];
        for (int p = 0; p < 2; ++p) {
            const std::string base = name + ".lb" + std::to_string(p) + ".";
            const auto * wv = lb_find(ml, base + "v");
            if (!wv) {
                if (p == 0) throw std::runtime_error(format("LittleBit layer %s has no factors (%sv)", name.c_str(), base.c_str()));
                break;
            }
            const auto * wu = lb_find(ml, base + "u");
            const auto * wg = lb_find(ml, base + "g");
            const auto * wl = lb_find(ml, base + "l");
            const auto * wh = lb_find(ml, base + "h");
            if (!wu || !wg || !wl || !wh) throw std::runtime_error(format("LittleBit layer %s path %d is incomplete", name.c_str(), p));
            ggml_lb_path & P = L.p[p];
            P.wv = (int32_t) wv->tensor->ne[0];
            P.r  = (int32_t) wv->tensor->ne[1];
            P.wu = (int32_t) wu->tensor->ne[0];
            if (P.wv != (L.d_in + 31) / 32 || P.wu != (P.r + 31) / 32 || wu->tensor->ne[1] != L.d_out ||
                ggml_type_size(wv->tensor->type) != 4 || ggml_type_size(wu->tensor->type) != 4) {
                throw std::runtime_error(format("LittleBit layer %s path %d: factor shapes do not match [%lld x %lld], rank %d",
                    name.c_str(), p, (long long) L.d_out, (long long) L.d_in, P.r));
            }
            words.push_back(lb_read(ml, *wv));
            P.v = (const uint32_t *) words.back().data();
            words.push_back(lb_read(ml, *wu));
            P.u = (const uint32_t *) words.back().data();
            sign_bytes += (int64_t) (ggml_nbytes(wv->tensor) + ggml_nbytes(wu->tensor));
            own.scales.push_back(std::make_unique<std::vector<float>>(lb_floats(ml, *wg, L.d_in, base + "g")));
            P.g = own.scales.back()->data();
            own.scales.push_back(std::make_unique<std::vector<float>>(lb_floats(ml, *wl, P.r, base + "l")));
            P.l = own.scales.back()->data();
            own.scales.push_back(std::make_unique<std::vector<float>>(lb_floats(ml, *wh, L.d_out, base + "h")));
            P.h = own.scales.back()->data();
            L.npath = p + 1;
        }
        ggml_lb_register(t->data, ggml_nbytes(t), &L);
        own.stubs.push_back(t->data);
        layers++;
    }
    if (layers == 0) return;
    LLAMA_LOG_INFO("%s: %lld LittleBit layers, %.2f MiB of packed signs\n", __func__, (long long) layers, sign_bytes / 1048576.0);
    std::lock_guard<std::mutex> lock(lb_mutex);
    lb_models[&model] = std::move(own);
}

void llama_littlebit_detach(const llama_model * model) {
    std::lock_guard<std::mutex> lock(lb_mutex);
    auto it = lb_models.find(model);
    if (it == lb_models.end()) return;
    for (const void * stub : it->second.stubs) ggml_lb_unregister(stub);
    lb_models.erase(it);
}

// ════════════════════════════════════════════════════════════════════════════════════════════════════════════════
// Encoder
// ════════════════════════════════════════════════════════════════════════════════════════════════════════════════

#include "ggml-alloc.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <random>
#include <thread>

namespace {

double lb_bpw = 1.0, lb_kv_factor = 4.0;
int lb_itq = 50;

// Row-major matrix of floats.
struct mat {
    int64_t rows = 0, cols = 0;
    std::vector<float> d;
    mat() = default;
    mat(int64_t r, int64_t c) : rows(r), cols(c), d((size_t) (r * c), 0.0f) {}
    float * row(int64_t i) { return d.data() + i * cols; }
    const float * row(int64_t i) const { return d.data() + i * cols; }
};

mat transpose(const mat & a) {
    mat t(a.cols, a.rows);
    const int64_t B = 64;
    for (int64_t i0 = 0; i0 < a.rows; i0 += B)
        for (int64_t j0 = 0; j0 < a.cols; j0 += B)
            for (int64_t i = i0; i < std::min(a.rows, i0 + B); ++i)
                for (int64_t j = j0; j < std::min(a.cols, j0 + B); ++j) t.d[j * a.rows + i] = a.d[i * a.cols + j];
    return t;
}

// C = X Y^T (X: n x k, Y: m x k) on ggml's CPU backend (SIMD, multithreaded), or a threaded loop without one.
struct gemm_engine {
    ggml_backend_t backend = nullptr;
    int nthread = 1;

    explicit gemm_engine(int n) : nthread(std::max(1, n)) {
        ggml_backend_dev_t dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        if (dev) backend = ggml_backend_dev_init(dev, nullptr);
        if (backend) {
            auto set = (ggml_backend_set_n_threads_t) ggml_backend_reg_get_proc_address(ggml_backend_dev_backend_reg(dev), "ggml_backend_set_n_threads");
            if (set) set(backend, nthread);
        }
    }
    ~gemm_engine() { if (backend) ggml_backend_free(backend); }

    mat nt(const mat & x, const mat & y) {
        GGML_ASSERT(x.cols == y.cols);
        mat c(x.rows, y.rows);
        if (backend) {
            ggml_init_params ip = { ggml_tensor_overhead() * 8 + ggml_graph_overhead(), nullptr, true };
            ggml_context * ctx = ggml_init(ip);
            ggml_tensor * a = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, y.cols, y.rows);
            ggml_tensor * b = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, x.cols, x.rows);
            ggml_tensor * r = ggml_mul_mat(ctx, a, b);
            ggml_cgraph * gf = ggml_new_graph(ctx);
            ggml_build_forward_expand(gf, r);
            ggml_backend_buffer_t buf = ggml_backend_alloc_ctx_tensors(ctx, backend);
            if (buf) {
                ggml_backend_tensor_set(a, y.d.data(), 0, ggml_nbytes(a));
                ggml_backend_tensor_set(b, x.d.data(), 0, ggml_nbytes(b));
                const bool ok = ggml_backend_graph_compute(backend, gf) == GGML_STATUS_SUCCESS;
                if (ok) ggml_backend_tensor_get(r, c.d.data(), 0, ggml_nbytes(r));
                ggml_backend_buffer_free(buf);
                ggml_free(ctx);
                if (ok) return c;
            } else {
                ggml_free(ctx);
            }
        }
        std::atomic<int64_t> next{0};
        auto work = [&]() {
            for (int64_t i; (i = next.fetch_add(1)) < x.rows; ) {
                const float * xr = x.row(i);
                for (int64_t j = 0; j < y.rows; ++j) {
                    const float * yr = y.row(j);
                    float s[8] = {0};
                    int64_t k = 0;
                    for (; k + 8 <= x.cols; k += 8) for (int q = 0; q < 8; ++q) s[q] += xr[k + q] * yr[k + q];
                    float t = s[0] + s[1] + s[2] + s[3] + s[4] + s[5] + s[6] + s[7];
                    for (; k < x.cols; ++k) t += xr[k] * yr[k];
                    c.d[i * c.cols + j] = t;
                }
            }
        };
        std::vector<std::thread> th;
        for (int t = 1; t < nthread; ++t) th.emplace_back(work);
        work();
        for (auto & t : th) t.join();
        return c;
    }
};

// Symmetric eigendecomposition (Householder tridiagonalisation + implicit QL, as in JAMA), double precision.
// a: n x n symmetric (row-major); returns eigenvalues descending and eigenvectors as ROWS of vecs.
void sym_eigen(std::vector<double> a, int n, std::vector<double> & vals, std::vector<double> & vecs) {
    std::vector<double> & V = a;
    std::vector<double> d(n), e(n);
    auto Vij = [&](int i, int j) -> double & { return V[(size_t) i * n + j]; };
    for (int j = 0; j < n; j++) d[j] = Vij(n - 1, j);
    for (int i = n - 1; i > 0; i--) {
        double scale = 0.0, h = 0.0;
        for (int k = 0; k < i; k++) scale += std::fabs(d[k]);
        if (scale == 0.0) {
            e[i] = d[i - 1];
            for (int j = 0; j < i; j++) { d[j] = Vij(i - 1, j); Vij(i, j) = 0.0; Vij(j, i) = 0.0; }
        } else {
            for (int k = 0; k < i; k++) { d[k] /= scale; h += d[k] * d[k]; }
            double f = d[i - 1], g = std::sqrt(h);
            if (f > 0) g = -g;
            e[i] = scale * g; h = h - f * g; d[i - 1] = f - g;
            for (int j = 0; j < i; j++) e[j] = 0.0;
            for (int j = 0; j < i; j++) {
                f = d[j]; Vij(j, i) = f; g = e[j] + Vij(j, j) * f;
                for (int k = j + 1; k <= i - 1; k++) { g += Vij(k, j) * d[k]; e[k] += Vij(k, j) * f; }
                e[j] = g;
            }
            f = 0.0;
            for (int j = 0; j < i; j++) { e[j] /= h; f += e[j] * d[j]; }
            double hh = f / (h + h);
            for (int j = 0; j < i; j++) e[j] -= hh * d[j];
            for (int j = 0; j < i; j++) {
                f = d[j]; g = e[j];
                for (int k = j; k <= i - 1; k++) Vij(k, j) -= (f * e[k] + g * d[k]);
                d[j] = Vij(i - 1, j); Vij(i, j) = 0.0;
            }
        }
        d[i] = h;
    }
    for (int i = 0; i < n - 1; i++) {
        Vij(n - 1, i) = Vij(i, i); Vij(i, i) = 1.0;
        double h = d[i + 1];
        if (h != 0.0) {
            for (int k = 0; k <= i; k++) d[k] = Vij(k, i + 1) / h;
            for (int j = 0; j <= i; j++) {
                double g = 0.0;
                for (int k = 0; k <= i; k++) g += Vij(k, i + 1) * Vij(k, j);
                for (int k = 0; k <= i; k++) Vij(k, j) -= g * d[k];
            }
        }
        for (int k = 0; k <= i; k++) Vij(k, i + 1) = 0.0;
    }
    for (int j = 0; j < n; j++) { d[j] = Vij(n - 1, j); Vij(n - 1, j) = 0.0; }
    Vij(n - 1, n - 1) = 1.0;
    e[0] = 0.0;
    // tql2
    for (int i = 1; i < n; i++) e[i - 1] = e[i];
    e[n - 1] = 0.0;
    double f = 0.0, tst1 = 0.0, eps = std::pow(2.0, -52.0);
    for (int l = 0; l < n; l++) {
        tst1 = std::max(tst1, std::fabs(d[l]) + std::fabs(e[l]));
        int m = l;
        while (m < n) { if (std::fabs(e[m]) <= eps * tst1) break; m++; }
        if (m > l) {
            do {
                double g = d[l], p = (d[l + 1] - g) / (2.0 * e[l]), r = std::hypot(p, 1.0);
                if (p < 0) r = -r;
                d[l] = e[l] / (p + r); d[l + 1] = e[l] * (p + r);
                double dl1 = d[l + 1], h = g - d[l];
                for (int i = l + 2; i < n; i++) d[i] -= h;
                f += h;
                p = d[m];
                double c = 1.0, c2 = c, c3 = c, el1 = e[l + 1], s = 0.0, s2 = 0.0;
                for (int i = m - 1; i >= l; i--) {
                    c3 = c2; c2 = c; s2 = s;
                    g = c * e[i]; h = c * p; r = std::hypot(p, e[i]);
                    e[i + 1] = s * r; s = e[i] / r; c = p / r; p = c * d[i] - s * g;
                    d[i + 1] = h + s * (c * g + s * d[i]);
                    for (int k = 0; k < n; k++) {
                        h = Vij(k, i + 1);
                        Vij(k, i + 1) = s * Vij(k, i) + c * h;
                        Vij(k, i) = c * Vij(k, i) - s * h;
                    }
                }
                p = -s * s2 * c3 * el1 * e[l] / dl1; e[l] = s * p; d[l] = c * p;
            } while (std::fabs(e[l]) > eps * tst1);
        }
        d[l] = d[l] + f; e[l] = 0.0;
    }
    // sort descending; eigenvectors are COLUMNS of V -> return as rows
    std::vector<int> idx(n);
    for (int i = 0; i < n; ++i) idx[i] = i;
    std::sort(idx.begin(), idx.end(), [&](int x, int y) { return d[x] > d[y]; });
    vals.assign(n, 0.0); vecs.assign((size_t) n * n, 0.0);
    for (int r = 0; r < n; ++r) {
        vals[r] = d[idx[r]];
        for (int k = 0; k < n; ++k) vecs[(size_t) r * n + k] = Vij(k, idx[r]);
    }
}

// Orthonormalises the ROWS of yt (k x n) in place: CholeskyQR, applied twice for stability.
void orth_rows(gemm_engine & G, mat & yt) {
    const int64_t k = yt.rows;
    for (int pass = 0; pass < 2; ++pass) {
        mat g = G.nt(yt, yt);
        std::vector<double> L((size_t) (k * k), 0.0);
        double tr = 0.0;
        for (int64_t i = 0; i < k; ++i) tr += g.d[i * k + i];
        const double jitter = 1e-10 * tr / std::max<int64_t>(1, k);
        for (int64_t i = 0; i < k; ++i) {
            for (int64_t j = 0; j <= i; ++j) {
                double s = g.d[i * k + j] + (i == j ? jitter : 0.0);
                for (int64_t m = 0; m < j; ++m) s -= L[i * k + m] * L[j * k + m];
                if (i == j) L[i * k + i] = std::sqrt(std::max(s, 1e-30));
                else L[i * k + j] = s / L[j * k + j];
            }
        }
        // Linv (lower), then yt = Linv yt
        mat linv(k, k);
        for (int64_t c = 0; c < k; ++c) {
            for (int64_t i = c; i < k; ++i) {
                double s = i == c ? 1.0 : 0.0;
                for (int64_t m = c; m < i; ++m) s -= L[i * k + m] * linv.d[m * k + c];
                linv.d[i * k + c] = (float) (s / L[i * k + i]);
            }
        }
        yt = G.nt(linv, transpose(yt));
    }
}

// Truncated randomized SVD of A (rows x cols, with At = A^T): returns the top r right/left singular vectors as rows
// of ut (r x rows) and vt (r x cols), and singular values s.
void rsvd(gemm_engine & G, const mat & A, const mat & At, int r, mat & ut, mat & vt, std::vector<double> & s) {
    const int k = (int) std::min<int64_t>(std::min(A.rows, A.cols), r + 16);
    std::mt19937 rng(42);
    std::normal_distribution<float> nd(0.0f, 1.0f);
    mat om(k, A.cols);
    for (auto & v : om.d) v = nd(rng);
    mat yt = G.nt(om, A);                       // (A Omega)^T: k x rows
    orth_rows(G, yt);
    for (int q = 0; q < 2; ++q) {               // power iterations
        mat zt = G.nt(yt, At);                  // (A^T Y)^T: k x cols
        orth_rows(G, zt);
        yt = G.nt(zt, A);                       // (A Z)^T: k x rows
        orth_rows(G, yt);
    }
    mat b = G.nt(yt, At);                       // B = Q^T A: k x cols
    mat c = G.nt(b, b);                         // B B^T: k x k
    std::vector<double> cd(c.d.begin(), c.d.end()), vals, vecs;
    sym_eigen(cd, k, vals, vecs);
    mat et(k, k);                               // rows = eigenvectors
    for (size_t i = 0; i < vecs.size(); ++i) et.d[i] = (float) vecs[i];
    mat u_all = G.nt(et, transpose(yt));        // (Q E)^T: k x rows
    mat v_all = G.nt(et, transpose(b));         // (B^T E)^T: k x cols, rows scaled by 1/sigma below
    r = std::min(r, k);
    ut = mat(r, A.rows); vt = mat(r, A.cols); s.assign(r, 0.0);
    for (int i = 0; i < r; ++i) {
        s[i] = std::sqrt(std::max(vals[i], 0.0));
        const float inv = s[i] > 0 ? (float) (1.0 / s[i]) : 0.0f;
        std::copy(u_all.row(i), u_all.row(i) + A.rows, ut.row(i));
        for (int64_t j = 0; j < A.cols; ++j) vt.d[i * A.cols + j] = v_all.d[i * A.cols + j] * inv;
    }
}

// Orthogonal polar factor of a square matrix by the Newton-Schulz iteration (matrix products only).
mat polar(gemm_engine & G, const mat & m) {
    const int64_t n = m.rows;
    // scale by an estimate of the largest singular value (power iteration on M^T M)
    std::vector<double> v(n, 1.0 / std::sqrt((double) n)), w(n);
    double smax = 0.0;
    for (int it = 0; it < 20; ++it) {
        std::vector<double> mv(n, 0.0);
        for (int64_t i = 0; i < n; ++i) { double s = 0; for (int64_t j = 0; j < n; ++j) s += m.d[i * n + j] * v[j]; mv[i] = s; }
        for (int64_t j = 0; j < n; ++j) { double s = 0; for (int64_t i = 0; i < n; ++i) s += m.d[i * n + j] * mv[i]; w[j] = s; }
        double nw = 0; for (double x : w) nw += x * x; nw = std::sqrt(nw);
        if (nw == 0) break;
        smax = std::sqrt(nw);
        for (int64_t j = 0; j < n; ++j) v[j] = w[j] / nw;
    }
    mat x = m;
    const float sc = smax > 0 ? (float) (1.0 / (smax * 1.01)) : 1.0f;
    for (auto & e : x.d) e *= sc;
    for (int it = 0; it < 60; ++it) {
        mat xt = transpose(x);
        mat p = G.nt(xt, xt);                   // X^T X
        double dev = 0.0;
        for (int64_t i = 0; i < n; ++i) for (int64_t j = 0; j < n; ++j) {
            const double t = p.d[i * n + j] - (i == j ? 1.0 : 0.0);
            dev = std::max(dev, std::fabs(t));
            p.d[i * n + j] = (i == j ? 3.0f : 0.0f) - p.d[i * n + j];
        }
        if (dev < 1e-5) break;
        x = G.nt(x, p);                         // X (3I - X^T X), P symmetric
        for (auto & e : x.d) e *= 0.5f;
    }
    return x;
}

// Rank-1 approximation of a non-negative matrix X (rows x cols): X ~ a b^T with a = u0 sqrt(s0), b = sqrt(s0) v0,
// both positive (the reference implementation's rank_one_decompose).
void rank_one(const mat & x, std::vector<float> & a, std::vector<float> & b) {
    std::vector<double> v(x.cols, 1.0), u(x.rows);
    double s = 0.0;
    for (int it = 0; it < 50; ++it) {
        for (int64_t i = 0; i < x.rows; ++i) { double t = 0; const float * r = x.row(i); for (int64_t j = 0; j < x.cols; ++j) t += r[j] * v[j]; u[i] = t; }
        double nu = 0; for (double t : u) nu += t * t; nu = std::sqrt(nu);
        if (nu == 0) break;
        for (auto & t : u) t /= nu;
        std::fill(v.begin(), v.end(), 0.0);
        for (int64_t i = 0; i < x.rows; ++i) { const float * r = x.row(i); for (int64_t j = 0; j < x.cols; ++j) v[j] += r[j] * u[i]; }
        double nv = 0; for (double t : v) nv += t * t; nv = std::sqrt(nv);
        s = nv;
        if (nv == 0) break;
        for (auto & t : v) t /= nv;
    }
    const double rs = std::sqrt(s);
    a.resize(x.rows); b.resize(x.cols);
    for (int64_t i = 0; i < x.rows; ++i) a[i] = (float) (std::fabs(u[i]) * rs);
    for (int64_t j = 0; j < x.cols; ++j) b[j] = (float) (std::fabs(v[j]) * rs);
}

std::vector<uint8_t> pack_rows(const mat & m, bool transposed, int64_t nrows, int64_t nbits) {
    // bit (row i, col j) = value < 0; value = transposed ? m[j][i] : m[i][j]
    const int64_t words = (nbits + 31) / 32;
    std::vector<uint8_t> out((size_t) (nrows * words * 4), 0);
    uint32_t * w = (uint32_t *) out.data();
    for (int64_t i = 0; i < nrows; ++i)
        for (int64_t j = 0; j < nbits; ++j) {
            const float val = transposed ? m.d[j * m.cols + i] : m.d[i * m.cols + j];
            if (val < 0.0f) w[i * words + (j >> 5)] |= 1u << (j & 31);
        }
    return out;
}

std::vector<uint8_t> to_f16(const std::vector<float> & v) {
    std::vector<uint8_t> out(v.size() * 2);
    ggml_fp32_to_fp16_row(v.data(), (ggml_fp16_t *) out.data(), (int64_t) v.size());
    return out;
}

std::vector<float> from_f16(const std::vector<uint8_t> & v) {
    std::vector<float> out(v.size() / 2);
    ggml_fp16_to_fp32_row((const ggml_fp16_t *) v.data(), out.data(), (int64_t) out.size());
    return out;
}

// One path: the factors of A (d_out x d_in) and its reconstruction (with the stored f16 scales).
mat encode_path(gemm_engine & G, const mat & A, int rank, int itq_iters, std::vector<uint8_t> * out) {
    const int64_t d_out = A.rows, d_in = A.cols;
    mat At = transpose(A);
    mat ut, vt;
    std::vector<double> s;
    rsvd(G, A, At, rank, ut, vt, s);
    const int r = (int) ut.rows;
    // Dual-SVID step 1: U = U_r S^1/2, V = V_r S^1/2 (as rows: ut r x d_out, vt r x d_in)
    for (int i = 0; i < r; ++i) {
        const float q = (float) std::sqrt(s[i]);
        for (int64_t j = 0; j < d_out; ++j) ut.d[i * d_out + j] *= q;
        for (int64_t j = 0; j < d_in; ++j) vt.d[i * d_in + j] *= q;
    }
    if (itq_iters > 0) {
        // LittleBit-2, Algorithm 1: Z = [U; V] ((d_out + d_in) x r); R random orthogonal; B = sign(Z R);
        // R <- Psi Phi^T from SVD(B^T Z) = Phi Omega Psi^T, i.e. R = polar(B^T Z)^T.
        const int64_t n = d_out + d_in;
        mat zt(r, n);
        for (int i = 0; i < r; ++i) {
            std::copy(ut.row(i), ut.row(i) + d_out, zt.row(i));
            std::copy(vt.row(i), vt.row(i) + d_in, zt.row(i) + d_out);
        }
        mat z = transpose(zt);                  // n x r
        std::mt19937 rng(42);
        std::normal_distribution<float> nd(0.0f, 1.0f);
        mat g0(r, r);
        for (auto & v : g0.d) v = nd(rng);
        mat R = polar(G, g0);                   // random orthogonal (polar factor of a Gaussian matrix)
        for (int it = 0; it < itq_iters; ++it) {
            mat zrt = G.nt(transpose(R), z);    // (Z R)^T: r x n
            for (auto & v : zrt.d) v = v < 0.0f ? -1.0f : 1.0f;   // B^T
            mat m = G.nt(zrt, zt);              // B^T Z: r x r
            R = transpose(polar(G, m));
        }
        mat zrt = G.nt(transpose(R), z);        // aligned factors, as rows
        for (int i = 0; i < r; ++i) {
            std::copy(zrt.row(i), zrt.row(i) + d_out, ut.row(i));
            std::copy(zrt.row(i) + d_out, zrt.row(i) + n, vt.row(i));
        }
    }
    // Dual-SVID step 2: |U| ~ h l_u^T, |V| ~ l_v g^T (V as r x d_in), l = l_u * l_v
    mat au(d_out, r);
    for (int i = 0; i < r; ++i) for (int64_t j = 0; j < d_out; ++j) au.d[j * r + i] = std::fabs(ut.d[i * d_out + j]);
    mat av(r, d_in);
    for (size_t q = 0; q < av.d.size(); ++q) av.d[q] = std::fabs(vt.d[q]);
    std::vector<float> h, lu, lv, g;
    rank_one(au, h, lu);
    rank_one(av, lv, g);
    std::vector<float> l(r);
    for (int i = 0; i < r; ++i) l[i] = lu[i] * lv[i];
    out[0] = pack_rows(vt, false, r, d_in);       // v: r rows over d_in
    out[1] = pack_rows(ut, true, d_out, r);       // u: d_out rows over r
    out[2] = to_f16(g); out[3] = to_f16(l); out[4] = to_f16(h);
    // reconstruction with the stored (f16) scales: W_hat = diag(h) (S_U diag(l)) S_V^T diag(g)
    const auto gq = from_f16(out[2]), lq = from_f16(out[3]), hq = from_f16(out[4]);
    mat su(d_out, r), sv(d_in, r);
    for (int i = 0; i < r; ++i) {
        for (int64_t j = 0; j < d_out; ++j) su.d[j * r + i] = (ut.d[i * d_out + j] < 0 ? -1.0f : 1.0f) * lq[i];
        for (int64_t j = 0; j < d_in; ++j) sv.d[j * r + i] = vt.d[i * d_in + j] < 0 ? -1.0f : 1.0f;
    }
    mat w = G.nt(su, sv);
    for (int64_t j = 0; j < d_out; ++j) for (int64_t i = 0; i < d_in; ++i) w.d[j * d_in + i] *= hq[j] * gq[i];
    return w;
}

} // namespace

LLAMA_API int llama_littlebit_rank(int64_t d_in, int64_t d_out, double bpw, double factor) {
    const double a = (double) d_in, b = (double) d_out;
    double r = (bpw * a * b - 32.0 * (a + b)) / (2.0 * (a + b + 16.0));
    r *= factor;
    int64_t ri = ((int64_t) std::max(0.0, r) / 8) * 8;
    ri = std::max<int64_t>(ri, 8);
    ri = std::min<int64_t>(ri, (std::min(d_in, d_out) / 8) * 8);
    return (int) std::max<int64_t>(ri, 8);
}

LLAMA_API double llama_littlebit_encode(const float * w, int64_t d_in, int64_t d_out, int rank, int itq_iters, int nthread,
                              std::vector<uint8_t> out[10]) {
    gemm_engine G(nthread);
    mat W(d_out, d_in);
    std::copy(w, w + d_in * d_out, W.d.begin());
    mat pri = encode_path(G, W, rank, itq_iters, out);
    mat res(d_out, d_in);
    for (size_t i = 0; i < W.d.size(); ++i) res.d[i] = W.d[i] - pri.d[i];
    mat rec = encode_path(G, res, rank, itq_iters, out + 5);
    double num = 0, den = 0;
    for (size_t i = 0; i < W.d.size(); ++i) {
        const double e = (double) res.d[i] - rec.d[i];
        num += e * e; den += (double) W.d[i] * W.d[i];
    }
    return den > 0 ? std::sqrt(num / den) : 0.0;
}

void llama_littlebit_set_params(double bpw, int itq_iters, double kv_factor) {
    if (bpw > 0) lb_bpw = bpw;
    if (itq_iters >= 0) lb_itq = itq_iters;
    if (kv_factor > 0) lb_kv_factor = kv_factor;
}

LLAMA_API void llama_littlebit_get_params(double * bpw, int * itq_iters, double * kv_factor) {
    if (bpw) *bpw = lb_bpw;
    if (itq_iters) *itq_iters = lb_itq;
    if (kv_factor) *kv_factor = lb_kv_factor;
}

void llama_littlebit_params(double bpw, int32_t itq_iters, double kv_factor) {
    llama_littlebit_set_params(bpw, itq_iters, kv_factor);
}

// ════════════════════════════════════════════════════════════════════════════════════════════════════════════════
// Import of reference-format checkpoints (safetensors) onto a base GGUF
// ════════════════════════════════════════════════════════════════════════════════════════════════════════════════

#include "gguf.h"

#include <fstream>
#include <map>

namespace {

struct st_tensor { int file = 0; std::string dtype; std::vector<int64_t> shape; uint64_t offset = 0, size = 0; };

// The safetensors header is {"name": {"dtype": "...", "shape": [...], "data_offsets": [b, e]}, ..., "__metadata__": {...}}.
// A purpose-built scanner for exactly that shape (strings without escapes in names, arrays of integers).
struct st_scan {
    const std::string & s; size_t i = 0;
    explicit st_scan(const std::string & str) : s(str) {}
    void ws() { while (i < s.size() && isspace((unsigned char) s[i])) ++i; }
    bool eat(char c) { ws(); if (i < s.size() && s[i] == c) { ++i; return true; } return false; }
    std::string str() {
        ws(); if (s[i] != '"') throw std::runtime_error("safetensors header: expected a string");
        std::string out; ++i;
        while (i < s.size() && s[i] != '"') { if (s[i] == '\\' && i + 1 < s.size()) { out += s[i + 1]; i += 2; } else out += s[i++]; }
        ++i; return out;
    }
    int64_t num() { ws(); size_t j = i; while (j < s.size() && (isdigit((unsigned char) s[j]) || s[j] == '-')) ++j; int64_t v = std::stoll(s.substr(i, j - i)); i = j; return v; }
    void skip() {   // any value
        ws();
        if (s[i] == '"') { str(); return; }
        if (s[i] == '{' || s[i] == '[') {
            const char open = s[i], close = open == '{' ? '}' : ']'; int depth = 0;
            for (; i < s.size(); ++i) {
                if (s[i] == '"') { str(); --i; continue; }
                if (s[i] == open) ++depth; else if (s[i] == close && --depth == 0) { ++i; return; }
            }
            return;
        }
        while (i < s.size() && s[i] != ',' && s[i] != '}' && s[i] != ']') ++i;
    }
};

void st_index(const std::string & path, int file, std::map<std::string, st_tensor> & out) {
    std::ifstream f(path, std::ios::binary);
    if (!f) throw std::runtime_error("cannot open " + path);
    uint64_t n = 0;
    f.read((char *) &n, 8);
    if (!f || n == 0 || n > (1ull << 30)) throw std::runtime_error(path + " is not a safetensors file");
    std::string h((size_t) n, '\0');
    f.read(h.data(), (std::streamsize) n);
    st_scan sc(h);
    if (!sc.eat('{')) throw std::runtime_error(path + ": bad header");
    while (!sc.eat('}')) {
        const std::string name = sc.str();
        sc.eat(':');
        if (name == "__metadata__") { sc.skip(); sc.eat(','); continue; }
        st_tensor t; t.file = file;
        sc.eat('{');
        while (!sc.eat('}')) {
            const std::string key = sc.str(); sc.eat(':');
            if (key == "dtype") t.dtype = sc.str();
            else if (key == "shape") { sc.eat('['); while (!sc.eat(']')) { t.shape.push_back(sc.num()); sc.eat(','); } }
            else if (key == "data_offsets") { sc.eat('['); const int64_t b = sc.num(); sc.eat(','); const int64_t e = sc.num(); sc.eat(']'); t.offset = 8 + n + (uint64_t) b; t.size = (uint64_t) (e - b); }
            else sc.skip();
            sc.eat(',');
        }
        out[name] = t;
        sc.eat(',');
    }
}

std::vector<uint8_t> st_read(const std::vector<std::string> & files, const st_tensor & t) {
    std::ifstream f(files[t.file], std::ios::binary);
    f.seekg((std::streamoff) t.offset);
    std::vector<uint8_t> b((size_t) t.size);
    f.read((char *) b.data(), (std::streamsize) t.size);
    if (!f) throw std::runtime_error("short read in " + files[t.file]);
    return b;
}

std::vector<float> st_floats(const std::vector<std::string> & files, const st_tensor & t) {
    const auto b = st_read(files, t);
    std::vector<float> out;
    if (t.dtype == "F32") { out.resize(b.size() / 4); memcpy(out.data(), b.data(), b.size()); }
    else if (t.dtype == "F16") { out.resize(b.size() / 2); ggml_fp16_to_fp32_row((const ggml_fp16_t *) b.data(), out.data(), (int64_t) out.size()); }
    else if (t.dtype == "BF16") { out.resize(b.size() / 2); ggml_bf16_to_fp32_row((const ggml_bf16_t *) b.data(), out.data(), (int64_t) out.size()); }
    else throw std::runtime_error("unsupported safetensors dtype " + t.dtype);
    return out;
}

struct out_tensor {
    std::string name; ggml_type type; std::vector<int64_t> ne;
    std::vector<uint8_t> data;          // owned data, or empty to copy from the base
    size_t base_offset = 0, nbytes = 0;
};

// llama.cpp's convert_hf_to_gguf permutes the rows of Q and K for the "llama" architecture (rotary halves interleaved);
// a LittleBit factorisation follows the rows of W through U and h.
std::vector<int64_t> llama_rope_permutation(int64_t rows, int64_t n_head) {
    std::vector<int64_t> src(rows);
    const int64_t hd2 = rows / n_head / 2;
    for (int64_t h = 0; h < n_head; ++h)
        for (int64_t a = 0; a < 2; ++a)
            for (int64_t b = 0; b < hd2; ++b) src[h * 2 * hd2 + b * 2 + a] = h * 2 * hd2 + a * hd2 + b;
    return src;   // new row i takes old row src[i]
}

} // namespace

int32_t llama_littlebit_import(const char * base_gguf, const char * const * safetensors, int32_t n_files, const char * out_gguf) {
    try {
        std::vector<std::string> files(safetensors, safetensors + n_files);
        std::map<std::string, st_tensor> st;
        for (int i = 0; i < n_files; ++i) st_index(files[i], i, st);

        ggml_context * meta = nullptr;
        gguf_init_params gp = { true, &meta };
        gguf_context * base = gguf_init_from_file(base_gguf, gp);
        if (!base) throw std::runtime_error(std::string("cannot read base GGUF ") + base_gguf);
        const std::string arch = gguf_get_val_str(base, gguf_find_key(base, "general.architecture"));
        auto kv_u32 = [&](const std::string & k, int64_t def) -> int64_t {
            const int64_t id = gguf_find_key(base, k.c_str());
            if (id < 0) return def;
            switch (gguf_get_kv_type(base, id)) {
                case GGUF_TYPE_UINT32: return gguf_get_val_u32(base, id);
                case GGUF_TYPE_INT32:  return gguf_get_val_i32(base, id);
                default: return def;
            }
        };
        const int64_t n_head = kv_u32(arch + ".attention.head_count", 0);
        const int64_t n_head_kv = kv_u32(arch + ".attention.head_count_kv", n_head);
        const bool permute_qk = arch == "llama";
        const bool gemma = arch.rfind("gemma", 0) == 0;

        // GGUF block tensor -> Hugging Face module
        const std::map<std::string, std::string> linear = {
            { "attn_q", "self_attn.q_proj" }, { "attn_k", "self_attn.k_proj" }, { "attn_v", "self_attn.v_proj" },
            { "attn_output", "self_attn.o_proj" }, { "ffn_gate", "mlp.gate_proj" }, { "ffn_up", "mlp.up_proj" },
            { "ffn_down", "mlp.down_proj" } };
        const std::map<std::string, std::string> plain = {
            { "attn_norm.weight", "input_layernorm.weight" }, { "ffn_norm.weight", "post_attention_layernorm.weight" },
            { "attn_q_norm.weight", "self_attn.q_norm.weight" }, { "attn_k_norm.weight", "self_attn.k_norm.weight" },
            { "attn_q.bias", "self_attn.q_proj.bias" }, { "attn_k.bias", "self_attn.k_proj.bias" },
            { "attn_v.bias", "self_attn.v_proj.bias" }, { "attn_output.bias", "self_attn.o_proj.bias" } };
        const std::map<std::string, std::string> global = {
            { "token_embd.weight", "model.embed_tokens.weight" }, { "output.weight", "lm_head.weight" },
            { "output_norm.weight", "model.norm.weight" } };

        // ── the checkpoint's own names ────────────────────────────────────────────────────────────────────────
        // The reference implementation exports `model.layers.N.<module>`, and the published multimodal
        // checkpoints wrap that one or two levels deeper: `model.language_model.layers.N.<module>` for a
        // Qwen3.5/3.8 VL export, `model.language_model.model.layers.N.<module>` for a converted one. The
        // wrapper says nothing about which weight it is, so this index keys on the LAYER ORDINAL and the
        // MODULE PATH and ignores everything in front of them. Matching by prefix instead -- the previous
        // behaviour -- silently found nothing in those checkpoints and reported it as a wrong base model.
        //
        // It also tolerates a scope smaller than a whole transformer. The published Qwen3.8 LittleBit files
        // record `scope: decoder_mlp`: only the MLP projections were factorised, attention kept its original
        // precision. A module with no factors here is simply left as the base has it, at p == 0, which is
        // what makes that checkpoint importable at all.
        struct ckpt {
            const st_tensor * u[2]  = { nullptr, nullptr };
            const st_tensor * v[2]  = { nullptr, nullptr };
            const st_tensor * u1[2] = { nullptr, nullptr };
            const st_tensor * u2[2] = { nullptr, nullptr };
            const st_tensor * v1[2] = { nullptr, nullptr };
            const st_tensor * v2[2] = { nullptr, nullptr };
            bool has(int p) const { return u[p] && v[p] && u1[p] && u2[p] && v1[p] && v2[p]; }
        };
        // WHICH `layers.N` BELONGS TO THE DECODER. A multimodal checkpoint is several models in one file, and the
        // towers are spelled the same way the decoder is: `model.visual.layers.3.attn.q_proj.*` for a vision
        // encoder, `model.audio_tower.layers.N...` for an audio one. Indexing on the layer ordinal alone would
        // pair the vision tower's layer 3 with the language model's layer 3 and graft a vision projection onto
        // an attention weight of the wrong shape -- or, where the shapes happen to agree, of the wrong meaning.
        // Only a decoder prefix counts, and a tower prefix excludes a name outright.
        const auto is_decoder = [](const std::string & n) {
            static const char * prefixes[] = {
                "model.layers.", "model.language_model.layers.", "model.language_model.model.layers.",
                "language_model.layers.", "language_model.model.layers.", "transformer.h.",
                "model.decoder.layers.", "decoder.layers.",
            };
            for (const char * p : prefixes) {
                const size_t len = strlen(p);
                if (n.size() > len && n.compare(0, len, p) == 0) return true;
            }
            return false;
        };
        const auto is_tower = [](const std::string & n) {
            static const char * towers[] = { ".visual.", ".vision_tower.", ".vision_model.", ".audio_tower.",
                                             ".mm_projector.", ".multi_modal_projector.", ".merger." };
            for (const char * t : towers) {
                if (n.find(t) != std::string::npos) return true;
            }
            return false;
        };

        std::map<std::pair<int64_t, std::string>, ckpt> ckpt_by_module;
        for (const auto & [name, tensor] : st) {
            if (!is_decoder(name) || is_tower(name)) continue;
            const size_t at = name.rfind(".layers.");
            if (at == std::string::npos) continue;
            size_t i = at + 8;
            int64_t layer = -1;
            while (i < name.size() && isdigit((unsigned char) name[i])) {
                layer = (layer < 0 ? 0 : layer) * 10 + (name[i] - '0');
                ++i;
            }
            if (layer < 0 || i >= name.size() || name[i] != '.') continue;   // `layers.norm` and friends
            std::string module = name.substr(i + 1);
            struct tail { const char * suffix; int path; int field; };   // field: 0 U, 1 V, 2 u1, 3 u2, 4 v1, 5 v2
            static const tail tails[] = {
                { ".U_R_packed", 1, 0 }, { ".V_R_packed", 1, 1 }, { ".u1_R", 1, 2 }, { ".u2_R", 1, 3 },
                { ".v1_R", 1, 4 }, { ".v2_R", 1, 5 }, { ".U_packed", 0, 0 }, { ".V_packed", 0, 1 },
                { ".u1", 0, 2 }, { ".u2", 0, 3 }, { ".v1", 0, 4 }, { ".v2", 0, 5 },
            };
            bool matched = false;
            for (const auto & t : tails) {
                const size_t len = strlen(t.suffix);
                if (module.size() <= len || module.compare(module.size() - len, len, t.suffix) != 0) continue;
                module.resize(module.size() - len);
                ckpt & c = ckpt_by_module[{ layer, module }];
                switch (t.field) {
                    case 0: c.u[t.path]  = &tensor; break;
                    case 1: c.v[t.path]  = &tensor; break;
                    case 2: c.u1[t.path] = &tensor; break;
                    case 3: c.u2[t.path] = &tensor; break;
                    case 4: c.v1[t.path] = &tensor; break;
                    default: c.v2[t.path] = &tensor; break;
                }
                matched = true;
                break;
            }
            (void) matched;
        }

        // A non-factored tensor (a norm, a bias, the LM head) is named `model.layers.N.input_layernorm.weight`
        // in a bare decoder export and `model.language_model.layers.N...` in a multimodal one. Looking the
        // exact name up would leave the second kind to the base GGUF -- harmless where the weights are
        // identical, wrong wherever the checkpoint diverged from it. Matching on the tail finds either.
        auto find_hf = [&](const std::string & name) -> const st_tensor * {
            auto exact = st.find(name);
            if (exact != st.end() && !is_tower(exact->first)) return &exact->second;
            for (const auto & [key, value] : st) {
                // A tower can hold a tensor with the same tail as a decoder weight (`...norm.weight` most of
                // all), so the tail match only considers names that belong to the decoder side of the file.
                if (is_tower(key)) continue;
                if (key.size() > name.size() && key.compare(key.size() - name.size(), name.size(), name) == 0 &&
                    key[key.size() - name.size() - 1] == '.') return &value;
            }
            return nullptr;
        };

        std::vector<out_tensor> outs;
        int64_t n_lb = 0, n_replaced = 0;
        size_t used_hf = 0;
        const size_t base_data = gguf_get_data_offset(base);
        for (int64_t ti = 0; ti < gguf_get_n_tensors(base); ++ti) {
            const std::string name = gguf_get_tensor_name(base, ti);
            ggml_tensor * bt = ggml_get_tensor(meta, name.c_str());
            out_tensor o;
            o.name = name; o.type = bt->type;
            for (int d = 0; d < ggml_n_dims(bt); ++d) o.ne.push_back(bt->ne[d]);
            o.base_offset = base_data + gguf_get_tensor_offset(base, ti);
            o.nbytes = ggml_nbytes(bt);

            int layer = -1; char kind[96] = {0};
            std::string hf;
            if (sscanf(name.c_str(), "blk.%d.%95s", &layer, kind) == 2) {
                const std::string k = kind;
                const std::string stem = k.size() > 7 && k.compare(k.size() - 7, 7, ".weight") == 0 ? k.substr(0, k.size() - 7) : "";
                const std::string prefix = "model.layers." + std::to_string(layer) + ".";
                auto lin = linear.find(stem);
                auto found = lin == linear.end()
                    ? ckpt_by_module.end()
                    : ckpt_by_module.find({ (int64_t) layer, lin->second });
                if (found != ckpt_by_module.end() && found->second.has(0)) {
                    const ckpt & ck = found->second;
                    const std::string m = "layers." + std::to_string(layer) + "." + lin->second;   // messages only
                    const int64_t d_in = bt->ne[0], d_out = bt->ne[1];
                    o.type = GGML_TYPE_LB; o.nbytes = (size_t) (d_in * d_out / 256); o.data.assign(o.nbytes, 0);
                    if (d_in % 256 != 0) throw std::runtime_error(name + ": input width is not a multiple of 256");
                    outs.push_back(o);
                    std::vector<int64_t> perm;
                    if (permute_qk && (stem == "attn_q" || stem == "attn_k")) perm = llama_rope_permutation(d_out, stem == "attn_q" ? n_head : n_head_kv);
                    for (int p = 0; p < 2; ++p) {
                        if (!ck.has(p)) {
                            if (p == 0) throw std::runtime_error(m + " has an incomplete first path (U, V, u1, u2, v1, v2 are needed)");
                            break;
                        }
                        const st_tensor & tu = *ck.u[p];
                        const st_tensor & tv = *ck.v[p];
                        const int64_t r = tv.shape.at(0);
                        if (tu.shape.at(0) != d_out || tv.shape.at(1) != (d_in + 31) / 32 || tu.shape.at(1) != (r + 31) / 32)
                            throw std::runtime_error(m + ": factor shapes do not match the base model's [" + std::to_string(d_out) + " x " + std::to_string(d_in) + "]");
                        auto u = st_read(files, tu), v = st_read(files, tv);
                        auto h = st_floats(files, *ck.u1[p]), u2 = st_floats(files, *ck.u2[p]);
                        auto v1 = st_floats(files, *ck.v1[p]), g = st_floats(files, *ck.v2[p]);
                        used_hf += 6;
                        std::vector<float> l(r);
                        for (int64_t k2 = 0; k2 < r; ++k2) l[k2] = u2.at(k2) * v1.at(k2);
                        if (!perm.empty()) {
                            const size_t row = u.size() / (size_t) d_out;
                            std::vector<uint8_t> u2b(u.size()); std::vector<float> h2(h.size());
                            for (int64_t i = 0; i < d_out; ++i) { memcpy(u2b.data() + i * row, u.data() + perm[i] * row, row); h2[i] = h[perm[i]]; }
                            u.swap(u2b); h.swap(h2);
                        }
                        const std::string b = name + ".lb" + std::to_string(p) + ".";
                        auto add = [&](const std::string & n, ggml_type t, std::vector<int64_t> ne, std::vector<uint8_t> d) {
                            out_tensor x; x.name = n; x.type = t; x.ne = std::move(ne); x.data = std::move(d); x.nbytes = x.data.size(); outs.push_back(std::move(x));
                        };
                        auto fb = [](const std::vector<float> & f) { std::vector<uint8_t> d(f.size() * 4); memcpy(d.data(), f.data(), d.size()); return d; };
                        add(b + "v", GGML_TYPE_I32, { (d_in + 31) / 32, r }, std::move(v));
                        add(b + "u", GGML_TYPE_I32, { (r + 31) / 32, d_out }, std::move(u));
                        add(b + "g", GGML_TYPE_F32, { d_in }, fb(g));
                        add(b + "l", GGML_TYPE_F32, { r }, fb(l));
                        add(b + "h", GGML_TYPE_F32, { d_out }, fb(h));
                    }
                    n_lb++;
                    continue;
                }
                auto pl = plain.find(k);
                if (pl != plain.end()) hf = prefix + pl->second;
                if (gemma && k.find("norm") != std::string::npos) hf.clear();   // Gemma's GGUF stores norms as 1 + w
            } else {
                auto gl = global.find(name);
                if (gl != global.end()) hf = gl->second;
                if (gemma && name == "output_norm.weight") hf.clear();
            }
            const st_tensor * hft = hf.empty() ? nullptr : find_hf(hf);
            if (hft != nullptr) {
                const st_tensor & t = *hft;
                int64_t n = 1; for (auto d : t.shape) n *= d;
                if (n == ggml_nelements(bt)) {
                    auto f = st_floats(files, t);
                    if (ggml_n_dims(bt) >= 2) {
                        o.type = GGML_TYPE_F16; o.data.resize((size_t) n * 2);
                        ggml_fp32_to_fp16_row(f.data(), (ggml_fp16_t *) o.data.data(), n);
                    } else {
                        o.type = GGML_TYPE_F32; o.data.resize((size_t) n * 4); memcpy(o.data.data(), f.data(), o.data.size());
                    }
                    o.nbytes = o.data.size();
                    n_replaced++; used_hf++;
                }
            }
            outs.push_back(std::move(o));
        }
        if (n_lb == 0) {
            // Distinguish the two ways this happens, because they need different answers from the user:
            // a checkpoint with factors but a mismatched base, and a checkpoint whose shards are not all
            // on disk yet (a 229-shard repo downloaded partially still parses, and then matches nothing).
            int64_t with_factors = 0;
            for (const auto & [key, c] : ckpt_by_module) if (c.has(0)) ++with_factors;
            if (with_factors == 0)
                throw std::runtime_error("the checkpoint holds no LittleBit factors -- some shards are probably "
                                         "still downloading, or this is the full-precision model");
            throw std::runtime_error(format("none of the checkpoint's %lld factored modules matched the base GGUF "
                                         "(wrong base model? the checkpoint must be of the same model)", (long long) with_factors));
        }
        // write
        gguf_context * out = gguf_init_empty();
        gguf_set_kv(out, base);
        gguf_set_val_u32(out, "general.file_type", (uint32_t) LLAMA_FTYPE_MOSTLY_LITTLEBIT2);
        gguf_set_val_str(out, "general.quantized_by", "Prism (LittleBit import)");
        ggml_init_params ip = { ggml_tensor_overhead() * (outs.size() + 4), nullptr, true };
        ggml_context * octx = ggml_init(ip);
        for (auto & o : outs) {
            ggml_tensor * t = ggml_new_tensor(octx, o.type, (int) o.ne.size(), o.ne.data());
            ggml_set_name(t, o.name.c_str());
            gguf_add_tensor(out, t);
            GGML_ASSERT(ggml_nbytes(t) == o.nbytes);
        }
        std::ofstream fo(out_gguf, std::ios::binary);
        if (!fo) throw std::runtime_error(std::string("cannot write ") + out_gguf);
        const size_t meta_size = gguf_get_meta_size(out);
        std::vector<uint8_t> zeros(meta_size, 0);
        fo.write((const char *) zeros.data(), (std::streamsize) meta_size);
        const size_t align = gguf_get_alignment(out);
        std::ifstream fb(base_gguf, std::ios::binary);
        std::vector<uint8_t> buf;
        for (auto & o : outs) {
            if (o.data.empty()) {
                buf.resize(o.nbytes);
                fb.seekg((std::streamoff) o.base_offset);
                fb.read((char *) buf.data(), (std::streamsize) o.nbytes);
                if (!fb) throw std::runtime_error("short read of " + o.name + " from the base GGUF");
                fo.write((const char *) buf.data(), (std::streamsize) o.nbytes);
            } else {
                fo.write((const char *) o.data.data(), (std::streamsize) o.nbytes);
            }
            const size_t pad = GGML_PAD(o.nbytes, align) - o.nbytes;
            if (pad) { std::vector<uint8_t> z(pad, 0); fo.write((const char *) z.data(), (std::streamsize) pad); }
        }
        std::vector<uint8_t> m(meta_size);
        gguf_get_meta_data(out, m.data());
        fo.seekp(0);
        fo.write((const char *) m.data(), (std::streamsize) meta_size);
        fo.close();
        LLAMA_LOG_INFO("%s: %lld LittleBit layers, %lld tensors from the checkpoint, %zu of %zu checkpoint tensors used\n", __func__,
            (long long) n_lb, (long long) n_replaced, used_hf, st.size());
        ggml_free(octx); gguf_free(out); gguf_free(base); ggml_free(meta);
        return 0;
    } catch (const std::exception & e) {
        LLAMA_LOG_ERROR("%s: %s\n", __func__, e.what());
        return 1;
    }
}
