// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

/**
 * A game's trophies read from a PSNProfiles page that the player copied or saved in their browser.
 * [numbered] is true when the trophies' own numbers were in it. Without them the trophies are in the
 * order of the page, which the player may have sorted another way.
 */
class TrophyPage private constructor(val entries: Map<Int, TrophyNames.Entry>, val numbered: Boolean) {

    /**
     * Whether the page has the trophies [ids] of a game. A page with numbers may have more: those of DLC
     * that the game's version doesn't have yet.
     */
    fun fits(ids: Set<Int>): Boolean =
        ids.isNotEmpty() && (entries.keys == ids || numbered && entries.keys.containsAll(ids))

    companion object {
        private val OPTIONS = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        private val ROW = Regex("<tr[\\s>]", RegexOption.IGNORE_CASE)
        /** A link to a trophy: the game's number, the trophy's number, the link's text, and what follows in the cell. */
        private val LINK = Regex("""<a\s[^>]*href="[^"]*/trophy/(\d+)[^"/]*/(\d+)[^"]*"[^>]*>(.*?)</a>(.*?)(?:</td|$)""", OPTIONS)
        private val GRADE = Regex("""<img\s[^>]*(?:title|alt|src)="(?:[^"]*-)?(platinum|gold|silver|bronze)(?:\.\w+)?"""", OPTIONS)
        /** The heading above the trophies of the game itself, or of one DLC. */
        private val HEADING = Regex("""<span\s[^>]*class="title"[^>]*>(.*?)</span>""", OPTIONS)
        private val TAG = Regex("<[^>]*>")
        private val ENTITY = Regex("&(#[xX]?[0-9a-fA-F]+|\\w+);")
        private val SPACES = Regex("[\\s\\u00A0]+")
        private val PERCENT = Regex("""\d{1,3}(\.\d+)?\s?%""")
        private val PROGRESS = Regex("""[\d.,]+\s?/\s?[\d.,]+""")
        private val DATE = Regex("""\d{1,2}(st|nd|rd|th) \w{3,9} \d{4}.*|\d{1,2}:\d{2}(:\d{2})?( [AP]M)?""", RegexOption.IGNORE_CASE)

        /** Reads what was copied: with its links and pictures ([html]) if the browser gave them, or else its [text]. */
        fun ofCopy(html: String?, text: String?): TrophyPage? =
            html?.let(::ofHtml) ?: text?.let { if (LINK.containsMatchIn(it)) ofHtml(it) else ofText(it) }

        /** Reads a page saved by a browser, as .html or as a single .mhtml file. */
        fun ofFile(bytes: ByteArray): TrophyPage? {
            // One character per byte, to find the page inside an .mhtml file.
            val raw = String(bytes, Charsets.ISO_8859_1)
            val boundary = Regex("""boundary="([^"]+)"""", RegexOption.IGNORE_CASE).find(raw.take(4096))?.groupValues?.get(1)
                ?: return ofHtml(String(bytes, Charsets.UTF_8))
            for (part in raw.split("--$boundary").drop(1)) {
                val end = Regex("\r?\n\r?\n").find(part) ?: continue
                val head = part.take(end.range.first).lowercase()
                if ("content-type: text/html" !in head) continue
                val body = part.drop(end.range.last + 1)
                val page = if ("quoted-printable" in head) unquote(body) else body.toByteArray(Charsets.ISO_8859_1)
                ofHtml(String(page, Charsets.UTF_8))?.let { return it }
            }
            return null
        }

        private class Row(val game: String, val number: Int, val heading: String, val entry: TrophyNames.Entry)

        private fun ofHtml(html: String): TrophyPage? {
            var heading = ""
            val rows = html.split(ROW).drop(1).mapNotNull { row ->
                // The picture has a link too, without text.
                val link = LINK.findAll(row).firstOrNull { plain(it.groupValues[3]).isNotEmpty() }
                if (link == null) {
                    HEADING.find(row)?.let { heading = plain(it.groupValues[1]) }
                    return@mapNotNull null
                }
                val (game, number, name, detail) = link.destructured
                val grade = GRADE.find(row)?.groupValues?.get(1)
                Row(game, number.toIntOrNull() ?: return@mapNotNull null, heading, entry(plain(name), plain(detail), grade))
            }
            // Other games can be on the page as well.
            val own = rows.groupBy { it.game }.values.maxByOrNull { it.size } ?: return null
            // The first trophy is always one of the game's own.
            val base = own.minBy { it.number }.heading
            return TrophyPage(
                // The site counts from 1, the PS4 from 0.
                own.asReversed().associate { row ->
                    row.number - 1 to row.entry.run { TrophyNames.Entry(name, detail, grade, hidden, row.heading.takeIf { it != base }.orEmpty()) }
                },
                numbered = true,
            )
        }

        /** Each trophy is its name, its description and then how many players have it, in percent. */
        private fun ofText(text: String): TrophyPage? {
            val pieces = text.split('\n', '\t').map { it.replace(SPACES, " ").trim() }
                .filter { it.isNotEmpty() && !PROGRESS.matches(it) && !DATE.matches(it) }
            val entries = mutableListOf<TrophyNames.Entry>()
            var used = 0
            for (i in pieces.indices) {
                if (!PERCENT.matches(pieces[i])) continue
                // A second percentage comes after the word for the first one, such as "Rare".
                val second = i >= 2 && PERCENT.matches(pieces[i - 2])
                if (!second && i - used >= 2) {
                    val grade = (i + 1..minOf(i + 4, pieces.size - 1)).map { pieces[it].lowercase() }
                        .firstOrNull { it in GRADES }
                    entries += entry(pieces[i - 2], pieces[i - 1], grade)
                }
                used = i + 1
            }
            if (entries.isEmpty()) return null
            // The page's list of players looks alike, but only trophies have a grade.
            if (entries.any { it.grade != TrophyGrade.Unknown }) entries.removeAll { it.grade == TrophyGrade.Unknown }
            return TrophyPage(entries.withIndex().associate { it.index to it.value }, numbered = false)
        }

        private val GRADES = setOf("platinum", "gold", "silver", "bronze")

        private fun entry(name: String, detail: String, grade: String?) = TrophyNames.Entry(
            name, detail, TrophyGrade.of(grade?.take(1)?.uppercase().orEmpty()), hidden = false,
        )

        private fun plain(html: String): String = html.replace(TAG, " ").replace(ENTITY) { match ->
            val code = match.groupValues[1]
            when {
                code.startsWith("#x", ignoreCase = true) -> character(code.drop(2).toIntOrNull(16))
                code.startsWith("#") -> character(code.drop(1).toIntOrNull())
                else -> when (code) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "nbsp" -> " "
                    else -> null
                }
            } ?: match.value
        }.replace(SPACES, " ").trim()

        private fun character(code: Int?): String? =
            code?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) }

        /** Decodes quoted-printable text. */
        private fun unquote(text: String): ByteArray {
            val out = java.io.ByteArrayOutputStream(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c != '=') {
                    out.write(c.code)
                    i++
                } else if (text.startsWith("\r\n", i + 1)) {
                    i += 3
                } else if (text.startsWith("\n", i + 1)) {
                    i += 2
                } else {
                    val value = text.substring(i + 1, minOf(i + 3, text.length)).toIntOrNull(16)
                    out.write(value ?: c.code)
                    i += if (value != null) 3 else 1
                }
            }
            return out.toByteArray()
        }
    }
}
