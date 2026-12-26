// JNI bridge between the app and whisper.cpp: load a model from an APK asset
// or a file, transcribe one window of 16 kHz mono audio with word times, and
// find speech with the Silero VAD.
//
// Results cross the boundary as UTF-8 bytes, one record per line, because a
// single token can end in the middle of a multi-byte character and Java
// strings can't hold that:
//   L <language>
//   S <t0 ms> <t1 ms> <no-speech probability> <average token probability>
//   W <t0 ms> <t1 ms> <probability> <word, with its leading space>
// Fields are separated by tabs. A word belongs to the last S line.

#include <jni.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <mutex>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "sessions.h"
#include "whisper.h"

#ifdef __ANDROID__
#include <android/asset_manager_jni.h>
#include <android/log.h>
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "PocketWhisper", __VA_ARGS__)
#else
#define LOGW(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while (0)
#endif

namespace {

Sessions<whisper_context> models;
Sessions<whisper_vad_context> detectors;
using Model = Sessions<whisper_context>::Call;
using Detector = Sessions<whisper_vad_context>::Call;

struct Source {
#ifdef __ANDROID__
    AAsset * asset = nullptr;
#endif
    std::ifstream file;
    bool failed = false;
};

size_t source_read(void * user, void * out, size_t n) {
    auto * s = static_cast<Source *>(user);
#ifdef __ANDROID__
    if (s->asset) {
        size_t total = 0;
        while (total < n) {
            int r = AAsset_read(s->asset, static_cast<char *>(out) + total, n - total);
            if (r < 0) s->failed = true;
            if (r <= 0) break;
            total += static_cast<size_t>(r);
        }
        return total;
    }
#endif
    s->file.read(static_cast<char *>(out), static_cast<std::streamsize>(n));
    return static_cast<size_t>(s->file.gcount());
}

bool source_eof(void * user) {
    auto * s = static_cast<Source *>(user);
#ifdef __ANDROID__
    if (s->asset) return AAsset_getRemainingLength64(s->asset) <= 0;
#endif
    return s->file.eof();
}

void source_close(void * user) {
    auto * s = static_cast<Source *>(user);
#ifdef __ANDROID__
    if (s->asset) { AAsset_close(s->asset); s->asset = nullptr; }
#endif
    if (s->file.is_open()) s->file.close();
}

bool open_source(JNIEnv * env, jobject assets, jstring name, Source & source) {
    const char * path = env->GetStringUTFChars(name, nullptr);
    bool ok = false;
#ifdef __ANDROID__
    if (assets != nullptr) {
        AAssetManager * am = AAssetManager_fromJava(env, assets);
        source.asset = AAssetManager_open(am, path, AASSET_MODE_STREAMING);
        ok = source.asset != nullptr;
    } else
#endif
    {
        source.file.open(path, std::ios::binary);
        ok = source.file.good();
    }
    env->ReleaseStringUTFChars(name, path);
    return ok;
}

whisper_model_loader make_loader(Source & source) {
    whisper_model_loader loader{};
    loader.context = &source;
    loader.read = source_read;
    loader.eof = source_eof;
    loader.close = source_close;
    return loader;
}

void append_clean(std::string & out, const char * text) {
    for (const char * p = text; *p; ++p) out += (*p == '\t' || *p == '\n' || *p == '\r') ? ' ' : *p;
}

struct Word { int64_t t0, t1; double p; int n; std::string text; };

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_loadBackends(JNIEnv * env, jclass, jstring dir) {
    static std::once_flag once;
    const char * path = env->GetStringUTFChars(dir, nullptr);
    std::call_once(once, [&] {
        whisper_log_set([](ggml_log_level level, const char * text, void *) {
            if (level == GGML_LOG_LEVEL_ERROR) LOGW("%s", text);
        }, nullptr);
        ggml_backend_load_all_from_path(path);
    });
    env->ReleaseStringUTFChars(dir, path);
}

JNIEXPORT jstring JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_describe(JNIEnv * env, jclass) {
    std::string out = std::string("whisper.cpp ") + whisper_version();
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        out += "; ";
        out += ggml_backend_dev_description(ggml_backend_dev_get(i));
    }
    out += "; ";
    out += whisper_print_system_info();
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jlong JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_open(JNIEnv * env, jclass, jobject assets, jstring name) {
    if (ggml_backend_dev_count() == 0) { LOGW("no CPU backend could be loaded"); return 0; }
    Source source;
    if (!open_source(env, assets, name, source)) return 0;
    whisper_model_loader loader = make_loader(source);
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    params.flash_attn = true;
    whisper_context * ctx = whisper_init_with_params(&loader, params);
    source_close(&source);
    if (ctx == nullptr) return 0;
    return models.add(ctx);
}

JNIEXPORT void JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_close(JNIEnv *, jclass, jlong handle) {
    models.close(handle, whisper_free);
}

JNIEXPORT void JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_cancel(JNIEnv *, jclass, jlong handle, jboolean on) {
    Model model(models.find(handle));
    if (model) model->cancel = on;
}

JNIEXPORT jbyteArray JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_transcribe(
        JNIEnv * env, jclass, jlong handle, jfloatArray pcm, jstring language, jint threads) {
    Model model(models.find(handle));
    if (!model || model->stopped()) return nullptr;
    whisper_context * ctx = model->object;

    const jsize n = env->GetArrayLength(pcm);
    std::vector<float> samples(static_cast<size_t>(n));
    env->GetFloatArrayRegion(pcm, 0, n, samples.data());
    // whisper.cpp refuses input shorter than a second; pad with silence.
    if (samples.size() < 17600) samples.resize(17600, 0.0f);

    const char * lang = env->GetStringUTFChars(language, nullptr);
    std::string lang_copy(lang);
    env->ReleaseStringUTFChars(language, lang);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH);
    params.n_threads = threads;
    params.language = lang_copy.c_str();
    params.translate = false;
    params.no_context = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;
    params.print_timestamps = false;
    params.suppress_blank = true;
    params.suppress_nst = true;
    params.token_timestamps = true;
    params.beam_search.beam_size = 5;
    // Beam search only covers temperature 0. Retries of a passage that came out
    // badly are sampled, and with this unset they'd get a single candidate.
    params.greedy.best_of = 2;
    params.abort_callback = [](void * user) { return static_cast<Sessions<whisper_context>::Session *>(user)->stopped(); };
    params.abort_callback_user_data = model.get();

