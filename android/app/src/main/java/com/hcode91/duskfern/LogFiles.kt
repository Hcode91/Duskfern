// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import java.io.File

/** The logs the app has saved in the "logs" folder of the library folders. Never any other file. */
class LogFiles(libraryPaths: List<String>) {
    val files: List<File> = libraryPaths.flatMap { path ->
        File(path, "logs").listFiles { file -> file.isFile && isLog(file.name) }.orEmpty().toList()
    }.distinctBy { it.absolutePath }

    val bytes: Long = files.sumOf { it.length() }

    /** Deletes them and returns how many are gone. */
    fun delete(): Int = files.count { runCatching { it.delete() }.getOrDefault(false) }

    companion object {
        private val names = Regex("""(ps4-.+-|duskfern-|duskfern-crash-)\d{8}-\d{6}(\.txt|\.tombstone\.pb)""")

        fun isLog(name: String): Boolean = names.matches(name)
    }
}
