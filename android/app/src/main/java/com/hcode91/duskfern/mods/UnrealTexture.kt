// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.mods

import java.util.stream.IntStream
import kotlin.math.max
import kotlin.math.min

/** Gives the rows of a picture as ARGB pixels: first row, number of rows, and where to put them. */
fun interface PixelRows {
    fun read(firstRow: Int, rows: Int, into: IntArray)
}

/**
 * A texture stored in one size inside an Unreal package. The pixels, or blocks of 4 x 4 pixels, are
 * arranged the way the PS4 reads them: in tiles of 8 x 8, each in Morton order.
 */
class UnrealTexture private constructor(
    val width: Int,
    val height: Int,
    val format: Format,
    /** Where the pixels start in the package. */
    val start: Int,
) {
    enum class Format(val unreal: String, val unitBytes: Int, val unitPixels: Int) {
        Bgra("PF_B8G8R8A8", 4, 1),
        Dxt1("PF_DXT1", 8, 4),
        Dxt5("PF_DXT5", 16, 4),
    }

    private val unit = format.unitPixels
    private val unitsWide = (width + unit - 1) / unit
    private val unitsHigh = (height + unit - 1) / unit
    private val tilesWide = (unitsWide + 7) / 8
    private val tilesHigh = (unitsHigh + 7) / 8
    private val tileRowBytes = tilesWide * 64 * format.unitBytes
    val size: Int get() = tileRowBytes * tilesHigh

    /** Reads the picture at a smaller size. [read] gives bytes of the package. */
    fun sample(outWidth: Int, outHeight: Int, read: (Int, Int) -> ByteArray): IntArray {
        // A few samples per pixel, so that small text and thin lines do not vanish.
        val detail = max(1, min(4, width / outWidth))
        val out = IntArray(outWidth * outHeight)
        var loaded = -1
        var row = ByteArray(0)
        val sums = IntArray(outWidth * 4)
        for (y in 0 until outHeight) {
            sums.fill(0)
            for (dy in 0 until detail) {
                val py = ((y * detail + dy + 0.5) * height / (outHeight * detail)).toInt().coerceAtMost(height - 1)
                val tileRow = py / unit / 8
                if (tileRow != loaded) {
                    row = read(start + tileRow * tileRowBytes, tileRowBytes)
                    loaded = tileRow
                }
                for (x in 0 until outWidth * detail) {
                    val px = ((x + 0.5) * width / (outWidth * detail)).toInt().coerceAtMost(width - 1)
                    val color = pixel(row, px, py)
                    val alpha = color ushr 24
                    val to = x / detail * 4
                    sums[to] += alpha
                    sums[to + 1] += (color ushr 16 and 0xff) * alpha
                    sums[to + 2] += (color ushr 8 and 0xff) * alpha
                    sums[to + 3] += (color and 0xff) * alpha
                }
            }
            for (x in 0 until outWidth) {
                val alpha = sums[x * 4]
                if (alpha == 0) continue
                out[y * outWidth + x] = (alpha / (detail * detail) shl 24) or (sums[x * 4 + 1] / alpha shl 16) or
                    (sums[x * 4 + 2] / alpha shl 8) or (sums[x * 4 + 3] / alpha)
            }
        }
        return out
    }

    private fun place(unitX: Int, unitYInTile: Int) =
        (unitX / 8 * 64 + (MORTON[unitX and 7] or (MORTON[unitYInTile] shl 1))) * format.unitBytes

    private fun pixel(row: ByteArray, x: Int, y: Int): Int {
        val at = place(x / unit, y / unit % 8)
        fun byte(i: Int) = row[at + i].toInt() and 0xff
        if (format == Format.Bgra) return (byte(3) shl 24) or (byte(2) shl 16) or (byte(1) shl 8) or byte(0)
        val index = y % 4 * 4 + x % 4
        var alpha = 255
        var color = 0
        if (format == Format.Dxt5) {
            color = 8
            var bits = 0L
            for (i in 0 until 6) bits = bits or (byte(2 + i).toLong() shl (8 * i))
            alpha = alphaSteps(byte(0), byte(1))[(bits ushr (3 * index)).toInt() and 7]
        }
        val a = byte(color) or (byte(color + 1) shl 8)
        val b = byte(color + 2) or (byte(color + 3) shl 8)
        val choice = byte(color + 4 + index / 4) ushr (index % 4 * 2) and 3
        val fourColors = a > b || format == Format.Dxt5
        if (choice == 3 && !fourColors) return 0
        fun mixed(shift: Int): Int {
            val from = expand(a) ushr shift and 0xff
            val to = expand(b) ushr shift and 0xff
            return when (choice) {
                0 -> from
                1 -> to
                2 -> if (fourColors) (2 * from + to) / 3 else (from + to) / 2
                else -> (from + 2 * to) / 3
            }
        }
        return (alpha shl 24) or (mixed(16) shl 16) or (mixed(8) shl 8) or mixed(0)
    }

    /** Writes a new picture of the same size in the texture's own format. */
    fun encode(pixels: PixelRows, write: (ByteArray, Int) -> Unit) {
        val rowsPerTile = 8 * unit
        val batch = 8
        val columns = unitsWide * unit
        val input = Array(batch) { IntArray(columns * rowsPerTile) }
        val output = Array(batch) { ByteArray(tileRowBytes) }
        val line = IntArray(width * rowsPerTile)
        for (first in 0 until tilesHigh step batch) {
            val count = min(batch, tilesHigh - first)
            for (i in 0 until count) {
                val top = (first + i) * rowsPerTile
                val rows = min(rowsPerTile, height - top)
                pixels.read(top, rows, line)
                // Blocks at the edges are filled up by repeating the last pixels.
                for (y in 0 until rowsPerTile) {
                    val from = min(y, rows - 1) * width
                    System.arraycopy(line, from, input[i], y * columns, width)
                    input[i].fill(line[from + width - 1], y * columns + width, (y + 1) * columns)
                }
            }
            IntStream.range(0, count).parallel().forEach { encodeTileRow(input[it], columns, first + it, output[it]) }
            for (i in 0 until count) write(output[i], tileRowBytes)
        }
    }

    private fun encodeTileRow(pixels: IntArray, columns: Int, tileRow: Int, out: ByteArray) {
        // What lies outside the picture stays zero, as in the game's own files.
        out.fill(0)
        val encoder = BlockEncoder()
        for (y in 0 until min(8, unitsHigh - tileRow * 8)) {
            for (x in 0 until unitsWide) {
                val at = place(x, y)
                if (format == Format.Bgra) {
                    val color = pixels[y * columns + x]
                    for (i in 0 until 4) out[at + i] = (color ushr (8 * i)).toByte()
                } else {
                    for (i in 0 until 16) encoder.pixels[i] = pixels[(y * 4 + i / 4) * columns + x * 4 + i % 4]
                    if (format == Format.Dxt5) {
                        encoder.alpha(out, at)
                        encoder.color(out, at + 8)
                    } else {
                        encoder.color(out, at)
                    }
                }
            }
        }
    }

    companion object {
        /** How much of a package to read to recognise a texture. */
        const val HEAD = 8192
        private const val TRAILER = 28
        private val MORTON = IntArray(8) { (it and 1) or (it and 2 shl 1) or (it and 4 shl 2) }

        /** Recognises a texture from the start of a package of [length] bytes. */
        fun find(head: ByteArray, length: Long): UnrealTexture? {
            val b = le(head)
            for (format in Format.entries) {
                val name = (format.unreal + "\u0000").toByteArray()
                var at = -1
                while (true) {
                    at = indexOf(head, name, at + 1)
                    if (at < 0) break
                    if (at < 16 || at + name.size + 12 > head.size) continue
                    val width = b.getInt(at - 16)
                    val height = b.getInt(at - 12)
                    val slices = b.getInt(at - 8)
                    val levels = b.getInt(at + name.size + 4)
                    if (b.getInt(at - 4) != name.size || slices != 1 || levels != 1) continue
                    if (width !in 1..16384 || height !in 1..16384 || b.getInt(at + name.size) != 0) continue
                    val texture = UnrealTexture(width, height, format, at + name.size + 12)
                    // Exactly the pixels and a fixed ending: then nothing else depends on them.
                    if (texture.start.toLong() + texture.size + TRAILER == length) return texture
                }
            }
            return null
        }

        private fun indexOf(data: ByteArray, what: ByteArray, from: Int): Int {
            for (i in from..data.size - what.size) if (what.indices.all { data[i + it] == what[it] }) return i
            return -1
        }

        internal fun expand(color: Int): Int {
            val r = color ushr 11
            val g = color ushr 5 and 63
            val b = color and 31
            return ((r shl 3 or (r shr 2)) shl 16) or ((g shl 2 or (g shr 4)) shl 8) or (b shl 3 or (b shr 2))
        }

        internal fun alphaSteps(a: Int, b: Int) = IntArray(8) {
            when {
                it == 0 -> a
                it == 1 -> b
                a > b -> ((8 - it) * a + (it - 1) * b) / 7
                it == 6 -> 0
                it == 7 -> 255
                else -> ((6 - it) * a + (it - 1) * b) / 5
            }
        }
    }
}

