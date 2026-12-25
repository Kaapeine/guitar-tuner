#include "Engine.h"

#include <android/log.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <thread>

#define LOG_TAG "TunerEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {
int64_t latencyMicros(oboe::AudioStream *s) {
    auto r = s->calculateLatencyMillis();
    return r ? static_cast<int64_t>(r.value() * 1000.0) : -1;
}
} // namespace

oboe::Result Engine::startEngine(const Config &config) {
    std::lock_guard<std::mutex> lock(mLock);
    closeLocked();
    mConfig = config;
    return openLocked(config);
}

void Engine::stopEngine() {
    std::lock_guard<std::mutex> lock(mLock);
    closeLocked();
}

bool Engine::isRunning() {
    std::lock_guard<std::mutex> lock(mLock);
    return mRunning;
}

oboe::Result Engine::openLocked(const Config &config) {
    // Output first: its native rate decides the rate for both, so the input is what gets
    // resampled if anything does (the output path is the latency-critical one).
    oboe::AudioStreamBuilder out;
    out.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setSampleRate(kSampleRate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    oboe::Result r = out.openStream(mOut);
    if (r != oboe::Result::OK) {
        LOGW("Output open failed: %s", oboe::convertToText(r));
        mOut.reset();
        return r;
    }
    mOutChannels = mOut->getChannelCount();

    if (config.input) {
        oboe::AudioStreamBuilder in;
        in.setDirection(oboe::Direction::Input)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Mono)
            ->setSampleRate(mOut->getSampleRate())
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
            ->setInputPreset(config.inputPreset)
            // Read non-blockingly from the output callback (FullDuplexStream); no callback of its own.
            ->setErrorCallback(this);
        // Large input buffer: the input is drained every output callback, the size only bounds how
        // much can pile up if a callback is late.
        in.setBufferCapacityInFrames(mOut->getBufferCapacityInFrames() * 2);
        r = in.openStream(mIn);
        if (r != oboe::Result::OK) {
            LOGW("Input open failed: %s", oboe::convertToText(r));
            mOut->close();
            mOut.reset();
            mIn.reset();
            return r;
        }
    }
    mHasInput = mIn != nullptr;

    const int32_t burst = mOut->getFramesPerBurst();
    mOut->setBufferSizeInFrames(std::max(1, config.bufferBursts) * burst);

    setSharedInputStream(mIn);
    setSharedOutputStream(mOut);
    mAppliedGain = 0.f;
    collectSongsLocked();
    mPlayer.prepare(mOut->getSampleRate());
    if (mRecRing.empty()) mRecRing.assign(kRecRing, 0.f);
    r = start();
    if (r != oboe::Result::OK) {
        LOGW("Start failed: %s", oboe::convertToText(r));
        closeLocked();
        return r;
    }
    mRunning = true;
    LOGI("Started: %d Hz, burst %d, buffer %d, out MMAP %d, in MMAP %d, preset %d",
         mOut->getSampleRate(), burst, mOut->getBufferSizeInFrames(),
         oboe::OboeExtensions::isMMapUsed(mOut.get()), mIn ? oboe::OboeExtensions::isMMapUsed(mIn.get()) : -1,
         static_cast<int>(config.inputPreset));
    return oboe::Result::OK;
}

void Engine::closeLocked() {
    if (mRunning) LOGI("Stopping");
    if (mOut || mIn) stop();
    if (mOut) mOut->close();
    if (mIn) mIn->close();
    mOut.reset();
    mIn.reset();
    setSharedInputStream(mIn);
    setSharedOutputStream(mOut);
    mRunning = false;
    if (mRecActive.exchange(false)) mRecEnd.store(static_cast<int32_t>(RecEnd::Stopped));
    mRecArmed.store(false);
    // The callback has stopped, so the calibration pointers are ours to free.
    delete mActiveCal;
    mActiveCal = nullptr;
    delete mPendingCal.exchange(nullptr);
    delete mDoneCal.exchange(nullptr);
    collectSongsLocked();
}

