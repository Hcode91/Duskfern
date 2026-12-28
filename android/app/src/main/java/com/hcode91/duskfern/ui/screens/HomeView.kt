// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.screens

import android.text.format.DateUtils
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.hcode91.duskfern.R
import com.hcode91.duskfern.TrophyGame
import com.hcode91.duskfern.model.GameItem
import com.hcode91.duskfern.ui.rememberImage
import com.hcode91.duskfern.ui.theme.Dusk
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** The shortcuts along the top of the home screen, in order. */
enum class Shortcut(val icon: ImageVector, val label: Int) {
    Library(Icons.Outlined.GridView, R.string.tab_library),
    Trophies(Icons.Outlined.EmojiEvents, R.string.tab_trophies),
    Add(Icons.Outlined.Add, R.string.add_game),
    Settings(Icons.Outlined.Settings, R.string.settings),
}

/** What a controller is on: a shortcut, the row of games, or a button of the selected game. */
sealed interface HomeFocus {
    data class Top(val index: Int) : HomeFocus
    data object Games : HomeFocus
    data class Action(val index: Int) : HomeFocus
}

private val Edge = 34.dp
private val BigTile = 164.dp
private val SmallTile = 104.dp
private val TileGap = 10.dp

/** The home screen itself. [focus] is null while there is no controller to show it for. */
@Composable
fun HomeView(
    games: List<GameItem>,
    selected: Int,
    played: TrophyGame?,
    focus: HomeFocus?,
    gamepad: Boolean,
    onSelect: (Int) -> Unit,
    onPlay: () -> Unit,
    onOptions: () -> Unit,
    onTrophies: () -> Unit,
    onShortcut: (Shortcut) -> Unit,
    empty: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Edge), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.duskfern_logo), null, Modifier.size(38.dp).offset(x = (-6).dp))
            Shortcut.entries.forEachIndexed { i, shortcut ->
                ShortcutButton(shortcut, focused = (focus as? HomeFocus.Top)?.index == i) { onShortcut(shortcut) }
            }
            Spacer(Modifier.weight(1f))
            StatusArea(gamepad)
        }
        if (games.isEmpty()) {
            Box(Modifier.weight(1f).padding(horizontal = Edge), contentAlignment = Alignment.CenterStart) { empty() }
        } else {
            Spacer(Modifier.height(22.dp))
            GameStrip(games, selected, played, focus, onSelect, onPlay, onOptions, onTrophies, { onShortcut(Shortcut.Library) })
            Spacer(Modifier.weight(1f))
        }
        if (gamepad) {
            HintBar(
                if (games.isEmpty()) listOf("Start" to stringResource(R.string.settings))
                else listOf(
                    "Ⓐ" to stringResource(R.string.hint_choose),
                    "Ⓨ" to stringResource(R.string.game_options),
                    "Start" to stringResource(R.string.settings),
                ),
                Modifier.padding(horizontal = Edge),
            )
        }
    }
}

@Composable
private fun ShortcutButton(shortcut: Shortcut, focused: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .focusLight(focused, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(shortcut.icon, null, Modifier.size(20.dp), tint = if (focused) Dusk.Light else Dusk.TextPrimary)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(shortcut.label), style = MaterialTheme.typography.titleMedium, color = Dusk.TextPrimary)
    }
}

/** A lit outline around whatever the controller is on. */
private fun Modifier.focusLight(focused: Boolean, shape: Shape): Modifier =
    if (focused) background(Dusk.Light.copy(alpha = 0.16f), shape).border(2.dp, Dusk.Light, shape) else this

@Composable
private fun StatusArea(gamepad: Boolean) {
    val context = LocalContext.current
    // The phone's own 12 or 24 hour setting.
    val format: DateFormat = remember { android.text.format.DateFormat.getTimeFormat(context) }
    val time by produceState(initialValue = format.format(Date())) {
        while (true) {
            value = format.format(Date())
            delay(10_000)
        }
    }
    if (gamepad) Icon(Icons.Outlined.SportsEsports, null, Modifier.padding(end = 14.dp).size(22.dp), tint = Dusk.TextSecondary)
    Text(time, style = MaterialTheme.typography.titleLarge, color = Dusk.TextPrimary)
}

/**
 * The row of games. The selected one is the large tile with Start attached, and its name and
 * buttons sit in the space it leaves beside it, under the smaller tiles.
 */
