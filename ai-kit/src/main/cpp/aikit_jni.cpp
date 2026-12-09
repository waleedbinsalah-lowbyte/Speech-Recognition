// JNI bridge between Kotlin (com.lowbyte.aikit.internal.NativeWhisper) and whisper.cpp.
//
// Design:
//  - One AikitCtx per loaded model. Kotlin holds it as a Long handle.
//  - Progress and cancel use atomics, so no Java callbacks run on native threads.
//  - Results are read back one value at a time after transcribe() returns.
//    Token text is returned as raw bytes, because one Urdu or Arabic letter
//    can be split across two tokens; Kotlin joins the bytes before decoding.

#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <cstring>
#include <string>

#include "whisper.h"
#include "ggml-backend.h"

#define TAG "AiKitNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr jint RESULT_OK = 0;
constexpr jint RESULT_FAILED = -1;
constexpr jint RESULT_CANCELLED = -2;

struct AikitCtx {
    whisper_context *ctx = nullptr;
    std::atomic<bool> abort{false};
    std::atomic<int> progress{0};
};

AikitCtx *fromHandle(jlong handle) {
    return reinterpret_cast<AikitCtx *>(handle);
}

void whisperLog(ggml_log_level level, const char *text, void * /*user*/) {
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: LOGE("%s", text); break;
        case GGML_LOG_LEVEL_WARN:  LOGW("%s", text); break;
        default: break;  // info/debug is too noisy for logcat
    }
}

void onProgress(whisper_context *, whisper_state *, int progress, void *user) {
    static_cast<AikitCtx *>(user)->progress.store(progress);
}

bool onEncoderBegin(whisper_context *, whisper_state *, void *user) {
    return !static_cast<AikitCtx *>(user)->abort.load();  // false = stop
}

bool onAbortCheck(void *user) {
    return static_cast<AikitCtx *>(user)->abort.load();  // true = stop
}

// With per-CPU builds of ggml (arm64), load the best one this phone supports, once.
// Each library reports a score of 0 if the CPU lacks its features, so trying from the most
// advanced down is safe. Returns the loaded variant, or "" for the built-in CPU backend.
std::string loadCpuBackend() {
#ifdef AIKIT_CPU_VARIANTS
    static std::string chosen = [] {
        // Must match the variants built in CMakeLists.txt, best first.
        static const char *variants[] = {"android_armv8.6_1", "android_armv8.2_2", "android_armv8.0_1"};
        for (const char *v : variants) {
            std::string lib = std::string("libggml-cpu-") + v + ".so";
            if (ggml_backend_load(lib.c_str()) != nullptr) {
                LOGI("CPU backend: %s", v);
                return std::string(v);
            }
        }
        LOGE("No CPU backend could be loaded");
        return std::string("none");
    }();
    return chosen;
#else
    return "";
#endif
}

}  // namespace

#define JNI_FN(name) Java_com_lowbyte_aikit_internal_NativeWhisper_##name

