// SPDX-FileCopyrightText: 2026 Destin Moss <https://youcoded.ai>
//
// SPDX-License-Identifier: MIT

#include "nwp_model.hpp"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace swipekb {
namespace {
constexpr char kMagic[8] = {'S', 'W', 'K', 'B', 'N', 'W', 'P', '1'};
constexpr char kMagic2[8] = {'S', 'W', 'K', 'B', 'N', 'W', 'P', '2'};
constexpr size_t kHeader = 40;    // SWKBNWP1: magic + 6 x u32 + 2 x f32
constexpr size_t kHeaderV2 = 44;  // SWKBNWP2: magic + 7 x u32 + 2 x f32

// FNV-1a 64: the same byte-wise definition as scripts/lm/nwp/export.py.
uint64_t fnv1a(const uint8_t *p, size_t n)
{
    uint64_t h = 0xcbf29ce484222325ULL;
    for (size_t i = 0; i < n; ++i) h = (h ^ p[i]) * 0x100000001b3ULL;
    return h;
}
uint32_t fnv1a32(std::string_view s)
{
    uint32_t h = 2166136261u;
    for (unsigned char c : s) { h ^= c; h *= 16777619u; }
    return h;
}
size_t pad16(size_t n) { return (n + 15) & ~size_t(15); }

// WHY target_clones: the library is built for the baseline x86-64 CPU so one file runs everywhere, but the
// two hot loops (the vocabulary-sized output layer and the LSTM matrices) are 5-8x faster with AVX2 + FMA. The loader
// picks the best version at start-up; machines without AVX2 run the plain one.
#if defined(__x86_64__) && defined(__GNUC__) && !defined(__clang__)
#define SWKB_CLONES __attribute__((target_clones("avx2,fma", "default")))
#else
#define SWKB_CLONES
#endif

// out[r] (+)= scale[r] * xs * sum_c q[r*cols+c] * xq[c]   (whole-number arithmetic; xq = the vector rounded to 13 bits)
// WHY whole numbers: a float sum must be added in a fixed order, so the compiler cannot spread it over SIMD lanes
// without help; integer sums have no such rule and run 10x faster (measured: 0.86 ms -> 0.07 ms for the 24k-word
// output layer). The vector is rounded to +-8191 first (error ~1e-4 of its largest entry, far below ranking noise);
// 127 * 8191 * 2048 columns stays below 2^31, so the sum cannot overflow (load() limits columns to 2048).
SWKB_CLONES void dotInt8(const int8_t *q, const float *scale, const int16_t *xq, float xs, float *out, uint32_t rows,
                         uint32_t cols, bool add)
{
#if defined(__aarch64__)
    uint32_t r = 0;
    for (; r + 4 <= rows; r += 4) {
        const int8_t *r0 = q + size_t(r) * cols;
        const int8_t *r1 = r0 + cols;
        const int8_t *r2 = r1 + cols;
        const int8_t *r3 = r2 + cols;
        int32x4_t a0 = vdupq_n_s32(0), b0 = vdupq_n_s32(0);
        int32x4_t a1 = vdupq_n_s32(0), b1 = vdupq_n_s32(0);
        int32x4_t a2 = vdupq_n_s32(0), b2 = vdupq_n_s32(0);
        int32x4_t a3 = vdupq_n_s32(0), b3 = vdupq_n_s32(0);
        uint32_t c = 0;
        for (; c + 16 <= cols; c += 16) {
            const int16x8_t x0 = vld1q_s16(xq + c);
            const int16x8_t x1 = vld1q_s16(xq + c + 8);
            const int16x4_t x0l = vget_low_s16(x0);
            const int16x4_t x1l = vget_low_s16(x1);

            const int8x16_t v0 = vld1q_s8(r0 + c);
            const int16x8_t w00 = vmovl_s8(vget_low_s8(v0));
            const int16x8_t w01 = vmovl_high_s8(v0);
            a0 = vmlal_s16(a0, vget_low_s16(w00), x0l);
            b0 = vmlal_high_s16(b0, w00, x0);
            a0 = vmlal_s16(a0, vget_low_s16(w01), x1l);
            b0 = vmlal_high_s16(b0, w01, x1);

            const int8x16_t v1 = vld1q_s8(r1 + c);
            const int16x8_t w10 = vmovl_s8(vget_low_s8(v1));
            const int16x8_t w11 = vmovl_high_s8(v1);
            a1 = vmlal_s16(a1, vget_low_s16(w10), x0l);
            b1 = vmlal_high_s16(b1, w10, x0);
            a1 = vmlal_s16(a1, vget_low_s16(w11), x1l);
            b1 = vmlal_high_s16(b1, w11, x1);

            const int8x16_t v2 = vld1q_s8(r2 + c);
            const int16x8_t w20 = vmovl_s8(vget_low_s8(v2));
            const int16x8_t w21 = vmovl_high_s8(v2);
            a2 = vmlal_s16(a2, vget_low_s16(w20), x0l);
            b2 = vmlal_high_s16(b2, w20, x0);
            a2 = vmlal_s16(a2, vget_low_s16(w21), x1l);
            b2 = vmlal_high_s16(b2, w21, x1);

            const int8x16_t v3 = vld1q_s8(r3 + c);
            const int16x8_t w30 = vmovl_s8(vget_low_s8(v3));
            const int16x8_t w31 = vmovl_high_s8(v3);
            a3 = vmlal_s16(a3, vget_low_s16(w30), x0l);
            b3 = vmlal_high_s16(b3, w30, x0);
            a3 = vmlal_s16(a3, vget_low_s16(w31), x1l);
            b3 = vmlal_high_s16(b3, w31, x1);
        }
        int32_t acc0 = vaddvq_s32(vaddq_s32(a0, b0));
        int32_t acc1 = vaddvq_s32(vaddq_s32(a1, b1));
        int32_t acc2 = vaddvq_s32(vaddq_s32(a2, b2));
        int32_t acc3 = vaddvq_s32(vaddq_s32(a3, b3));
        for (; c < cols; ++c) {
            const int32_t xv = int32_t(xq[c]);
            acc0 += int32_t(r0[c]) * xv;
            acc1 += int32_t(r1[c]) * xv;
            acc2 += int32_t(r2[c]) * xv;
            acc3 += int32_t(r3[c]) * xv;
        }
        const float f0 = float(acc0) * (scale[r] * xs);
        const float f1 = float(acc1) * (scale[r + 1] * xs);
        const float f2 = float(acc2) * (scale[r + 2] * xs);
        const float f3 = float(acc3) * (scale[r + 3] * xs);
        out[r]     = add ? out[r] + f0     : f0;
        out[r + 1] = add ? out[r + 1] + f1 : f1;
        out[r + 2] = add ? out[r + 2] + f2 : f2;
        out[r + 3] = add ? out[r + 3] + f3 : f3;
    }
    for (; r < rows; ++r) {
        const int8_t *row = q + size_t(r) * cols;
        int32x4_t a = vdupq_n_s32(0), b = vdupq_n_s32(0);
        uint32_t c = 0;
        for (; c + 16 <= cols; c += 16) {
            const int16x8_t x0 = vld1q_s16(xq + c);
            const int16x8_t x1 = vld1q_s16(xq + c + 8);
            const int8x16_t v = vld1q_s8(row + c);
            const int16x8_t w0 = vmovl_s8(vget_low_s8(v));
            const int16x8_t w1 = vmovl_high_s8(v);
            a = vmlal_s16(a, vget_low_s16(w0), vget_low_s16(x0));
            b = vmlal_high_s16(b, w0, x0);
            a = vmlal_s16(a, vget_low_s16(w1), vget_low_s16(x1));
            b = vmlal_high_s16(b, w1, x1);
        }
        int32_t acc = vaddvq_s32(vaddq_s32(a, b));
        for (; c < cols; ++c) acc += int32_t(row[c]) * int32_t(xq[c]);
        const float v = float(acc) * (scale[r] * xs);
        out[r] = add ? out[r] + v : v;
    }
#else
    for (uint32_t r = 0; r < rows; ++r) {
        const int8_t *row = q + size_t(r) * cols;
        int32_t acc = 0;
        for (uint32_t c = 0; c < cols; ++c) acc += int32_t(row[c]) * int32_t(xq[c]);
        const float v = float(acc) * (scale[r] * xs);
        out[r] = add ? out[r] + v : v;
    }
#endif
}
// Rounds x to whole numbers in [-8191, 8191]; returns the factor that turns them back into x.
SWKB_CLONES float quantize(const float *x, int16_t *xq, uint32_t n)
{
    float peak = 0.f;
    for (uint32_t i = 0; i < n; ++i) peak = std::max(peak, std::fabs(x[i]));
    if (peak == 0.f) { for (uint32_t i = 0; i < n; ++i) xq[i] = 0; return 1.f; }
    const float mul = 8191.f / peak;
    for (uint32_t i = 0; i < n; ++i) xq[i] = int16_t(std::lrintf(x[i] * mul));
    return peak / 8191.f;
}
SWKB_CLONES void dotFloat(const float *w, const float *x, float *out, uint32_t rows, uint32_t cols, bool add)
{
    const uint32_t body = cols & ~15u;
    for (uint32_t r = 0; r < rows; ++r) {
        const float *row = w + size_t(r) * cols;
        float lane[16] = {};
        for (uint32_t c = 0; c < body; c += 16)
            for (int k = 0; k < 16; ++k) lane[k] += row[c + k] * x[c + k];
        float acc = 0.f;
        for (int k = 0; k < 16; ++k) acc += lane[k];
        for (uint32_t c = body; c < cols; ++c) acc += row[c] * x[c];
        out[r] = add ? out[r] + acc : acc;
    }
}

// WHY our own exp: std::exp is a scalar library call, and one word costs ~5,000 of them in the LSTM plus 24,000 in
// the output softmax. This one is plain arithmetic (2^x split into a whole part, set directly in the float's
// exponent bits, and a short polynomial for the rest), so the compiler turns the loops into SIMD. Relative error
// about 3e-6 - far below what changes a ranking (the PyTorch equivalence test bounds it at 1e-4).
inline float fastExp(float x)
{
    x = x < -80.f ? -80.f : (x > 80.f ? 80.f : x);
    const float t = x * 1.44269504f;
    const float n = std::floor(t + 0.5f);
    const float f = t - n;
    const float p = 1.f + f * (0.69314718f + f * (0.24022651f + f * (0.05550411f + f * (0.00961813f + f * 0.00133336f))));
    const uint32_t bits = uint32_t(int32_t(n) + 127) << 23;
    float scale;
    std::memcpy(&scale, &bits, 4);
    return p * scale;
}
inline float sigmoid(float v) { return 1.f / (1.f + fastExp(-v)); }
inline float fastTanh(float v) { return 2.f * sigmoid(2.f * v) - 1.f; }

// One LSTM cell update over `H` units; gates hold W_ih x + W_hh h (before bias) in order input, forget, cell, output.
SWKB_CLONES void lstmCell(const float *gates, const float *bias, float *c, float *hfull, uint32_t H)
{
    for (uint32_t j = 0; j < H; ++j) {
        const float i = sigmoid(gates[j] + bias[j]);
        const float fg = sigmoid(gates[H + j] + bias[H + j]);
        const float g = fastTanh(gates[2 * H + j] + bias[2 * H + j]);
        const float o = sigmoid(gates[3 * H + j] + bias[3 * H + j]);
        c[j] = fg * c[j] + i * g;
        hfull[j] = o * fastTanh(c[j]);
    }
}

// out[t] = exp(out[t] - best) summed; separate so the SIMD clone is chosen at start-up like the dot products.
SWKB_CLONES float sumExp(const float *v, float best, uint32_t n)
{
    float lane[8] = {};
    uint32_t i = 0;
    for (; i + 8 <= n; i += 8)
        for (int k = 0; k < 8; ++k) lane[k] += fastExp(v[i + k] - best);
    float sum = 0.f;
    for (int k = 0; k < 8; ++k) sum += lane[k];
    for (; i < n; ++i) sum += fastExp(v[i] - best);
    return sum;
}
}

