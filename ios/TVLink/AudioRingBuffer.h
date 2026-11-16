#ifndef TVLINK_AUDIO_RING_BUFFER_H
#define TVLINK_AUDIO_RING_BUFFER_H

#include <stdint.h>

typedef struct TVLinkRingBuffer TVLinkRingBuffer;

TVLinkRingBuffer *TVLinkRingBufferCreate(uint64_t capacitySamples);
void TVLinkRingBufferDestroy(TVLinkRingBuffer *buffer);
uint64_t TVLinkRingBufferWrite(TVLinkRingBuffer *buffer, const float *samples, uint64_t sampleCount);
uint64_t TVLinkRingBufferRead(TVLinkRingBuffer *buffer, float *samples, uint64_t sampleCount);
uint64_t TVLinkRingBufferDiscard(TVLinkRingBuffer *buffer, uint64_t sampleCount);
uint64_t TVLinkRingBufferCount(const TVLinkRingBuffer *buffer);
uint64_t TVLinkRingBufferCapacity(const TVLinkRingBuffer *buffer);
void TVLinkRingBufferSetTargetSamples(TVLinkRingBuffer *buffer, uint64_t sampleCount);
uint64_t TVLinkRingBufferTargetSamples(const TVLinkRingBuffer *buffer);
void TVLinkRingBufferRecordInsertedFrame(TVLinkRingBuffer *buffer);
uint64_t TVLinkRingBufferDroppedFrames(const TVLinkRingBuffer *buffer);
uint64_t TVLinkRingBufferInsertedFrames(const TVLinkRingBuffer *buffer);
uint64_t TVLinkRingBufferUnderflowSamples(const TVLinkRingBuffer *buffer);

#endif
