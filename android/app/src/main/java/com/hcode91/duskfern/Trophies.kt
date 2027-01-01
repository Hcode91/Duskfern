// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import java.io.File
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element

enum class TrophyGrade(val letter: String) {
    Platinum("P"), Gold("G"), Silver("S"), Bronze("B"), Unknown("");

    companion object {
        /** From the letter the PS4 uses. */
        fun of(letter: String) = entries.firstOrNull { it.letter == letter } ?: Unknown
    }
}

data class Trophy(
    val id: Int,
    /** Empty without a trophy key and without a list of names for the game. */
    val name: String,
    val detail: String,
    val grade: TrophyGrade,
    val hidden: Boolean,
    /** When it was earned, in seconds since 1970; null while locked. */
    val earnedAt: Long?,
    val iconPath: String?,
    /** The DLC it belongs to, or empty for the game's own trophies. */
    val dlc: String = "",
    /** A platinum the player added in Duskfern; the game doesn't know it. */
    val added: Boolean = false,
)

/** One game's trophies ([npId], e.g. NPWR12345_00) with this player's progress. */
data class TrophySet(
    val npId: String,
    val iconPath: String?,
    val trophies: List<Trophy>,
    /** Names and grades are missing: they are encrypted in the game and no list has them. */
    val unnamed: Boolean,
    /** Names can't be read from the game itself, so they come from a list if there is one. */
    val needsList: Boolean,
) {
    /** The trophies that are in the game, without a platinum added by the player. */
    val own get() = trophies.filter { !it.added }
    val addedPlatinum get() = trophies.firstOrNull { it.added }
    /** Only when every grade is known, as the game may have a platinum otherwise. */
    val canAddPlatinum get() = trophies.isNotEmpty() && trophies.none { it.grade == TrophyGrade.Platinum || it.grade == TrophyGrade.Unknown }
}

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
    /** The set whose added platinum can be changed, or that can get one. */
    val platinumSet get() = sets.firstOrNull { it.addedPlatinum != null } ?: sets.firstOrNull { it.canAddPlatinum }
}

/**
 * Reads the trophy files the core keeps in [filesDir]: a set per game, unpacked when the game
 * starts, and the player's progress. The games started so far are remembered here.
 */
class Trophies(filesDir: File, private val names: TrophyNames = TrophyNames.None) {
    private val coreDir = File(filesDir, "ps4/home/.local/share/shadPS4")
    private val startedDir = File(filesDir, "ps4/started")
    private val listsDir = File(coreDir, "trophy_lists")
    private val platinumDir = File(filesDir, "ps4/platinums")
    private val keysFile = File(coreDir, "keys.json")