void Engine::collectSongsLocked() {
    delete mPlayer.retired.exchange(nullptr, std::memory_order_acq_rel);
    delete mPlayer.retiredTake.exchange(nullptr, std::memory_order_acq_rel);
    delete mPlayer.retiredStems.exchange(nullptr, std::memory_order_acq_rel);
    if (!mRunning) {
        if (Player::Stems *s = mPlayer.pendingStems.exchange(nullptr, std::memory_order_acq_rel)) {
            delete mPlayer.currentStems;
            mPlayer.currentStems = s;
        }
    }
    if (!mRunning) {
        if (Player::Take *t = mPlayer.pendingTake.exchange(nullptr, std::memory_order_acq_rel)) {
            delete mPlayer.currentTake;
            mPlayer.currentTake = t;
        }
    }
    if (!mRunning) {
        // No callback: a song it never picked up can be adopted here.
        if (Player::Song *p = mPlayer.pending.exchange(nullptr, std::memory_order_acq_rel)) {
            delete mPlayer.current;
            mPlayer.resetForSong(p);
        }
    }
}

void Engine::swapSongLocked(Player::Song *song) {
    mPlayer.playing.store(false, std::memory_order_relaxed);
    collectSongsLocked();
    if (!mRunning) {
        delete mPlayer.current;
        mPlayer.resetForSong(song);
        return;
    }
    // Hand it to the audio thread and wait (briefly) for it to be picked up, so the old song
    // can be freed here rather than on the audio thread.
    delete mPlayer.pending.exchange(song, std::memory_order_acq_rel); // never picked up: safe
    for (int i = 0; i < 250 && mPlayer.pending.load(std::memory_order_acquire); ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    // The callback stores retired just after taking pending; give it a moment.
    std::this_thread::sleep_for(std::chrono::milliseconds(1));
    delete mPlayer.retired.exchange(nullptr, std::memory_order_acq_rel);
}

int64_t Engine::loadTake(const std::string &path, int64_t start) {
    Player::Take *take = Player::readTake(path, start);
    if (!take) return -1;
    const int64_t frames = take->frames;
    std::lock_guard<std::mutex> lock(mLock);
    collectSongsLocked();
    if (!mRunning) {
        delete mPlayer.currentTake;
        mPlayer.currentTake = take;
        return frames;
    }
    delete mPlayer.pendingTake.exchange(take, std::memory_order_acq_rel);
    for (int i = 0; i < 250 && mPlayer.pendingTake.load(std::memory_order_acquire); ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(1));
    delete mPlayer.retiredTake.exchange(nullptr, std::memory_order_acq_rel);
    return frames;
}

void Engine::unloadTake() {
    // An empty take, swapped in the same way, so the old one is freed off the audio thread.
    std::lock_guard<std::mutex> lock(mLock);
    collectSongsLocked();
    if (!mRunning) {
        delete mPlayer.currentTake;
        mPlayer.currentTake = nullptr;
        return;
    }
    delete mPlayer.pendingTake.exchange(new Player::Take(), std::memory_order_acq_rel);
    for (int i = 0; i < 250 && mPlayer.pendingTake.load(std::memory_order_acquire); ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(1));
    delete mPlayer.retiredTake.exchange(nullptr, std::memory_order_acq_rel);
}

bool Engine::loadStems(const std::vector<std::string> &paths) {
    Player::Stems *stems = Player::readStems(paths);
    if (!stems) return false;
    std::lock_guard<std::mutex> lock(mLock);
    collectSongsLocked();
    if (!mRunning) {
        delete mPlayer.currentStems;
        mPlayer.currentStems = stems;
        return true;
    }
    delete mPlayer.pendingStems.exchange(stems, std::memory_order_acq_rel);
    for (int i = 0; i < 250 && mPlayer.pendingStems.load(std::memory_order_acquire); ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(1));
    delete mPlayer.retiredStems.exchange(nullptr, std::memory_order_acq_rel);
    return true;
}

void Engine::setRecordArmed(bool armed) {
    if (armed) {
        // Fresh take: drop anything left in the ring.
        mRecRead.store(mRecWrite.load(std::memory_order_acquire), std::memory_order_release);
        mRecFrames.store(0, std::memory_order_relaxed);
        mRecEnd.store(0, std::memory_order_relaxed);
    }
    mRecArmed.store(armed, std::memory_order_release);
}

Engine::RecState Engine::recState() {
    RecState s;
    s.armed = mRecArmed.load(std::memory_order_acquire);
    s.active = mRecActive.load(std::memory_order_acquire);
    s.startSong = mRecStartSong.load(std::memory_order_acquire);
    s.frames = mRecFrames.load(std::memory_order_relaxed);
    s.end = static_cast<RecEnd>(mRecEnd.load(std::memory_order_acquire));
    return s;
}

int32_t Engine::readRecorded(float *dst, int32_t max) {
    if (mRecRing.empty()) return 0;
    const uint64_t r = mRecRead.load(std::memory_order_relaxed);
    const uint64_t w = mRecWrite.load(std::memory_order_acquire);
    const auto n = static_cast<int32_t>(std::min<uint64_t>(w - r, static_cast<uint64_t>(max)));
    for (int32_t i = 0; i < n; ++i) dst[i] = mRecRing[(r + i) % kRecRing];
    mRecRead.store(r + n, std::memory_order_release);
    return n;
}

void Engine::endRecording(RecEnd why) {
    mRecEnd.store(static_cast<int32_t>(why), std::memory_order_release);
    mRecActive.store(false, std::memory_order_release);
    mRecArmed.store(false, std::memory_order_release);
    mPlayer.takeMuted.store(false, std::memory_order_relaxed);
}

void Engine::record(const float *in, int numInputFrames) {
    const bool armed = mRecArmed.load(std::memory_order_acquire);
    bool active = mRecActive.load(std::memory_order_relaxed);
    if (!active) {
        // Start on a callback that plays the song without a jump in it, so the take's first
        // frame has one well-defined song position.
        if (!armed || !mPlayer.renderedPlaying || mPlayer.jumped) return;
        mRecStartSong.store(mPlayer.outputStart, std::memory_order_release);
        mPlayer.takeMuted.store(true, std::memory_order_relaxed);
        mRecActive.store(true, std::memory_order_release);
        active = true;
    }
    if (!armed) {
        endRecording(RecEnd::None);
        return;
    }
    if (!mPlayer.renderedPlaying) {
        endRecording(RecEnd::Stopped);
        return;
    }
    if (mPlayer.jumped) {
        endRecording(RecEnd::Jump);
        return;
    }
    const uint64_t w = mRecWrite.load(std::memory_order_relaxed);
    const uint64_t r = mRecRead.load(std::memory_order_acquire);
    if (w - r + static_cast<uint64_t>(numInputFrames) > kRecRing) {
        // Kotlin fell 8 s behind: a gap would misalign everything after it, so end here.
        endRecording(RecEnd::Overflow);
        return;
    }
    for (int i = 0; i < numInputFrames; ++i) mRecRing[(w + i) % kRecRing] = in[i];
    mRecWrite.store(w + numInputFrames, std::memory_order_release);
    mRecFrames.fetch_add(numInputFrames, std::memory_order_relaxed);
}

int64_t Engine::loadSong(const std::string &path) {
    Player::Song *song = Player::readSong(path);
    if (!song) return -1;
    const int64_t frames = song->frames;
    std::lock_guard<std::mutex> lock(mLock);
    swapSongLocked(song);
    return frames;
}

void Engine::unloadSong() {
    std::lock_guard<std::mutex> lock(mLock);
    swapSongLocked(new Player::Song());
}

Engine::PlayerState Engine::playerState() {
    std::lock_guard<std::mutex> lock(mLock);
    PlayerState st;
    st.frames = mPlayer.songFrames.load(std::memory_order_relaxed);
    st.playing = mPlayer.playing.load(std::memory_order_relaxed);
    st.readPos = mPlayer.readPos.load(std::memory_order_relaxed);
    int64_t behind = mPlayer.processingLatency.load(std::memory_order_relaxed);
    if (mOut) {
        if (auto ms = mOut->calculateLatencyMillis()) {
            behind += static_cast<int64_t>(ms.value() * mOut->getSampleRate() / 1000.0);
        }
    }
    int64_t heard = st.readPos;
    if (st.playing) {
        heard -= behind;
        // Just after a loop jump, what's heard is still the end of the loop.
        const int64_t a = mPlayer.loopA.load(), b = mPlayer.loopB.load();
        if (mPlayer.loopOn.load() && b > a && heard < a && st.readPos >= a) heard += b - a;
    }
    st.heardPos = std::clamp<int64_t>(heard, 0, st.frames);
    return st;
}

bool Engine::onError(oboe::AudioStream *stream, oboe::Result error) {
    // A disconnect (headphones plugged in or out, USB device removed) kills one or both
    // streams. Reopen the pair on the new default devices with the same config.
    LOGW("Stream error: %s", oboe::convertToText(error));
    std::lock_guard<std::mutex> lock(mLock);
    if (stream != mOut.get() && stream != mIn.get()) {
        // Already closed by us (the other stream's error got here first, or stopEngine ran).
        return true;
    }
    closeLocked();
    if (error == oboe::Result::ErrorDisconnected) {
        mRestarts.fetch_add(1, std::memory_order_relaxed);
        openLocked(mConfig);
    }
    return true;
}

void Engine::setMonitor(bool enabled, float gain) {
    mMonitorGain.store(gain, std::memory_order_relaxed);
    mMonitor.store(enabled, std::memory_order_relaxed);
}

bool Engine::startCalibration(std::vector<float> stimulus, int32_t captureFrames) {
    std::lock_guard<std::mutex> lock(mLock);
    if (!mRunning || !mIn) return false;
    auto *cal = new Calibration();
    cal->stimulus = std::move(stimulus);
    cal->capture.assign(static_cast<size_t>(captureFrames), 0.f);
    delete mDoneCal.exchange(nullptr);
    // If one is still pending (never adopted), replace it.
    delete mPendingCal.exchange(cal, std::memory_order_acq_rel);
    return true;
}

std::vector<float> Engine::takeCalibrationCapture() {
    Calibration *cal = mDoneCal.exchange(nullptr, std::memory_order_acq_rel);
    if (!cal) return {};
    std::vector<float> out = std::move(cal->capture);
    delete cal;
    return out;
}

oboe::Result Engine::start() {
    return mHasInput ? FullDuplexStream::start() : mOut->requestStart();
}

oboe::DataCallbackResult Engine::onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) {
    if (mHasInput) return FullDuplexStream::onAudioReady(stream, audioData, numFrames);
    std::fill_n(static_cast<float *>(audioData), static_cast<size_t>(numFrames) * mOutChannels, 0.f);
    return onBothStreamsReady(nullptr, 0, audioData, numFrames);
}

