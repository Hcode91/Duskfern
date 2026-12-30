// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.mods

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Writes a mod that Unreal Engine loads on top of a game: a .utoc and a .ucas file with the changed
 * packages, and the .pak file the engine looks for first. The name must end in "_p", which is how the
 * engine knows that it replaces parts of the game.
 */
class UnrealModWriter(private val folder: File, private val name: String) {
    private class Chunk(val path: String?, val id: ChunkId, val offset: Long, val length: Long, val hash: ByteArray)
    private class Block(val offset: Long, val size: Int)

    private val files = listOf("ucas", "pak", "utoc")
    private fun finished(kind: String) = File(folder, "$name.$kind")
    private fun part(kind: String) = File(folder, "$name.$kind.part")

    private val chunks = mutableListOf<Chunk>()
    private val blocks = mutableListOf<Block>()
    private var stored = 0L
    private var logical = 0L
    private lateinit var out: OutputStream

    /** Containers and packages are known by hashes; for a mod's own container any number will do. */
    private val containerId = le(MessageDigest.getInstance("SHA-1").digest(name.toByteArray())).getLong(0)

    /**
     * Calls [content] to add every package, then puts the new files in place of any earlier ones.
     * If anything fails, the earlier mod stays as it was.
     */
    fun write(entries: Map<Long, PackageEntry>, content: UnrealModWriter.() -> Unit) {
        folder.mkdirs()
        try {
            out = part("ucas").outputStream().buffered(1 shl 20)
            out.use {
                content()
                if (chunks.isEmpty()) throw IOException("the mod is empty")
                val header = containerHeader(entries)
                add(null, ChunkId.containerHeader(containerId)) { it(header, header.size) }
            }
            part("utoc").writeBytes(tableOfContents())
            part("pak").writeBytes(pak())
            // Without its .utoc the game ignores the rest, so that goes first and comes back last.
            finished("utoc").delete()
            for (kind in files) {
                finished(kind).delete()
                if (!part(kind).renameTo(finished(kind))) throw IOException("could not write ${finished(kind).name}")
            }
        } finally {
            files.forEach { part(it).delete() }
        }
    }

    /** Takes the mod away. */
    fun remove() = files.reversed().forEach { finished(it).delete() }

    /** Adds a file. [data] is given a function that takes the next bytes of it. */
    fun add(path: String?, id: ChunkId, data: ((ByteArray, Int) -> Unit) -> Unit) {
        val hash = Blake3()
        val block = ByteArray(BLOCK)
        var filled = 0
        var length = 0L
        fun flush() {
            if (filled == 0) return
            blocks += Block(stored, filled)
            out.write(block, 0, filled)
            val padding = -filled and 15
            out.write(ByteArray(padding))
            stored += filled + padding
            filled = 0
        }
        data { bytes, size ->
            hash.update(bytes, size)
            length += size
            var from = 0
            while (from < size) {
                val take = minOf(BLOCK - filled, size - from)
                System.arraycopy(bytes, from, block, filled, take)
                filled += take
                from += take
                if (filled == BLOCK) flush()
            }
        }
        flush()
        chunks += Chunk(path, id, logical, length, hash.digest())
        logical += (length + BLOCK - 1) / BLOCK * BLOCK
    }

    private fun containerHeader(entries: Map<Long, PackageEntry>): ByteArray {
        // The engine finds a package by its number in this sorted list.
        val packages = chunks.filter { it.id.type == ChunkId.PACKAGE }.map { it.id.packageId }
            .distinct().sortedWith { a, b -> java.lang.Long.compareUnsigned(a, b) }
        val table = le(ByteArray(packages.size * PackageEntry.SIZE))
        val lists = Bytes()
        packages.forEachIndexed { i, id ->
            val entry = entries[id] ?: throw IOException("package not found")
            for ((field, list, itemSize) in listOf(Triple(0, entry.imports, 8), Triple(8, entry.shaders, 20))) {
                if (list.isEmpty()) continue
                val at = i * PackageEntry.SIZE + field
                table.putInt(at, list.size / itemSize)
                table.putInt(at + 4, table.capacity() + lists.size - at)
                lists.bytes(list)
            }
        }
        return Bytes().apply {
            int(UnrealContainer.HEADER_MAGIC).int(UnrealContainer.HEADER_VERSION).long(containerId)
            int(packages.size)
            packages.forEach { long(it) }
            int(table.capacity() + lists.size).bytes(table.array()).bytes(lists.toByteArray())
            // No optional packages, and nothing translated or redirected.
            repeat(5) { int(0) }
        }.toByteArray()
    }

    private fun tableOfContents(): ByteArray {
        // The engine finds a file through a bucket. With one file in each, it just names the file.
        val buckets = generateSequence(chunks.size) { it + 1 }
            .first { size -> chunks.map { bucket(it.id, size) }.toSet().size == chunks.size }
        val seeds = IntArray(buckets)
        chunks.forEachIndexed { i, chunk -> seeds[bucket(chunk.id, buckets)] = -i - 1 }
        val directory = directory()
        return Bytes().apply {
            bytes(UnrealContainer.MAGIC).int(VERSION).int(UnrealContainer.HEADER_SIZE)
            int(chunks.size).int(blocks.size).int(12).int(0).int(32).int(BLOCK).int(directory.size).int(1)
            long(containerId).long(0).long(0).int(FLAG_INDEXED).int(buckets).long(-1)
            bytes(ByteArray(UnrealContainer.HEADER_SIZE - size))
            chunks.forEach { bytes(it.id.bytes) }
            chunks.forEach { big5(it.offset).big5(it.length) }
            seeds.forEach { int(it) }
            blocks.forEach { little(it.offset, 5).little(it.size.toLong(), 3).little(it.size.toLong(), 3).little(0, 1) }
            bytes(directory)
            chunks.forEach { bytes(it.hash.copyOf(20)).bytes(ByteArray(13)) }
        }.toByteArray()
    }

