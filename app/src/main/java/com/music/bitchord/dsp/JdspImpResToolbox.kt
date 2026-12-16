package com.music.bitchord.dsp

/**
 * Impulse-response reader / offline resampler, ported from RootlessJamesDSP's
 * `libjdspimptoolbox`.
 *
 * The convolver needs the IR as de-interleaved float channels resampled to the
 * engine's processing rate.  Doing that in Kotlin would not match the
 * reference's sample-rate conversion, so the upstream C implementation is
 * compiled into `libbitchord_jdsp_toolbox.so` and called here.
 */
object JdspImpResToolbox {
    @Volatile
    private var loaded = false

    val available: Boolean
        get() {
            if (loaded) return true
            synchronized(this) {
                if (!loaded) {
                    loaded = runCatching {
                        System.loadLibrary("bitchord_jdsp_toolbox")
                    }.isSuccess
                }
            }
            return loaded
        }

    /**
     * @param audioInfo receives `[channels, frames, crc, advSettingsValid]`.
     * @param convMode 0 = original, 1 = shrink, 2 = minimum-phase shrink.
     */
    external fun ReadImpulseResponseToFloat(
        path: String?,
        targetSampleRate: Int,
        audioInfo: IntArray?,
        convMode: Int,
        advParam: IntArray?,
    ): FloatArray?

    external fun OfflineAudioResample(
        path: String,
        filename: String,
        targetSampleRate: Int,
    ): String

    external fun ComputeEqResponse(
        n: Int,
        freq: DoubleArray,
        gain: DoubleArray,
        interpolationMode: Int,
        queryPts: Int,
        dispFreq: DoubleArray,
        response: FloatArray,
    ): Int

    external fun ComputeCompResponse(
        freq: DoubleArray,
        gain: DoubleArray,
        queryPts: Int,
        dispFreq: DoubleArray,
        response: FloatArray,
    )

    external fun ComputeIIREqualizerCplx(
        srate: Int,
        order: Int,
        freq: DoubleArray,
        gain: DoubleArray,
        nPts: Int,
        dispFreq: DoubleArray,
        cplxRe: DoubleArray,
        cplxIm: DoubleArray,
    )

    external fun ComputeIIREqualizerResponse(
        nPts: Int,
        cplxRe: DoubleArray,
        cplxIm: DoubleArray,
        response: FloatArray,
    )
}

/** Error codes surfaced by the native convolver loader. */
enum class ConvolverErrorCode {
    Corrupted,
    NoFrames,
    AdvParamsInvalid,
}

/** Callbacks the native engine invokes. */
interface JamesDspCallbacks {
    fun onLiveprogOutput(message: String)
    fun onLiveprogExec(id: String)
    fun onLiveprogResult(resultCode: Int, id: String, errorMessage: String?)
    fun onVdcParseError()
    fun onConvolverParseError(errorCode: ConvolverErrorCode)
}

/** No-op implementation for engines that do not need UI feedback. */
object NoopJamesDspCallbacks : JamesDspCallbacks {
    override fun onLiveprogOutput(message: String) = Unit
    override fun onLiveprogExec(id: String) = Unit
    override fun onLiveprogResult(resultCode: Int, id: String, errorMessage: String?) = Unit
    override fun onVdcParseError() = Unit
    override fun onConvolverParseError(errorCode: ConvolverErrorCode) = Unit
}
