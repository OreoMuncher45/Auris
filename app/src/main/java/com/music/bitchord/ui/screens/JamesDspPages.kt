package com.music.bitchord.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.dsp.EelParser
import com.music.bitchord.dsp.EelProperty
import com.music.bitchord.dsp.JamesDspFiles
import com.music.bitchord.dsp.JamesDspGraphicEq
import com.music.bitchord.dsp.JamesDspPrefs
import com.music.bitchord.dsp.JamesDspPresets
import com.music.bitchord.dsp.JamesDspProfiles
import com.music.bitchord.dsp.JamesDspSettings
import com.music.bitchord.dsp.ParametricEqBand
import com.music.bitchord.dsp.ParametricEqBandList
import com.music.bitchord.dsp.ParametricEqFilterType
import com.music.bitchord.playback.AudioRouting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@Composable
internal fun OutputPage(output: JamesDspSettings.OutputControl) {
    SettingsGroup(header = "Limiter") {
        JdspSlider(
            title = "Threshold",
            value = output.limiterThreshold,
            range = -60f..-0.1f,
            valueLabel = "${formatDb(output.limiterThreshold)} dB",
            onChange = JamesDspPrefs::setLimiterThreshold,
        )
        RowDivider()
        JdspSlider(
            title = "Release",
            value = output.limiterRelease,
            range = 1.5f..500f,
            valueLabel = "${output.limiterRelease.roundToInt()} ms",
            onChange = JamesDspPrefs::setLimiterRelease,
        )
    }
    SettingsGroup(header = "Level") {
        JdspSlider(
            title = "Post gain",
            value = output.postGain,
            range = -15f..15f,
            valueLabel = "${formatDb(output.postGain)} dB",
            onChange = JamesDspPrefs::setPostGain,
        )
    }
}

@Composable
internal fun CompanderPage(compander: JamesDspSettings.Compander) {
    val (frequencies, gains) = remember(compander.response) {
        JamesDspSettings.parseCompanderResponse(compander.response)
    }
    SettingsGroup {
        JdspToggleRow(
            title = "Enable compander",
            checked = compander.enabled,
            onCheckedChange = JamesDspPrefs::setCompanderEnabled,
        )
        RowDivider()
        JdspSlider(
            title = "Time constant",
            value = compander.timeConstant,
            range = 0.06f..0.3f,
            valueLabel = String.format("%.2f s", compander.timeConstant),
            enabled = compander.enabled,
            onChange = JamesDspPrefs::setCompanderTimeConstant,
        )
        RowDivider()
        JdspSlider(
            title = "Granularity",
            value = compander.granularity.toFloat(),
            range = 0f..4f,
            steps = 3,
            valueLabel = JamesDspSettings.COMPANDER_GRANULARITY
                .getOrElse(compander.granularity) { "Medium" },
            enabled = compander.enabled,
            onChange = { JamesDspPrefs.setCompanderGranularity(it.roundToInt()) },
        )
    }
    SettingsGroup(header = "Transform") {
        JdspChoiceRow(
            title = "Time-frequency transform",
            options = JamesDspSettings.COMPANDER_TF_TRANSFORMS,
            selected = compander.tfTransform,
            enabled = compander.enabled,
            onSelect = JamesDspPrefs::setCompanderTfTransform,
        )
    }
    SettingsGroup(header = "Response") {
        for (index in 0 until 7) {
            JdspSlider(
                title = "${frequencies[index].roundToInt()} Hz",
                value = gains[index].toFloat(),
                range = -30f..30f,
                valueLabel = "${formatDb(gains[index].toFloat())} dB",
                enabled = compander.enabled,
                onChange = { value ->
                    val next = gains.copyOf()
                    next[index] = value.toDouble()
                    JamesDspPrefs.setCompanderResponse(
                        JamesDspSettings.formatCompanderResponse(frequencies, next),
                    )
                },
            )
            if (index != 6) RowDivider()
        }
    }
    SettingsGroup(header = "Advanced") {
        JdspTextEditor(
            title = "Response (7 frequencies then 7 gains, semicolon separated)",
            value = compander.response,
            enabled = compander.enabled,
            onCommit = JamesDspPrefs::setCompanderResponse,
        )
    }
}

