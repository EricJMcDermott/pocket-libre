#include "mp3_frame.h"
#include <algorithm>
#include <sstream>

namespace {

int frame_length(const uint8_t *header, size_t available) {
    if (available < 4) return -1;
    if (header[0] != 0xFF || (header[1] & 0xE0) != 0xE0) return -1;
    int version = (header[1] >> 3) & 3;
    int layer_bits = (header[1] >> 1) & 3;
    int layer = 4 - layer_bits;
    int bitrate_index = header[2] >> 4;
    int rate_index = (header[2] >> 2) & 3;
    if (version == 1 || layer == 4 || bitrate_index == 0 || bitrate_index == 15 || rate_index == 3) {
        return -1;
    }
    static const int bitrate_v2_l3[] = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    static const int rates_mpeg2[] = {22050, 24000, 16000};
    // Pocket recordings are MPEG-2 Layer III 32 kbps 16 kHz
    bool mpeg1 = version == 3;
    int bitrate_kbps = 0;
    if (!mpeg1 && layer == 3 && bitrate_index < 15) {
        bitrate_kbps = bitrate_v2_l3[bitrate_index];
    } else if (mpeg1 && layer == 3) {
        static const int br[] = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
        bitrate_kbps = br[bitrate_index];
    } else {
        return -1;
    }
    int sample_rate = 0;
    if (version == 3) {
        static const int rates[] = {44100, 48000, 32000};
        sample_rate = rates[rate_index];
    } else if (version == 2) {
        sample_rate = rates_mpeg2[rate_index];
    } else {
        static const int rates[] = {11025, 12000, 8000};
        sample_rate = rates[rate_index];
    }
    int padding = (header[2] >> 1) & 1;
    if (layer == 3 && !mpeg1) {
        return 72 * (bitrate_kbps * 1000) / sample_rate + padding;
    }
    if (layer == 3) {
        return 144 * (bitrate_kbps * 1000) / sample_rate + padding;
    }
    return -1;
}

} // namespace

std::string mp3_validate(const uint8_t *data, size_t len) {
    // Find sync
    size_t pos = 0;
    while (pos + 4 < len) {
        if (data[pos] == 0xFF && (data[pos + 1] & 0xE0) == 0xE0) {
            int n = frame_length(data + pos, len - pos);
            if (n > 0) break;
        }
        ++pos;
    }
    if (pos + 4 >= len) {
        return R"({"ok":false,"error":"no_sync","frames":0,"duration_s":0})";
    }
    int frames = 0;
    size_t cursor = pos;
    int sample_rate = 16000;
    // Assume MPEG-2 16k for duration estimate from Pocket files
    while (cursor + 4 <= len) {
        int n = frame_length(data + cursor, len - cursor);
        if (n <= 0 || cursor + static_cast<size_t>(n) > len) break;
        ++frames;
        cursor += static_cast<size_t>(n);
    }
    // MPEG-2 Layer III: 576 samples per frame
    double duration = frames * 576.0 / sample_rate;
    std::ostringstream oss;
    oss << "{\"ok\":true,\"frames\":" << frames
        << ",\"duration_s\":" << duration
        << ",\"sync_offset\":" << pos
        << ",\"bytes\":" << len << "}";
    return oss.str();
}

std::vector<uint8_t> mp3_remove_duplicates(const uint8_t *data, size_t len) {
    // Port of the firmware 1.8.9 repair: remove duplicated 192-byte block tails
    // when they break the MP3 frame chain. Conservative: only cut when chain breaks.
    constexpr size_t DUP = 192;
    std::vector<uint8_t> out;
    out.reserve(len);
    if (len < 4) {
        out.assign(data, data + len);
        return out;
    }
    // Find first frame
    size_t first = 0;
    bool found = false;
    for (size_t i = 0; i + 4 <= len; ++i) {
        if (frame_length(data + i, len - i) > 0) {
            first = i;
            found = true;
            break;
        }
    }
    if (!found) {
        out.assign(data, data + len);
        return out;
    }
    out.insert(out.end(), data, data + first);
    size_t pos = first;
    while (pos + 4 <= len) {
        int n = frame_length(data + pos, len - pos);
        if (n > 0 && pos + static_cast<size_t>(n) <= len) {
            out.insert(out.end(), data + pos, data + pos + n);
            pos += static_cast<size_t>(n);
            continue;
        }
        // Look for a 192-byte duplicate just before the break
        bool cut = false;
        if (pos >= DUP && pos + DUP <= len) {
            if (std::equal(data + pos - DUP, data + pos, data + pos)) {
                // Skipping the duplicate may restore the chain
                size_t trial = pos + DUP;
                if (trial + 4 <= len && frame_length(data + trial, len - trial) > 0) {
                    pos = trial;
                    cut = true;
                }
            }
        }
        if (!cut) {
            // Resync: keep byte and advance
            out.push_back(data[pos]);
            ++pos;
        }
    }
    if (pos < len) {
        out.insert(out.end(), data + pos, data + len);
    }
    return out;
}
