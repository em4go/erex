#include <jni.h>
#include <sched.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#include "tinyasr.h"

// Labs › Fast Spanish dictation (TinyASR): Telegram's INT4 Zipformer model through libtinyasr.a,
// on the CPU only, with runtime ARM64 SIMD dispatch (i8mm -> dotprod -> NEON). The library is loaded
// only while that lab switch is on and a verified model file exists.

// The dictation the person discarded (✕, or Home's Cancel), by MicCapture's job number.
// tinyasr.h has no abort callback, so decode() feeds PCM in 0.5 s chunks and checks this between calls.
static std::atomic<jlong> abandoned{-1};

static jlong core_bits(const cpu_set_t &set) {
    jlong bits = 0;
    for (int core = 0; core < 64; ++core) if (CPU_ISSET(core, &set)) bits |= static_cast<jlong>(1) << core;
    return bits;
}

static jlong usable_fast_mask(jlong fast, int threads) {
    if (fast == 0 || gettid() == getpid()) return 0;
    cpu_set_t allowed;
    if (sched_getaffinity(0, sizeof(allowed), &allowed) != 0) return 0;
    jlong usable = 0;
    int cores = 0;
    cpu_set_t wanted;
    CPU_ZERO(&wanted);
    for (int core = 0; core < 64; ++core) {
        const jlong bit = static_cast<jlong>(1) << core;
        if (fast & bit) { usable |= bit; ++cores; CPU_SET(core, &wanted); }
    }
    if (cores < threads) return 0;
    bool pinned = sched_setaffinity(0, sizeof(wanted), &wanted) == 0;
    cpu_set_t got;
    if (pinned) pinned = sched_getaffinity(0, sizeof(got), &got) == 0 && core_bits(got) == usable;
    sched_setaffinity(0, sizeof(allowed), &allowed);
    return pinned ? usable : 0;
}

static int unpinned_threads(int threads) {
    cpu_set_t mine;
    if (sched_getaffinity(0, sizeof(mine), &mine) != 0) return threads;
    const int cores = CPU_COUNT(&mine);
    return cores > 0 ? std::min(threads, cores) : threads;
}

// Temporarily pins the calling worker thread (and any threads spawned during its scope) to [mask],
// restoring its original affinity on exit. Never mutates the Android UI/main thread's affinity.
struct AffinityGuard {
    cpu_set_t saved{};
    bool active = false;
    explicit AffinityGuard(jlong mask) {
        if (mask == 0 || gettid() == getpid()) return;
        if (sched_getaffinity(0, sizeof(saved), &saved) != 0) return;
        cpu_set_t wanted;
        CPU_ZERO(&wanted);
        for (int core = 0; core < 64; ++core) {
            if (mask & (static_cast<jlong>(1) << core)) CPU_SET(core, &wanted);
        }
        if (sched_setaffinity(0, sizeof(wanted), &wanted) == 0) active = true;
    }
    ~AffinityGuard() {
        if (active) sched_setaffinity(0, sizeof(saved), &saved);
    }
};

// Reusable C++ thread pool supplied to tinyasr via tinyasr_set_parallel_for, avoiding Rust's
// std::thread::Builder::name -> prctl(PR_SET_NAME) import forbidden by check-imports.cmake.
struct TinyAsrPool {
    std::mutex call_mu;
    std::mutex mu;
    std::condition_variable cv;
    std::condition_variable cv_done;
    std::vector<std::thread> workers;
    tinyasr_task cur_task = nullptr;
    void *cur_ctx = nullptr;
    size_t cur_n = 0;
    std::atomic<size_t> next_idx{0};
    uint64_t epoch = 0;
    size_t active_workers = 0;
    bool stop = false;

    TinyAsrPool(int threads, jlong mask) {
        if (threads <= 1) return;
        // Workers spawned inside AffinityGuard inherit the performance-core affinity mask.
        AffinityGuard pin(mask);
        workers.reserve(static_cast<size_t>(threads - 1));
        for (int i = 1; i < threads; ++i) {
            workers.emplace_back([this] { worker_loop(); });
        }
    }

    ~TinyAsrPool() {
        {
            std::lock_guard<std::mutex> lock(mu);
            stop = true;
            ++epoch;
        }
        cv.notify_all();
        for (auto &w : workers) {
            if (w.joinable()) w.join();
        }
    }

