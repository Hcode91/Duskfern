// SPDX-FileCopyrightText: Copyright 2027 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hcode91.duskfern.PlatinumPicture
import com.hcode91.duskfern.R
import com.hcode91.duskfern.Trophies
import com.hcode91.duskfern.TrophyGame
import com.hcode91.duskfern.TrophySet
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.theme.Dusk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Adds a platinum to a game that has none, or changes or removes the one added before. */
@Composable
fun PlatinumScreen(game: TrophyGame, set: TrophySet, onSaved: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val trophies = remember { Trophies(context.filesDir) }
    val before = set.addedPlatinum
    val defaultName = stringResource(R.string.platinum_default_name)
    val detail = stringResource(if (set.own.any { it.dlc.isNotEmpty() }) R.string.platinum_detail_dlc else R.string.platinum_detail)
    var name by remember { mutableStateOf(before?.name ?: defaultName) }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val first = withContext(Dispatchers.IO) {
            before?.iconPath?.let { BitmapFactory.decodeFile(it) } ?: PlatinumPicture.draw(set.iconPath ?: game.iconPath)
        }
        if (picture == null) picture = first.asImageBitmap()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            withContext(Dispatchers.IO) { runCatching { PlatinumPicture.of(context, uri) } }
                .onSuccess { picture = it.asImageBitmap(); message = null }
                .onFailure { message = context.getString(R.string.platinum_bad_picture) }
        }
    }

    fun change(action: () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { runCatching(action) }
                .onSuccess { onSaved() }
                .onFailure { message = context.getString(R.string.platinum_failed, it.message ?: it.javaClass.simpleName) }
        }
    }

    PlatinumView(
        name = name, onName = { name = it }, picture = picture, message = message,
        actions = listOfNotNull(
            EditorAction(stringResource(R.string.platinum_save), primary = true) {
                val chosen = picture
                change {
                    trophies.addPlatinum(
                        set.npId, name.trim().ifEmpty { defaultName }, detail, chosen?.let { PlatinumPicture.png(it.asAndroidBitmap()) },
                    )
                }
            },
            EditorAction(stringResource(R.string.platinum_picture)) { picker.launch(arrayOf("image/*")) },
            if (before == null) null else EditorAction(stringResource(R.string.platinum_remove), danger = true) { removing = true },
        ),
        title = stringResource(if (before == null) R.string.platinum_add else R.string.platinum_change),
        active = !removing,
        onBack = onClose,
    )
    if (removing) {
        ConfirmDialog(
            stringResource(R.string.platinum_remove_title), stringResource(R.string.platinum_remove_help),
            stringResource(R.string.platinum_remove_action),
            onConfirm = { removing = false; change { trophies.removePlatinum(set.npId) } },
            onClose = { removing = false },
        )
    }
}

@Composable
fun PlatinumView(
    title: String, name: String, onName: (String) -> Unit, picture: ImageBitmap?, message: String?,
    actions: List<EditorAction>, onBack: () -> Unit, active: Boolean = true,
) {
    var row by remember { mutableIntStateOf(0) }
    OnNavKey(enabled = active) { key ->
        when (key) {
            NavKey.Up -> row = (row - 1).mod(actions.size)
            NavKey.Down -> row = (row + 1).mod(actions.size)
            NavKey.Confirm -> actions.getOrNull(row)?.onClick?.invoke()
            NavKey.Back, NavKey.Menu -> onBack()
            else -> Unit
        }
    }
    Row(Modifier.fillMaxSize().background(Dusk.Background).clickable(enabled = false) {}) {
        Row(
            Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 34.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Box(Modifier.size(160.dp).clip(RoundedCornerShape(12.dp)).background(Dusk.SurfaceHigh)) {
                picture?.let { Image(it, null, Modifier.fillMaxSize()) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OutlinedTextField(
                    name, { onName(it.take(80)) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.platinum_name)) },
                )
                Text(stringResource(R.string.platinum_help), style = MaterialTheme.typography.bodyMedium, color = Dusk.TextSecondary)
            }
        }
        Column(Modifier.width(300.dp).fillMaxHeight().background(Dusk.Surface).padding(top = 14.dp, end = 20.dp, bottom = 14.dp)) {
            ScreenHeader(title, onBack = onBack)
            Column(Modifier.padding(start = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Dusk.Light) }
                Spacer(Modifier.size(4.dp))
                EditorActions(actions, row) { row = it }
            }
        }
    }
}
