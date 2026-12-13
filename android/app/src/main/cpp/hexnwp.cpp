#include <android/asset_manager_jni.h>
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>

#include "nwp_model.hpp"

namespace {

jclass cachedStringClass(JNIEnv *env) {
    static std::atomic<jclass> cls{nullptr};
    jclass c = cls.load(std::memory_order_acquire);
    if (c) return c;
    jclass local = env->FindClass("java/lang/String");
    if (!local) return nullptr;
    auto global = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (!global) return nullptr;
    jclass expected = nullptr;
    if (!cls.compare_exchange_strong(expected, global, std::memory_order_acq_rel)) {
        env->DeleteGlobalRef(global);
        return expected;
    }
    return global;
}

bool hasNonAscii(std::string_view s) {
    for (unsigned char c : s) {
        if (c >= 0x80) return true;
    }
    return false;
}

// Appends Spanish accented UTF-8 letters (á é í ó ú ü ñ and uppercase) folded to ASCII base letters into [out].
void appendFoldedSpanishUtf8(std::string_view s, std::string &out) {
    for (size_t i = 0; i < s.size(); ++i) {
        unsigned char b0 = static_cast<unsigned char>(s[i]);
        if (b0 < 0x80) {
            out.push_back(static_cast<char>(b0 >= 'A' && b0 <= 'Z' ? b0 + 32 : b0));
            continue;
        }
        if (b0 == 0xC3 && i + 1 < s.size()) {
            unsigned char b1 = static_cast<unsigned char>(s[i + 1]);
            char mapped = 0;
            switch (b1) {
                case 0xA1: case 0x81: case 0xA0: case 0x80: case 0xA4: case 0x84: mapped = 'a'; break;
                case 0xA9: case 0x89: case 0xA8: case 0x88: case 0xAB: case 0x8B: mapped = 'e'; break;
                case 0xAD: case 0x8D: case 0xAC: case 0x8C: case 0xAF: case 0x8F: mapped = 'i'; break;
                case 0xB3: case 0x93: case 0xB2: case 0x92: case 0xB6: case 0x96: mapped = 'o'; break;
                case 0xBA: case 0x9A: case 0xB9: case 0x99: case 0xBC: case 0x9C: mapped = 'u'; break;
                case 0xB1: case 0x91: mapped = 'n'; break;
                default: break;
            }
            if (mapped != 0) {
                out.push_back(mapped);
                ++i;
                continue;
            }
        }
        out.push_back(static_cast<char>(b0));
    }
}

std::string foldSpanishUtf8(std::string_view s) {
    std::string out;
    out.reserve(s.size());
    appendFoldedSpanishUtf8(s, out);
    return out;
}

bool startsWith(std::string_view str, std::string_view prefix) {
    return str.size() >= prefix.size() && str.compare(0, prefix.size(), prefix) == 0;
}

size_t bucketFor(std::string_view folded) {
    if (folded.empty()) return 26;
    const unsigned char c = static_cast<unsigned char>(folded[0]);
    return (c >= 'a' && c <= 'z') ? size_t(c - 'a') : 26;
}

void copyVec(const std::vector<float> &src, std::vector<float> &dst) {
    if (dst.size() != src.size()) dst.resize(src.size());
    if (!src.empty()) std::memcpy(dst.data(), src.data(), src.size() * sizeof(float));
}

void copyState(const swipekb::NwpModel::State &src, swipekb::NwpModel::State &dst) {
    copyVec(src.h, dst.h);
    copyVec(src.c, dst.c);
    if (dst.hs.size() != src.hs.size()) dst.hs.resize(src.hs.size());
    for (size_t i = 0; i < src.hs.size(); ++i) copyVec(src.hs[i], dst.hs[i]);
    if (dst.cs.size() != src.cs.size()) dst.cs.resize(src.cs.size());
    for (size_t i = 0; i < src.cs.size(); ++i) copyVec(src.cs[i], dst.cs[i]);
    copyVec(src.out, dst.out);
}

struct NwpHandle {
    std::mutex lock;
    swipekb::NwpModel model;
    // Flat contiguous buffer + offsets for folded vocabulary words (~600 KB vs ~2 MB for 50k std::string allocations).
    std::string foldedBuf;
    std::vector<uint32_t> foldedOff;
    // 27-bucket index by first folded character ('a'..'z' plus non-ASCII/other), preserving ascending token order.
    std::array<uint32_t, 28> bucketOff{};
    std::vector<uint32_t> bucketTokens;
    swipekb::NwpModel::State zeroState;
    swipekb::NwpModel::State state;
    swipekb::NwpModel::State scratchState;
    std::vector<uint32_t> cachedSeq;
    std::vector<float> logp;
    std::vector<float> scratchLogp;
    bool logpValid = false;