void NwpModel::matvec(const Matrix &m, const float *x, float *out, bool add) const
{
    if (m.q) {
        const float xs = quantize(x, xq_.data(), m.cols);
        dotInt8(m.q, m.scale, xq_.data(), xs, out, m.rows, m.cols, add);
    } else dotFloat(m.f, x, out, m.rows, m.cols, add);
}

NwpModel::~NwpModel()
{
    resetStorage();
}

void NwpModel::resetStorage()
{
    vocab_ = 0;
    fileBytes_ = 0;
    data_ = nullptr;
    dataSize_ = 0;
    words_.clear();
    idSlots_.clear();
    layers_.clear();
    v2_ = false;
    normOut_ = nullptr;
    outBias_ = nullptr;
    bias_ = nullptr;
    emb_ = {}; wih_ = {}; whh_ = {}; proj_ = {};
    if (mappedBase_ != nullptr) {
        ::munmap(mappedBase_, mappedLen_);
        mappedBase_ = nullptr;
        mappedLen_ = 0;
    }
    std::vector<uint8_t>().swap(blob_);
}

bool NwpModel::load(const std::string &path)
{
    resetStorage();
    const int fd = ::open(path.c_str(), O_RDONLY);
    if (fd < 0) return false;
    struct stat st{};
    const bool okStat = ::fstat(fd, &st) == 0 && st.st_size >= static_cast<off_t>(kHeader + 8) &&
                        st.st_size <= (64L << 20);
    if (!okStat) { ::close(fd); return false; }
    const bool mapped = loadFromFd(fd, 0, static_cast<size_t>(st.st_size));
    ::close(fd);
    return mapped;
}

