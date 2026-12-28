// SPDX-FileCopyrightText: Copyright 2026 CapyPS5 Project
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.screens

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.view.InputDevice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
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
import com.hcode91.duskfern.R
import com.hcode91.duskfern.Settings
import com.hcode91.duskfern.model.GameItem
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.rememberImage
import com.hcode91.duskfern.ui.theme.Dusk
import androidx.compose.ui.res.stringResource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val GridColumns = 6

/** Index of the Trophies tab, after Games and Library. */
private const val TrophyTab = 2

private fun hasGamepad(): Boolean = InputDevice.getDeviceIds().any { id ->
    val device = InputDevice.getDevice(id) ?: return@any false
    !device.isVirtual && (device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
}

/** Launcher home: a row of games, the whole library as a grid, or the trophies of games played. */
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
    var tab by remember { mutableIntStateOf(0) }
    var selected by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var optionsFor by remember { mutableStateOf<GameItem?>(null) }
    // Trophies tab: read again whenever it opens and on coming back from a game.
    var trophySelected by remember { mutableIntStateOf(0) }
    var trophiesOpen by remember { mutableStateOf(false) }
    var trophyRead by remember { mutableIntStateOf(0) }
    val trophyContext = androidx.compose.ui.platform.LocalContext.current
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        trophyRead++
        onPauseOrDispose { }
    }
    val trophyGames by produceState<List<TrophyGame>?>(null, tab, trophyRead) {
        if (tab != TrophyTab) return@produceState
        val language = settings.coreOption(CoreOption.Language)
            .let { if (it == AUTO_LANGUAGE) deviceConsoleLanguage() else it }.toInt()
        value = withContext(Dispatchers.IO) { Trophies(trophyContext.filesDir, TrophyNames.of(trophyContext)).games(language) }
    }
    val openTrophies = trophyGames?.getOrNull(trophySelected)?.takeIf { trophiesOpen }
    val current = games.getOrNull(selected.coerceIn(0, (games.size - 1).coerceAtLeast(0)))

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { onAddGameFile(it.toString()) }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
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
            selected = 0
            onLibraryPicked(it)
        }
    }

    OnNavKey(enabled = !showSettings && optionsFor == null && openTrophies == null && !overlayActive) { key ->
        if (tab == TrophyTab) {
            val last = ((trophyGames?.size ?: 0) - 1).coerceAtLeast(0)
            when (key) {
                NavKey.TabLeft -> tab = 1
                NavKey.Up -> trophySelected = (trophySelected - 1).coerceAtLeast(0)
                NavKey.Down -> trophySelected = (trophySelected + 1).coerceAtMost(last)
                NavKey.Confirm -> trophiesOpen = true
                NavKey.Menu -> showSettings = true
                NavKey.Back -> tab = 0
                else -> Unit
            }
            return@OnNavKey
        }
        val count = games.size
        when (key) {
            NavKey.TabLeft -> tab = 0
            NavKey.TabRight -> tab += 1
            NavKey.Left -> if (count > 0) selected = (selected - 1).coerceAtLeast(0)
            NavKey.Right -> if (count > 0) selected = (selected + 1).coerceAtMost(count - 1)
            NavKey.Up -> if (tab == 1 && count > 0) selected = (selected - GridColumns).coerceAtLeast(0)
            NavKey.Down -> if (tab == 1 && count > 0) selected = (selected + GridColumns).coerceAtMost(count - 1)
            NavKey.Confirm -> current?.let(onGameSelected)
            NavKey.Secondary -> optionsFor = current
            NavKey.Menu -> showSettings = true
            NavKey.Back -> if (tab == 1) tab = 0
        }
    }

    Box(Modifier.fillMaxSize().background(Dusk.Background)) {
        // Key art of the selected game, faded towards the left so text stays readable.
        val art by rememberImage(current?.backgroundPath, 1280)
        Crossfade(targetState = art, label = "background") { bitmap ->
            if (bitmap != null) {
                Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.6f)
            } else {
                Image(
                    painterResource(R.drawable.duskfern_bg), null, Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop, alpha = 0.35f,
                )
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xEE0B0A12), 0.65f to Color(0x220B0A12))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Dusk.Background)))

        Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 18.dp)) {
            TopBar(
                tab = tab,
                onTab = { tab = it },
                onAdd = { filePicker.launch(arrayOf("*/*")) },
                onRefresh = onRefresh,
                onSettings = { showSettings = true },
            )
            Spacer(Modifier.height(18.dp))
            when {
                tab == TrophyTab -> TrophyGameList(
                    trophyGames, trophySelected,
                    onOpen = { trophySelected = it; trophiesOpen = true },
                    modifier = Modifier.weight(1f),
                )
                games.isEmpty() -> {
                    Spacer(Modifier.weight(1f))
                    EmptyLibrary(libraryPath, onAddFolder = { folderPicker.launch(null) }, onBrowse = { filePicker.launch(arrayOf("*/*")) })
                    Spacer(Modifier.weight(1f))
                }
                tab == 0 -> {
                    GameRow(games, selected, onSelect = { i -> if (i == selected) onGameSelected(games[i]) else selected = i })
                    Spacer(Modifier.weight(1f))
                    current?.let {
                        GameDetails(it, onPlay = { onGameSelected(it) }, onOptions = { optionsFor = it })
                    }
                }
                else -> {
                    GameGrid(
                        games, selected,
                        onSelect = { i -> if (i == selected) onGameSelected(games[i]) else selected = i },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            HintBar(
                if (tab == TrophyTab) listOf(
                    "Ⓐ" to stringResource(R.string.trophies_show),
                    "Start" to stringResource(R.string.settings),
                    "L1 / R1" to stringResource(R.string.tabs),
                )
                else if (games.isEmpty()) listOf("Start" to stringResource(R.string.settings))
                else listOf(
                    "Ⓐ" to stringResource(R.string.play),
                    "Ⓨ" to stringResource(R.string.game_options),
                    "Start" to stringResource(R.string.settings),
                    "L1 / R1" to stringResource(R.string.tabs),
                )
            )
        }

        optionsFor?.let { game ->
            GameOptionsPanel(
                game = game,
                settings = settings,
                onPlay = { optionsFor = null; onGameSelected(game) },
                onClearShaderCache = { onClearShaderCache(game.titleId) },
                onClose = { optionsFor = null },
            )
        }

        openTrophies?.let { game ->
            val hasKey = remember(game) { Trophies(trophyContext.filesDir).hasKey }
            TrophyListScreen(game, hasKey, onClose = { trophiesOpen = false })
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

@Composable
private fun TopBar(tab: Int, onTab: (Int) -> Unit, onAdd: () -> Unit, onRefresh: () -> Unit, onSettings: () -> Unit) {
    val time by produceState(initialValue = "") {
        val format = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            value = format.format(Date())
            delay(10_000)
        }
    }
    val gamepad by produceState(initialValue = hasGamepad()) {
        while (true) {
            value = hasGamepad()
            delay(2_000)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Brand first: screenshots and videos of the launcher should say what they show.
        Image(painterResource(R.drawable.duskfern_logo), null, Modifier.size(36.dp))
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = Dusk.TextPrimary)) { append("Dusk") }
                withStyle(SpanStyle(color = Dusk.Accent)) { append("fern") }
            },
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(start = 8.dp, end = 30.dp),
        )
        listOf(stringResource(R.string.tab_games), stringResource(R.string.tab_library), stringResource(R.string.tab_trophies)).forEachIndexed { i, label ->
            Text(
                label,
                style = MaterialTheme.typography.titleLarge,
                color = if (i == tab) Dusk.TextPrimary else Dusk.TextMuted,
                modifier = Modifier.clickable { onTab(i) }.padding(end = 26.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        TopIcon(Icons.Filled.Add, onAdd)
        TopIcon(Icons.Filled.Refresh, onRefresh)
        TopIcon(Icons.Outlined.Settings, onSettings)
        Icon(
            Icons.Outlined.SportsEsports, null, Modifier.padding(horizontal = 10.dp).size(22.dp),
            tint = if (gamepad) Dusk.TextPrimary else Dusk.TextMuted,
        )
        Text(time, style = MaterialTheme.typography.titleMedium, color = Dusk.TextSecondary, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun TopIcon(icon: ImageVector, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = Dusk.TextPrimary)
    }
}

@Composable
private fun GameRow(games: List<GameItem>, selected: Int, onSelect: (Int) -> Unit) {
    val state = rememberLazyListState()
    // The selection moves along the row up to the third slot; only then does the row scroll, so
    // the games before and after the selected one stay in view.
    LaunchedEffect(selected) {
        if (games.isNotEmpty()) state.animateScrollToItem((selected - 2).coerceIn(0, games.size - 1))
    }
    Column {
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
            contentPadding = PaddingValues(end = 480.dp),
            modifier = Modifier.fillMaxWidth().height(132.dp),
        ) {
            itemsIndexed(games, key = { _, g -> g.elfPath }) { index, game ->
                val size by animateDpAsState(if (index == selected) 128.dp else 88.dp, label = "tileSize")
                GameTile(game, index == selected, Modifier.size(size)) { onSelect(index) }
            }
        }
        games.getOrNull(selected)?.let {
            Text(it.titleName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun GameGrid(games: List<GameItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier) {
    val state = rememberLazyGridState()
    LaunchedEffect(selected) { if (games.isNotEmpty()) state.animateScrollToItem(selected.coerceIn(0, games.size - 1)) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(GridColumns),
        state = state,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier,
    ) {
        itemsIndexed(games, key = { _, g -> g.elfPath }) { index, game ->
            Column {
                GameTile(game, index == selected, Modifier.fillMaxWidth().aspectRatio(1f)) { onSelect(index) }
                Text(
                    game.titleName,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (index == selected) Dusk.TextPrimary else Dusk.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun GameTile(game: GameItem, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val icon by rememberImage(game.iconPath, 256)
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Dusk.SurfaceHigh)
            .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Dusk.Outline, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = icon
        if (bitmap != null) {
            Image(bitmap, game.titleName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(8.dp)) {
                Icon(Icons.Outlined.SportsEsports, null, Modifier.size(30.dp), tint = Dusk.TextSecondary)
                Text(
                    game.titleName, style = MaterialTheme.typography.labelSmall, color = Dusk.TextSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun GameDetails(game: GameItem, onPlay: () -> Unit, onOptions: () -> Unit) {
    Column(Modifier.widthIn(max = 560.dp)) {
        Text(game.titleName, style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(
            listOfNotNull(
                game.titleId,
                game.version?.let { "v$it" },
                stringResource(R.string.game_update_installed).takeIf { game.hasUpdate },
            ).joinToString("  ·  "),
            style = MaterialTheme.typography.bodyMedium,
            color = Dusk.TextSecondary,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White)
                    .clickable(onClick = onPlay)
                    .padding(horizontal = 30.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp), tint = Color.Black)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.play), style = MaterialTheme.typography.titleMedium, color = Color.Black)
            }
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Color(0x33FFFFFF)).clickable(onClick = onOptions).padding(11.dp),
            ) {
                Icon(Icons.Filled.MoreHoriz, stringResource(R.string.game_options), Modifier.size(20.dp), tint = Dusk.TextPrimary)
            }
        }
    }
}

/** Per-game overrides of the core options, plus game actions. */
@Composable
private fun GameOptionsPanel(
    game: GameItem,
    settings: Settings,
    onPlay: () -> Unit,
    onClearShaderCache: () -> String,
    onClose: () -> Unit,
) {
    var message by remember { mutableStateOf<String?>(null) }
    var row by remember { mutableIntStateOf(0) }
    // Read so the rows recompose when a value changes.
    val optionsVersion = settings.coreOptionsVersion
    val context = androidx.compose.ui.platform.LocalContext.current
    val items = remember(optionsVersion, message) {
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
            SettingItem(
                context.getString(R.string.clear_game_shader_cache), context.getString(R.string.clear_shader_cache_desc),
                danger = true,
                onConfirm = { message = onClearShaderCache() },
            ),
            SettingItem(context.getString(R.string.play), null, onConfirm = onPlay),
        ) + listOfNotNull(message?.let { SettingItem(it) })
    }
    if (row >= items.size) row = items.size - 1

    OnNavKey { key ->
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
            .background(if (primary) Color.White else Color(0x33FFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(18.dp), tint = if (primary) Color.Black else Dusk.TextPrimary) }
        if (icon != null) Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = if (primary) Color.Black else Dusk.TextPrimary)
    }
}

@Composable
fun HintBar(hints: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        hints.forEach { (button, action) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(button, style = MaterialTheme.typography.labelLarge, color = Dusk.TextPrimary)
                Spacer(Modifier.width(6.dp))
                Text(action, style = MaterialTheme.typography.labelLarge, color = Dusk.TextSecondary)
            }
        }
    }
}
