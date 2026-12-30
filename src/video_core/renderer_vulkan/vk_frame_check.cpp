// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <optional>

#include <fmt/format.h>

#include "common/elf_info.h"
#include "common/logging/log.h"
#include "core/debug_state.h"
#include "video_core/amdgpu/liverpool.h"
#include "video_core/renderer_vulkan/vk_frame_check.h"
#include "video_core/renderer_vulkan/vk_instance.h"
#include "video_core/renderer_vulkan/vk_rasterizer.h"
#include "video_core/renderer_vulkan/vk_recent_shaders.h"
#include "video_core/renderer_vulkan/vk_scheduler.h"
#include "video_core/texture_cache/texture_cache.h"

#include <vk_mem_alloc.h>

namespace Vulkan {

namespace {
constexpr u64 CheckBufferSize = 16_MB;
constexpr u32 MaxChecks = 9;
constexpr u32 MaxSteps = 500;
constexpr auto CheckInterval = std::chrono::seconds(20);
constexpr u32 Blocks = 4;
constexpr u32 BlockSize = 8;
} // namespace

void Rasterizer::ReturnSmallCopy(const Shader::Info& cs) {
    if (cs.buffers.size() != 2 || !cs.images.empty()) {
        return;
    }
    const auto& first = cs.buffers[0];
    const auto& second = cs.buffers[1];
    if (first.IsSpecial() || second.IsSpecial() || !first.is_formatted || !second.is_formatted ||
        first.is_written == second.is_written) {
        return;
    }
    const auto sharp = (first.is_written ? first : second).GetSharp(cs);
    if (sharp.base_address == 0 || sharp.GetSize() > VideoCore::BufferCache::MaxReturnSize) {
        return;
    }
    buffer_cache.ReturnToCpu(sharp.base_address, sharp.GetSize());
}

bool Rasterizer::IsCheckingFrame() {
    static const bool wanted = Common::ElfInfo::Instance().GameSerial() == "CUSA53327";
    if (!wanted || frame_check.number > MaxChecks) {
        return false;
    }
    const s32 flip = DebugState.GetFrameNum();
    if (frame_check.active) {
        if (flip - frame_check.last_flip < 2 && frame_check.steps < MaxSteps) {
            return true;
        }
        frame_check.active = false;
        frame_check.targets.clear();
        LOG_INFO(Render_Vulkan, "FRAME {} end, {} steps", frame_check.number, frame_check.steps);
        // The last results must be out of the buffer before it is used again.
        scheduler.Finish();
        return false;
    }
    const auto now = std::chrono::steady_clock::now();
    if (frame_check.next == std::chrono::steady_clock::time_point{}) {
        frame_check.next = now + CheckInterval;
    }
    if (now < frame_check.next || frame_check.number == MaxChecks) {
        return false;
    }
    frame_check.next = now + CheckInterval;
    if (!frame_check.buffer) {
        frame_check.buffer = std::make_unique<VideoCore::Buffer>(
            instance, scheduler, VideoCore::MemoryUsage::Download, 0,
            vk::BufferUsageFlagBits::eTransferDst, CheckBufferSize);
    }
    frame_check.active = true;
    ++frame_check.number;
    frame_check.last_flip = flip;
    frame_check.steps = 0;
    frame_check.constants = 0;
    frame_check.used = 0;
    LOG_INFO(Render_Vulkan, "FRAME {} begin", frame_check.number);
    return true;
}

static auto TargetAddresses(const AmdGpu::Regs& regs) {
    std::array<VAddr, AmdGpu::NUM_COLOR_BUFFERS + 1> addresses{};
    for (u32 i = 0; i < AmdGpu::NUM_COLOR_BUFFERS; ++i) {
        // Slices of one image count as different targets.
        addresses[i] = regs.color_buffers[i].Address() + regs.color_buffers[i].view.slice_start;
    }
    addresses.back() = regs.depth_buffer.DepthAddress() + regs.depth_view.slice_start;
    return addresses;
}

void Rasterizer::CheckFrameTargets(bool same_targets_ok) {
    if (!IsCheckingFrame() || frame_check.targets.empty()) {
        return;
    }
    if (same_targets_ok && frame_check.addresses == TargetAddresses(liverpool->regs)) {
        return;
    }
    const auto targets = std::move(frame_check.targets);
    frame_check.targets.clear();
    for (const auto& [image_id, desc] : targets) {
        CheckFrameImage(image_id, desc.view_info.range,
                        fmt::format("{} draws={}", frame_check.label, frame_check.draws));
    }
}

void Rasterizer::CheckFrameDraw(const GraphicsPipeline& pipeline) {
    if (!frame_check.active) {
        return;
    }
    if (frame_check.targets.empty()) {
        frame_check.draws = 0;
        frame_check.addresses = TargetAddresses(liverpool->regs);
        const u32 count = std::bit_width(pipeline.GetGraphicsKey().mrt_mask);
        for (u32 i = 0; i < count; ++i) {
            if (cb_descs[i].first) {
                frame_check.targets.push_back(cb_descs[i]);
            }
        }
        if (db_desc.first) {
            frame_check.targets.push_back(db_desc);
        }
    }
    ++frame_check.draws;
    const auto* pixel = pipeline.GetStages()[u32(Shader::LogicalStage::Fragment)];
    const u64 vs = pipeline.GetStage(Shader::LogicalStage::Vertex).pgm_hash;
    const u64 fs = pixel ? pixel->pgm_hash : 0;
    const auto& blend = liverpool->regs.blend_control[0];
    frame_check.label =
        fmt::format("vs={:x} fs={:x} blend={}", vs, fs, static_cast<u32>(blend.enable));
    LogShaderOnce(vs);
    LogShaderOnce(fs);
    if (!pixel || frame_check.constants >= 6) {
        return;
    }
    // Unreal Engine's view constants hold the exposure the CPU chose.
    constexpr u64 ExposureOffset = 0x26e * sizeof(u32);
    for (const auto& desc : pixel->buffers) {
        if (desc.IsSpecial() || desc.is_written) {
            continue;
        }
        const auto sharp = desc.GetSharp(*pixel);
        if (sharp.base_address == 0 || sharp.GetSize() < ExposureOffset + 8 ||
            !IsMapped(sharp.base_address, ExposureOffset + 8)) {
            continue;
        }
        std::array<float, 2> exposure;
        std::memcpy(exposure.data(),
                    std::bit_cast<const void*>(sharp.base_address + ExposureOffset),
                    sizeof(exposure));
        ++frame_check.constants;
        LOG_INFO(Render_Vulkan, "FRAME {} exposure fs={:x} size={:#x}: {} {}", frame_check.number,
                 fs, sharp.GetSize(), exposure[0], exposure[1]);
        break;
    }
}

void Rasterizer::CheckFrameDispatch(const Shader::Info& cs) {
    if (!frame_check.active) {
        return;
    }
    LogShaderOnce(cs.pgm_hash);
    const auto images = image_bindings;
    for (const auto& [image_id, desc] : images) {
        if (image_id && desc.type == VideoCore::TextureCache::BindingType::Storage) {
            CheckFrameImage(image_id, desc.view_info.range, fmt::format("cs={:x}", cs.pgm_hash));
        }
    }
    for (const auto& desc : cs.buffers) {
        if (desc.IsSpecial() || !desc.is_written) {
            continue;
        }
        const auto sharp = desc.GetSharp(cs);
        if (sharp.base_address == 0 || sharp.GetSize() < 16) {
            continue;
        }
        std::array<float, 8> value{};
        const u64 size = std::min<u64>(sharp.GetSize(), sizeof(value)) & ~u64{3};
        buffer_cache.PeekBuffer(sharp.base_address,
                                std::as_writable_bytes(std::span{value}).first(size));
        LOG_INFO(Render_Vulkan, "FRAME {} cs={:x} buffer {:#x} size={:#x}: {} {} {} {} | {} {} {} {}",
                 frame_check.number, cs.pgm_hash, sharp.base_address, sharp.GetSize(), value[0],
                 value[1], value[2], value[3], value[4], value[5], value[6], value[7]);
    }
}

void Rasterizer::CheckFrameImage(VideoCore::ImageId image_id,
                                 const VideoCore::SubresourceRange& range,
                                 const std::string& label) {
    auto& image = texture_cache.GetImage(image_id);
    const auto format = instance.GetSupportedFormat(image.info.pixel_format, image.format_features);
    const u32 texel_size = FrameTexelSize(format);
    const u32 step = ++frame_check.steps;
    const u32 level = range.base.level;
    const u32 width = std::max(image.info.size.width >> level, 1u);
    const u32 height = std::max(image.info.size.height >> level, 1u);
    if (texel_size == 0 || image.info.num_samples != 1 || image.backing->num_samples != 1 ||
        level >= image.info.resources.levels) {
        LOG_INFO(Render_Vulkan, "FRAME {} {} {} {}x{} {} samples={}: not sampled",
                 frame_check.number, step, label, width, height, vk::to_string(format),
                 image.info.num_samples);
        return;
    }
    const u32 block_width = std::min(BlockSize, width);
    const u32 block_height = std::min(BlockSize, height);
    const u32 texels = Blocks * Blocks * block_width * block_height;
    const u64 size = u64{texels} * texel_size;
    if (frame_check.used + size > CheckBufferSize) {
        return;
    }
    const bool is_volume = image.info.props.is_volume;
    const u32 slices = is_volume ? std::max(image.info.size.depth >> level, 1u)
                                 : image.info.resources.layers;
    const u32 slice = std::min(range.base.layer + (is_volume && range.extent.layers <= 1 &&
                                                           range.base.layer == 0
                                                       ? slices / 2
                                                       : range.extent.layers / 2),
                               slices - 1);
    const u64 start = frame_check.used;
    std::array<vk::BufferImageCopy, Blocks * Blocks> copies;
    for (u32 i = 0; i < copies.size(); ++i) {
        copies[i] = vk::BufferImageCopy{
            .bufferOffset = start + u64{i} * block_width * block_height * texel_size,
            .imageSubresource =
                {
                    .aspectMask = image.info.props.is_depth ? vk::ImageAspectFlagBits::eDepth
                                                            : vk::ImageAspectFlagBits::eColor,
                    .mipLevel = level,
                    .baseArrayLayer = is_volume ? 0u : slice,
                    .layerCount = 1,
                },
            .imageOffset = {static_cast<s32>((width - block_width) * (i % Blocks) / (Blocks - 1)),
                            static_cast<s32>((height - block_height) * (i / Blocks) / (Blocks - 1)),
                            static_cast<s32>(is_volume ? slice : 0)},
            .imageExtent = {block_width, block_height, 1},
        };
    }
    image.Download(copies, frame_check.buffer->Handle(), start, size);
    // Copies between buffers and depth images need offsets of 4 bytes.
    frame_check.used += Common::AlignUp(size, 64);

    auto text = fmt::format("FRAME {} {} {} {}x{} {} at={:#x} level={} slice={}/{}",
                            frame_check.number, step, label, width, height, vk::to_string(format),
                            image.info.guest_address, level, slice, slices);
    scheduler.DeferOperation([this, text = std::move(text), format, start, size, texels] {
        auto& buffer = *frame_check.buffer;
        if (!buffer.is_coherent) {
            vmaInvalidateAllocation(instance.GetAllocator(), buffer.buffer.allocation, start, size);
        }
        const auto stats = MeasureFrameTexels(format, buffer.mapped_data.subspan(start, size));
        LOG_INFO(Render_Vulkan,
                 "{} mean={:.4g},{:.4g},{:.4g},{:.4g} max={:.4g},{:.4g},{:.4g},{:.4g} bad={} "
                 "black={}/{}",
                 text, stats.mean[0], stats.mean[1], stats.mean[2], stats.mean[3], stats.max[0],
                 stats.max[1], stats.max[2], stats.max[3], stats.bad, stats.black, texels);
    });
}

} // namespace Vulkan
