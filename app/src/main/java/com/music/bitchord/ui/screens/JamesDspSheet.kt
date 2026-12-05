package com.music.bitchord.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
import com.music.bitchord.dsp.JamesDspFiles
import com.music.bitchord.dsp.JamesDspPrefs
import com.music.bitchord.dsp.JamesDspPresets
import com.music.bitchord.dsp.JamesDspSettings
import com.music.bitchord.playback.audio.JamesDspNative
import com.music.bitchord.ui.components.menu.HostedSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The full JamesDSP control surface, a 1:1 port of RootlessJamesDSP's pages.
 *
 * Every module the native engine exposes has its own page, in the reference
 * order, with the reference's ranges and preset tables.  The master switch and
 * the module switches write to the `dsp_*` preferences directly; presets and
 * device profiles are pages of their own.
 */
private enum class JdspPage {
    ROOT, OUTPUT, COMPANDER, BASS, EQ, GEQ, PEQ, REVERB, STEREO,
    CROSSFEED, TUBE, DDC, CONVOLVER, LIVEPROG, PRESETS, PROFILES,
}

@Composable
fun JamesDspSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val settings by JamesDspPrefs.settings.collectAsStateWithLifecycle()
    val available = remember { JamesDspNative.available }
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(JdspPage.ROOT) }
    var status by remember { mutableStateOf<String?>(null) }

    // One picker for the three file libraries.  The category is remembered
    // when the row is tapped because the callback only receives the URI.
    var importCategory by remember { mutableStateOf<String?>(null) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val category = importCategory
        importCategory = null
        if (uri == null || category == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                JamesDspFiles.importUri(context, uri, category)
            }
            if (file == null) {
                status = "Could not import that file"
                return@launch
            }
            val stored = JamesDspFiles.storedPath(context, file)
            when (category) {
                JamesDspFiles.DDC -> JamesDspPrefs.setDdcPath(stored)
                JamesDspFiles.LIVEPROG -> JamesDspPrefs.setLiveprogPath(stored)
                JamesDspFiles.CONVOLVER -> JamesDspPrefs.setConvolverPath(stored)
            }
            status = "Imported ${file.name}"
        }
    }

    val presetImportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = withContext(Dispatchers.IO) {
                JamesDspPresets.import(context, uri).fold(
                    onSuccess = { "Imported preset ${it.name}" },
                    onFailure = { "Import failed: ${it.message ?: "unknown error"}" },
                )
            }
        }
    }

    val presetExportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-tar"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        JamesDspPresets.exportCurrent(context, output)
                    } ?: false
                }.fold(
                    onSuccess = { ok -> if (ok) "Preset exported" else "Export failed" },
                    onFailure = { "Export failed: ${it.message ?: "unknown error"}" },
                )
            }
        }
    }

    fun pick(category: String) {
        importCategory = category
        filePicker.launch(arrayOf("*/*"))
    }

    HostedSheet(onDismiss = onDismiss) { _ ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 30.dp),
        ) {
            if (page == JdspPage.ROOT) {
                RootPage(
                    settings = settings,
                    available = available,
                    status = status,
                    onToggle = JamesDspPrefs::setEnabled,
                    onOpen = { page = it },
                )
            } else {
                PageHeader(
                    title = page.title(),
                    subtitle = page.subtitle(),
                    onBack = { page = JdspPage.ROOT },
                )
                when (page) {
                    JdspPage.OUTPUT -> OutputPage(settings.output)
                    JdspPage.COMPANDER -> CompanderPage(settings.compander)
                    JdspPage.BASS -> BassPage(settings.bass)
                    JdspPage.EQ -> MultimodalEqPage(settings.equalizer)
                    JdspPage.GEQ -> GraphicEqPage(settings.graphicEq)
                    JdspPage.PEQ -> ParametricEqPage(settings.parametricEq)
                    JdspPage.REVERB -> ReverbPage(settings.reverb)
                    JdspPage.STEREO -> StereoPage(settings.stereoWide)
                    JdspPage.CROSSFEED -> CrossfeedPage(settings.crossfeed)
                    JdspPage.TUBE -> TubePage(settings.tube)
                    JdspPage.DDC -> DdcPage(settings.ddc, onPick = { pick(JamesDspFiles.DDC) })
                    JdspPage.CONVOLVER -> ConvolverPage(
                        settings.convolver,
                        onPick = { pick(JamesDspFiles.CONVOLVER) },
                    )
                    JdspPage.LIVEPROG -> LiveprogPage(
                        settings.liveprog,
                        onPick = { pick(JamesDspFiles.LIVEPROG) },
                    )
                    JdspPage.PRESETS -> PresetsPage(
                        status = status,
                        onStatus = { status = it },
                        onImport = { presetImportPicker.launch(arrayOf("application/x-tar", "application/octet-stream", "*/*")) },
                        onExport = { presetExportPicker.launch("Auris preset.tar") },
                        onShare = { file ->
                            scope.launch {
                                status = withContext(Dispatchers.IO) {
                                    sharePreset(context, file)
                                }
                            }
                        },
                    )
                    JdspPage.PROFILES -> ProfilesPage()
                    JdspPage.ROOT -> Unit
                }
            }
        }
    }
}

