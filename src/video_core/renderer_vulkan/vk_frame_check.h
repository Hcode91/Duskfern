// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <cstring>
#include <span>

#include "common/types.h"
#include "video_core/renderer_vulkan/vk_common.h"

namespace Vulkan {

struct FrameTexelStats {
    std::array<double, 4> mean{};
    std::array<float, 4> max{};
    u32 bad{};   ///< Texels with a value that is not a number, or infinite
    u32 black{}; ///< Texels whose red, green and blue are all zero
};

/// Bytes per texel, or 0 for formats that are not understood.
inline u32 FrameTexelSize(vk::Format format) {
    switch (format) {
    case vk::Format::eR8Unorm:
    case vk::Format::eR8Uint:
        return 1;
    case vk::Format::eR8G8Unorm:
    case vk::Format::eR16Sfloat:
    case vk::Format::eR16Unorm:
    case vk::Format::eR16Uint:
    case vk::Format::eD16Unorm:
        return 2;
    case vk::Format::eR8G8B8A8Unorm:
    case vk::Format::eR8G8B8A8Srgb:
    case vk::Format::eB8G8R8A8Unorm:
    case vk::Format::eB8G8R8A8Srgb:
    case vk::Format::eA2B10G10R10UnormPack32:
    case vk::Format::eA2R10G10B10UnormPack32:
    case vk::Format::eB10G11R11UfloatPack32:
    case vk::Format::eR16G16Sfloat:
    case vk::Format::eR16G16Unorm:
    case vk::Format::eR32Sfloat:
    case vk::Format::eR32Uint:
    case vk::Format::eD32Sfloat:
    case vk::Format::eD32SfloatS8Uint:
        return 4;
    case vk::Format::eR16G16B16A16Sfloat:
    case vk::Format::eR16G16B16A16Unorm:
    case vk::Format::eR32G32Sfloat:
        return 8;
    case vk::Format::eR32G32B32A32Sfloat:
        return 16;
    default:
        return 0;
    }
}

/// A float with 5 exponent bits and no sign, or a half without its sign.
inline float DecodeSmallFloat(u32 bits, u32 mantissa_bits) {
    const u32 mantissa = bits & ((1u << mantissa_bits) - 1);
    const u32 exponent = (bits >> mantissa_bits) & 31;
    if (exponent == 31) {
        return mantissa ? NAN : INFINITY;
    }
    const float fraction = float(mantissa) / float(1u << mantissa_bits);
    return exponent ? std::ldexp(1.0f + fraction, int(exponent) - 15) : std::ldexp(fraction, -14);
}

inline std::array<float, 4> DecodeFrameTexel(vk::Format format, const u8* data) {
    std::array<u32, 4> word{};
    std::memcpy(word.data(), data, FrameTexelSize(format));
    const auto half = [&](u32 i) {
        const u32 bits = (word[i / 2] >> (i % 2 * 16)) & 0xffff;
        const float value = DecodeSmallFloat(bits & 0x7fff, 10);
        return bits & 0x8000 ? -value : value;
    };
    const auto unorm16 = [&](u32 i) {
        return float((word[i / 2] >> (i % 2 * 16)) & 0xffff) / 65535.0f;
    };
    const auto byte = [&](u32 i) { return float((word[0] >> (i * 8)) & 0xff) / 255.0f; };
    const auto real = [&](u32 i) { return std::bit_cast<float>(word[i]); };
    const auto ten = [&](u32 i) { return float((word[0] >> (i * 10)) & 1023) / 1023.0f; };
    switch (format) {
    case vk::Format::eR8Unorm:
    case vk::Format::eR8G8Unorm:
    case vk::Format::eR8G8B8A8Unorm:
    case vk::Format::eR8G8B8A8Srgb:
        return {byte(0), byte(1), byte(2), byte(3)};
    case vk::Format::eB8G8R8A8Unorm:
    case vk::Format::eB8G8R8A8Srgb:
        return {byte(2), byte(1), byte(0), byte(3)};
    case vk::Format::eA2B10G10R10UnormPack32:
        return {ten(0), ten(1), ten(2), float(word[0] >> 30) / 3.0f};
    case vk::Format::eA2R10G10B10UnormPack32:
        return {ten(2), ten(1), ten(0), float(word[0] >> 30) / 3.0f};
    case vk::Format::eB10G11R11UfloatPack32:
        return {DecodeSmallFloat(word[0] & 2047, 6), DecodeSmallFloat((word[0] >> 11) & 2047, 6),
                DecodeSmallFloat(word[0] >> 22, 5), 1.0f};
    case vk::Format::eR16Sfloat:
    case vk::Format::eR16G16Sfloat:
    case vk::Format::eR16G16B16A16Sfloat:
        return {half(0), half(1), half(2), half(3)};
    case vk::Format::eR16Unorm:
    case vk::Format::eD16Unorm:
    case vk::Format::eR16G16Unorm:
    case vk::Format::eR16G16B16A16Unorm:
        return {unorm16(0), unorm16(1), unorm16(2), unorm16(3)};
    case vk::Format::eR8Uint:
    case vk::Format::eR16Uint:
    case vk::Format::eR32Uint:
        return {float(word[0]), 0.0f, 0.0f, 0.0f};
    default:
        return {real(0), real(1), real(2), real(3)};
    }
}

inline FrameTexelStats MeasureFrameTexels(vk::Format format, std::span<const u8> data) {
    FrameTexelStats stats;
    const u32 size = FrameTexelSize(format);
    u32 good = 0;
    for (std::size_t at = 0; at + size <= data.size(); at += size) {
        const auto texel = DecodeFrameTexel(format, data.data() + at);
        if (!std::ranges::all_of(texel, [](float value) { return std::isfinite(value); })) {
            ++stats.bad;
            continue;
        }
        stats.black += texel[0] == 0.0f && texel[1] == 0.0f && texel[2] == 0.0f;
        for (u32 i = 0; i < 4; ++i) {
            stats.mean[i] += texel[i];
            stats.max[i] = good ? std::max(stats.max[i], texel[i]) : texel[i];
        }
        ++good;
    }
    for (auto& mean : stats.mean) {
        mean = good ? mean / good : 0.0;
    }
    return stats;
}

} // namespace Vulkan
