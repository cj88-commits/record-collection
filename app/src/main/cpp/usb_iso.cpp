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

constexpr int kPacketsPerUrb = 8;     // 8 ms of audio per URB
constexpr int kUrbCount = 8;          // 64 ms in flight
constexpr int kRingMs = 500;          // ring buffer capacity
constexpr int kStartMs = 100;         // prefill before the stream starts

struct Stream {
    int fd = -1;
    int ep = 0;
    int rate = 0;
    int frameBytes = 0;               // channels * bytes per sample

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
    pthread_mutex_lock(&s->mu);
    for (int k = 0; k < kPacketsPerUrb; k++) {
        s->acc += s->rate;
        int frames = s->acc / 1000;
        s->acc %= 1000;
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
    s->packetsSent += kPacketsPerUrb;
}

bool submit(Stream* s, int i) {
    struct usbdevfs_urb* u = s->urbs[i];
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = (unsigned char)s->ep;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = s->bufs[i];
    u->number_of_packets = kPacketsPerUrb;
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

void* workerMain(void* arg) {
    Stream* s = (Stream*)arg;
    // Wait for prefill so playback starts with real audio rather than silence.
    pthread_mutex_lock(&s->mu);
    size_t startBytes = (size_t)s->rate * s->frameBytes * kStartMs / 1000;
    while (!s->stopping && !s->draining && s->fill < startBytes)
        pthread_cond_wait(&s->cv, &s->mu);
    pthread_mutex_unlock(&s->mu);

    int inflight = 0;
    if (!s->stopping) {
        for (int i = 0; i < kUrbCount; i++) {
            fillUrb(s, i);
            if (!submit(s, i)) { s->stopping = true; break; }
            inflight++;
        }
    }
    while (inflight > 0) {
        struct usbdevfs_urb* done = nullptr;
        if (ioctl(s->fd, USBDEVFS_REAPURB, &done) < 0) {
            if (errno == EINTR) continue;
            s->lastError = errno;
            LOGE("REAPURB failed: %s", strerror(errno));
            break;
        }
        inflight--;
        if (s->stopping) continue;                 // draining outstanding URBs after stop
        int i = (int)(intptr_t)done->usercontext;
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
                                                           jint rate, jint frameBytes, jboolean paused) {
    if (g) return JNI_FALSE;
    Stream* s = new Stream();
    s->fd = fd; s->ep = ep; s->rate = rate; s->frameBytes = frameBytes; s->paused = paused;
    s->ring.resize((size_t)rate * frameBytes * kRingMs / 1000);
    s->maxPacketBytes = (size_t)((rate + 999) / 1000) * frameBytes;
    for (int i = 0; i < kUrbCount; i++) {
        s->urbs[i] = (struct usbdevfs_urb*)calloc(1, sizeof(struct usbdevfs_urb) +
            kPacketsPerUrb * sizeof(struct usbdevfs_iso_packet_desc));
        s->bufs[i] = (uint8_t*)calloc(1, s->maxPacketBytes * kPacketsPerUrb);
    }
    if (pthread_create(&s->worker, nullptr, workerMain, s) != 0) {
        LOGE("pthread_create failed");
        delete s;
        return JNI_FALSE;
    }
    s->workerStarted = true;
    g = s;
    LOGI("opened fd=%d ep=0x%02x rate=%d frameBytes=%d", fd, ep, rate, frameBytes);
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
    pthread_mutex_lock(&s->mu);
    while (done < len && !s->stopping) {
        size_t space = s->ring.size() - s->fill;
        if (space == 0) {
            if (!block) break;
            struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts);
            ts.tv_nsec += 20 * 1000000; if (ts.tv_nsec >= 1000000000) { ts.tv_sec++; ts.tv_nsec -= 1000000000; }
            pthread_cond_timedwait(&s->cv, &s->mu, &ts);
            continue;
        }
        size_t n = std::min(space, (size_t)(len - done));
        size_t first = std::min(n, s->ring.size() - s->head);
        memcpy(&s->ring[s->head], src + off + done, first);
        if (n > first) memcpy(&s->ring[0], src + off + done + first, n - first);
        s->head = (s->head + n) % s->ring.size();
        s->fill += n;
        done += (int)n;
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
    if (s->workerStarted) pthread_join(s->worker, nullptr);
    for (int i = 0; i < kUrbCount; i++) { free(s->urbs[i]); free(s->bufs[i]); }
    LOGI("closed (underruns=%ld packets=%ld err=%d)", (long)s->underruns, (long)s->packetsSent, (int)s->lastError);
    g = nullptr;
    delete s;
}

} // extern "C"