    std::string_view foldedWord(uint32_t idx) const {
        const uint32_t from = foldedOff[idx];
        return std::string_view(foldedBuf.data() + from, foldedOff[idx + 1] - from);
    }

    void initAfterLoad() {
        uint32_t n = model.vocabSize() > 3 ? model.vocabSize() - 3 : 0;
        foldedOff.clear();
        foldedOff.reserve(size_t(n) + 1);
        foldedBuf.clear();
        foldedBuf.reserve(size_t(n) * 9);
        std::array<uint32_t, 27> counts{};
        for (uint32_t i = 0; i < n; ++i) {
            const uint32_t start = static_cast<uint32_t>(foldedBuf.size());
            foldedOff.push_back(start);
            appendFoldedSpanishUtf8(model.word(i + 3), foldedBuf);
            std::string_view folded(foldedBuf.data() + start, foldedBuf.size() - start);
            counts[bucketFor(folded)]++;
        }
        foldedOff.push_back(static_cast<uint32_t>(foldedBuf.size()));
        foldedBuf.shrink_to_fit();

        bucketOff[0] = 0;
        for (size_t b = 0; b < 27; ++b) bucketOff[b + 1] = bucketOff[b] + counts[b];
        bucketTokens.resize(n);
        std::array<uint32_t, 28> cursor = bucketOff;
        for (uint32_t i = 0; i < n; ++i) {
            const size_t b = bucketFor(foldedWord(i));
            bucketTokens[cursor[b]++] = i + 3u;
        }

        zeroState = model.start();
        state = model.start();
        scratchState = model.start();
        scratchLogp.reserve(model.vocabSize());
        cachedSeq.clear();
        logp.clear();
        logpValid = false;
    }

    std::vector<uint32_t> buildSeq(const std::vector<std::string> &ctx) const {
        constexpr size_t kMaxCtx = 20;
        size_t offset = ctx.size() > kMaxCtx ? ctx.size() - kMaxCtx : 0;
        std::vector<uint32_t> seq;
        seq.reserve(kMaxCtx + 1);
        if (ctx.size() - offset < kMaxCtx) seq.push_back(swipekb::NwpModel::kBos);
        for (size_t i = offset; i < ctx.size(); ++i) {
            if (!ctx[i].empty()) seq.push_back(model.token(ctx[i]));
        }
        return seq;
    }

    // Advances or resets the LSTM state incrementally for the context sequence (capped at 20 words).
    void prepareLocked(const std::vector<std::string> &ctx) {
        auto seq = buildSeq(ctx);
        bool extends = cachedSeq.size() <= seq.size() &&
                       std::equal(cachedSeq.begin(), cachedSeq.end(), seq.begin());
        if (!extends) {
            copyState(zeroState, state);
            cachedSeq.clear();
            logpValid = false;
        }
        if (cachedSeq.size() != seq.size() || !logpValid) {
            for (size_t i = cachedSeq.size(); i < seq.size(); ++i) {
                model.step(state, seq[i]);
            }
            cachedSeq = std::move(seq);
            model.logProbs(state, logp);
            logpValid = true;
        }
    }

