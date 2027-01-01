// SPDX-FileCopyrightText: Copyright 2026 PocketOberon and Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ps4

import android.content.Context
import android.content.Intent
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Process
import android.view.InputDevice
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hcode91.duskfern.AUTO_LANGUAGE
import com.hcode91.duskfern.ButtonLayout
import com.hcode91.duskfern.CoreOption
import com.hcode91.duskfern.GameSession
import com.hcode91.duskfern.PadActivity
import com.hcode91.duskfern.GpuDrivers
import com.hcode91.duskfern.InputRouter
import com.hcode91.duskfern.PadSink
import com.hcode91.duskfern.R
import com.hcode91.duskfern.Settings
import com.hcode91.duskfern.TouchControlsMode
import com.hcode91.duskfern.Trophies
import com.hcode91.duskfern.Trophy
import com.hcode91.duskfern.TrophyNames
import com.hcode91.duskfern.deviceConsoleLanguage
import com.hcode91.duskfern.ui.components.TouchpadOverlay
import com.hcode91.duskfern.ui.components.VpadEditBar
import com.hcode91.duskfern.ui.components.VpadEditor
import com.hcode91.duskfern.ui.components.VpadElement
import com.hcode91.duskfern.ui.components.VpadLayout
import com.hcode91.duskfern.ui.components.VirtualGamepad
import com.hcode91.duskfern.ui.screens.TrophyPopup
import com.hcode91.duskfern.ui.theme.DuskfernTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Runs one PS4 game with the shadPS4 core in its own process (":ps4"). Input
 * goes to [Ps4Session] through [InputRouter.padSink].
 */
class Ps4GameActivity : PadActivity() {

    companion object {
        private const val EXTRA_TITLE_ID = "title_id"
        private const val EXTRA_TITLE_NAME = "title_name"
        private const val EXTRA_ELF = "game_elf"
        private const val EXTRA_AOT_GENERATE = "aot_generate"

        /** [translate]: translate the game's code ahead of time instead of playing it. */
        fun launch(context: Context, titleId: String, titleName: String, elfPath: String, translate: Boolean = false) {
            context.startActivity(
                Intent(context, Ps4GameActivity::class.java)
                    .putExtra(EXTRA_TITLE_ID, titleId)
                    .putExtra(EXTRA_TITLE_NAME, titleName)
                    .putExtra(EXTRA_ELF, elfPath)
                    .putExtra(EXTRA_AOT_GENERATE, translate)
            )
        }
    }

    private sealed interface Phase {
        data class Unpacking(val files: Int) : Phase
        data object Starting : Phase
        data object Running : Phase
        data class Translating(val done: Int, val total: Int) : Phase
        data object Translated : Phase
        data class Failed(val message: String, val logTail: String, val logPath: String) : Phase
    }

    private var session: Ps4Session? = null
    private var phase by mutableStateOf<Phase>(Phase.Unpacking(0))
    private var showMenu by mutableStateOf(false)
    private var lastError: String? = null
    /** Trophies earned and not shown yet. */
    private val earnedTrophies = mutableStateListOf<Trophy>()
    private var platinumShown = false
    private lateinit var logFile: File

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val elf = intent.getStringExtra(EXTRA_ELF) ?: run { finish(); return }
        val titleId = intent.getStringExtra(EXTRA_TITLE_ID) ?: ""
        val titleName = intent.getStringExtra(EXTRA_TITLE_NAME) ?: File(elf).parentFile?.name ?: "PS4"
        val settings = Settings(this)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        logFile = File(File(settings.libraryPaths.first(), "logs"), "ps4-${titleId.ifBlank { "game" }}-$stamp.txt")

        InputRouter.padSink = PadMerger()
        InputRouter.setRouteToUi(false)
        InputRouter.onPauseRequested = { showMenu = true; InputRouter.setRouteToUi(true) }
        swapFaceButtons = settings.buttonLayout == ButtonLayout.Nintendo

        val driver = GpuDrivers.find(this, settings.effectiveGpuDriver(titleId))
        val driverLibrary = driver?.let { File(it.dir, it.library).path }

