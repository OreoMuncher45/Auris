// JNI bridge between Auris' Float32 DSP chain and libjamesdsp.
//
// This is a faithful port of RootlessJamesDSP's `JamesDspWrapper.cpp`
// (libjamesdsp-wrapper).  The engine sources under `libjamesdsp/` are the
// byte-identical upstream submodule, so every effect, parameter range and
// serialized value below matches the reference implementation.  The only
// differences are the Java package names and the fact that the audio stream
// comes from Auris' own decoder instead of an AudioRecord capture.
//
// Every entry point that touches the engine takes the per-engine recursive
// mutex.  Rootless relies on libjamesdsp's internal locks for some effects and
// tolerates races for others; because Auris applies settings from the playback
// service thread while the audio thread is running, the outer lock is what
// keeps a slider drag from tearing a half-updated filter network.

#include <jni.h>
#include <android/log.h>
#include <pthread.h>

#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>

extern "C" {
#include "EELStdOutExtension.h"
#include "jdsp_header.h"
}

#define LOG_TAG "AurisJamesDSP"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* g_vm = nullptr;
std::once_flag g_globalInit;

struct Engine {
    JamesDSPLib dsp{};
    jobject callback = nullptr;
    std::recursive_mutex mutex;
    bool liveprogHooked = false;
};

inline Engine* fromHandle(jlong handle) {
    return reinterpret_cast<Engine*>(static_cast<intptr_t>(handle));
}

JNIEnv* currentEnv(bool* attached) {
    *attached = false;
    if (g_vm == nullptr) return nullptr;
    JNIEnv* env = nullptr;
    const jint status = g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_OK) return env;
    if (status == JNI_EDETACHED) {
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;
        *attached = true;
        return env;
    }
    return nullptr;
}

void detachIfNeeded(bool attached) {
    if (attached && g_vm != nullptr) g_vm->DetachCurrentThread();
}

