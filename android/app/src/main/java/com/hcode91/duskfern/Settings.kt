// SPDX-FileCopyrightText: Copyright 2026 CapyPS5 Project
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import android.content.Context
import android.os.Environment
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hcode91.duskfern.ui.components.VpadLayout
import java.io.File

enum class TouchControlsMode(@StringRes val labelRes: Int) {
    Auto(R.string.mode_auto), Always(R.string.mode_always), Never(R.string.mode_never);

    fun label(context: Context) = context.getString(labelRes)
}

/** Face buttons of a physical pad. Nintendo-labelled pads (AYN Odin) report A/B and X/Y by label. */
enum class ButtonLayout(@StringRes val labelRes: Int) {
    Standard(R.string.layout_standard), Nintendo(R.string.layout_nintendo);

    fun label(context: Context) = context.getString(labelRes)
}

/** Language option value meaning "follow the device". */
const val AUTO_LANGUAGE = -1L

/** The console language id closest to the device's locale. */
fun deviceConsoleLanguage(): Long {
    val locale = java.util.Locale.getDefault()
    val country = locale.country
    return when (locale.language) {
        "ja" -> 0L
        "en" -> if (country in setOf("GB", "IE", "AU", "NZ", "ZA", "IN")) 18L else 1L
        "fr" -> if (country == "CA") 22L else 2L
        "es" -> if (country == "ES" || country.isEmpty()) 3L else 20L
        "de" -> 4L
        "it" -> 5L
        "nl" -> 6L
        "pt" -> if (country == "BR") 17L else 7L
        "ru" -> 8L
        "ko" -> 9L
        "zh" -> if (locale.script == "Hant" || country in setOf("TW", "HK", "MO")) 10L else 11L
        "fi" -> 12L
        "sv" -> 13L
        "da" -> 14L
        "nb", "nn", "no" -> 15L
        "pl" -> 16L
        "tr" -> 19L
        "ar" -> 21L
        "cs" -> 23L
        "hu" -> 24L
        "el" -> 25L
        "ro" -> 26L
        "th" -> 27L
        "vi" -> 28L
        "id", "in" -> 29L
        else -> 1L
    }
}

/** Option handed to the core when a game starts: a global value and an optional per-game one. */
enum class CoreOption(
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
    val choices: List<Pair<Long, Int>>,
    val default: Long,
) {
    Language(
        R.string.option_language,
        R.string.option_language_desc,
        listOf(
            AUTO_LANGUAGE to R.string.language_auto,
            0L to R.string.language_ja,
            1L to R.string.language_en_us,
            18L to R.string.language_en_gb,
            2L to R.string.language_fr,
            22L to R.string.language_fr_ca,
            3L to R.string.language_es,
            20L to R.string.language_es_la,
            4L to R.string.language_de,
            5L to R.string.language_it,
            6L to R.string.language_nl,
            7L to R.string.language_pt,
            17L to R.string.language_pt_br,
            8L to R.string.language_ru,
            9L to R.string.language_ko,
            10L to R.string.language_zh_t,
            11L to R.string.language_zh_s,
            12L to R.string.language_fi,
            13L to R.string.language_sv,
            14L to R.string.language_da,
            15L to R.string.language_no,
            16L to R.string.language_pl,
            19L to R.string.language_tr,
            21L to R.string.language_ar,
            23L to R.string.language_cs,
            24L to R.string.language_hu,
            25L to R.string.language_el,
            26L to R.string.language_ro,
            27L to R.string.language_th,
            28L to R.string.language_vi,
            29L to R.string.language_id,
        ),
        AUTO_LANGUAGE,
    ),
    ;

    fun title(context: Context) = context.getString(titleRes)

    fun description(context: Context) = context.getString(descriptionRes)

    fun label(context: Context, value: Long) =
        choices.firstOrNull { it.first == value }?.second?.let(context::getString) ?: value.toString()
}

