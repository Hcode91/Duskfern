// SPDX-FileCopyrightText: Copyright 2026 PocketOberon and Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <functional>
#include <span>
#include <string>

#include "common/types.h"

namespace Vulkan {

// Keeps the game's code of the last few shaders compiled. When the GPU hangs, a shader used for
// the first time is the usual reason, and its code is needed to find out why.
void RememberShader(std::string name, u64 hash, std::span<const u32> code);

// Writes the code of one shader to the log. Each is written once, and only while the total stays
// reasonable for a log.
void LogShaderOnce(u64 hash);

// While one of these exists, a failed check on this thread also writes the shader last given to
// RememberShader to the log: it is the one that could not be translated.
class ShaderTranslationScope {
public:
    ShaderTranslationScope();
    ~ShaderTranslationScope();
};

// Writes the shader last given to RememberShader to the log.
void LogLastShader();

// One draw or dispatch, kept so that a GPU hang can be traced to what was being drawn. For
// indirect ones the counts are only known to the GPU.
struct RecentWork {
    u64 tick;            ///< Submission it belongs to
    const char* kind;
    u64 shaders[2];      ///< Vertex and pixel shader, or the compute shader
    u32 counts[3];
};

void RememberWork(const RecentWork& work);

// Tells which submission the GPU had finished last.
void SetRecentWorkProgress(std::function<u64()> finished_tick);

// Writes the shaders and the work the GPU had not finished to the log, once.
void LogRecentShaders();

} // namespace Vulkan
