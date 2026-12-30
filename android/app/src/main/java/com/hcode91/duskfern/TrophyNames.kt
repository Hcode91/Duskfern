// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import android.content.Context
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Trophy names, descriptions and grades from lists instead of from the game, where they are
 * encrypted: the lists that come with the app (assets/trophy_names) and the player's own, in a
 * trophy_names folder beside the games. [readLists] returns the files' text, the player's first.
 */
class TrophyNames(private val readLists: () -> List<String>) {
    /** [dlc] is the name of the DLC a trophy belongs to, or empty for the game's own ones. */
    class Entry(val name: String, val detail: String, val grade: TrophyGrade, val hidden: Boolean, val dlc: String = "")

    private class GameList(val title: String, val titleIds: List<String>, val npId: String, val entries: Map<Int, Entry>) {
        /**
         * Whether the list has the names of all trophies in [ids]. It may have more: those of DLC that the
         * game's version doesn't have yet or, in the set's [own] list, any that an update brought.
         */
        fun fits(ids: Set<Int>, own: Boolean) = ids.isNotEmpty() && entries.keys.containsAll(ids) &&
            (own || entries.all { (id, entry) -> id in ids || entry.dlc.isNotEmpty() })
    }

    // Read on first use, off the main thread like everything else that loads trophies.
    private val lists by lazy { readLists().mapNotNull { text -> runCatching { parse(text) }.getOrNull() } }

    /**
     * The lists that may be of a set, the best first: made for that set, for the title ID or, as other
     * regions have other IDs, for the title.
     */
    private fun candidates(npId: String, titleId: String, title: String): List<GameList> {
        val others = lists.filter { it.npId.isEmpty() }
        val byId = others.filter { list -> list.titleIds.any { it.equals(titleId, ignoreCase = true) } }
        val byTitle = others.filter { plain(it.title).isNotEmpty() && plain(it.title) == plain(title) }
        return (lists.filter { it.npId == npId } + byId + byTitle).distinct()
    }

    /** The names for the trophies [ids] of a set. A list must fit, so that no trophy gets another one's name. */
    fun find(npId: String, titleId: String, title: String, ids: Set<Int>): Map<Int, Entry>? =
        candidates(npId, titleId, title).firstOrNull { it.fits(ids, own = it.npId == npId) }?.entries

    /**
     * The same lists for the core, which needs the grades and the platinum's trophies to unlock it at the
     * right time. It chooses the one that fits, as it may find new trophies in the game first.
     */
    fun forCore(npId: String, titleId: String, title: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<lists>\n")
        for (list in candidates(npId, titleId, title)) {
            append("<list own=\"${if (list.npId == npId) 1 else 0}\">\n")
            val platinum = list.entries.entries.firstOrNull { it.value.grade == TrophyGrade.Platinum }?.key ?: -1
            for ((id, entry) in list.entries) {
                val needed = platinum >= 0 && id != platinum && entry.dlc.isEmpty()
                append("<trophy id=\"$id\" ttype=\"${entry.grade.letter.ifEmpty { "U" }}\" pid=\"${if (needed) platinum else -1}\"")
                append(" dlc=\"${if (entry.dlc.isEmpty()) 0 else 1}\" name=\"${escape(entry.name)}\" detail=\"${escape(entry.detail)}\"/>\n")
            }
            append("</list>\n")
        }
        append("</lists>\n")
    }

    companion object {
        val None = TrophyNames { emptyList() }

        fun of(context: Context): TrophyNames = TrophyNames {
            val own = File(Settings(context).libraryPath, FOLDER).listFiles().orEmpty()
                .filter { it.extension.equals("json", ignoreCase = true) }.sortedBy { it.name }
                .mapNotNull { runCatching { it.readText() }.getOrNull() }
            val shipped = context.assets.list(FOLDER).orEmpty().map { name ->
                context.assets.open("$FOLDER/$name").bufferedReader().use { it.readText() }
            }
            own + shipped
        }

        /**
         * Saves [entries] as the player's list for a game, in the trophy_names folder of [library].
         * A list saved before is kept beside it, with .old at the end of its name.
         */
        fun save(library: File, titleId: String, title: String, npId: String, entries: Map<Int, Entry>) {
            val folder = File(library, FOLDER)
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("${folder.path} can't be created")
            val json = JSONObject()
                .put("title", title)
                .put("title_ids", JSONArray(listOf(titleId)))
                .put("np_id", npId)
                .put("trophies", JSONArray(entries.toSortedMap().map { (id, entry) ->
                    JSONObject().put("id", id).put("name", entry.name).put("grade", entry.grade.letter)
                        .put("detail", entry.detail).put("hidden", entry.hidden).put("dlc", entry.dlc)
                }))
            val file = File(folder, "+${titleId}_$npId.json".replace(Regex("[^+A-Za-z0-9._-]"), "_"))
            val temp = File(file.path + ".tmp")
            temp.writeText(json.toString(2))
            if (file.exists()) file.renameTo(File(file.path + ".old"))
            if (!temp.renameTo(file)) throw IOException("${file.path} can't be written")
        }

        private const val FOLDER = "trophy_names"

        /** Letters and digits only: titles differ in ™, punctuation and capitals. */
        private fun plain(title: String) = title.lowercase().filter { it.isLetterOrDigit() }

        private fun escape(text: String) = buildString {
            for (c in text) when {
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '"' -> append("&quot;")
                c < ' ' -> append(' ')
                else -> append(c)
            }
        }

        private fun parse(text: String): GameList {
            val json = JSONObject(text)
            val ids = json.optJSONArray("title_ids")
            val trophies = json.getJSONArray("trophies")
            return GameList(
                title = json.optString("title"),
                titleIds = (0 until (ids?.length() ?: 0)).map { ids!!.getString(it) },
                npId = json.optString("np_id"),
                entries = (0 until trophies.length()).map { trophies.getJSONObject(it) }.associate {
                    it.getInt("id") to Entry(
                        name = it.getString("name"),
                        detail = it.optString("detail"),
                        grade = TrophyGrade.of(it.optString("grade")),
                        hidden = it.optBoolean("hidden"),
                        dlc = it.optString("dlc"),
                    )
                },
            )
        }
    }
}
