// SPDX-FileCopyrightText: Copyright 2026 PocketOberon and Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#include <algorithm>
#include <array>
#include <cstdio>
#include <deque>
#include <mutex>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

#include "video_core/renderer_vulkan/vk_recent_shaders.h"

// Defined in common/assert.cpp, called when a check fails, before the program stops.
void SetAssertHook(void (*hook)());

namespace Vulkan {

namespace {
constexpr std::size_t MaxShaders = 64;
constexpr std::size_t WordsPerLine = 24;

std::mutex mutex;
std::deque<std::pair<std::string, std::vector<u32>>> recent;
bool logged{};
std::unordered_map<u64, std::pair<std::string, std::vector<u32>>> all_shaders;
std::unordered_set<u64> logged_shaders;
std::size_t logged_shader_words{};
constexpr std::size_t MaxLoggedShaderWords = 200000;

// More than a frame of a busy scene.
constexpr std::size_t MaxWork = 4096;
constexpr std::size_t MaxLoggedWork = 1200;
std::array<RecentWork, MaxWork> work_ring{};
u64 work_count{};
std::function<u64()> work_finished_tick;
} // namespace

void RememberShader(std::string name, u64 hash, std::span<const u32> code) {
    std::scoped_lock lk{mutex};
    all_shaders.try_emplace(hash, name, std::vector<u32>{code.begin(), code.end()});
    recent.emplace_back(std::move(name), std::vector<u32>{code.begin(), code.end()});
    if (recent.size() > MaxShaders) {
        recent.pop_front();
    }
}

void RememberWork(const RecentWork& work) {
    // No lock: only the thread that records the game's work calls this.
    work_ring[work_count++ % MaxWork] = work;
}

void SetRecentWorkProgress(std::function<u64()> finished_tick) {
    std::scoped_lock lk{mutex};
    work_finished_tick = std::move(finished_tick);
}

static void LogUnfinishedWork() {
    if (!work_finished_tick) {
        return;
    }
    const u64 finished = work_finished_tick();
    std::fprintf(stderr, "DUSKFERN_WORK finished=%llu\n",
                 static_cast<unsigned long long>(finished));
    std::size_t lines = 0;
    const u64 first = work_count > MaxWork ? work_count - MaxWork : 0;
    for (u64 i = first; i < work_count && lines < MaxLoggedWork; ++i) {
        const RecentWork& work = work_ring[i % MaxWork];
        if (work.tick <= finished) {
            continue;
        }
        ++lines;
        std::fprintf(stderr, "DUSKFERN_WORK %llu %s %llx %llx %u %u %u\n",
                     static_cast<unsigned long long>(work.tick), work.kind,
                     static_cast<unsigned long long>(work.shaders[0]),
                     static_cast<unsigned long long>(work.shaders[1]), work.counts[0],
                     work.counts[1], work.counts[2]);
    }
}

static void PrintShader(const std::string& name, const std::vector<u32>& code) {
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

void LogShaderOnce(u64 hash) {
    std::scoped_lock lk{mutex};
    const auto it = all_shaders.find(hash);
    if (it == all_shaders.end() || logged_shaders.contains(hash)) {
        return;
    }
    const auto& [name, code] = it->second;
    if (logged_shader_words + code.size() > MaxLoggedShaderWords) {
        return;
    }
    logged_shaders.insert(hash);
    logged_shader_words += code.size();
    PrintShader(name, code);
}

void LogLastShader() {
    std::scoped_lock lk{mutex};
    if (!recent.empty()) {
        PrintShader(recent.back().first, recent.back().second);
        std::fflush(stderr);
    }
}

static thread_local bool translating{};

ShaderTranslationScope::ShaderTranslationScope() {
    translating = true;
    SetAssertHook([] {
        if (std::exchange(translating, false)) {
            LogLastShader();
        }
    });
}

ShaderTranslationScope::~ShaderTranslationScope() {
    translating = false;
}

void LogRecentShaders() {
    std::scoped_lock lk{mutex};
    if (logged) {
        return;
    }
    logged = true;
    for (const auto& [name, code] : recent) {
        PrintShader(name, code);
    }
    LogUnfinishedWork();
    std::fflush(stderr);
}

} // namespace Vulkan
