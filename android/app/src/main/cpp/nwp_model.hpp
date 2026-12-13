// SPDX-FileCopyrightText: 2026 Destin Moss <https://youcoded.ai>
//
// SPDX-License-Identifier: MIT

// swipekb next-word neural model (NWP LM): a one- or two-layer LSTM with a projection and tied word vectors, the
// size class of Google's published Gboard next-word models (arXiv 2305.18465). Plain C++ - no ML runtime.
// Reads SWKBNWP1 (one layer) and SWKBNWP2 (N residual layers with RMSNorm).
//
// WHY this exists next to the n-gram: a 3-gram only sees the two previous words ("I have" -> any verb), the
// LSTM carries the whole sentence in its state ("yesterday we ... " -> past tense, "she and her sisters" ->
// plural). The file is produced by scripts/lm/nwp/export.py; its layout is documented there.
//
// One instance is single-threaded: step() and logits() reuse scratch buffers.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <sys/types.h>
#include <vector>

namespace swipekb {

class NwpModel {
public:
    static constexpr uint32_t kUnk = 0, kBos = 1, kEos = 2;   // token numbers; words start at 3

    NwpModel() = default;
    ~NwpModel();
    NwpModel(const NwpModel &) = delete;
    NwpModel &operator=(const NwpModel &) = delete;

    struct State {
        // SWKBNWP1
        std::vector<float> h, c;   // h: projected output (dim), c: cell (hidden)
        // SWKBNWP2: one projected hidden and one cell per layer, plus the final normalized vector.
        std::vector<std::vector<float>> hs, cs;
        std::vector<float> out;
    };

    // Maps and verifies the whole file (magic, version, exact size, checksum). False, and stays unloaded,
    // when it is missing, truncated, damaged or from another version.
    bool load(const std::string &path);
    // Maps and verifies a slice of an open file descriptor (e.g. uncompressed APK asset via AAsset_openFileDescriptor),
    // keeping weight bytes as clean, OS-reclaimable file pages instead of private dirty native heap.
    bool loadFromFd(int fd, off_t offset, size_t size);
    // Verifies and loads from an already-read byte buffer (fallback when the asset is compressed).
    bool loadFromBuffer(const uint8_t *data, size_t size);
    bool loaded() const { return vocab_ != 0; }
    size_t fileBytes() const { return fileBytes_; }
    uint32_t vocabSize() const { return vocab_; }     // including the three special tokens
    uint32_t dim() const { return dim_; }
    uint32_t hidden() const { return hidden_; }
    // How much to trust the model against the n-gram, and the score bonus of words the model lacks (log10);
    // tuned per language when the file is written.
    float lambda() const { return lambda_; }
    float oovBonus() const { return oovBonus_; }

    // Token of a letters-only word; kUnk when the model does not list it.
    uint32_t token(std::string_view alpha) const;
    // The letters-only word of a token >= 3 (view into the mapped/buffered file; not null-terminated).
    std::string_view word(uint32_t token) const { return words_[token - 3]; }

    State start() const;                          // all zeros: nothing read yet
    void step(State &s, uint32_t token) const;    // read one token (the input word)
    // Scores of every token as the next one: out[t] = natural-log probability (log-softmax), size vocabSize().
    void logProbs(const State &s, std::vector<float> &out) const;

private:
    void resetStorage();
    bool parseData();
    struct Matrix {
        const int8_t *q = nullptr;     // int8 rows (null when the file stores float)
        const float *f = nullptr;      // float rows (null when int8)
        const float *scale = nullptr;  // per-row scale for int8
        uint32_t rows = 0, cols = 0;
    };
    struct Layer {
        Matrix wih, whh, proj;
        const float *bias = nullptr;
        const float *norm = nullptr;
    };
    void matvec(const Matrix &m, const float *x, float *out, bool add) const;
    void embedRow(uint32_t token, float *out) const;
    void rmsnorm(const float *x, const float *w, float *y) const;

    void *mappedBase_ = nullptr;
    size_t mappedLen_ = 0;
    std::vector<uint8_t> blob_;
    const uint8_t *data_ = nullptr;
    size_t dataSize_ = 0;
    size_t fileBytes_ = 0;
    uint32_t vocab_ = 0, dim_ = 0, hidden_ = 0;
    float lambda_ = 0.5f, oovBonus_ = 0.f;
    bool int8_ = false;
    bool v2_ = false;
    Matrix emb_, wih_, whh_, proj_;
    const float *outBias_ = nullptr, *bias_ = nullptr;
    std::vector<Layer> layers_;
    const float *normOut_ = nullptr;
    std::vector<std::string_view> words_;
    // Compact open-addressed hash table (0 = empty, else token >= 3) replacing std::unordered_map to avoid ~2 MB of heap nodes.
    std::vector<uint32_t> idSlots_;
    mutable std::vector<float> gates_, x_, hfull_, hnew_, normed_;
    mutable std::vector<int16_t> xq_;   // the vector being multiplied, rounded to whole numbers (int8 files)
};

} // namespace swipekb
