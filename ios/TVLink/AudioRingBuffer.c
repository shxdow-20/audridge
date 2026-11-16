#include "AudioRingBuffer.h"

#include <stdatomic.h>
#include <stdlib.h>

struct TVLinkRingBuffer {
    uint64_t capacity;
    float *samples;
    _Atomic uint64_t readIndex;
    _Atomic uint64_t writeIndex;
    _Atomic uint64_t targetSamples;
    _Atomic uint64_t droppedFrames;
    _Atomic uint64_t insertedFrames;
    _Atomic uint64_t underflowSamples;
};

TVLinkRingBuffer *TVLinkRingBufferCreate(uint64_t capacitySamples) {
    capacitySamples &= ~((uint64_t)1);
    if (capacitySamples < 2 || capacitySamples > SIZE_MAX / sizeof(float)) return NULL;

    TVLinkRingBuffer *buffer = calloc(1, sizeof(TVLinkRingBuffer));
    if (buffer == NULL) return NULL;
    buffer->samples = calloc((size_t)capacitySamples, sizeof(float));
    if (buffer->samples == NULL) {
        free(buffer);
        return NULL;
    }

    buffer->capacity = capacitySamples;
    atomic_init(&buffer->readIndex, 0);
    atomic_init(&buffer->writeIndex, 0);
    atomic_init(&buffer->targetSamples, 0);
    atomic_init(&buffer->droppedFrames, 0);
    atomic_init(&buffer->insertedFrames, 0);
    atomic_init(&buffer->underflowSamples, 0);
    return buffer;
}

void TVLinkRingBufferDestroy(TVLinkRingBuffer *buffer) {
    if (buffer == NULL) return;
    free(buffer->samples);
    free(buffer);
}

uint64_t TVLinkRingBufferWrite(TVLinkRingBuffer *buffer, const float *samples, uint64_t sampleCount) {
    if (buffer == NULL || samples == NULL || sampleCount == 0) return 0;
    sampleCount &= ~((uint64_t)1);
    if (sampleCount == 0) return 0;

    uint64_t write = atomic_load_explicit(&buffer->writeIndex, memory_order_relaxed);
    uint64_t read = atomic_load_explicit(&buffer->readIndex, memory_order_acquire);
    uint64_t used = write - read;
    if (used > buffer->capacity) used = buffer->capacity;
    uint64_t available = buffer->capacity - used;
    uint64_t count = sampleCount < available ? sampleCount : available;
    count &= ~((uint64_t)1);

    for (uint64_t i = 0; i < count; ++i) {
        buffer->samples[(write + i) % buffer->capacity] = samples[i];
    }
    atomic_store_explicit(&buffer->writeIndex, write + count, memory_order_release);
    if (count < sampleCount) {
        atomic_fetch_add_explicit(&buffer->droppedFrames, (sampleCount - count) / 2, memory_order_relaxed);
    }
    return count;
}

uint64_t TVLinkRingBufferRead(TVLinkRingBuffer *buffer, float *samples, uint64_t sampleCount) {
    if (buffer == NULL || samples == NULL || sampleCount == 0) return 0;
    sampleCount &= ~((uint64_t)1);
    if (sampleCount == 0) return 0;

    uint64_t read = atomic_load_explicit(&buffer->readIndex, memory_order_relaxed);
    uint64_t write = atomic_load_explicit(&buffer->writeIndex, memory_order_acquire);
    uint64_t available = write - read;
    if (available > buffer->capacity) available = buffer->capacity;
    uint64_t count = sampleCount < available ? sampleCount : available;
    count &= ~((uint64_t)1);

    for (uint64_t i = 0; i < count; ++i) {
        samples[i] = buffer->samples[(read + i) % buffer->capacity];
    }
    atomic_store_explicit(&buffer->readIndex, read + count, memory_order_release);
    if (count < sampleCount) {
        atomic_fetch_add_explicit(&buffer->underflowSamples, sampleCount - count, memory_order_relaxed);
    }
    return count;
}

uint64_t TVLinkRingBufferDiscard(TVLinkRingBuffer *buffer, uint64_t sampleCount) {
    if (buffer == NULL || sampleCount == 0) return 0;
    sampleCount &= ~((uint64_t)1);

    uint64_t read = atomic_load_explicit(&buffer->readIndex, memory_order_relaxed);
    uint64_t write = atomic_load_explicit(&buffer->writeIndex, memory_order_acquire);
    uint64_t available = write - read;
    if (available > buffer->capacity) available = buffer->capacity;
    uint64_t count = sampleCount < available ? sampleCount : available;
    count &= ~((uint64_t)1);
    atomic_store_explicit(&buffer->readIndex, read + count, memory_order_release);
    atomic_fetch_add_explicit(&buffer->droppedFrames, count / 2, memory_order_relaxed);
    return count;
}

uint64_t TVLinkRingBufferCount(const TVLinkRingBuffer *buffer) {
    if (buffer == NULL) return 0;
    uint64_t write = atomic_load_explicit(&buffer->writeIndex, memory_order_acquire);
    uint64_t read = atomic_load_explicit(&buffer->readIndex, memory_order_acquire);
    uint64_t count = write - read;
    return count > buffer->capacity ? buffer->capacity : count;
}

uint64_t TVLinkRingBufferCapacity(const TVLinkRingBuffer *buffer) {
    return buffer == NULL ? 0 : buffer->capacity;
}

void TVLinkRingBufferSetTargetSamples(TVLinkRingBuffer *buffer, uint64_t sampleCount) {
    if (buffer == NULL) return;
    sampleCount &= ~((uint64_t)1);
    if (sampleCount > buffer->capacity) sampleCount = buffer->capacity;
    atomic_store_explicit(&buffer->targetSamples, sampleCount, memory_order_release);
}

uint64_t TVLinkRingBufferTargetSamples(const TVLinkRingBuffer *buffer) {
    if (buffer == NULL) return 0;
    return atomic_load_explicit(&buffer->targetSamples, memory_order_acquire);
}

void TVLinkRingBufferRecordInsertedFrame(TVLinkRingBuffer *buffer) {
    if (buffer != NULL) atomic_fetch_add_explicit(&buffer->insertedFrames, 1, memory_order_relaxed);
}

uint64_t TVLinkRingBufferDroppedFrames(const TVLinkRingBuffer *buffer) {
    if (buffer == NULL) return 0;
    return atomic_load_explicit(&buffer->droppedFrames, memory_order_relaxed);
}

uint64_t TVLinkRingBufferInsertedFrames(const TVLinkRingBuffer *buffer) {
    if (buffer == NULL) return 0;
    return atomic_load_explicit(&buffer->insertedFrames, memory_order_relaxed);
}

uint64_t TVLinkRingBufferUnderflowSamples(const TVLinkRingBuffer *buffer) {
    if (buffer == NULL) return 0;
    return atomic_load_explicit(&buffer->underflowSamples, memory_order_relaxed);
}
