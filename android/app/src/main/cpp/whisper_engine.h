#pragma once
#include <cstddef>
#include <string>

bool whisper_engine_init(const char *model_path);
void whisper_engine_release();
bool whisper_engine_is_ready();
std::string whisper_engine_transcribe(const float *samples, size_t n_samples,
                                      int sample_rate, const char *language);
std::string whisper_engine_transcribe_json(const float *samples, size_t n_samples,
                                           int sample_rate, const char *language);
