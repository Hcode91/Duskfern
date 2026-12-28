// SPDX-FileCopyrightText: Copyright 2026 PocketOberon and Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#include <algorithm>
#include <cstdio>
#include <deque>
#include <mutex>
#include <utility>
#include <vector>

#include "video_core/renderer_vulkan/vk_recent_shaders.h"

namespace Vulkan {

namespace {
constexpr std::size_t MaxShaders = 8;
constexpr std::size_t WordsPerLine = 24;

std::mutex mutex;
std::deque<std::pair<std::string, std::vector<u32>>> recent;
bool logged{};
} // namespace

void RememberShader(std::string name, std::span<const u32> code) {
    std::scoped_lock lk{mutex};
    recent.emplace_back(std::move(name), std::vector<u32>{code.begin(), code.end()});
    if (recent.size() > MaxShaders) {
        recent.pop_front();
    }
}

void LogRecentShaders() {
    std::scoped_lock lk{mutex};
    if (logged) {
        return;
    }
    logged = true;
    for (const auto& [name, code] : recent) {
        std::fprintf(stderr, "DUSKFERN_SHADER begin %s words=%zu\n", name.c_str(), code.size());
        for (std::size_t i = 0; i < code.size(); i += WordsPerLine) {
            std::string line;
            for (std::size_t j = i; j < std::min(code.size(), i + WordsPerLine); ++j) {
                char word[9];
                std::snprintf(word, sizeof(word), "%08x", code[j]);
                line += word;
            }
            std::fprintf(stderr, "DUSKFERN_SHADER %s\n", line.c_str());
        }
        std::fprintf(stderr, "DUSKFERN_SHADER end %s\n", name.c_str());
    }
    std::fflush(stderr);
}

} // namespace Vulkan