extern "C" {

// alignmentHeads: "tiny", "base" or "small" turns on DTW word timing with that model's
// alignment heads (more exact word times); "" keeps whisper's plain token timestamps.
JNIEXPORT jlong JNICALL JNI_FN(nativeInit)(JNIEnv *env, jclass, jstring modelPath, jstring alignmentHeads) {
    whisper_log_set(whisperLog, nullptr);
    if (loadCpuBackend() == "none") return 0;

    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    const char *heads = env->GetStringUTFChars(alignmentHeads, nullptr);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;  // CPU only for v1; GPU (Vulkan/OpenCL) can come later
    whisper_alignment_heads_preset preset = WHISPER_AHEADS_NONE;
    if (strcmp(heads, "tiny") == 0) preset = WHISPER_AHEADS_TINY;
    else if (strcmp(heads, "base") == 0) preset = WHISPER_AHEADS_BASE;
    else if (strcmp(heads, "small") == 0) preset = WHISPER_AHEADS_SMALL;
    env->ReleaseStringUTFChars(alignmentHeads, heads);
    if (preset != WHISPER_AHEADS_NONE) {
        cparams.dtw_token_timestamps = true;
        cparams.dtw_aheads_preset = preset;
        cparams.flash_attn = false;  // DTW needs the attention weights
    }
    whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(modelPath, path);

    if (ctx == nullptr) {
        LOGE("Failed to load model");
        return 0;
    }
    auto *holder = new AikitCtx();
    holder->ctx = ctx;
    return reinterpret_cast<jlong>(holder);
}

JNIEXPORT void JNICALL JNI_FN(nativeFree)(JNIEnv *, jclass, jlong handle) {
    AikitCtx *h = fromHandle(handle);
    if (h == nullptr) return;
    whisper_free(h->ctx);
    delete h;
}

JNIEXPORT void JNICALL JNI_FN(nativeCancel)(JNIEnv *, jclass, jlong handle) {
    AikitCtx *h = fromHandle(handle);
    if (h != nullptr) h->abort.store(true);
}

JNIEXPORT jint JNICALL JNI_FN(nativeProgress)(JNIEnv *, jclass, jlong handle) {
    AikitCtx *h = fromHandle(handle);
    return h == nullptr ? 0 : h->progress.load();
}

JNIEXPORT jint JNICALL JNI_FN(nativeTranscribe)(
        JNIEnv *env, jclass, jlong handle, jfloatArray samples, jstring language,
        jint threads, jboolean translate, jstring initialPrompt) {
    AikitCtx *h = fromHandle(handle);
    if (h == nullptr) return RESULT_FAILED;
    h->abort.store(false);
    h->progress.store(0);

    const char *lang = env->GetStringUTFChars(language, nullptr);
    const char *prompt = initialPrompt != nullptr ? env->GetStringUTFChars(initialPrompt, nullptr) : nullptr;

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.language = lang;               // "auto" = detect
    p.detect_language = false;       // true would only detect, not transcribe
    p.translate = translate;
    p.no_context = true;
    p.token_timestamps = true;       // per-token start/end times for word timing
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.suppress_blank = true;
    p.initial_prompt = prompt;
    p.progress_callback = onProgress;
    p.progress_callback_user_data = h;
    p.encoder_begin_callback = onEncoderBegin;
    p.encoder_begin_callback_user_data = h;
    p.abort_callback = onAbortCheck;
    p.abort_callback_user_data = h;

    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    int rc = whisper_full(h->ctx, p, data, n);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);

    env->ReleaseStringUTFChars(language, lang);
    if (prompt != nullptr) env->ReleaseStringUTFChars(initialPrompt, prompt);

    if (h->abort.load()) return RESULT_CANCELLED;
    if (rc != 0) {
        LOGE("whisper_full failed: %d", rc);
        return RESULT_FAILED;
    }
    h->progress.store(100);
    return RESULT_OK;
}

JNIEXPORT jstring JNICALL JNI_FN(nativeDetectedLanguage)(JNIEnv *env, jclass, jlong handle) {
    AikitCtx *h = fromHandle(handle);
    const char *code = whisper_lang_str(whisper_full_lang_id(h->ctx));
    return env->NewStringUTF(code != nullptr ? code : "");
}

JNIEXPORT jint JNICALL JNI_FN(nativeSegmentCount)(JNIEnv *, jclass, jlong handle) {
    return whisper_full_n_segments(fromHandle(handle)->ctx);
}

// Times from whisper are in 10 ms units; these return milliseconds.
JNIEXPORT jlong JNICALL JNI_FN(nativeSegmentStartMs)(JNIEnv *, jclass, jlong handle, jint seg) {
    return whisper_full_get_segment_t0(fromHandle(handle)->ctx, seg) * 10;
}

JNIEXPORT jlong JNICALL JNI_FN(nativeSegmentEndMs)(JNIEnv *, jclass, jlong handle, jint seg) {
    return whisper_full_get_segment_t1(fromHandle(handle)->ctx, seg) * 10;
}

JNIEXPORT jint JNICALL JNI_FN(nativeTokenCount)(JNIEnv *, jclass, jlong handle, jint seg) {
    return whisper_full_n_tokens(fromHandle(handle)->ctx, seg);
}

JNIEXPORT jbyteArray JNICALL JNI_FN(nativeTokenBytes)(JNIEnv *env, jclass, jlong handle, jint seg, jint tok) {
    const char *text = whisper_full_get_token_text(fromHandle(handle)->ctx, seg, tok);
    jsize len = text != nullptr ? static_cast<jsize>(strlen(text)) : 0;
    jbyteArray out = env->NewByteArray(len);
    if (len > 0) env->SetByteArrayRegion(out, 0, len, reinterpret_cast<const jbyte *>(text));
    return out;
}

