// SPDX-FileCopyrightText: Copyright 2026 CapyPS5 Project
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.screens

import android.net.Uri
import android.provider.DocumentsContract
import android.view.InputDevice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hcode91.duskfern.AUTO_LANGUAGE
import com.hcode91.duskfern.CoreOption
import com.hcode91.duskfern.Trophies
import com.hcode91.duskfern.TrophyGame
import com.hcode91.duskfern.TrophyNames
import com.hcode91.duskfern.deviceConsoleLanguage
import com.hcode91.duskfern.GameSaves
import com.hcode91.duskfern.R
import com.hcode91.duskfern.Settings
import com.hcode91.duskfern.model.GameItem
import com.hcode91.duskfern.ui.MenuSounds
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.components.FernSky
import com.hcode91.duskfern.ui.rememberImage
import com.hcode91.duskfern.ui.theme.Dusk
import androidx.compose.ui.res.stringResource

private const val GridColumns = 7

private enum class HomePage { Home, Library, Trophies }

private fun hasGamepad(): Boolean = InputDevice.getDeviceIds().any { id ->
    val device = InputDevice.getDevice(id) ?: return@any false
    !device.isVirtual && (device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
}

/** The launcher: the home screen, the whole library, and the trophies of the games played. */
@Composable
fun HomeScreen(
    games: List<GameItem>,
    libraryPath: String,
    settings: Settings,
    versionText: String,
    onGameSelected: (GameItem) -> Unit,
    onAddGameFile: (String) -> Unit,
    onRefresh: () -> Unit,
    onLibraryPicked: (String) -> Unit,
    onClearShaderCache: (titleId: String?) -> String,
    onSaveLog: () -> String?,
    overlayActive: Boolean = false,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var page by remember { mutableStateOf(HomePage.Home) }
    var showSettings by remember { mutableStateOf(false) }
    var optionsFor by remember { mutableStateOf<GameItem?>(null) }
    var modsFor by remember { mutableStateOf<GameItem?>(null) }
    val gamepad by produceState(initialValue = hasGamepad()) {
        while (true) {
            value = hasGamepad()
            delay(2_000)
        }
    }

    // What has been played, read again on coming back from a game.
    var resumed by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        resumed++
        onPauseOrDispose { }
    }
    var trophiesChanged by remember { mutableIntStateOf(0) }
    val playedGames by produceState<List<TrophyGame>?>(null, resumed, settings.coreOptionsVersion, trophiesChanged) {
        val language = settings.coreOption(CoreOption.Language)
            .let { if (it == AUTO_LANGUAGE) deviceConsoleLanguage() else it }.toInt()
        value = withContext(Dispatchers.IO) { Trophies(context.filesDir, TrophyNames.of(context)).games(language) }
    }
    var trophySelected by remember { mutableIntStateOf(0) }
    var trophiesOf by remember { mutableStateOf<String?>(null) }
    val openTrophies = playedGames?.firstOrNull { it.titleId == trophiesOf }
    var addingNames by remember { mutableStateOf(false) }
    var editingPlatinum by remember { mutableStateOf(false) }

    // The home row starts with the games played last; the library is by name.
    val recent = remember(games.toList(), playedGames) {
        val lastPlayed = playedGames.orEmpty().associate { it.titleId to it.lastPlayed }
        games.sortedByDescending { lastPlayed[it.titleId] ?: 0L }
    }
    // Followed by path, so the same game stays selected when the order changes.
    var selectedPath by remember { mutableStateOf<String?>(null) }
    val selected = recent.indexOfFirst { it.elfPath == selectedPath }.coerceAtLeast(0)
    val current = recent.getOrNull(selected)
    var focus by remember { mutableStateOf<HomeFocus>(HomeFocus.Games) }
    // Keyboards and remotes move the focus too, without counting as a gamepad.
    var keysUsed by remember { mutableStateOf(false) }
    var librarySelected by remember { mutableIntStateOf(0) }

    fun select(index: Int) {
        recent.getOrNull(index)?.let { selectedPath = it.elfPath }
    }

    fun play(game: GameItem) {
        selectedPath = game.elfPath
        page = HomePage.Home
        onGameSelected(game)
    }

    fun showTrophies(game: GameItem) {
        // A game not started yet has no trophies to list; the tab says how they get there.
        if (playedGames.orEmpty().any { it.titleId == game.titleId }) trophiesOf = game.titleId
        else page = HomePage.Trophies
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { onAddGameFile(it.toString()) }
    }
    var driverMessage by remember { mutableStateOf<String?>(null) }
    val driverScope = androidx.compose.runtime.rememberCoroutineScope()
    val driverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            val picked = it
            driverScope.launch {
                // Unzipping a driver package is pure IO; keep it off the main thread.
                withContext(Dispatchers.IO) { com.hcode91.duskfern.GpuDrivers.import(context, picked) }.fold(
                    onSuccess = { driver ->
                        settings.updateGpuDriver(driver.id)
                        context.getString(R.string.gpu_driver_installed, driver.label)
                    },
                    onFailure = { error -> context.getString(R.string.gpu_driver_import_failed, error.message.orEmpty()) },
                )
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let(::treeUriToPath)?.let {
            onLibraryPicked(it)
        }
    }

    fun open(shortcut: Shortcut) {
        when (shortcut) {
            Shortcut.Library -> page = HomePage.Library
            Shortcut.Trophies -> page = HomePage.Trophies
            Shortcut.Add -> filePicker.launch(arrayOf("*/*"))
            Shortcut.Settings -> showSettings = true
        }
    }

    OnNavKey(enabled = !showSettings && optionsFor == null && modsFor == null && openTrophies == null && !overlayActive) { key ->
        keysUsed = true
        if (key == NavKey.Menu) {
            showSettings = true
            return@OnNavKey
        }
        when (page) {
            HomePage.Home -> when (val at = focus) {
                is HomeFocus.Top -> when (key) {
                    NavKey.Left -> focus = HomeFocus.Top((at.index - 1).coerceAtLeast(0))
                    NavKey.Right -> focus = HomeFocus.Top((at.index + 1).coerceAtMost(Shortcut.entries.size - 1))
                    NavKey.Down, NavKey.Back -> focus = HomeFocus.Games
                    NavKey.Confirm -> open(Shortcut.entries[at.index])
                    else -> Unit
                }
                HomeFocus.Games -> when (key) {
                    NavKey.Left -> select(selected - 1)
                    NavKey.Right -> if (selected == recent.size - 1) page = HomePage.Library else select(selected + 1)
                    NavKey.Up -> focus = HomeFocus.Top(0)
                    NavKey.Down -> if (current != null) focus = HomeFocus.Action(0)
                    NavKey.Confirm -> current?.let(::play)
                    NavKey.Secondary -> optionsFor = current
                    else -> Unit
                }
                is HomeFocus.Action -> when (key) {
                    NavKey.Left -> focus = HomeFocus.Action(0)
                    NavKey.Right -> focus = HomeFocus.Action(1)
                    NavKey.Up, NavKey.Back -> focus = HomeFocus.Games
                    NavKey.Confirm -> if (at.index == 0) optionsFor = current else current?.let(::showTrophies)
                    NavKey.Secondary -> optionsFor = current
                    else -> Unit
                }
            }
            HomePage.Library -> {
                val last = (games.size - 1).coerceAtLeast(0)
                when (key) {
                    NavKey.Left -> librarySelected = (librarySelected - 1).coerceAtLeast(0)
                    NavKey.Right -> librarySelected = (librarySelected + 1).coerceAtMost(last)
                    NavKey.Up -> librarySelected = (librarySelected - GridColumns).coerceAtLeast(0)
                    NavKey.Down -> librarySelected = (librarySelected + GridColumns).coerceAtMost(last)
                    NavKey.Confirm -> games.getOrNull(librarySelected)?.let(::play)
                    NavKey.Secondary -> optionsFor = games.getOrNull(librarySelected)
                    NavKey.Back -> page = HomePage.Home
                    else -> Unit
                }
            }
            HomePage.Trophies -> {
                val last = (playedGames.orEmpty().size - 1).coerceAtLeast(0)
                when (key) {
                    NavKey.Up -> trophySelected = (trophySelected - 1).coerceAtLeast(0)
                    NavKey.Down -> trophySelected = (trophySelected + 1).coerceAtMost(last)
                    NavKey.Confirm -> trophiesOf = playedGames?.getOrNull(trophySelected)?.titleId
                    NavKey.Back -> page = HomePage.Home
                    else -> Unit
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Dusk.Background)) {
        val art by rememberImage(current?.backgroundPath.takeIf { page == HomePage.Home }, 1280)
        FernSky(art, step = if (page == HomePage.Home) selected else -1)
        when (page) {
            HomePage.Home -> HomeView(
                games = recent,
                selected = selected,
                played = playedGames?.firstOrNull { it.titleId == current?.titleId },
                focus = focus.takeIf { gamepad || keysUsed },
                gamepad = gamepad,
                onSelect = { MenuSounds.play(MenuSounds.Sound.Move); select(it) },
                onPlay = { MenuSounds.play(MenuSounds.Sound.Confirm); current?.let(::play) },
                onOptions = { optionsFor = recent.getOrNull(recent.indexOfFirst { it.elfPath == selectedPath }.coerceAtLeast(0)) },
                onTrophies = { current?.let(::showTrophies) },
                onShortcut = { MenuSounds.play(MenuSounds.Sound.Confirm); open(it) },
                empty = {
                    EmptyLibrary(libraryPath, onAddFolder = { folderPicker.launch(null) }, onBrowse = { filePicker.launch(arrayOf("*/*")) })
                },
            )
            HomePage.Library -> Page(
                stringResource(R.string.tab_library), onBack = { page = HomePage.Home },
                hints = if (!gamepad) emptyList() else listOf(
                    "Ⓐ" to stringResource(R.string.start), "Ⓨ" to stringResource(R.string.game_options), "Ⓑ" to stringResource(R.string.hint_back),
                ),
                action = { PillButton(stringResource(R.string.refresh), Icons.Filled.Refresh, primary = false, onClick = onRefresh) },
            ) {
                if (games.isEmpty()) {
                    EmptyLibrary(libraryPath, onAddFolder = { folderPicker.launch(null) }, onBrowse = { filePicker.launch(arrayOf("*/*")) })
                } else {
                    LibraryGrid(
                        games, librarySelected, GridColumns, showFocus = gamepad || keysUsed,
                        onPlay = { play(games[it]) }, onOptions = { optionsFor = games[it] }, modifier = Modifier.weight(1f),
                    )
                }
            }
            HomePage.Trophies -> Page(
                stringResource(R.string.tab_trophies), onBack = { page = HomePage.Home },
                hints = if (!gamepad) emptyList() else listOf(
                    "Ⓐ" to stringResource(R.string.trophies_show), "Ⓑ" to stringResource(R.string.hint_back),
                ),
            ) {
                TrophyGameList(
                    playedGames, if (gamepad || keysUsed) trophySelected else -1,
                    onOpen = { trophySelected = it; trophiesOf = playedGames?.getOrNull(it)?.titleId },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        optionsFor?.let { game ->
            GameOptionsPanel(
                game = game,
                settings = settings,
                onPlay = { optionsFor = null; onGameSelected(game) },
                onClearShaderCache = { onClearShaderCache(game.titleId) },
                onImageMods = { optionsFor = null; modsFor = game },
                onClose = { optionsFor = null },
            )
        }

        modsFor?.let { game ->
            ImageModsScreen(
                game,
                exportFolder = java.io.File(settings.libraryPaths.first(), "pictures/${game.titleId}"),
                onClose = { modsFor = null; optionsFor = game },
            )
        }

        openTrophies?.let { game ->
            val hasKey = remember(game) { Trophies(context.filesDir).hasKey }
            TrophyListScreen(
                game, hasKey, onAddNames = { addingNames = true }, onPlatinum = { editingPlatinum = true },
                onClose = { trophiesOf = null }, active = !addingNames && !editingPlatinum,
            )
            val platinumSet = game.platinumSet
            if (editingPlatinum && platinumSet != null) {
                PlatinumScreen(
                    game, platinumSet,
                    onSaved = { editingPlatinum = false; trophiesChanged++ },
                    onClose = { editingPlatinum = false },
                )
            }
            // One set at a time; the ones without names come first.
            val set = game.sets.filter { it.needsList }.maxByOrNull { it.unnamed }
            if (addingNames && set != null) {
                TrophyNamesScreen(
                    game, set, java.io.File(settings.libraryPath),
                    onSaved = { addingNames = false; trophiesChanged++ },
                    onClose = { addingNames = false },
                )
            }
        }

        AnimatedVisibility(visible = showSettings, enter = fadeIn(), exit = fadeOut()) {
            SettingsScreen(
                settings = settings,
                versionText = versionText,
                onAddFolder = { folderPicker.launch(null) },
                onImportDriver = { driverPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                driverMessage = driverMessage,
                onClearShaderCache = { onClearShaderCache(null) },
                onSaveLog = onSaveLog,
                onClose = { showSettings = false },
            )
        }
    }
}

/**
 * The core opens games by file path (the app holds all-files access), so a folder picked through
 * the system picker is turned back into its path: "primary:Games" is internal storage, any other
 * volume id ("1234-ABCD:Games") is an SD card or USB drive under /storage.
 */
private fun treeUriToPath(uri: Uri): String? {
    val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
    return com.hcode91.duskfern.StoragePaths.documentIdToPath(docId)
}

/** A page over the home screen's sky, with a way back for touch. */
@Composable
private fun Page(
    title: String,
    onBack: () -> Unit,
    hints: List<Pair<String, String>>,
    action: @Composable () -> Unit = {},
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Color(0xB0171027)).padding(horizontal = 34.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).offset(x = (-14).dp)) { ScreenHeader(title, onBack) }
            action()
        }
        content()
        if (hints.isNotEmpty()) HintBar(hints, Modifier.padding(top = 10.dp))
    }
}

private enum class SaveAction { StartFresh, Restore }

/** Per-game overrides of the core options, plus game actions. */
@Composable
private fun GameOptionsPanel(
    game: GameItem,
    settings: Settings,
    onPlay: () -> Unit,
    onClearShaderCache: () -> String,
    onImageMods: () -> Unit,
    onClose: () -> Unit,
) {
    val hasImageMods = remember { com.hcode91.duskfern.mods.ImageMods.mayWork(java.io.File(game.directoryPath)) }
    var message by remember { mutableStateOf<String?>(null) }
    var row by remember { mutableIntStateOf(0) }
    // Read so the rows recompose when a value changes.
    val optionsVersion = settings.coreOptionsVersion
    val context = androidx.compose.ui.platform.LocalContext.current
    val saves = remember { GameSaves(context.filesDir, game.titleId, settings.libraryPaths.first()) }
    // What to do once the player has confirmed it.
    var confirming by remember { mutableStateOf<SaveAction?>(null) }
    val stamp = { java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) }
    val trySaves = { action: () -> String ->
        message = runCatching(action).getOrElse { context.getString(R.string.saves_failed, it.message ?: it.javaClass.simpleName) }
    }
    val items = remember(optionsVersion, message) {
        val hasSaves = saves.hasSaves
        val backup = saves.latestBackup
        val bundled = com.hcode91.duskfern.ps4.Ps4Runtime.isBundled(context)
        val drivers = com.hcode91.duskfern.GpuDrivers.list(context)
        // null = follow the global driver, "" = system driver.
        val driverChoices: List<String?> = listOf<String?>(null, "") + drivers.map { it.id }
        val driverOverride = settings.gameGpuDriver(game.titleId)?.takeIf { id -> id in driverChoices }
        val driverName = { id: String -> drivers.firstOrNull { it.id == id }?.label ?: context.getString(R.string.gpu_driver_system) }
        val driverItem = SettingItem(
            context.getString(R.string.gpu_driver),
            context.getString(R.string.gpu_driver_game_desc),
            driverOverride?.let(driverName) ?: context.getString(R.string.global_value, driverName(settings.gpuDriver())),
            onStep = { settings.updateGameGpuDriver(game.titleId, cycle(driverChoices, driverOverride, it)) },
        )
        listOf(driverItem) + CoreOption.entries.map { option ->
            // null = follow the global value.
            val choices: List<Long?> = listOf<Long?>(null) + option.choices.map { it.first }
            val override = settings.gameOption(game.titleId, option)
            SettingItem(
                option.title(context),
                option.description(context),
                override?.let { option.label(context, it) }
                    ?: context.getString(R.string.global_value, option.label(context, settings.coreOption(option))),
                onStep = { settings.updateGameOption(game.titleId, option, cycle(choices, override, it)) },
            )
        } + listOfNotNull(
            if (settings.hasGameOverrides(game.titleId)) {
                SettingItem(
                    context.getString(R.string.reset_to_global), context.getString(R.string.reset_to_global_desc),
                    onConfirm = { settings.resetGameOptions(game.titleId) },
                )
            } else null,
            if (bundled) {
                val choices = listOf(0, 4096, 3584, 3072, 2560, 2048)
                val current = settings.ps4MemoryLimit(game.titleId).takeIf { it in choices } ?: 0
                val label = { mb: Int ->
                    if (mb == 0) context.getString(R.string.ps4_memory_full)
                    else context.getString(R.string.ps4_memory_gb, mb / 1024.0)
                }
                SettingItem(
                    context.getString(R.string.ps4_memory), context.getString(R.string.ps4_memory_desc),
                    label(current),
                    onStep = { settings.updatePs4MemoryLimit(game.titleId, cycle(choices, current, it)) },
                )
            } else null,
            if (bundled) {
                val qualities = listOf("auto", "full", "half", "quarter")
                val quality = settings.ps4TextureQuality(game.titleId).takeIf { it in qualities } ?: "auto"
                val qualityLabel = { q: String ->
                    context.getString(
                        when (q) {
                            "full" -> R.string.ps4_textures_full
                            "half" -> R.string.ps4_textures_half
                            "quarter" -> R.string.ps4_textures_quarter
                            else -> R.string.ps4_textures_auto
                        },
                    )
                }
                SettingItem(
                    context.getString(R.string.ps4_textures), context.getString(R.string.ps4_textures_desc),
                    qualityLabel(quality),
                    onStep = { settings.updatePs4TextureQuality(game.titleId, cycle(qualities, quality, it)) },
                )
            } else null,
            if (bundled) {
                SettingItem(
                    context.getString(R.string.ps4_aot_translate), context.getString(R.string.ps4_aot_translate_desc),
                    onConfirm = {
                        com.hcode91.duskfern.ps4.Ps4GameActivity.launch(
                            context, game.titleId, game.titleName, game.elfPath, translate = true,
                        )
                    },
                )
            } else null,
            if (com.hcode91.duskfern.ps4.Ps4Runtime.hasAotCode(context, game.titleId)) {
                SettingItem(
                    context.getString(R.string.ps4_aot_delete), context.getString(R.string.ps4_aot_delete_desc),
                    danger = true,
                    onConfirm = {
                        com.hcode91.duskfern.ps4.Ps4Runtime.aotDir(context, game.titleId).deleteRecursively()
                        message = context.getString(R.string.ps4_aot_deleted)
                    },
                )
            } else null,
            if (hasImageMods) {
                SettingItem(
                    context.getString(R.string.image_mods), context.getString(R.string.image_mods_desc),
                    onConfirm = onImageMods,
                )
            } else null,
            SettingItem(
                context.getString(R.string.saves_back_up),
                context.getString(if (hasSaves) R.string.saves_back_up_desc else R.string.saves_none),
                onConfirm = if (hasSaves) ({
                    trySaves { context.getString(R.string.saves_backed_up, saves.backUp(stamp()).path) }
                }) else null,
            ),
            if (hasSaves) {
                SettingItem(
                    context.getString(R.string.saves_fresh), context.getString(R.string.saves_fresh_desc),
                    danger = true, onConfirm = { confirming = SaveAction.StartFresh },
                )
            } else null,
            if (backup != null) {
                SettingItem(
                    context.getString(R.string.saves_restore), backup.name,
                    danger = true, onConfirm = { confirming = SaveAction.Restore },
                )
            } else null,
            SettingItem(
                context.getString(R.string.clear_game_shader_cache), context.getString(R.string.clear_shader_cache_desc),
                danger = true,
                onConfirm = { message = onClearShaderCache() },
            ),
            SettingItem(context.getString(R.string.play), null, onConfirm = onPlay),
        ) + listOfNotNull(message?.let { SettingItem(it) })
    }
    if (row >= items.size) row = items.size - 1

    when (confirming) {
        SaveAction.StartFresh -> ConfirmDialog(
            stringResource(R.string.saves_fresh_title, game.titleName),
            stringResource(R.string.saves_fresh_help),
            stringResource(R.string.saves_fresh),
            onConfirm = {
                confirming = null
                trySaves { context.getString(R.string.saves_removed, saves.startFresh(stamp()).path) }
            },
            onClose = { confirming = null },
        )
        SaveAction.Restore -> ConfirmDialog(
            stringResource(R.string.saves_restore_title, game.titleName),
            stringResource(R.string.saves_restore_help),
            stringResource(R.string.saves_restore),
            onConfirm = {
                confirming = null
                trySaves {
                    val backup = saves.latestBackup ?: throw java.io.IOException("no backup")
                    saves.restore(backup, stamp())
                    context.getString(R.string.saves_restored, backup.name)
                }
            },
            onClose = { confirming = null },
        )
        null -> Unit
    }

    OnNavKey(enabled = confirming == null) { key ->
        val item = items.getOrNull(row)
        when (key) {
            NavKey.Up -> row = (row - 1).mod(items.size)
            NavKey.Down -> row = (row + 1).mod(items.size)
            NavKey.Left -> item?.onStep?.invoke(-1)
            NavKey.Right -> item?.onStep?.invoke(1)
            NavKey.Confirm -> item?.onConfirm?.invoke() ?: item?.onStep?.invoke(1)
            NavKey.Back, NavKey.Secondary, NavKey.Menu -> onClose()
            else -> Unit
        }
    }
    Box(Modifier.fillMaxSize().background(Dusk.Scrim).clickable(onClick = onClose), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier
                .width(460.dp)
                .fillMaxHeight()
                .background(Dusk.Surface)
                .clickable(enabled = false) {}
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(game.titleName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.game_options_of, game.titleId),
                style = MaterialTheme.typography.bodySmall,
                color = Dusk.TextSecondary,
            )
            Spacer(Modifier.height(8.dp))
            // Scrolls with touch; with a controller it follows the selected row.
            val listState = rememberLazyListState()
            FollowFocusedRow(listState, row)
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(items) { i, item -> SettingRowView(item, focused = i == row) { row = i } }
            }
            HintBar(
                listOf(
                    "◀ ▶" to stringResource(R.string.hint_change),
                    "Ⓐ" to stringResource(R.string.hint_choose),
                    "Ⓑ" to stringResource(R.string.hint_back),
                ),
            )
        }
    }
}

