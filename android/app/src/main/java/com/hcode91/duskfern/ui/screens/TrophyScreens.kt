// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hcode91.duskfern.R
import com.hcode91.duskfern.Trophies
import com.hcode91.duskfern.Trophy
import com.hcode91.duskfern.TrophyGame
import com.hcode91.duskfern.TrophyGrade
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.rememberImage
import com.hcode91.duskfern.ui.theme.Dusk
import java.text.DateFormat
import java.util.Date

/** Columns of the trophy list, also used to move through it with a controller. */
private const val TrophyColumns = 2

fun TrophyGrade.color(): Color = when (this) {
    TrophyGrade.Platinum -> Color(0xFFA9C8E8)
    TrophyGrade.Gold -> Color(0xFFE5B93C)
    TrophyGrade.Silver -> Color(0xFFC3C9D4)
    TrophyGrade.Bronze -> Color(0xFFC98A5B)
    TrophyGrade.Unknown -> Dusk.Accent
}

/** Name to show: the real one, or its number when there is no trophy key to read the names. */
@Composable
fun Trophy.displayName(): String = name.ifBlank { stringResource(R.string.trophy_number, id + 1) }

/** The Trophies tab: every game started in the app. [games] is null while they are being read. */
@Composable
fun TrophyGameList(games: List<TrophyGame>?, selected: Int, onOpen: (Int) -> Unit, modifier: Modifier = Modifier) {
    if (games == null) return
    if (games.isEmpty()) {
        Column(modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
            Text(stringResource(R.string.trophies_empty), style = MaterialTheme.typography.displaySmall)
            Text(
                stringResource(R.string.trophies_empty_desc),
                style = MaterialTheme.typography.bodyMedium, color = Dusk.TextSecondary,
            )
        }
        return
    }
    val state = rememberLazyListState()
    FollowFocusedRow(state, selected)
    LazyColumn(modifier.fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        itemsIndexed(games, key = { _, game -> game.titleId }) { i, game ->
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(if (i == selected) Dusk.SurfaceHigh else Dusk.Surface)
                    .border(1.dp, if (i == selected) Dusk.Light else Dusk.Outline, shape)
                    .clickable { onOpen(i) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Picture(game.iconPath, 60.dp)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(game.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (game.total > 0) {
                        Progress(game)
                    } else {
                        Text(
                            stringResource(R.string.trophies_none), style = MaterialTheme.typography.bodySmall,
                            color = Dusk.TextSecondary,
                        )
                    }
                }
                if (game.total > 0) {
                    Text(
                        "${game.earned * 100 / game.total} %",
                        style = MaterialTheme.typography.titleLarge, color = Dusk.TextPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun Progress(game: TrophyGame) {
    LinearProgressIndicator(
        progress = { game.earned.toFloat() / game.total },
        modifier = Modifier.fillMaxWidth(),
        color = Dusk.Accent,
        trackColor = Dusk.Outline,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.trophies_earned, game.earned, game.total),
            style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary,
        )
        val trophies = game.sets.flatMap { it.trophies }
        for (grade in TrophyGrade.entries) {
            if (grade == TrophyGrade.Unknown || trophies.none { it.grade == grade }) continue
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.EmojiEvents, null, Modifier.size(14.dp), tint = grade.color())
                Text(
                    " ${trophies.count { it.grade == grade && it.earnedAt != null }}",
                    style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary,
                )
            }
        }
    }
}

/** Every trophy of one game, earned and locked. [active] is false while another screen is on top. */
@Composable
fun TrophyListScreen(game: TrophyGame, hasKey: Boolean, onAddNames: () -> Unit, onPlatinum: () -> Unit, onClose: () -> Unit, active: Boolean = true) {
    val needsList = game.sets.any { it.needsList }
    val hasAdded = game.sets.any { it.addedPlatinum != null }
    val platinum = hasAdded || game.platinumSet != null
    // The game's own trophies come first, then those of each DLC under its name.
    val sections = remember(game) { game.sets.flatMap { set -> set.trophies.groupBy { it.dlc }.toList().sortedBy { it.first.isNotEmpty() } } }
    val trophies = remember(sections) { sections.flatMap { it.second } }
    val headings = sections.any { it.first.isNotEmpty() }
    // The trophies as they are laid out: a section starts on a new row.
    val rows = remember(sections) {
        var next = 0
        sections.flatMap { (_, list) -> list.indices.map { next + it }.chunked(TrophyColumns).also { next += list.size } }
    }
    fun move(from: Int, by: Int): Int {
        val row = rows.indexOfFirst { from in it }
        val target = rows.getOrNull(row + by) ?: return from
        return target[rows[row].indexOf(from).coerceAtMost(target.size - 1)]
    }
    var focused by remember(game.titleId) { mutableIntStateOf(0) }
    val grid = rememberLazyGridState()
    OnNavKey(enabled = active) { key ->
        val last = (trophies.size - 1).coerceAtLeast(0)
        when (key) {
            NavKey.Left -> focused = (focused - 1).coerceAtLeast(0)
            NavKey.Right -> focused = (focused + 1).coerceAtMost(last)
            NavKey.Up -> focused = move(focused, -1)
            NavKey.Down -> focused = move(focused, 1)
            NavKey.Secondary -> if (needsList) onAddNames()
            NavKey.TabRight -> if (platinum) onPlatinum()
            NavKey.Back, NavKey.Menu -> onClose()
            else -> Unit
        }
    }
    LaunchedEffect(focused) {
        if (focused == 0) return@LaunchedEffect
        // One row above it stays in view; headings are items of the grid too.
        val above = move(focused, -1)
        var before = 0
        val headingsAbove = if (headings) sections.count { (_, list) -> (before <= above).also { before += list.size } } else 0
        grid.animateScrollToItem(above + headingsAbove)
    }
    Column(
        Modifier.fillMaxSize().background(Dusk.Background).clickable(enabled = false) {}
            .padding(horizontal = 34.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).offset(x = (-14).dp)) { ScreenHeader(game.title, onBack = onClose) }
            if (platinum) {
                TextButton(onClick = onPlatinum) {
                    Text("R1  " + stringResource(if (hasAdded) R.string.platinum_change else R.string.platinum_add))
                }
            }
            if (needsList) {
                TextButton(onClick = onAddNames) {
                    Text("Ⓨ  " + stringResource(if (game.sets.any { it.unnamed }) R.string.trophy_names_add else R.string.trophy_names_change))
                }
            }
        }
        if (game.total > 0) Progress(game)
        if (game.sets.any { it.unnamed }) {
            Text(
                stringResource(if (hasKey) R.string.trophies_key_pending else R.string.trophies_pictures_only),
                style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary,
            )
        }
        if (trophies.isEmpty()) {
            Text(stringResource(R.string.trophies_none), color = Dusk.TextSecondary)
        }
        LazyVerticalGrid(
            GridCells.Fixed(TrophyColumns),
            Modifier.weight(1f),
            state = grid,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            var first = 0
            for ((dlc, list) in sections) {
                val start = first
                first += list.size
                if (headings) item(span = { GridItemSpan(maxLineSpan) }) { SectionHeading(dlc, list) }
                itemsIndexed(list) { i, trophy -> TrophyRow(trophy, focused = start + i == focused) { focused = start + i } }
            }
        }
    }
}

