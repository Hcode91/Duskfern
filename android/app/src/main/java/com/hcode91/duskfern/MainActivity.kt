// SPDX-FileCopyrightText: Copyright 2026 CapyPS5 Project
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.hcode91.duskfern.model.GameItem
import com.hcode91.duskfern.pkg.PkgException
import com.hcode91.duskfern.pkg.PkgInstallDialog
import com.hcode91.duskfern.pkg.PkgInstallState
import com.hcode91.duskfern.pkg.PkgInstaller
import com.hcode91.duskfern.pkg.PkgSource
import com.hcode91.duskfern.pkg.formatSize
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.screens.HomeScreen
import com.hcode91.duskfern.ui.theme.Dusk
import com.hcode91.duskfern.ui.theme.DuskfernTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Launcher: game library and settings. Each game runs in GameActivity, in its own process. */
class MainActivity : PadActivity() {

    private lateinit var settings: Settings
    private val libraryDir get() = File(settings.libraryPath)
    // Bumped when all-files access may have just been granted, so the library is scanned again.
    private var storageCheck by mutableIntStateOf(0)
    /** Why the last game ended without warning, shown once when the launcher returns. */
    private var lastError by mutableStateOf<String?>(null)
    // A PKG being unpacked into the library (null when none).
    private var pkgInstall by mutableStateOf<PkgInstallState?>(null)
    @Volatile private var pkgCancelled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        com.hcode91.duskfern.ui.MenuSounds.enabled = settings.menuSounds
        // Games are read by path, which needs all-files access; a fresh install asks for it.
        if (!Environment.isExternalStorageManager()) {
            runCatching {
                startActivity(
                    Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                        .setData(android.net.Uri.parse("package:$packageName"))
                )
            }
        } else if (!libraryDir.exists()) {
            runCatching { libraryDir.mkdirs() }
        }

        if (savedInstanceState == null) logRecentExits()

        val versionText = "v" + (runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "0")
        if (savedInstanceState == null) handlePlayIntent(intent)

