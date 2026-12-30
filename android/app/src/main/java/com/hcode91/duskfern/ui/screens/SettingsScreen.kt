// SPDX-FileCopyrightText: Copyright 2026 CapyPS5 Project
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.hcode91.duskfern.ButtonLayout
import androidx.compose.ui.res.stringResource
import com.hcode91.duskfern.GpuDrivers
import com.hcode91.duskfern.LogFiles
import com.hcode91.duskfern.R
import com.hcode91.duskfern.CoreOption
import com.hcode91.duskfern.Settings
import com.hcode91.duskfern.TouchControlsMode
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.theme.Dusk

/** Title of a full-screen page with a back arrow in front of it. */
@Composable
fun ScreenHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onBack)
            .padding(start = 14.dp, end = 16.dp, top = 4.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.hint_back),
            Modifier.padding(end = 10.dp).size(24.dp), tint = Dusk.TextPrimary,
        )
        Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One setting: a value cycled with left/right or confirm, or an action run on confirm. */
class SettingItem(
    val title: String,
    val subtitle: String? = null,
    val value: String? = null,
    val danger: Boolean = false,
    val onStep: ((Int) -> Unit)? = null,
    val onConfirm: (() -> Unit)? = null,
)

private class SettingsCategory(val title: String, val icon: ImageVector, val items: () -> List<SettingItem>)

private fun openLink(context: android.content.Context, url: Int) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(context.getString(url)))
        )
    }
}

fun <T> cycle(values: List<T>, current: T, delta: Int): T =
    values[(values.indexOf(current).coerceAtLeast(0) + delta).mod(values.size)]

