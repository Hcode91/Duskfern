// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.mods

/** The BLAKE3 hash, which Unreal Engine keeps of every file in a container. */
class Blake3 {
    private val block = IntArray(16)
    private val chunkBytes = ByteArray(CHUNK)
    private var filled = 0
    private var chunk = 0L
    private val stack = ArrayDeque<IntArray>()

    fun update(bytes: ByteArray, size: Int = bytes.size) {
        var from = 0
        while (from < size) {
            // The last chunk is handled differently, so a full one waits until there is more.
            if (filled == CHUNK) {
                push(chunkValue(root = false), ++chunk)
                filled = 0
            }
            val take = minOf(CHUNK - filled, size - from)
            System.arraycopy(bytes, from, chunkBytes, filled, take)
            filled += take
            from += take
        }
    }

    fun digest(): ByteArray {
        var value = chunkValue(root = stack.isEmpty())
        while (stack.isNotEmpty()) {
            val left = stack.removeLast()
            value = parent(left, value, root = stack.isEmpty())
        }
        return Bytes().apply { value.forEach { int(it) } }.toByteArray()
    }

    private fun push(value: IntArray, chunks: Long) {
        var merged = value
        var count = chunks
        while (count and 1L == 0L) {
            merged = parent(stack.removeLast(), merged, root = false)
            count = count shr 1
        }
        stack.addLast(merged)
    }

    private fun parent(left: IntArray, right: IntArray, root: Boolean): IntArray {
        left.copyInto(block, 0)
        right.copyInto(block, 8)
        return compress(IV, 0, 64, PARENT or if (root) ROOT else 0)
    }

    private fun chunkValue(root: Boolean): IntArray {
        var value = IV
        val blocks = maxOf(1, (filled + 63) / 64)
        for (i in 0 until blocks) {
            val size = minOf(64, filled - i * 64)
            for (word in 0 until 16) {
                var bits = 0
                for (k in 0 until 4) {
                    val at = word * 4 + k
                    if (at < size) bits = bits or ((chunkBytes[i * 64 + at].toInt() and 0xff) shl (8 * k))
                }
                block[word] = bits
            }
            val last = i == blocks - 1
            val flags = (if (i == 0) START else 0) or (if (last) END else 0) or (if (last && root) ROOT else 0)
            value = compress(value, chunk, size, flags)
        }
        return value
    }

    private val v = IntArray(16)

    private fun mix(a: Int, b: Int, c: Int, d: Int, x: Int, y: Int) {
        v[a] += v[b] + x
        v[d] = (v[d] xor v[a]).rotateRight(16)
        v[c] += v[d]
        v[b] = (v[b] xor v[c]).rotateRight(12)
        v[a] += v[b] + y
        v[d] = (v[d] xor v[a]).rotateRight(8)
        v[c] += v[d]
        v[b] = (v[b] xor v[c]).rotateRight(7)
    }

    private fun compress(value: IntArray, counter: Long, size: Int, flags: Int): IntArray {
        value.copyInto(v)
        IV.copyInto(v, 8, 0, 4)
        v[12] = counter.toInt()
        v[13] = (counter ushr 32).toInt()
        v[14] = size
        v[15] = flags
        for (order in ORDER) {
            mix(0, 4, 8, 12, block[order[0]], block[order[1]])
            mix(1, 5, 9, 13, block[order[2]], block[order[3]])
            mix(2, 6, 10, 14, block[order[4]], block[order[5]])
            mix(3, 7, 11, 15, block[order[6]], block[order[7]])
            mix(0, 5, 10, 15, block[order[8]], block[order[9]])
            mix(1, 6, 11, 12, block[order[10]], block[order[11]])
            mix(2, 7, 8, 13, block[order[12]], block[order[13]])
            mix(3, 4, 9, 14, block[order[14]], block[order[15]])
        }
        return IntArray(8) { v[it] xor v[it + 8] }
    }

    private companion object {
        const val CHUNK = 1024
        const val START = 1
        const val END = 2
        const val PARENT = 4
        const val ROOT = 8
        val IV = intArrayOf(
            0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(),
            0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19,
        )
        private val SHUFFLE = intArrayOf(2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8)

        /** The order of the words in each of the seven rounds. */
        val ORDER = generateSequence(IntArray(16) { it }) { last -> IntArray(16) { last[SHUFFLE[it]] } }.take(7).toList()
    }
}