oboe::DataCallbackResult Engine::onBothStreamsReady(
    const void *inputData, int numInputFrames, void *outputData, int numOutputFrames) {
    const auto *in = static_cast<const float *>(inputData);
    auto *out = static_cast<float *>(outputData); // FullDuplexStream has zeroed it
    const int ch = mOutChannels;

    if (mHasInput && numInputFrames < numOutputFrames) mInputShort.fetch_add(1, std::memory_order_relaxed);

    float peak = 0.f;
    for (int i = 0; i < numInputFrames; ++i) peak = std::max(peak, std::fabs(in[i]));
    if (peak > mInputPeak.load(std::memory_order_relaxed)) {
        mInputPeak.store(peak, std::memory_order_relaxed);
    }

    if (!mActiveCal) mActiveCal = mPendingCal.exchange(nullptr, std::memory_order_acq_rel);
    if (Calibration *cal = mActiveCal) {
        // Input and output positions are counted separately: an input-short callback must not
        // shift the capture relative to the input stream's own timeline.
        for (int i = 0; i < numOutputFrames; ++i) {
            const size_t k = cal->outPos + i;
            const float s = k < cal->stimulus.size() ? cal->stimulus[k] : 0.f;
            for (int c = 0; c < ch; ++c) out[i * ch + c] = s;
        }
        cal->outPos += numOutputFrames;
        const size_t room = cal->capture.size() - cal->inPos;
        const size_t n = std::min(room, static_cast<size_t>(numInputFrames));
        std::copy(in, in + n, cal->capture.begin() + static_cast<long>(cal->inPos));
        cal->inPos += n;
        if (cal->inPos >= cal->capture.size()) {
            mDoneCal.store(cal, std::memory_order_release);
            mActiveCal = nullptr;
        }
        mAppliedGain = 0.f; // monitoring fades back in afterwards
        return oboe::DataCallbackResult::Continue;
    }

    mPlayer.render(out, numOutputFrames, ch);
    record(in, numInputFrames);

    const float target = mMonitor.load(std::memory_order_relaxed)
                             ? mMonitorGain.load(std::memory_order_relaxed)
                             : 0.f;
    if (target != 0.f || mAppliedGain != 0.f) {
        const int n = std::min(numInputFrames, numOutputFrames);
        const float step = n > 0 ? (target - mAppliedGain) / static_cast<float>(n) : 0.f;
        float g = mAppliedGain;
        for (int i = 0; i < n; ++i) {
            g += step;
            const float s = in[i] * g;
            for (int c = 0; c < ch; ++c) out[i * ch + c] += s;
        }
        mAppliedGain = target;
    }

    for (int i = 0; i < numOutputFrames * ch; ++i) out[i] = std::clamp(out[i], -1.f, 1.f);
    return oboe::DataCallbackResult::Continue;
}

