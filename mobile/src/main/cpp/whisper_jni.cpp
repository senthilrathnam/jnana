#include <jni.h>
#include <android/log.h>
#include <string>
#include "whisper.h"

#define TAG "whisper_jni"

extern "C" JNIEXPORT jlong JNICALL
Java_app_convrec_mobile_transcribe_WhisperNative_init(JNIEnv *env, jobject, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    whisper_context *ctx = whisper_init_from_file_with_params(path, cp);
    env->ReleaseStringUTFChars(jpath, path);
    if (!ctx) __android_log_print(ANDROID_LOG_ERROR, TAG, "failed to load model");
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_app_convrec_mobile_transcribe_WhisperNative_free(JNIEnv *, jobject, jlong ctx) {
    if (ctx) whisper_free(reinterpret_cast<whisper_context *>(ctx));
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_convrec_mobile_transcribe_WhisperNative_transcribeRaw(JNIEnv *env, jobject, jlong jctx, jfloatArray jpcm, jint threads) {
    auto *ctx = reinterpret_cast<whisper_context *>(jctx);
    if (!ctx) return env->NewByteArray(0);

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.language = "en";
    p.translate = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.no_context = true;        // each VAD segment stands alone
    p.suppress_blank = true;

    jsize n = env->GetArrayLength(jpcm);
    jfloat *pcm = env->GetFloatArrayElements(jpcm, nullptr);
    int rc = whisper_full(ctx, p, pcm, n);
    env->ReleaseFloatArrayElements(jpcm, pcm, JNI_ABORT);
    if (rc != 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_full failed: %d", rc);
        return env->NewByteArray(0);
    }

    std::string out;
    const int segs = whisper_full_n_segments(ctx);
    for (int i = 0; i < segs; ++i) {
        std::string text = whisper_full_get_segment_text(ctx, i);
        for (char &c : text) if (c == '\n' || c == '\t') c = ' ';
        out += std::to_string(whisper_full_get_segment_t0(ctx, i));
        out += '\t';
        out += std::to_string(whisper_full_get_segment_t1(ctx, i));
        out += '\t';
        out += text;
        out += '\n';
    }
    // Raw UTF-8 bytes: NewStringUTF aborts on 4-byte sequences / split tokens.
    jbyteArray arr = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(arr, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return arr;
}