    const int rc = whisper_full(ctx, params, samples.data(), static_cast<int>(samples.size()));
    if (model->stopped()) return nullptr;
    if (rc != 0) {
        LOGW("whisper_full failed: %d", rc);
        env->ThrowNew(env->FindClass("java/io/IOException"), "speech recognition failed");
        return nullptr;
    }

    std::string out;
    char line[128];
    const char * detected = whisper_lang_str(whisper_full_lang_id(ctx));
    out += "L\t";
    out += detected ? detected : "";
    out += "\n";

    const whisper_token eot = whisper_token_eot(ctx);
    const int n_segments = whisper_full_n_segments(ctx);
    for (int i = 0; i < n_segments; ++i) {
        std::vector<Word> words;
        double sum = 0;
        int counted = 0;
        const int n_tokens = whisper_full_n_tokens(ctx, i);
        for (int j = 0; j < n_tokens; ++j) {
            const whisper_token_data data = whisper_full_get_token_data(ctx, i, j);
            if (data.id >= eot) continue;  // timestamps and other special tokens
            const char * text = whisper_full_get_token_text(ctx, i, j);
            if (text == nullptr || *text == 0) continue;
            sum += data.p;
            ++counted;
            if (words.empty() || text[0] == ' ') {
                words.push_back({data.t0 * 10, data.t1 * 10, data.p, 1, text});
            } else {
                Word & w = words.back();
                w.text += text;
                w.t1 = std::max<int64_t>(w.t1, data.t1 * 10);
                w.p += data.p;
                ++w.n;
            }
        }
        snprintf(line, sizeof(line), "S\t%lld\t%lld\t%.4f\t%.4f\n",
                 static_cast<long long>(whisper_full_get_segment_t0(ctx, i) * 10),
                 static_cast<long long>(whisper_full_get_segment_t1(ctx, i) * 10),
                 whisper_full_get_segment_no_speech_prob(ctx, i),
                 counted ? sum / counted : 0.0);
        out += line;
        for (const Word & w : words) {
            snprintf(line, sizeof(line), "W\t%lld\t%lld\t%.4f\t",
                     static_cast<long long>(w.t0), static_cast<long long>(w.t1), w.p / w.n);
            out += line;
            append_clean(out, w.text.c_str());
            out += "\n";
        }
    }

    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    if (result != nullptr) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()),
                                reinterpret_cast<const jbyte *>(out.data()));
    }
    return result;
}

