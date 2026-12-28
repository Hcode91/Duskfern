// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import com.hcode91.duskfern.ui.theme.Dusk
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** One curled fern: where it stands and how big it is, as fractions of the screen. */
private class Fern(val x: Float, val length: Float, val lean: Float, val turns: Float, val color: Color, val light: Float)

private val Ferns = listOf(
    Fern(0.60f, 0.74f, 0.05f, 1.75f, Color(0xFF57294B), 0.45f),
    Fern(0.725f, 1.02f, -0.04f, 1.8f, Color(0xFF3B2042), 0.7f),
    Fern(0.855f, 1.28f, -0.05f, 1.85f, Color(0xFF1C1429), 1f),
)

/**
 * The launcher's backdrop: a dusk sky with Duskfern's curled ferns, or a game's [art] with the
 * ferns in front of it. The ferns uncurl once when the app opens and stir when [step] changes
 * (moving between games); they are still otherwise, so an idle menu draws nothing.
 */
@Composable
fun FernSky(art: ImageBitmap?, step: Int, modifier: Modifier = Modifier) {
    var opened by rememberSaveable { mutableStateOf(false) }
    val open = remember { Animatable(if (opened) 1f else 0f) }
    val stir = remember { Animatable(0f) }
    var lastStep by remember { mutableIntStateOf(step) }
    LaunchedEffect(Unit) {
        open.animateTo(1f, tween(1500, easing = FastOutSlowInEasing))
        opened = true
    }
    LaunchedEffect(step) {
        if (step == lastStep) return@LaunchedEffect
        val direction = if (step > lastStep) 1f else -1f
        lastStep = step
        stir.animateTo(0f, spring(dampingRatio = 0.3f, stiffness = 45f), initialVelocity = stir.velocity + direction * 1.1f)
    }
    Box(modifier.fillMaxSize().background(Dusk.Sky)) {
        Crossfade(art, animationSpec = tween(450), label = "art") { picture ->
            if (picture != null) {
                Box(Modifier.fillMaxSize()) {
                    Image(picture, null, Modifier.fillMaxSize(), alignment = Alignment.TopEnd, contentScale = ContentScale.Crop)
                    // Text sits on the left and along the bottom.
                    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xD8171027), 0.5f to Color(0x78171027), 1f to Color(0x10171027))))
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0xA0171027), 0.3f to Color(0x10171027), 0.6f to Color(0x40241838), 1f to Color(0xE05B2E4C))))
                }
            }
        }
        val picture = art != null
        Canvas(Modifier.fillMaxSize()) {
            for (fern in Ferns) drawFern(fern, open.value, stir.value, if (picture) 0.8f else 1f)
        }
    }
}

/**
 * Draws a fern by walking along its stem: straight at the foot and turning ever faster towards
 * the tip, which rolls it up. Less total turning is all it takes to uncurl it.
 */
private fun DrawScope.drawFern(fern: Fern, open: Float, stir: Float, scale: Float) {
    val steps = 150
    val length = size.height * fern.length * scale
    val turning = (fern.turns * 2 * PI * (1.35 - 0.35 * open) * (1 - stir * 0.35)).toFloat()
    val lean = fern.lean + stir * 0.16f
    val thick = length * 0.0135f
    val xs = FloatArray(steps + 1)
    val ys = FloatArray(steps + 1)
    val headings = FloatArray(steps + 1)
    xs[0] = size.width * fern.x
    ys[0] = size.height + length * (0.04f + 0.25f * (1 - open))
    for (i in 1..steps) {
        val u = i / steps.toFloat()
        val heading = lean * u + turning * u.pow(2.5f)
        xs[i] = xs[i - 1] + sin(heading) * length / steps
        ys[i] = ys[i - 1] - cos(heading) * length / steps
        headings[i] = heading
    }
    headings[0] = headings[1]

    val stem = Path()
    for (side in intArrayOf(1, -1)) {
        val range = if (side == 1) 0..steps else steps downTo 0
        for (i in range) {
            val half = side * thick * (1 - 0.72f * i / steps)
            val x = xs[i] + cos(headings[i]) * half
            val y = ys[i] + sin(headings[i]) * half
            if (side == 1 && i == 0) stem.moveTo(x, y) else stem.lineTo(x, y)
        }
    }
    stem.close()

    val leaves = Path()
    val pairs = 17
    for (n in 1..pairs) {
        val u = 0.10f + 0.80f * n / pairs
        val i = (u * steps).toInt()
        val leaf = length * 0.085f * (1 - u).pow(0.8f)
        // Rolled up, a leaf on the inside would cross the next turn of the spiral.
        val sides = if (u < 0.45f) intArrayOf(1, -1) else intArrayOf(-1)
        for (side in sides) {
            val angle = headings[i] + side * 1.05f
            val tipX = xs[i] + sin(angle) * leaf
            val tipY = ys[i] - cos(angle) * leaf
            val bulge = leaf * 0.27f
            val midX = (xs[i] + tipX) / 2
            val midY = (ys[i] + tipY) / 2
            leaves.moveTo(xs[i], ys[i])
            leaves.quadraticTo(midX + cos(angle) * bulge, midY + sin(angle) * bulge, tipX, tipY)
            leaves.quadraticTo(midX - cos(angle) * bulge * 0.6f, midY - sin(angle) * bulge * 0.6f, xs[i], ys[i])
        }
    }
    drawPath(leaves, fern.color)
    drawPath(stem, fern.color)

    val tip = Offset(xs[steps], ys[steps])
    val glow = length * 0.09f * (1 + stir * 0.6f)
    drawCircle(
        Brush.radialGradient(listOf(Dusk.Light.copy(alpha = 0.5f * fern.light * open), Color.Transparent), tip, glow), glow, tip,
    )
    drawCircle(Dusk.Light.copy(alpha = (0.35f + 0.65f * fern.light) * open), thick * 1.5f, tip)
}