@Composable
private fun GameStrip(
    games: List<GameItem>,
    selected: Int,
    played: TrophyGame?,
    focus: HomeFocus?,
    onSelect: (Int) -> Unit,
    onPlay: () -> Unit,
    onOptions: () -> Unit,
    onTrophies: () -> Unit,
    onLibrary: () -> Unit,
) {
    val state = rememberLazyListState()
    LaunchedEffect(selected, games.size) { state.animateScrollToItem(selected) }
    // Where the large tile is, so the name moves along when the row is dragged.
    val tileX by remember(selected) {
        derivedStateOf {
            val visible = state.layoutInfo.visibleItemsInfo
            // Nothing is measured yet on the first frame; the selected tile starts at the edge.
            if (visible.isEmpty()) 0 else visible.firstOrNull { it.index == selected }?.offset
        }
    }
    Box(Modifier.fillMaxWidth().height(230.dp)) {
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(TileGap),
            contentPadding = PaddingValues(start = Edge, end = 640.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            itemsIndexed(games, key = { _, game -> game.elfPath }) { i, game ->
                val big = i == selected
                val size by animateDpAsState(if (big) BigTile else SmallTile, label = "tile")
                val shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp, bottomStart = if (big) 0.dp else 10.dp, bottomEnd = if (big) 0.dp else 10.dp)
                Column(
                    Modifier
                        .width(size)
                        .then(
                            if (big) Modifier.border(
                                if (focus == HomeFocus.Games) 3.dp else 0.dp,
                                if (focus == HomeFocus.Games) Dusk.Light else Color.Transparent, RoundedCornerShape(10.dp),
                            ) else Modifier,
                        ),
                ) {
                    GameTile(game, shape, Modifier.size(size), { if (big) onPlay() else onSelect(i) }, { onSelect(i); onOptions() })
                    if (big) StartBar(onPlay)
                }
            }
            item(key = "library") {
                Column(
                    Modifier.size(SmallTile).clip(RoundedCornerShape(10.dp)).background(Color(0x40120E1F)).clickable(onClick = onLibrary),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Outlined.GridView, null, Modifier.size(26.dp), tint = Dusk.TextSecondary)
                    Text(
                        stringResource(R.string.all_games), Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.bodyMedium, color = Dusk.TextSecondary,
                    )
                }
            }
        }
        val game = games.getOrNull(selected) ?: return@Box
        Column(
            Modifier
                .offset { IntOffset((tileX ?: 0) + (Edge + BigTile + 18.dp).roundToPx(), (SmallTile + 12.dp).roundToPx()) }
                .alpha(if (tileX == null) 0f else 1f)
                .padding(end = Edge),
        ) {
            Text(game.titleName, style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Facts(game, played)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(Icons.Outlined.Tune, stringResource(R.string.game_options), (focus as? HomeFocus.Action)?.index == 0, onOptions)
                ActionButton(Icons.Outlined.EmojiEvents, stringResource(R.string.tab_trophies), (focus as? HomeFocus.Action)?.index == 1, onTrophies)
            }
        }
    }
}

@Composable
private fun StartBar(onPlay: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(38.dp)
            .background(Dusk.Light, RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp))
            .clickable(onClick = onPlay)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.PlayArrow, null, Modifier.size(22.dp), tint = Dusk.OnLight)
        Text(stringResource(R.string.start), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, color = Dusk.OnLight, maxLines = 1)
    }
}

/** When the game was last played, its trophies, and its update. */
@Composable
private fun Facts(game: GameItem, played: TrophyGame?) {
    val style = MaterialTheme.typography.bodyMedium
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        val lastPlayed = played?.lastPlayed
        Text(
            if (lastPlayed == null) stringResource(R.string.not_played)
            else stringResource(
                R.string.last_played,
                DateUtils.getRelativeTimeSpanString(lastPlayed, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString(),
            ),
            style = style, color = Dusk.TextSecondary,
        )
        if (played != null && played.total > 0) {
            Text(stringResource(R.string.trophies_count, played.earned, played.total), style = style, color = Dusk.TextSecondary)
        }
        game.version?.let {
            Text(
                stringResource(if (game.hasUpdate) R.string.version_updated else R.string.version, it),
                style = style, color = Dusk.TextSecondary, maxLines = 1,
            )
        }
    }
}

@Composable
private fun ActionButton(icon: ImageVector, label: String, focused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .clip(shape)
            .background(Color(0x99241B3A))
            .focusLight(focused, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = if (focused) Dusk.Light else Dusk.TextPrimary)
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleSmall, color = Dusk.TextPrimary)
    }
}

/** Every game, as a grid. Choosing one starts it; holding it opens its options. */
@Composable
fun LibraryGrid(
    games: List<GameItem>, selected: Int, columns: Int, showFocus: Boolean,
    onPlay: (Int) -> Unit, onOptions: (Int) -> Unit, modifier: Modifier = Modifier,
) {
    val state = rememberLazyGridState()
    LaunchedEffect(selected) { if (games.isNotEmpty()) state.animateScrollToItem(selected.coerceIn(0, games.size - 1)) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 16.dp),
        modifier = modifier,
    ) {
        itemsIndexed(games, key = { _, game -> game.elfPath }) { i, game ->
            val lit = showFocus && i == selected
            val shape = RoundedCornerShape(10.dp)
            Column {
                GameTile(
                    game, shape,
                    Modifier.fillMaxWidth().aspectRatio(1f).then(if (lit) Modifier.border(3.dp, Dusk.Light, shape) else Modifier),
                    { onPlay(i) }, { onOptions(i) },
                )
                Text(
                    game.titleName, Modifier.padding(top = 5.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (lit) Dusk.TextPrimary else Dusk.TextSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GameTile(game: GameItem, shape: Shape, modifier: Modifier, onClick: () -> Unit, onHold: () -> Unit) {
    val icon by rememberImage(game.iconPath, 420)
    Box(
        modifier.clip(shape).background(Dusk.SurfaceHigh).combinedClickable(onClick = onClick, onLongClick = onHold),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = icon
        if (bitmap != null) {
            Image(bitmap, game.titleName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(
                game.titleName, Modifier.padding(10.dp), style = MaterialTheme.typography.bodyMedium,
                color = Dusk.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
