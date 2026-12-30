// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hcode91.duskfern.R
import com.hcode91.duskfern.Trophy
import com.hcode91.duskfern.TrophyGame
import com.hcode91.duskfern.TrophyGrade
import com.hcode91.duskfern.TrophyNames
import com.hcode91.duskfern.TrophyPage
import com.hcode91.duskfern.TrophySet
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.theme.Dusk
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Names read from a page that fit the game, to be checked by the player. */
private class Found(val entries: Map<Int, TrophyNames.Entry>, val numbered: Boolean)

/** Adds the names of a game's trophies from a PSNProfiles page that the player copies in their browser. */
@Composable
fun TrophyNamesScreen(game: TrophyGame, set: TrophySet, library: File, onSaved: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var found by remember(set.npId) { mutableStateOf<Found?>(null) }
    var message by remember(set.npId) { mutableStateOf<String?>(null) }

    fun read(page: () -> TrophyPage?) {
        message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(page).getOrNull() }
            if (result != null && result.fits(set.trophies.map { it.id }.toSet())) {
                // With the names of DLC that an update may bring later.
                found = Found(result.entries, result.numbered)
            } else {
                message = if (result == null) context.getString(R.string.trophy_names_not_found)
                else context.getString(R.string.trophy_names_other_game, result.entries.size, set.trophies.size)
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) read { context.contentResolver.openInputStream(uri)?.use { TrophyPage.ofFile(it.readBytes()) } }
    }

    fun openSite() {
        val page = Uri.parse("https://psnprofiles.com/search/games").buildUpon().appendQueryParameter("q", searchTitle(game.title)).build()
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, page)) }
            .onFailure { message = context.getString(R.string.trophy_names_no_browser) }
    }

    fun paste() {
        val clip = runCatching { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip }.getOrNull()
        val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        read { TrophyPage.ofCopy(item?.htmlText, item?.text?.toString()) }
    }

    fun save(names: Found) {
        val hidden = set.trophies.filter { it.hidden }.map { it.id }.toSet()
        val entries = names.entries.mapValues { (id, entry) -> TrophyNames.Entry(entry.name, entry.detail, entry.grade, id in hidden, entry.dlc) }
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { TrophyNames.save(library, game.titleId, game.title, set.npId, entries) } }
                .onSuccess { onSaved() }
                .onFailure { message = context.getString(R.string.trophy_names_failed, it.message ?: it.javaClass.simpleName) }
        }
    }

    val names = found
    TrophyNamesView(
        title = game.title,
        trophies = names?.let { set.trophies.map { trophy -> trophy.named(names.entries.getValue(trophy.id)) } },
        message = message ?: names?.let {
            stringResource(if (it.numbered) R.string.trophy_names_check else R.string.trophy_names_check_order) +
                if (it.entries.values.any { entry -> entry.grade == TrophyGrade.Unknown }) " " + stringResource(R.string.trophy_names_no_grades) else ""
        },
        actions = if (names == null) listOf(
            EditorAction(stringResource(R.string.trophy_names_open)) { openSite() },
            EditorAction(stringResource(R.string.trophy_names_paste), primary = true) { paste() },
            EditorAction(stringResource(R.string.trophy_names_file)) { filePicker.launch(arrayOf("*/*")) },
        ) else listOf(
            EditorAction(stringResource(R.string.trophy_names_save), primary = true) { save(names) },
            EditorAction(stringResource(R.string.trophy_names_again)) { found = null; message = null },
        ),
        onBack = { if (found != null) { found = null; message = null } else onClose() },
    )
}

/** The title without what the site's search wouldn't find, such as ™. */
internal fun searchTitle(title: String) = title.replace(Regex("[™®©]"), "").replace(Regex("\\s+"), " ").trim()

private fun Trophy.named(entry: TrophyNames.Entry) =
    copy(name = entry.name, detail = entry.detail, grade = entry.grade, hidden = false, dlc = entry.dlc)

/** What to do, or the names found to compare with the pictures ([trophies]), with the buttons on the right. */
@Composable
fun TrophyNamesView(title: String, trophies: List<Trophy>?, message: String?, actions: List<EditorAction>, onBack: () -> Unit) {
    var row by remember(trophies == null) { mutableIntStateOf(0) }
    // Left and right move through the names, up and down through the buttons.
    var shown by remember(trophies == null) { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    LaunchedEffect(shown) { if (trophies != null) list.animateScrollToItem(shown) }
    OnNavKey { key ->
        val last = ((trophies?.size ?: 0) - 1).coerceAtLeast(0)
        when (key) {
            NavKey.Up -> row = (row - 1).mod(actions.size)
            NavKey.Down -> row = (row + 1).mod(actions.size)
            NavKey.Left -> shown = (shown - 4).coerceAtLeast(0)
            NavKey.Right -> shown = (shown + 4).coerceAtMost(last)
            NavKey.Confirm -> actions.getOrNull(row)?.onClick?.invoke()
            NavKey.Back, NavKey.Menu -> onBack()
            else -> Unit
        }
    }
    Row(Modifier.fillMaxSize().background(Dusk.Background).clickable(enabled = false) {}) {
        if (trophies == null) {
            Column(
                Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 34.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                for (step in listOf(R.string.trophy_names_step_1, R.string.trophy_names_step_2, R.string.trophy_names_step_3)) {
                    Text(stringResource(step), style = MaterialTheme.typography.bodyLarge)
                }
                Text(stringResource(R.string.trophy_names_tip), style = MaterialTheme.typography.bodyMedium, color = Dusk.TextSecondary)
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxHeight(), state = list,
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(trophies) { _, trophy -> TrophyNameRow(trophy) }
            }
        }
        Column(Modifier.width(300.dp).fillMaxHeight().background(Dusk.Surface).padding(top = 14.dp, end = 20.dp, bottom = 14.dp)) {
            ScreenHeader(stringResource(R.string.trophy_names_add), onBack = onBack)
            Column(Modifier.padding(start = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Dusk.Light) }
                Spacer(Modifier.size(4.dp))
                EditorActions(actions, row) { row = it }
            }
        }
    }
}