    void worker_loop() {
        uint64_t seen = 0;
        for (;;) {
            tinyasr_task t = nullptr;
            void *c = nullptr;
            size_t count = 0;
            {
                std::unique_lock<std::mutex> lock(mu);
                cv.wait(lock, [&] { return stop || epoch != seen; });
                if (stop) return;
                seen = epoch;
                t = cur_task;
                c = cur_ctx;
                count = cur_n;
            }
            for (;;) {
                const size_t i = next_idx.fetch_add(1, std::memory_order_relaxed);
                if (i >= count) break;
                t(c, i);
            }
            {
                std::lock_guard<std::mutex> lock(mu);
                if (--active_workers == 0) cv_done.notify_one();
            }
        }
    }

    void run(size_t n, tinyasr_task task, void *ctx) {
        if (!task || n == 0) return;
        if (n == 1 || workers.empty()) {
            for (size_t i = 0; i < n; ++i) task(ctx, i);
            return;
        }
        std::lock_guard<std::mutex> call_lock(call_mu);
        {
            std::lock_guard<std::mutex> lock(mu);
            cur_task = task;
            cur_ctx = ctx;
            cur_n = n;
            next_idx.store(0, std::memory_order_relaxed);
            active_workers = workers.size();
            ++epoch;
        }
        cv.notify_all();
        for (;;) {
            const size_t i = next_idx.fetch_add(1, std::memory_order_relaxed);
            if (i >= n) break;
            task(ctx, i);
        }
        std::unique_lock<std::mutex> lock(mu);
        cv_done.wait(lock, [&] { return active_workers == 0; });
    }
};

static void run_parallel_for(void *user, size_t n, tinyasr_task task, void *ctx) {
    static_cast<TinyAsrPool *>(user)->run(n, task, ctx);
}

// Fast-core affinity masks and reusable pools kept per loaded model, matching hexspeech.cpp and hexenglish.cpp.
struct ModelState {
    jlong mask = 0;
    std::unique_ptr<TinyAsrPool> pool;
};

static std::mutex models_lock;
static std::unordered_map<tinyasr_models *, ModelState> models_map;

static bool hex_digit(char c, uint8_t &out) {
    if (c >= '0' && c <= '9') { out = static_cast<uint8_t>(c - '0'); return true; }
    if (c >= 'a' && c <= 'f') { out = static_cast<uint8_t>(10 + c - 'a'); return true; }
    if (c >= 'A' && c <= 'F') { out = static_cast<uint8_t>(10 + c - 'A'); return true; }
    return false;
}

// Parses a JSON string starting at *p == '"', advancing *p past the closing '"'.
static bool parse_json_string(const char *&p, std::string &out) {
    if (*p != '"') return false;
    ++p;
    out.clear();
    while (*p != '\0') {
        const char c = *p++;
        if (c == '"') return true;
        if (c != '\\') {
            out.push_back(c);
            continue;
        }
        if (*p == '\0') return false;
        const char esc = *p++;
        switch (esc) {
            case '"': out.push_back('"'); break;
            case '\\': out.push_back('\\'); break;
            case '/': out.push_back('/'); break;
            case 'b': out.push_back('\b'); break;
            case 'f': out.push_back('\f'); break;
            case 'n': out.push_back('\n'); break;
            case 'r': out.push_back('\r'); break;
            case 't': out.push_back('\t'); break;
            case 'u': {
                uint8_t h0, h1, h2, h3;
                if (hex_digit(p[0], h0) && hex_digit(p[1], h1) && hex_digit(p[2], h2) && hex_digit(p[3], h3)) {
                    const uint32_t cp = (static_cast<uint32_t>(h0) << 12) |
                                        (static_cast<uint32_t>(h1) << 8) |
                                        (static_cast<uint32_t>(h2) << 4) |
                                        static_cast<uint32_t>(h3);
                    p += 4;
                    if (cp < 0x80) {
                        out.push_back(static_cast<char>(cp));
                    } else if (cp < 0x800) {
                        out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
                        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
                    } else {
                        out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
                        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
                        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
                    }
                } else {
                    return false;
                }
                break;
            }
            default: out.push_back(esc); break;
        }
    }
    return false;
}

static void skip_ws(const char *&p) {
    while (*p == ' ' || *p == '\t' || *p == '\n' || *p == '\r') ++p;
}

