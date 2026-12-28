// SPDX-License-Identifier: LGPL-2.1-only
#ifndef DUSKFERN_GPU_METER_H
#define DUSKFERN_GPU_METER_H

#include "vortek.h"

// Measures how busy the game keeps the GPU: after each submission it queues a fence and reads back
// when the kernel saw it finish. A GPU near 100 % is what holds the frame rate back.
void GpuMeter_onDevice(VkDevice device);
void GpuMeter_onDeviceDestroy(VkDevice device);
void GpuMeter_onSubmit(VkQueue queue);

// Since the last call: percent of the time the GPU had work, and the number of submissions.
// Returns false if the driver cannot say.
bool GpuMeter_read(float* busyPercent, int* submits);

#endif
