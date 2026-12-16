package com.music.bitchord.dsp

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.music.bitchord.playback.audio.JamesDspNative
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors

/**
 * The JamesDSP preference store.
 *
 * The DSP namespaces and keys are RootlessJamesDSP's, byte for byte:
 * `dsp_output_control`, `dsp_compander`, `dsp_bass`, `dsp_equalizer`,
 * `dsp_graphiceq`, `dsp_parametriceq`, `dsp_reverb`, `dsp_stereowide`,
 * `dsp_crossfeed`, `dsp_tube`, `dsp_ddc`, `dsp_liveprog`, `dsp_convolver`.
 * That is what makes preset archives from the reference app load without any
 * conversion, and it is why the export side can emit the same `dsp_*.xml`
 * files Android's own SharedPreferences writer produces.
 *
 * The master power switch deliberately lives in its own namespace.  Upstream
 * keeps it in `application`, which is not part of a preset, so a preset never
 * turns the engine on or off; ours must behave the same way.
 */
object JamesDspPrefs {
    private const val TAG = "JamesDspPrefs"

    const val PREF_MASTER = "bitchord_jamesdsp"
    const val PREF_BASS = "dsp_bass"
    const val PREF_COMPANDER = "dsp_compander"
    const val PREF_CONVOLVER = "dsp_convolver"
    const val PREF_CROSSFEED = "dsp_crossfeed"
    const val PREF_DDC = "dsp_ddc"
    const val PREF_EQ = "dsp_equalizer"
    const val PREF_GEQ = "dsp_graphiceq"
    const val PREF_PEQ = "dsp_parametriceq"
    const val PREF_LIVEPROG = "dsp_liveprog"
    const val PREF_OUTPUT = "dsp_output_control"
    const val PREF_REVERB = "dsp_reverb"
    const val PREF_STEREOWIDE = "dsp_stereowide"
    const val PREF_TUBE = "dsp_tube"

    val DSP_NAMESPACES = listOf(
        PREF_BASS, PREF_COMPANDER, PREF_CONVOLVER, PREF_CROSSFEED, PREF_DDC,
        PREF_EQ, PREF_GEQ, PREF_PEQ, PREF_LIVEPROG, PREF_OUTPUT, PREF_REVERB,
        PREF_STEREOWIDE, PREF_TUBE,
    )

    // Upstream key names.
    const val KEY_MASTER_ENABLED = "enabled"
    const val KEY_OUTPUT_POSTGAIN = "output_postgain"
    const val KEY_LIMITER_THRESHOLD = "limiter_threshold"
    const val KEY_LIMITER_RELEASE = "limiter_release"

    const val KEY_COMPANDER_ENABLE = "compander_enable"
    const val KEY_COMPANDER_TIMECONSTANT = "compander_timeconstant"
    const val KEY_COMPANDER_GRANULARITY = "compander_granularity"
    const val KEY_COMPANDER_TFTRANSFORMS = "compander_tftransforms"
    const val KEY_COMPANDER_RESPONSE = "compander_response"

    const val KEY_BASS_ENABLE = "bass_enable"
    const val KEY_BASS_MAX_GAIN = "bass_max_gain"

    const val KEY_EQ_ENABLE = "eq_enable"
    const val KEY_EQ_BANDS = "eq_bands"
    const val KEY_EQ_FILTER_TYPE = "eq_filter_type"
    const val KEY_EQ_INTERPOLATION = "eq_interpolation"

    const val KEY_GEQ_ENABLE = "geq_enable"
    const val KEY_GEQ_NODES = "geq_nodes"

    const val KEY_PEQ_ENABLE = "peq_enable"
    const val KEY_PEQ_BANDS = "peq_bands"
    const val KEY_PEQ_PREAMP = "peq_preamp"

    const val KEY_REVERB_ENABLE = "reverb_enable"
    const val KEY_REVERB_PRESET = "reverb_preset"

    const val KEY_STEREOWIDE_ENABLE = "stereowide_enable"
    const val KEY_STEREOWIDE_MODE = "stereowide_mode"

