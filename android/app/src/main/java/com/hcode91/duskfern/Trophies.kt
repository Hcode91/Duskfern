// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element

enum class TrophyGrade { Platinum, Gold, Silver, Bronze, Unknown }

data class Trophy(
    val id: Int,
    /** Empty when the set was read without a trophy key. */
    val name: String,
    val detail: String,
    val grade: TrophyGrade,
    val hidden: Boolean,
    /** When it was earned, in seconds since 1970; null while locked. */
    val earnedAt: Long?,
    val iconPath: String?,
)

/** One game's trophies ([npId], e.g. NPWR12345_00) with this player's progress. */
data class TrophySet(
    val npId: String,
    val iconPath: String?,
    val trophies: List<Trophy>,
    /** Only the pictures could be read: names and grades are encrypted and need a trophy key. */
    val picturesOnly: Boolean,
)

/** A game that has been started in the app, for the Trophies tab. */
data class TrophyGame(
    val titleId: String,
    val title: String,
    val iconPath: String?,
    val lastPlayed: Long,
    val sets: List<TrophySet>,
) {
    val total get() = sets.sumOf { it.trophies.size }
    val earned get() = sets.sumOf { set -> set.trophies.count { it.earnedAt != null } }
}

/**
 * Reads the trophy files the core keeps in [filesDir]: a set per game, unpacked when the game
 * starts, and the player's progress. The games started so far are remembered here.
 */
class Trophies(filesDir: File) {
    private val coreDir = File(filesDir, "ps4/home/.local/share/shadPS4")
    private val startedDir = File(filesDir, "ps4/started")
    private val keysFile = File(coreDir, "keys.json")

    /** Remembers that a game was started; it shows in the Trophies tab from then on. */
    fun recordStart(titleId: String, title: String, gameDir: File) {
        if (titleId.isBlank()) return
        val npIds = listOf("", "-UPDATE", "-patch")
            .map { File(gameDir.parentFile, gameDir.name + it + "/sce_sys/npbind.dat") }
            .filter { it.isFile }
            .flatMap { npIdsIn(it.readBytes()) }
            .distinct()
        startedDir.mkdirs()
        writeAtomically(
            File(startedDir, titleId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json"),
            JSONObject()
                .put("title_id", titleId)
                .put("title", title)
                .put("icon", File(gameDir, "sce_sys/icon0.png").path)
                .put("last_played", System.currentTimeMillis())
                .put("np_ids", JSONArray(npIds))
                .toString(),
        )
    }

    /** Every game started in the app, the last one played first. */
    fun games(language: Int): List<TrophyGame> = startedDir.listFiles().orEmpty()
        .filter { it.extension == "json" }
        .mapNotNull { file ->
            runCatching {
                val json = JSONObject(file.readText())
                val ids = json.getJSONArray("np_ids")
                val sets = (0 until ids.length()).mapNotNull { load(ids.getString(it), language) }
                TrophyGame(
                    titleId = json.getString("title_id"),
                    title = json.getString("title"),
                    iconPath = json.getString("icon").takeIf { File(it).isFile } ?: sets.firstOrNull()?.iconPath,
                    lastPlayed = json.getLong("last_played"),
                    sets = sets,
                )
            }.getOrNull()
        }
        .sortedByDescending { it.lastPlayed }

    /** One trophy set, or null while the core has not unpacked it. */
    fun load(npId: String, language: Int): TrophySet? = runCatching {
        val dir = File(coreDir, "trophy/$npId")
        val xml = File(dir, "Xml")
        val icons = File(dir, "Icons")
        val picturesOnly = File(xml, "icons_only").exists()
        val names = if (picturesOnly) emptyMap() else {
            val file = File(xml, "TROP_%02d.XML".format(language)).takeIf { it.isFile } ?: File(xml, "TROP.XML")
            trophyNodes(file).associateBy { it.id }
        }
        val progress = File(coreDir, "home/$USER_ID/trophy/$npId.xml").takeIf { it.isFile } ?: File(xml, "TROPCONF.XML")
        TrophySet(
            npId = npId,
            iconPath = File(icons, "ICON0.PNG").takeIf { it.isFile }?.path,
            picturesOnly = picturesOnly,
            trophies = trophyNodes(progress).map { node ->
                Trophy(
                    id = node.id,
                    name = names[node.id]?.child("name").orEmpty(),
                    detail = names[node.id]?.child("detail").orEmpty(),
                    grade = when (node.getAttribute("ttype")) {
                        "P" -> TrophyGrade.Platinum
                        "G" -> TrophyGrade.Gold
                        "S" -> TrophyGrade.Silver
                        "B" -> TrophyGrade.Bronze
                        else -> TrophyGrade.Unknown
                    },
                    hidden = node.getAttribute("hidden") == "yes",
                    earnedAt = if (node.getAttribute("unlockstate") == "true") {
                        node.getAttribute("timestamp").toLongOrNull() ?: 0L
                    } else null,
                    iconPath = File(icons, "TROP%03d.PNG".format(node.id)).takeIf { it.isFile }?.path,
                )
            }.sortedBy { it.id },
        )
    }.getOrNull()

    val hasKey: Boolean
        get() = runCatching {
            JSONObject(keysFile.readText()).getJSONObject("TrophyKeySet").getString("ReleaseTrophyKey").isNotBlank()
        }.getOrDefault(false)

    /**
     * Stores the trophy key the player typed in (32 hex digits), or removes it when blank. Games
     * read it the next time they start. Returns false when [text] is not a key.
     */
    fun setKey(text: String): Boolean {
        val key = text.filterNot { it.isWhitespace() }.uppercase()
        if (key.isNotEmpty() && !key.matches(Regex("[0-9A-F]{32}"))) return false
        val root = runCatching { JSONObject(keysFile.readText()) }.getOrElse { JSONObject() }
        root.put("TrophyKeySet", JSONObject().put("ReleaseTrophyKey", key))
        coreDir.mkdirs()
        return writeAtomically(keysFile, root.toString(4))
    }

    companion object {
        private const val USER_ID = 1000
        private val NP_ID = Regex("NPWR\\d{5}_\\d{2}")
        private val EVENT = Regex("""DUSKFERN_TROPHY np=(\S+) id=(\d+) platinum=(-?\d+)""")

        internal fun npIdsIn(npbind: ByteArray): List<String> =
            NP_ID.findAll(String(npbind, Charsets.ISO_8859_1)).map { it.value }.distinct().toList()

        /** The set and trophies (the trophy, and the platinum it completed) of a core log line. */
        fun parseEvent(line: String): Pair<String, List<Int>>? {
            val (np, id, platinum) = EVENT.find(line)?.destructured ?: return null
            return np to listOf(id.toInt(), platinum.toInt()).filter { it >= 0 }.distinct()
        }

        private val Element.id get() = getAttribute("id").toInt()

        private fun Element.child(name: String): String? =
            getElementsByTagName(name).item(0)?.textContent?.trim()

        private fun trophyNodes(file: File): List<Element> {
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                .getElementsByTagName("trophy")
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }

        private fun writeAtomically(file: File, text: String): Boolean {
            val temp = File(file.path + ".tmp")
            temp.writeText(text)
            return temp.renameTo(file)
        }
    }
}
