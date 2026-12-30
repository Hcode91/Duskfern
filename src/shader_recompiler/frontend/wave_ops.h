// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <vector>
#include "shader_recompiler/frontend/instruction.h"

namespace Shader::Gcn {

// Prepares a compute shader's wave operations (WaveActiveCountBits, WavePrefixCountBits,
// WavePrefixSum) for translation. Returns whether the shader needs its thread masks as exact
// numbers; nothing is changed in shaders that do not.
//
// The compiler adds numbers up across a wave by turning every lane on and passing sums along with
// DS_SWIZZLE_B32. Lanes that branched away earlier still take part in that on the console, but a
// host GPU may not run them at all, so that whole sequence becomes a single WAVE_INCLUSIVE_ADD_U32.
bool PrepareWaveOps(std::vector<GcnInst>& insts);

} // namespace Shader::Gcn
