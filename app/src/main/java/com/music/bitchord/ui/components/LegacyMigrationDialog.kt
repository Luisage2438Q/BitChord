package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.SourceRegistry
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val MIGRATION_DIALOG_WIDTH = 316.dp

private enum class MigrationStep {
    NOTICE,
    SPOTIFY_COOKIE,
    ADDONS,
    UNINSTALL,
}

/**
 * Multi-step migration wizard shown on `com.camellitos.bitguapito` while the
 * obsolete `com.dev.bitchord` install is still present:
 * 1. Warns what v1.16.2 could not export automatically (YTM session, `sp_dc`, Add-Ons).
 * 2. Lets the user paste their Spotify `sp_dc` cookie right away (or skip).
 * 3. Lets the user add one or more Add-Ons with an "Add another" button (or skip).
 * 4. Offers a one-tap uninstall prompt for `com.dev.bitchord`.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun LegacyMigrationDialog(
    migrated: Boolean,
    hazeState: HazeState,
    onUninstallLegacy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val shape = RoundedCornerShape(ALERT_CORNER)
    val scope = rememberCoroutineScope()

    var step by rememberSaveable {
        mutableStateOf(if (migrated) MigrationStep.NOTICE else MigrationStep.UNINSTALL)
    }
    var spdcInput by rememberSaveable { mutableStateOf("") }
    var addonUrlInput by rememberSaveable { mutableStateOf("") }
    var addonStatus by remember { mutableStateOf<String?>(null) }
    var addonBusy by remember { mutableStateOf(false) }
    var addonsAddedCount by rememberSaveable { mutableIntStateOf(0) }

    val addedLabel = stringResource(R.string.legacy_migration_addon_added)
    val duplicateLabel = stringResource(R.string.legacy_migration_addon_duplicate)
    val failedLabel = stringResource(R.string.legacy_migration_addon_failed)

    fun installAddon(clearAfter: Boolean, advanceOnSuccess: Boolean) {
        val url = addonUrlInput.trim()
        if (url.isEmpty()) {
            if (advanceOnSuccess) step = MigrationStep.UNINSTALL
            return
        }
        if (addonBusy) return
        addonBusy = true
        addonStatus = null
        scope.launch {
            val identified = withContext(Dispatchers.IO) {
                runCatching { SourceRegistry.identify(url, null) }
                    .getOrElse { Result.failure(it) }
            }
            val found = identified.getOrNull()
            if (found == null) {
                addonStatus = identified.exceptionOrNull()?.message ?: failedLabel
                addonBusy = false
                return@launch
            }
            if (SourceRegistry.duplicateOf(found.baseUrl) != null) {
                addonStatus = duplicateLabel
                addonBusy = false
                if (clearAfter) addonUrlInput = ""
                if (advanceOnSuccess) step = MigrationStep.UNINSTALL
                return@launch
            }
            val stored = runCatching { SourceRegistry.add(found) }
            addonBusy = false
            if (stored.isSuccess) {
                addonsAddedCount += 1
                addonStatus = "$addedLabel (${found.displayName})"
                if (clearAfter) addonUrlInput = ""
                if (advanceOnSuccess) step = MigrationStep.UNINSTALL
            } else {
                addonStatus = stored.exceptionOrNull()?.message ?: failedLabel
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SCRIM_COLOR)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(MIGRATION_DIALOG_WIDTH)
                .clip(shape)
                .then(
                    if (reduceDynamicBlur) {
                        Modifier.background(MaterialTheme.colorScheme.surface)
                    } else {
                        Modifier.optimizedHazeEffect(
                            state = hazeState,
                            style = HazeMaterials.regular(MaterialTheme.colorScheme.surface),
                        )
                    },
                )
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (step) {
                    MigrationStep.NOTICE -> {
                        Text(
                            text = stringResource(R.string.legacy_migration_done_title),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 17.sp,
                                fontWeight = FontWeight.W700,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.legacy_migration_notice_body),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.5.sp,
                                lineHeight = 19.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    MigrationStep.SPOTIFY_COOKIE -> {
                        Text(
                            text = stringResource(R.string.legacy_migration_cookie_title),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 17.sp,
                                fontWeight = FontWeight.W700,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.legacy_migration_cookie_body),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        OutlinedTextField(
                            value = spdcInput,
                            onValueChange = { spdcInput = it },
                            label = { Text("sp_dc") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    MigrationStep.ADDONS -> {
                        Text(
                            text = stringResource(R.string.legacy_migration_addons_title),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 17.sp,
                                fontWeight = FontWeight.W700,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.legacy_migration_addons_body),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        OutlinedTextField(
                            value = addonUrlInput,
                            onValueChange = { addonUrlInput = it },
                            label = { Text(stringResource(R.string.legacy_migration_addon_url_label)) },
                            placeholder = { Text("https://.../manifest.json") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (addonsAddedCount > 0) {
                            Text(
                                text = stringResource(R.string.legacy_migration_addons_count, addonsAddedCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                textAlign = TextAlign.Center,
                            )
                        }
                        addonStatus?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    MigrationStep.UNINSTALL -> {
                        Text(
                            text = stringResource(R.string.legacy_migration_uninstall_title),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 17.sp,
                                fontWeight = FontWeight.W700,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(
                                if (migrated) R.string.legacy_migration_uninstall_body
                                else R.string.legacy_migration_manual_backup_body,
                            ),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.5.sp,
                                lineHeight = 19.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            when (step) {
                MigrationStep.NOTICE -> {
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_continue_button),
                        emphasised = true,
                        onClick = { step = MigrationStep.SPOTIFY_COOKIE },
                    )
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_skip_button),
                        emphasised = false,
                        onClick = { step = MigrationStep.UNINSTALL },
                    )
                }
                MigrationStep.SPOTIFY_COOKIE -> {
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_save_continue_button),
                        emphasised = true,
                        onClick = {
                            val clean = spdcInput.trim()
                            if (clean.isNotEmpty()) {
                                AppSettings.setSpotifySpdcToken(clean)
                            }
                            step = MigrationStep.ADDONS
                        },
                    )
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_skip_button),
                        emphasised = false,
                        onClick = { step = MigrationStep.ADDONS },
                    )
                }
                MigrationStep.ADDONS -> {
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_add_another_button),
                        emphasised = false,
                        onClick = { installAddon(clearAfter = true, advanceOnSuccess = false) },
                    )
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_continue_button),
                        emphasised = true,
                        onClick = { installAddon(clearAfter = false, advanceOnSuccess = true) },
                    )
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_skip_button),
                        emphasised = false,
                        onClick = { step = MigrationStep.UNINSTALL },
                    )
                }
                MigrationStep.UNINSTALL -> {
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_uninstall_button),
                        emphasised = true,
                        onClick = onUninstallLegacy,
                    )
                    AlertRule()
                    AlertAction(
                        label = stringResource(R.string.legacy_migration_later_button),
                        emphasised = false,
                        onClick = onDismiss,
                    )
                }
            }
        }
    }
}
