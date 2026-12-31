#include <jni.h>
#include <android/log.h>
#include <sched.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdlib>
#include <mutex>
#include <new>
#include <string>
#include <unordered_map>
#include <vector>

#include "transcribe.h"

// Faster English dictation and multilingual dictation (Labs): NVIDIA's Parakeet TDT-CTC 110M and Cohere
// Transcribe 2.0 Nano through transcribe.cpp, on the CPU only, from the file ModelStore verified. The library is
// loaded only while one of those switches is on.

// The dictation the person discarded (✕, or Home's Cancel), by MicCapture's job number, as in hexspeech.cpp.
// transcribe.cpp asks before each stretch of speech it decodes, so a discarded dictation ends there.
static std::atomic<jlong> abandoned{-1};
// Why the last load failed (transcribe_status), so the app can tell running out of memory from an unusable file.
static std::atomic<int> failure{TRANSCRIBE_OK};

// Fast-core affinity masks kept per loaded session so worker threads (and Cohere's persistent pool) run on
// performance cores on big.LITTLE phones, matching hexspeech.cpp's policy.
static std::mutex masks_lock;
static std::unordered_map<transcribe_session *, jlong> session_masks;
static std::unordered_map<transcribe_session *, std::vector<float>> session_pcms;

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
        if ((fast & bit) && CPU_ISSET(core, &allowed)) { usable |= bit; ++cores; CPU_SET(core, &wanted); }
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

