// SPDX-FileCopyrightText: Copyright 2027 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File

/** Pictures for a platinum that the player adds, as large as a game's own trophy pictures. */
object PlatinumPicture {
    private const val SIZE = 240

    /** A platinum cup in front of the game's picture. */
    fun draw(gamePicture: String?): Bitmap {
        val result = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(0xFF1B2233.toInt())
        val art = gamePicture?.let { runCatching { File(it).readBytes() }.getOrNull() }
        art?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.let { drawCropped(canvas, it) }
        canvas.drawColor(0x8C101828.toInt())
        val metal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                60f, 50f, 180f, 200f,
                intArrayOf(0xFFF4FAFF.toInt(), 0xFFA9C8E8.toInt(), 0xFFE6F2FF.toInt(), 0xFF7FA3C8.toInt()), null, Shader.TileMode.CLAMP,
            )
        }
        val cup = Path().apply {
            moveTo(80f, 54f)
            lineTo(160f, 54f)
            cubicTo(160f, 104f, 148f, 130f, 127f, 138f)
            lineTo(127f, 160f)
            lineTo(150f, 172f)
            lineTo(150f, 186f)
            lineTo(90f, 186f)
            lineTo(90f, 172f)
            lineTo(113f, 160f)
            lineTo(113f, 138f)
            cubicTo(92f, 130f, 80f, 104f, 80f, 54f)
            close()
        }
        canvas.drawPath(cup, metal)
        metal.style = Paint.Style.STROKE
        metal.strokeWidth = 9f
        canvas.drawArc(RectF(54f, 64f, 104f, 114f), 100f, 190f, false, metal)
        canvas.drawArc(RectF(136f, 64f, 186f, 114f), 250f, 190f, false, metal)
        metal.strokeWidth = 8f
        canvas.drawRect(4f, 4f, SIZE - 4f, SIZE - 4f, metal)
        return result
    }

    /** The middle of a picture the player chose. */
    fun of(context: Context, uri: Uri): Bitmap {
        val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val shortest = minOf(info.size.width, info.size.height)
            if (shortest > SIZE) {
                decoder.setTargetSize(
                    (info.size.width.toLong() * SIZE / shortest).toInt(), (info.size.height.toLong() * SIZE / shortest).toInt(),
                )
            }
        }
        return Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also { drawCropped(Canvas(it), source) }
    }

    fun png(picture: Bitmap): ByteArray =
        ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    private fun drawCropped(canvas: Canvas, source: Bitmap) {
        val side = minOf(source.width, source.height)
        val left = (source.width - side) / 2
        val top = (source.height - side) / 2
        canvas.drawBitmap(source, Rect(left, top, left + side, top + side), Rect(0, 0, SIZE, SIZE), Paint(Paint.FILTER_BITMAP_FLAG))
    }
}
