// Minimal isochronous USB audio OUT streamer built on the Linux usbfs ioctl interface.
// The Java side claims the interface, selects the alt setting and sets the sample rate; this
// code only keeps a queue of isochronous URBs full, one packet per 1 ms USB frame.
#include <jni.h>
#include <android/log.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <pthread.h>
#include <errno.h>
#include <string.h>
#include <stdlib.h>
#include <stdint.h>
#include <atomic>
#include <vector>
#include <time.h>

#define TAG "UsbIso"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr int kMaxPacketsPerUrb = 64; // 8 ms of audio per URB: 8 packets at 1 kHz, 64 at 8 kHz
constexpr int kUrbCount = 8;          // 64 ms in flight
constexpr int kFbUrbCount = 4;        // feedback (async UAC2) URBs in flight
constexpr int kFbPackets = 8;
constexpr int kFbFlag = 0x100;        // usercontext flag: URB belongs to the feedback endpoint
constexpr int kRingMs = 500;          // ring buffer capacity
constexpr int kStartMs = 100;         // prefill before the stream starts

struct Stream {
    int fd = -1;
    int ep = 0;
    int rate = 0;
    int frameBytes = 0;               // wire frame: channels * wire bytes per sample
    int inFrameBytes = 0;             // frame as written by the player (may be narrower than the wire)
    int channels = 2;
    int inSample = 0, outSample = 0;
    int packetsPerSec = 1000;         // data packets per second (1000 full speed, 8000 high speed)
    int packetsPerUrb = 8;
    int maxPacketLimit = 0;           // wMaxPacketSize in bytes (0 = unknown)
    int fbEp = 0;                     // explicit feedback endpoint (0 = none)
    int fbPktBytes = 0;
    int fbUnitsPerPacket = 1;         // (micro)frames covered by one data packet
    std::atomic<uint64_t> fbQ16{0};   // samples per data packet, Q16.16, from the DAC (0 = none yet)
    std::atomic<long> fbUpdates{0};
    uint64_t accQ16 = 0;

    // Ring buffer (single producer = JNI writer, single consumer = worker).
    std::vector<uint8_t> ring;
    size_t head = 0, tail = 0, fill = 0;
    pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
    pthread_cond_t cv = PTHREAD_COND_INITIALIZER;

    pthread_t worker;
    bool workerStarted = false;
    std::atomic<bool> stopping{false};
    bool draining = false;            // start even if prefill not reached (short clips)
    std::atomic<bool> paused{false};  // send silence, don't consume the ring
    std::atomic<long> framesConsumed{0};  // real frames taken from the ring
    std::atomic<long> framesPlayed{0};    // real frames in completed transfers
    int realFrames[kUrbCount] = {0};
    std::atomic<long> underruns{0};
    std::atomic<long> packetsSent{0};
    std::atomic<int> lastError{0};
    std::atomic<int> exited{0};

    struct usbdevfs_urb* urbs[kUrbCount];
    uint8_t* bufs[kUrbCount];
    struct usbdevfs_urb* fbUrbs[kFbUrbCount] = {nullptr};
    uint8_t* fbBufs[kFbUrbCount] = {nullptr};
    size_t maxPacketBytes = 0;
    int acc = 0;                      // fractional-frame accumulator (samples per ms = rate/1000)
};

Stream* g = nullptr;

size_t ringRead(Stream* s, uint8_t* dst, size_t n) {   // caller holds mu
    size_t first = std::min(n, s->ring.size() - s->tail);
    memcpy(dst, &s->ring[s->tail], first);
    if (n > first) memcpy(dst + first, &s->ring[0], n - first);
    s->tail = (s->tail + n) % s->ring.size();
    s->fill -= n;
    return n;
}

