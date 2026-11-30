package com.music.bitchord.ui.screens

import com.music.bitchord.ui.components.ConfirmationAlert
import com.music.bitchord.util.AppRelaunch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.ColumnScope
import android.media.AudioFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AutomixPerformanceMode
import com.music.bitchord.data.settings.HomeProvider
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.smart.AutomixModels
import kotlin.math.roundToInt

/** The Playback category: crossfade and Automix, the home provider, and how the queue behaves. */
@Composable
internal fun PlaybackSettings(
    search: SettingsSearch,
    sheets: SettingsSheets,
) {
    val crossfade by AppSettings.crossfadeSeconds.collectAsStateWithLifecycle()
    val smartFade by AppSettings.smartFadeEnabled.collectAsStateWithLifecycle()
    // Bit-perfect output arms no blend at all — see
    // CrossfadeController.considerAutoTransition — so both rows say so rather
    // than describe a transition that will not happen (GitHub #60).
    val bitPerfect by AppSettings.bitPerfect.collectAsStateWithLifecycle()
    val automixPerformance by AppSettings.automixPerformanceMode.collectAsStateWithLifecycle()
    val automixModels by AutomixModels.state.collectAsStateWithLifecycle()
    var confirmDeleteAutomixModel by remember { mutableStateOf(false) }
    val skipSilence by AppSettings.skipSilence.collectAsStateWithLifecycle()
    val spatialAudio by AppSettings.spatialAudio.collectAsStateWithLifecycle()
    val simulatedAtmos by AppSettings.simulatedAtmos.collectAsStateWithLifecycle()
    val unsupportedDolbyAtmos by AppSettings.unsupportedDolbyAtmos.collectAsStateWithLifecycle()
    val softwareAtmosAvailable = remember {
        !DeviceCodecs.decodesAtmosInHardware && DeviceCodecs.playsDolbyAtmos
    }
    var showUnsupportedAtmosWarning by remember { mutableStateOf(false) }
    val outputStatus by AudioOutputStatus.current.collectAsStateWithLifecycle()
    val playingFormat by NerdStats.current.collectAsStateWithLifecycle()
    // Derived, so a format publish that leaves the answer as it was (most of
    // them: bitrate, decoder, the next track in the same format) does not
    // recompose the page. Read by the spatial audio row alone.
    val playingDolbyAtmos by remember { derivedStateOf { playingFormat?.isDolbyAtmos == true } }
    val stopOnTaskRemoved by AppSettings.stopOnTaskRemoved.collectAsStateWithLifecycle()
    val swipeToPlayNext by AppSettings.swipeToPlayNext.collectAsStateWithLifecycle()
    val dontRepeatSuggestions by AppSettings.dontRepeatSuggestions.collectAsStateWithLifecycle()
    val preferMusicOnly by AppSettings.preferMusicOnly.collectAsStateWithLifecycle()
    val smartVersionAlignment by AppSettings.smartVersionAlignment.collectAsStateWithLifecycle()
    SearchableSettingsGroup(search, SettingsCategory.PLAYBACK) {
        val preferMusicOnlyTitle = stringResource(R.string.prefer_music_only)
        row(preferMusicOnlyTitle, "video", "audio", "music video") {
            SettingsRow(
                icon = Icons.Rounded.SmartDisplay,
                title = preferMusicOnlyTitle,
                subtitle = stringResource(R.string.prefer_music_only_subtitle),
                trailing = {
                    SettingsSwitch(
                        checked = preferMusicOnly,
                        onCheckedChange = AppSettings::setPreferMusicOnly,
                    )
                },
                onClick = { AppSettings.setPreferMusicOnly(!preferMusicOnly) },
            )
        }
        // Automix decides its own length from each pair of tracks —
        // tempo, key, structure — so it replaces the manual slider rather
        // than needing it set to anything first.
        if (!smartFade) {
            val crossfadeTitle = stringResource(R.string.crossfade)
            row(crossfadeTitle, "fade", "gapless") {
                SliderRow(
                    icon = Icons.Rounded.Waves,
                    title = crossfadeTitle,
                    subtitle = stringResource(
                        if (bitPerfect) R.string.transitions_off_bit_perfect else R.string.crossfade_subtitle,
                    ),
                    value = if (crossfade == 0) stringResource(R.string.off) else "${crossfade}s",
                    sliderValue = crossfade.toFloat(),
                    onSliderValue = { AppSettings.setCrossfadeSeconds(it.roundToInt()) },
                    valueRange = 0f..12f,
                    steps = 11,
                )
            }
        }
        val automixTitle = stringResource(R.string.automix)
        val artTransitionTitle = stringResource(R.string.automix_art_transition)
        val miniArtTransitionTitle = stringResource(R.string.automix_mini_art_transition)
        row(
            automixTitle, "crossfade", "smart fade", "mix",
            // Searchable with Automix off too: a search for them finds the
            // row whose switch reveals them.
            artTransitionTitle, miniArtTransitionTitle,
        ) {
            SettingsRow(
                icon = Icons.Rounded.AutoAwesome,
                title = automixTitle,
                subtitle = if (bitPerfect) {
                    stringResource(R.string.transitions_off_bit_perfect)
                } else if (smartFade) {
                    stringResource(R.string.automix_enabled_subtitle)
                } else {
                    stringResource(R.string.automix_disabled_subtitle)
                },
                trailing = {
                    SettingsSwitch(
                        checked = smartFade,
                        onCheckedChange = AppSettings::setSmartFadeEnabled,
                    )
                },
                onClick = { AppSettings.setSmartFadeEnabled(!smartFade) },
            )
            // The artwork switches belong to Automix and only mean anything
            // while it is on. Ported from BitChord.
            if (smartFade) {
                val artwork by AppSettings.autoMixArtwork.collectAsStateWithLifecycle()
                SettingsSubRow(
                    title = artTransitionTitle,
                    subtitle = stringResource(R.string.automix_art_transition_subtitle),
                    checked = artwork.artTransition,
                    onCheckedChange = AppSettings::setAutoMixArtTransition,
                )
                SettingsSubRow(
                    title = miniArtTransitionTitle,
                    subtitle = stringResource(R.string.automix_mini_art_transition_subtitle),
                    checked = artwork.miniPlayerTransition,
                    onCheckedChange = AppSettings::setAutoMixMiniPlayerTransition,
                )
            }
        }
        // The weights Automix analyses with live outside the APK (see
        // AutomixModels): switching Automix on fetches them by itself, and
        // this row lets them be fetched ahead of time, retried after a
        // failure, or removed to free the space. Ported from BitChord.
        val automixModelTitle = stringResource(R.string.automix_model)
        row(automixModelTitle, "automix", "model", "download", "storage", "free space") {
            val modelMb = (AutomixModels.totalBytes / 1_000_000).toInt()
            when (val model = automixModels) {
                is AutomixModels.State.Downloading -> SettingsRow(
                    icon = Icons.Rounded.Downloading,
                    title = automixModelTitle,
                    subtitle = stringResource(
                        R.string.automix_models_downloading,
                        // This transfer's size: a Retry fetches only what is missing.
                        (model.bytes / 1_000_000).toInt(),
                        (model.fraction * 100).toInt(),
                    ),
                )
                // The action sits under the description rather than on the
                // right, where it squeezed the title and the text.
                AutomixModels.State.Failed -> {
                    // A download that failed part-way keeps the model it did
                    // finish: Delete stays on offer beside Retry to free it.
                    val partial = rememberModelOnDisk(model, confirmDeleteAutomixModel)
                    SettingsRow(
                        icon = Icons.Rounded.Download,
                        title = automixModelTitle,
                        subtitleContent = {
                            SubtitleWithAction(
                                stringResource(R.string.automix_models_failed),
                                stringResource(R.string.retry),
                                secondAction = if (partial) stringResource(R.string.delete) else null,
                                onSecondAction = { confirmDeleteAutomixModel = true },
                            )
                        },
                        onClick = AutomixModels::download,
                        trailing = {},
                    )
                }
                AutomixModels.State.Ready -> SettingsRow(
                    icon = Icons.Rounded.DownloadDone,
                    title = automixModelTitle,
                    subtitleContent = {
                        SubtitleWithAction(
                            stringResource(R.string.automix_model_ready, modelMb),
                            stringResource(R.string.delete),
                            actionColor = MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = { confirmDeleteAutomixModel = true },
                    trailing = {},
                )
                // Part of the model is still on disk: say so, and keep Delete
                // on offer rather than Download.
                AutomixModels.State.DeleteFailed -> {
                    // What a failed Delete left may not be the whole pair: then
                    // Download is offered beside Delete, as on the missing
                    // row, so it can be fetched with AutoMix off.
                    val usable by AutomixModels.usable.collectAsStateWithLifecycle()
                    // A Download from here that failed says so, with Retry, and
                    // Delete stays on offer for what is still on disk.
                    val downloadFailed by AutomixModels.downloadFailed.collectAsStateWithLifecycle()
                    SettingsRow(
                        icon = Icons.Rounded.DownloadDone,
                        title = automixModelTitle,
                        subtitleContent = {
                            if (usable) {
                                SubtitleWithAction(
                                    stringResource(R.string.automix_model_delete_failed),
                                    stringResource(R.string.delete),
                                    actionColor = MaterialTheme.colorScheme.error,
                                )
                            } else {
                                SubtitleWithAction(
                                    stringResource(
                                        if (downloadFailed) R.string.automix_models_failed else R.string.automix_model_delete_failed,
                                    ),
                                    if (downloadFailed) {
                                        stringResource(R.string.retry)
                                    } else {
                                        stringResource(R.string.automix_model_download, modelMb)
                                    },
                                    secondAction = stringResource(R.string.delete),
                                    onSecondAction = { confirmDeleteAutomixModel = true },
                                )
                            }
                        },
                        onClick = if (usable) {
                            { confirmDeleteAutomixModel = true }
                        } else {
                            AutomixModels::download
                        },
                        trailing = {},
                    )
                }
                AutomixModels.State.Missing -> {
                    // One model kept from an interrupted download still takes
                    // space: Delete beside Download, as on the failed row.
                    val partial = rememberModelOnDisk(model, confirmDeleteAutomixModel)
                    SettingsRow(
                        icon = Icons.Rounded.Download,
                        title = automixModelTitle,
                        subtitleContent = {
                            SubtitleWithAction(
                                stringResource(R.string.automix_model_missing),
                                stringResource(R.string.automix_model_download, modelMb),
                                secondAction = if (partial) stringResource(R.string.delete) else null,
                                onSecondAction = { confirmDeleteAutomixModel = true },
                            )
                        },
                        onClick = AutomixModels::download,
                        trailing = {},
                    )
                }
            }
        }
        val automixPerformanceTitle = stringResource(R.string.automix_performance)
        row(automixPerformanceTitle, "cpu", "battery") {
            SettingsRow(
                icon = Icons.Rounded.Tune,
                title = automixPerformanceTitle,
                subtitle = stringResource(R.string.automix_performance_subtitle),
                value = automixPerformance.localizedLabel(),
                onClick = { sheets.pickingAutomixPerformance = true },
            )
        }
        val skipSilenceTitle = stringResource(R.string.skip_silence)
        row(skipSilenceTitle, "silence") {
            SettingsRow(
                icon = Icons.AutoMirrored.Rounded.VolumeOff,
                title = skipSilenceTitle,
                // Silence skipping is Media3's own processor, and
                // `DefaultAudioSink.configure` appends that processor list
                // only on its 16-bit branch — the float branch gets the
                // format converter and nothing else. So on a float track
                // this switch really does nothing, and the row says so
                // rather than letting someone toggle it and wonder. The
                // equaliser is unaffected: it runs upstream of that sink.
                subtitle = if (outputStatus.actualEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    stringResource(R.string.skip_silence_float_subtitle)
                } else {
                    stringResource(R.string.skip_silence_subtitle)
                },
                trailing = {
                    SettingsSwitch(
                        checked = skipSilence,
                        onCheckedChange = AppSettings::setSkipSilence,
                    )
                },
                onClick = { AppSettings.setSkipSilence(!skipSilence) },
            )
        }
        val spatialAudioTitle = stringResource(R.string.spatial_audio)
        row(spatialAudioTitle, "surround", "3d") {
            SettingsRow(
                icon = Icons.Rounded.SurroundSound,
                title = spatialAudioTitle,
                // Widening a JOC stream would fight the object-based mix
                // Dolby has already spatialized, so the service holds this
                // off for the duration of an Atmos track — see
                // `PlaybackService.applySpatialAudioEnabled`. Said on the
                // row because the switch stays where the listener left it,
                // and a switch reading "on" over an effect that is not
                // running is the same silent lie the equaliser screen used
                // to tell.
                subtitle = if (playingDolbyAtmos) {
                    stringResource(R.string.spatial_audio_atmos_subtitle)
                } else {
                    stringResource(R.string.spatial_audio_subtitle)
                },
                trailing = {
                    SettingsSwitch(
                        checked = spatialAudio,
                        onCheckedChange = AppSettings::setSpatialAudio,
                    )
                },
                onClick = { AppSettings.setSpatialAudio(!spatialAudio) },
            )
        }
        val simAtmosTitle = stringResource(R.string.simulated_dolby_atmos)
        row(simAtmosTitle, "atmos", "simulated", "spatial", "widen") {
            SettingsRow(
                icon = Icons.Rounded.SurroundSound,
                title = simAtmosTitle,
                subtitle = stringResource(R.string.simulated_dolby_atmos_subtitle),
                trailing = {
                    SettingsSwitch(
                        checked = simulatedAtmos,
                        onCheckedChange = AppSettings::setSimulatedAtmos,
                    )
                },
                onClick = { AppSettings.setSimulatedAtmos(!simulatedAtmos) },
            )
        }
        if (softwareAtmosAvailable) {
            val unsupportedAtmosTitle = stringResource(R.string.unsupported_dolby_atmos)
            row(unsupportedAtmosTitle, "dolby", "atmos", "unsupported", "software", "battery") {
                SettingsRow(
                    icon = Icons.Rounded.SurroundSound,
                    title = unsupportedAtmosTitle,
                    subtitle = stringResource(R.string.unsupported_dolby_atmos_subtitle),
                    trailing = {
                        SettingsSwitch(
                            checked = unsupportedDolbyAtmos,
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    showUnsupportedAtmosWarning = true
                                } else {
                                    AppSettings.setUnsupportedDolbyAtmos(false)
                                }
                            },
                        )
                    },
                    onClick = {
                        if (unsupportedDolbyAtmos) {
                            AppSettings.setUnsupportedDolbyAtmos(false)
                        } else {
                            showUnsupportedAtmosWarning = true
                        }
                    },
                )
            }
        }
        val smartAlignmentTitle = stringResource(R.string.smart_version_alignment)
        row(smartAlignmentTitle, "alignment", "sync", "waveform", "video", "audio", "skit", "intro") {
            SettingsRow(
                icon = Icons.Rounded.GraphicEq,
                title = smartAlignmentTitle,
                subtitle = stringResource(R.string.smart_version_alignment_subtitle),
                trailing = {
                    SettingsSwitch(
                        checked = smartVersionAlignment,
                        onCheckedChange = AppSettings::setSmartVersionAlignment,
                    )
                },
                onClick = { AppSettings.setSmartVersionAlignment(!smartVersionAlignment) },
            )
        }
        val playNextOnSwipeTitle = stringResource(R.string.play_next_on_swipe)
        row(playNextOnSwipeTitle, "swipe", "queue") {
            SettingsRow(
                icon = Icons.Rounded.PlaylistPlay,
                title = playNextOnSwipeTitle,
                subtitle = if (swipeToPlayNext) {
                    stringResource(R.string.swipe_plays_next)
                } else {
                    stringResource(R.string.swipe_adds_to_queue)
                },
                trailing = {
                    SettingsSwitch(
                        checked = swipeToPlayNext,
                        onCheckedChange = AppSettings::setSwipeToPlayNext,
                    )
                },
                onClick = { AppSettings.setSwipeToPlayNext(!swipeToPlayNext) },
            )
        }
        val dontRepeatSongsTitle = stringResource(R.string.dont_repeat_songs)
        row(dontRepeatSongsTitle, "radio", "suggestions") {
            SettingsRow(
                icon = Icons.Rounded.History,
                title = dontRepeatSongsTitle,
                subtitle = stringResource(R.string.dont_repeat_songs_subtitle),
                trailing = {
                    SettingsSwitch(
                        checked = dontRepeatSuggestions,
                        onCheckedChange = AppSettings::setDontRepeatSuggestions,
                    )
                },
                onClick = { AppSettings.setDontRepeatSuggestions(!dontRepeatSuggestions) },
            )
        }
        val stopMusicOnCloseTitle = stringResource(R.string.stop_music_on_close)
        row(stopMusicOnCloseTitle, "notification", "background") {
            SettingsRow(
                icon = Icons.Rounded.MusicOff,
                title = stopMusicOnCloseTitle,
                subtitle = stringResource(R.string.stop_music_on_close_subtitle),
                trailing = {
                    SettingsSwitch(
                        checked = stopOnTaskRemoved,
                        onCheckedChange = AppSettings::setStopOnTaskRemoved,
                    )
                },
                onClick = { AppSettings.setStopOnTaskRemoved(!stopOnTaskRemoved) },
            )
        }
    }

    // Deleting also turns Automix off: left on, its next analysis pass would
    // simply download the model again.
    if (confirmDeleteAutomixModel) {
        val deleteContext = LocalContext.current
        // What is on disk now, read once as the dialog opens: with only part of
        // the pair left (or a partial download) Delete frees less than both.
        val freedMb = remember { automixModelMbOnDisk(deleteContext.applicationContext.filesDir) }
        ConfirmationAlert(
            title = stringResource(R.string.automix_model_delete_title),
            description = stringResource(
                R.string.automix_model_delete_warning,
                freedMb,
            ),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                confirmDeleteAutomixModel = false
                // AutoMix goes off only for a Delete that is accepted, in the
                // same step: a transfer that started since the dialog opened
                // refuses it and leaves AutoMix as it was (the row is showing
                // the download). Files left behind publish DeleteFailed, which
                // the row reports with Delete still on offer.
                val outcome = AutomixModels.delete(onAccepted = { AppSettings.setSmartFadeEnabled(false) })
                // A transfer that reserved its slot after the dialog opened
                // refuses the Delete, and AutoMix stays as it was: say why,
                // rather than closing as if it had worked.
                if (outcome == AutomixModels.DeleteOutcome.REFUSED) {
                    android.widget.Toast.makeText(
                        deleteContext,
                        deleteContext.getString(R.string.automix_model_delete_busy),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            },
            onDismiss = { confirmDeleteAutomixModel = false },
        )
    }
    if (showUnsupportedAtmosWarning) {
        ConfirmationAlert(
            title = stringResource(R.string.unsupported_dolby_atmos),
            description = stringResource(R.string.unsupported_dolby_atmos_warning),
            confirmLabel = stringResource(R.string.unsupported_dolby_atmos_enable),
            onConfirm = {
                AppSettings.setUnsupportedDolbyAtmos(true)
                showUnsupportedAtmosWarning = false
            },
            onDismiss = { showUnsupportedAtmosWarning = false },
        )
    }
}

@Composable
private fun AutomixPerformanceMode.localizedLabel(): String = stringResource(
    when (this) {
        AutomixPerformanceMode.EFFICIENT -> R.string.automix_mode_efficient
        AutomixPerformanceMode.BALANCED -> R.string.automix_mode_balanced
        AutomixPerformanceMode.PERFORMANCE -> R.string.automix_mode_performance
    },
)

/** The selected content provider, as the catalogue rows show it. */
@Composable
internal fun HomeProvider.localizedLabel(): String = stringResource(
    when (this) {
        HomeProvider.YOUTUBE -> R.string.home_provider_youtube
        HomeProvider.SPOTIFY -> R.string.spotify
    },
)

/**
 * The music-catalogue picker, opened on its row, with the restart it costs
 * said at the head.
 *
 * Choosing the other catalogue restarts the app. The choice is written
 * before the restart so the new process reads it, and the restart is what
 * makes it total: Flow's and Autoplay's learning were trained against the
 * catalogue being left behind. See [HomeProvider] and [AppRelaunch].
 */
@Composable
internal fun ColumnScope.HomeProviderMenu(close: () -> Unit) {
    val context = LocalContext.current
    val selected by AppSettings.homeProvider.collectAsStateWithLifecycle()
    SettingsChoiceMenu(
        title = stringResource(R.string.home_provider),
        subtitle = stringResource(R.string.home_provider_restart),
        choices = HomeProvider.entries.map { provider ->
            SettingsChoice(
                label = provider.localizedLabel(),
                detail = stringResource(
                    when (provider) {
                        HomeProvider.YOUTUBE -> R.string.home_provider_youtube_subtitle
                        HomeProvider.SPOTIFY -> R.string.home_provider_spotify_subtitle
                    },
                ),
                selected = provider == selected,
            ) {
                if (provider != selected) {
                    AppSettings.setHomeProvider(provider)
                    AppRelaunch.relaunch(context)
                }
            }
        },
        close = close,
    )
}


/** A row's description with its one action under it, in the accent colour unless told otherwise. */
@Composable
private fun SubtitleWithAction(
    subtitle: String,
    action: String,
    actionColor: Color = MaterialTheme.colorScheme.primary,
    /** A second action after [action], in the error colour, with its own tap; the row's tap stays [action]'s. */
    secondAction: String? = null,
    onSecondAction: () -> Unit = {},
) {
    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 5,
    )
    Row(modifier = Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(
            text = action,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = actionColor,
        )
        if (secondAction != null) {
            Text(
                text = secondAction,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable(role = Role.Button, onClick = onSecondAction),
            )
        }
    }
}

