// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.mods

import java.io.File
import java.io.IOException

/** A picture of the game that can be replaced. */
class GameImage internal constructor(
    /** Where it is in the game, such as "../../../GameTemplate/Content/Images/T_Logo.uasset". */
    val path: String,
    val texture: UnrealTexture,
    internal val container: UnrealContainer,
    internal val chunk: Int,
) {
    val name: String = path.substringAfterLast('/').substringBeforeLast('.')
    /** The folder it is in, which groups the pictures: "Materials/Decals/Textures/Beach". */
    val folder: String = path.substringBeforeLast('/').removePrefix("../../../").substringAfter("/Content/", "")
    val isEngine: Boolean get() = path.startsWith("../../../Engine/")
    val width: Int get() = texture.width
    val height: Int get() = texture.height
}

/**
 * Replaces pictures in games made with Unreal Engine. The game's own files stay as they are: the new
 * pictures go into a small mod in the "-mods" folder beside the game, which the core and the engine
 * load on top. That mod is also the only record of what was changed.
 */
class ImageMods private constructor(
    gameDir: File,
    private val containers: List<UnrealContainer>,
    modFolder: File,
    /** Whether the pictures are those from before the game's update, whose files cannot be read. */
    val beforeUpdate: Boolean,
) : AutoCloseable {
    private val modsRoot = File(gameDir.parentFile, gameDir.name + "-mods")
    private val folder = modFolder
    private var mod: UnrealContainer? = null

    /** A picture in the mod: its chunk, and how it is stored there. */
    private class Replacement(val chunk: Int, val texture: UnrealTexture)

    private var replacements = emptyMap<GameImage, Replacement>()

    val images: List<GameImage>

    init {
        val found = LinkedHashMap<String, GameImage>()
        for (container in containers) {
            for ((path, chunk) in container.files) {
                if (!path.endsWith(".uasset") || container.ids[chunk].type != ChunkId.PACKAGE) continue
                if (container.position(chunk) == null) continue
                val length = container.length(chunk)
                val head = container.read(chunk, 0, minOf(length, UnrealTexture.HEAD.toLong()).toInt())
                val texture = UnrealTexture.find(head, length)
                // A later container replaces what an earlier one has.
                if (texture == null) found.remove(path) else found[path] = GameImage(path, texture, container, chunk)
            }
        }
        images = found.values.toList()
        openMod()
    }

    private fun openMod() {
        mod?.close()
        // A mod that cannot be read is replaced by the next change.
        mod = File(folder, "$MOD_NAME.utoc").takeIf { it.isFile }?.let { runCatching { UnrealContainer(it) }.getOrNull() }
        replacements = mod?.let { mod -> images.mapNotNull { image -> find(mod, image)?.let { image to it } }.toMap() }.orEmpty()
    }

    /**
     * What replaces a picture. It may have been made from another version of the game, in which what is
     * around the pixels differs, so only the picture itself has to be of the same kind.
     */
    private fun find(mod: UnrealContainer, image: GameImage): Replacement? {
        val chunk = mod.files[image.path] ?: return null
        if (mod.position(chunk) == null) return null
        val length = mod.length(chunk)
        val texture = UnrealTexture.find(mod.read(chunk, 0, minOf(length, UnrealTexture.HEAD.toLong()).toInt()), length) ?: return null
        val same = texture.width == image.width && texture.height == image.height && texture.format == image.texture.format
        return if (same) Replacement(chunk, texture) else null
    }

    @Synchronized
    fun isChanged(image: GameImage): Boolean = image in replacements

    val changedCount: Int get() = images.count(::isChanged)

    /**
     * The picture that shows the same scene in another shape: the small one ("T_Beach1_Rectangle" or
     * "T_Cowgirl1_Cover") of a full one ("T_Beach1"), or the other way round.
     */
    fun partner(image: GameImage): GameImage? {
        val name = image.name.lowercase()
        val ending = SMALL.firstOrNull { name.endsWith(it) }
        val others = if (ending != null) listOf(name.removeSuffix(ending)) else SMALL.map { name + it }
        return images.firstOrNull { it.folder == image.folder && it.name.lowercase() in others }
    }

    /** The picture as it is now, or as the game has it, no larger than [most] pixels a side. */
    @Synchronized
    fun preview(image: GameImage, most: Int, original: Boolean = false): Preview {
        val scale = minOf(1.0, most.toDouble() / maxOf(image.width, image.height))
        val width = (image.width * scale).toInt().coerceAtLeast(1)
        val height = (image.height * scale).toInt().coerceAtLeast(1)
        val changed = if (original) null else replacements[image]
        val pixels = (changed?.texture ?: image.texture).sample(width, height) { from, size ->
            if (changed != null) mod!!.read(changed.chunk, from.toLong(), size)
            else image.container.read(image.chunk, from.toLong(), size)
        }
        return Preview(width, height, pixels)
    }

    class Preview(val width: Int, val height: Int, val pixels: IntArray)

    /** Replaces pictures, or with null puts back the ones of the game. Everything else stays changed as it is. */
    @Synchronized
    fun change(changes: Map<GameImage, PixelRows?>) {
        val old = mod
        val kept = images.filter { it !in changes }.mapNotNull { image -> replacements[image]?.let { image to it } }
        val new = changes.mapNotNull { (image, pixels) -> pixels?.let { image to it } }
        val writer = UnrealModWriter(folder, MOD_NAME)
        if (kept.isEmpty() && new.isEmpty()) {
            old?.close()
            mod = null
            replacements = emptyMap()
            writer.remove()
            removeEmptyFolders()
            return
        }
        val used = (kept.map { it.first } + new.map { it.first }).map { it.container }.distinct()
        val entries = used.fold(emptyMap<Long, PackageEntry>()) { all, container -> all + container.packageEntries() }
        writer.write(entries) {
            // Every picture goes into the package as this version of the game has it.
            fun add(image: GameImage, pixels: ((ByteArray, Int) -> Unit) -> Unit) {
                val texture = image.texture
                val length = image.container.length(image.chunk).toInt()
                add(image.path, image.container.ids[image.chunk]) { out ->
                    out(image.container.read(image.chunk, 0, texture.start), texture.start)
                    pixels(out)
                    val end = texture.start + texture.size
                    out(image.container.read(image.chunk, end.toLong(), length - end), length - end)
                }
            }
            for ((image, earlier) in kept) {
                add(image) { old!!.copy(earlier.chunk, earlier.texture.start.toLong(), earlier.texture.size.toLong(), it) }
            }
            for ((image, pixels) in new) add(image) { image.texture.encode(pixels, it) }
        }
        openMod()
        val wrong = (kept.map { it.first } + new.map { it.first }).any { it !in replacements }
        if (wrong) throw IOException("the mod could not be read back")
    }

    /** Leaves no empty "-mods" folder behind, but never touches other mods in it. */
    private fun removeEmptyFolders() {
        var dir: File? = folder
        while (dir != null && dir.path.startsWith(modsRoot.path) && dir.list()?.isEmpty() == true) {
            dir.delete()
            dir = dir.parentFile
        }
    }

    @Synchronized
    override fun close() {
        mod?.close()
        containers.forEach { it.close() }
    }

    companion object {
        const val MOD_NAME = "duskfern-mods_p"

        /** How the names of small pictures end. */
        val SMALL = listOf("_rectangle", "_cover")

        /** The folders with the game's containers, such as "gametemplate/content/paks". */
        private fun pakFolders(root: File): List<File> = root.listFiles().orEmpty().filter { it.isDirectory }
            .mapNotNull { child(child(it, "content"), "paks") }

        private fun child(dir: File?, name: String) =
            dir?.listFiles().orEmpty().firstOrNull { it.isDirectory && it.name.equals(name, ignoreCase = true) }

        private fun containerFiles(root: File) = pakFolders(root).flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.name.endsWith(".utoc", ignoreCase = true) && !it.name.equals("global.utoc", ignoreCase = true) }

        /** Whether it is worth offering image mods for this game. */
        fun mayWork(gameDir: File): Boolean = containerFiles(gameDir).isNotEmpty()

        fun open(gameDir: File): ImageMods {
            // An update's files stand in for the game's files of the same name.
            val update = listOf("-UPDATE", "-patch").map { File(gameDir.parentFile, gameDir.name + it) }.firstOrNull { it.isDirectory }
            val files = LinkedHashMap<String, List<File>>()
            for (root in listOfNotNull(gameDir, update)) {
                for (file in containerFiles(root)) {
                    val path = file.relativeTo(root).path.lowercase()
                    files[path] = listOf(file) + files[path].orEmpty()
                }
            }
            if (files.isEmpty()) throw UnsupportedGameException("no Unreal Engine files")
            val patchesLast = files.entries.sortedWith(compareBy({ it.key.endsWith("_p.utoc") }, { it.key }))
            val containers = mutableListOf<UnrealContainer>()
            try {
                var beforeUpdate = false
                for ((_, versions) in patchesLast) {
                    // An update made with a later engine may use files this cannot read. That engine
                    // still accepts pictures in the form the game had them before.
                    containers += try {
                        UnrealContainer(versions.first())
                    } catch (e: UnsupportedGameException) {
                        if (versions.size == 1) throw e
                        beforeUpdate = true
                        UnrealContainer(versions.last())
                    }
                }
                val first = patchesLast.first().key.substringBeforeLast('/')
                val mods = File(File(gameDir.parentFile, gameDir.name + "-mods"), first)
                return ImageMods(gameDir, containers, mods, beforeUpdate)
            } catch (e: Exception) {
                containers.forEach { it.close() }
                throw e
            }
        }
    }
}