void fillUrb(Stream* s, int i) {
    struct usbdevfs_urb* u = s->urbs[i];
    uint8_t* p = s->bufs[i];
    size_t total = 0;
    int real = 0;
    uint64_t fb = s->fbQ16.load();
    pthread_mutex_lock(&s->mu);
    for (int k = 0; k < s->packetsPerUrb; k++) {
        int frames;
        if (fb) {                                  // async DAC: follow its feedback value
            s->accQ16 += fb;
            frames = (int)(s->accQ16 >> 16);
            s->accQ16 &= 0xFFFF;
        } else {
            s->acc += s->rate;
            frames = s->acc / s->packetsPerSec;
            s->acc %= s->packetsPerSec;
        }
        if (s->maxPacketLimit > 0 && (size_t)frames * s->frameBytes > (size_t)s->maxPacketLimit)
            frames = s->maxPacketLimit / s->frameBytes;
        size_t bytes = (size_t)frames * s->frameBytes;
        if (s->paused) {
            memset(p + total, 0, bytes);          // paused: silence, ring untouched
        } else if (s->fill >= bytes) {
            ringRead(s, p + total, bytes);
            real += frames;
        } else {
            memset(p + total, 0, bytes);          // underrun: send silence
            if (!s->draining) s->underruns++;     // silence after end-of-stream is expected
        }
        u->iso_frame_desc[k].length = bytes;
        u->iso_frame_desc[k].actual_length = 0;
        u->iso_frame_desc[k].status = 0;
        total += bytes;
    }
    pthread_cond_broadcast(&s->cv);               // wake a blocked writer
    pthread_mutex_unlock(&s->mu);
    u->buffer_length = (int)total;
    s->realFrames[i] = real;
    s->framesConsumed += real;
    s->packetsSent += s->packetsPerUrb;
}

bool submit(Stream* s, int i) {
    struct usbdevfs_urb* u = s->urbs[i];
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = (unsigned char)s->ep;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = s->bufs[i];
    u->number_of_packets = s->packetsPerUrb;
    u->usercontext = (void*)(intptr_t)i;
    u->status = 0;
    u->error_count = 0;
    while (ioctl(s->fd, USBDEVFS_SUBMITURB, u) < 0) {
        if (errno == EINTR) continue;
        s->lastError = errno;
        LOGE("SUBMITURB failed: %s", strerror(errno));
        return false;
    }
    return true;
}

bool submitFb(Stream* s, int i) {
    struct usbdevfs_urb* u = s->fbUrbs[i];
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = (unsigned char)s->fbEp;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = s->fbBufs[i];
    u->buffer_length = s->fbPktBytes * kFbPackets;
    u->number_of_packets = kFbPackets;
    u->usercontext = (void*)(intptr_t)(kFbFlag | i);
    u->status = 0;
    u->error_count = 0;
    for (int k = 0; k < kFbPackets; k++) {
        u->iso_frame_desc[k].length = s->fbPktBytes;
        u->iso_frame_desc[k].actual_length = 0;
        u->iso_frame_desc[k].status = 0;
    }
    while (ioctl(s->fd, USBDEVFS_SUBMITURB, u) < 0) {
        if (errno == EINTR) continue;
        LOGE("feedback SUBMITURB failed: %s", strerror(errno));
        return false;
    }
    return true;
}

void parseFb(Stream* s, struct usbdevfs_urb* u, int i) {
    uint64_t nominal = ((uint64_t)s->rate << 16) / (uint64_t)s->packetsPerSec;
    for (int k = 0; k < kFbPackets; k++) {
        unsigned len = u->iso_frame_desc[k].actual_length;
        if (len < 3 || u->iso_frame_desc[k].status != 0) continue;
        const uint8_t* d = s->fbBufs[i] + (size_t)k * s->fbPktBytes;
        uint64_t q16;
        if (len >= 4) {                           // high speed: 16.16 samples per microframe
            uint32_t v = d[0] | (d[1] << 8) | (d[2] << 16) | ((uint32_t)d[3] << 24);
            q16 = (uint64_t)v * s->fbUnitsPerPacket;
        } else {                                  // full speed: 10.14 samples per frame
            uint32_t v = d[0] | (d[1] << 8) | (d[2] << 16);
            q16 = ((uint64_t)v << 2) * s->fbUnitsPerPacket;
        }
        // Ignore anything further than 2 % from the nominal rate: a glitch, not a clock difference.
        if (q16 > nominal - nominal / 50 && q16 < nominal + nominal / 50) {
            s->fbQ16.store(q16);
            s->fbUpdates++;
        }
    }
}