/** Full-screen settings with categories on the left, usable with touch or a controller. */
@Composable
fun SettingsScreen(
    settings: Settings,
    versionText: String,
    onAddFolder: () -> Unit,
    onImportDriver: () -> Unit,
    driverMessage: String?,
    onClearShaderCache: () -> String,
    onSaveLog: () -> String?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    var showDrivers by remember { mutableStateOf(false) }
    var showTrophyKey by remember { mutableStateOf(false) }
    var showClearLogs by remember { mutableStateOf(false) }
    // Looked up again after a message, as saving or clearing logs shows one.
    val logs = remember(message, settings.libraryPaths) { LogFiles(settings.libraryPaths) }
    // Read so the option rows recompose when a value changes.
    val optionsVersion = settings.coreOptionsVersion

    fun coreItem(option: CoreOption): SettingItem {
        val values = option.choices.map { it.first }
        val current = settings.coreOption(option)
        return SettingItem(
            option.title(context), option.description(context), option.label(context, current),
            onStep = { settings.updateCoreOption(option, cycle(values, current, it)) },
        )
    }

    val categories = remember(
        optionsVersion, settings.libraryPaths, message, driverMessage, settings.showStats, settings.menuSounds, showTrophyKey,
        logs,
    ) {
        listOf(
            SettingsCategory(context.getString(R.string.category_graphics), Icons.Outlined.Image) {
                val drivers = GpuDrivers.list(context)
                val ids = listOf("") + drivers.map { it.id }
                val current = settings.gpuDriver().takeIf { id -> id in ids }.orEmpty()
                listOf(
                    SettingItem(
                        context.getString(R.string.gpu_driver),
                        context.getString(R.string.gpu_driver_desc),
                        drivers.firstOrNull { it.id == current }?.label ?: context.getString(R.string.gpu_driver_system),
                        onStep = { settings.updateGpuDriver(cycle(ids, current, it)) },
                    ),
                    SettingItem(
                        context.getString(R.string.driver_download), context.getString(R.string.driver_download_desc),
                        onConfirm = { showDrivers = true },
                    ),
                    SettingItem(
                        context.getString(R.string.gpu_driver_import),
                        context.getString(R.string.gpu_driver_import_desc),
                        onConfirm = onImportDriver,
                    ),
                ) + listOfNotNull(
                    drivers.firstOrNull { it.id == current }?.let { driver ->
                        SettingItem(
                            context.getString(R.string.gpu_driver_delete, driver.label),
                            context.getString(R.string.gpu_driver_delete_desc), danger = true,
                            onConfirm = {
                                GpuDrivers.delete(context, driver.id)
                                settings.updateGpuDriver("")
                            },
                        )
                    },
                    driverMessage?.let { SettingItem(it) },
                )
            },
            SettingsCategory(context.getString(R.string.category_controls), Icons.Outlined.SportsEsports) {
                listOf(
                    SettingItem(
                        context.getString(R.string.touch_controls), context.getString(R.string.touch_controls_desc),
                        settings.touchControls.label(context),
                        onStep = {
                            settings.updateTouchControls(cycle(TouchControlsMode.entries, settings.touchControls, it))
                        },
                    ),
                    SettingItem(
                        context.getString(R.string.touchpad_overlay),
                        context.getString(R.string.touchpad_overlay_desc),
                        settings.touchpadOverlay.label(context),
                        onStep = {
                            settings.updateTouchpadOverlay(cycle(TouchControlsMode.entries, settings.touchpadOverlay, it))
                        },
                    ),
                    SettingItem(
                        context.getString(R.string.button_layout),
                        context.getString(R.string.button_layout_desc),
                        settings.buttonLayout.label(context),
                        onStep = { settings.updateButtonLayout(cycle(ButtonLayout.entries, settings.buttonLayout, it)) },
                    ),
                    SettingItem(
                        context.getString(R.string.controls_opacity), null, "%.0f %%".format(settings.controlsOpacity * 100),
                        onStep = { settings.updateControlsOpacity((settings.controlsOpacity + it * 0.1f).coerceIn(0.1f, 1f)) },
                    ),
                )
            },
            SettingsCategory(context.getString(R.string.category_folders), Icons.Outlined.Folder) {
                settings.libraryPaths.map { path ->
                    SettingItem(
                        path,
                        context.getString(
                            if (settings.libraryPaths.size > 1) R.string.folder_remove else R.string.folder_main,
                        ),
                        onConfirm = if (settings.libraryPaths.size > 1) ({ settings.removeLibraryPath(path) }) else null,
                    )
                } + SettingItem(
                    context.getString(R.string.folder_add), context.getString(R.string.folder_add_desc),
                    onConfirm = onAddFolder,
                )
            },
            SettingsCategory(context.getString(R.string.category_system), Icons.Outlined.Settings) {
                listOf(
                    // The console language every game gets unless it has its own.
                    coreItem(CoreOption.Language),
                    SettingItem(
                        context.getString(R.string.show_stats), context.getString(R.string.show_stats_desc),
                        context.getString(if (settings.showStats) R.string.enabled else R.string.disabled),
                        onStep = { settings.updateShowStats(!settings.showStats) },
                    ),
                    SettingItem(
                        context.getString(R.string.menu_sounds), context.getString(R.string.menu_sounds_desc),
                        context.getString(if (settings.menuSounds) R.string.enabled else R.string.disabled),
                        onStep = { settings.updateMenuSounds(!settings.menuSounds) },
                    ),
                    SettingItem(
                        context.getString(R.string.trophy_key), context.getString(R.string.trophy_key_desc),
                        context.getString(
                            if (com.hcode91.duskfern.Trophies(context.filesDir).hasKey) R.string.trophy_key_set
                            else R.string.trophy_key_not_set,
                        ),
                        onConfirm = { showTrophyKey = true },
                    ),
                    SettingItem(
                        context.getString(R.string.clear_shader_cache), context.getString(R.string.clear_shader_cache_desc),
                        danger = true,
                        onConfirm = { message = onClearShaderCache() },
                    ),
                    SettingItem(
                        context.getString(R.string.save_log), context.getString(R.string.save_log_desc),
                        onConfirm = {
                            message = onSaveLog()?.let { context.getString(R.string.log_saved_in, it) }
                                ?: context.getString(R.string.log_save_failed)
                        },
                    ),
                    SettingItem(
                        context.getString(R.string.clear_logs),
                        if (logs.files.isEmpty()) context.getString(R.string.logs_none)
                        else context.getString(
                            R.string.logs_size, logs.files.size,
                            android.text.format.Formatter.formatShortFileSize(context, logs.bytes),
                        ),
                        danger = true,
                        onConfirm = if (logs.files.isEmpty()) null else ({ showClearLogs = true }),
                    ),
                ) + listOfNotNull(message?.let { SettingItem(it) })
            },
            SettingsCategory(context.getString(R.string.category_about), Icons.Outlined.Info) {
                listOf(
                    SettingItem("Duskfern", versionText),
                    SettingItem(
                        context.getString(R.string.source_code), context.getString(R.string.source_link),
                        onConfirm = { openLink(context, R.string.source_link) },
                    ),
                    SettingItem(
                        context.getString(R.string.license),
                        context.getString(R.string.license_desc),
                    ),
                    SettingItem(
                        context.getString(R.string.device),
                        "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · ${android.os.Build.SOC_MODEL} · " +
                            "Android ${android.os.Build.VERSION.RELEASE}",
                    ),
                )
            },
        )
    }

    var category by remember { mutableIntStateOf(0) }
    var inContent by remember { mutableStateOf(false) }
    var row by remember { mutableIntStateOf(0) }
    val items = categories[category].items()
    if (row >= items.size) row = (items.size - 1).coerceAtLeast(0)

    OnNavKey(enabled = !showDrivers && !showTrophyKey && !showClearLogs) { key ->
        if (!inContent) {
            when (key) {
                NavKey.Up -> { category = (category - 1).mod(categories.size); row = 0 }
                NavKey.Down -> { category = (category + 1).mod(categories.size); row = 0 }
                NavKey.Right, NavKey.Confirm -> inContent = true
                NavKey.Back, NavKey.Menu -> onClose()
                else -> Unit
            }
        } else {
            val item = items.getOrNull(row)
            when (key) {
                NavKey.Up -> row = (row - 1).mod(items.size.coerceAtLeast(1))
                NavKey.Down -> row = (row + 1).mod(items.size.coerceAtLeast(1))
                NavKey.Left -> if (item?.onStep != null) item.onStep.invoke(-1) else inContent = false
                NavKey.Right -> item?.onStep?.invoke(1)
                NavKey.Confirm -> item?.onConfirm?.invoke() ?: item?.onStep?.invoke(1)
                NavKey.Back -> inContent = false
                NavKey.Menu -> onClose()
                else -> Unit
            }
        }
    }

    if (showTrophyKey) TrophyKeyDialog(onClose = { showTrophyKey = false })
    if (showClearLogs) {
        ConfirmDialog(
            stringResource(R.string.clear_logs_title, logs.files.size),
            stringResource(R.string.clear_logs_help),
            stringResource(R.string.delete),
            onConfirm = {
                message = context.getString(R.string.logs_cleared, logs.delete())
                showClearLogs = false
            },
            onClose = { showClearLogs = false },
        )
    }
    if (showDrivers) {
        DriverDownloadScreen(settings, onClose = { showDrivers = false })
        return
    }
    Row(Modifier.fillMaxSize().background(Dusk.Background)) {
        Column(
            Modifier.width(260.dp).fillMaxHeight().background(Dusk.Surface).padding(vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // The system bars are hidden, so touch users need their own way back.
            ScreenHeader(stringResource(R.string.settings), onBack = onClose)
            categories.forEachIndexed { i, entry ->
                val selected = i == category
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (selected) Dusk.SurfaceHigh else Color.Transparent)
                        .clickable { category = i; row = 0; inContent = false }
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(entry.icon, null, Modifier.size(20.dp), tint = if (selected) Dusk.TextPrimary else Dusk.TextSecondary)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (selected) Dusk.TextPrimary else Dusk.TextSecondary,
                    )
                }
            }
        }
        Column(
            Modifier.weight(1f).fillMaxHeight().padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(categories[category].title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            // Scrolls with touch; with a controller it follows the selected row.
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            androidx.compose.runtime.LaunchedEffect(category) { listState.scrollToItem(0) }
            FollowFocusedRow(listState, row, enabled = inContent)
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(items) { i, item ->
                    SettingRowView(item, focused = inContent && i == row) { row = i; inContent = true }
                }
            }
        }
    }
}

