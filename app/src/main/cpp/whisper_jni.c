// Bridge between the app's Java code and whisper.cpp.
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#include "whisper.h"

#define TAG "LessonNotesWhisper"

static void quiet_log(enum ggml_log_level level, const char *text, void *user_data) {
    (void) user_data;
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_print(ANDROID_LOG_WARN, TAG, "%s", text);
}

JNIEXPORT jlong JNICALL
Java_com_lessonnotes_app_WhisperLocal_nativeInit(JNIEnv *env, jclass cls, jstring path) {
    (void) cls;
    whisper_log_set(quiet_log, NULL);
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(p, cparams);
    (*env)->ReleaseStringUTFChars(env, path, p);
    return (jlong) (intptr_t) ctx;
}

JNIEXPORT void JNICALL
Java_com_lessonnotes_app_WhisperLocal_nativeFree(JNIEnv *env, jclass cls, jlong ptr) {
    (void) env;
    (void) cls;
    if (ptr != 0) whisper_free((struct whisper_context *) (intptr_t) ptr);
}

// Returns the transcript as UTF-8 bytes (decoded in Java), or null on failure.
JNIEXPORT jbyteArray JNICALL
Java_com_lessonnotes_app_WhisperLocal_nativeTranscribe(JNIEnv *env, jclass cls, jlong ptr, jfloatArray audio,
                                                       jint threads, jstring language, jstring prompt) {
    (void) cls;
    struct whisper_context *ctx = (struct whisper_context *) (intptr_t) ptr;
    if (ctx == NULL) return NULL;

    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    const char *pr = (*env)->GetStringUTFChars(env, prompt, NULL);

    struct whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.no_context = true;
    params.no_timestamps = true;
    params.single_segment = false;
    params.suppress_blank = true;
    params.n_threads = threads;
    params.language = (lang != NULL && lang[0] != '\0') ? lang : "auto";
    params.detect_language = false;
    params.initial_prompt = (pr != NULL && pr[0] != '\0') ? pr : NULL;

    jsize n = (*env)->GetArrayLength(env, audio);
    jfloat *samples = (*env)->GetFloatArrayElements(env, audio, NULL);
    int rc = whisper_full(ctx, params, samples, n);
    (*env)->ReleaseFloatArrayElements(env, audio, samples, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, language, lang);
    (*env)->ReleaseStringUTFChars(env, prompt, pr);
    if (rc != 0) return NULL;

    int segments = whisper_full_n_segments(ctx);
    size_t total = 0;
    for (int i = 0; i < segments; i++) {
        const char *t = whisper_full_get_segment_text(ctx, i);
        if (t != NULL) total += strlen(t);
    }
    char *buf = (char *) malloc(total + 1);
    if (buf == NULL) return NULL;
    size_t pos = 0;
    for (int i = 0; i < segments; i++) {
        const char *t = whisper_full_get_segment_text(ctx, i);
        if (t == NULL) continue;
        size_t len = strlen(t);
        memcpy(buf + pos, t, len);
        pos += len;
    }
    jbyteArray out = (*env)->NewByteArray(env, (jsize) pos);
    if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, (jsize) pos, (const jbyte *) buf);
    free(buf);
    return out;
}