// Fills out[0]=startMs, out[1]=endMs, out[2]=isText (1/0), out[3]=probability * 1000,
// out[4]=DTW time in ms (-1 when DTW is off).
JNIEXPORT void JNICALL JNI_FN(nativeTokenInfo)(JNIEnv *env, jclass, jlong handle, jint seg, jint tok, jlongArray out) {
    whisper_context *ctx = fromHandle(handle)->ctx;
    whisper_token_data d = whisper_full_get_token_data(ctx, seg, tok);
    jlong values[5] = {
            d.t0 * 10,
            d.t1 * 10,
            d.id < whisper_token_eot(ctx) ? 1 : 0,  // ids from EOT upward are special tokens
            static_cast<jlong>(d.p * 1000.0f),
            d.t_dtw >= 0 ? d.t_dtw * 10 : -1,
    };
    env->SetLongArrayRegion(out, 0, 5, values);
}

// Language probabilities for the first 30 s of samples. probs must have whisper_lang_max_id()+1
// entries, indexed by whisper language id (the order of Language.all). Returns the top id, or
// a negative value on failure.
JNIEXPORT jint JNICALL JNI_FN(nativeDetectLanguage)(
        JNIEnv *env, jclass, jlong handle, jfloatArray samples, jint threads, jfloatArray probs) {
    AikitCtx *h = fromHandle(handle);
    if (h == nullptr) return -1;
    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    int rc = whisper_pcm_to_mel(h->ctx, data, n, threads);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    if (rc != 0) return -1;
    jsize count = env->GetArrayLength(probs);
    if (count < whisper_lang_max_id() + 1) return -1;
    jfloat *p = env->GetFloatArrayElements(probs, nullptr);
    int top = whisper_lang_auto_detect(h->ctx, 0, threads, p);
    env->ReleaseFloatArrayElements(probs, p, 0);
    return top;
}

// ---- Silero voice activity detection (whisper.cpp's VAD) ----
// A separate small model (ggml-silero-*.bin). Its context is not tied to the Whisper one, so the
// speech check can run before the Whisper model is loaded.

JNIEXPORT jlong JNICALL JNI_FN(nativeVadInit)(JNIEnv *env, jclass, jstring modelPath, jint threads) {
    whisper_log_set(whisperLog, nullptr);
    if (loadCpuBackend() == "none") return 0;
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    whisper_vad_context_params cparams = whisper_vad_default_context_params();
    cparams.n_threads = threads;
    cparams.use_gpu = false;
    whisper_vad_context *vctx = whisper_vad_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(modelPath, path);
    if (vctx == nullptr) {
        LOGE("Failed to load VAD model");
        return 0;
    }
    return reinterpret_cast<jlong>(vctx);
}

JNIEXPORT void JNICALL JNI_FN(nativeVadFree)(JNIEnv *, jclass, jlong handle) {
    auto *vctx = reinterpret_cast<whisper_vad_context *>(handle);
    if (vctx != nullptr) whisper_vad_free(vctx);
}

// Speech segments in samples (16 kHz mono). Returns start, end, start, end... in milliseconds,
// or null on failure.
JNIEXPORT jlongArray JNICALL JNI_FN(nativeVadSegments)(
        JNIEnv *env, jclass, jlong handle, jfloatArray samples, jfloat threshold,
        jint minSpeechMs, jint minSilenceMs, jint padMs) {
    auto *vctx = reinterpret_cast<whisper_vad_context *>(handle);
    if (vctx == nullptr) return nullptr;
    whisper_vad_params params = whisper_vad_default_params();
    params.threshold = threshold;
    params.min_speech_duration_ms = minSpeechMs;
    params.min_silence_duration_ms = minSilenceMs;
    params.speech_pad_ms = padMs;

    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    whisper_vad_segments *segs = whisper_vad_segments_from_samples(vctx, params, data, n);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    if (segs == nullptr) return nullptr;

    // Segment times come back in 10 ms units.
    int count = whisper_vad_segments_n_segments(segs);
    jlongArray out = env->NewLongArray(count * 2);
    for (int i = 0; i < count; i++) {
        jlong pair[2] = {
                static_cast<jlong>(whisper_vad_segments_get_segment_t0(segs, i) * 10.0f),
                static_cast<jlong>(whisper_vad_segments_get_segment_t1(segs, i) * 10.0f),
        };
        env->SetLongArrayRegion(out, i * 2, 2, pair);
    }
    whisper_vad_free_segments(segs);
    return out;
}

JNIEXPORT jint JNICALL JNI_FN(nativeLanguageCount)(JNIEnv *, jclass) {
    return whisper_lang_max_id() + 1;
}

JNIEXPORT jstring JNICALL JNI_FN(nativeSystemInfo)(JNIEnv *env, jclass) {
    std::string info = loadCpuBackend();
    info = (info.empty() ? std::string() : "variant=" + info + " | ") + whisper_print_system_info();
    return env->NewStringUTF(info.c_str());
}

}  // extern "C"
