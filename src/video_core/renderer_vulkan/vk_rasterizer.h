// SPDX-FileCopyrightText: Copyright 2024 shadPS4 Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <chrono>
#include <source_location>
#include <unordered_map>
#include <unordered_set>

#include <memory>
#include <vector>

#include <boost/container/small_vector.hpp>

#include "common/recursive_lock.h"
#include "common/shared_first_mutex.h"
#include "video_core/buffer_cache/buffer_cache.h"
#include "video_core/page_manager.h"
#include "video_core/renderer_vulkan/vk_pipeline_cache.h"
#include "video_core/texture_cache/texture_cache.h"

namespace AmdGpu {
struct Liverpool;
}

namespace Core {
class MemoryManager;
}

namespace Vulkan {

class Scheduler;
class RenderState;
class GraphicsPipeline;
class ComputePipeline;
class Pipeline;

class Rasterizer {
public:
    explicit Rasterizer(const Instance& instance, Scheduler& scheduler,
                        AmdGpu::Liverpool* liverpool);
    ~Rasterizer();

    [[nodiscard]] Scheduler& GetScheduler() noexcept {
        return scheduler;
    }

    [[nodiscard]] VideoCore::BufferCache& GetBufferCache() noexcept {
        return buffer_cache;
    }

    [[nodiscard]] VideoCore::TextureCache& GetTextureCache() noexcept {
        return texture_cache;
    }

    void Draw(bool is_indexed, u32 index_offset = 0);
    void DrawIndirect(bool is_indexed, VAddr arg_address, u32 offset, u32 size, u32 max_count,
                      VAddr count_address);

    void DispatchDirect();
    void DispatchIndirect(VAddr address, u32 offset, u32 size);

    void ScopeMarkerBegin(const std::string_view& str, bool from_guest = false);
    void ScopeMarkerEnd(bool from_guest = false);
    void ScopedMarkerInsert(const std::string_view& str, bool from_guest = false);
    void ScopedMarkerInsertColor(const std::string_view& str, const u32 color,
                                 bool from_guest = false);

    void FillBuffer(VAddr address, u32 num_bytes, u32 value, bool is_gds);
    void CopyBuffer(VAddr dst, VAddr src, u32 num_bytes, bool dst_gds, bool src_gds);
    u32 ReadDataFromGds(u32 gsd_offset);
    /// Stores a GDS counter to guest memory without waiting for the GPU.
    void StoreGdsToMemory(VAddr dst, u32 gds_offset);
    /// Waits until the CPU can see every counter stored so far.
    void FinishGdsStores(std::source_location where = std::source_location::current());
    /// The same, if one of them is close to this address.
    void FinishGdsStores(VAddr address, u64 size,
                         std::source_location where = std::source_location::current());
    bool InvalidateMemory(VAddr addr, u64 size);
    bool ReadMemory(VAddr addr, u64 size);
    void ProcessDownloadImages();
    bool IsMapped(VAddr addr, u64 size);
    void MapMemory(VAddr addr, u64 size);
    void UnmapMemory(VAddr addr, u64 size);

    void CpSync();
    u64 Flush();
    void Finish();
    void OnSubmit();

    PipelineCache& GetPipelineCache() {
        return pipeline_cache;
    }

    template <typename Func>
    void ForEachMappedRangeInRange(VAddr addr, u64 size, Func&& func) {
        const auto range = decltype(mapped_ranges)::interval_type::right_open(addr, addr + size);
        Common::RecursiveSharedLock lock{mapped_ranges_mutex};
        for (const auto& mapped_range : (mapped_ranges & range)) {
            func(mapped_range);
        }
    }

private:
    void PrepareRenderState(const GraphicsPipeline* pipeline);
    RenderState BeginRendering(const GraphicsPipeline* pipeline);
    void Resolve();
    void DepthStencilCopy(bool is_depth, bool is_stencil);
    void EliminateFastClear();

    void UpdateDynamicState(const GraphicsPipeline* pipeline, bool is_indexed) const;
    void UpdateViewportScissorState() const;
    void UpdateDepthStencilState() const;
    void UpdatePrimitiveState(bool is_indexed) const;
    void UpdateRasterizationState() const;
    void UpdateColorBlendingState(const GraphicsPipeline* pipeline) const;

    bool FilterDraw();

    void BindBuffers(const Shader::Info& stage, Shader::Backend::Bindings& binding,
                     Shader::PushData& push_data);
    void BindTextures(const Shader::Info& stage, Shader::Backend::Bindings& binding);
    bool BindResources(const Pipeline* pipeline);
    std::unique_ptr<VideoCore::Buffer> IsolateReadConstGuestBuffer(VAddr addr, u64 size);
    void RetireIsolatedReadConstSnapshots();
    void AddIndirectBarrier(VideoCore::Buffer& buffer);