/** The Automix performance picker, opened on its row, with its warning kept whole at the head. */
@Composable
internal fun ColumnScope.AutomixPerformanceMenu(close: () -> Unit) {
    val selected by AppSettings.automixPerformanceMode.collectAsStateWithLifecycle()
    SettingsChoiceMenu(
        title = stringResource(R.string.automix_performance),
        subtitle = stringResource(R.string.automix_performance_warning),
        choices = AutomixPerformanceMode.entries.map { mode ->
            SettingsChoice(
                label = mode.localizedLabel(),
                detail = stringResource(
                    when (mode) {
                        AutomixPerformanceMode.EFFICIENT -> R.string.automix_mode_efficient_subtitle
                        AutomixPerformanceMode.BALANCED -> R.string.automix_mode_balanced_subtitle
                        AutomixPerformanceMode.PERFORMANCE -> R.string.automix_mode_performance_subtitle
                    },
                ),
                selected = mode == selected,
            ) { AppSettings.setAutomixPerformanceMode(mode) }
        },
        close = close,
    )
}

/**
 * Whether part of the Automix model is still on disk, for the row's Delete.
 * Read again when the Delete dialog closes as well as when the state moves: a
 * delete from Missing publishes Missing again, which the state alone never
 * reports as a change.
 */
@Composable
internal fun rememberModelOnDisk(
    state: AutomixModels.State,
    deleteDialogOpen: Boolean,
    onDisk: () -> Boolean = AutomixModels::anyOnDisk,
): Boolean = remember(state, deleteDialogOpen) { onDisk() }

/**
 * Whole megabytes the Automix model files in [dir] take now,
 * finished models and `.part` downloads alike, as Delete would free them.
 */
internal fun automixModelMbOnDisk(dir: java.io.File): Int {
    val bytes = listOf(AutomixModels.BEAT, AutomixModels.VOCALS).sumOf { model ->
        java.io.File(dir, model.fileName).length() + java.io.File(dir, "${model.fileName}.part").length()
    }
    // Whole megabytes as the row's own size line shows them, but never 0 for something left.
    return if (bytes == 0L) 0 else maxOf(1, (bytes / 1_000_000).toInt())
}