        setContent {
            DuskfernTheme {
                val games = remember { mutableStateListOf<GameItem>() }
                LaunchedEffect(settings.libraryPaths, storageCheck) {
                    games.clear()
                    games.addAll(scanLibrary())
                }
                Box(Modifier.fillMaxSize()) {
                    HomeScreen(
                        games = games,
                        libraryPath = settings.libraryPath,
                        settings = settings,
                        versionText = versionText,
                        onGameSelected = { play(it) },
                        onAddGameFile = { uriString ->
                            lifecycleScope.launch {
                                // A .pkg is unpacked into the library instead of being run.
                                val uri = android.net.Uri.parse(uriString)
                                if (withContext(Dispatchers.IO) { looksLikePkg(uri) }) {
                                    installPkg(uri) {
                                        games.clear()
                                        games.addAll(scanLibrary())
                                    }
                                    return@launch
                                }
                                // Content-resolver reads of a picked eboot can be large;
                                // keep them off the main thread, then launch the game.
                                // Run the executable where it is, so the game keeps its sce_module/
                                // and sce_sys/ folders; copy it only when it can't be read in place.
                                val inPlace = withContext(Dispatchers.IO) {
                                    if (uriString.startsWith("content://")) {
                                        StoragePaths.documentUriToFile(this@MainActivity, android.net.Uri.parse(uriString))
                                    } else {
                                        File(uriString).takeIf { it.isFile }
                                    }
                                }
                                val localFile = inPlace ?: withContext(Dispatchers.IO) {
                                    copyUriToLocal(android.net.Uri.parse(uriString))
                                }
                                if (localFile != null && localFile.exists()) {
                                    val gameDir = localFile.parentFile
                                    val newGame = if (inPlace != null && gameDir != null && File(gameDir, "sce_sys").isDirectory) {
                                        GameItem.fromGameDir(gameDir, localFile)
                                    } else {
                                        GameItem(
                                            titleId = "LOCAL",
                                            titleName = localFile.name,
                                            directoryPath = gameDir?.absolutePath ?: filesDir.absolutePath,
                                            elfPath = localFile.absolutePath,
                                        )
                                    }
                                    games.add(newGame)
                                    play(newGame)
                                }
                            }
                        },
                        onRefresh = {
                            games.clear()
                            games.addAll(scanLibrary())
                        },
                        onLibraryPicked = { settings.addLibraryPath(it) },
                        onClearShaderCache = ::clearShaderCache,
                        onSaveLog = ::saveLog,
                        overlayActive = lastError != null || pkgInstall != null,
                    )
                    val report = lastError
                    val install = pkgInstall
                    when {
                        install != null -> PkgInstallDialog(
                            state = install,
                            onCancel = { pkgCancelled = true },
                            onClose = { pkgInstall = null },
                        )
                        report != null -> CrashDialog(
                            report = report,
                            onSaveLog = ::saveLog,
                            onClose = { lastError = null },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        InputRouter.setRouteToUi(true)
        // Returning from the all-files access screen: scan again now that the folder is readable.
        if (Environment.isExternalStorageManager()) storageCheck++
        // Did the last game die without going through its own exit or error screen? Ask Android why.
        // The log is saved straight away, before Android's log buffer moves on.
        GameSession.takeUnexpectedStop(this)?.let { stop ->
            lastError = stop.report
            lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) { saveCrashLog(stop) }
                lastError = stop.report + "\n" + (saved?.let { getString(R.string.log_saved_in, it) }
                    ?: getString(R.string.log_save_failed))
            }
        }
    }

    private fun play(game: GameItem) =
        com.hcode91.duskfern.ps4.Ps4GameActivity.launch(this, game.titleId, game.titleName, game.elfPath)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePlayIntent(intent)
    }

    /**
     * Lets launchers and home-screen shortcuts start a game from the library directly: action
     * com.hcode91.duskfern.PLAY with a "game_id" extra holding the title ID (CUSA...) or the title.
     */
    private fun handlePlayIntent(intent: Intent?) {
        if (intent?.action != ACTION_PLAY) return
        val wanted = intent.getStringExtra("game_id")?.trim().orEmpty()
        if (wanted.isEmpty()) return
        lifecycleScope.launch {
            val games = withContext(Dispatchers.IO) { scanLibrary() }
            val game = games.firstOrNull { it.titleId.equals(wanted, ignoreCase = true) }
                ?: games.firstOrNull { it.titleName.equals(wanted, ignoreCase = true) }
            if (game != null) play(game)
            else android.widget.Toast.makeText(
                this@MainActivity, getString(R.string.play_not_found, wanted), android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    /** Writes Android's reason, then this app's recent log, and the native crash dump if any. */
    private fun saveCrashLog(stop: GameSession.Stop): String? = runCatching {
        val dir = File(libraryDir, "logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "duskfern-crash-$stamp.txt")
        file.writeText("=== Why the game stopped (from Android) ===\n${stop.report}\n=== Log ===\n")
        val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time"))
        process.inputStream.use { input -> java.io.FileOutputStream(file, true).use { input.copyTo(it) } }
        process.waitFor()
        stop.tombstone?.let { File(dir, "duskfern-crash-$stamp.tombstone.pb").writeBytes(it) }
        file.absolutePath
    }.getOrNull()

    private companion object {
        const val ACTION_PLAY = "com.hcode91.duskfern.PLAY"
    }

    private fun openPkg(uri: android.net.Uri): PkgSource? {
        val file = if (uri.scheme == "content") StoragePaths.documentUriToFile(this, uri) else uri.path?.let(::File)
        if (file != null && file.isFile && file.canRead()) {
            val raf = java.io.RandomAccessFile(file, "r")
            return PkgSource(raf.channel) { raf.close() }
        }
        val pfd = contentResolver.openFileDescriptor(uri, "r") ?: return null
        val stream = java.io.FileInputStream(pfd.fileDescriptor)
        return PkgSource(stream.channel) { stream.close(); pfd.close() }
    }

    private fun looksLikePkg(uri: android.net.Uri): Boolean = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            val head = ByteArray(4)
            input.read(head) == 4 && PkgInstaller.isPkg(head)
        } ?: false
    }.getOrDefault(false)

    /** Unpacks a PKG into the first library folder, as <title id> (updates as <title id>-patch). */
    private suspend fun installPkg(uri: android.net.Uri, onInstalled: () -> Unit) {
        val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "PKG"
        pkgCancelled = false
        pkgInstall = PkgInstallState(name)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        var lastUpdate = 0L
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val source = openPkg(uri) ?: throw PkgException(getString(R.string.pkg_cannot_open))
                source.use { src ->
                    val info = PkgInstaller.readInfo(src)
                    val target = File(libraryDir, if (info.isPatch) "${info.titleId}-patch" else info.titleId)
                    val free = libraryDir.apply { mkdirs() }.usableSpace
                    if (free < src.size) {
                        throw PkgException(getString(R.string.pkg_no_space, formatSize(src.size), formatSize(free)))
                    }
                    PkgInstaller.install(src, target, isCancelled = { pkgCancelled }) { done, total, file ->
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate > 250 || done == total) {
                            lastUpdate = now
                            pkgInstall = PkgInstallState(name, done, total, file)
                        }
                    }
                    info to target
                }
            }
        }
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pkgInstall = result.fold(
            onSuccess = { (info, target) ->
                onInstalled()
                PkgInstallState(
                    name,
                    result = getString(if (info.isPatch) R.string.pkg_installed_patch else R.string.pkg_installed, info.titleId, target.path),
                )
            },
            onFailure = { error ->
                android.util.Log.w("Duskfern", "PKG install failed", error)
                PkgInstallState(
                    name,
                    result = if (pkgCancelled) getString(R.string.pkg_cancelled)
                        else getString(R.string.pkg_failed, error.message ?: error.javaClass.simpleName),
                    failed = true,
                )
            },
        )
    }