/** User preferences backed by SharedPreferences and exposed as Compose state. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("duskfern", Context.MODE_PRIVATE)

    var touchControls by mutableStateOf(
        runCatching { TouchControlsMode.valueOf(prefs.getString("touch_controls", null)!!) }
            .getOrDefault(TouchControlsMode.Auto)
    )
        private set
    var controlsOpacity by mutableFloatStateOf(prefs.getFloat("controls_opacity", 0.6f))
        private set
    /** On-screen touchpad: Auto shows it with the touch controls, Always also with a physical pad. */
    var touchpadOverlay by mutableStateOf(
        runCatching { TouchControlsMode.valueOf(prefs.getString("touchpad_overlay", null)!!) }
            .getOrDefault(TouchControlsMode.Auto)
    )
        private set

    fun updateTouchpadOverlay(value: TouchControlsMode) {
        touchpadOverlay = value
        prefs.edit().putString("touchpad_overlay", value.name).apply()
    }
    var buttonLayout by mutableStateOf(
        runCatching { ButtonLayout.valueOf(prefs.getString("button_layout", null)!!) }
            .getOrDefault(ButtonLayout.Standard)
    )
        private set

    fun updateButtonLayout(value: ButtonLayout) {
        buttonLayout = value
        prefs.edit().putString("button_layout", value.name).apply()
    }
    /** Folders scanned for games (each game a subfolder with eboot.bin); the first one also holds logs. */
    var libraryPaths by mutableStateOf(
        prefs.getString("library_paths", null)?.split('\n')?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
            ?: listOf(
                prefs.getString("library_path", null)
                    ?: File(Environment.getExternalStorageDirectory(), "Duskfern").absolutePath
            )
    )
        private set

    /** Main library folder (first in the list). */
    val libraryPath: String get() = libraryPaths.first()

    fun addLibraryPath(value: String) {
        if (value in libraryPaths) return
        storeLibraryPaths(libraryPaths + value)
    }

    fun removeLibraryPath(value: String) {
        // At least one folder stays: the launcher needs somewhere to look and to write logs.
        if (libraryPaths.size <= 1) return
        storeLibraryPaths(libraryPaths - value)
    }

    private fun storeLibraryPaths(values: List<String>) {
        libraryPaths = values
        prefs.edit().putString("library_paths", values.joinToString("\n")).apply()
    }

    // Bumped on every core option change so composables reading the prefs recompose.
    var coreOptionsVersion by mutableIntStateOf(0)
        private set

    /** Global value of a core option. */
    fun coreOption(option: CoreOption): Long = prefs.getLong("opt_${option.name}", option.default)

    fun updateCoreOption(option: CoreOption, value: Long) {
        prefs.edit().putLong("opt_${option.name}", value).apply()
        coreOptionsVersion++
    }

    /** Per-game override, or null when the game follows the global value. */
    fun gameOption(titleId: String, option: CoreOption): Long? {
        val key = "game_${titleId}_${option.name}"
        return if (prefs.contains(key)) prefs.getLong(key, option.default) else null
    }

    fun updateGameOption(titleId: String, option: CoreOption, value: Long?) {
        val key = "game_${titleId}_${option.name}"
        prefs.edit().apply { if (value == null) remove(key) else putLong(key, value) }.apply()
        coreOptionsVersion++
    }

    /** Whether the game has any value of its own (core options, GPU driver or pad layout). */
    fun hasGameOverrides(titleId: String): Boolean =
        CoreOption.entries.any { gameOption(titleId, it) != null } || gameGpuDriver(titleId) != null ||
            hasGameVpadLayout(titleId) || ps4MemoryLimit(titleId) != 0 ||
            ps4TextureQuality(titleId) != "auto"

    /** Drops every value of the game's own so it follows the global settings again. */
    fun resetGameOptions(titleId: String) {
        prefs.edit().apply {
            CoreOption.entries.forEach { remove("game_${titleId}_${it.name}") }
            remove("game_${titleId}_gpu_driver")
            remove("game_${titleId}_vpad")
            remove("game_${titleId}_ps4_memory")
            remove("game_${titleId}_ps4_textures")
        }.apply()
        coreOptionsVersion++
    }

    /** On-screen pad layout a game uses: its own, else the global one. */
    fun vpadLayout(titleId: String): VpadLayout =
        VpadLayout.decode(prefs.getString("game_${titleId}_vpad", null) ?: prefs.getString("vpad_layout", null))

    fun hasGameVpadLayout(titleId: String): Boolean = prefs.contains("game_${titleId}_vpad")

    /** Saves [layout] for every game ([titleId] null) or as one game's own. */
    fun saveVpadLayout(titleId: String?, layout: VpadLayout) {
        prefs.edit().putString(if (titleId == null) "vpad_layout" else "game_${titleId}_vpad", layout.encode()).apply()
        coreOptionsVersion++
    }

    /** Drops a game's own pad layout so it uses the global one again. */
    fun clearGameVpadLayout(titleId: String) {
        prefs.edit().remove("game_${titleId}_vpad").apply()
        coreOptionsVersion++
    }

    /** Shows frame rate and memory use in a corner while playing. */
    var showStats by mutableStateOf(prefs.getBoolean("show_stats", false))
        private set

    fun updateShowStats(value: Boolean) {
        showStats = value
        prefs.edit().putBoolean("show_stats", value).apply()
    }

    /** Soft sounds while moving through the launcher. */
    var menuSounds by mutableStateOf(prefs.getBoolean("menu_sounds", true))
        private set

    fun updateMenuSounds(value: Boolean) {
        menuSounds = value
        prefs.edit().putBoolean("menu_sounds", value).apply()
        com.hcode91.duskfern.ui.MenuSounds.enabled = value
    }

    /** Global GPU driver id ("" = system driver). */
    fun gpuDriver(): String = prefs.getString("gpu_driver", "").orEmpty()

    fun updateGpuDriver(id: String) {
        prefs.edit().putString("gpu_driver", id).apply()
        coreOptionsVersion++
    }

    /** Per-game GPU driver: null follows the global one, "" forces the system driver. */
    fun gameGpuDriver(titleId: String): String? = prefs.getString("game_${titleId}_gpu_driver", null)

    fun updateGameGpuDriver(titleId: String, id: String?) {
        val key = "game_${titleId}_gpu_driver"
        prefs.edit().apply { if (id == null) remove(key) else putString(key, id) }.apply()
        coreOptionsVersion++
    }

    fun effectiveGpuDriver(titleId: String): String = gameGpuDriver(titleId) ?: gpuDriver()

    /**
     * How much memory (MB) the game is told the PS4 has, or 0 for
     * the real amount. Games often size their memory pools from it, so less can mean they ask
     * for less.
     */
    fun ps4MemoryLimit(titleId: String): Int = prefs.getInt("game_${titleId}_ps4_memory", 0)

    /**
     * Texture quality, "auto", "full", "half" or "quarter".
     * Half and quarter leave the largest one or two levels out of big textures (about 75 % or
     * 94 % less memory for those textures); auto is half on phones with 12 GB of RAM or less.
     */
    fun ps4TextureQuality(titleId: String): String =
        prefs.getString("game_${titleId}_ps4_textures", "auto") ?: "auto"

    fun updatePs4TextureQuality(titleId: String, quality: String) {
        val key = "game_${titleId}_ps4_textures"
        prefs.edit().apply { if (quality == "auto") remove(key) else putString(key, quality) }.apply()
        coreOptionsVersion++
    }

    fun updatePs4MemoryLimit(titleId: String, megabytes: Int) {
        val key = "game_${titleId}_ps4_memory"
        prefs.edit().apply { if (megabytes == 0) remove(key) else putInt(key, megabytes) }.apply()
        coreOptionsVersion++
    }

    /** Value a game runs with: its own setting, else the global one. */
    fun effectiveOption(titleId: String, option: CoreOption): Long = gameOption(titleId, option) ?: coreOption(option)

    fun updateTouchControls(value: TouchControlsMode) {
        touchControls = value
        prefs.edit().putString("touch_controls", value.name).apply()
    }

    fun updateControlsOpacity(value: Float) {
        controlsOpacity = value
        prefs.edit().putFloat("controls_opacity", value).apply()
    }
}
