package com.music.bitchord.dsp

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.music.bitchord.playback.AudioRouting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Per-output preset switching.
 *
 * RootlessJamesDSP keeps a preset per device group (speaker, wired, USB,
 * Bluetooth) and an optional preset per individual device.  The same rules
 * apply here: a device-specific assignment wins over its group, an unassigned
 * group leaves the current settings alone rather than guessing, and the switch
 * happens when the active route changes.
 *
 * Route changes are watched with [AudioDeviceCallback] and resolved through
 * [AudioRouting], the same list the output picker shows, so "the headphones"
 * means one device in both places.  Loading a preset writes the normal DSP
 * preferences, so the engine changes over through its usual settings flow and
 * does not restart playback.
 */
object JamesDspProfiles {
    private const val TAG = "JamesDspProfiles"
    private const val PREFS = "bitchord_jamesdsp_profiles"

    private const val KEY_ENABLED = "enabled"
    private const val KEY_SPEAKER = "preset_speaker"
    private const val KEY_WIRED = "preset_wired"
    private const val KEY_USB = "preset_usb"
    private const val KEY_BLUETOOTH = "preset_bluetooth"
    private const val KEY_HDMI = "preset_hdmi"
    private const val KEY_OTHER = "preset_other"
    private const val DEVICE_PREFIX = "preset_device:"

    data class Device(
        val kind: AudioRouting.Kind,
        val name: String,
        val isActive: Boolean = false,
    ) {
        val key: String
            get() = "${kind.name}|${name}"

        val label: String
            get() = when {
                name.isNotBlank() -> name
                kind == AudioRouting.Kind.PHONE -> "This phone"
                kind == AudioRouting.Kind.WIRED -> "Wired headphones"
                kind == AudioRouting.Kind.USB -> "USB audio"
                kind == AudioRouting.Kind.BLUETOOTH -> "Bluetooth"
                else -> kind.name.lowercase().replaceFirstChar { it.uppercase() }
            }
    }

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _revision = MutableStateFlow(0L)

    /** Bumped when a mapping changes, so the profiles page redraws. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private var context: Context? = null
    private var manager: AudioManager? = null
    private var callback: AudioDeviceCallback? = null
    private var started = false

    private val activeDevice = MutableStateFlow<Device?>(null)

    private val _devices = MutableStateFlow<List<Device>>(emptyList())

    /** Outputs the framework currently reports, refreshed with the route. */
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (this.context != null) return
        val app = context.applicationContext
        this.context = app
        this.manager = app.getSystemService(AudioManager::class.java)
        _enabled.value = prefs(app).getBoolean(KEY_ENABLED, false)
        refreshActive()
    }

    fun setEnabled(value: Boolean) {
        val app = context ?: return
        prefs(app).edit().putBoolean(KEY_ENABLED, value).apply()
        _enabled.value = value
        bump()
    }

    fun presetFor(device: Device): String? {
        val app = context ?: return null
        val p = prefs(app)
        return p.getString(DEVICE_PREFIX + device.key, null)
            ?: p.getString(groupKey(device.kind), null)
    }

    fun setPresetFor(device: Device, preset: String?) {
        val app = context ?: return
        val editor = prefs(app).edit()
        if (preset.isNullOrBlank()) {
            editor.remove(DEVICE_PREFIX + device.key)
        } else {
            editor.putString(DEVICE_PREFIX + device.key, preset)
        }
        editor.apply()
        bump()
    }

    fun setGroupPreset(kind: AudioRouting.Kind, preset: String?) {
        val app = context ?: return
        val editor = prefs(app).edit()
        if (preset.isNullOrBlank()) {
            editor.remove(groupKey(kind))
        } else {
            editor.putString(groupKey(kind), preset)
        }
        editor.apply()
        bump()
    }

    fun groupPreset(kind: AudioRouting.Kind): String? {
        val app = context ?: return null
        return prefs(app).getString(groupKey(kind), null)
    }

    fun connectedDevices(): List<Device> {
        val audio = manager ?: return emptyList()
        val current = _devices.value
        if (current.isNotEmpty()) return current
        return AudioRouting.outputs(audio).map { Device(it.kind, it.name, it.isActive) }
    }

    /**
     * Starts watching the route and applying presets.  [onApply] receives the
     * preset name; the caller loads it, because only the service knows whether
     * the transport is ready.
     */
    @Synchronized
    fun start(scope: CoroutineScope, onApply: (String) -> Unit) {
        if (started) return
        if (context == null) return
        val audio = manager ?: return
        started = true

        val deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>) {
                refreshActive()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>) {
                refreshActive()
            }
        }
        callback = deviceCallback
        runCatching {
            audio.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        }.onFailure { Log.w(TAG, "Could not register device callback", it) }

        refreshActive()

        // A device the listener picked through the output sheet changes the
        // active route without adding or removing hardware; watch that choice
        // as well so the matching preset still follows it.
        scope.launch {
            AudioRouting.selectedId.collect { refreshActive() }
        }

        scope.launch {
            combine(activeDevice, _enabled, _revision) { device, enabled, _ ->
                Triple(device, enabled, device?.let { presetFor(it) })
            }.collect { (device, enabled, preset) ->
                if (!enabled || device == null || preset == null) return@collect
                onApply(preset)
            }
        }
    }

    @Synchronized
    fun stop() {
        val audio = manager
        val deviceCallback = callback
        if (audio != null && deviceCallback != null) {
            runCatching { audio.unregisterAudioDeviceCallback(deviceCallback) }
        }
        callback = null
        started = false
    }

    private fun refreshActive() {
        val audio = manager ?: return
        val outputs = AudioRouting.outputs(audio)
        _devices.value = outputs.map { Device(it.kind, it.name, it.isActive) }
        val active = outputs.firstOrNull { it.isActive }
        activeDevice.value = active?.let { Device(it.kind, it.name, it.isActive) }
    }

    private fun bump() {
        _revision.value = _revision.value + 1
    }

    private fun groupKey(kind: AudioRouting.Kind): String = when (kind) {
        AudioRouting.Kind.PHONE -> KEY_SPEAKER
        AudioRouting.Kind.WIRED -> KEY_WIRED
        AudioRouting.Kind.USB -> KEY_USB
        AudioRouting.Kind.BLUETOOTH -> KEY_BLUETOOTH
        AudioRouting.Kind.HDMI -> KEY_HDMI
        AudioRouting.Kind.OTHER -> KEY_OTHER
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