@Composable
private fun EmptyLibrary(libraryPath: String, onAddFolder: () -> Unit, onBrowse: () -> Unit) {
    Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.library_empty), style = MaterialTheme.typography.displaySmall)
        Text(
            stringResource(R.string.library_empty_desc, libraryPath),
            style = MaterialTheme.typography.bodyMedium,
            color = Dusk.TextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(stringResource(R.string.folder_add), Icons.Filled.Add, primary = true, onClick = onAddFolder)
            PillButton(stringResource(R.string.open_executable), null, primary = false, onClick = onBrowse)
        }
    }
}

@Composable
private fun PillButton(label: String, icon: ImageVector?, primary: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (primary) Dusk.Light else Color(0x33FFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(18.dp), tint = if (primary) Dusk.OnLight else Dusk.TextPrimary) }
        if (icon != null) Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = if (primary) Dusk.OnLight else Dusk.TextPrimary)
    }
}

@Composable
fun HintBar(hints: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    // The circled letters come from a taller font, so the texts line up at the bottom.
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Bottom) {
        hints.forEach { (button, action) ->
            Row {
                Text(button, Modifier.alignByBaseline(), style = MaterialTheme.typography.labelLarge, color = Dusk.TextPrimary)
                Spacer(Modifier.width(6.dp))
                Text(action, Modifier.alignByBaseline(), style = MaterialTheme.typography.labelLarge, color = Dusk.TextPrimary.copy(alpha = 0.85f))
            }
        }
    }
}