void* workerMain(void* arg) {
    Stream* s = (Stream*)arg;
    // Wait for prefill so playback starts with real audio rather than silence.
    pthread_mutex_lock(&s->mu);
    size_t startBytes = (size_t)s->rate * s->frameBytes * kStartMs / 1000;
    while (!s->stopping && !s->draining && s->fill < startBytes)
        pthread_cond_wait(&s->cv, &s->mu);
    pthread_mutex_unlock(&s->mu);

    int inflight = 0, fbInflight = 0;
    if (!s->stopping && s->fbEp) {
        for (int i = 0; i < kFbUrbCount; i++) if (submitFb(s, i)) fbInflight++;
    }
    if (!s->stopping) {
        for (int i = 0; i < kUrbCount; i++) {
            fillUrb(s, i);
            if (!submit(s, i)) { s->stopping = true; break; }
            inflight++;
        }
    }
    while (inflight > 0 || fbInflight > 0) {
        if (inflight == 0 && s->stopping) {          // audio is over: cancel feedback and leave
            for (int i = 0; i < kFbUrbCount; i++) if (s->fbUrbs[i]) ioctl(s->fd, USBDEVFS_DISCARDURB, s->fbUrbs[i]);
            break;
        }
        struct usbdevfs_urb* done = nullptr;
        if (ioctl(s->fd, USBDEVFS_REAPURB, &done) < 0) {
            if (errno == EINTR) continue;
            s->lastError = errno;
            LOGE("REAPURB failed: %s", strerror(errno));
            break;
        }
        int ctx = (int)(intptr_t)done->usercontext;
        if (ctx & kFbFlag) {
            fbInflight--;
            if (s->stopping) continue;
            parseFb(s, done, ctx & 0xFF);
            if (submitFb(s, ctx & 0xFF)) fbInflight++;
            continue;
        }
        inflight--;
        if (s->stopping) continue;                 // draining outstanding URBs after stop
        int i = ctx;
        s->framesPlayed += s->realFrames[i];
        if (done->status != 0 && done->status != -ENOENT) {
            s->lastError = -done->status;
            LOGE("URB %d status %d", i, done->status);
            if (done->status == -ENODEV || done->status == -ESHUTDOWN) { s->stopping = true; continue; }
        }
        fillUrb(s, i);
        if (submit(s, i)) inflight++; else s->stopping = true;
    }
    s->exited = 1;
    return nullptr;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_recordcollection_app_usb_UsbAudioOutput_nativeOpen(JNIEnv*, jobject, jint fd, jint ep,
                                                           jint rate, jint channels, jint inSample,
                                                           jint outSample, jboolean paused,
                                                           jint packetsPerSec, jint maxPacket,
                                                           jint fbEp, jint fbPktBytes, jint unitsPerSec) {
    if (g) return JNI_FALSE;
    Stream* s = new Stream();
    s->fd = fd; s->ep = ep; s->rate = rate; s->paused = paused;
    s->channels = channels; s->inSample = inSample; s->outSample = outSample;
    s->frameBytes = channels * outSample;
    s->inFrameBytes = channels * inSample;
    s->packetsPerSec = packetsPerSec > 0 ? packetsPerSec : 1000;
    s->packetsPerUrb = std::max(1, std::min(kMaxPacketsPerUrb, s->packetsPerSec / 125));
    s->maxPacketLimit = maxPacket;
    s->fbEp = fbEp;
    s->fbPktBytes = fbPktBytes > 0 ? fbPktBytes : 4;
    s->fbUnitsPerPacket = std::max(1, unitsPerSec / s->packetsPerSec);
    size_t ringBytes = (size_t)rate * s->frameBytes * kRingMs / 1000;
    s->ring.resize(ringBytes - ringBytes % s->frameBytes);
    size_t nominalFrames = (size_t)(rate + s->packetsPerSec - 1) / s->packetsPerSec + 1;
    s->maxPacketBytes = std::max(nominalFrames * s->frameBytes, (size_t)std::max(0, maxPacket));
    for (int i = 0; i < kUrbCount; i++) {
        s->urbs[i] = (struct usbdevfs_urb*)calloc(1, sizeof(struct usbdevfs_urb) +
            kMaxPacketsPerUrb * sizeof(struct usbdevfs_iso_packet_desc));
        s->bufs[i] = (uint8_t*)calloc(1, s->maxPacketBytes * kMaxPacketsPerUrb);
    }
    if (fbEp) {
        for (int i = 0; i < kFbUrbCount; i++) {
            s->fbUrbs[i] = (struct usbdevfs_urb*)calloc(1, sizeof(struct usbdevfs_urb) +
                kFbPackets * sizeof(struct usbdevfs_iso_packet_desc));
            s->fbBufs[i] = (uint8_t*)calloc(1, (size_t)s->fbPktBytes * kFbPackets);
        }
    }
    if (pthread_create(&s->worker, nullptr, workerMain, s) != 0) {
        LOGE("pthread_create failed");
        delete s;
        return JNI_FALSE;
    }
    s->workerStarted = true;
    g = s;
    LOGI("opened fd=%d ep=0x%02x rate=%d ch=%d in=%dB wire=%dB pps=%d ppu=%d maxPkt=%d fbEp=0x%02x",
         fd, ep, rate, channels, inSample, outSample, s->packetsPerSec, s->packetsPerUrb, maxPacket, fbEp);
    return JNI_TRUE;
}

// Blocks until all bytes are queued (or the stream stops). Returns bytes written.
JNIEXPORT jint JNICALL
Java_com_recordcollection_app_usb_UsbAudioOutput_nativeWrite(JNIEnv* env, jobject, jbyteArray data,
                                                            jint off, jint len, jboolean block) {
    Stream* s = g;
    if (!s) return -1;
    jbyte* src = env->GetByteArrayElements(data, nullptr);
    int done = 0;
    const bool widen = s->outSample != s->inSample;
    pthread_mutex_lock(&s->mu);
    while (done < len && !s->stopping) {
        size_t space = s->ring.size() - s->fill;
        if (widen ? space < (size_t)s->frameBytes : space == 0) {
            if (!block) break;
            struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts);
            ts.tv_nsec += 20 * 1000000; if (ts.tv_nsec >= 1000000000) { ts.tv_sec++; ts.tv_nsec -= 1000000000; }
            pthread_cond_timedwait(&s->cv, &s->mu, &ts);
            continue;
        }
        if (!widen) {
            size_t n = std::min(space, (size_t)(len - done));
            size_t first = std::min(n, s->ring.size() - s->head);
            memcpy(&s->ring[s->head], src + off + done, first);
            if (n > first) memcpy(&s->ring[0], src + off + done + first, n - first);
            s->head = (s->head + n) % s->ring.size();
            s->fill += n;
            done += (int)n;
        } else {
            // Player samples are narrower than the DAC's slots (16- or 24-bit audio into a 32-bit
            // slot): the sample goes in the top bytes, the low bytes are zero, so the value is exact.
            size_t frames = std::min(space / s->frameBytes, (size_t)(len - done) / s->inFrameBytes);
            if (frames == 0) break;                 // trailing partial frame: leave it for the next call
            const uint8_t* in = (const uint8_t*)src + off + done;
            int pad = s->outSample - s->inSample;
            for (size_t f = 0; f < frames; f++) {
                uint8_t* o = &s->ring[s->head];
                for (int c = 0; c < s->channels; c++) {
                    memset(o, 0, pad);
                    memcpy(o + pad, in, s->inSample);
                    o += s->outSample; in += s->inSample;
                }
                s->head = (s->head + s->frameBytes) % s->ring.size();
            }
            s->fill += frames * s->frameBytes;
            done += (int)(frames * s->inFrameBytes);
        }
        pthread_cond_broadcast(&s->cv);
    }
    pthread_mutex_unlock(&s->mu);
    env->ReleaseByteArrayElements(data, src, JNI_ABORT);
    return done;
}

