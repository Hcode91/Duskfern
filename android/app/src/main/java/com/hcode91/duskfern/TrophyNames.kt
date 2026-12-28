// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * Trophy names, descriptions and grades from lists instead of from the game, where they are
 * encrypted: the lists that come with the app (assets/trophy_names) and the player's own, in a
 * trophy_names folder beside the games. [readLists] returns the files' text, the player's first.
 */
class TrophyNames(private val readLists: () -> List<String>) {
    class Entry(val name: String, val detail: String, val grade: TrophyGrade, val hidden: Boolean)

    private class GameList(val title: String, val titleIds: List<String>, val entries: Map<Int, Entry>)

    // Read on first use, off the main thread like everything else that loads trophies.
    private val lists by lazy { readLists().mapNotNull { text -> runCatching { parse(text) }.getOrNull() } }

    /**
     * The list for a game, found by title ID or else by title, as other regions have other IDs. A
     * list must have exactly the game's trophies, so that no trophy gets another one's name.
     */
    fun find(titleId: String, title: String, ids: Set<Int>): Map<Int, Entry>? {
        val fitting = lists.filter { it.entries.keys == ids }
        return (fitting.firstOrNull { list -> list.titleIds.any { it.equals(titleId, ignoreCase = true) } }
            ?: fitting.firstOrNull { plain(it.title).isNotEmpty() && plain(it.title) == plain(title) })?.entries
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

        private const val FOLDER = "trophy_names"

        /** Letters and digits only: titles differ in ™, punctuation and capitals. */
        private fun plain(title: String) = title.lowercase().filter { it.isLetterOrDigit() }

        private fun parse(text: String): GameList {
            val json = JSONObject(text)
            val ids = json.optJSONArray("title_ids")
            val trophies = json.getJSONArray("trophies")
            return GameList(
                title = json.optString("title"),
                titleIds = (0 until (ids?.length() ?: 0)).map { ids!!.getString(it) },
                entries = (0 until trophies.length()).map { trophies.getJSONObject(it) }.associate {
                    it.getInt("id") to Entry(
                        name = it.getString("name"),
                        detail = it.optString("detail"),
                        grade = TrophyGrade.of(it.optString("grade")),
                        hidden = it.optBoolean("hidden"),
                    )
                },
            )
        }
    }
}