void callVoidCallback(Engine* engine, const char* name) {
    if (engine == nullptr || engine->callback == nullptr) return;
    bool attached = false;
    JNIEnv* env = currentEnv(&attached);
    if (env == nullptr) return;
    jclass cls = env->GetObjectClass(engine->callback);
    if (cls != nullptr) {
        jmethodID method = env->GetMethodID(cls, name, "()V");
        if (method != nullptr) {
            env->CallVoidMethod(engine->callback, method);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        env->DeleteLocalRef(cls);
    }
    detachIfNeeded(attached);
}

void callStringCallback(Engine* engine, const char* name, const char* value) {
    if (engine == nullptr || engine->callback == nullptr) return;
    bool attached = false;
    JNIEnv* env = currentEnv(&attached);
    if (env == nullptr) return;
    jclass cls = env->GetObjectClass(engine->callback);
    if (cls != nullptr) {
        jmethodID method = env->GetMethodID(cls, name, "(Ljava/lang/String;)V");
        if (method != nullptr) {
            jstring arg = env->NewStringUTF(value != nullptr ? value : "");
            env->CallVoidMethod(engine->callback, method, arg);
            env->DeleteLocalRef(arg);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        env->DeleteLocalRef(cls);
    }
    detachIfNeeded(attached);
}

void callLiveprogResult(Engine* engine, jint code, const char* id, const char* error) {
    if (engine == nullptr || engine->callback == nullptr) return;
    bool attached = false;
    JNIEnv* env = currentEnv(&attached);
    if (env == nullptr) return;
    jclass cls = env->GetObjectClass(engine->callback);
    if (cls != nullptr) {
        jmethodID method = env->GetMethodID(
                cls, "onLiveprogResult", "(ILjava/lang/String;Ljava/lang/String;)V");
        if (method != nullptr) {
            jstring jid = env->NewStringUTF(id != nullptr ? id : "");
            jstring jerror = env->NewStringUTF(error != nullptr ? error : "");
            env->CallVoidMethod(engine->callback, method, code, jid, jerror);
            env->DeleteLocalRef(jid);
            env->DeleteLocalRef(jerror);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        env->DeleteLocalRef(cls);
    }
    detachIfNeeded(attached);
}

void receiveLiveprogStdOut(const char* buffer, void* userData) {
    auto* engine = static_cast<Engine*>(userData);
    if (engine == nullptr) {
        LOGE("liveprog stdout without engine");
        return;
    }
    callStringCallback(engine, "onLiveprogOutput", buffer);
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeAlloc(
        JNIEnv* env, jobject, jobject callbacks) {
    auto* engine = new Engine();
    if (engine == nullptr) return 0;

    if (callbacks != nullptr) {
        engine->callback = env->NewGlobalRef(callbacks);
    }

    auto* dsp = &engine->dsp;
    memset(dsp, 0, sizeof(JamesDSPLib));

    std::call_once(g_globalInit, [] {
        JamesDSPGlobalMemoryAllocation();
        LOGI("libjamesdsp initialised");
    });

    JamesDSPInit(dsp, 128, 48000.0f);
    if (!JamesDSPGetMutexStatus(dsp)) {
        LOGE("JamesDSP mutex initialisation failed");
        JamesDSPFree(dsp);
        if (engine->callback != nullptr) env->DeleteGlobalRef(engine->callback);
        delete engine;
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeFree(
        JNIEnv* env, jobject, jlong handle) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    {
        std::lock_guard<std::recursive_mutex> lock(engine->mutex);
        setStdOutHandler(nullptr, nullptr);
        JamesDSPFree(&engine->dsp);
    }
    if (engine->callback != nullptr) env->DeleteGlobalRef(engine->callback);
    delete engine;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeIsValid(
        JNIEnv*, jobject, jlong handle) {
    return fromHandle(handle) != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetSampleRate(
        JNIEnv*, jobject, jlong handle, jfloat sampleRate, jboolean forceRefresh) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPSetSampleRate(&engine->dsp, sampleRate, forceRefresh == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeProcessFloat(
        JNIEnv* env, jobject, jlong handle, jfloatArray inputObj, jfloatArray outputObj,
        jint offset, jint size) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;

    jsize inputLength = size < 0 ? env->GetArrayLength(inputObj) : size;
    if (offset < 0) offset = 0;
    if (inputLength <= 0) return;

    jfloat* input = env->GetFloatArrayElements(inputObj, nullptr);
    jfloat* output = env->GetFloatArrayElements(outputObj, nullptr);
    if (input == nullptr || output == nullptr) {
        if (input != nullptr) env->ReleaseFloatArrayElements(inputObj, input, JNI_ABORT);
        if (output != nullptr) env->ReleaseFloatArrayElements(outputObj, output, JNI_ABORT);
        return;
    }

    {
        std::lock_guard<std::recursive_mutex> lock(engine->mutex);
        engine->dsp.processFloatMultiplexd(
                &engine->dsp, input + offset, output, static_cast<size_t>(inputLength / 2));
    }

    env->ReleaseFloatArrayElements(inputObj, input, JNI_ABORT);
    env->ReleaseFloatArrayElements(outputObj, output, 0);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetLimiter(
        JNIEnv*, jobject, jlong handle, jfloat threshold, jfloat release) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JLimiterSetCoefficients(&engine->dsp, threshold, release);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetPostGain(
        JNIEnv*, jobject, jlong handle, jfloat gain) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPSetPostGain(&engine->dsp, gain);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetMultiEqualizer(
        JNIEnv* env, jobject, jlong handle, jboolean enable, jint filterType,
        jint interpolationMode, jdoubleArray bands) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPLib* dsp = &engine->dsp;

    if (bands == nullptr || env->GetArrayLength(bands) != 30) {
        LOGE("setMultiEqualizer: 30 fields expected");
        MultimodalEqualizerDisable(dsp);
        return JNI_FALSE;
    }

    if (enable == JNI_TRUE) {
        auto* nativeBands = env->GetDoubleArrayElements(bands, nullptr);
        MultimodalEqualizerAxisInterpolation(
                dsp, interpolationMode, filterType, nativeBands, nativeBands + 15);
        env->ReleaseDoubleArrayElements(bands, nativeBands, JNI_ABORT);
        MultimodalEqualizerEnable(dsp, 1);
    } else {
        MultimodalEqualizerDisable(dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetVdc(
        JNIEnv* env, jobject, jlong handle, jboolean enable, jstring vdcContents) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPLib* dsp = &engine->dsp;

    if (enable == JNI_TRUE && vdcContents != nullptr) {
        const char* nativeString = env->GetStringUTFChars(vdcContents, nullptr);
        DDCStringParser(dsp, const_cast<char*>(nativeString));
        env->ReleaseStringUTFChars(vdcContents, nativeString);

        int ret = DDCEnable(dsp, 1);
        if (ret <= 0) {
            LOGE("setVdc: DDCEnable failed; disabling DDC");
            callVoidCallback(engine, "onVdcParseError");
            DDCDisable(dsp);
            return JNI_FALSE;
        }
    } else {
        DDCDisable(dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetCompander(
        JNIEnv* env, jobject, jlong handle, jboolean enable, jfloat timeConstant,
        jint granularity, jint tfResolution, jdoubleArray bands) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPLib* dsp = &engine->dsp;

    if (bands == nullptr || env->GetArrayLength(bands) != 14) {
        LOGE("setCompander: 14 fields expected");
        return JNI_FALSE;
    }

    if (enable == JNI_TRUE) {
        CompressorSetParam(dsp, timeConstant, granularity, tfResolution, 0);
        auto* nativeBands = env->GetDoubleArrayElements(bands, nullptr);
        CompressorSetGain(dsp, nativeBands, nativeBands + 7, 1);
        env->ReleaseDoubleArrayElements(bands, nativeBands, JNI_ABORT);
        CompressorEnable(dsp, 1);
    } else {
        CompressorDisable(dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetReverb(
        JNIEnv*, jobject, jlong handle, jboolean enable, jint preset) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    if (enable == JNI_TRUE) {
        Reverb_SetParam(&engine->dsp, preset);
        ReverbEnable(&engine->dsp);
    } else {
        ReverbDisable(&engine->dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetConvolver(
        JNIEnv* env, jobject, jlong handle, jboolean enable, jfloatArray impulseResponse,
        jint irChannels, jint irFrames) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPLib* dsp = &engine->dsp;

    int success = 1;
    if (impulseResponse == nullptr || env->GetArrayLength(impulseResponse) <= 0) {
        LOGW("setConvolver: empty impulse response; disabling");
        enable = JNI_FALSE;
    }

    if (enable == JNI_TRUE) {
        Convolver1DDisable(dsp);
        auto* nativeImpulse = env->GetFloatArrayElements(impulseResponse, nullptr);
        success = Convolver1DLoadImpulseResponse(dsp, nativeImpulse, irChannels, irFrames, 1);
        env->ReleaseFloatArrayElements(impulseResponse, nativeImpulse, JNI_ABORT);
        Convolver1DEnable(dsp);
    } else {
        Convolver1DDisable(dsp);
    }

    if (success <= 0) {
        LOGE("setConvolver: Convolver1DLoadImpulseResponse failed");
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetGraphicEq(
        JNIEnv* env, jobject, jlong handle, jboolean enable, jstring graphicEq) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPLib* dsp = &engine->dsp;

    if (graphicEq == nullptr || env->GetStringUTFLength(graphicEq) <= 0) {
        enable = JNI_FALSE;
    }

    if (enable == JNI_TRUE) {
        const char* nativeString = env->GetStringUTFChars(graphicEq, nullptr);
        ArbitraryResponseEqualizerStringParser(dsp, const_cast<char*>(nativeString));
        env->ReleaseStringUTFChars(graphicEq, nativeString);
        ArbitraryResponseEqualizerEnable(dsp, 1);
    } else {
        ArbitraryResponseEqualizerDisable(dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetCrossfeed(
        JNIEnv*, jobject, jlong handle, jboolean enable, jint mode,
        jint customFcut, jint customFeed) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPLib* dsp = &engine->dsp;

    if (mode == 99) {
        memset(&dsp->advXF.bs2b, 0, sizeof(dsp->advXF.bs2b));
        BS2BInit(&dsp->advXF.bs2b[1], (unsigned int)dsp->fs,
                 ((unsigned int)customFcut | ((unsigned int)customFeed << 16)));
        dsp->advXF.mode = 1;
    } else {
        CrossfeedChangeMode(dsp, mode);
    }

    if (enable == JNI_TRUE) {
        CrossfeedEnable(dsp, 1);
    } else {
        CrossfeedDisable(dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetBassBoost(
        JNIEnv*, jobject, jlong handle, jboolean enable, jfloat maxGain) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    if (enable == JNI_TRUE) {
        BassBoostSetParam(&engine->dsp, maxGain);
        BassBoostEnable(&engine->dsp);
    } else {
        BassBoostDisable(&engine->dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetStereoEnhancement(
        JNIEnv*, jobject, jlong handle, jboolean enable, jfloat level) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    StereoEnhancementDisable(&engine->dsp);
    StereoEnhancementSetParam(&engine->dsp, level / 100.0f);
    if (enable == JNI_TRUE) StereoEnhancementEnable(&engine->dsp);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetVacuumTube(
        JNIEnv*, jobject, jlong handle, jboolean enable, jfloat level) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    if (enable == JNI_TRUE) {
        VacuumTubeSetGain(&engine->dsp, level / 100.0f);
        VacuumTubeEnable(&engine->dsp);
    } else {
        VacuumTubeDisable(&engine->dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeSetLiveprog(
        JNIEnv* env, jobject, jlong handle, jboolean enable, jstring id,
        jstring liveprogContent) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    JamesDSPLib* dsp = &engine->dsp;

    setStdOutHandler(receiveLiveprogStdOut, engine);
    engine->liveprogHooked = true;
    LiveProgDisable(dsp);

    if (liveprogContent == nullptr) {
        LiveProgDisable(dsp);
        return JNI_TRUE;
    }

    const char* nativeString = env->GetStringUTFChars(liveprogContent, nullptr);
    if (nativeString == nullptr || strlen(nativeString) < 1) {
        if (nativeString != nullptr) env->ReleaseStringUTFChars(liveprogContent, nativeString);
        LiveProgDisable(dsp);
        return JNI_TRUE;
    }

    const char* nativeId = id != nullptr ? env->GetStringUTFChars(id, nullptr) : "";
    callStringCallback(engine, "onLiveprogExec", nativeId != nullptr ? nativeId : "");
    if (id != nullptr && nativeId != nullptr) env->ReleaseStringUTFChars(id, nativeId);

    int ret = LiveProgStringParser(dsp, const_cast<char*>(nativeString));
    env->ReleaseStringUTFChars(liveprogContent, nativeString);

    // Library quirk: the parser leaves the EEL lock held.
    jdsp_unlock(dsp);

    const char* errorString = NSEEL_code_getcodeerror(dsp->eel.vm);
    if (errorString != nullptr) {
        LOGW("setLiveprog: syntax error: %s", errorString);
    }
    if (ret <= 0) {
        LOGW("setLiveprog: %s", checkErrorCode(ret));
    }

    if (id != nullptr) {
        const char* idString = env->GetStringUTFChars(id, nullptr);
        callLiveprogResult(engine, ret, idString, errorString);
        env->ReleaseStringUTFChars(id, idString);
    } else {
        callLiveprogResult(engine, ret, "", errorString);
    }

    if (enable == JNI_TRUE) {
        LiveProgEnable(dsp);
    } else {
        LiveProgDisable(dsp);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeEnumerateEelVariables(
        JNIEnv* env, jobject, jlong handle) {
    jclass listClass = env->FindClass("java/util/ArrayList");
    jmethodID listInit = env->GetMethodID(listClass, "<init>", "()V");
    jmethodID listAdd = env->GetMethodID(listClass, "add", "(Ljava/lang/Object;)Z");
    jobject list = env->NewObject(listClass, listInit);

    auto* engine = fromHandle(handle);
    if (engine == nullptr) return list;

    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    auto* ctx = reinterpret_cast<compileContext*>(engine->dsp.eel.vm);
    if (ctx == nullptr) return list;

    jclass varClass = env->FindClass("com/music/bitchord/dsp/EelVmVariable");
    if (varClass == nullptr) return list;
    jmethodID varInit = env->GetMethodID(
            varClass, "<init>", "(Ljava/lang/String;Ljava/lang/String;Z)V");
    if (varInit == nullptr) return list;

    for (int i = 0; i < ctx->varTable_numBlocks; i++) {
        for (int j = 0; j < NSEEL_VARS_PER_BLOCK; j++) {
            if (ctx->varTable_Names[i][j] == nullptr) continue;
            const char* name = ctx->varTable_Names[i][j];
            std::string value = std::to_string(ctx->varTable_Values[i][j]);
            jstring jName = env->NewStringUTF(name);
            jstring jValue = env->NewStringUTF(value.c_str());
            jobject var = env->NewObject(varClass, varInit, jName, jValue, JNI_FALSE);
            if (var != nullptr) env->CallBooleanMethod(list, listAdd, var);
            env->DeleteLocalRef(jName);
            env->DeleteLocalRef(jValue);
            if (var != nullptr) env->DeleteLocalRef(var);
        }
    }
    return list;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeManipulateEelVariable(
        JNIEnv* env, jobject, jlong handle, jstring name, jfloat value) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    auto* ctx = reinterpret_cast<compileContext*>(engine->dsp.eel.vm);
    if (ctx == nullptr) return JNI_FALSE;

    const char* nativeName = env->GetStringUTFChars(name, nullptr);
    if (nativeName == nullptr) return JNI_FALSE;

    for (int i = 0; i < ctx->varTable_numBlocks; i++) {
        for (int j = 0; j < NSEEL_VARS_PER_BLOCK; j++) {
            if (ctx->varTable_Names[i][j] == nullptr ||
                strcmp(ctx->varTable_Names[i][j], nativeName) != 0) {
                continue;
            }
            ctx->varTable_Values[i][j] = value;
            env->ReleaseStringUTFChars(name, nativeName);
            return JNI_TRUE;
        }
    }

    LOGW("manipulateEelVariable: '%s' not found", nativeName);
    env->ReleaseStringUTFChars(name, nativeName);
    return JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeFreezeLiveprogExecution(
        JNIEnv*, jobject, jlong handle, jboolean freeze) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    std::lock_guard<std::recursive_mutex> lock(engine->mutex);
    engine->dsp.eel.active = freeze == JNI_TRUE ? 0 : 1;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeEelErrorCodeToString(
        JNIEnv* env, jobject, jint errorCode) {
    return env->NewStringUTF(checkErrorCode(errorCode));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeGetBenchmarkSize(
        JNIEnv*, jobject) {
    return MAX_BENCHMARK;
}

extern "C" JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeRunBenchmark(
        JNIEnv* env, jobject, jdoubleArray jc0, jdoubleArray jc1) {
    auto c0 = env->GetDoubleArrayElements(jc0, nullptr);
    auto c1 = env->GetDoubleArrayElements(jc1, nullptr);
    JamesDSP_Start_benchmark();
    JamesDSP_Save_benchmark(c0, c1);
    env->ReleaseDoubleArrayElements(jc0, c0, 0);
    env->ReleaseDoubleArrayElements(jc1, c1, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_audio_JamesDspNative_nativeLoadBenchmark(
        JNIEnv* env, jobject, jdoubleArray jc0, jdoubleArray jc1) {
    auto c0 = env->GetDoubleArrayElements(jc0, nullptr);
    auto c1 = env->GetDoubleArrayElements(jc1, nullptr);
    JamesDSP_Load_benchmark(c0, c1);
    env->ReleaseDoubleArrayElements(jc0, c0, JNI_ABORT);
    env->ReleaseDoubleArrayElements(jc1, c1, JNI_ABORT);
}