@Composable
private fun SectionHeading(dlc: String, trophies: List<Trophy>) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            dlc.ifEmpty { stringResource(R.string.trophies_base_game) }, Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            stringResource(R.string.trophies_earned, trophies.count { it.earnedAt != null }, trophies.size),
            Modifier.padding(start = 14.dp), style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary,
        )
    }
}

@Composable
private fun TrophyRow(trophy: Trophy, focused: Boolean, onClick: () -> Unit) {
    val earnedAt = trophy.earnedAt
    val secret = trophy.hidden && earnedAt == null
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (earnedAt != null) Dusk.SurfaceHigh else Dusk.Surface)
            .border(1.dp, if (focused) Dusk.Light else Color.Transparent, shape)
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Picture(if (secret) null else trophy.iconPath, 64.dp, locked = earnedAt == null)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                if (secret) stringResource(R.string.trophy_hidden) else trophy.displayName(),
                style = MaterialTheme.typography.titleSmall,
                color = if (earnedAt != null) Dusk.TextPrimary else Dusk.TextSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (!secret && trophy.detail.isNotBlank()) {
                Text(
                    trophy.detail, style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                if (earnedAt == null) stringResource(R.string.trophy_locked)
                else stringResource(
                    R.string.trophy_earned_on,
                    remember(earnedAt) {
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(earnedAt * 1000))
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (earnedAt != null) Dusk.Accent else Dusk.TextMuted,
            )
        }
        if (earnedAt != null || trophy.grade != TrophyGrade.Unknown) {
            Icon(
                Icons.Outlined.EmojiEvents, null, Modifier.size(24.dp),
                tint = trophy.grade.color().copy(alpha = if (earnedAt != null) 1f else 0.45f),
            )
        }
    }
}