        val translate = intent.getBooleanExtra(EXTRA_AOT_GENERATE, false)
        val trophies = Trophies(filesDir, TrophyNames.of(this))
        val remembered = File(elf).absoluteFile.parentFile?.takeIf { !translate }?.let { gameDir ->
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { trophies.recordStart(titleId, titleName, gameDir) }
                    .onFailure { android.util.Log.w("Duskfern-PS4", "could not remember the game", it) }
            }
        }
        val language = settings.effectiveOption(titleId, CoreOption.Language)
            .let { if (it == AUTO_LANGUAGE) deviceConsoleLanguage() else it }.toInt()
        // If Android kills this process (low memory), the launcher finds this marker and says why.
        GameSession.begin(this, "$titleName ($titleId)")
        val newSession = Ps4Session(
            this, elf, driverLibrary, logFile,
            aotDir = Ps4Runtime.aotDir(this, titleId),
            aotGenerate = translate,
            memoryLimitMb = settings.ps4MemoryLimit(titleId),
            textureQuality = settings.ps4TextureQuality(titleId),
            consoleLanguage = language,
        )
        session = newSession
        // The renderer has to be set before the view is attached (its surface callbacks need it).
        val view = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
        }
        val renderer = XDisplayRenderer(newSession.xServer, view)
        view.setRenderer(renderer)
        view.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        newSession.glThread = VortekRenderer.GlThread { task -> view.queueEvent(task) }
        newSession.listener = object : Ps4Session.Listener {
            override fun onFramePresented() {
                renderer.requestFrame()
                if (phase == Phase.Starting) runOnUiThread { if (phase == Phase.Starting) phase = Phase.Running }
            }

            override fun onError(code: String) {
                lastError = code
            }

            override fun onAotProgress(done: Int, total: Int) {
                runOnUiThread { if (phase !is Phase.Failed) phase = Phase.Translating(done, total) }
            }

            override fun onTrophies(npId: String, ids: List<Int>) {
                val set = trophies.load(npId, language, titleId, titleName) ?: return
                val earned = Trophies.justEarned(set, ids)
                runOnUiThread {
                    // Two trophies at once can both find the added platinum earned.
                    earnedTrophies += earned.filter { !it.added || !platinumShown }
                    if (earned.any { it.added }) platinumShown = true
                }
            }

            override fun onExited(exitCode: Int) {
                if (translate && exitCode == 0) {
                    runOnUiThread { phase = Phase.Translated; InputRouter.setRouteToUi(true) }
                    return
                }
                val reason = when (exitCode) {
                    128 + 31 -> getString(R.string.ps4_exit_sigsys)
                    128 + 9 -> getString(R.string.ps4_exit_killed)
                    128 + 11 -> getString(R.string.ps4_exit_segv)
                    else -> lastError ?: "-"
                }
                runOnUiThread { fail(getString(R.string.ps4_core_exited, exitCode, reason)) }
            }
        }

        setContent {
            DuskfernTheme {
                Ps4Screen(
                    titleId = titleId,
                    titleName = titleName,
                    settings = settings,
                    glView = view,
                    onMenu = { showMenu = true; InputRouter.setRouteToUi(true) },
                    onResume = { showMenu = false; InputRouter.setRouteToUi(false) },
                    onExit = ::exitGame,
                )
            }
        }

        lifecycleScope.launch {
            val installed = withContext(Dispatchers.IO) {
                runCatching { Ps4Runtime.ensureInstalled(this@Ps4GameActivity) { phase = Phase.Unpacking(it) } }
            }
            installed.exceptionOrNull()?.let {
                fail(getString(R.string.ps4_unpack_failed, it.message ?: it.javaClass.simpleName))
                return@launch
            }
            phase = if (translate) Phase.Translating(0, 0) else Phase.Starting
            remembered?.join()
            val started = withContext(Dispatchers.IO) { runCatching { newSession.start() } }
            started.exceptionOrNull()?.let {
                android.util.Log.e("Duskfern-PS4", "start failed", it)
                fail(getString(R.string.ps4_start_failed, it.message ?: it.javaClass.simpleName))
            }
        }
    }

    private fun fail(message: String) {
        val tail = runCatching { logFile.readLines().takeWhile { !it.startsWith("[Duskfern.Exit] app messages") }.takeLast(40).joinToString("\n") }.getOrDefault("")
        phase = Phase.Failed(message, tail, logFile.path)
        InputRouter.setRouteToUi(true)
        // The error screen explains this one; nothing is left for the launcher to report.
        GameSession.end(this)
    }

    private fun exitGame() {
        GameSession.end(this)
        runCatching { session?.stop() }
        InputRouter.padSink = null
        finish()
        // Leaving ends this process (and with it the core process and every server thread).
        Process.killProcess(Process.myPid())
    }

    override fun onDestroy() {
        GameSession.end(this)
        runCatching { session?.stop() }
        super.onDestroy()
    }

    /** Merges the physical pad, the on-screen pad and the touchpad into one PS4 pad state. */
    private inner class PadMerger : PadSink {
        private val physical = FloatArray(6)
        private val virtual = FloatArray(6)
        private var physicalButtons = 0
        private var virtualButtons = 0
        private var touchDown = false
        private var touchX = 0f
        private var touchY = 0f
        private var touchClick = false

        @Synchronized
        override fun physicalPad(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, l2: Float, r2: Float) {
            physicalButtons = buttons
            physical[0] = lx; physical[1] = ly; physical[2] = rx; physical[3] = ry; physical[4] = l2; physical[5] = r2
            flush()
        }

        @Synchronized
        override fun virtualPad(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, l2: Float, r2: Float) {
            virtualButtons = buttons
            virtual[0] = lx; virtual[1] = ly; virtual[2] = rx; virtual[3] = ry; virtual[4] = l2; virtual[5] = r2
            flush()
        }

        @Synchronized
        override fun touch(finger: Int, down: Boolean, x: Float, y: Float) {
            if (finger != 0) return
            touchDown = down
            touchX = x
            touchY = y
            flush()
        }

        @Synchronized
        override fun touchpadClick(down: Boolean) {
            touchClick = down
            flush()
        }

        private fun pick(i: Int) = if (abs(virtual[i]) > abs(physical[i])) virtual[i] else physical[i]

        private fun flush() {
            var buttons = physicalButtons or virtualButtons
            if (touchClick) buttons = buttons or (1 shl 16)
            session?.sendController(
                buttons, pick(0), pick(1), pick(2), pick(3), pick(4), pick(5),
                touchDown, touchX, touchY,
            )
        }
    }

    @Composable
    private fun Ps4Screen(
        titleId: String,
        titleName: String,
        settings: Settings,
        glView: GLSurfaceView,
        onMenu: () -> Unit,
        onResume: () -> Unit,
        onExit: () -> Unit,
    ) {
        var gamepadConnected by remember { mutableStateOf(hasPhysicalGamepad()) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(2000)
                gamepadConnected = hasPhysicalGamepad()
            }
        }
        val showTouch = when (settings.touchControls) {
            TouchControlsMode.Always -> true
            TouchControlsMode.Never -> false
            TouchControlsMode.Auto -> !gamepadConnected
        }
        val padLayout = remember(settings.coreOptionsVersion) { settings.vpadLayout(titleId) }
        // On-screen pad editor: the layout being edited and its selected element.
        var editingPad by remember { mutableStateOf(false) }
        var padDraft by remember { mutableStateOf(VpadLayout()) }
        var padSelected by remember { mutableStateOf<VpadElement?>(null) }
        val closeEditor = { editingPad = false; InputRouter.setRouteToUi(false) }

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { glView })

            when (val p = phase) {
                is Phase.Unpacking -> StatusText(stringResource(R.string.ps4_unpacking, p.files))
                Phase.Starting -> StatusText(stringResource(R.string.ps4_starting, titleName))
                Phase.Running -> {}
                is Phase.Translating -> StatusText(
                    if (p.total > 0) stringResource(R.string.ps4_aot_progress, titleName, p.done * 100 / p.total)
                    else stringResource(R.string.ps4_aot_starting, titleName)
                )
                Phase.Translated -> TranslatedPanel(onExit)
                is Phase.Failed -> FailurePanel(p, onExit)
            }

            val playing = phase == Phase.Starting || phase == Phase.Running
            if (editingPad) {
                // Shown even with a physical controller: the layout is for when there is none.
                VirtualGamepad(
                    modifier = Modifier.fillMaxSize(),
                    alpha = settings.controlsOpacity,
                    showTouchpad = settings.touchpadOverlay != TouchControlsMode.Never,
                    layout = padDraft,
                    editor = VpadEditor(
                        selected = padSelected,
                        onSelect = { padSelected = it },
                        onMove = { element, dx, dy ->
                            val p = padDraft[element]
                            padDraft = padDraft.with(element, p.copy(dx = p.dx + dx, dy = p.dy + dy))
                        },
                    ),
                )
                VpadEditBar(
                    selected = padSelected,
                    onScale = { delta ->
                        padSelected?.let { element ->
                            val p = padDraft[element]
                            val scale = (p.scale + delta).coerceIn(VpadLayout.MinScale, VpadLayout.MaxScale)
                            padDraft = padDraft.with(element, p.copy(scale = scale))
                        }
                    },
                    onResetElement = { padSelected?.let { padDraft = padDraft.with(it, padDraft[it].copy(0f, 0f, 1f)) } },
                    onResetAll = { padDraft = VpadLayout() },
                    onSaveGlobal = {
                        settings.saveVpadLayout(null, padDraft)
                        // A game with its own layout would hide the new global one.
                        settings.clearGameVpadLayout(titleId)
                        closeEditor()
                    },
                    onSaveGame = {
                        settings.saveVpadLayout(titleId, padDraft)
                        closeEditor()
                    },
                    onCancel = closeEditor,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else if (playing && showTouch && !showMenu) {
                VirtualGamepad(
                    modifier = Modifier.fillMaxSize(),
                    alpha = settings.controlsOpacity,
                    showTouchpad = settings.touchpadOverlay != TouchControlsMode.Never,
                    onMenuClick = onMenu,
                    layout = padLayout,
                )
            } else if (playing && !showMenu && settings.touchpadOverlay == TouchControlsMode.Always) {
                TouchpadOverlay(Modifier.fillMaxSize(), alpha = settings.controlsOpacity)
            }

            TrophyMessages(Modifier.align(Alignment.TopEnd).padding(16.dp))

            if (settings.showStats && playing) StatsLine(Modifier.align(Alignment.TopStart).padding(8.dp))

            if (showMenu && phase !is Phase.Failed && phase != Phase.Translated) {
                Surface(
                    modifier = Modifier.align(Alignment.Center).widthIn(max = 360.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xEE111827),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(titleName, color = Color.White, fontSize = 18.sp)
                        Text(stringResource(R.string.ps4_core_label), color = Color(0xFF9CA3AF), fontSize = 13.sp)
                        Button(onClick = onResume, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.ps4_resume))
                        }
                        if (phase == Phase.Starting || phase == Phase.Running) {
                            OutlinedButton(
                                onClick = {
                                    padDraft = padLayout
                                    padSelected = null
                                    editingPad = true
                                    showMenu = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.edit_controls)) }
                        }
                        OutlinedButton(onClick = onExit, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.ps4_exit))
                        }
                    }
                }
            }
        }
    }

    /** Shows earned trophies one after the other, each for a few seconds. */
    @Composable
    private fun TrophyMessages(modifier: Modifier) {
        var shown by remember { mutableStateOf<Trophy?>(null) }
        var visible by remember { mutableStateOf(false) }
        val next = earnedTrophies.firstOrNull()
        LaunchedEffect(next) {
            shown = next ?: return@LaunchedEffect
            visible = true
            launch(Dispatchers.IO) { runCatching { TrophyChime.play() } }
            delay(5000)
            visible = false
            delay(400)
            earnedTrophies.removeAt(0)
        }
        AnimatedVisibility(
            visible, modifier,
            enter = fadeIn() + slideInHorizontally { it },
            exit = fadeOut() + slideOutHorizontally { it },
        ) { shown?.let { TrophyPopup(it) } }
    }

    /** Frame rate and memory, once a second. */
    @Composable
    private fun StatsLine(modifier: Modifier) {
        var text by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            var frames = session?.framesPresented?.get() ?: 0L
            var at = android.os.SystemClock.elapsedRealtime()
            while (true) {
                delay(1000)
                val s = session ?: continue
                val now = android.os.SystemClock.elapsedRealtime()
                val count = s.framesPresented.get()
                val fps = (count - frames) * 1000f / (now - at).coerceAtLeast(1)
                frames = count
                at = now
                text = getString(R.string.stats_line, fps, s.coreMemoryMb, s.coreSwapMb, s.availableMemoryMb)
            }
        }
        if (text.isNotEmpty()) {
            Text(
                text, color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                modifier = modifier.background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }

    @Composable
    private fun StatusText(text: String) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(text, color = Color.White, fontSize = 16.sp)
        }
    }

    @Composable
    private fun TranslatedPanel(onExit: () -> Unit) {
        Column(
            Modifier.fillMaxSize().background(Color(0xF0000000)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.ps4_aot_done), color = Color.White, fontSize = 16.sp)
            Button(onClick = onExit) { Text(stringResource(R.string.ps4_exit)) }
        }
    }

    @Composable
    private fun FailurePanel(p: Phase.Failed, onExit: () -> Unit) {
        Column(
            Modifier.fillMaxSize().background(Color(0xF0000000)).padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(p.message, color = Color.White, fontSize = 16.sp)
            Text(stringResource(R.string.ps4_log_saved, p.logPath), color = Color(0xFF9CA3AF), fontSize = 12.sp)
            if (p.logTail.isNotBlank()) {
                Text(p.logTail, color = Color(0xFFD1D5DB), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Row { Button(onClick = onExit) { Text(stringResource(R.string.ps4_exit)) } }
        }
    }

    private fun hasPhysicalGamepad(): Boolean = InputDevice.getDeviceIds().any { id ->
        val device = InputDevice.getDevice(id) ?: return@any false
        !device.isVirtual && (device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
    }
}
