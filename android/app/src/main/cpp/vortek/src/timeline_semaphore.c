#include <sys/eventfd.h>
#include <android/log.h>

#include "timeline_semaphore.h"
#include "vortek_serializer.h"
#include "string_utils.h"
#include "vulkan_helper.h"

typedef struct WaitSemaphoresRequest {
    int notifyFd;
    char* inputBuffer;
} WaitSemaphoresRequest;

static void waitSemaphoresThread(void* param) {
    WaitSemaphoresRequest* waitSemaphoresRequest = param;

    uint64_t deviceId;
    VkSemaphoreWaitInfo waitInfo = {0};
    uint64_t timeout;

    MemoryPool memoryPool = {0};
    vt_unserialize_vkWaitSemaphores((VkDevice)&deviceId, &waitInfo, &timeout, waitSemaphoresRequest->inputBuffer, &memoryPool);
    VkDevice device = VkObject_fromId(deviceId);

    // An endless wait is done in steps, so work the GPU never finishes shows up in the log.
    VkResult result;
    if (timeout == UINT64_MAX) {
        int seconds = 0;
        while ((result = vulkanWrapper.vkWaitSemaphores(device, &waitInfo, 5000000000ull)) == VK_TIMEOUT) {
            seconds += 5;
            if (seconds == 5 || seconds % 30 == 0) {
                uint64_t reached = 0;
                vulkanWrapper.vkGetSemaphoreCounterValue(device, waitInfo.pSemaphores[0], &reached);
                __android_log_print(ANDROID_LOG_WARN, "Duskfern-GPU", "GPU not finished after %d s: waiting for %llu, reached %llu",
                                    seconds, (unsigned long long)waitInfo.pValues[0], (unsigned long long)reached);
            }
        }
    }
    else result = vulkanWrapper.vkWaitSemaphores(device, &waitInfo, timeout);

    uint64_t value = result == VK_SUCCESS ? 1 : (result == VK_ERROR_DEVICE_LOST ? 2 : 3);
    write(waitSemaphoresRequest->notifyFd, &value, sizeof(uint64_t));
    CLOSEFD(waitSemaphoresRequest->notifyFd);

    vt_free(&memoryPool);
    free(waitSemaphoresRequest->inputBuffer);
    free(waitSemaphoresRequest);
}

void TimelineSemaphore_asyncWait(int clientFd, ThreadPool* threadPool, char* inputBuffer, int inputBufferSize) {
    WaitSemaphoresRequest* waitSemaphoresRequest = calloc(1, sizeof(WaitSemaphoresRequest));
    waitSemaphoresRequest->inputBuffer = memdup(inputBuffer, inputBufferSize);

    int fd = eventfd(0, 0);
    waitSemaphoresRequest->notifyFd = fd;

    send_fds(clientFd, &fd, 1, NULL, 0);
    ThreadPool_run(threadPool, waitSemaphoresThread, waitSemaphoresRequest);
}