    /** Deletes the core's saved shaders of one game, or of every game when [titleId] is null. */
    private fun clearShaderCache(titleId: String?): String {
        val dir = File(filesDir, "ps4/home/.local/share/shadPS4/cache")
        val entries = dir.listFiles()?.filter { titleId == null || it.name == titleId || it.name == "$titleId.zip" }.orEmpty()
        val removed = entries.count { it.deleteRecursively() }
        return getString(if (removed == 0) R.string.shader_cache_empty else R.string.shader_cache_cleared)
    }

    /** Games of every library folder, by name; a game found in two folders shows once. */
    private fun scanLibrary(): List<GameItem> =
        settings.libraryPaths.flatMap { GameItem.scan(File(it)) }
            .distinctBy { it.elfPath }
            .sortedBy { it.titleName.lowercase() }

    /**
     * Logs why this app's processes last ended, as Android recorded it (low memory, crash, killed
     * by the system...). A PS4 game that vanishes without a message ends its process this way, and
     * "Save log" then includes the reason.
     */
    private fun logRecentExits() = runCatching {
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return@runCatching
        val reasons = mapOf(
            android.app.ApplicationExitInfo.REASON_ANR to "ANR",
            android.app.ApplicationExitInfo.REASON_CRASH to "crash",
            android.app.ApplicationExitInfo.REASON_CRASH_NATIVE to "native crash",
            android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED to "dependency died",
            android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "excessive resource use",
            android.app.ApplicationExitInfo.REASON_EXIT_SELF to "exited itself",
            android.app.ApplicationExitInfo.REASON_FREEZER to "freezer",
            android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE to "initialization failure",
            android.app.ApplicationExitInfo.REASON_LOW_MEMORY to "low memory",
            android.app.ApplicationExitInfo.REASON_OTHER to "other",
            android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE to "permission change",
            android.app.ApplicationExitInfo.REASON_SIGNALED to "signaled",
            android.app.ApplicationExitInfo.REASON_USER_REQUESTED to "user requested",
            android.app.ApplicationExitInfo.REASON_USER_STOPPED to "user stopped",
        )
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US)
        for (info in am.getHistoricalProcessExitReasons(packageName, 0, 6)) {
            android.util.Log.i(
                "Duskfern-Exit",
                "${stamp.format(Date(info.timestamp))} ${info.processName} pid=${info.pid}: " +
                    "${reasons[info.reason] ?: "reason ${info.reason}"} status=${info.status} " +
                    "importance=${info.importance} pss=${info.pss / 1024}MB rss=${info.rss / 1024}MB " +
                    "description=${info.description}",
            )
        }
    }

    /**
     * Writes this app's recent log (both processes share the app's UID, so the game's lines are
     * included) next to the game library, where users can find and attach it.
     */
    private fun saveLog(): String? = runCatching {
        val dir = File(libraryDir, "logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "duskfern-$stamp.txt")
        val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time"))
        process.inputStream.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
        process.waitFor()
        file.absolutePath
    }.getOrNull()

    private fun copyUriToLocal(uri: android.net.Uri): File? = try {
        var name = "eboot.bin"
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx != -1) cursor.getString(idx)?.let { name = it }
            }
        }
        val targetDir = File(filesDir, "imported").apply { mkdirs() }
        val targetFile = File(targetDir, name)
        contentResolver.openInputStream(uri)?.use { input ->
            targetFile.outputStream().use { output -> input.copyTo(output) }
        }
        targetFile
    } catch (_: Exception) {
        null
    }
}

@Composable
private fun CrashDialog(report: String, onSaveLog: () -> String?, onClose: () -> Unit) {
    var savedPath by remember { mutableStateOf<String?>(null) }
    var focused by remember { mutableIntStateOf(0) }
    val failedText = stringResource(R.string.log_save_failed)
    val actions = listOf(
        stringResource(R.string.save_log) to { savedPath = onSaveLog() ?: failedText },
        stringResource(R.string.close) to onClose,
    )
    OnNavKey { key ->
        when (key) {
            NavKey.Left -> focused = (focused - 1).mod(actions.size)
            NavKey.Right -> focused = (focused + 1).mod(actions.size)
            NavKey.Confirm -> actions[focused].second()
            NavKey.Back -> onClose()
            else -> Unit
        }
    }
    Box(Modifier.fillMaxSize().background(Dusk.Scrim), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .width(560.dp)
                .background(Dusk.Surface, RoundedCornerShape(16.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.crash_unexpected_title), style = MaterialTheme.typography.titleLarge, color = Dusk.Bad)
            Text(
                report.trim(),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = Dusk.TextSecondary,
                modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
            )
            savedPath?.let {
                Text(stringResource(R.string.log_saved_in_multiline, it), style = MaterialTheme.typography.bodySmall, color = Dusk.TextPrimary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                actions.forEachIndexed { i, (label, action) ->
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier
                            .background(if (i == focused) Dusk.Accent else Dusk.SurfaceHigh, RoundedCornerShape(50))
                            .clickable { focused = i; action() }
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}