@Composable
private fun RootPage(
    settings: JamesDspSettings,
    available: Boolean,
    status: String?,
    onToggle: (Boolean) -> Unit,
    onOpen: (JdspPage) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "JamesDSP",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Native audio engine by James Fung, running inside Auris",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = settings.enabled && available,
            enabled = available,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                checkedBorderColor = MaterialTheme.colorScheme.primary,
            ),
        )
    }
    Spacer(Modifier.height(8.dp))
    Text(
        text = if (available) {
            "Runs on Auris's own playback stream. No root, no session capture, and no effect on other apps."
        } else {
            "JamesDSP is not available in this build."
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (available) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.error
        },
    )
    if (status != null) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }

    SettingsGroup(header = "Output") {
        SettingsRow(
            title = "Output control",
            subtitle = "Limiter, release and post gain",
            value = "${formatDb(settings.output.postGain)} dB",
            onClick = { onOpen(JdspPage.OUTPUT) },
        )
    }

    SettingsGroup(header = "Dynamics") {
        ModuleRow(
            title = "Compander",
            subtitle = "Multiband compression and expansion",
            checked = settings.compander.enabled,
            onCheckedChange = JamesDspPrefs::setCompanderEnabled,
            onClick = { onOpen(JdspPage.COMPANDER) },
        )
        RowDivider()
        ModuleRow(
            title = "Dynamic bass boost",
            subtitle = "Frequency-dependent low-end boost",
            checked = settings.bass.enabled,
            onCheckedChange = JamesDspPrefs::setBassEnabled,
            onClick = { onOpen(JdspPage.BASS) },
        )
    }

    SettingsGroup(header = "Equalizers") {
        ModuleRow(
            title = "Multimodal equalizer",
            subtitle = "15-band FIR/IIR with interpolated response",
            checked = settings.equalizer.enabled,
            onCheckedChange = JamesDspPrefs::setEqEnabled,
            onClick = { onOpen(JdspPage.EQ) },
        )
        RowDivider()
        ModuleRow(
            title = "Graphic equalizer",
            subtitle = "Arbitrary response curve",
            checked = settings.graphicEq.enabled,
            onCheckedChange = JamesDspPrefs::setGeqEnabled,
            onClick = { onOpen(JdspPage.GEQ) },
        )
        RowDivider()
        ModuleRow(
            title = "Parametric equalizer",
            subtitle = "Biquad bands with preamp",
            checked = settings.parametricEq.enabled,
            onCheckedChange = JamesDspPrefs::setPeqEnabled,
            onClick = { onOpen(JdspPage.PEQ) },
        )
    }

    SettingsGroup(header = "Space") {
        ModuleRow(
            title = "Reverb",
            subtitle = "Room and hall simulations",
            checked = settings.reverb.enabled,
            onCheckedChange = JamesDspPrefs::setReverbEnabled,
            onClick = { onOpen(JdspPage.REVERB) },
        )
        RowDivider()
        ModuleRow(
            title = "Stereo width",
            subtitle = "Mid/side widening",
            checked = settings.stereoWide.enabled,
            onCheckedChange = JamesDspPrefs::setStereoWideEnabled,
            onClick = { onOpen(JdspPage.STEREO) },
        )
        RowDivider()
        ModuleRow(
            title = "Crossfeed",
            subtitle = "Headphone speaker simulation",
            checked = settings.crossfeed.enabled,
            onCheckedChange = JamesDspPrefs::setCrossfeedEnabled,
            onClick = { onOpen(JdspPage.CROSSFEED) },
        )
    }

    SettingsGroup(header = "Colour") {
        ModuleRow(
            title = "Vacuum tube",
            subtitle = "Harmonic saturation",
            checked = settings.tube.enabled,
            onCheckedChange = JamesDspPrefs::setTubeEnabled,
            onClick = { onOpen(JdspPage.TUBE) },
        )
    }

    SettingsGroup(header = "Impulse and correction") {
        ModuleRow(
            title = "ViPER DDC",
            subtitle = "Device correction profiles",
            checked = settings.ddc.enabled,
            onCheckedChange = JamesDspPrefs::setDdcEnabled,
            onClick = { onOpen(JdspPage.DDC) },
        )
        RowDivider()
        ModuleRow(
            title = "Convolver",
            subtitle = "Impulse response convolution",
            checked = settings.convolver.enabled,
            onCheckedChange = JamesDspPrefs::setConvolverEnabled,
            onClick = { onOpen(JdspPage.CONVOLVER) },
        )
        RowDivider()
        ModuleRow(
            title = "Liveprog",
            subtitle = "EEL2 scripts with editable parameters",
            checked = settings.liveprog.enabled,
            onCheckedChange = JamesDspPrefs::setLiveprogEnabled,
            onClick = { onOpen(JdspPage.LIVEPROG) },
        )
    }

    SettingsGroup(header = "Presets and devices") {
        SettingsRow(
            title = "Presets",
            subtitle = "Save, import, export and share RootlessJamesDSP presets",
            onClick = { onOpen(JdspPage.PRESETS) },
        )
        RowDivider()
        SettingsRow(
            title = "Device profiles",
            subtitle = "Apply a preset when the output changes",
            onClick = { onOpen(JdspPage.PROFILES) },
        )
    }

    Spacer(Modifier.height(18.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "JamesDSP is by James Fung and GPL-licensed. Used with permission.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        androidx.compose.material3.TextButton(onClick = JamesDspPrefs::resetAll) {
            Text("Reset")
        }
    }
}