    private fun bucket(id: ChunkId, count: Int): Int {
        var hash = FNV_START
        for (byte in id.bytes) hash = (hash * FNV_PRIME) xor (byte.toLong() and 0xff)
        return java.lang.Long.remainderUnsigned(hash, count.toLong()).toInt()
    }

    private fun directory(): ByteArray {
        val names = LinkedHashMap<String, Int>()
        fun name(text: String) = names.getOrPut(text) { names.size }
        val none = UnrealContainer.NONE
        val folders = mutableListOf(intArrayOf(none, none, none, none))
        val known = hashMapOf("" to 0)
        val entries = mutableListOf<IntArray>()
        chunks.forEachIndexed { i, chunk ->
            val parts = (chunk.path ?: return@forEachIndexed).removePrefix(MOUNT).split('/')
            var path = ""
            var at = 0
            for (part in parts.dropLast(1)) {
                path += "$part/"
                at = known.getOrPut(path) {
                    folders += intArrayOf(name(part), none, folders[at][1], none)
                    folders[at][1] = folders.size - 1
                    folders.size - 1
                }
            }
            entries += intArrayOf(name(parts.last()), folders[at][3], i)
            folders[at][3] = entries.size - 1
        }
        return Bytes().apply {
            text(MOUNT)
            int(folders.size)
            folders.forEach { row -> row.forEach { int(it) } }
            int(entries.size)
            entries.forEach { row -> row.forEach { int(it) } }
            int(names.size)
            names.keys.forEach { text(it) }
        }.toByteArray()
    }

    /** A .pak file with one small text file in it. */
    private fun pak(): ByteArray {
        val folder = "GameTemplate/Content/Mods/"
        val file = "$name.txt"
        val text = "Made with Duskfern\r\n".toByteArray()
        fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes)
        val seed = 0x44555346L
        var hash = FNV_START + seed
        for (byte in (folder + file).lowercase().toByteArray(Charsets.UTF_16LE)) {
            hash = (hash xor (byte.toLong() and 0xff)) * FNV_PRIME
        }
        val data = Bytes().long(0).long(text.size.toLong()).long(text.size.toLong()).int(0)
            .bytes(sha(text)).bytes(ByteArray(5)).bytes(text).toByteArray()
        val entry = Bytes().int(0xe0000000.toInt()).int(0).int(text.size).toByteArray()
        val byHash = Bytes().int(1).long(hash).int(0).int(1).text(folder).int(1).text(file).int(0).toByteArray()
        val parents = folder.dropLast(1).split('/').runningFold("") { path, part -> "$path$part/" }.drop(1)
        val byFolder = Bytes().int(parents.size + 1).text("/").int(0).apply {
            for (path in parents) if (path == folder) text(path).int(1).text(file).int(0) else text(path).int(0)
        }.toByteArray()
        val indexSize = Bytes().text(MOUNT).size + 12 + 2 * 40 + 4 + entry.size + 4
        val afterIndex = (data.size + indexSize).toLong()
        val index = Bytes().text(MOUNT).int(1).long(seed)
            .int(1).long(afterIndex).long(byHash.size.toLong()).bytes(sha(byHash))
            .int(1).long(afterIndex + byHash.size).long(byFolder.size.toLong()).bytes(sha(byFolder))
            .int(entry.size).bytes(entry).int(0).toByteArray()
        check(index.size == indexSize)
        return Bytes().bytes(data).bytes(index).bytes(byHash).bytes(byFolder)
            .bytes(ByteArray(17)).int(PAK_MAGIC).int(PAK_VERSION).long(data.size.toLong()).long(index.size.toLong())
            .bytes(sha(index)).bytes(ByteArray(5 * 32)).toByteArray()
    }

    private companion object {
        const val BLOCK = 65536
        const val VERSION = 6
        const val FLAG_INDEXED = 8
        const val MOUNT = "../../../"
        const val FNV_START = -0x340d631b7bdddcdbL
        const val FNV_PRIME = 0x100000001b3L
        const val PAK_MAGIC = 0x5A6F12E1
        const val PAK_VERSION = 11
    }
}

/** Builds little-endian data. */
internal class Bytes {
    private val out = java.io.ByteArrayOutputStream()
    val size: Int get() = out.size()

    fun bytes(value: ByteArray) = apply { out.write(value, 0, value.size) }
    fun little(value: Long, size: Int) = apply { repeat(size) { out.write((value ushr (8 * it)).toInt()) } }
    fun big5(value: Long) = apply { for (i in 4 downTo 0) out.write((value ushr (8 * i)).toInt()) }
    fun int(value: Int) = little(value.toLong(), 4)
    fun long(value: Long) = little(value, 8)
    fun text(value: String) = value.toByteArray().let { int(it.size + 1).bytes(it).little(0, 1) }
    fun toByteArray(): ByteArray = out.toByteArray()
}
