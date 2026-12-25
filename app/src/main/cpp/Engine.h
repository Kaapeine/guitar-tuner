#pragma once

#include <oboe/Oboe.h>

#include "Player.h"

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <vector>

/**
 * One full-duplex audio engine: a mono float input stream and a stereo float output stream at
 * the same sample rate, driven by the output stream's callback (oboe::FullDuplexStream reads
 * the input non-blockingly inside it). Everything that has to be sample-aligned with what's
 * playing (monitoring, song playback, recording) happens in onBothStreamsReady. Without
 * microphone access it runs with the output alone, and there are never any input frames.
 *
 * Threads: the public methods are called from Kotlin (any thread) and take mLock; the audio
 * callback never locks. They talk through atomics, plus the calibration hand-off below.
 */
class Engine : public oboe::FullDuplexStream, public oboe::AudioStreamErrorCallback {
public:
    /** Every stream runs at this rate (Oboe converts if the device differs); songs are stored at it. */
    static constexpr int32_t kSampleRate = 48000;

    struct Config {
        oboe::InputPreset inputPreset = oboe::InputPreset::VoiceRecognition;
        /** Output buffer size in bursts: lower is less latency, but more risk of glitches. */
        int32_t bufferBursts = 2;
        /** Open the microphone too. False plays only: no monitoring, recording or calibration. */
        bool input = true;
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

    /** Opens and starts the streams; stops any that are running first. */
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

    /** Loads a raw 16-bit stereo PCM file at kSampleRate; returns its frames, or −1. Paused. */
    int64_t loadSong(const std::string &path);
    void unloadSong();

    struct PlayerState {
        int64_t frames = 0;
        bool playing = false;
        int64_t readPos = 0;
        /** What's coming out of the speaker now: read head minus processing and output latency. */
        int64_t heardPos = 0;
    };
    PlayerState playerState();

    /** Transport and settings; safe from any thread. */
    Player &player() { return mPlayer; }

    /** Loads a raw 16-bit mono take whose frame 0 sits at song frame [start]; −1 on failure. */
    int64_t loadTake(const std::string &path, int64_t start);
    void unloadTake();
    /** Replaces the song's stems (an empty list unloads them). False if one can't be read. */
    bool loadStems(const std::vector<std::string> &paths);

    /**
     * Recording. While armed, the first callback that plays the song starts the take: from
     * then on every input frame goes into a ring buffer that Kotlin drains ([readRecorded]).
     * Input frame j of the take was captured while song frame (startSong + j − L) was being
     * heard, L being the measured round-trip latency; Kotlin applies L.
     *
     * The take ends when disarmed, or by itself when the song stops or jumps (seek, loop).
     */
    enum class RecEnd : int32_t { None = 0, Jump = 1, Stopped = 2, Overflow = 3 };
    struct RecState {
        bool armed = false;
        bool active = false;
        int64_t startSong = 0;
        int64_t frames = 0;
        RecEnd end = RecEnd::None;
    };
    void setRecordArmed(bool armed);
    RecState recState();
    /** Moves up to [max] recorded frames into [dst]; returns how many. */
    int32_t readRecorded(float *dst, int32_t max);

    // FullDuplexStream needs an input stream in both of these, so they handle there being none.
    oboe::Result start() override;
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) override;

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
    void swapSongLocked(Player::Song *song);
    /** Frees songs the audio thread has let go of, or never picked up while stopped. */
    void collectSongsLocked();

    Player mPlayer;

    /** Audio thread: the recording half of the callback. */
    void record(const float *in, int numInputFrames);
    void endRecording(RecEnd why);

    // Single-producer (audio thread) single-consumer (Kotlin) ring of mono input frames.
    static constexpr size_t kRecRing = 8 * kSampleRate; // 8 s of slack for a slow drain
    std::vector<float> mRecRing;
    std::atomic<uint64_t> mRecWrite{0};
    std::atomic<uint64_t> mRecRead{0};
    std::atomic<bool> mRecArmed{false};
    std::atomic<bool> mRecActive{false};
    std::atomic<int64_t> mRecStartSong{0};
    std::atomic<int64_t> mRecFrames{0};
    std::atomic<int32_t> mRecEnd{0};

    std::mutex mLock;
    Config mConfig;
    bool mRunning = false;
    std::shared_ptr<oboe::AudioStream> mIn;
    std::shared_ptr<oboe::AudioStream> mOut;
    int32_t mOutChannels = 2;
    /** Whether mIn is open. Set before the streams start, so the callback can read it. */
    bool mHasInput = false;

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