bool NwpModel::loadFromFd(int fd, off_t offset, size_t size)
{
    resetStorage();
    if (fd < 0 || offset < 0 || size < kHeader + 8 || size > (64u << 20)) return false;
    const long page = ::sysconf(_SC_PAGESIZE);
    const size_t pageSize = page > 0 ? static_cast<size_t>(page) : 4096u;
    const off_t alignedOffset = offset & ~static_cast<off_t>(pageSize - 1);
    const size_t delta = static_cast<size_t>(offset - alignedOffset);
    const size_t mapLen = delta + size;
    void *base = ::mmap(nullptr, mapLen, PROT_READ, MAP_SHARED, fd, alignedOffset);
    if (base == MAP_FAILED) return false;
    mappedBase_ = base;
    mappedLen_ = mapLen;
    data_ = static_cast<const uint8_t *>(base) + delta;
    dataSize_ = size;
    return parseData();
}

bool NwpModel::loadFromBuffer(const uint8_t *data, size_t size)
{
    resetStorage();
    if (!data || size < kHeader + 8 || size > (64u << 20)) return false;
    blob_.assign(data, data + size);
    data_ = blob_.data();
    dataSize_ = blob_.size();
    return parseData();
}

bool NwpModel::parseData()
{
    const auto fail = [this] {
        resetStorage();
        return false;
    };
    if (!data_ || dataSize_ < kHeader + 8) return fail();
    const bool v2 = std::memcmp(data_, kMagic2, 8) == 0;
    if (!v2 && std::memcmp(data_, kMagic, 8) != 0) return fail();
    const size_t header = v2 ? kHeaderV2 : kHeader;

    uint32_t version, dtype, V, D, H, wordBytes, layerCount = 1;
    float lambda, oov;
    std::memcpy(&version, data_ + 8, 4); std::memcpy(&dtype, data_ + 12, 4);
    if (v2) {
        std::memcpy(&layerCount, data_ + 16, 4);
        std::memcpy(&V, data_ + 20, 4); std::memcpy(&D, data_ + 24, 4); std::memcpy(&H, data_ + 28, 4);
        std::memcpy(&wordBytes, data_ + 32, 4); std::memcpy(&lambda, data_ + 36, 4); std::memcpy(&oov, data_ + 40, 4);
    } else {
        std::memcpy(&V, data_ + 16, 4); std::memcpy(&D, data_ + 20, 4); std::memcpy(&H, data_ + 24, 4);
        std::memcpy(&wordBytes, data_ + 28, 4); std::memcpy(&lambda, data_ + 32, 4); std::memcpy(&oov, data_ + 36, 4);
    }
    if (version != (v2 ? 2u : 1u) || dtype > 1 || V < 4 || V > 262144 || D == 0 || D > 1024 || H == 0 || H > 2048 ||
        wordBytes > (32u << 20) || !std::isfinite(lambda) || !std::isfinite(oov) ||
        (v2 && (layerCount == 0 || layerCount > 4)))
        return fail();

    const bool q8 = dtype == 1;
    const auto matBytes = [&](size_t rows, size_t cols) {
        return q8 ? pad16(rows * cols) + rows * 4 : rows * cols * 4;
    };
    size_t at = header + pad16(wordBytes);
    const size_t embAt = at; at += matBytes(V, D);
    const size_t outBiasAt = at; at += size_t(V) * 4;
    size_t v1wih = 0, v1whh = 0, v1bias = 0, v1proj = 0;
    if (v2) {
        for (uint32_t l = 0; l < layerCount; ++l) {
            at += size_t(D) * 4;                  // RMSNorm weight
            at += matBytes(size_t(4) * H, D);     // W_ih
            at += matBytes(size_t(4) * H, D);     // W_hh
            at += size_t(4) * H * 4;              // bias
            at += matBytes(D, H);                 // projection
        }
        at += size_t(D) * 4;                      // output RMSNorm
    } else {
        v1wih = at; at += matBytes(size_t(4) * H, D);
        v1whh = at; at += matBytes(size_t(4) * H, D);
        v1bias = at; at += size_t(4) * H * 4;
        v1proj = at; at += matBytes(D, H);
    }
    if (at + 8 != dataSize_) return fail();
    uint64_t stored;
    std::memcpy(&stored, data_ + at, 8);
    if (stored != fnv1a(data_, at)) return fail();

    const char *w = reinterpret_cast<const char *>(data_ + header);
    size_t used = wordBytes;
    while (used && w[used - 1] == '\0') --used;
    words_.reserve(V - 3);
    size_t from = 0;
    for (size_t i = 0; i <= used; ++i)
        if (i == used || w[i] == '\n') { words_.emplace_back(w + from, i - from); from = i + 1; }
    if (words_.size() != V - 3) return fail();

    // Open-addressed hash table (power of 2 >= 2 * vocab) pointing into words_.
    size_t cap = 16;
    while (cap < words_.size() * 2) cap <<= 1;
    idSlots_.assign(cap, 0u);
    const uint32_t mask = static_cast<uint32_t>(cap - 1);
    for (uint32_t i = 0; i < words_.size(); ++i) {
        uint32_t slot = fnv1a32(words_[i]) & mask;
        while (idSlots_[slot] != 0u) slot = (slot + 1u) & mask;
        idSlots_[slot] = i + 3u;
    }

    const auto matrix = [&](size_t offset, uint32_t rows, uint32_t cols) {
        Matrix m;
        m.rows = rows; m.cols = cols;
        if (q8) {
            m.q = reinterpret_cast<const int8_t *>(data_ + offset);
            m.scale = reinterpret_cast<const float *>(data_ + offset + pad16(size_t(rows) * cols));
        } else m.f = reinterpret_cast<const float *>(data_ + offset);
        return m;
    };
    vocab_ = V; dim_ = D; hidden_ = H; lambda_ = lambda; oovBonus_ = oov; int8_ = q8; fileBytes_ = dataSize_;
    v2_ = v2;
    emb_ = matrix(embAt, V, D);
    outBias_ = reinterpret_cast<const float *>(data_ + outBiasAt);
    layers_.clear();
    normOut_ = nullptr;
    if (v2) {
        size_t la = outBiasAt + size_t(V) * 4;
        layers_.reserve(layerCount);
        for (uint32_t l = 0; l < layerCount; ++l) {
            Layer layer;
            layer.norm = reinterpret_cast<const float *>(data_ + la); la += size_t(D) * 4;
            layer.wih = matrix(la, 4 * H, D); la += matBytes(size_t(4) * H, D);
            layer.whh = matrix(la, 4 * H, D); la += matBytes(size_t(4) * H, D);
            layer.bias = reinterpret_cast<const float *>(data_ + la); la += size_t(4) * H * 4;
            layer.proj = matrix(la, D, H); la += matBytes(D, H);
            layers_.push_back(layer);
        }
        normOut_ = reinterpret_cast<const float *>(data_ + la);
    } else {
        wih_ = matrix(v1wih, 4 * H, D);
        whh_ = matrix(v1whh, 4 * H, D);
        bias_ = reinterpret_cast<const float *>(data_ + v1bias);
        proj_ = matrix(v1proj, D, H);
    }
    gates_.assign(size_t(4) * H, 0.f); x_.assign(D, 0.f); hfull_.assign(H, 0.f); hnew_.assign(D, 0.f);
    normed_.assign(D, 0.f); xq_.assign(std::max(D, H), 0);
    return true;
}

