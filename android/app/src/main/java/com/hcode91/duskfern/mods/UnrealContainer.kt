// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.mods

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Thrown when the game's files are of a kind that image mods cannot change. */
class UnsupportedGameException(message: String) : IOException(message)

/** An id of 12 bytes: the package it belongs to, and in the last byte what it holds. */
class ChunkId(val bytes: ByteArray) {
    val packageId: Long get() = le(bytes).getLong(0)
    val type: Int get() = bytes[11].toInt()

    override fun equals(other: Any?) = other is ChunkId && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()

    companion object {
        const val PACKAGE = 1
        const val CONTAINER_HEADER = 6

        fun containerHeader(containerId: Long) = ChunkId(
            le(ByteArray(12)).putLong(0, containerId).put(11, CONTAINER_HEADER.toByte()).array(),
        )
    }
}

internal fun le(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

/**
 * One of Unreal Engine's containers: a .utoc file, which lists what is in it, and a .ucas file with
 * the contents. Only what is stored without compression or encryption can be read.
 */
class UnrealContainer(val toc: File) : AutoCloseable {
    val contents = File(toc.path.dropLast(5) + ".ucas")

    /** Path inside the game to the number of its chunk. */
    val files: Map<String, Int>
    val ids: List<ChunkId>
    val containerId: Long
    val version: Int

    private class Block(val offset: Long, val stored: Int, val size: Int, val method: Int)

    private val lengths: LongArray
    private val offsets: LongArray
    private val blocks: List<Block>
    private val blockSize: Int
    private val file: RandomAccessFile

    init {
        val b = le(toc.readBytes())
        if (b.limit() < HEADER_SIZE || !MAGIC.indices.all { b.get(it) == MAGIC[it] }) throw IOException("${toc.name} is damaged")
        version = b.get(16).toInt()
        val headerSize = b.getInt(20)
        val count = b.getInt(24)
        val blockCount = b.getInt(28)
        val methodCount = b.getInt(36)
        val methodLength = b.getInt(40)
        blockSize = b.getInt(44)
        val directorySize = b.getInt(48)
        val partitions = b.getInt(52)
        containerId = b.getLong(56)
        val flags = b.get(80).toInt()
        // Versions 7 and 8 only store other hashes, at the end of the file, which are not used here.
        if (version !in 4..8 || b.getInt(32) != 12 || partitions > 1) {
            throw UnsupportedGameException("Unreal container version $version")
        }
        if (flags and (FLAG_ENCRYPTED or FLAG_SIGNED) != 0) throw UnsupportedGameException("protected files")
        var at = headerSize
        ids = List(count) { i -> ChunkId(ByteArray(12) { b.get(at + i * 12 + it) }) }
        at += count * 12
        fun big(position: Int) = (0 until 5).fold(0L) { value, i -> (value shl 8) or (b.get(position + i).toLong() and 0xff) }
        offsets = LongArray(count) { big(at + it * 10) }
        lengths = LongArray(count) { big(at + it * 10 + 5) }
        at += count * 10 + b.getInt(84) * 4
        if (version >= 5) at += b.getInt(96) * 4
        fun small(position: Int, size: Int) = (0 until size).fold(0L) { value, i -> value or ((b.get(position + i).toLong() and 0xff) shl (8 * i)) }
        blocks = List(blockCount) {
            val p = at + it * 12
            Block(small(p, 5), small(p + 5, 3).toInt(), small(p + 8, 3).toInt(), b.get(p + 11).toInt())
        }
        at += blockCount * 12 + methodCount * methodLength
        files = if (directorySize > 0) readDirectory(b, at) else emptyMap()
        file = RandomAccessFile(contents, "r")
    }

    fun length(chunk: Int): Long = lengths[chunk]

    /** Where a chunk starts in the .ucas file, or null if it is not stored in one plain piece. */
    fun position(chunk: Int): Long? {
        val first = (offsets[chunk] / blockSize).toInt()
        val last = ((offsets[chunk] + maxOf(lengths[chunk], 1) - 1) / blockSize).toInt()
        if (offsets[chunk] % blockSize != 0L || last >= blocks.size) return null
        for (i in first..last) {
            val block = blocks[i]
            if (block.method != 0 || block.stored != block.size) return null
            if (block.offset != blocks[first].offset + (i - first).toLong() * blockSize) return null
        }
        return blocks[first].offset
    }

    fun read(chunk: Int, from: Long = 0, size: Int = lengths[chunk].toInt()): ByteArray {
        val start = position(chunk) ?: throw UnsupportedGameException("compressed files")
        if (from < 0 || from + size > lengths[chunk]) throw IOException("read past the end")
        val out = ByteArray(size)
        synchronized(file) {
            file.seek(start + from)
            file.readFully(out)
        }
        return out
    }

    /** Copies part of a chunk without holding it all in memory. */
    fun copy(chunk: Int, from: Long, size: Long, to: (ByteArray, Int) -> Unit) {
        var done = 0L
        while (done < size) {
            val part = read(chunk, from + done, minOf(1L shl 20, size - done).toInt())
            to(part, part.size)
            done += part.size
        }
    }

    /**
     * What the container's header says about each package: the packages it needs, and its shaders.
     * A mod has to repeat it for the packages it replaces.
     */
    fun packageEntries(): Map<Long, PackageEntry> {
        val chunk = ids.indexOfFirst { it.type == ChunkId.CONTAINER_HEADER }
        if (chunk < 0) throw UnsupportedGameException("no container header")
        val b = le(read(chunk))
        if (b.getInt(0) != HEADER_MAGIC || b.getInt(4) !in HEADER_VERSION..HEADER_VERSION_LATEST) {
            throw UnsupportedGameException("container header version ${b.getInt(4)}")
        }
        val count = b.getInt(16)
        val entries = 20 + count * 8 + 4
        fun list(field: Int, itemSize: Int): ByteArray {
            val start = field + b.getInt(field + 4)
            return ByteArray(b.getInt(field) * itemSize) { b.get(start + it) }
        }
        return (0 until count).associate {
            val entry = entries + it * PackageEntry.SIZE
            b.getLong(20 + it * 8) to PackageEntry(list(entry, 8), list(entry + 8, 20))
        }
    }

    override fun close() = file.close()

    private fun readDirectory(b: ByteBuffer, start: Int): Map<String, Int> {
        var at = start
        fun int() = b.getInt(at).also { at += 4 }
        fun text(): String {
            val length = int()
            val bytes = ByteArray(if (length < 0) -length * 2 else length) { b.get(at + it) }
            at += bytes.size
            return String(bytes, if (length < 0) Charsets.UTF_16LE else Charsets.UTF_8).trimEnd('\u0000')
        }
        fun table(columns: Int) = List(int()) { IntArray(columns) { int() } }
        val mount = text()
        val folders = table(4)
        val entries = table(3)
        val names = List(int()) { text() }
        val result = LinkedHashMap<String, Int>()
        val open = ArrayDeque(listOf(0 to mount))
        while (open.isNotEmpty()) {
            val (first, parent) = open.removeLast()
            var folder = first
            while (folder != NONE) {
                val (name, child, next, file) = folders[folder]
                val path = if (name == NONE) parent else parent + names[name] + "/"
                var entry = file
                while (entry != NONE) {
                    result[path + names[entries[entry][0]]] = entries[entry][2]
                    entry = entries[entry][1]
                }
                if (child != NONE) open.add(child to path)
                folder = next
            }
        }
        return result
    }

    companion object {
        internal val MAGIC = "-==--==--==--==-".toByteArray()
        internal const val HEADER_SIZE = 144
        internal const val HEADER_MAGIC = 0x496f436e
        internal const val HEADER_VERSION = 3

        /** Differs only in a list of soft references after everything that is read here. */
        private const val HEADER_VERSION_LATEST = 4
        internal const val NONE = -1
        private const val FLAG_ENCRYPTED = 2
        private const val FLAG_SIGNED = 4
    }
}

/** The needed packages (8 bytes each) and shader maps (20 bytes each) of one package. */
class PackageEntry(val imports: ByteArray, val shaders: ByteArray) {
    companion object {
        const val SIZE = 16
    }
}