Engine::Info Engine::info() {
    std::lock_guard<std::mutex> lock(mLock);
    Info i;
    i.restarts = mRestarts.load(std::memory_order_relaxed);
    i.inputShortCallbacks = mInputShort.load(std::memory_order_relaxed);
    if (!mOut) return i;
    i.sampleRate = mOut->getSampleRate();
    i.audioApi = static_cast<int32_t>(mOut->getAudioApi());
    i.outFramesPerBurst = mOut->getFramesPerBurst();
    i.outBufferSize = mOut->getBufferSizeInFrames();
    i.outBufferCapacity = mOut->getBufferCapacityInFrames();
    i.outChannels = mOut->getChannelCount();
    i.outExclusive = mOut->getSharingMode() == oboe::SharingMode::Exclusive;
    i.outLowLatency = mOut->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
    i.outMMap = oboe::OboeExtensions::isMMapUsed(mOut.get());
    if (auto x = mOut->getXRunCount()) i.outXRuns = x.value();
    i.outLatencyMicros = latencyMicros(mOut.get());
    i.outDeviceId = mOut->getDeviceId();
    if (!mIn) return i;
    i.inFramesPerBurst = mIn->getFramesPerBurst();
    i.inExclusive = mIn->getSharingMode() == oboe::SharingMode::Exclusive;
    i.inLowLatency = mIn->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
    i.inMMap = oboe::OboeExtensions::isMMapUsed(mIn.get());
    if (auto x = mIn->getXRunCount()) i.inXRuns = x.value();
    i.inLatencyMicros = latencyMicros(mIn.get());
    i.inDeviceId = mIn->getDeviceId();
    i.inputPreset = static_cast<int32_t>(mIn->getInputPreset());
    return i;
}
