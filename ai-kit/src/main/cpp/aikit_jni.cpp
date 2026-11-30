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

}  // namespace

#define JNI_FN(name) Java_com_lowbyte_aikit_internal_NativeWhisper_##name

extern "C" {

JNIEXPORT jlong JNICALL JNI_FN(nativeInit)(JNIEnv *env, jclass, jstring modelPath) {
    whisper_log_set(whisperLog, nullptr);

    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;  // CPU only for v1; GPU (Vulkan/OpenCL) can come later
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

// Fills out[0]=startMs, out[1]=endMs, out[2]=isText (1/0), out[3]=probability * 1000.
JNIEXPORT void JNICALL JNI_FN(nativeTokenInfo)(JNIEnv *env, jclass, jlong handle, jint seg, jint tok, jlongArray out) {
    whisper_context *ctx = fromHandle(handle)->ctx;
    whisper_token_data d = whisper_full_get_token_data(ctx, seg, tok);
    jlong values[4] = {
            d.t0 * 10,
            d.t1 * 10,
            d.id < whisper_token_eot(ctx) ? 1 : 0,  // ids from EOT upward are special tokens
            static_cast<jlong>(d.p * 1000.0f),
    };
    env->SetLongArrayRegion(out, 0, 4, values);
}

JNIEXPORT jstring JNICALL JNI_FN(nativeSystemInfo)(JNIEnv *env, jclass) {
    return env->NewStringUTF(whisper_print_system_info());
}

}  // extern "C"
