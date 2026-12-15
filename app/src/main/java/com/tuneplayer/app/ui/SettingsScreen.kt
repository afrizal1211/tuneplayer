package com.tuneplayer.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.tuneplayer.app.R
import com.tuneplayer.app.data.backup.BackupManager
import com.tuneplayer.app.data.model.YouTubeAudioQuality
import com.tuneplayer.app.data.prefs.AppTheme
import com.tuneplayer.app.log.LogCatcher

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    theme: AppTheme,
    equalizerEnabled: Boolean,
    bassBoostLevel: Int,
    virtualizerLevel: Int,
    skipSilence: Boolean,
    crossfadeEnabled: Boolean,
    crossfadeDurationSeconds: Float,
    automixEnabled: Boolean,
    keepScreenOn: Boolean,
    hapticsEnabled: Boolean,
    dynamicColor: Boolean,
    pureBlack: Boolean,
    accent: String?,
    onAccentChange: (String?) -> Unit,
    eqBands: List<Int>,
    eqBandFreqs: List<Int>,
    eqBandRange: IntRange?,
    eqPreset: Int,
    youtubeSignedIn: Boolean,
    credentialsDegraded: Boolean,
    youtubeAudioQuality: YouTubeAudioQuality,
    onThemeChange: (AppTheme) -> Unit,
    onEqualizerChange: (Boolean, Int, Int) -> Unit,
    onSkipSilenceChange: (Boolean) -> Unit,
    onCrossfadeChange: (Boolean, Float) -> Unit,
    onAutomixChange: (Boolean) -> Unit,
    onKeepScreenOnChange: (Boolean) -> Unit,
    onHapticsChange: (Boolean) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onPureBlackChange: (Boolean) -> Unit,
    onEqBandChange: (Int, Int) -> Unit,
    onEqPresetChange: (Int) -> Unit,
    onYouTubeLogin: (String) -> Unit,
    onYouTubeLogout: () -> Unit,
    onYouTubeAudioQualityChange: (YouTubeAudioQuality) -> Unit,
    onReloadFromStores: () -> Unit,
    discordRpcEnabled: Boolean,
    discordTokenSaved: Boolean,
    discordConnected: Boolean,
    discordShowWhenPaused: Boolean,
    onDiscordRpcChange: (Boolean) -> Unit,
    onDiscordShowWhenPausedChange: (Boolean) -> Unit,
    onDiscordTokenSave: (String) -> Unit,
    onDiscordTokenRemove: () -> Unit,
    discordApplicationId: String?,
    onDiscordApplicationIdSave: (String) -> Unit,
    onDiscordApplicationIdRemove: () -> Unit,
) {
    var showLogs by remember { mutableStateOf(false) }
    var showYouTubeLogin by remember { mutableStateOf(false) }
    var showDiscordToken by remember { mutableStateOf(false) }
    var discordTokenInput by remember { mutableStateOf("") }
    var showDiscordAppId by remember { mutableStateOf(false) }
    var discordAppIdInput by remember { mutableStateOf("") }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                BackupManager.export(context, uri)
                    .onSuccess { count ->
                        backupStatus = resources.getQuantityString(
                            R.plurals.backup_exported,
                            count,
                            count,
                        )
                    }
                    .onFailure { error ->
                        backupStatus = resources.getString(
                            R.string.backup_failed,
                            error.message ?: error.javaClass.simpleName,
                        )
                    }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                BackupManager.restore(context, uri)
                    .onSuccess { count ->
                        onReloadFromStores()
                        backupStatus = resources.getQuantityString(
                            R.plurals.backup_imported,
                            count,
                            count,
                        )
                    }
                    .onFailure { error ->
                        backupStatus = resources.getString(
                            R.string.backup_failed,
                            error.message ?: error.javaClass.simpleName,
                        )
                    }
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        SettingsSectionTitle(stringResource(R.string.settings_appearance))
        AppTheme.entries.forEach { option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onThemeChange(option) }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(option.label(), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.weight(1f))
                if (theme == option) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = stringResource(R.string.state_selected),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        SettingsToggleRow(
            label = stringResource(R.string.settings_dynamic_color),
            checked = dynamicColor,
            onCheckedChange = onDynamicColorChange,
        )
        SettingsToggleRow(
            label = stringResource(R.string.settings_pure_black),
            checked = pureBlack,
            onCheckedChange = onPureBlackChange,
        )
        SettingsSectionTitle(stringResource(R.string.settings_accent))
        val accents = listOf(
            null to stringResource(R.string.settings_accent_default),
            "#6750A4" to "Purple",
            "#1E88E5" to "Blue",
            "#E53935" to "Red",
            "#43A047" to "Green",
            "#FB8C00" to "Orange",
            "#8E24AA" to "Violet",
            "#00897B" to "Teal",
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            accents.forEach { (hex, name) ->
                val selected = accent == hex
                Row(
                    modifier = Modifier
                        .border(
                            width = if (selected) 2.dp else 0.dp,
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(20.dp),
                        )
                        .clickable { onAccentChange(hex) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hex != null) {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(android.graphics.Color.parseColor(hex))),
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(name, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        SettingsSectionTitle(stringResource(R.string.settings_youtube_account))
        if (credentialsDegraded) {
            Text(
                text = stringResource(R.string.settings_credentials_degraded),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(8.dp))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        if (youtubeSignedIn) {
                            R.string.settings_youtube_connected
                        } else {
                            R.string.settings_youtube_not_connected
                        },
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.settings_youtube_account_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = {
                    if (youtubeSignedIn) onYouTubeLogout() else showYouTubeLogin = true
                },
            ) {
                Text(
                    stringResource(
                        if (youtubeSignedIn) R.string.action_sign_out else R.string.action_sign_in,
                    ),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.settings_audio_quality),
            style = MaterialTheme.typography.bodyLarge,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            YouTubeAudioQuality.entries.forEach { option ->
                FilterChip(
                    selected = youtubeAudioQuality == option,
                    onClick = { onYouTubeAudioQualityChange(option) },
                    label = { Text(stringResource(option.labelRes())) },
                )
            }
        }
        Text(
            text = stringResource(R.string.settings_audio_quality_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(24.dp))
        SettingsSectionTitle(stringResource(R.string.settings_discord))
        SettingsToggleRow(
            label = stringResource(R.string.settings_discord_enabled),
            checked = discordRpcEnabled,
            onCheckedChange = { checked ->
                if (checked && !discordTokenSaved) {
                    showDiscordToken = true
                } else {
                    onDiscordRpcChange(checked)
                }
            },
        )
        Text(
            text = stringResource(R.string.settings_discord_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    when {
                        !discordRpcEnabled -> R.string.settings_discord_status_disabled
                        discordConnected -> R.string.settings_discord_status_connected
                        discordTokenSaved -> R.string.settings_discord_status_connecting
                        else -> R.string.settings_discord_status_no_token
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (discordConnected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { showDiscordToken = true }) {
                Text(
                    stringResource(
                        if (discordTokenSaved) {
                            R.string.settings_discord_update_token
                        } else {
                            R.string.settings_discord_set_token
                        },
                    ),
                )
            }
            if (discordTokenSaved) {
                TextButton(onClick = onDiscordTokenRemove) {
                    Text(stringResource(R.string.settings_discord_remove_token))
                }
            }
        }
        if (discordRpcEnabled) {
            SettingsToggleRow(
                label = stringResource(R.string.settings_discord_show_when_paused),
                checked = discordShowWhenPaused,
                onCheckedChange = onDiscordShowWhenPausedChange,
            )
            Text(
                text = stringResource(R.string.settings_discord_show_when_paused_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_discord_artwork),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                if (discordApplicationId.isNullOrBlank()) {
                    TextButton(onClick = { showDiscordAppId = true }) {
                        Text(stringResource(R.string.settings_discord_set_application_id))
                    }
                } else {
                    Text(
                        text = discordApplicationId.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    TextButton(onClick = { showDiscordAppId = true }) {
                        Text(stringResource(R.string.settings_discord_update_application_id))
                    }
                    TextButton(onClick = onDiscordApplicationIdRemove) {
                        Text(stringResource(R.string.settings_discord_remove_application_id))
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_discord_artwork_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.settings_discord_token_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )

        Spacer(Modifier.height(24.dp))
        SettingsSectionTitle(stringResource(R.string.settings_playback))
        SettingsToggleRow(
            label = stringResource(R.string.settings_keep_screen_on),
            checked = keepScreenOn,
            onCheckedChange = onKeepScreenOnChange,
        )
        SettingsToggleRow(
            label = stringResource(R.string.settings_haptics),
            checked = hapticsEnabled,
            onCheckedChange = onHapticsChange,
        )
        SettingsToggleRow(
            label = stringResource(R.string.settings_crossfade),
            checked = crossfadeEnabled,
            onCheckedChange = { onCrossfadeChange(it, crossfadeDurationSeconds) },
        )
        Text(
            text = stringResource(R.string.settings_crossfade_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (crossfadeEnabled) {
            EffectSlider(
                label = stringResource(R.string.settings_crossfade_duration),
                value = crossfadeDurationSeconds.toInt(),
                enabled = true,
                valueRange = 1f..12f,
                valueLabel = "${crossfadeDurationSeconds.toInt()} s",
                onValueChange = { onCrossfadeChange(true, it.toFloat()) },
            )
            SettingsToggleRow(
                label = stringResource(R.string.settings_automix),
                checked = automixEnabled,
                onCheckedChange = onAutomixChange,
            )
            Text(
                text = stringResource(R.string.settings_automix_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(24.dp))
        SettingsSectionTitle(stringResource(R.string.settings_backup))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = { exportLauncher.launch(backupFileName(context)) }) {
                Text(stringResource(R.string.backup_export))
            }
            TextButton(onClick = { importLauncher.launch(arrayOf("application/json")) }) {
                Text(stringResource(R.string.backup_import))
            }
        }
        backupStatus?.let { status ->
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(24.dp))
        SettingsSectionTitle(stringResource(R.string.settings_diagnostics))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showLogs = true }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.logs_view), style = MaterialTheme.typography.bodyLarge)
        }
        Text(
            text = stringResource(R.string.logs_crash_installed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(24.dp))
        SettingsSectionTitle(stringResource(R.string.settings_audio_effects))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.settings_enable_effects),
                style = MaterialTheme.typography.bodyLarge,
            )
            Switch(
                checked = equalizerEnabled,
                onCheckedChange = { onEqualizerChange(it, bassBoostLevel, virtualizerLevel) },
            )
        }
        EffectSlider(
            label = stringResource(R.string.settings_bass_boost),
            value = bassBoostLevel,
            enabled = equalizerEnabled,
            onValueChange = { onEqualizerChange(equalizerEnabled, it, virtualizerLevel) },
        )
        EffectSlider(
            label = stringResource(R.string.settings_virtualizer),
            value = virtualizerLevel,
            enabled = equalizerEnabled,
            onValueChange = { onEqualizerChange(equalizerEnabled, bassBoostLevel, it) },
        )
        Text(
            text = stringResource(R.string.settings_effects_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(8.dp))
        SettingsToggleRow(
            label = stringResource(R.string.settings_skip_silence),
            checked = skipSilence,
            onCheckedChange = onSkipSilenceChange,
        )
        Text(
            text = stringResource(R.string.settings_skip_silence_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (equalizerEnabled && eqBandFreqs.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            SettingsSectionTitle(stringResource(R.string.settings_equalizer))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EQ_PRESET_LABELS.forEachIndexed { index, labelRes ->
                    FilterChip(
                        selected = eqPreset == index,
                        onClick = { onEqPresetChange(index) },
                        label = { Text(stringResource(labelRes)) },
                    )
                }
            }
            val min = eqBandRange?.first ?: -1500
            val max = eqBandRange?.last ?: 1500
            // A degenerate range makes Slider throw; skip the sliders instead.
            val rangeUsable = min < max
            if (rangeUsable) {
                eqBandFreqs.forEachIndexed { index, freq ->
                    val level = eqBands.getOrNull(index) ?: 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatBandFreq(freq),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.width(56.dp),
                        )
                        Slider(
                            value = level.toFloat(),
                            valueRange = min.toFloat()..max.toFloat(),
                            onValueChange = { onEqBandChange(index, it.toInt()) },
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "%d dB".format(level / 100),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.width(48.dp),
                        )
                    }
                }
            }
        }
    }

    if (showYouTubeLogin) {
        YouTubeLoginDialog(
            onDismiss = { showYouTubeLogin = false },
            onAuthenticated = { cookie ->
                onYouTubeLogin(cookie)
                showYouTubeLogin = false
            },
        )
    }

    if (showDiscordToken) {
        AlertDialog(
            onDismissRequest = {
                showDiscordToken = false
                discordTokenInput = ""
            },
            title = { Text(stringResource(R.string.discord_token_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.discord_token_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = discordTokenInput,
                        onValueChange = { discordTokenInput = it },
                        label = { Text(stringResource(R.string.discord_token_hint)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = discordTokenInput.isNotBlank(),
                    onClick = {
                        val token = discordTokenInput
                        discordTokenInput = ""
                        showDiscordToken = false
                        onDiscordTokenSave(token)
                    },
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDiscordToken = false
                        discordTokenInput = ""
                    },
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showDiscordAppId) {
        AlertDialog(
            onDismissRequest = {
                showDiscordAppId = false
                discordAppIdInput = ""
            },
            title = { Text(stringResource(R.string.discord_application_id_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.discord_application_id_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = discordAppIdInput,
                        onValueChange = { input ->
                            // Only digits are meaningful, so drop everything else
                            // at the source rather than failing on save.
                            discordAppIdInput = input.filter { it.isDigit() }
                        },
                        label = { Text(stringResource(R.string.discord_application_id_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = discordAppIdInput.isNotBlank(),
                    onClick = {
                        val appId = discordAppIdInput
                        discordAppIdInput = ""
                        showDiscordAppId = false
                        onDiscordApplicationIdSave(appId)
                    },
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDiscordAppId = false
                        discordAppIdInput = ""
                    },
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showLogs) {
        LogViewerDialog(
            onDismiss = { showLogs = false },
            onShare = { text ->
                val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, text)
                }
                context.startActivity(
                    android.content.Intent.createChooser(
                        intent,
                        resources.getString(R.string.logs_share),
                    ),
                )
            },
        )
    }
}

@Composable
private fun LogViewerDialog(
    onDismiss: () -> Unit,
    onShare: (String) -> Unit,
) {
    val entries = LogCatcher.snapshot()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.logs_title)) },
        text = {
            if (entries.isEmpty()) {
                Text(stringResource(R.string.logs_empty))
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    entries.asReversed().forEach { entry ->
                        Text(
                            text = entry.render(),
                            style = MaterialTheme.typography.bodySmall,
                            color = when (entry.level) {
                                com.tuneplayer.app.log.LogLevel.E -> MaterialTheme.colorScheme.error
                                com.tuneplayer.app.log.LogLevel.W -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onShare(LogCatcher.export()) },
                enabled = entries.isNotEmpty(),
            ) { Text(stringResource(R.string.logs_share)) }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = { LogCatcher.clear() },
                    enabled = entries.isNotEmpty(),
                ) { Text(stringResource(R.string.logs_clear)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.logs_close)) }
            }
        },
    )
}

private fun backupFileName(context: android.content.Context): String =
    context.getString(R.string.backup_export_title)

private val EQ_PRESET_LABELS = listOf(
    R.string.eq_preset_flat,
    R.string.eq_preset_bass,
    R.string.eq_preset_vocal,
    R.string.eq_preset_rock,
)

private fun formatBandFreq(freqHz: Int): String =
    if (freqHz >= 1000) "%.1fk".format(freqHz / 1000f) else "$freqHz Hz"

@Composable
private fun SettingsToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun EffectSlider(
    label: String,
    value: Int,
    enabled: Boolean,
    onValueChange: (Int) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..100f,
    valueLabel: String = "$value%",
) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueLabel, style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = valueRange,
            enabled = enabled,
        )
    }
}

private fun YouTubeAudioQuality.labelRes(): Int = when (this) {
    YouTubeAudioQuality.Auto -> R.string.audio_quality_auto
    YouTubeAudioQuality.High -> R.string.audio_quality_high
    YouTubeAudioQuality.DataSaver -> R.string.audio_quality_data_saver
    YouTubeAudioQuality.Mp4 -> R.string.audio_quality_mp4
}

private fun AppTheme.label(): String = when (this) {
    AppTheme.System -> "Follow system"
    AppTheme.Light -> "Light"
    AppTheme.Dark -> "Dark"
}