@Composable
internal fun BassPage(bass: JamesDspSettings.Bass) {
    SettingsGroup {
        JdspToggleRow(
            title = "Enable dynamic bass boost",
            checked = bass.enabled,
            onCheckedChange = JamesDspPrefs::setBassEnabled,
        )
        RowDivider()
        JdspSlider(
            title = "Maximum gain",
            value = bass.maxGain,
            range = 3f..15f,
            valueLabel = "${bass.maxGain.roundToInt()} dB",
            enabled = bass.enabled,
            onChange = JamesDspPrefs::setBassMaxGain,
        )
    }
}

@Composable
internal fun MultimodalEqPage(eq: JamesDspSettings.MultimodalEqualizer) {
    val (gains, frequencies) = remember(eq.bands) { JamesDspSettings.parseEqBands(eq.bands) }

    SettingsGroup {
        JdspToggleRow(
            title = "Enable equalizer",
            checked = eq.enabled,
            onCheckedChange = JamesDspPrefs::setEqEnabled,
        )
        RowDivider()
        JdspChoiceRow(
            title = "Filter type",
            options = JamesDspSettings.EQ_FILTER_TYPES,
            selected = eq.filterType,
            enabled = eq.enabled,
            onSelect = JamesDspPrefs::setEqFilterType,
        )
        RowDivider()
        JdspChoiceRow(
            title = "Interpolation",
            options = JamesDspSettings.EQ_INTERPOLATIONS,
            selected = eq.interpolation,
            enabled = eq.enabled,
            onSelect = JamesDspPrefs::setEqInterpolation,
        )
    }

    SettingsGroup(header = "Presets") {
        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(JamesDspSettings.EQ_PRESETS) { preset ->
                FilterChip(
                    selected = false,
                    enabled = eq.enabled,
                    onClick = {
                        val values = preset.second.split(';').mapNotNull { it.toDoubleOrNull() }
                        if (values.size == 15) {
                            JamesDspPrefs.setEqBands(
                                JamesDspSettings.formatEqBands(
                                    values.toDoubleArray(),
                                    frequencies,
                                ),
                            )
                        }
                    },
                    label = { Text(preset.first) },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
    }

    SettingsGroup(header = "Bands") {
        for (index in 0 until 15) {
            JdspSlider(
                title = if (frequencies[index] >= 1000.0) {
                    String.format("%.1f kHz", frequencies[index] / 1000.0)
                } else {
                    "${frequencies[index].roundToInt()} Hz"
                },
                value = gains[index].toFloat(),
                range = -12f..12f,
                valueLabel = "${formatDb(gains[index].toFloat())} dB",
                enabled = eq.enabled,
                onChange = { value ->
                    val next = gains.copyOf()
                    next[index] = value.toDouble()
                    JamesDspPrefs.setEqBands(
                        JamesDspSettings.formatEqBands(next, frequencies),
                    )
                },
            )
            if (index != 14) RowDivider()
        }
    }

    SettingsGroup(header = "Advanced") {
        JdspTextEditor(
            title = "Bands (15 gains then 15 frequencies)",
            value = eq.bands,
            enabled = eq.enabled,
            onCommit = JamesDspPrefs::setEqBands,
        )
    }
}

@Composable
internal fun GraphicEqPage(geq: JamesDspSettings.GraphicEq) {
    val nodes = remember(geq.nodes) { JamesDspGraphicEq.parseNodes(geq.nodes) }
    var editing by remember { mutableStateOf<Int?>(null) }

    SettingsGroup {
        JdspToggleRow(
            title = "Enable graphic equalizer",
            checked = geq.enabled,
            onCheckedChange = JamesDspPrefs::setGeqEnabled,
        )
    }

    SettingsGroup(
        header = "Curve",
        footer = "Gains between nodes are interpolated logarithmically in frequency.",
    ) {
        if (nodes.isEmpty()) {
            Text(
                text = "No nodes yet",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            nodes.forEachIndexed { index, node ->
                SettingsRow(
                    title = if (node.first >= 1000.0) {
                        String.format("%.1f kHz", node.first / 1000.0)
                    } else {
                        "${node.first.roundToInt()} Hz"
                    },
                    value = "${formatDb(node.second.toFloat())} dB",
                    enabled = geq.enabled,
                    onClick = { editing = index },
                )
                RowDivider()
            }
        }
        SettingsRow(
            title = "Add node",
            subtitle = "At 1 kHz, 0 dB",
            enabled = geq.enabled,
            onClick = {
                val updated = nodes + (1000.0 to 0.0)
                JamesDspPrefs.setGeqNodes(JamesDspGraphicEq.formatNodes(updated))
            },
        )
    }

    SettingsGroup(header = "Advanced") {
        JdspTextEditor(
            title = "GraphicEQ nodes",
            value = geq.nodes,
            enabled = geq.enabled,
            onCommit = JamesDspPrefs::setGeqNodes,
        )
        Text(
            text = "Example: GraphicEQ: 20 -3.0; 50 1.5; 100 0.0; 1000 -2.0; 20000 2.0",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }

    val index = editing
    if (index != null && index in nodes.indices) {
        val original = nodes[index]
        var frequency by remember(index) {
            mutableStateOf(original.first.toFloat().coerceIn(20f, 20000f))
        }
        var gain by remember(index) { mutableStateOf(original.second.toFloat()) }

        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Node ${index + 1}") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    JdspSlider(
                        title = "Frequency",
                        value = frequency,
                        range = 20f..20000f,
                        valueLabel = if (frequency >= 1000f) {
                            String.format("%.1f kHz", frequency / 1000f)
                        } else {
                            "${frequency.roundToInt()} Hz"
                        },
                        enabled = geq.enabled,
                        onChange = { frequency = it.coerceIn(20f, 20000f) },
                    )
                    JdspSlider(
                        title = "Gain",
                        value = gain,
                        range = -30f..30f,
                        valueLabel = "${formatDb(gain)} dB",
                        enabled = geq.enabled,
                        onChange = { gain = it },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = geq.enabled,
                    onClick = {
                        val updated = nodes.toMutableList()
                        updated[index] = frequency.toDouble() to gain.toDouble()
                        JamesDspPrefs.setGeqNodes(JamesDspGraphicEq.formatNodes(updated))
                        editing = null
                    },
                ) { Text("Apply") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        enabled = geq.enabled,
                        onClick = {
                            val updated = nodes.toMutableList()
                            updated.removeAt(index)
                            JamesDspPrefs.setGeqNodes(JamesDspGraphicEq.formatNodes(updated))
                            editing = null
                        },
                    ) { Text("Delete") }
                    TextButton(onClick = { editing = null }) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
internal fun ParametricEqPage(peq: JamesDspSettings.ParametricEq) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bands = remember(peq.bands) {
        ParametricEqBandList().apply { deserialize(peq.bands) }
    }
    var editing by remember { mutableStateOf<Int?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    val apoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (text == null) {
                status = "Could not read that file"
                return@launch
            }
            val imported = ParametricEqBandList()
            val result = imported.fromApoString(text)
            JamesDspPrefs.setPeqBands(imported.serialize())
            JamesDspPrefs.setPeqPreamp(result.preampDb.toFloat())
            status = buildString {
                append("Imported ${imported.size} bands")
                if (result.skippedFilters > 0) append(", skipped ${result.skippedFilters}")
            }
        }
    }

    SettingsGroup {
        JdspToggleRow(
            title = "Enable parametric equalizer",
            checked = peq.enabled,
            onCheckedChange = JamesDspPrefs::setPeqEnabled,
        )
        RowDivider()
        JdspSlider(
            title = "Preamp",
            value = peq.preamp,
            range = -30f..0f,
            valueLabel = "${formatDb(peq.preamp)} dB",
            enabled = peq.enabled,
            onChange = JamesDspPrefs::setPeqPreamp,
        )
    }

    SettingsGroup(
        header = "Bands",
        footer = "Tap a band to change its frequency, gain, Q or filter type.",
    ) {
        if (bands.isEmpty()) {
            Text(
                text = "No bands yet",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            bands.forEachIndexed { index, band ->
                SettingsRow(
                    title = "Band ${index + 1}",
                    subtitle = "${band.filterType.displayLabel} · " +
                        "${band.frequency.roundToInt()} Hz · " +
                        "${formatDb(band.gain.toFloat())} dB · Q ${String.format("%.2f", band.q)}",
                    enabled = peq.enabled,
                    onClick = { editing = index },
                )
                RowDivider()
            }
        }
        SettingsRow(
            title = "Add band",
            subtitle = "Peaking filter at 1 kHz",
            enabled = peq.enabled,
            onClick = {
                val updated = ParametricEqBandList().apply { addAll(bands) }
                updated.add(ParametricEqBand(1000.0, 0.0, 0.7))
                JamesDspPrefs.setPeqBands(updated.serialize())
            },
        )
        RowDivider()
        SettingsRow(
            title = "Import EqualizerAPO profile",
            subtitle = "Adds its filters and preamp",
            enabled = peq.enabled,
            onClick = { apoPicker.launch(arrayOf("text/*", "application/octet-stream", "*/*")) },
        )
    }

    if (status != null) {
        Text(
            text = status.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }

    SettingsGroup(header = "Advanced") {
        JdspTextEditor(
            title = "PEQ bands",
            value = peq.bands,
            enabled = peq.enabled,
            onCommit = JamesDspPrefs::setPeqBands,
        )
        Text(
            text = "Format: PEQ: frequency gain q type; … (type 0 = PK, 1 = low shelf, 2 = high shelf)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }

    val index = editing
    if (index != null && index in bands.indices) {
        val original = bands[index]
        var filterType by remember(index) { mutableStateOf(original.filterType) }
        var frequency by remember(index) {
            mutableStateOf(original.frequency.toFloat().coerceIn(20f, 20000f))
        }
        var gain by remember(index) { mutableStateOf(original.gain.toFloat()) }
        var q by remember(index) { mutableStateOf(original.q.toFloat()) }

        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Band ${index + 1}") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    JdspChoiceRow(
                        title = "Filter type",
                        options = ParametricEqFilterType.entries.map { it.displayLabel },
                        selected = filterType.ordinal,
                        enabled = peq.enabled,
                        onSelect = { filterType = ParametricEqFilterType.entries[it] },
                    )
                    JdspSlider(
                        title = "Frequency",
                        value = frequency,
                        range = 20f..20000f,
                        valueLabel = if (frequency >= 1000f) {
                            String.format("%.1f kHz", frequency / 1000f)
                        } else {
                            "${frequency.roundToInt()} Hz"
                        },
                        enabled = peq.enabled,
                        onChange = { frequency = it.coerceIn(20f, 20000f) },
                    )
                    JdspSlider(
                        title = "Gain",
                        value = gain,
                        range = -30f..30f,
                        valueLabel = "${formatDb(gain)} dB",
                        enabled = peq.enabled,
                        onChange = { gain = it },
                    )
                    JdspSlider(
                        title = "Q",
                        value = q,
                        range = 0.1f..10f,
                        valueLabel = String.format("%.2f", q),
                        enabled = peq.enabled,
                        onChange = { q = it.coerceIn(0.1f, 10f) },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = peq.enabled,
                    onClick = {
                        val updated = ParametricEqBandList().apply { addAll(bands) }
                        updated[index] = ParametricEqBand(
                            frequency.toDouble(),
                            gain.toDouble(),
                            q.toDouble(),
                            filterType,
                        )
                        JamesDspPrefs.setPeqBands(updated.serialize())
                        editing = null
                    },
                ) { Text("Apply") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        enabled = peq.enabled,
                        onClick = {
                            val updated = ParametricEqBandList().apply { addAll(bands) }
                            updated.removeAt(index)
                            JamesDspPrefs.setPeqBands(updated.serialize())
                            editing = null
                        },
                    ) { Text("Delete") }
                    TextButton(onClick = { editing = null }) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
internal fun ReverbPage(reverb: JamesDspSettings.Reverb) {
    SettingsGroup {
        JdspToggleRow(
            title = "Enable reverb",
            checked = reverb.enabled,
            onCheckedChange = JamesDspPrefs::setReverbEnabled,
        )
    }
    SettingsGroup(header = "Preset") {
        Column {
            JamesDspSettings.REVERB_PRESETS.forEachIndexed { index, preset ->
                SettingsRow(
                    title = preset.first,
                    value = if (reverb.preset == preset.second) "Selected" else null,
                    enabled = reverb.enabled,
                    onClick = { JamesDspPrefs.setReverbPreset(preset.second) },
                )
                if (index != JamesDspSettings.REVERB_PRESETS.lastIndex) RowDivider()
            }
        }
    }
}

@Composable
internal fun StereoPage(stereo: JamesDspSettings.StereoWide) {
    SettingsGroup {
        JdspToggleRow(
            title = "Enable stereo width",
            checked = stereo.enabled,
            onCheckedChange = JamesDspPrefs::setStereoWideEnabled,
        )
        RowDivider()
        JdspSlider(
            title = "Width",
            value = stereo.level,
            range = 30f..75f,
            valueLabel = "${stereo.level.roundToInt()}%",
            enabled = stereo.enabled,
            onChange = JamesDspPrefs::setStereoWideLevel,
        )
    }
}

@Composable
internal fun CrossfeedPage(crossfeed: JamesDspSettings.Crossfeed) {
    SettingsGroup {
        JdspToggleRow(
            title = "Enable crossfeed",
            checked = crossfeed.enabled,
            onCheckedChange = JamesDspPrefs::setCrossfeedEnabled,
        )
    }
    SettingsGroup(header = "Mode") {
        Column {
            JamesDspSettings.CROSSFEED_MODES.forEachIndexed { index, label ->
                SettingsRow(
                    title = label,
                    value = if (crossfeed.mode == index) "Selected" else null,
                    enabled = crossfeed.enabled,
                    onClick = { JamesDspPrefs.setCrossfeedMode(index) },
                )
                if (index != JamesDspSettings.CROSSFEED_MODES.lastIndex) RowDivider()
            }
        }
    }
    SettingsGroup(header = "Custom (mode 99)") {
        JdspSlider(
            title = "Cut frequency",
            value = crossfeed.customFcut.toFloat(),
            range = 300f..2000f,
            valueLabel = "${crossfeed.customFcut} Hz",
            enabled = crossfeed.enabled,
            onChange = {
                JamesDspPrefs.setCrossfeedCustom(it.roundToInt(), crossfeed.customFeed)
            },
        )
        RowDivider()
        JdspSlider(
            title = "Feed level",
            value = crossfeed.customFeed.toFloat(),
            range = 0f..100f,
            valueLabel = "${crossfeed.customFeed}",
            enabled = crossfeed.enabled,
            onChange = {
                JamesDspPrefs.setCrossfeedCustom(crossfeed.customFcut, it.roundToInt())
            },
        )
        RowDivider()
        SettingsRow(
            title = "Use custom mode",
            subtitle = if (crossfeed.mode == 99) "Active" else "Overrides the selected preset",
            onClick = { JamesDspPrefs.setCrossfeedMode(99) },
            enabled = crossfeed.enabled,
        )
    }
}

@Composable
internal fun TubePage(tube: JamesDspSettings.VacuumTube) {
    SettingsGroup {
        JdspToggleRow(
            title = "Enable vacuum tube",
            checked = tube.enabled,
            onCheckedChange = JamesDspPrefs::setTubeEnabled,
        )
        RowDivider()
        JdspSlider(
            title = "Drive",
            value = tube.drive,
            range = -3f..12f,
            valueLabel = String.format("%.1f", tube.drive),
            enabled = tube.enabled,
            onChange = JamesDspPrefs::setTubeDrive,
        )
    }
}

@Composable
internal fun DdcPage(ddc: JamesDspSettings.Ddc, onPick: () -> Unit) {
    val context = LocalContext.current
    val files = remember(ddc.path) {
        JamesDspFiles.categoryDir(context, JamesDspFiles.DDC)
            .listFiles()?.sortedBy { it.name.lowercase() } ?: emptyList()
    }
    SettingsGroup {
        JdspToggleRow(
            title = "Enable ViPER DDC",
            checked = ddc.enabled,
            onCheckedChange = JamesDspPrefs::setDdcEnabled,
        )
        RowDivider()
        SettingsRow(
            title = "Import DDC file",
            subtitle = "Add a .vdc profile from storage",
            onClick = onPick,
        )
    }
    FileList(
        header = "Profiles",
        files = files,
        selected = ddc.path,
        enabled = ddc.enabled,
        onSelect = { JamesDspPrefs.setDdcPath(JamesDspFiles.storedPath(context, it)) },
    )
}

@Composable
internal fun ConvolverPage(convolver: JamesDspSettings.Convolver, onPick: () -> Unit) {
    val context = LocalContext.current
    val files = remember(convolver.path) {
        JamesDspFiles.categoryDir(context, JamesDspFiles.CONVOLVER)
            .listFiles()?.sortedBy { it.name.lowercase() } ?: emptyList()
    }
    SettingsGroup {
        JdspToggleRow(
            title = "Enable convolver",
            checked = convolver.enabled,
            onCheckedChange = JamesDspPrefs::setConvolverEnabled,
        )
        RowDivider()
        SettingsRow(
            title = "Import impulse response",
            subtitle = "Add a .wav or .irs file from storage",
            onClick = onPick,
        )
    }
    FileList(
        header = "Impulse responses",
        files = files,
        selected = convolver.path,
        enabled = convolver.enabled,
        onSelect = { JamesDspPrefs.setConvolverPath(JamesDspFiles.storedPath(context, it)) },
    )
    SettingsGroup(header = "Convolution") {
        JdspChoiceRow(
            title = "Mode",
            options = listOf("Original", "Shrink", "Minimum-phase shrink"),
            selected = convolver.mode,
            enabled = convolver.enabled,
            onSelect = JamesDspPrefs::setConvolverMode,
        )
    }
    SettingsGroup(header = "Advanced") {
        JdspTextEditor(
            title = "Advanced impulse editing",
            value = convolver.advanced,
            enabled = convolver.enabled,
            onCommit = JamesDspPrefs::setConvolverAdvanced,
        )
        val mapping = JamesDspPrefs.convolverSampleRateFiles()
        JdspTextEditor(
            title = "Sample-rate files (JSON, e.g. {\"48000\":\"Convolver/x.wav\"})",
            value = mapping,
            enabled = convolver.enabled,
            onCommit = JamesDspPrefs::setConvolverSampleRateFiles,
        )
    }
}

@Composable
internal fun LiveprogPage(liveprog: JamesDspSettings.Liveprog, onPick: () -> Unit) {
    val context = LocalContext.current
    val files = remember(liveprog.path) {
        JamesDspFiles.categoryDir(context, JamesDspFiles.LIVEPROG)
            .listFiles()?.filter { it.extension.equals("eel", true) }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()
    }
    SettingsGroup {
        JdspToggleRow(
            title = "Enable Liveprog",
            checked = liveprog.enabled,
            onCheckedChange = JamesDspPrefs::setLiveprogEnabled,
        )
        RowDivider()
        SettingsRow(
            title = "Import EEL2 script",
            subtitle = "Add a .eel script from storage",
            onClick = onPick,
        )
    }
    FileList(
        header = "Scripts",
        files = files,
        selected = liveprog.path,
        enabled = liveprog.enabled,
        onSelect = { JamesDspPrefs.setLiveprogPath(JamesDspFiles.storedPath(context, it)) },
    )
    if (liveprog.script != null) {
        LiveprogParameters(liveprog)
        LiveprogEditor(liveprog)
    }
}

@Composable
private fun LiveprogParameters(liveprog: JamesDspSettings.Liveprog) {
    val context = LocalContext.current
    val file = remember(liveprog.path) {
        JamesDspFiles.resolve(context, liveprog.path)
    }
    val parser = remember(liveprog.path, liveprog.script) {
        EelParser().also { it.load(file.absolutePath) }
    }
    if (parser.properties.isEmpty()) return
    SettingsGroup(header = "Parameters") {
        parser.properties.forEachIndexed { index, property ->
            when (property) {
                is EelProperty.NumberRange -> {
                    JdspSlider(
                        title = property.description.ifBlank { property.key },
                        value = property.value,
                        range = property.minimum..property.maximum,
                        valueLabel = property.valueAsString(),
                        enabled = liveprog.enabled,
                        onChange = { property.value = it },
                        onFinished = {
                            parser.manipulateProperty(property)
                            JamesDspPrefs.setLiveprogPath(liveprog.path)
                        },
                    )
                }
                is EelProperty.List -> {
                    JdspChoiceRow(
                        title = property.description.ifBlank { property.key },
                        options = property.options,
                        selected = property.value,
                        enabled = liveprog.enabled,
                        onSelect = { value ->
                            property.value = value
                            parser.manipulateProperty(property)
                            JamesDspPrefs.setLiveprogPath(liveprog.path)
                        },
                    )
                }
            }
            if (index != parser.properties.lastIndex) RowDivider()
        }
    }
}

@Composable
private fun LiveprogEditor(liveprog: JamesDspSettings.Liveprog) {
    val context = LocalContext.current
    val file = remember(liveprog.path) {
        JamesDspFiles.resolve(context, liveprog.path)
    }
    var text by remember(liveprog.path, liveprog.script) {
        mutableStateOf(liveprog.script ?: "")
    }
    SettingsGroup(header = "Script") {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .heightIn(min = 180.dp),
            textStyle = MaterialTheme.typography.bodySmall,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                enabled = liveprog.enabled,
                onClick = {
                    runCatching { file.writeText(text) }
                    JamesDspPrefs.setLiveprogPath(liveprog.path)
                },
            ) {
                Text("Apply script")
            }
        }
    }
}

@Composable
private fun FileList(
    header: String,
    files: List<File>,
    selected: String,
    enabled: Boolean,
    onSelect: (File) -> Unit,
) {
    SettingsGroup(header = header) {
        if (files.isEmpty()) {
            Text(
                text = "No files yet",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            files.forEachIndexed { index, file ->
                SettingsRow(
                    title = file.name,
                    value = if (selected.endsWith(file.name)) "Selected" else null,
                    enabled = enabled,
                    onClick = { onSelect(file) },
                )
                if (index != files.lastIndex) RowDivider()
            }
        }
    }
}

@Composable
internal fun PresetsPage(
    status: String?,
    onStatus: (String?) -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onShare: (File) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val presets = remember(status) { JamesDspPresets.list(context) }
    var name by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<File?>(null) }

    SettingsGroup(header = "Current settings") {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Preset name") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = {
                    val target = JamesDspPresets.sanitizeName(name.ifBlank { "Preset" })
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            JamesDspPresets.save(context, target)
                        }
                        onStatus(if (ok) "Saved preset $target" else "Could not save preset")
                    }
                },
            ) {
                Text("Save")
            }
        }
        RowDivider()
        SettingsRow(
            title = "Import preset",
            subtitle = "Open a RootlessJamesDSP .tar archive",
            onClick = onImport,
        )
        RowDivider()
        SettingsRow(
            title = "Export current settings",
            subtitle = "Write a RootlessJamesDSP-compatible archive",
            onClick = onExport,
        )
    }

    if (status != null) {
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }

    SettingsGroup(header = "Saved presets") {
        if (presets.isEmpty()) {
            Text(
                text = "No saved presets",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            presets.forEachIndexed { index, file ->
                var menuOpen by remember(file.name) { mutableStateOf(false) }
                SettingsRow(
                    title = file.nameWithoutExtension,
                    subtitle = "${file.length() / 1024} KB",
                    onClick = {
                        scope.launch {
                            onStatus(
                                withContext(Dispatchers.IO) {
                                    JamesDspPresets.load(context, file).fold(
                                        onSuccess = { "Loaded ${it.name}" },
                                        onFailure = { "Load failed: ${it.message ?: "unknown error"}" },
                                    )
                                },
                            )
                        }
                    },
                    trailing = {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Preset actions")
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    onClick = {
                                        menuOpen = false
                                        renameTarget = file
                                        renameText = file.nameWithoutExtension
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Share") },
                                    onClick = {
                                        menuOpen = false
                                        onShare(file)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Delete") },
                                    onClick = {
                                        menuOpen = false
                                        deleteTarget = file
                                    },
                                )
                            }
                        }
                    },
                )
                if (index != presets.lastIndex) RowDivider()
            }
        }
    }

    val target = renameTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename preset") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val newName = JamesDspPresets.sanitizeName(renameText)
                        val renamed = target.renameTo(JamesDspPresets.file(context, newName))
                        renameTarget = null
                        onStatus(if (renamed) "Renamed to $newName" else "Rename failed")
                    },
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }

    val doomed = deleteTarget
    if (doomed != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete preset?") },
            text = { Text("${doomed.nameWithoutExtension} will be removed from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val deleted = doomed.delete()
                        deleteTarget = null
                        onStatus(if (deleted) "Deleted ${doomed.nameWithoutExtension}" else "Delete failed")
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun ProfilesPage() {
    val context = LocalContext.current
    val enabled by JamesDspProfiles.enabled.collectAsStateWithLifecycle()
    val revision by JamesDspProfiles.revision.collectAsStateWithLifecycle()
    val devices by JamesDspProfiles.devices.collectAsStateWithLifecycle()
    val presets = remember(revision) {
        JamesDspPresets.list(context).map { it.nameWithoutExtension }
    }
    var picker by remember { mutableStateOf<ProfilePicker?>(null) }

    SettingsGroup {
        JdspToggleRow(
            title = "Apply presets automatically",
            checked = enabled,
            onCheckedChange = JamesDspProfiles::setEnabled,
        )
    }

    SettingsGroup(header = "Output groups") {
        val groups = listOf(
            AudioRouting.Kind.PHONE,
            AudioRouting.Kind.WIRED,
            AudioRouting.Kind.USB,
            AudioRouting.Kind.BLUETOOTH,
        )
        groups.forEachIndexed { index, kind ->
            val label = JamesDspProfiles.Device(kind, "").label
            val current = JamesDspProfiles.groupPreset(kind)
            SettingsRow(
                title = label,
                value = current ?: "None",
                enabled = enabled,
                onClick = {
                    picker = ProfilePicker(label, current) { preset ->
                        JamesDspProfiles.setGroupPreset(kind, preset)
                    }
                },
            )
            if (index != groups.lastIndex) RowDivider()
        }
    }

    SettingsGroup(
        header = "Connected devices",
        footer = "A device assignment wins over its group.",
    ) {
        if (devices.isEmpty()) {
            Text(
                text = "No outputs connected",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            devices.forEachIndexed { index, output ->
                val device = output
                val current = JamesDspProfiles.presetFor(device)
                SettingsRow(
                    title = device.label,
                    subtitle = if (output.isActive) "Active output" else null,
                    value = current ?: "None",
                    enabled = enabled,
                    onClick = {
                        picker = ProfilePicker(device.label, current) { preset ->
                            JamesDspProfiles.setPresetFor(device, preset)
                        }
                    },
                )
                if (index != devices.lastIndex) RowDivider()
            }
        }
    }

    val active = picker
    if (active != null) {
        AlertDialog(
            onDismissRequest = { picker = null },
            title = { Text(active.label) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    PickerRow("None", active.current == null) {
                        active.onPick(null)
                        picker = null
                    }
                    presets.forEach { preset ->
                        PickerRow(preset, active.current == preset) {
                            active.onPick(preset)
                            picker = null
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { picker = null }) { Text("Close") }
            },
        )
    }
}

private data class ProfilePicker(
    val label: String,
    val current: String?,
    val onPick: (String?) -> Unit,
)

@Composable
private fun PickerRow(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Text(
                text = "Selected",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
internal fun JdspChoiceRow(
    title: String,
    options: List<String>,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(6.dp))
        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(options.size) { index ->
                FilterChip(
                    selected = selected == index,
                    enabled = enabled,
                    onClick = { onSelect(index) },
                    label = { Text(options[index]) },
                )
            }
        }
    }
}

@Composable
internal fun JdspTextEditor(
    title: String,
    value: String,
    enabled: Boolean,
    onCommit: (String) -> Unit,
) {
    var text by remember(value) { mutableStateOf(value) }
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodySmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Spacer(Modifier.width(8.dp))
            TextButton(enabled = enabled && text != value, onClick = { onCommit(text) }) {
                Text("Apply")
            }
        }
    }
}