// Lets a short clip start even if it never reaches the prefill level, then waits for the
// ring to empty.
JNIEXPORT void JNICALL
Java_com_recordcollection_app_usb_UsbAudioOutput_nativeDrain(JNIEnv*, jobject) {
    Stream* s = g;
    if (!s) return;
    pthread_mutex_lock(&s->mu);
    s->draining = true;
    pthread_cond_broadcast(&s->cv);
    while (s->fill > 0 && !s->stopping) {
        struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts);
        ts.tv_nsec += 20 * 1000000; if (ts.tv_nsec >= 1000000000) { ts.tv_sec++; ts.tv_nsec -= 1000000000; }
        pthread_cond_timedwait(&s->cv, &s->mu, &ts);
    }
    pthread_mutex_unlock(&s->mu);
    // Let the in-flight URBs (≈64 ms) play out.
    struct timespec t = {0, 100 * 1000000}; nanosleep(&t, nullptr);
}

JNIEXPORT jlongArray JNICALL
Java_com_recordcollection_app_usb_UsbAudioOutput_nativeStats(JNIEnv* env, jobject) {
    // underruns, packetsSent, lastErrno, framesConsumed, framesPlayed, ringFillFrames
    jlong v[7] = {0, 0, 0, 0, 0, 0, 0};
    if (g) {
        v[0] = g->underruns; v[1] = g->packetsSent; v[2] = g->lastError;
        v[3] = g->framesConsumed; v[4] = g->framesPlayed; v[6] = g->exited;
        pthread_mutex_lock(&g->mu);
        v[5] = (jlong)(g->fill / g->frameBytes);
        pthread_mutex_unlock(&g->mu);
    }
    jlongArray out = env->NewLongArray(7);
    env->SetLongArrayRegion(out, 0, 7, v);
    return out;
}

