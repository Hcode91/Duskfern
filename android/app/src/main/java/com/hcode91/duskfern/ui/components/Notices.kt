// SPDX-FileCopyrightText: Copyright 2026 CapyPS5 Project
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.hcode91.duskfern.R
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.theme.Dusk
import java.io.File

/** A button of a notice: label, optional icon and action. */
class NoticeAction(val label: String, val icon: ImageVector? = null, val onClick: () -> Unit)

/**
 * Centered card over the launcher, driven by touch or a controller: the actions are a row
 * (left/right) or, when [stacked], a column (up/down); Ⓑ runs [onBack].
 */
@Composable
fun NoticeDialog(
    title: String,
    icon: ImageVector,
    actions: List<NoticeAction>,
    onBack: () -> Unit,
    stacked: Boolean = false,
    content: @Composable () -> Unit,
) {
    var focused by remember(actions.size) { mutableIntStateOf(0) }
    OnNavKey { key ->
        when (key) {
            NavKey.Left, NavKey.Up -> focused = (focused - 1).mod(actions.size)
            NavKey.Right, NavKey.Down -> focused = (focused + 1).mod(actions.size)
            NavKey.Confirm -> actions.getOrNull(focused)?.onClick?.invoke()
            NavKey.Back -> onBack()
            else -> Unit
        }
    }
    Box(Modifier.fillMaxSize().background(Dusk.Scrim), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .width(560.dp)
                .background(Dusk.Surface, RoundedCornerShape(16.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, contentDescription = null, tint = Dusk.Accent, modifier = Modifier.size(28.dp))
                Text(title, style = MaterialTheme.typography.titleLarge, color = Dusk.TextPrimary)
            }
            content()
            val button: @Composable (Int, NoticeAction, Modifier) -> Unit = { i, action, modifier ->
                Row(
                    modifier = modifier
                        .background(if (i == focused) Dusk.Accent else Dusk.SurfaceHigh, RoundedCornerShape(50))
                        .clickable { focused = i; action.onClick() }
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    action.icon?.let { Icon(it, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) }
                    Text(action.label, style = MaterialTheme.typography.labelLarge, color = Color.White)
                }
            }
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.forEachIndexed { i, action -> button(i, action, Modifier.fillMaxWidth()) }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    actions.forEachIndexed { i, action -> button(i, action, Modifier) }
                }
            }
        }
    }
}
