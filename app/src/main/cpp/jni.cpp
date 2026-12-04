// JNI bindings for com.vathsa.tuner.audio.NativeEngine (a Kotlin object).

#include <jni.h>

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
Java_com_vathsa_tuner_audio_NativeEngine_nativeStart(JNIEnv *, jobject, jint inputPreset, jint bufferBursts) {
    Engine::Config c;
    c.inputPreset = static_cast<oboe::InputPreset>(inputPreset);
    c.bufferBursts = bufferBursts;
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
