#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <vector>

/**
 * One full-duplex audio engine: a mono float input stream and a stereo float output stream at
 * the same sample rate, driven by the output stream's callback (oboe::FullDuplexStream reads
 * the input non-blockingly inside it). Everything that has to be sample-aligned with what's
 * playing (monitoring now; recording and song playback later) happens in onBothStreamsReady.
 *
 * Threads: the public methods are called from Kotlin (any thread) and take mLock; the audio
 * callback never locks. They talk through atomics, plus the calibration hand-off below.
 */
class Engine : public oboe::FullDuplexStream, public oboe::AudioStreamErrorCallback {
public:
    struct Config {
        oboe::InputPreset inputPreset = oboe::InputPreset::VoiceRecognition;
        /** Output buffer size in bursts: lower is less latency, but more risk of glitches. */
        int32_t bufferBursts = 2;
    };

    /** Snapshot for the UI. Latencies are from stream timestamps; −1 when unknown. */
    struct Info {
        int32_t sampleRate = 0;
        int32_t audioApi = 0;
        int32_t outFramesPerBurst = 0, outBufferSize = 0, outBufferCapacity = 0, outChannels = 0;
        bool outExclusive = false, outLowLatency = false, outMMap = false;
        int32_t inFramesPerBurst = 0;
        bool inExclusive = false, inLowLatency = false, inMMap = false;
        int32_t outXRuns = 0, inXRuns = 0;
        int64_t inputShortCallbacks = 0;
        int64_t outLatencyMicros = -1, inLatencyMicros = -1;
        int64_t restarts = 0;
        int32_t outDeviceId = 0, inDeviceId = 0;
        int32_t inputPreset = 0;
    };

    /** Opens and starts both streams; stops any that are running first. */
    oboe::Result startEngine(const Config &config);
    void stopEngine();
    bool isRunning();
    Info info();

    void setMonitor(bool enabled, float gain);

    /** Highest |input sample| since the last call. */
    float takeInputPeak() { return mInputPeak.exchange(0.f, std::memory_order_relaxed); }

    /**
     * Plays [stimulus] from the next callback while recording [captureFrames] input frames.
     * Monitoring is muted meanwhile. Returns false if the engine isn't running.
     */
    bool startCalibration(std::vector<float> stimulus, int32_t captureFrames);

    /** The finished capture, or empty if still running (or none was started). */
    std::vector<float> takeCalibrationCapture();

    oboe::DataCallbackResult onBothStreamsReady(
        const void *inputData, int numInputFrames, void *outputData, int numOutputFrames) override;

    bool onError(oboe::AudioStream *stream, oboe::Result error) override;

private:
    struct Calibration {
        std::vector<float> stimulus;
        std::vector<float> capture;
        size_t outPos = 0;
        size_t inPos = 0;
    };

    oboe::Result openLocked(const Config &config);
    void closeLocked();

    std::mutex mLock;
    Config mConfig;
    bool mRunning = false;
    std::shared_ptr<oboe::AudioStream> mIn;
    std::shared_ptr<oboe::AudioStream> mOut;
    int32_t mOutChannels = 2;

    std::atomic<bool> mMonitor{false};
    std::atomic<float> mMonitorGain{1.f};
    float mAppliedGain = 0.f; // audio thread only: ramps toward the target to avoid clicks

    std::atomic<float> mInputPeak{0.f};
    std::atomic<int64_t> mInputShort{0};
    std::atomic<int64_t> mRestarts{0};

    // Calibration hand-off. Kotlin publishes into mPendingCal; the callback adopts it into
    // mActiveCal (audio thread only) and publishes it to mDoneCal when the capture is full.
    // Each pointer is owned by exactly one side at a time.
    std::atomic<Calibration *> mPendingCal{nullptr};
    Calibration *mActiveCal = nullptr;
    std::atomic<Calibration *> mDoneCal{nullptr};
};