/** Scrolls a settings list so the row picked with a controller stays on screen. */
@Composable
fun FollowFocusedRow(state: androidx.compose.foundation.lazy.LazyListState, row: Int, enabled: Boolean = true) {
    androidx.compose.runtime.LaunchedEffect(row, enabled) {
        if (!enabled || row < 0) return@LaunchedEffect
        val visible = state.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: 0
        val last = visible.lastOrNull()?.index ?: 0
        if (visible.isEmpty() || row <= first || row >= last) {
            state.animateScrollToItem((row - 1).coerceAtLeast(0))
        }
    }
}

@Composable
fun SettingRowView(item: SettingItem, focused: Boolean, onFocus: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (focused) Dusk.SurfaceHigh else Dusk.Surface, shape)
            .border(1.dp, if (focused) Dusk.Light else Color.Transparent, shape)
            .clickable {
                onFocus()
                item.onConfirm?.invoke() ?: item.onStep?.invoke(1)
            }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, color = if (item.danger) Dusk.Bad else Dusk.TextPrimary)
            item.subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary)
            }
        }
        item.value?.let {
            Box(Modifier.padding(start = 12.dp)) {
                Text(
                    if (item.onStep != null && focused) "‹  $it  ›" else it,
                    style = MaterialTheme.typography.titleMedium,
                    color = Dusk.Accent,
                )
            }
        }
    }
}

/** Asks before doing something that removes or replaces files. */
@Composable
fun ConfirmDialog(title: String, help: String, action: String, onConfirm: () -> Unit, onClose: () -> Unit) {
    OnNavKey { key ->
        when (key) {
            NavKey.Confirm -> onConfirm()
            NavKey.Back -> onClose()
            else -> Unit
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Dusk.Surface,
        title = { Text(title) },
        text = { Text(help, color = Dusk.TextSecondary) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(action, color = Dusk.Bad) } },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
    )
}
