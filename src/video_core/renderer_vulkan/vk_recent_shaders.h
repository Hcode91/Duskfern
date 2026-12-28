// SPDX-FileCopyrightText: Copyright 2026 PocketOberon and Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <span>
#include <string>

#include "common/types.h"

namespace Vulkan {

// Keeps the game's code of the last few shaders compiled. When the GPU hangs, a shader used for
// the first time is the usual reason, and its code is needed to find out why.
void RememberShader(std::string name, std::span<const u32> code);

// Writes them to the log, once.
void LogRecentShaders();

} // namespace Vulkan
