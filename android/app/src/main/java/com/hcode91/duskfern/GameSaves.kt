// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * One game's saves. The core keeps them in the app's private storage ([filesDir]), so backups go to
 * the "saves" folder of the main library folder, where the player can get at them.
 */
class GameSaves(filesDir: File, private val titleId: String, libraryPath: String) {
    private val saves = File(filesDir, "ps4/home/.local/share/shadPS4/home/1000/savedata/$titleId")
    private val backups = File(libraryPath, "saves")

    val hasSaves: Boolean
        get() = titleId.isNotBlank() && saves.walkTopDown().any { it.isFile }

    /** The newest backup of this game. */
    val latestBackup: File?
        get() = backups.listFiles { file -> file.isFile && namePattern.matches(file.name) }?.maxByOrNull { it.name }

    private val namePattern = Regex("""saves-${Regex.escape(titleId)}-\d{8}-\d{6}\.zip""")

    /** Copies the saves to a new backup and checks that everything is in it. */
    fun backUp(stamp: String): File {
        if (!hasSaves) throw IOException("no saves")
        backups.mkdirs()
        val target = File(backups, "saves-$titleId-$stamp.zip")
        if (target.exists()) throw IOException("${target.name} exists")
        val part = File(backups, "${target.name}.part")
        try {
            val files = saves.walkTopDown().filter { it.isFile }.toList()
            ZipOutputStream(part.outputStream().buffered()).use { zip ->
                for (file in files) {
                    zip.putNextEntry(ZipEntry(file.relativeTo(saves).invariantSeparatorsPath))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            ZipFile(part).use { zip ->
                for (file in files) {
                    val entry = zip.getEntry(file.relativeTo(saves).invariantSeparatorsPath)
                    val same = entry != null && zip.getInputStream(entry).use { it.readBytes() }.contentEquals(file.readBytes())
                    if (!same) throw IOException("the backup of ${file.name} is not complete")
                }
            }
            if (!part.renameTo(target)) throw IOException("could not name the backup")
        } finally {
            part.delete()
        }
        return target
    }

    /** Backs the saves up, then removes them so that the game starts anew. */
    fun startFresh(stamp: String): File {
        val backup = backUp(stamp)
        if (!saves.deleteRecursively()) throw IOException("could not remove the saves")
        return backup
    }

    /** Puts the saves of [backup] in place of the current ones, which are backed up first. */
    fun restore(backup: File, stamp: String) {
        val incoming = File(saves.parentFile, "$titleId.restore")
        incoming.deleteRecursively()
        try {
            ZipFile(backup).use { zip ->
                val root = incoming.canonicalPath + File.separator
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    val file = File(incoming, entry.name)
                    if (!file.canonicalPath.startsWith(root)) throw IOException("not a backup of saves")
                    file.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
                }
            }
            if (incoming.walkTopDown().none { it.isFile }) throw IOException("the backup is empty")
            if (hasSaves) startFresh(stamp) else saves.deleteRecursively()
            if (!incoming.renameTo(saves)) throw IOException("could not put the saves in place")
        } finally {
            incoming.deleteRecursively()
        }
    }
}
