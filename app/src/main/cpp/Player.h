#pragma once

#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

#include "signalsmith-stretch/signalsmith-stretch.h"

/**
 * Plays one song (16-bit stereo PCM at the engine's rate, decoded and resampled in Kotlin) into
 * the engine's output, with seek, an A–B loop and transpose; and the user's recorded take
 * (mono), lined up with the song by song frame.
 *
 * Stems (parts separated out of the song, same length) can each be turned up or down, along
 * with everything else in the song, which isn't stored but is the song minus its stems:
 *   rest·(song − Σ stem) + Σ gain·stem  =  rest·song + Σ (gain − rest)·stem
 * so with all gains equal this is exactly the original.
 *
 * Transpose runs the song through Signalsmith Stretch at a 1:1 time ratio. Within ±0.01
 * semitones the stretcher is bypassed (cleaner and cheaper); switching in or out of it is a
 * small audible jump, which is acceptable for a user-initiated change.
 *
 * Threads: [render] runs on the audio thread. Everything else is called from Kotlin with the
 * engine's lock held, and talks to [render] through atomics. Songs are swapped through a
 * hand-off (see Engine::loadSong) so the audio thread never frees memory.
 */
class Player {
public:
    struct Song {
        std::vector<int16_t> pcm; // interleaved L, R
        int64_t frames = 0;
    };

    /** A recording: take frame k sits at song frame [start] + k. Never transposed. */
    struct Take {
        std::vector<int16_t> pcm; // mono
        int64_t start = 0;
        int64_t frames = 0;
    };

    static constexpr int kMaxStems = 6;
    /** Each interleaved L, R, frame for frame with the song. */
    struct Stems {
        std::vector<std::vector<int16_t>> pcm;
    };

    /** Reads a raw PCM file; nullptr if it can't be read. */
    static Song *readSong(const std::string &path);
    static Take *readTake(const std::string &path, int64_t start);
    static Stems *readStems(const std::vector<std::string> &paths);

    /** Allocates the stretcher and buffers. Not on the audio thread; not while it runs. */
    void prepare(int32_t sampleRate);

    /** Adds the song into [out] (interleaved, [channels] wide). Audio thread. */
    void render(float *out, int numFrames, int channels);

    // Song hand-off: the engine publishes into pending; render adopts it when retired is
    // empty, moving the old song to retired for the engine to free.
    std::atomic<Song *> pending{nullptr};
    std::atomic<Song *> retired{nullptr};
    /** Only touched by the audio thread, or by the engine while the stream is stopped. */
    Song *current = nullptr;

    // Same hand-off for the take.
    std::atomic<Take *> pendingTake{nullptr};
    std::atomic<Take *> retiredTake{nullptr};
    Take *currentTake = nullptr;
    // And for the stems.
    std::atomic<Stems *> pendingStems{nullptr};
    std::atomic<Stems *> retiredStems{nullptr};
    Stems *currentStems = nullptr;
    std::atomic<float> stemGain[kMaxStems] = {1.f, 1.f, 1.f, 1.f, 1.f, 1.f};
    /** Everything in the song that isn't in a loaded stem. */
    std::atomic<float> restGain{1.f};

    std::atomic<float> takeGain{1.f};
    /** Silences the take (while recording a new one) without unloading it. */
    std::atomic<bool> takeMuted{false};

    std::atomic<bool> playing{false};
    std::atomic<int64_t> seekTo{-1};
    std::atomic<int64_t> loopA{0};
    std::atomic<int64_t> loopB{0};
    std::atomic<bool> loopOn{false};
    std::atomic<float> transpose{0.f};
    std::atomic<float> gain{1.f};

    // Published by render for the UI.
    std::atomic<int64_t> readPos{0};
    std::atomic<int64_t> songFrames{0};
    /** Frames between reading the song and the audio leaving the stretcher (0 when bypassed). */
    std::atomic<int32_t> processingLatency{0};

    /** Called after adopting a new song (audio thread) or swapping directly (engine). */
    void resetForSong(Song *song);

    // Set by render for the engine's recorder, read on the audio thread right after it.
    /** Whether this callback played the song. */
    bool renderedPlaying = false;
    /** The song frame that this callback's first output frame carries (after transpose delay). */
    int64_t outputStart = 0;
    /** A seek or loop jump happened during this callback. */
    bool jumped = false;

private:
    static constexpr int kMaxBlock = 1024;

    /** Fills [n] frames of planar input from the read head, applying the loop. */
    bool readAdvance(float *l, float *r, int n);
    /** The [n] frames just before the read head, without moving it (stretcher pre-roll). */
    void readBehind(float *l, float *r, int n);

    /** The song at frame [p], with the stem mix applied. */
    void mixFrame(int64_t p, float *l, float *r) const;
    /** Moves the mix gains one frame towards their targets, so changes don't click. */
    void stepGains();

    float mStemGain[kMaxStems] = {1.f, 1.f, 1.f, 1.f, 1.f, 1.f};
    float mRestGain = 1.f;

    /** Adopts pending songs, takes and stems. Audio thread. */
    void adopt();

    signalsmith::stretch::SignalsmithStretch<float> mStretch;
    bool mPrepared = false;
    bool mStretching = false;
    bool mNeedPreroll = false;
    float mAppliedSemitones = 0.f;
    int64_t mPos = 0;
    std::vector<float> mInL, mInR, mOutL, mOutR, mPreL, mPreR;
    /** Song frame of each frame read this block; −1 past the end. */
    std::vector<int64_t> mPosLog;
};