    // Runs 1-2 word probes (such as spanishSmartSplit) in scratch buffers so the sentence LSTM cache stays intact.
    const std::vector<float> &prepareForReadLocked(const std::vector<std::string> &ctx) {
        auto seq = buildSeq(ctx);
        bool extends = cachedSeq.size() <= seq.size() &&
                       std::equal(cachedSeq.begin(), cachedSeq.end(), seq.begin());
        if (extends) {
            if (cachedSeq.size() != seq.size() || !logpValid) {
                for (size_t i = cachedSeq.size(); i < seq.size(); ++i) {
                    model.step(state, seq[i]);
                }
                cachedSeq = std::move(seq);
                model.logProbs(state, logp);
                logpValid = true;
            }
            return logp;
        }
        if (seq.size() <= 2 && cachedSeq.size() > 2) {
            copyState(zeroState, scratchState);
            for (uint32_t tok : seq) model.step(scratchState, tok);
            model.logProbs(scratchState, scratchLogp);
            return scratchLogp;
        }
        copyState(zeroState, state);
        cachedSeq.clear();
        logpValid = false;
        for (uint32_t tok : seq) model.step(state, tok);
        cachedSeq = std::move(seq);
        model.logProbs(state, logp);
        logpValid = true;
        return logp;
    }
};

std::string jstringToUtf8(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

std::vector<std::string> jarrayToStrings(JNIEnv *env, jobjectArray arr) {
    std::vector<std::string> out;
    if (!arr) return out;
    jsize n = env->GetArrayLength(arr);
    out.reserve(size_t(n));
    for (jsize i = 0; i < n; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
        out.push_back(jstringToUtf8(env, item));
        if (item) env->DeleteLocalRef(item);
    }
    return out;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_typing_NativeNeuralLm_nativeLoadAsset(JNIEnv *env, jclass, jobject assetManager, jstring assetPath) {
    if (!assetManager || !assetPath) return 0;
    AAssetManager *mgr = AAssetManager_fromJava(env, assetManager);
    if (!mgr) return 0;
    std::string path = jstringToUtf8(env, assetPath);
    if (path.empty()) return 0;
    AAsset *asset = AAssetManager_open(mgr, path.c_str(), AASSET_MODE_UNKNOWN);
    if (!asset) return 0;
    bool ok = false;
    auto *handle = new NwpHandle();
    // Uncompressed APK assets (noCompress += "bin") map directly as clean, OS-reclaimable file pages.
    off_t offset = 0;
    off_t fdLen = 0;
    int fd = AAsset_openFileDescriptor(asset, &offset, &fdLen);
    if (fd >= 0) {
        if (fdLen > 0) {
            ok = handle->model.loadFromFd(fd, offset, static_cast<size_t>(fdLen));
        }
        ::close(fd);
    }
    if (!ok) {
        const void *buf = AAsset_getBuffer(asset);
        off_t len = AAsset_getLength(asset);
        if (buf && len > 0) {
            ok = handle->model.loadFromBuffer(static_cast<const uint8_t *>(buf), static_cast<size_t>(len));
        }
    }
    AAsset_close(asset);
    if (!ok) {
        delete handle;
        return 0;
    }
    handle->initAfterLoad();
    return reinterpret_cast<jlong>(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_typing_NativeNeuralLm_nativeLoadFile(JNIEnv *env, jclass, jstring filePath) {
    std::string path = jstringToUtf8(env, filePath);
    if (path.empty()) return 0;
    auto *handle = new NwpHandle();
    if (!handle->model.load(path)) {
        delete handle;
        return 0;
    }
    handle->initAfterLoad();
    return reinterpret_cast<jlong>(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_typing_NativeNeuralLm_nativeClose(JNIEnv *, jclass, jlong handlePtr) {
    if (handlePtr == 0) return;
    auto *handle = reinterpret_cast<NwpHandle *>(handlePtr);
    delete handle;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_ly_anoma_hex_typing_NativeNeuralLm_nativePredict(JNIEnv *env, jclass, jlong handlePtr, jobjectArray contextWords,
                                                      jstring prefixStr, jint limit) {
    jclass stringClass = cachedStringClass(env);
    auto empty = [&]() -> jobjectArray {
        return stringClass ? env->NewObjectArray(0, stringClass, nullptr) : nullptr;
    };
    if (handlePtr == 0 || limit <= 0 || !stringClass) return empty();
    auto *handle = reinterpret_cast<NwpHandle *>(handlePtr);
    auto ctx = jarrayToStrings(env, contextWords);
    std::string prefix = jstringToUtf8(env, prefixStr);
    size_t k = static_cast<size_t>(std::min<jint>(limit, 32));

    std::vector<std::string> results;
    {
        std::lock_guard<std::mutex> guard(handle->lock);
        if (!handle->model.loaded()) return empty();
        const auto &logp = handle->prepareForReadLocked(ctx);

        const uint32_t V = handle->model.vocabSize();
        const bool checkPrefix = !prefix.empty();
        const bool exactPrefix = checkPrefix && hasNonAscii(prefix);
        const std::string foldedPrefix = checkPrefix ? foldSpanishUtf8(prefix) : std::string();

        // Min-heap of top k (score, token) pairs.
        std::vector<std::pair<float, uint32_t>> heap;
        heap.reserve(k + 1);
        const auto worse = [](const std::pair<float, uint32_t> &a, const std::pair<float, uint32_t> &b) {
            return a.first > b.first;
        };

        if (checkPrefix) {
            const size_t bucket = bucketFor(foldedPrefix);
            const uint32_t begin = handle->bucketOff[bucket];
            const uint32_t end = handle->bucketOff[bucket + 1];
            for (uint32_t idx = begin; idx < end; ++idx) {
                const uint32_t t = handle->bucketTokens[idx];
                if (heap.size() == k && logp[t] <= heap.front().first) continue;
                const std::string_view w = handle->model.word(t);
                if (w == prefix) continue;
                if (exactPrefix) {
                    if (!startsWith(w, prefix)) continue;
                } else {
                    if (!startsWith(handle->foldedWord(t - 3), foldedPrefix)) continue;
                }
                if (heap.size() == k) {
                    std::pop_heap(heap.begin(), heap.end(), worse);
                    heap.pop_back();
                }
                heap.emplace_back(logp[t], t);
                std::push_heap(heap.begin(), heap.end(), worse);
            }
        } else {
            for (uint32_t t = 3; t < V; ++t) {
                if (heap.size() == k && logp[t] <= heap.front().first) continue;
                if (heap.size() == k) {
                    std::pop_heap(heap.begin(), heap.end(), worse);
                    heap.pop_back();
                }
                heap.emplace_back(logp[t], t);
                std::push_heap(heap.begin(), heap.end(), worse);
            }
        }
        std::sort(heap.begin(), heap.end(), [](const auto &a, const auto &b) {
            return a.first > b.first;
        });
        results.reserve(heap.size());
        for (const auto &entry : heap) {
            const std::string_view w = handle->model.word(entry.second);
            results.emplace_back(w.data(), w.size());
        }
    }

    jobjectArray out = env->NewObjectArray(static_cast<jsize>(results.size()), stringClass, nullptr);
    if (!out) return nullptr;
    for (size_t i = 0; i < results.size(); ++i) {
        jstring js = env->NewStringUTF(results[i].c_str());
        env->SetObjectArrayElement(out, static_cast<jsize>(i), js);
        env->DeleteLocalRef(js);
    }
    return out;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_ly_anoma_hex_typing_NativeNeuralLm_nativeScoreWords(JNIEnv *env, jclass, jlong handlePtr, jobjectArray contextWords,
                                                         jobjectArray candidates) {
    if (!candidates) return nullptr;
    jsize n = env->GetArrayLength(candidates);
    jfloatArray out = env->NewFloatArray(n);
    if (!out) return nullptr;
    std::vector<float> scores(size_t(n), std::numeric_limits<float>::quiet_NaN());
    if (handlePtr != 0 && n > 0) {
        auto *handle = reinterpret_cast<NwpHandle *>(handlePtr);
        auto ctx = jarrayToStrings(env, contextWords);
        auto words = jarrayToStrings(env, candidates);
        std::lock_guard<std::mutex> guard(handle->lock);
        if (handle->model.loaded()) {
            const auto &logp = handle->prepareForReadLocked(ctx);
            for (jsize i = 0; i < n; ++i) {
                uint32_t tok = handle->model.token(words[size_t(i)]);
                if (tok >= 3 && tok < logp.size()) {
                    scores[size_t(i)] = logp[tok];
                }
            }
        }
    }
    env->SetFloatArrayRegion(out, 0, n, scores.data());
    return out;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_ly_anoma_hex_typing_NativeNeuralLm_nativeScoreReplacements(
    JNIEnv *env, jclass, jlong handlePtr, jobjectArray contextWords, jobjectArray wordsArr, jstring nextWordStr) {
    if (!wordsArr) return nullptr;
    jsize n = env->GetArrayLength(wordsArr);
    jfloatArray out = env->NewFloatArray(n * 2);
    if (!out) return nullptr;
    std::vector<float> scores(size_t(n) * 2, std::numeric_limits<float>::quiet_NaN());
    if (handlePtr != 0 && n > 0) {
        auto *handle = reinterpret_cast<NwpHandle *>(handlePtr);
        auto ctx = jarrayToStrings(env, contextWords);
        auto words = jarrayToStrings(env, wordsArr);
        std::string nextWord = jstringToUtf8(env, nextWordStr);
        std::lock_guard<std::mutex> guard(handle->lock);
        if (handle->model.loaded()) {
            handle->prepareLocked(ctx);
            std::vector<uint32_t> toks(size_t(n), swipekb::NwpModel::kUnk);
            bool anyCandidateKnown = false;
            for (jsize i = 0; i < n; ++i) {
                uint32_t tok = handle->model.token(words[size_t(i)]);
                toks[size_t(i)] = tok;
                if (tok >= 3 && tok < handle->logp.size()) {
                    scores[size_t(i)] = handle->logp[tok];
                    if (i > 0) anyCandidateKnown = true;
                }
            }
            const uint32_t nextTok = nextWord.empty() ? swipekb::NwpModel::kUnk : handle->model.token(nextWord);
            const bool literalKnown = toks[0] >= 3 && toks[0] < handle->logp.size();
            if (literalKnown && nextTok >= 3 && nextTok < handle->model.vocabSize() &&
                (n == 1 || anyCandidateKnown)) {
                // Evaluate P(next | ctx, word_i) from the cached ctx snapshot without evicting cachedSeq.
                for (jsize i = 0; i < n; ++i) {
                    if (toks[size_t(i)] < 3 || toks[size_t(i)] >= handle->logp.size()) continue;
                    copyState(handle->state, handle->scratchState);
                    handle->model.step(handle->scratchState, toks[size_t(i)]);
                    handle->model.logProbs(handle->scratchState, handle->scratchLogp);
                    if (nextTok < handle->scratchLogp.size()) {
                        scores[size_t(n) + size_t(i)] = handle->scratchLogp[nextTok];
                    }
                }
            }
        }
    }
    env->SetFloatArrayRegion(out, 0, n * 2, scores.data());
    return out;
}
