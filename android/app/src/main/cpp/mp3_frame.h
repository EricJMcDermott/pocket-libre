#pragma once
#include <cstdint>
#include <string>
#include <vector>

std::string mp3_validate(const uint8_t *data, size_t len);
std::vector<uint8_t> mp3_remove_duplicates(const uint8_t *data, size_t len);