uint32_t NwpModel::token(std::string_view alpha) const
{
    if (idSlots_.empty() || alpha.empty()) return kUnk;
    const uint32_t mask = static_cast<uint32_t>(idSlots_.size() - 1);
    uint32_t slot = fnv1a32(alpha) & mask;
    while (true) {
        const uint32_t tok = idSlots_[slot];
        if (tok == 0u) return kUnk;
        if (words_[tok - 3u] == alpha) return tok;
        slot = (slot + 1u) & mask;
    }
}

NwpModel::State NwpModel::start() const
{
    State s;
    if (v2_) {
        s.hs.assign(layers_.size(), std::vector<float>(dim_, 0.f));
        s.cs.assign(layers_.size(), std::vector<float>(hidden_, 0.f));
        s.out.assign(dim_, 0.f);
    } else {
        s.h.assign(dim_, 0.f);
        s.c.assign(hidden_, 0.f);
    }
    return s;
}

void NwpModel::embedRow(uint32_t token, float *out) const
{
    if (emb_.q) {
        const int8_t *row = emb_.q + size_t(token) * dim_;
        const float s = emb_.scale[token];
        for (uint32_t i = 0; i < dim_; ++i) out[i] = float(row[i]) * s;
    } else std::memcpy(out, emb_.f + size_t(token) * dim_, size_t(dim_) * 4);
}