    const val KEY_CROSSFEED_ENABLE = "bs2b_crossfeed_enable"
    const val KEY_CROSSFEED_MODE = "bs2b_crossfeed_mode"
    const val KEY_CROSSFEED_FCUT = "bs2b_crossfeed_fcut"
    const val KEY_CROSSFEED_FEED = "bs2b_crossfeed_feed"

    const val KEY_CONVOLVER_ENABLE = "convolver_enable"
    const val KEY_CONVOLVER_FILE = "convolver_file"
    const val KEY_CONVOLVER_SAMPLE_RATE_FILES = "convolver_sample_rate_files"
    const val KEY_CONVOLVER_MODE = "convolver_mode"
    const val KEY_CONVOLVER_ADV_IMP = "convolver_adv_imp"

    const val KEY_TUBE_ENABLE = "tube_enable"
    const val KEY_TUBE_DRIVE = "tube_drive"

    const val KEY_DDC_ENABLE = "ddc_enable"
    const val KEY_DDC_FILE = "ddc_file"

    const val KEY_LIVEPROG_ENABLE = "liveprog_enable"
    const val KEY_LIVEPROG_FILE = "liveprog_file"

    private lateinit var context: Context
    private lateinit var master: SharedPreferences
    private val prefs = HashMap<String, SharedPreferences>()
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "jamesdsp-prefs").apply { isDaemon = true }
    }
    private val payloadLock = Any()
    private var payloadRunning = false
    private var payloadDirty = false

    private val _settings = MutableStateFlow(JamesDspSettings())
    val settings: StateFlow<JamesDspSettings> = _settings.asStateFlow()

    /** Bumped whenever a value changes, so audio and UI can coalesce. */
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private var sampleRate: Int = 48000

    /** Crossfeed mode 99 is the custom fcut/feed pair. */
    private const val CUSTOM_CROSSFEED_MODE = 99

    @Synchronized
    fun init(context: Context) {
        if (::context.isInitialized) return
        this.context = context.applicationContext
        master = this.context.getSharedPreferences(PREF_MASTER, Context.MODE_PRIVATE)
        DSP_NAMESPACES.forEach { prefs[it] = this.context.getSharedPreferences(it, Context.MODE_PRIVATE) }
        reload(loadPayloads = false)
        // Bundled IRs/DDCs/scripts are ~20 MB; copying them on the main thread
        // would delay the first frame.  The payloads resolve again once the
        // copy finishes, so a bundled file selected by a restored preset
        // becomes available without blocking startup.
        io.execute {
            JamesDspFiles.installAssets(this.context)
            schedulePayloadLoad()
        }
    }

    fun pref(namespace: String): SharedPreferences =
        prefs[namespace] ?: context.getSharedPreferences(namespace, Context.MODE_PRIVATE)

    fun filesBaseDir(): File = JamesDspFiles.baseDir(context)

    fun setSampleRate(rate: Int) {
        if (!::context.isInitialized) return
        if (rate <= 0 || rate == sampleRate) return
        sampleRate = rate
        val current = _settings.value.convolver
        if (current.enabled && current.path.isNotBlank()) {
            schedulePayloadLoad()
        }
    }

    fun currentSampleRate(): Int = sampleRate

    // ---- master ----------------------------------------------------------

    fun setEnabled(value: Boolean) {
        master.edit().putBoolean(KEY_MASTER_ENABLED, value).apply()
        _settings.update { it.copy(enabled = value) }
        bump()
    }

    // ---- output ----------------------------------------------------------

    fun setLimiterThreshold(value: Float) = putFloat(
        PREF_OUTPUT, KEY_LIMITER_THRESHOLD, value.coerceIn(-60f, -0.1f),
    ) { s, v -> s.copy(output = s.output.copy(limiterThreshold = v)) }

    fun setLimiterRelease(value: Float) = putFloat(
        PREF_OUTPUT, KEY_LIMITER_RELEASE, value.coerceIn(1.5f, 500f),
    ) { s, v -> s.copy(output = s.output.copy(limiterRelease = v)) }

    fun setPostGain(value: Float) = putFloat(
        PREF_OUTPUT, KEY_OUTPUT_POSTGAIN, value.coerceIn(-15f, 15f),
    ) { s, v -> s.copy(output = s.output.copy(postGain = v)) }

    // ---- compander -------------------------------------------------------

    fun setCompanderEnabled(value: Boolean) = putBoolean(
        PREF_COMPANDER, KEY_COMPANDER_ENABLE, value,
    ) { s, v -> s.copy(compander = s.compander.copy(enabled = v)) }

    fun setCompanderTimeConstant(value: Float) = putFloat(
        PREF_COMPANDER, KEY_COMPANDER_TIMECONSTANT, value.coerceIn(0.06f, 0.3f),
    ) { s, v -> s.copy(compander = s.compander.copy(timeConstant = v)) }

    fun setCompanderGranularity(value: Int) = putString(
        PREF_COMPANDER, KEY_COMPANDER_GRANULARITY, value.coerceIn(0, 4).toString(),
    ) { s, v -> s.copy(compander = s.compander.copy(granularity = v.toInt())) }

    fun setCompanderTfTransform(value: Int) = putString(
        PREF_COMPANDER, KEY_COMPANDER_TFTRANSFORMS, value.coerceIn(0, 3).toString(),
    ) { s, v -> s.copy(compander = s.compander.copy(tfTransform = v.toInt())) }

    fun setCompanderResponse(value: String) = putString(
        PREF_COMPANDER, KEY_COMPANDER_RESPONSE, value,
    ) { s, v -> s.copy(compander = s.compander.copy(response = v)) }

    // ---- bass ------------------------------------------------------------

    fun setBassEnabled(value: Boolean) = putBoolean(
        PREF_BASS, KEY_BASS_ENABLE, value,
    ) { s, v -> s.copy(bass = s.bass.copy(enabled = v)) }

    fun setBassMaxGain(value: Float) = putFloat(
        PREF_BASS, KEY_BASS_MAX_GAIN, value.coerceIn(3f, 15f),
    ) { s, v -> s.copy(bass = s.bass.copy(maxGain = v)) }

    // ---- multimodal EQ ---------------------------------------------------

    fun setEqEnabled(value: Boolean) = putBoolean(
        PREF_EQ, KEY_EQ_ENABLE, value,
    ) { s, v -> s.copy(equalizer = s.equalizer.copy(enabled = v)) }

    fun setEqFilterType(value: Int) = putString(
        PREF_EQ, KEY_EQ_FILTER_TYPE, value.coerceIn(0, 5).toString(),
    ) { s, v -> s.copy(equalizer = s.equalizer.copy(filterType = v.toInt())) }

    fun setEqInterpolation(value: Int) = putString(
        PREF_EQ, KEY_EQ_INTERPOLATION, value.coerceIn(0, 1).toString(),
    ) { s, v -> s.copy(equalizer = s.equalizer.copy(interpolation = v.toInt())) }

    fun setEqBands(value: String) = putString(
        PREF_EQ, KEY_EQ_BANDS, value,
    ) { s, v -> s.copy(equalizer = s.equalizer.copy(bands = v)) }

    // ---- graphic EQ ------------------------------------------------------

    fun setGeqEnabled(value: Boolean) = putBoolean(
        PREF_GEQ, KEY_GEQ_ENABLE, value,
    ) { s, v -> s.copy(graphicEq = s.graphicEq.copy(enabled = v)) }

    fun setGeqNodes(value: String) = putString(
        PREF_GEQ, KEY_GEQ_NODES, value,
    ) { s, v -> s.copy(graphicEq = s.graphicEq.copy(nodes = v)) }

    // ---- parametric EQ ---------------------------------------------------

    fun setPeqEnabled(value: Boolean) = putBoolean(
        PREF_PEQ, KEY_PEQ_ENABLE, value,
    ) { s, v -> s.copy(parametricEq = s.parametricEq.copy(enabled = v)) }

    fun setPeqBands(value: String) = putString(
        PREF_PEQ, KEY_PEQ_BANDS, value,
    ) { s, v -> s.copy(parametricEq = s.parametricEq.copy(bands = v)) }

    fun setPeqPreamp(value: Float) = putFloat(
        PREF_PEQ, KEY_PEQ_PREAMP, value.coerceIn(-30f, 0f),
    ) { s, v -> s.copy(parametricEq = s.parametricEq.copy(preamp = v)) }

    // ---- reverb ----------------------------------------------------------

    fun setReverbEnabled(value: Boolean) = putBoolean(
        PREF_REVERB, KEY_REVERB_ENABLE, value,
    ) { s, v -> s.copy(reverb = s.reverb.copy(enabled = v)) }

    fun setReverbPreset(value: Int) = putString(
        PREF_REVERB, KEY_REVERB_PRESET, value.coerceIn(0, 18).toString(),
    ) { s, v -> s.copy(reverb = s.reverb.copy(preset = v.toInt())) }

    // ---- stereo width ----------------------------------------------------

    fun setStereoWideEnabled(value: Boolean) = putBoolean(
        PREF_STEREOWIDE, KEY_STEREOWIDE_ENABLE, value,
    ) { s, v -> s.copy(stereoWide = s.stereoWide.copy(enabled = v)) }

    fun setStereoWideLevel(value: Float) = putFloat(
        PREF_STEREOWIDE, KEY_STEREOWIDE_MODE, value.coerceIn(30f, 75f),
    ) { s, v -> s.copy(stereoWide = s.stereoWide.copy(level = v)) }

    // ---- crossfeed -------------------------------------------------------

    fun setCrossfeedEnabled(value: Boolean) = putBoolean(
        PREF_CROSSFEED, KEY_CROSSFEED_ENABLE, value,
    ) { s, v -> s.copy(crossfeed = s.crossfeed.copy(enabled = v)) }

    fun setCrossfeedMode(value: Int) {
        val mode = if (value == CUSTOM_CROSSFEED_MODE) value else value.coerceIn(0, 5)
        pref(PREF_CROSSFEED).edit().putString(KEY_CROSSFEED_MODE, mode.toString()).apply()
        _settings.update { it.copy(crossfeed = it.crossfeed.copy(mode = mode)) }
        bump()
    }

    fun setCrossfeedCustom(fcut: Int, feed: Int) {
        pref(PREF_CROSSFEED).edit()
            .putInt(KEY_CROSSFEED_FCUT, fcut)
            .putInt(KEY_CROSSFEED_FEED, feed)
            .apply()
        _settings.update {
            it.copy(crossfeed = it.crossfeed.copy(customFcut = fcut, customFeed = feed))
        }
        bump()
    }

    // ---- tube ------------------------------------------------------------

    fun setTubeEnabled(value: Boolean) = putBoolean(
        PREF_TUBE, KEY_TUBE_ENABLE, value,
    ) { s, v -> s.copy(tube = s.tube.copy(enabled = v)) }

    fun setTubeDrive(value: Float) = putFloat(
        PREF_TUBE, KEY_TUBE_DRIVE, value.coerceIn(-3f, 12f),
    ) { s, v -> s.copy(tube = s.tube.copy(drive = v)) }

    // ---- DDC -------------------------------------------------------------

    fun setDdcEnabled(value: Boolean) {
        pref(PREF_DDC).edit().putBoolean(KEY_DDC_ENABLE, value).apply()
        _settings.update { it.copy(ddc = it.ddc.copy(enabled = value)) }
        bump()
        if (value) schedulePayloadLoad()
    }

    fun setDdcPath(path: String) {
        pref(PREF_DDC).edit().putString(KEY_DDC_FILE, path).apply()
        _settings.update {
            it.copy(ddc = it.ddc.copy(path = path, contents = null))
        }
        bump()
        schedulePayloadLoad()
    }

    // ---- Liveprog --------------------------------------------------------

    fun setLiveprogEnabled(value: Boolean) {
        pref(PREF_LIVEPROG).edit().putBoolean(KEY_LIVEPROG_ENABLE, value).apply()
        _settings.update { it.copy(liveprog = it.liveprog.copy(enabled = value)) }
        bump()
        if (value) schedulePayloadLoad()
    }

    fun setLiveprogPath(path: String) {
        pref(PREF_LIVEPROG).edit().putString(KEY_LIVEPROG_FILE, path).apply()
        _settings.update {
            it.copy(liveprog = it.liveprog.copy(path = path, script = null, scriptName = ""))
        }
        bump()
        schedulePayloadLoad()
    }

    // ---- convolver -------------------------------------------------------

    fun setConvolverEnabled(value: Boolean) {
        pref(PREF_CONVOLVER).edit().putBoolean(KEY_CONVOLVER_ENABLE, value).apply()
        _settings.update { it.copy(convolver = it.convolver.copy(enabled = value)) }
        bump()
        if (value) schedulePayloadLoad()
    }

    fun setConvolverPath(path: String) {
        pref(PREF_CONVOLVER).edit().putString(KEY_CONVOLVER_FILE, path).apply()
        _settings.update {
            it.copy(convolver = it.convolver.copy(path = path, impulse = null, channels = 0, frames = 0))
        }
        bump()
        schedulePayloadLoad()
    }

    fun setConvolverMode(value: Int) {
        val mode = value.coerceIn(0, 2)
        pref(PREF_CONVOLVER).edit().putString(KEY_CONVOLVER_MODE, mode.toString()).apply()
        _settings.update { it.copy(convolver = it.convolver.copy(mode = mode)) }
        bump()
        schedulePayloadLoad()
    }

    fun setConvolverAdvanced(value: String) {
        pref(PREF_CONVOLVER).edit().putString(KEY_CONVOLVER_ADV_IMP, value).apply()
        _settings.update { it.copy(convolver = it.convolver.copy(advanced = value)) }
        bump()
        schedulePayloadLoad()
    }

    fun setConvolverSampleRateFiles(value: String) {
        pref(PREF_CONVOLVER).edit().putString(KEY_CONVOLVER_SAMPLE_RATE_FILES, value).apply()
        bump()
        schedulePayloadLoad()
    }

    fun convolverSampleRateFiles(): String =
        pref(PREF_CONVOLVER).getString(KEY_CONVOLVER_SAMPLE_RATE_FILES, "") ?: ""

    // ---- reload ----------------------------------------------------------

    /** Restores every module to RootlessJamesDSP's factory values. */
    fun resetAll() {
        val d = JamesDspSettings()
        setLimiterThreshold(d.output.limiterThreshold)
        setLimiterRelease(d.output.limiterRelease)
        setPostGain(d.output.postGain)
        setCompanderEnabled(d.compander.enabled)
        setCompanderTimeConstant(d.compander.timeConstant)
        setCompanderGranularity(d.compander.granularity)
        setCompanderTfTransform(d.compander.tfTransform)
        setCompanderResponse(d.compander.response)
        setBassEnabled(d.bass.enabled)
        setBassMaxGain(d.bass.maxGain)
        setEqEnabled(d.equalizer.enabled)
        setEqFilterType(d.equalizer.filterType)
        setEqInterpolation(d.equalizer.interpolation)
        setEqBands(d.equalizer.bands)
        setGeqEnabled(d.graphicEq.enabled)
        setGeqNodes(d.graphicEq.nodes)
        setPeqEnabled(d.parametricEq.enabled)
        setPeqBands(d.parametricEq.bands)
        setPeqPreamp(d.parametricEq.preamp)
        setReverbEnabled(d.reverb.enabled)
        setReverbPreset(d.reverb.preset)
        setStereoWideEnabled(d.stereoWide.enabled)
        setStereoWideLevel(d.stereoWide.level)
        setCrossfeedEnabled(d.crossfeed.enabled)
        setCrossfeedMode(d.crossfeed.mode)
        setCrossfeedCustom(d.crossfeed.customFcut, d.crossfeed.customFeed)
        setTubeEnabled(d.tube.enabled)
        setTubeDrive(d.tube.drive)
        setDdcEnabled(d.ddc.enabled)
        setDdcPath(d.ddc.path)
        setLiveprogEnabled(d.liveprog.enabled)
        setLiveprogPath(d.liveprog.path)
        setConvolverEnabled(d.convolver.enabled)
        setConvolverPath(d.convolver.path)
        setConvolverMode(d.convolver.mode)
        setConvolverAdvanced(d.convolver.advanced)
        setConvolverSampleRateFiles("")
    }

    fun reload(loadPayloads: Boolean = true) {
        val s = readScalars()
        _settings.value = s
        bump()
        if (loadPayloads) schedulePayloadLoad()
    }

    private fun readScalars(): JamesDspSettings {
        val output = pref(PREF_OUTPUT)
        val comp = pref(PREF_COMPANDER)
        val bass = pref(PREF_BASS)
        val eq = pref(PREF_EQ)
        val geq = pref(PREF_GEQ)
        val peq = pref(PREF_PEQ)
        val reverb = pref(PREF_REVERB)
        val wide = pref(PREF_STEREOWIDE)
        val cross = pref(PREF_CROSSFEED)
        val tube = pref(PREF_TUBE)
        val ddc = pref(PREF_DDC)
        val live = pref(PREF_LIVEPROG)
        val conv = pref(PREF_CONVOLVER)

        return JamesDspSettings(
            enabled = master.getBoolean(KEY_MASTER_ENABLED, false),
            output = JamesDspSettings.OutputControl(
                limiterThreshold = output.floatOr(KEY_LIMITER_THRESHOLD, -0.1f),
                limiterRelease = output.floatOr(KEY_LIMITER_RELEASE, 60f),
                postGain = output.floatOr(KEY_OUTPUT_POSTGAIN, 0f),
            ),
            compander = JamesDspSettings.Compander(
                enabled = comp.getBoolean(KEY_COMPANDER_ENABLE, false),
                timeConstant = comp.floatOr(KEY_COMPANDER_TIMECONSTANT, 0.22f),
                granularity = comp.stringOr(KEY_COMPANDER_GRANULARITY, "0").toIntOrNull() ?: 0,
                tfTransform = comp.stringOr(KEY_COMPANDER_TFTRANSFORMS, "0").toIntOrNull() ?: 0,
                response = comp.stringOr(KEY_COMPANDER_RESPONSE, JamesDspSettings.DEFAULT_RESPONSE),
            ),
            bass = JamesDspSettings.Bass(
                enabled = bass.getBoolean(KEY_BASS_ENABLE, false),
                maxGain = bass.floatOr(KEY_BASS_MAX_GAIN, 5f),
            ),
            equalizer = JamesDspSettings.MultimodalEqualizer(
                enabled = eq.getBoolean(KEY_EQ_ENABLE, false),
                filterType = eq.stringOr(KEY_EQ_FILTER_TYPE, "0").toIntOrNull() ?: 0,
                interpolation = eq.stringOr(KEY_EQ_INTERPOLATION, "0").toIntOrNull() ?: 0,
                bands = eq.stringOr(KEY_EQ_BANDS, JamesDspSettings.DEFAULT_EQ),
            ),
            graphicEq = JamesDspSettings.GraphicEq(
                enabled = geq.getBoolean(KEY_GEQ_ENABLE, false),
                nodes = geq.stringOr(KEY_GEQ_NODES, JamesDspSettings.DEFAULT_GEQ),
            ),
            parametricEq = JamesDspSettings.ParametricEq(
                enabled = peq.getBoolean(KEY_PEQ_ENABLE, false),
                bands = peq.stringOr(KEY_PEQ_BANDS, JamesDspSettings.DEFAULT_PEQ),
                preamp = peq.floatOr(KEY_PEQ_PREAMP, 0f),
            ),
            reverb = JamesDspSettings.Reverb(
                enabled = reverb.getBoolean(KEY_REVERB_ENABLE, false),
                preset = reverb.stringOr(KEY_REVERB_PRESET, "15").toIntOrNull() ?: 15,
            ),
            stereoWide = JamesDspSettings.StereoWide(
                enabled = wide.getBoolean(KEY_STEREOWIDE_ENABLE, false),
                level = wide.floatOr(KEY_STEREOWIDE_MODE, 60f),
            ),
            crossfeed = JamesDspSettings.Crossfeed(
                enabled = cross.getBoolean(KEY_CROSSFEED_ENABLE, false),
                mode = cross.stringOr(KEY_CROSSFEED_MODE, "5").toIntOrNull() ?: 5,
                customFcut = cross.getInt(KEY_CROSSFEED_FCUT, 700),
                customFeed = cross.getInt(KEY_CROSSFEED_FEED, 60),
            ),
            tube = JamesDspSettings.VacuumTube(
                enabled = tube.getBoolean(KEY_TUBE_ENABLE, false),
                drive = tube.floatOr(KEY_TUBE_DRIVE, 2f),
            ),
            ddc = JamesDspSettings.Ddc(
                enabled = ddc.getBoolean(KEY_DDC_ENABLE, false),
                path = ddc.stringOr(KEY_DDC_FILE, ""),
            ),
            liveprog = JamesDspSettings.Liveprog(
                enabled = live.getBoolean(KEY_LIVEPROG_ENABLE, false),
                path = live.stringOr(KEY_LIVEPROG_FILE, ""),
            ),
            convolver = JamesDspSettings.Convolver(
                enabled = conv.getBoolean(KEY_CONVOLVER_ENABLE, false),
                path = conv.stringOr(KEY_CONVOLVER_FILE, ""),
                mode = conv.stringOr(KEY_CONVOLVER_MODE, "0").toIntOrNull() ?: 0,
                advanced = conv.stringOr(KEY_CONVOLVER_ADV_IMP, JamesDspSettings.DEFAULT_CONVOLVER_ADVIMP),
            ),
        )
    }

    private fun schedulePayloadLoad() {
        synchronized(payloadLock) {
            payloadDirty = true
            if (payloadRunning) return
            payloadRunning = true
        }
        io.execute {
            while (true) {
                val current: JamesDspSettings
                synchronized(payloadLock) {
                    if (!payloadDirty) {
                        payloadRunning = false
                        return@execute
                    }
                    payloadDirty = false
                    current = _settings.value
                }
                try {
                    val loaded = current.copy(
                        ddc = resolveDdc(current.ddc),
                        liveprog = resolveLiveprog(current.liveprog),
                        convolver = resolveConvolver(current.convolver),
                    )
                    // Only the payload fields belong to this pass.  A slider
                    // may have moved while the file was read, and assigning the
                    // whole old snapshot would undo it.
                    _settings.update {
                        it.copy(
                            ddc = loaded.ddc,
                            liveprog = loaded.liveprog,
                            convolver = loaded.convolver,
                        )
                    }
                    bump()
                } catch (t: Throwable) {
                    Log.w(TAG, "payload load failed", t)
                }
            }
        }
    }

    private fun resolveDdc(ddc: JamesDspSettings.Ddc): JamesDspSettings.Ddc {
        if (ddc.path.isBlank()) return ddc.copy(contents = null)
        val file = JamesDspFiles.resolve(context, ddc.path)
        if (!file.isFile) return ddc.copy(contents = null)
        return ddc.copy(contents = runCatching { file.readText() }.getOrNull())
    }

    private fun resolveLiveprog(live: JamesDspSettings.Liveprog): JamesDspSettings.Liveprog {
        if (live.path.isBlank()) return live.copy(script = null, scriptName = "")
        val file = JamesDspFiles.resolve(context, live.path)
        if (!file.isFile) return live.copy(script = null, scriptName = "")
        return live.copy(
            script = runCatching { file.readText() }.getOrNull(),
            scriptName = file.name,
        )
    }

    private fun resolveConvolver(conv: JamesDspSettings.Convolver): JamesDspSettings.Convolver {
        if (conv.path.isBlank() || !JdspImpResToolbox.available) return conv.copy(impulse = null)
        val selected = convolverPathForRate(conv.path)
        val mapped = JamesDspFiles.resolve(context, selected)
        // Upstream falls back to the selected file when the mapping names a
        // file this install does not have, rather than going silent.
        val file = if (mapped.isFile) mapped else JamesDspFiles.resolve(context, conv.path)
        if (!file.isFile) return conv.copy(impulse = null)

        val adv = parseAdv(conv.advanced)
        val info = IntArray(4)
        val impulse = runCatching {
            JdspImpResToolbox.ReadImpulseResponseToFloat(
                file.absolutePath, sampleRate, info, conv.mode, adv,
            )
        }.getOrNull()

        if (impulse == null || info[1] == 0) {
            Log.w(TAG, "convolver: could not read '${file.name}'")
            return conv.copy(impulse = null, channels = 0, frames = 0)
        }
        return conv.copy(
            impulse = impulse,
            channels = info[0],
            frames = info[1],
        )
    }

    /**
     * Picks the impulse response registered for the current sample rate.
     *
     * RootlessJamesDSP stores this mapping as a JSON object such as
     * `{"44100":"Convolver/x-44.wav","48000":"Convolver/x-48.wav"}`.  A
     * missing or malformed mapping simply keeps the selected file, which is
     * what the reference does too.
     */
    fun convolverPathForRate(fallback: String): String {
        val mapping = convolverSampleRateFiles()
        if (mapping.isBlank()) return fallback
        return runCatching {
            val json = org.json.JSONObject(mapping)
            json.optString(sampleRate.toString()).takeIf { it.isNotBlank() } ?: fallback
        }.getOrDefault(fallback)
    }

    fun parseAdv(value: String): IntArray {
        val adv = intArrayOf(-80, -100, 0, 0, 0, 0)
        val parts = value.split(";")
        if (parts.size == 6) {
            for (i in parts.indices) {
                parts[i].trim().toIntOrNull()?.let { adv[i] = it }
            }
        }
        return adv
    }

    /**
     * Reads a preference that a preset may have written as a string, an int or
     * a float.  Android's SharedPreferences throws on a type mismatch, and a
     * preset archive can legitimately carry an older type for a key whose
     * control changed from a slider to a list.
     */
    private fun SharedPreferences.stringOr(key: String, default: String): String =
        runCatching { getString(key, default) ?: default }.getOrElse {
            all[key]?.toString() ?: default
        }

    /** Same tolerance for a numeric key a preset may carry as a string. */
    private fun SharedPreferences.floatOr(key: String, default: Float): Float =
        runCatching { getFloat(key, default) }.getOrElse {
            all[key]?.toString()?.toFloatOrNull() ?: default
        }

    private fun bump() {
        _revision.value = _revision.value + 1
    }

    private inline fun putFloat(
        namespace: String,
        key: String,
        value: Float,
        update: (JamesDspSettings, Float) -> JamesDspSettings,
    ) {
        pref(namespace).edit().putFloat(key, value).apply()
        _settings.update { update(it, value) }
        bump()
    }

    private inline fun putInt(
        namespace: String,
        key: String,
        value: Int,
        update: (JamesDspSettings, Int) -> JamesDspSettings,
    ) {
        pref(namespace).edit().putInt(key, value).apply()
        _settings.update { update(it, value) }
        bump()
    }

    private inline fun putBoolean(
        namespace: String,
        key: String,
        value: Boolean,
        update: (JamesDspSettings, Boolean) -> JamesDspSettings,
    ) {
        pref(namespace).edit().putBoolean(key, value).apply()
        _settings.update { update(it, value) }
        bump()
    }

    private inline fun putString(
        namespace: String,
        key: String,
        value: String,
        update: (JamesDspSettings, String) -> JamesDspSettings,
    ) {
        pref(namespace).edit().putString(key, value).apply()
        _settings.update { update(it, value) }
        bump()
    }
}