    /**
     * Remembers that a game was started; it shows in the Trophies tab from then on. Also hands the core the
     * lists for its trophies, so this has to be done before the core starts.
     */
    fun recordStart(titleId: String, title: String, gameDir: File) {
        if (titleId.isBlank()) return
        val npIds = listOf("", "-UPDATE", "-patch")
            .map { File(gameDir.parentFile, gameDir.name + it + "/sce_sys/npbind.dat") }
            .filter { it.isFile }
            .flatMap { npIdsIn(it.readBytes()) }
            .distinct()
        listsDir.mkdirs()
        for (npId in npIds) writeAtomically(File(listsDir, "$npId.xml"), names.forCore(npId, titleId, title))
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
                val titleId = json.getString("title_id")
                val title = json.getString("title")
                val sets = (0 until ids.length()).mapNotNull { load(ids.getString(it), language, titleId, title) }
                TrophyGame(
                    titleId = titleId,
                    title = title,
                    iconPath = json.getString("icon").takeIf { File(it).isFile } ?: sets.firstOrNull()?.iconPath,
                    lastPlayed = json.getLong("last_played"),
                    sets = sets,
                )
            }.getOrNull()
        }
        .sortedByDescending { it.lastPlayed }

    /** One trophy set, or null while the core has not unpacked it. */
    fun load(npId: String, language: Int, titleId: String, title: String): TrophySet? = runCatching {
        val dir = File(coreDir, "trophy/$npId")
        val xml = File(dir, "Xml")
        val icons = File(dir, "Icons")
        val picturesOnly = File(xml, "icons_only").exists()
        val namesFile = File(xml, "TROP_%02d.XML".format(language)).takeIf { it.isFile } ?: File(xml, "TROP.XML")
        val ownNames = if (picturesOnly) emptyMap() else trophyNodes(namesFile).associateBy { it.id }
        val ownGroups = if (picturesOnly) emptyMap() else nodes(namesFile, "group")
            .associate { it.id to it.child("name").orEmpty() }
        val progress = File(coreDir, "home/$USER_ID/trophy/$npId.xml").takeIf { it.isFile } ?: File(xml, "TROPCONF.XML")
        val nodes = trophyNodes(progress)
        val listed = if (picturesOnly) names.find(npId, titleId, title, nodes.map { it.id }.toSet()) else null
        TrophySet(
            npId = npId,
            iconPath = File(icons, "ICON0.PNG").takeIf { it.isFile }?.path,
            unnamed = picturesOnly && listed == null,
            needsList = picturesOnly,
            trophies = nodes.map { node ->
                val entry = listed?.get(node.id)
                Trophy(
                    id = node.id,
                    name = entry?.name ?: ownNames[node.id]?.child("name").orEmpty(),
                    detail = entry?.detail ?: ownNames[node.id]?.child("detail").orEmpty(),
                    grade = entry?.grade ?: TrophyGrade.of(node.getAttribute("ttype")),
                    hidden = entry?.hidden ?: (node.getAttribute("hidden") == "yes"),
                    earnedAt = if (node.getAttribute("unlockstate") == "true") {
                        node.getAttribute("timestamp").toLongOrNull() ?: 0L
                    } else null,
                    iconPath = File(icons, "TROP%03d.PNG".format(node.id)).takeIf { it.isFile }?.path,
                    dlc = entry?.dlc ?: node.getAttribute("gid").toIntOrNull()?.let { ownGroups[it] }.orEmpty(),
                )
            }.sortedBy { it.id },
        ).let { set -> if (set.canAddPlatinum) readPlatinum(npId, set.trophies)?.let { set.copy(trophies = listOf(it) + set.trophies) } ?: set else set }
    }.getOrNull()

    /**
     * Adds a platinum to a set without one, or changes the one added before. It is kept apart from the
     * game's trophies and is earned with the last of them, not counting DLC. [picture] is a PNG file's
     * contents, or null to keep the picture as it is.
     */
    fun addPlatinum(npId: String, name: String, detail: String, picture: ByteArray?) {
        if (!platinumDir.isDirectory && !platinumDir.mkdirs()) throw IOException("${platinumDir.path} can't be created")
        val before = platinumPicture(npId)
        // A new name each time, as pictures are remembered by their path.
        val file = if (picture != null) File(platinumDir, "$npId-${System.currentTimeMillis()}.png").apply { writeBytes(picture) } else before
        val json = JSONObject().put("name", name).put("detail", detail).put("picture", file?.name.orEmpty())
        if (!writeAtomically(File(platinumDir, "$npId.json"), json.toString())) throw IOException("${platinumDir.path} can't be written")
        if (before != null && before != file) before.delete()
    }

    fun removePlatinum(npId: String) {
        val picture = platinumPicture(npId)
        File(platinumDir, "$npId.json").delete()
        picture?.delete()
    }

    private fun platinumPicture(npId: String): File? = runCatching {
        File(platinumDir, JSONObject(File(platinumDir, "$npId.json").readText()).getString("picture")).takeIf { it.isFile }
    }.getOrNull()

    private fun readPlatinum(npId: String, trophies: List<Trophy>): Trophy? = runCatching {
        val json = JSONObject(File(platinumDir, "$npId.json").readText())
        val needed = trophies.filter { it.dlc.isEmpty() }
        Trophy(
            id = ADDED_PLATINUM,
            name = json.getString("name"),
            detail = json.getString("detail"),
            grade = TrophyGrade.Platinum,
            hidden = false,
            earnedAt = if (needed.isNotEmpty() && needed.all { it.earnedAt != null }) needed.maxOf { it.earnedAt ?: 0L } else null,
            iconPath = platinumPicture(npId)?.path,
            added = true,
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
        /** Before the game's own trophies, which count from 0. */
        private const val ADDED_PLATINUM = -1
        private val NP_ID = Regex("NPWR\\d{5}_\\d{2}")
        private val EVENT = Regex("""DUSKFERN_TROPHY np=(\S+) id=(\d+) platinum=(-?\d+)""")

        internal fun npIdsIn(npbind: ByteArray): List<String> =
            NP_ID.findAll(String(npbind, Charsets.ISO_8859_1)).map { it.value }.distinct().toList()

        /** The set and trophies (the trophy, and the platinum it completed) of a core log line. */
        fun parseEvent(line: String): Pair<String, List<Int>>? {
            val (np, id, platinum) = EVENT.find(line)?.destructured ?: return null
            return np to listOf(id.toInt(), platinum.toInt()).filter { it >= 0 }.distinct()
        }

        /** The trophies to show when [ids] were just earned, with an added platinum if they completed it. */
        fun justEarned(set: TrophySet, ids: List<Int>): List<Trophy> {
            val earned = ids.mapNotNull { id -> set.trophies.firstOrNull { it.id == id } }
            return earned + listOfNotNull(set.addedPlatinum?.takeIf { it.earnedAt != null && earned.any { trophy -> trophy.dlc.isEmpty() } })
        }

        private val Element.id get() = getAttribute("id").toInt()

        private fun Element.child(name: String): String? =
            getElementsByTagName(name).item(0)?.textContent?.trim()

        private fun trophyNodes(file: File) = nodes(file, "trophy")

        private fun nodes(file: File, name: String): List<Element> {
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                .getElementsByTagName(name)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }

        private fun writeAtomically(file: File, text: String): Boolean {
            val temp = File(file.path + ".tmp")
            temp.writeText(text)
            return temp.renameTo(file)
        }
    }
}