/** Compresses blocks of 4 x 4 pixels: two colours each, and for every pixel a mix of them. */
internal class BlockEncoder {
    val pixels = IntArray(16)
    private val palette = IntArray(12)
    private val channels = FloatArray(48)
    private val choice = IntArray(16)

    fun alpha(out: ByteArray, at: Int) {
        val high = pixels.maxOf { it ushr 24 }
        val low = pixels.minOf { it ushr 24 }
        val steps = UnrealTexture.alphaSteps(high, low)
        var bits = 0L
        for (i in 0 until 16) {
            val alpha = pixels[i] ushr 24
            var best = 0
            for (k in 1 until 8) if (kotlin.math.abs(steps[k] - alpha) < kotlin.math.abs(steps[best] - alpha)) best = k
            bits = bits or (best.toLong() shl (3 * i))
        }
        out[at] = high.toByte()
        out[at + 1] = low.toByte()
        for (i in 0 until 6) out[at + 2 + i] = (bits ushr (8 * i)).toByte()
    }

    fun color(out: ByteArray, at: Int) {
        val mean = FloatArray(3)
        for (i in 0 until 16) for (c in 0 until 3) {
            channels[i * 3 + c] = (pixels[i] ushr (16 - 8 * c) and 0xff).toFloat()
            mean[c] += channels[i * 3 + c] / 16
        }
        // The line through the block's colours along which they differ most.
        val spread = FloatArray(6)
        for (i in 0 until 16) {
            val r = channels[i * 3] - mean[0]
            val g = channels[i * 3 + 1] - mean[1]
            val b = channels[i * 3 + 2] - mean[2]
            spread[0] += r * r; spread[1] += r * g; spread[2] += r * b
            spread[3] += g * g; spread[4] += g * b; spread[5] += b * b
        }
        var x = spread[0] + spread[1] + spread[2]
        var y = spread[1] + spread[3] + spread[4]
        var z = spread[2] + spread[4] + spread[5]
        if (x * x + y * y + z * z < 1e-6f) { x = spread[0]; y = spread[3]; z = spread[5] }
        repeat(4) {
            val nx = x * spread[0] + y * spread[1] + z * spread[2]
            val ny = x * spread[1] + y * spread[3] + z * spread[4]
            val nz = x * spread[2] + y * spread[4] + z * spread[5]
            val scale = max(max(kotlin.math.abs(nx), kotlin.math.abs(ny)), kotlin.math.abs(nz))
            if (scale > 1e-6f) { x = nx / scale; y = ny / scale; z = nz / scale }
        }
        var least = Float.MAX_VALUE
        var most = -Float.MAX_VALUE
        var first = 0
        var last = 0
        for (i in 0 until 16) {
            val along = channels[i * 3] * x + channels[i * 3 + 1] * y + channels[i * 3 + 2] * z
            if (along < least) { least = along; first = i }
            if (along > most) { most = along; last = i }
        }
        var a = pack(channels[last * 3], channels[last * 3 + 1], channels[last * 3 + 2])
        var b = pack(channels[first * 3], channels[first * 3 + 1], channels[first * 3 + 2])
        var error = choose(a, b)
        var bits = bits()
        // With the mixes known, the two colours that fit them best can be worked out.
        for (round in 0 until 2) {
            if (error == 0) break
            val better = fit() ?: break
            val newError = choose(better.first, better.second)
            if (newError >= error) break
            a = better.first
            b = better.second
            error = newError
            bits = bits()
        }
        if (a < b) {
            // The larger one comes first; otherwise the block means something else.
            a = b.also { b = a }
            bits = bits xor 0x55555555
        } else if (a == b) {
            bits = 0
        }
        out[at] = a.toByte()
        out[at + 1] = (a ushr 8).toByte()
        out[at + 2] = b.toByte()
        out[at + 3] = (b ushr 8).toByte()
        for (i in 0 until 4) out[at + 4 + i] = (bits ushr (8 * i)).toByte()
    }