// Language probabilities for up to 30 s of speech, in the order of languageCodes().
JNIEXPORT jfloatArray JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_languages(JNIEnv * env, jclass, jlong handle, jfloatArray pcm, jint threads) {
    Model model(models.find(handle));
    if (!model) return nullptr;
    whisper_context * ctx = model->object;
    const jsize n = env->GetArrayLength(pcm);
    std::vector<float> samples(static_cast<size_t>(n));
    env->GetFloatArrayRegion(pcm, 0, n, samples.data());
    if (samples.size() < 17600) samples.resize(17600, 0.0f);
    if (whisper_pcm_to_mel(ctx, samples.data(), static_cast<int>(samples.size()), threads) != 0) return nullptr;
    std::vector<float> probs(static_cast<size_t>(whisper_lang_max_id() + 1), 0.0f);
    if (whisper_lang_auto_detect(ctx, 0, threads, probs.data()) < 0) return nullptr;
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(probs.size()));
    if (result != nullptr) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(probs.size()), probs.data());
    return result;
}

JNIEXPORT jstring JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_languageCodes(JNIEnv * env, jclass) {
    std::string out;
    for (int i = 0; i <= whisper_lang_max_id(); ++i) {
        if (i > 0) out += ",";
        out += whisper_lang_str(i);
    }
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jlong JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_openVad(JNIEnv * env, jclass, jobject assets, jstring name) {
    if (ggml_backend_dev_count() == 0) return 0;
    Source source;
    if (!open_source(env, assets, name, source)) return 0;
    whisper_model_loader loader = make_loader(source);
    whisper_vad_context_params params = whisper_vad_default_context_params();
    params.n_threads = 2;
    params.use_gpu = false;
    whisper_vad_context * vad = whisper_vad_init_with_params(&loader, params);
    source_close(&source);
    return vad == nullptr ? 0 : detectors.add(vad);
}

JNIEXPORT void JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_closeVad(JNIEnv *, jclass, jlong handle) {
    detectors.close(handle, whisper_vad_free);
}

// Speech in `pcm` as [start ms, end ms, start ms, end ms, ...]; null on failure.
JNIEXPORT jintArray JNICALL
Java_org_pocketlibre_android_asr_WhisperNative_detectSpeech(
        JNIEnv * env, jclass, jlong handle, jfloatArray pcm) {
    Detector detector(detectors.find(handle));
    if (!detector) return nullptr;
    whisper_vad_context * vad = detector->object;
    const jsize n = env->GetArrayLength(pcm);
    std::vector<float> samples(static_cast<size_t>(n));
    env->GetFloatArrayRegion(pcm, 0, n, samples.data());

    whisper_vad_params params = whisper_vad_default_params();
    params.threshold = 0.45f;
    params.min_speech_duration_ms = 200;
    params.min_silence_duration_ms = 300;
    params.speech_pad_ms = 150;
    whisper_vad_segments * found = whisper_vad_segments_from_samples(vad, params, samples.data(), n);
    if (found == nullptr) return nullptr;
    std::vector<jint> out;
    for (int i = 0; i < whisper_vad_segments_n_segments(found); ++i) {
        out.push_back(static_cast<jint>(whisper_vad_segments_get_segment_t0(found, i) * 10));
        out.push_back(static_cast<jint>(whisper_vad_segments_get_segment_t1(found, i) * 10));
    }
    whisper_vad_free_segments(found);
    jintArray result = env->NewIntArray(static_cast<jsize>(out.size()));
    if (result != nullptr && !out.empty()) {
        env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    }
    return result;
}

}  // extern "C"
