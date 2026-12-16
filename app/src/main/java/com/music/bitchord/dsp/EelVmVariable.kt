package com.music.bitchord.dsp

/**
 * One EEL VM variable exposed by a running Liveprog script.
 *
 * Mirrors RootlessJamesDSP's `EelVmVariable`; the native bridge fills these in
 * from the engine's variable table so the parameter screen can render the
 * script's own `@param`-style annotations and write values back.
 */
data class EelVmVariable(
    var name: String,
    var value: String,
    var isString: Boolean,
)
