// JNI bindings for com.vathsa.tuner.audio.NativeEngine (a Kotlin object).

#include <jni.h>

#include <algorithm>
#include <string>
#include <vector>

#include "Engine.h"

namespace {
// One engine for the process: there's one audio device pair to drive. Never freed.
Engine &engine() {
    static auto *e = new Engine();
    return *e;
}
} // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeStart(JNIEnv *, jobject, jint inputPreset, jint bufferBursts, jboolean input) {
    Engine::Config c;
    c.inputPreset = static_cast<oboe::InputPreset>(inputPreset);
    c.bufferBursts = bufferBursts;
    c.input = input;
    return static_cast<jint>(engine().startEngine(c));
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeStop(JNIEnv *, jobject) {
    engine().stopEngine();
}

JNIEXPORT jboolean JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeIsRunning(JNIEnv *, jobject) {
    return engine().isRunning();
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSetMonitor(JNIEnv *, jobject, jboolean enabled, jfloat gain) {
    engine().setMonitor(enabled, gain);
}

JNIEXPORT jfloat JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeTakeInputPeak(JNIEnv *, jobject) {
    return engine().takeInputPeak();
}

JNIEXPORT jboolean JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeStartCalibration(
    JNIEnv *env, jobject, jfloatArray stimulus, jint captureFrames) {
    const jsize n = env->GetArrayLength(stimulus);
    std::vector<float> s(static_cast<size_t>(n));
    env->GetFloatArrayRegion(stimulus, 0, n, s.data());
    return engine().startCalibration(std::move(s), captureFrames);
}

JNIEXPORT jfloatArray JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeTakeCalibrationCapture(JNIEnv *env, jobject) {
    std::vector<float> c = engine().takeCalibrationCapture();
    if (c.empty()) return nullptr;
    jfloatArray a = env->NewFloatArray(static_cast<jsize>(c.size()));
    env->SetFloatArrayRegion(a, 0, static_cast<jsize>(c.size()), c.data());
    return a;
}

JNIEXPORT jlong JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeLoadSong(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    const std::string s(p);
    env->ReleaseStringUTFChars(path, p);
    return engine().loadSong(s);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeUnloadSong(JNIEnv *, jobject) {
    engine().unloadSong();
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSetPlaying(JNIEnv *, jobject, jboolean playing) {
    engine().player().playing.store(playing, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSeek(JNIEnv *, jobject, jlong frame) {
    engine().player().seekTo.store(frame < 0 ? 0 : frame, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSetLoop(JNIEnv *, jobject, jlong a, jlong b, jboolean on) {
    auto &p = engine().player();
    p.loopA.store(a, std::memory_order_relaxed);
    p.loopB.store(b, std::memory_order_relaxed);
    p.loopOn.store(on, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSetTranspose(JNIEnv *, jobject, jfloat semitones) {
    engine().player().transpose.store(semitones, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSetSongGain(JNIEnv *, jobject, jfloat gain) {
    engine().player().gain.store(gain, std::memory_order_relaxed);
}

JNIEXPORT jlong JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeLoadTake(JNIEnv *env, jobject, jstring path, jlong start) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    const std::string s(p);
    env->ReleaseStringUTFChars(path, p);
    return engine().loadTake(s, start);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeUnloadTake(JNIEnv *, jobject) {
    engine().unloadTake();
}

JNIEXPORT jboolean JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeLoadStems(JNIEnv *env, jobject, jobjectArray paths) {
    std::vector<std::string> v;
    for (jsize i = 0; i < env->GetArrayLength(paths); ++i) {
        auto js = static_cast<jstring>(env->GetObjectArrayElement(paths, i));
        const char *p = env->GetStringUTFChars(js, nullptr);
        v.emplace_back(p);
        env->ReleaseStringUTFChars(js, p);
        env->DeleteLocalRef(js);
    }
    return engine().loadStems(v);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSetStemMix(JNIEnv *env, jobject, jfloat rest, jfloatArray gains) {
    float g[Player::kMaxStems];
    const jsize n = std::min<jsize>(env->GetArrayLength(gains), Player::kMaxStems);
    env->GetFloatArrayRegion(gains, 0, n, g);
    auto &p = engine().player();
    p.restGain.store(rest, std::memory_order_relaxed);
    for (jsize i = 0; i < n; ++i) p.stemGain[i].store(g[i], std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSetTakeGain(JNIEnv *, jobject, jfloat gain) {
    engine().player().takeGain.store(gain, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeSetRecordArmed(JNIEnv *, jobject, jboolean armed) {
    engine().setRecordArmed(armed);
}

/** [armed, active, startSong, frames, end]. */
JNIEXPORT jlongArray JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeRecState(JNIEnv *env, jobject) {
    const Engine::RecState s = engine().recState();
    const jlong v[] = {s.armed, s.active, s.startSong, s.frames, static_cast<jlong>(s.end)};
    jlongArray a = env->NewLongArray(5);
    env->SetLongArrayRegion(a, 0, 5, v);
    return a;
}

JNIEXPORT jint JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeReadRecorded(JNIEnv *env, jobject, jfloatArray dst) {
    const jsize cap = env->GetArrayLength(dst);
    jfloat *d = env->GetFloatArrayElements(dst, nullptr);
    const jint n = engine().readRecorded(d, cap);
    env->ReleaseFloatArrayElements(dst, d, 0);
    return n;
}

/** [frames, playing, readPos, heardPos]. */
JNIEXPORT jlongArray JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativePlayerState(JNIEnv *env, jobject) {
    const Engine::PlayerState st = engine().playerState();
    const jlong v[] = {st.frames, st.playing, st.readPos, st.heardPos};
    jlongArray a = env->NewLongArray(4);
    env->SetLongArrayRegion(a, 0, 4, v);
    return a;
}

/** Packs Engine::Info into a long[]; NativeEngine.Info documents the order. */
JNIEXPORT jlongArray JNICALL
Java_com_vathsa_tuner_audio_NativeEngine_nativeInfo(JNIEnv *env, jobject) {
    const Engine::Info i = engine().info();
    const jlong v[] = {
        i.sampleRate, i.audioApi,
        i.outFramesPerBurst, i.outBufferSize, i.outBufferCapacity, i.outChannels,
        i.outExclusive, i.outLowLatency, i.outMMap,
        i.inFramesPerBurst, i.inExclusive, i.inLowLatency, i.inMMap,
        i.outXRuns, i.inXRuns, i.inputShortCallbacks,
        i.outLatencyMicros, i.inLatencyMicros,
        i.restarts, i.outDeviceId, i.inDeviceId, i.inputPreset,
    };
    const jsize n = sizeof(v) / sizeof(v[0]);
    jlongArray a = env->NewLongArray(n);
    env->SetLongArrayRegion(a, 0, n, v);
    return a;
}

} // extern "C"
