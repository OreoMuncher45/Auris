package com.music.bitchord.playback.audio

import android.util.Log
import com.music.bitchord.dsp.EelVmVariable
import com.music.bitchord.dsp.JamesDspCallbacks

/**
 * The native JamesDSP engine, as exposed by `libbitchord_jamesdsp.so`.
 *
 * This mirrors RootlessJamesDSP's `JamesDspWrapper` one-for-one: the same
 * engine entry points, the same parameter types and the same return values.
 * The engine sources themselves are the upstream libjamesdsp submodule, so a
 * value that reaches one of these calls behaves exactly as it does in the
 * reference app.
 *
 * Loaded lazily: constructing anything here must stay safe on JVM unit-test
 * hosts and on devices where the ABI was not packaged.
 */
internal object JamesDspNative {
    private const val TAG = "JamesDspNative"

    val available: Boolean by lazy {
        runCatching { System.loadLibrary("bitchord_jamesdsp") }
            .onFailure { Log.w(TAG, "DSP native library unavailable", it) }
            .isSuccess
    }

    /** Warms class loading / dlopen before the audio thread needs either. */
    fun warmUp(): Boolean = available

    external fun nativeAlloc(callbacks: JamesDspCallbacks?): Long
    external fun nativeFree(handle: Long)
    external fun nativeIsValid(handle: Long): Boolean

    external fun nativeSetSampleRate(handle: Long, sampleRate: Float, forceRefresh: Boolean)

    external fun nativeProcessFloat(
        handle: Long,
        input: FloatArray,
        output: FloatArray,
        offset: Int,
        size: Int,
    )

    external fun nativeSetLimiter(handle: Long, threshold: Float, release: Float): Boolean
    external fun nativeSetPostGain(handle: Long, gain: Float): Boolean
    external fun nativeSetMultiEqualizer(
        handle: Long,
        enable: Boolean,
        filterType: Int,
        interpolationMode: Int,
        bands: DoubleArray,
    ): Boolean
    external fun nativeSetVdc(handle: Long, enable: Boolean, vdcContents: String): Boolean
    external fun nativeSetCompander(
        handle: Long,
        enable: Boolean,
        timeConstant: Float,
        granularity: Int,
        tfResolution: Int,
        bands: DoubleArray,
    ): Boolean
    external fun nativeSetReverb(handle: Long, enable: Boolean, preset: Int): Boolean
    external fun nativeSetConvolver(
        handle: Long,
        enable: Boolean,
        impulseResponse: FloatArray,
        irChannels: Int,
        irFrames: Int,
    ): Boolean
    external fun nativeSetGraphicEq(handle: Long, enable: Boolean, graphicEq: String): Boolean
    external fun nativeSetCrossfeed(
        handle: Long,
        enable: Boolean,
        mode: Int,
        customFcut: Int,
        customFeed: Int,
    ): Boolean
    external fun nativeSetBassBoost(handle: Long, enable: Boolean, maxGain: Float): Boolean
    external fun nativeSetStereoEnhancement(handle: Long, enable: Boolean, level: Float): Boolean
    external fun nativeSetVacuumTube(handle: Long, enable: Boolean, level: Float): Boolean
    external fun nativeSetLiveprog(
        handle: Long,
        enable: Boolean,
        id: String,
        liveprogContent: String,
    ): Boolean

    external fun nativeEnumerateEelVariables(handle: Long): ArrayList<EelVmVariable>
    external fun nativeManipulateEelVariable(handle: Long, name: String, value: Float): Boolean
    external fun nativeFreezeLiveprogExecution(handle: Long, freeze: Boolean)
    external fun nativeEelErrorCodeToString(errorCode: Int): String

    external fun nativeGetBenchmarkSize(): Int
    external fun nativeRunBenchmark(c0: DoubleArray, c1: DoubleArray)
    external fun nativeLoadBenchmark(c0: DoubleArray, c1: DoubleArray)
}
