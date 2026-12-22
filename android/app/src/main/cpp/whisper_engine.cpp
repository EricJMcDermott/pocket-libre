#include "whisper_engine.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <mutex>
#include <sstream>
#include <vector>
#include <string>

#define LOG_TAG "WhisperEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#if defined(POCKETLIBRE_HAS_WHISPER)
#include "whisper.h"
#endif

namespace {
std::mutex g_mutex;
bool g_ready = false;
#if defined(POCKETLIBRE_HAS_WHISPER)
struct whisper_context *g_ctx = nullptr;
#endif
} // namespace

bool whisper_engine_init(const char *model_path) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if defined(POCKETLIBRE_HAS_WHISPER)
    if (g_ctx) {
        whisper_free(g_ctx);
        g_ctx = nullptr;
        g_ready = false;
    }
    struct whisper_context_params cparams = whisper_context_default_params();
    g_ctx = whisper_init_from_file_with_params(model_path, cparams);
    g_ready = g_ctx != nullptr;
    if (!g_ready) {
        LOGE("Failed to load whisper model: %s", model_path);
    } else {
        LOGI("Loaded whisper model: %s", model_path);
    }
    return g_ready;
#else
    (void)model_path;
    g_ready = false;
    LOGE("whisper.cpp was not linked into this build");
    return false;
#endif
}

void whisper_engine_release() {
    std::lock_guard<std::mutex> lock(g_mutex);
#if defined(POCKETLIBRE_HAS_WHISPER)
    if (g_ctx) {
        whisper_free(g_ctx);
        g_ctx = nullptr;
    }
#endif
    g_ready = false;
}

bool whisper_engine_is_ready() {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_ready;
}

std::string whisper_engine_transcribe(const float *samples, size_t n_samples,
                                      int sample_rate, const char *language) {
    auto json = whisper_engine_transcribe_json(samples, n_samples, sample_rate, language);
    // Flatten text field for simple callers
    return json;
}

std::string whisper_engine_transcribe_json(const float *samples, size_t n_samples,
                                           int sample_rate, const char *language) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if defined(POCKETLIBRE_HAS_WHISPER)
    if (!g_ctx || !samples || n_samples == 0) {
        return R"({"segments":[],"text":"","error":"not_ready"})";
    }

    // Resample to 16 kHz if needed (linear)
    std::vector<float> pcm16k;
    const float *input = samples;
    size_t count = n_samples;
    if (sample_rate != WHISPER_SAMPLE_RATE) {
        const double ratio = static_cast<double>(WHISPER_SAMPLE_RATE) / sample_rate;
        size_t out_n = static_cast<size_t>(n_samples * ratio);
        pcm16k.resize(out_n);
        for (size_t i = 0; i < out_n; ++i) {
            double src = i / ratio;
            size_t i0 = static_cast<size_t>(src);
            size_t i1 = std::min(i0 + 1, n_samples - 1);
            double frac = src - i0;
            pcm16k[i] = static_cast<float>(samples[i0] * (1.0 - frac) + samples[i1] * frac);
        }
        input = pcm16k.data();
        count = out_n;
    }

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_progress = false;
    params.print_special = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.translate = false;
    params.n_threads = 4;
    params.offset_ms = 0;
    params.no_context = true;
    params.single_segment = false;
    if (language && language[0] && std::string(language) != "auto") {
        params.language = language;
    } else {
        params.language = "auto";
    }

    if (whisper_full(g_ctx, params, input, static_cast<int>(count)) != 0) {
        return R"({"segments":[],"text":"","error":"infer_failed"})";
    }

    const int n = whisper_full_n_segments(g_ctx);
    std::ostringstream oss;
    oss << "{\"segments\":[";
    std::string full;
    for (int i = 0; i < n; ++i) {
        const char *text = whisper_full_get_segment_text(g_ctx, i);
        const int64_t t0 = whisper_full_get_segment_t0(g_ctx, i);
        const int64_t t1 = whisper_full_get_segment_t1(g_ctx, i);
        if (i) oss << ",";
        // Escape quotes in text
        std::string escaped;
        for (const char *p = text; *p; ++p) {
            if (*p == '"' || *p == '\\') escaped.push_back('\\');
            if (*p == '\n') {
                escaped += "\\n";
                continue;
            }
            escaped.push_back(*p);
        }
        double start = t0 / 100.0;
        double end = t1 / 100.0;
        oss << "{\"id\":" << i
            << ",\"start\":" << start
            << ",\"end\":" << end
            << ",\"text\":\"" << escaped << "\"}";
        full += text;
    }
    // escape full text
    std::string full_esc;
    for (char c : full) {
        if (c == '"' || c == '\\') full_esc.push_back('\\');
        if (c == '\n') {
            full_esc += "\\n";
            continue;
        }
        full_esc.push_back(c);
    }
    oss << "],\"text\":\"" << full_esc << "\"}";
    return oss.str();
#else
    (void)samples;
    (void)n_samples;
    (void)sample_rate;
    (void)language;
    return R"({"segments":[],"text":"","error":"whisper_not_linked"})";
#endif
}