@Composable
private fun ModuleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        trailing = {
            SettingsSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
            )
        },
    )
}

@Composable
private fun PageHeader(title: String, subtitle: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun JdspToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        SettingsSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
internal fun JdspSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    enabled: Boolean = true,
    steps: Int = 0,
    onFinished: (() -> Unit)? = null,
    onChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        com.music.bitchord.ui.components.AurisSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            enabled = enabled,
            onValueChangeFinished = onFinished,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun JdspPage.title(): String = when (this) {
    JdspPage.OUTPUT -> "Output control"
    JdspPage.COMPANDER -> "Compander"
    JdspPage.BASS -> "Dynamic bass boost"
    JdspPage.EQ -> "Multimodal equalizer"
    JdspPage.GEQ -> "Graphic equalizer"
    JdspPage.PEQ -> "Parametric equalizer"
    JdspPage.REVERB -> "Reverb"
    JdspPage.STEREO -> "Stereo width"
    JdspPage.CROSSFEED -> "Crossfeed"
    JdspPage.TUBE -> "Vacuum tube"
    JdspPage.DDC -> "ViPER DDC"
    JdspPage.CONVOLVER -> "Convolver"
    JdspPage.LIVEPROG -> "Liveprog"
    JdspPage.PRESETS -> "Presets"
    JdspPage.PROFILES -> "Device profiles"
    JdspPage.ROOT -> "JamesDSP"
}

private fun JdspPage.subtitle(): String = when (this) {
    JdspPage.OUTPUT -> "Final limiter and level"
    JdspPage.COMPANDER -> "Multiband dynamics"
    JdspPage.BASS -> "Frequency-dependent low-end boost"
    JdspPage.EQ -> "15 bands, FIR or IIR"
    JdspPage.GEQ -> "Arbitrary response curve"
    JdspPage.PEQ -> "Biquad bands"
    JdspPage.REVERB -> "Room and hall simulations"
    JdspPage.STEREO -> "Mid/side widening"
    JdspPage.CROSSFEED -> "Headphone speaker simulation"
    JdspPage.TUBE -> "Harmonic saturation"
    JdspPage.DDC -> "Device correction profiles"
    JdspPage.CONVOLVER -> "Impulse response convolution"
    JdspPage.LIVEPROG -> "EEL2 scripts"
    JdspPage.PRESETS -> "RootlessJamesDSP-compatible archives"
    JdspPage.PROFILES -> "Per-output preset switching"
    JdspPage.ROOT -> ""
}

private fun sharePreset(context: android.content.Context, file: java.io.File): String {
    return runCatching {
        val dir = java.io.File(context.cacheDir, "shared/presets").apply { mkdirs() }
        val copy = java.io.File(dir, file.name)
        file.copyTo(copy, overwrite = true)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            copy,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/x-tar"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share preset"))
        "Sharing ${file.name}"
    }.getOrElse { "Could not share: ${it.message ?: "unknown error"}" }
}

internal fun formatDb(value: Float): String =
    if (value > 0f) String.format("+%.1f", value) else String.format("%.1f", value)
