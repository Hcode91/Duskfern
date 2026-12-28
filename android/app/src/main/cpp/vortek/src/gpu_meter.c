// SPDX-License-Identifier: LGPL-2.1-only
#include <linux/sync_file.h>
#include <poll.h>
#include <pthread.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

#include "gpu_meter.h"
#include "vulkan_helper.h"

#define MAX_PENDING 256

typedef struct Pending {
    uint64_t submitted;
    int fd;
} Pending;

static pthread_mutex_t mutex = PTHREAD_MUTEX_INITIALIZER;
static VkDevice meterDevice = VK_NULL_HANDLE;
static VkFence fence = VK_NULL_HANDLE;
static Pending pending[MAX_PENDING];
static int first, count;
static uint64_t busyNs, lastEnd, lastRead;
static int submitCount;

static uint64_t now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec;
}

// When the kernel signalled this fence, or 0 if it does not say.
static uint64_t signalTime(int fd) {
    struct sync_fence_info fences[4];
    struct sync_file_info info;
    memset(fences, 0, sizeof(fences));
    memset(&info, 0, sizeof(info));
    info.num_fences = 4;
    info.sync_fence_info = (uintptr_t)fences;
    if (ioctl(fd, SYNC_IOC_FILE_INFO, &info) != 0 || info.status != 1) return 0;
    uint64_t latest = 0;
    for (uint32_t i = 0; i < info.num_fences && i < 4; i++) {
        if (fences[i].timestamp_ns > latest) latest = fences[i].timestamp_ns;
    }
    return latest;
}

static void addBusy(uint64_t start, uint64_t end) {
    if (start < lastEnd) start = lastEnd;
    if (end <= start) return;
    busyNs += end - start;
    lastEnd = end;
}

// Accounts for the submissions that have finished. Work on one queue finishes in order.
static void collect(void) {
    while (count > 0) {
        Pending* oldest = &pending[first];
        struct pollfd pfd = {.fd = oldest->fd, .events = POLLIN};
        if (poll(&pfd, 1, 0) <= 0) return;
        const uint64_t current = now();
        uint64_t end = signalTime(oldest->fd);
        if (end < oldest->submitted || end > current) end = current;
        addBusy(oldest->submitted, end);
        close(oldest->fd);
        first = (first + 1) % MAX_PENDING;
        count--;
    }
}

static void dropAll(void) {
    for (; count > 0; count--) {
        close(pending[first].fd);
        first = (first + 1) % MAX_PENDING;
    }
}

void GpuMeter_onDevice(VkDevice device) {
    pthread_mutex_lock(&mutex);
    if (meterDevice == VK_NULL_HANDLE && vulkanWrapper.vkGetFenceFd) {
        VkExportFenceCreateInfo exportInfo = {0};
        exportInfo.sType = VK_STRUCTURE_TYPE_EXPORT_FENCE_CREATE_INFO;
        exportInfo.handleTypes = VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT;
        VkFenceCreateInfo createInfo = {0};
        createInfo.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
        createInfo.pNext = &exportInfo;
        if (vulkanWrapper.vkCreateFence(device, &createInfo, NULL, &fence) == VK_SUCCESS) {
            meterDevice = device;
            busyNs = 0;
            submitCount = 0;
            lastRead = lastEnd = now();
        }
    }
    pthread_mutex_unlock(&mutex);
}

void GpuMeter_onDeviceDestroy(VkDevice device) {
    pthread_mutex_lock(&mutex);
    if (meterDevice == device) {
        dropAll();
        if (fence) vulkanWrapper.vkDestroyFence(device, fence, NULL);
        fence = VK_NULL_HANDLE;
        meterDevice = VK_NULL_HANDLE;
    }
    pthread_mutex_unlock(&mutex);
}

void GpuMeter_onSubmit(VkQueue queue) {
    pthread_mutex_lock(&mutex);
    if (meterDevice != VK_NULL_HANDLE && fence != VK_NULL_HANDLE) {
        submitCount++;
        collect();
        if (count < MAX_PENDING) {
            const uint64_t submitted = now();
            VkFenceGetFdInfoKHR getFdInfo = {0};
            getFdInfo.sType = VK_STRUCTURE_TYPE_FENCE_GET_FD_INFO_KHR;
            getFdInfo.fence = fence;
            getFdInfo.handleType = VK_EXTERNAL_FENCE_HANDLE_TYPE_SYNC_FD_BIT;
            int fd = -1;
            // Exporting a sync fd also resets the fence, so one fence serves every submission.
            if (vulkanWrapper.vkQueueSubmit(queue, 0, NULL, fence) == VK_SUCCESS &&
                vulkanWrapper.vkGetFenceFd(meterDevice, &getFdInfo, &fd) == VK_SUCCESS) {
                if (fd >= 0) {
                    pending[(first + count) % MAX_PENDING] = (Pending){submitted, fd};
                    count++;
                }
            }
            else {
                // This driver cannot do it. Stop measuring; the fence goes with the device.
                dropAll();
                fence = VK_NULL_HANDLE;
            }
        }
    }
    pthread_mutex_unlock(&mutex);
}

bool GpuMeter_read(float* busyPercent, int* submits) {
    pthread_mutex_lock(&mutex);
    const bool available = meterDevice != VK_NULL_HANDLE && fence != VK_NULL_HANDLE;
    if (available) {
        collect();
        const uint64_t current = now();
        // Work still running counts up to now.
        if (count > 0) addBusy(pending[first].submitted, current);
        const uint64_t elapsed = current - lastRead;
        *busyPercent = elapsed ? (float)((double)busyNs * 100.0 / (double)elapsed) : 0.0f;
        *submits = submitCount;
        busyNs = 0;
        submitCount = 0;
        lastRead = current;
    }
    pthread_mutex_unlock(&mutex);
    return available;
}