/** A trophy with its picture, name and grade, whether it was earned or not. */
@Composable
fun TrophyNameRow(trophy: Trophy) {
    Row(
        Modifier.fillMaxWidth().background(Dusk.Surface, RoundedCornerShape(12.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Picture(trophy.iconPath, 56.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(trophy.displayName(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                trophy.detail, style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (trophy.grade != TrophyGrade.Unknown) {
            Icon(Icons.Outlined.EmojiEvents, null, Modifier.size(24.dp), tint = trophy.grade.color())
        }
    }
}

/** A trophy or game picture; locked ones are grey and dimmed. */
@Composable
fun Picture(path: String?, size: Dp, locked: Boolean = false) {
    val image by rememberImage(path, 160)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(Dusk.SurfaceHigh),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image
        if (bitmap != null) {
            Image(
                bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                alpha = if (locked) 0.4f else 1f,
                colorFilter = if (locked) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null,
            )
        } else {
            Icon(Icons.Outlined.EmojiEvents, null, Modifier.size(size / 2), tint = Dusk.TextMuted)
        }
    }
}

/** Asks for the player's own trophy key. */
@Composable
fun TrophyKeyDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val trophies = remember { Trophies(context.filesDir) }
    var text by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Dusk.Surface,
        title = { Text(stringResource(R.string.trophy_key)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.trophy_key_help), style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary)
                OutlinedTextField(
                    text, { text = it; wrong = false },
                    singleLine = true, isError = wrong, modifier = Modifier.fillMaxWidth(),
                )
                if (wrong) {
                    Text(stringResource(R.string.trophy_key_invalid), style = MaterialTheme.typography.bodySmall, color = Dusk.Bad)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (trophies.setKey(text)) onClose() else wrong = true }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

/** The message shown over the game when a trophy is earned. */
@Composable
fun TrophyPopup(trophy: Trophy, modifier: Modifier = Modifier) {
    Row(
        modifier
            .widthIn(max = 380.dp)
            .background(Color(0xF0111018), RoundedCornerShape(14.dp))
            .border(1.dp, trophy.grade.color().copy(alpha = 0.6f), RoundedCornerShape(14.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Picture(trophy.iconPath, 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(stringResource(R.string.trophy_earned_title), style = MaterialTheme.typography.bodySmall, color = Dusk.TextSecondary)
            Text(
                trophy.displayName(), style = MaterialTheme.typography.titleSmall, color = Dusk.TextPrimary,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Icon(Icons.Outlined.EmojiEvents, null, Modifier.size(24.dp), tint = trophy.grade.color())
    }
}