JNIEXPORT void JNICALL
Java_com_recordcollection_app_usb_UsbAudioOutput_nativeSetPaused(JNIEnv*, jobject, jboolean paused) {
    if (g) g->paused = paused;
}

// Marks end of stream: lets a short clip start and stops counting trailing silence as underruns.
JNIEXPORT void JNICALL
Java_com_recordcollection_app_usb_UsbAudioOutput_nativeSetDraining(JNIEnv*, jobject) {
    Stream* s = g;
    if (!s) return;
    pthread_mutex_lock(&s->mu);
    s->draining = true;
    pthread_cond_broadcast(&s->cv);
    pthread_mutex_unlock(&s->mu);
}

// Drops all buffered audio (seek / track change). Returns total frames consumed so far; the
// caller uses it as the new "played" baseline since in-flight URBs will still complete.
JNIEXPORT jlong JNICALL
Java_com_recordcollection_app_usb_UsbAudioOutput_nativeFlush(JNIEnv*, jobject) {
    Stream* s = g;
    if (!s) return 0;
    pthread_mutex_lock(&s->mu);
    s->head = s->tail = s->fill = 0;
    s->draining = false;
    pthread_cond_broadcast(&s->cv);
    pthread_mutex_unlock(&s->mu);
    return (jlong)s->framesConsumed;
}

// Releases a claimed interface via raw usbfs, WITHOUT Android's auto-reconnect of the kernel
// driver (UsbDeviceConnection.releaseInterface() reconnects immediately, which re-probes the
// streaming interface before the control interface and leaves snd-usb-audio broken).
JNIEXPORT jint JNICALL
Java_com_recordcollection_app_usb_UsbNative_nativeRelease(JNIEnv*, jobject, jint fd, jint ifno) {
    unsigned int n = (unsigned int)ifno;
    if (ioctl(fd, USBDEVFS_RELEASEINTERFACE, &n) < 0) return errno;
    return 0;
}

// Re-binds the kernel driver (snd-usb-audio) to an interface after we released it, so Android's
// normal audio path works again. Call after releaseInterface(). Returns 0 or errno.
JNIEXPORT jint JNICALL
Java_com_recordcollection_app_usb_UsbNative_nativeReattach(JNIEnv*, jobject, jint fd, jint ifno) {
    struct usbdevfs_ioctl cmd;
    memset(&cmd, 0, sizeof(cmd));
    cmd.ifno = ifno;
    cmd.ioctl_code = USBDEVFS_CONNECT;
    cmd.data = nullptr;
    if (ioctl(fd, USBDEVFS_IOCTL, &cmd) < 0) return errno;
    return 0;
}

// USB bus speed of the device: 1 low, 2 full, 3 high, 5 super. 0 if unknown.
JNIEXPORT jint JNICALL
Java_com_recordcollection_app_usb_UsbNative_nativeSpeed(JNIEnv*, jobject, jint fd) {
    int r = ioctl(fd, USBDEVFS_GET_SPEED, 0);
    return r < 0 ? 0 : r;
}

JNIEXPORT void JNICALL
Java_com_recordcollection_app_usb_UsbAudioOutput_nativeClose(JNIEnv*, jobject) {
    Stream* s = g;
    if (!s) return;
    s->stopping = true;
    pthread_mutex_lock(&s->mu);
    pthread_cond_broadcast(&s->cv);
    pthread_mutex_unlock(&s->mu);
    // Cancel whatever is queued so the worker's blocking REAPURB returns.
    for (int i = 0; i < kUrbCount; i++) ioctl(s->fd, USBDEVFS_DISCARDURB, s->urbs[i]);
    for (int i = 0; i < kFbUrbCount; i++) if (s->fbUrbs[i]) ioctl(s->fd, USBDEVFS_DISCARDURB, s->fbUrbs[i]);
    if (s->workerStarted) pthread_join(s->worker, nullptr);
    for (;;) {                                       // reap anything the worker left behind
        struct usbdevfs_urb* left = nullptr;
        if (ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &left) < 0) { if (errno == EINTR) continue; break; }
    }
    for (int i = 0; i < kUrbCount; i++) { free(s->urbs[i]); free(s->bufs[i]); }
    for (int i = 0; i < kFbUrbCount; i++) { free(s->fbUrbs[i]); free(s->fbBufs[i]); }
    LOGI("closed (underruns=%ld packets=%ld err=%d fbUpdates=%ld fbQ16=%llu)", (long)s->underruns,
         (long)s->packetsSent, (int)s->lastError, (long)s->fbUpdates, (unsigned long long)s->fbQ16.load());
    g = nullptr;
    delete s;
}

} // extern "C"