    /// Effects that build their own vertices from buffers shaders filled. When the contents are
    /// wrong they can keep the GPU busy for seconds, so the first draws of each are run alone and
    /// timed, and what they read is logged. Returns true if this draw is being watched.
    bool BeginWatchedDraw(const GraphicsPipeline& pipeline, VAddr indirect_args);
    void EndWatchedDraw(const GraphicsPipeline& pipeline);
    bool BeginWatchedDispatch(const ComputePipeline& pipeline);
    void EndWatchedDispatch(const ComputePipeline& pipeline);

    /// A shader that copies one small buffer to another is usually how a game gets a result to the
    /// CPU, such as Unreal Engine's automatic exposure.
    void ReturnSmallCopy(const Shader::Info& cs);

    /// Now and then, samples every image drawn during one frame and logs what is in it. Shows at
    /// which step a picture goes wrong.
    void CheckFrameTargets(bool same_targets_ok);
    void CheckFrameDraw(const GraphicsPipeline& pipeline);
    void CheckFrameDispatch(const Shader::Info& cs);
    void CheckFrameImage(VideoCore::ImageId image_id,
                         const VideoCore::SubresourceRange& range, const std::string& label);
    bool IsCheckingFrame();

    void ResetBindings() {
        for (auto& image_id : bound_images) {
            texture_cache.GetImage(image_id).binding = {};
        }
        bound_images.clear();
    }

    bool IsComputeMetaClear(const Pipeline* pipeline);
    bool IsComputeImageCopy(const Pipeline* pipeline);
    bool IsComputeImageClear(const Pipeline* pipeline);

private:
    friend class VideoCore::BufferCache;

    const Instance& instance;
    Scheduler& scheduler;
    VideoCore::PageManager page_manager;
    VideoCore::BufferCache buffer_cache;
    VideoCore::TextureCache texture_cache;
    AmdGpu::Liverpool* liverpool;
    Core::MemoryManager* memory;
    boost::icl::interval_set<VAddr> mapped_ranges;
    Common::SharedFirstMutex mapped_ranges_mutex;
    PipelineCache pipeline_cache;

    using RenderTargetInfo = std::pair<VideoCore::ImageId, VideoCore::TextureCache::ImageDesc>;
    std::array<RenderTargetInfo, AmdGpu::NUM_COLOR_BUFFERS> cb_descs;
    std::pair<VideoCore::ImageId, VideoCore::TextureCache::ImageDesc> db_desc;
    boost::container::small_vector<vk::DescriptorImageInfo,
                                   Shader::NUM_IMAGES + Shader::NUM_SAMPLERS>
        image_infos;
    boost::container::static_vector<vk::DescriptorBufferInfo, Shader::NUM_BUFFERS> buffer_infos;
    boost::container::small_vector<VideoCore::ImageId, Shader::NUM_IMAGES> bound_images;

    u32 set_write_index{};
    Pipeline::DescriptorWrites set_writes;
    Pipeline::BufferBarriers buffer_barriers;
    Shader::PushData push_data;

    using BufferBindingInfo = std::tuple<VideoCore::BufferId, AmdGpu::Buffer, u64>;
    boost::container::static_vector<BufferBindingInfo, Shader::NUM_BUFFERS> buffer_bindings;
    std::vector<std::unique_ptr<VideoCore::Buffer>> isolated_readconst_buffers;
    u32 isolated_readconst_hits{};
    struct WatchedPipeline {
        u32 draws;
        u32 slow_logs;
        bool slow;
    };
    std::unordered_map<const Pipeline*, WatchedPipeline> watched_pipelines;
    std::unordered_set<u64> skipped_dispatches;
    std::chrono::steady_clock::time_point watched_draw_start{};
    using ImageBindingInfo = std::pair<VideoCore::ImageId, VideoCore::TextureCache::ImageDesc>;
    boost::container::small_vector<ImageBindingInfo, Shader::NUM_IMAGES> image_bindings;
    bool fault_process_pending{};
    struct FrameCheck {
        bool active;
        u32 number;
        s32 last_flip;
        u32 steps;
        u32 constants;
        u64 used;
        std::chrono::steady_clock::time_point next;
        std::unique_ptr<VideoCore::Buffer> buffer;
        std::vector<RenderTargetInfo> targets;
        std::array<VAddr, AmdGpu::NUM_COLOR_BUFFERS + 1> addresses;
        std::string label;
        u32 draws;
    } frame_check{};
    bool attachment_feedback_loop{};
};

} // namespace Vulkan