// Temporarily pins the calling worker thread (and any threads spawned during its scope) to [mask], restoring
// its original affinity on exit. Never mutates the Android UI/main thread's affinity.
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

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_Parakeet_load(JNIEnv *env, jobject, jstring file, jint threads, jlong fastCores,
                                       jboolean packWeights) {
    try {
        // CPU_REPACK is read by transcribe.cpp at open; select auto (dotprod builds repack) or none (keep mmap).
        setenv("TRANSCRIBE_CPU_PACK", packWeights ? "auto" : "none", 1);
        // Nothing transcribe.cpp logs reaches logcat: some of it names words it heard.
        static const bool quiet = [] { transcribe_log_set([](transcribe_log_level, const char *, void *) {}, nullptr); return true; }();
        (void) quiet;
        const char *path = env->GetStringUTFChars(file, nullptr);
        if (!path) { failure.store(TRANSCRIBE_ERR_OOM); return 0; }
        int n_threads = std::clamp<int>(threads, 1, 8);
        const jlong mask = usable_fast_mask(fastCores, n_threads);
        if (mask == 0) n_threads = unpinned_threads(n_threads);
        transcribe_model_load_params load;
        transcribe_model_load_params_init(&load);
        load.backend = TRANSCRIBE_BACKEND_CPU;
        transcribe_session_params options;
        transcribe_session_params_init(&options);
        options.n_threads = n_threads;
        transcribe_session *session = nullptr;
        transcribe_status status = TRANSCRIBE_ERR_OOM;
        try {
            AffinityGuard pin(mask);
            status = transcribe_open(path, &load, &options, &session);
        } catch (const std::bad_alloc &) {
            env->ReleaseStringUTFChars(file, path);
            failure.store(TRANSCRIBE_ERR_OOM);
            return 0;
        } catch (...) {
            env->ReleaseStringUTFChars(file, path);
            failure.store(-1);
            return 0;
        }
        env->ReleaseStringUTFChars(file, path);
        failure.store(status);
        if (status == TRANSCRIBE_OK && session && mask != 0) {
            std::lock_guard<std::mutex> hold(masks_lock);
            session_masks[session] = mask;
        }
        return status == TRANSCRIBE_OK ? reinterpret_cast<jlong>(session) : 0;
    } catch (const std::bad_alloc &) {
        failure.store(TRANSCRIBE_ERR_OOM);
        return 0;
    } catch (...) {
        failure.store(-1);
        return 0;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ly_anoma_hex_speech_Parakeet_outOfMemory(JNIEnv *, jobject) { return failure.load() == TRANSCRIBE_ERR_OOM; }

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_Parakeet_free(JNIEnv *, jobject, jlong handle) {
    try {
        auto session = reinterpret_cast<transcribe_session *>(handle);
        if (session) {
            std::lock_guard<std::mutex> hold(masks_lock);
            session_masks.erase(session);
            session_pcms.erase(session);
        }
        transcribe_close(session);
    } catch (...) {}
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_Parakeet_abort(JNIEnv *, jobject, jlong job) { if (job != 0) abandoned.store(job); }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ly_anoma_hex_speech_Parakeet_decode(JNIEnv *env, jobject, jlong handle, jshortArray samples, jint count,
                                          jobjectArray vocabulary, jstring language, jboolean timestamps, jlong job) {
    try {
    auto session = reinterpret_cast<transcribe_session *>(handle);
    if (!session || !samples || count < 1 || count > env->GetArrayLength(samples)) return nullptr;
    std::vector<float> pcm_local;
    std::vector<float> *pcm_ptr = &pcm_local;
    {
        std::lock_guard<std::mutex> hold(masks_lock);
        pcm_ptr = &session_pcms[session];
    }
    std::vector<float> &pcm = *pcm_ptr;
    pcm.resize(static_cast<size_t>(count));
    jshort page[2048];
    for (int i = 0; i < count; i += 2048) {
        const int n = std::min(2048, count - i);
        env->GetShortArrayRegion(samples, i, n, page);
        if (env->ExceptionCheck()) return nullptr;
        for (int j = 0; j < n; ++j) pcm[i + j] = page[j] / 32768.0f;
    }
    // Custom vocabulary: transcribe.cpp rescores Parakeet's reading of these terms, in priority order.
    std::vector<std::string> terms;
    const jsize n = vocabulary ? env->GetArrayLength(vocabulary) : 0;
    for (jsize i = 0; i < n; ++i) {
        auto term = static_cast<jstring>(env->GetObjectArrayElement(vocabulary, i));
        if (!term) continue;
        const char *chars = env->GetStringUTFChars(term, nullptr);
        if (chars) { terms.emplace_back(chars); env->ReleaseStringUTFChars(term, chars); }
        env->DeleteLocalRef(term);
        if (env->ExceptionCheck()) return nullptr;
    }
    std::vector<const char *> words;
    for (const auto &term : terms) words.push_back(term.c_str());
    transcribe_run_params params;
    transcribe_run_params_init(&params);
    // Cohere takes the dictation language as a hint; Parakeet 110M has no language input, so its calls pass none.
    const char *lang = language ? env->GetStringUTFChars(language, nullptr) : nullptr;
    params.language = lang;
    params.vocabulary = words.empty() ? nullptr : words.data();
    params.n_vocabulary = static_cast<int32_t>(words.size());
    // Each word's start and end, for SentenceEnds (Kotlin): the text is the same with or without them. Cohere's
    // timestamp pass costs half the decode again and nothing reads it there, so only English asks for it.
    params.timestamps = timestamps ? TRANSCRIBE_TIMESTAMPS_WORD : TRANSCRIBE_TIMESTAMPS_NONE;
    struct AbortGuard {
        transcribe_session *s;
        ~AbortGuard() { transcribe_set_abort_callback(s, nullptr, nullptr); }
    } clear_abort{session};
    transcribe_set_abort_callback(session, [](void *mine) {
        const jlong job = *static_cast<const jlong *>(mine);
        return job != 0 && abandoned.load() == job;
    }, &job);
    jlong mask = 0;
    {
        std::lock_guard<std::mutex> hold(masks_lock);
        auto found = session_masks.find(session);
        if (found != session_masks.end()) mask = found->second;
    }
#ifndef NDEBUG
    const auto started = std::chrono::steady_clock::now();
#endif
    transcribe_status status;
    {
        AffinityGuard pin(mask);
        status = transcribe_run(session, pcm.data(), count, &params);
    }
    if (lang) env->ReleaseStringUTFChars(language, lang);
#ifndef NDEBUG
    // As hexspeech.cpp's line: the engine and outcome only, never audio or words.
    const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - started).count();
    const char *outcome = status == TRANSCRIBE_OK ? "complete"
        : status == TRANSCRIBE_ERR_ABORTED ? "abandoned"
        : (status == TRANSCRIBE_ERR_OUTPUT_TRUNCATED || status == TRANSCRIBE_ERR_OUTPUT_REPETITION) ? "partial"
        : "failed";
    __android_log_print(ANDROID_LOG_DEBUG, "HexSpeech", "english %s in %lld ms, %d samples, %d terms",
                        outcome, static_cast<long long>(ms), count, static_cast<int>(words.size()));
#endif
    // A truncated or repetition-stopped decode keeps the text it wrote in transcribe.cpp; use that partial text
    // instead of failing back to the slower model (as desktop's salvage_recoverable_outcome does).
    if (status != TRANSCRIBE_OK && status != TRANSCRIBE_ERR_OUTPUT_TRUNCATED && status != TRANSCRIBE_ERR_OUTPUT_REPETITION)
        return nullptr;
    const char *text = transcribe_full_text(session);
    if (!text) return nullptr;
    // The text on the first line, then one "start\tend\tword" line (milliseconds) per word.
    std::string bytes(text);
    for (char &ch : bytes) if (ch == '\n') ch = ' ';
    const int n_words = transcribe_n_words(session);
    for (int i = 0; i < n_words; ++i) {
        transcribe_word word;
        transcribe_word_init(&word);
        if (transcribe_get_word(session, i, &word) != TRANSCRIBE_OK || !word.text) continue;
        bytes += '\n' + std::to_string(word.t0_ms) + '\t' + std::to_string(word.t1_ms) + '\t' + word.text;
    }
    // JNI's modified UTF-8 is not standard UTF-8 (notably for supplementary code points).
    auto result = env->NewByteArray(static_cast<jsize>(bytes.size()));
    if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<const jbyte *>(bytes.data()));
    return result;
    } catch (...) {
        return nullptr;
    }
}