// Appends words from tinyasr_file_next()'s JSON array:
// [{"text":"Hola,","start":0.12,"end":0.45},{"text":"mundo.","start":0.50,"end":0.90,"join":true}]
static void append_words_json(const char *json, std::string &out) {
    if (!json) return;
    const char *p = json;
    std::string key;
    std::string word;
    std::string ignored;
    while (*p != '\0') {
        skip_ws(p);
        if (*p == '{') {
            ++p;
            word.clear();
            bool has_text = false;
            bool join = false;
            while (*p != '\0') {
                skip_ws(p);
                if (*p == '}') { ++p; break; }
                if (*p == ',') { ++p; continue; }
                if (*p == '"') {
                    if (!parse_json_string(p, key)) return;
                    skip_ws(p);
                    if (*p == ':') ++p;
                    skip_ws(p);
                    if (key == "text" && *p == '"') {
                        if (!parse_json_string(p, word)) return;
                        has_text = true;
                    } else if (key == "join") {
                        if (std::strncmp(p, "true", 4) == 0) { join = true; p += 4; }
                        else if (std::strncmp(p, "false", 5) == 0) { join = false; p += 5; }
                    } else if (*p == '"') {
                        if (!parse_json_string(p, ignored)) return;
                    } else {
                        while (*p != '\0' && *p != ',' && *p != '}') ++p;
                    }
                } else {
                    ++p;
                }
            }
            if (has_text && !word.empty()) {
                if (!out.empty() && !join && out.back() != ' ' && out.back() != '\n') {
                    out.push_back(' ');
                }
                out += word;
            }
        } else {
            ++p;
        }
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_TinyAsr_load(JNIEnv *env, jobject, jstring modelFile, jstring vadFile,
                                      jint threads, jlong fastCores) {
    try {
        if (!modelFile || !vadFile) return 0;
        const char *modelPath = env->GetStringUTFChars(modelFile, nullptr);
        if (!modelPath) return 0;
        const char *vadPath = env->GetStringUTFChars(vadFile, nullptr);
        if (!vadPath) {
            env->ReleaseStringUTFChars(modelFile, modelPath);
            return 0;
        }
        int n_threads = std::clamp<int>(threads, 1, 4);
        const jlong mask = usable_fast_mask(fastCores, n_threads);
        if (mask == 0) n_threads = unpinned_threads(n_threads);
        char err[512] = {};
        tinyasr_models *m = nullptr;
        std::unique_ptr<TinyAsrPool> pool;
        {
            AffinityGuard pin(mask);
            m = tinyasr_load_file(modelPath, vadPath, err, sizeof(err));
            if (m && n_threads > 1) {
                pool = std::make_unique<TinyAsrPool>(n_threads, mask);
                tinyasr_set_parallel_for(m, run_parallel_for, pool.get(), static_cast<uint32_t>(n_threads));
            }
        }
        env->ReleaseStringUTFChars(vadFile, vadPath);
        env->ReleaseStringUTFChars(modelFile, modelPath);
        if (!m) return 0;
        {
            std::lock_guard<std::mutex> hold(models_lock);
            models_map.emplace(m, ModelState{mask, std::move(pool)});
        }
        return reinterpret_cast<jlong>(m);
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_TinyAsr_free(JNIEnv *, jobject, jlong handle) {
    try {
        auto m = reinterpret_cast<tinyasr_models *>(handle);
        if (!m) return;
        ModelState state;
        {
            std::lock_guard<std::mutex> hold(models_lock);
            auto found = models_map.find(m);
            if (found != models_map.end()) {
                state = std::move(found->second);
                models_map.erase(found);
            }
        }
        tinyasr_free(m);
        // state.pool destructs here after tinyasr_free has released references to it.
    } catch (...) {}
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_TinyAsr_abort(JNIEnv *, jobject, jlong job) {
    if (job != 0) abandoned.store(job);
}

struct TinyAsrStream {
    tinyasr_file *file = nullptr;
    jlong mask = 0;
    std::vector<std::string> pieces;
};

static std::string extract_language(JNIEnv *env, jstring language) {
    std::string lang = "es";
    if (!language) return lang;
    const char *chars = env->GetStringUTFChars(language, nullptr);
    if (!chars) return {};
    if (chars[0] != '\0') lang = chars;
    env->ReleaseStringUTFChars(language, chars);
    return lang;
}

static constexpr uint32_t TINYASR_BEAM = 8;
static constexpr float TINYASR_CONTEXT_SCORE = 2.2f;

static bool extract_context_phrases(JNIEnv *env, jobjectArray vocabulary, std::vector<std::string> &phrases) {
    phrases.clear();
    const jsize n_vocab = vocabulary ? env->GetArrayLength(vocabulary) : 0;
    phrases.reserve(static_cast<size_t>(std::max<jsize>(0, n_vocab)));
    for (jsize i = 0; i < n_vocab; ++i) {
        auto term = static_cast<jstring>(env->GetObjectArrayElement(vocabulary, i));
        if (!term) continue;
        const char *chars = env->GetStringUTFChars(term, nullptr);
        if (chars && chars[0] != '\0') {
            phrases.emplace_back(chars);
        }
        if (chars) env->ReleaseStringUTFChars(term, chars);
        env->DeleteLocalRef(term);
        if (env->ExceptionCheck()) return false;
    }
    return true;
}

static void apply_context_phrases(tinyasr_file *f, const std::vector<std::string> &phrases) {
    if (!f || phrases.empty()) return;
    std::vector<const char *> ptrs;
    ptrs.reserve(phrases.size());
    for (const auto &p : phrases) ptrs.push_back(p.c_str());
    tinyasr_file_set_context_phrases(f, ptrs.data(), ptrs.size(), TINYASR_CONTEXT_SCORE);
}

static jbyteArray to_utf8_bytes(JNIEnv *env, const std::string &text) {
    // JNI's modified UTF-8 is not standard UTF-8 (notably for supplementary code points).
    auto result = env->NewByteArray(static_cast<jsize>(text.size()));
    if (result && !text.empty()) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(text.size()),
                                reinterpret_cast<const jbyte *>(text.data()));
    }
    return result;
}

// Returns each tinyasr_file_next() piece separately so Kotlin can repair seams the same way as the other engines.
static jobjectArray to_utf8_pieces(JNIEnv *env, const std::vector<std::string> &pieces) {
    jclass byteArrayClass = env->FindClass("[B");
    if (!byteArrayClass) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(pieces.size()), byteArrayClass, nullptr);
    if (!result) return nullptr;
    for (size_t i = 0; i < pieces.size(); ++i) {
        jbyteArray item = to_utf8_bytes(env, pieces[i]);
        if (!item) return nullptr;
        env->SetObjectArrayElement(result, static_cast<jsize>(i), item);
        env->DeleteLocalRef(item);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}

// Streams samples[0..count) into tinyasr_file in 0.5 s slices without allocating a full-length float buffer.
static bool push_shorts_to_file(JNIEnv *env, tinyasr_file *f, jshortArray samples, jint count, jlong job,
                                std::vector<std::string> &pieces) {
    constexpr jint CHUNK = 8000; // 0.5 s at 16 kHz for responsive cancellation and low peak RAM.
    jshort page[2048];
    float buf[CHUNK];
    for (jint off = 0; off < count; off += CHUNK) {
        if (job != 0 && abandoned.load() == job) return false;
        const jint chunkLen = std::min(CHUNK, count - off);
        for (jint i = 0; i < chunkLen; i += 2048) {
            const jint n = std::min<jint>(2048, chunkLen - i);
            env->GetShortArrayRegion(samples, off + i, n, page);
            if (env->ExceptionCheck()) return false;
            for (jint j = 0; j < n; ++j) buf[i + j] = page[j] / 32768.0f;
        }
        tinyasr_file_push(f, buf, static_cast<size_t>(chunkLen));
        while (const char *json = tinyasr_file_next(f)) {
            if (job != 0 && abandoned.load() == job) return false;
            std::string piece;
            append_words_json(json, piece);
            if (!piece.empty()) pieces.push_back(std::move(piece));
        }
    }
    return true;
}

static bool finish_file(tinyasr_file *f, jlong job, std::vector<std::string> &pieces) {
    if (job != 0 && abandoned.load() == job) return false;
    // Append 300 ms of silence at 16 kHz so Silero VAD + Zipformer cleanly flush short utterances.
    constexpr size_t TAIL_SILENCE = 4800;
    float tail[TAIL_SILENCE] = {};
    tinyasr_file_push(f, tail, TAIL_SILENCE);
    while (const char *json = tinyasr_file_next(f)) {
        if (job != 0 && abandoned.load() == job) return false;
        std::string piece;
        append_words_json(json, piece);
        if (!piece.empty()) pieces.push_back(std::move(piece));
    }
    if (job != 0 && abandoned.load() == job) return false;
    tinyasr_file_finish(f);
    while (const char *json = tinyasr_file_next(f)) {
        if (job != 0 && abandoned.load() == job) return false;
        std::string piece;
        append_words_json(json, piece);
        if (!piece.empty()) pieces.push_back(std::move(piece));
    }
    return true;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_ly_anoma_hex_speech_TinyAsr_decode(JNIEnv *env, jobject, jlong handle, jshortArray samples,
                                        jint count, jobjectArray vocabulary, jstring language, jlong job) {
    try {
        auto m = reinterpret_cast<tinyasr_models *>(handle);
        if (!m || !samples || count < 1 || count > env->GetArrayLength(samples)) return nullptr;

        std::string lang = extract_language(env, language);
        if (lang.empty()) return nullptr;

        std::vector<std::string> contextPhrases;
        if (!extract_context_phrases(env, vocabulary, contextPhrases)) return nullptr;

        jlong mask = 0;
        {
            std::lock_guard<std::mutex> hold(models_lock);
            auto found = models_map.find(m);
            if (found != models_map.end()) mask = found->second.mask;
        }

        std::vector<std::string> pieces;
        {
            AffinityGuard pin(mask);
            char err[512] = {};
            std::unique_ptr<tinyasr_file, decltype(&tinyasr_file_free)> f(
                tinyasr_file_new(m, lang.c_str(), TINYASR_BEAM, err, sizeof(err)), tinyasr_file_free);
            if (!f) return nullptr;
            apply_context_phrases(f.get(), contextPhrases);
            if (!push_shorts_to_file(env, f.get(), samples, count, job, pieces)) return nullptr;
            if (!finish_file(f.get(), job, pieces)) return nullptr;
        }

        return to_utf8_pieces(env, pieces);
    } catch (...) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_TinyAsr_streamOpen(JNIEnv *env, jobject, jlong handle, jobjectArray vocabulary,
                                            jstring language) {
    try {
        auto m = reinterpret_cast<tinyasr_models *>(handle);
        if (!m) return 0;

        std::string lang = extract_language(env, language);
        if (lang.empty()) return 0;

        std::vector<std::string> contextPhrases;
        if (!extract_context_phrases(env, vocabulary, contextPhrases)) return 0;

        jlong mask = 0;
        {
            std::lock_guard<std::mutex> hold(models_lock);
            auto found = models_map.find(m);
            if (found != models_map.end()) mask = found->second.mask;
        }

        tinyasr_file *f = nullptr;
        {
            AffinityGuard pin(mask);
            char err[512] = {};
            f = tinyasr_file_new(m, lang.c_str(), TINYASR_BEAM, err, sizeof(err));
            apply_context_phrases(f, contextPhrases);
        }
        if (!f) return 0;
        auto *stream = new TinyAsrStream{f, mask, {}};
        return reinterpret_cast<jlong>(stream);
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ly_anoma_hex_speech_TinyAsr_streamPush(JNIEnv *env, jobject, jlong streamHandle, jshortArray samples,
                                            jint count, jlong job) {
    try {
        auto *s = reinterpret_cast<TinyAsrStream *>(streamHandle);
        if (!s || !s->file || !samples || count < 1 || count > env->GetArrayLength(samples)) return JNI_FALSE;
        AffinityGuard pin(s->mask);
        return push_shorts_to_file(env, s->file, samples, count, job, s->pieces) ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_ly_anoma_hex_speech_TinyAsr_streamFinish(JNIEnv *env, jobject, jlong streamHandle, jlong job) {
    try {
        auto *s = reinterpret_cast<TinyAsrStream *>(streamHandle);
        if (!s || !s->file) return nullptr;
        {
            AffinityGuard pin(s->mask);
            if (!finish_file(s->file, job, s->pieces)) return nullptr;
        }
        return to_utf8_pieces(env, s->pieces);
    } catch (...) {
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_TinyAsr_streamClose(JNIEnv *, jobject, jlong streamHandle) {
    try {
        auto *s = reinterpret_cast<TinyAsrStream *>(streamHandle);
        if (!s) return;
        if (s->file) {
            tinyasr_file_free(s->file);
            s->file = nullptr;
        }
        delete s;
    } catch (...) {}
}