    private fun bits(): Int = (0 until 16).fold(0) { bits, i -> bits or (choice[i] shl (2 * i)) }

    private fun pack(r: Float, g: Float, b: Float): Int {
        fun part(value: Float, most: Int) = (value.coerceIn(0f, 255f) * most / 255 + 0.5f).toInt()
        return (part(r, 31) shl 11) or (part(g, 63) shl 5) or part(b, 31)
    }

    /** Gives every pixel the closest mix of the two colours and returns how far off they are. */
    private fun choose(a: Int, b: Int): Int {
        val from = UnrealTexture.expand(a)
        val to = UnrealTexture.expand(b)
        for (c in 0 until 3) {
            val p = from ushr (16 - 8 * c) and 0xff
            val q = to ushr (16 - 8 * c) and 0xff
            palette[c] = p
            palette[3 + c] = q
            palette[6 + c] = (2 * p + q) / 3
            palette[9 + c] = (p + 2 * q) / 3
        }
        var total = 0
        for (i in 0 until 16) {
            var best = Int.MAX_VALUE
            for (k in 0 until 4) {
                val r = (pixels[i] ushr 16 and 0xff) - palette[k * 3]
                val g = (pixels[i] ushr 8 and 0xff) - palette[k * 3 + 1]
                val bl = (pixels[i] and 0xff) - palette[k * 3 + 2]
                val distance = r * r + g * g + bl * bl
                if (distance < best) { best = distance; choice[i] = k }
            }
            total += best
        }
        return total
    }

    private fun fit(): Pair<Int, Int>? {
        var aa = 0f
        var ab = 0f
        var bb = 0f
        val ax = FloatArray(3)
        val bx = FloatArray(3)
        for (i in 0 until 16) {
            val a = SHARE[choice[i]]
            val b = 1 - a
            aa += a * a; ab += a * b; bb += b * b
            for (c in 0 until 3) { ax[c] += a * channels[i * 3 + c]; bx[c] += b * channels[i * 3 + c] }
        }
        val scale = aa * bb - ab * ab
        if (scale < 1e-4f) return null
        fun first(c: Int) = (ax[c] * bb - bx[c] * ab) / scale
        fun second(c: Int) = (bx[c] * aa - ax[c] * ab) / scale
        return pack(first(0), first(1), first(2)) to pack(second(0), second(1), second(2))
    }

    private companion object {
        /** How much of the first colour is in each mix. */
        val SHARE = floatArrayOf(1f, 0f, 2f / 3, 1f / 3)
    }
}
