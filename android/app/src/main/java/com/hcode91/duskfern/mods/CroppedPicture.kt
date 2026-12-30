// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.mods

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri

/**
 * Which part of a picture is used. The part always has the shape of the picture it replaces, so
 * nothing is stretched. The centre is given as a share of the width and height.
 */
data class Crop(val centerX: Float = 0.5f, val centerY: Float = 0.5f, val zoom: Float = 1f) {
    /** Pixels of the result per pixel of the picture. */
    fun scale(fromWidth: Int, fromHeight: Int, width: Float, height: Float) =
        maxOf(width / fromWidth, height / fromHeight) * zoom

    /** The same crop, moved so that it does not reach over an edge. */
    fun inside(fromWidth: Int, fromHeight: Int, width: Float, height: Float): Crop {
        val limited = copy(zoom = zoom.coerceIn(1f, MOST_ZOOM))
        val scale = limited.scale(fromWidth, fromHeight, width, height)
        val halfX = (width / scale / fromWidth / 2).coerceAtMost(0.5f)
        val halfY = (height / scale / fromHeight / 2).coerceAtMost(0.5f)
        return limited.copy(centerX = centerX.coerceIn(halfX, 1 - halfX), centerY = centerY.coerceIn(halfY, 1 - halfY))
    }

    private companion object {
        const val MOST_ZOOM = 6f
    }
}

/** Draws the chosen part of [source] at the size of the picture it replaces, a few rows at a time. */
class CroppedPicture(source: Bitmap, crop: Crop, private val width: Int, height: Int) : PixelRows {
    private val left: Float
    private val top: Float
    private val scale: Float
    private val from: Bitmap
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var strip: Bitmap? = null

    init {
        val used = crop.inside(source.width, source.height, width.toFloat(), height.toFloat())
        var small = source
        // Halving first keeps fine detail smooth when a large picture is made much smaller.
        while (used.scale(small.width, small.height, width.toFloat(), height.toFloat()) < 0.5f && small.width > 1 && small.height > 1) {
            small = Bitmap.createScaledBitmap(small, (small.width + 1) / 2, (small.height + 1) / 2, true)
        }
        from = small
        scale = used.scale(from.width, from.height, width.toFloat(), height.toFloat())
        left = used.centerX * from.width * scale - width / 2f
        top = used.centerY * from.height * scale - height / 2f
    }

    override fun read(firstRow: Int, rows: Int, into: IntArray) {
        val bitmap = strip?.takeIf { it.height >= rows } ?: Bitmap.createBitmap(width, rows, Bitmap.Config.ARGB_8888).also { strip = it }
        bitmap.eraseColor(0)
        val canvas = Canvas(bitmap)
        canvas.translate(-left, -top - firstRow)
        canvas.scale(scale, scale)
        canvas.drawBitmap(from, 0f, 0f, paint)
        bitmap.getPixels(into, 0, width, 0, 0, width, rows)
    }

    companion object {
        /** Opens a picture the player chose, no larger than is useful for a picture of [most] pixels a side. */
        fun open(context: Context, uri: Uri, most: Int): Bitmap {
            val limit = most.coerceIn(1024, 6000)
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val largest = maxOf(info.size.width, info.size.height)
                if (largest > limit) {
                    decoder.setTargetSize(
                        (info.size.width.toLong() * limit / largest).toInt().coerceAtLeast(1),
                        (info.size.height.toLong() * limit / largest).toInt().coerceAtLeast(1),
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
        }
    }
}
