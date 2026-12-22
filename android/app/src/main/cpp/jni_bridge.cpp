#include <jni.h>
#include <string>
#include <vector>
#include <android/log.h>
#include "whisper_engine.h"
#include "mp3_frame.h"

#define LOG_TAG "PocketLibreNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_pocketlibre_android_transcribe_WhisperNative_nativeInit(
        JNIEnv *env, jobject /*thiz*/, jstring modelPath) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    bool ok = whisper_engine_init(path);
    env->ReleaseStringUTFChars(modelPath, path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_pocketlibre_android_transcribe_WhisperNative_nativeRelease(
        JNIEnv * /*env*/, jobject /*thiz*/) {
    whisper_engine_release();
}

JNIEXPORT jstring JNICALL
Java_org_pocketlibre_android_transcribe_WhisperNative_nativeTranscribe(
        JNIEnv *env, jobject /*thiz*/, jfloatArray pcm, jint sampleRate, jstring language) {
    jsize n = env->GetArrayLength(pcm);
    std::vector<float> samples(static_cast<size_t>(n));
    env->GetFloatArrayRegion(pcm, 0, n, samples.data());
    const char *lang = env->GetStringUTFChars(language, nullptr);
    std::string text = whisper_engine_transcribe(samples.data(), samples.size(), sampleRate, lang);
    env->ReleaseStringUTFChars(language, lang);
    return env->NewStringUTF(text.c_str());
}

JNIEXPORT jstring JNICALL
Java_org_pocketlibre_android_transcribe_WhisperNative_nativeTranscribeSegmentsJson(
        JNIEnv *env, jobject /*thiz*/, jfloatArray pcm, jint sampleRate, jstring language) {
    jsize n = env->GetArrayLength(pcm);
    std::vector<float> samples(static_cast<size_t>(n));
    env->GetFloatArrayRegion(pcm, 0, n, samples.data());
    const char *lang = env->GetStringUTFChars(language, nullptr);
    std::string json = whisper_engine_transcribe_json(samples.data(), samples.size(), sampleRate, lang);
    env->ReleaseStringUTFChars(language, lang);
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jboolean JNICALL
Java_org_pocketlibre_android_transcribe_WhisperNative_nativeIsReady(
        JNIEnv * /*env*/, jobject /*thiz*/) {
    return whisper_engine_is_ready() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_org_pocketlibre_android_audio_Mp3Native_nativeValidate(
        JNIEnv *env, jobject /*thiz*/, jbyteArray data) {
    jsize n = env->GetArrayLength(data);
    std::vector<uint8_t> bytes(static_cast<size_t>(n));
    env->GetByteArrayRegion(data, 0, n, reinterpret_cast<jbyte *>(bytes.data()));
    auto result = mp3_validate(bytes.data(), bytes.size());
    return env->NewStringUTF(result.c_str());
}

JNIEXPORT jbyteArray JNICALL
Java_org_pocketlibre_android_audio_Mp3Native_nativeRemoveDuplicates(
        JNIEnv *env, jobject /*thiz*/, jbyteArray data) {
    jsize n = env->GetArrayLength(data);
    std::vector<uint8_t> bytes(static_cast<size_t>(n));
    env->GetByteArrayRegion(data, 0, n, reinterpret_cast<jbyte *>(bytes.data()));
    auto repaired = mp3_remove_duplicates(bytes.data(), bytes.size());
    jbyteArray out = env->NewByteArray(static_cast<jsize>(repaired.size()));
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(repaired.size()),
                            reinterpret_cast<const jbyte *>(repaired.data()));
    return out;
}

} // extern "C"