void NwpModel::rmsnorm(const float *x, const float *w, float *y) const
{
    float ss = 0.f;
    for (uint32_t d = 0; d < dim_; ++d) ss += x[d] * x[d];
    const float inv = 1.f / std::sqrt(ss / float(dim_) + 1e-5f);
    for (uint32_t d = 0; d < dim_; ++d) y[d] = (x[d] * inv) * w[d];
}

void NwpModel::step(State &s, uint32_t token) const
{
    if (!loaded() || token >= vocab_) return;
    if (v2_) {
        embedRow(token, x_.data());
        for (size_t l = 0; l < layers_.size(); ++l) {
            const Layer &layer = layers_[l];
            rmsnorm(x_.data(), layer.norm, normed_.data());
            matvec(layer.wih, normed_.data(), gates_.data(), false);
            matvec(layer.whh, s.hs[l].data(), gates_.data(), true);
            lstmCell(gates_.data(), layer.bias, s.cs[l].data(), hfull_.data(), hidden_);
            matvec(layer.proj, hfull_.data(), s.hs[l].data(), false);
            for (uint32_t d = 0; d < dim_; ++d) x_[d] += s.hs[l][d];
        }
        rmsnorm(x_.data(), normOut_, s.out.data());
        return;
    }
    // SWKBNWP1: gates = W_ih x + W_hh h + b, in PyTorch's order: input, forget, cell candidate, output.
    if (emb_.q) {
        // The word vector is already whole numbers (int8) with its own scale: use it as it is, no rounding at all.
        const int8_t *row = emb_.q + size_t(token) * dim_;
        for (uint32_t i = 0; i < dim_; ++i) xq_[i] = row[i];
        dotInt8(wih_.q, wih_.scale, xq_.data(), emb_.scale[token], gates_.data(), wih_.rows, wih_.cols, false);
    } else {
        embedRow(token, x_.data());
        matvec(wih_, x_.data(), gates_.data(), false);
    }
    matvec(whh_, s.h.data(), gates_.data(), true);
    lstmCell(gates_.data(), bias_, s.c.data(), hfull_.data(), hidden_);
    // The projection squeezes the hidden layer to `dim` numbers; the output layer then reuses the word vectors.
    matvec(proj_, hfull_.data(), s.h.data(), false);
}

void NwpModel::logProbs(const State &s, std::vector<float> &out) const
{
    out.resize(vocab_);
    const float *vec = v2_ ? s.out.data() : s.h.data();
    if (emb_.q) {
        const float xs = quantize(vec, xq_.data(), dim_);
        dotInt8(emb_.q, emb_.scale, xq_.data(), xs, out.data(), vocab_, dim_, false);
    }
    else dotFloat(emb_.f, vec, out.data(), vocab_, dim_, false);
    float best = -INFINITY;
    for (uint32_t t = 0; t < vocab_; ++t) { out[t] += outBias_[t]; best = std::max(best, out[t]); }
    // WHY float exp: one per vocabulary word per sentence state; float precision is far finer than the ranking needs.
    const float logZ = best + std::log(sumExp(out.data(), best, vocab_));
    for (uint32_t t = 0; t < vocab_; ++t) out[t] -= logZ;
}

} // namespace swipekb
