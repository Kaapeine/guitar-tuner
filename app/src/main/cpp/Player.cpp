#include "Player.h"

#include <algorithm>
#include <cmath>
#include <cstdio>

namespace {
constexpr float kScale = 1.f / 32768.f;
}

Player::Song *Player::readSong(const std::string &path) {
    FILE *f = std::fopen(path.c_str(), "rb");
    if (!f) return nullptr;
    std::fseek(f, 0, SEEK_END);
    const long bytes = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    if (bytes <= 0) {
        std::fclose(f);
        return nullptr;
    }
    auto *s = new Song();
    s->frames = bytes / 4; // 2 channels × 2 bytes
    s->pcm.resize(static_cast<size_t>(s->frames) * 2);
    const size_t got = std::fread(s->pcm.data(), 2, s->pcm.size(), f);
    std::fclose(f);
    if (got != s->pcm.size()) {
        delete s;
        return nullptr;
    }
    return s;
}

void Player::prepare(int32_t sampleRate) {
    // splitComputation spreads each STFT block's work over several callbacks, so no single
    // callback takes a CPU spike, at the cost of one more interval of latency.
    mStretch.presetDefault(2, static_cast<float>(sampleRate), true);
    mInL.assign(kMaxBlock, 0.f);
    mInR.assign(kMaxBlock, 0.f);
    mOutL.assign(kMaxBlock, 0.f);
    mOutR.assign(kMaxBlock, 0.f);
    mPreL.assign(static_cast<size_t>(mStretch.seekLength()), 0.f);
    mPreR.assign(static_cast<size_t>(mStretch.seekLength()), 0.f);
    mStretching = false;
    mAppliedSemitones = 0.f;
    mNeedPreroll = true;
    mPrepared = true;
}

void Player::resetForSong(Song *song) {
    current = song;
    mPos = 0;
    readPos.store(0, std::memory_order_relaxed);
    songFrames.store(song ? song->frames : 0, std::memory_order_relaxed);
    mNeedPreroll = true;
}

bool Player::readAdvance(float *l, float *r, int n) {
    const Song *s = current;
    const int64_t a = loopA.load(std::memory_order_relaxed);
    const int64_t b = loopB.load(std::memory_order_relaxed);
    const bool loop = loopOn.load(std::memory_order_relaxed) && b > a;
    bool ended = false;
    for (int i = 0; i < n; ++i) {
        if (loop && (mPos >= b || mPos < a)) mPos = a;
        if (mPos >= s->frames) {
            l[i] = r[i] = 0.f;
            ended = true;
            continue;
        }
        const size_t k = static_cast<size_t>(mPos) * 2;
        l[i] = s->pcm[k] * kScale;
        r[i] = s->pcm[k + 1] * kScale;
        ++mPos;
    }
    return ended;
}

void Player::readBehind(float *l, float *r, int n) {
    const Song *s = current;
    for (int i = 0; i < n; ++i) {
        const int64_t p = mPos - n + i;
        if (p < 0 || p >= s->frames) {
            l[i] = r[i] = 0.f;
        } else {
            l[i] = s->pcm[static_cast<size_t>(p) * 2] * kScale;
            r[i] = s->pcm[static_cast<size_t>(p) * 2 + 1] * kScale;
        }
    }
}

void Player::render(float *out, int numFrames, int channels) {
    // Adopt a newly loaded song; the old one goes to retired for the engine to free. Only one
    // old song can wait there, so don't adopt until the last one was freed.
    if (!retired.load(std::memory_order_acquire)) {
        if (Song *next = pending.exchange(nullptr, std::memory_order_acq_rel)) {
            retired.store(current, std::memory_order_release);
            resetForSong(next);
        }
    }
    Song *s = current;
    if (!s || !mPrepared) return;

    const int64_t seek = seekTo.exchange(-1, std::memory_order_relaxed);
    if (seek >= 0) {
        mPos = std::clamp<int64_t>(seek, 0, s->frames);
        mNeedPreroll = true;
    }

    const float semis = transpose.load(std::memory_order_relaxed);
    const bool stretch = std::fabs(semis) > 0.01f;
    if (stretch != mStretching) {
        mStretching = stretch;
        mStretch.reset();
        mNeedPreroll = true;
    }
    if (stretch && semis != mAppliedSemitones) {
        mStretch.setTransposeSemitones(semis);
        mAppliedSemitones = semis;
    }
    processingLatency.store(stretch ? mStretch.inputLatency() + mStretch.outputLatency() : 0,
                            std::memory_order_relaxed);

    if (!playing.load(std::memory_order_relaxed)) {
        readPos.store(mPos, std::memory_order_relaxed);
        return;
    }

    if (stretch && mNeedPreroll) {
        // Give the stretcher the audio just before the read head, so its output starts there
        // instead of fading in from silence.
        const int n = static_cast<int>(mPreL.size());
        readBehind(mPreL.data(), mPreR.data(), n);
        float *pre[2] = {mPreL.data(), mPreR.data()};
        mStretch.seek(pre, n, 1.0);
    }
    mNeedPreroll = false;

    const float g = gain.load(std::memory_order_relaxed);
    bool ended = false;
    for (int done = 0; done < numFrames;) {
        const int n = std::min(kMaxBlock, numFrames - done);
        ended |= readAdvance(mInL.data(), mInR.data(), n);
        const float *l = mInL.data();
        const float *r = mInR.data();
        if (stretch) {
            float *in[2] = {mInL.data(), mInR.data()};
            float *outs[2] = {mOutL.data(), mOutR.data()};
            mStretch.process(in, n, outs, n);
            l = mOutL.data();
            r = mOutR.data();
        }
        float *o = out + static_cast<size_t>(done) * channels;
        if (channels >= 2) {
            for (int i = 0; i < n; ++i) {
                o[i * channels] += l[i] * g;
                o[i * channels + 1] += r[i] * g;
            }
        } else {
            for (int i = 0; i < n; ++i) o[i] += 0.5f * (l[i] + r[i]) * g;
        }
        done += n;
    }
    readPos.store(mPos, std::memory_order_relaxed);
    if (ended) playing.store(false, std::memory_order_relaxed);
}
