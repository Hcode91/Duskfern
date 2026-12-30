// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.screens

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.hcode91.duskfern.R
import com.hcode91.duskfern.model.GameItem
import com.hcode91.duskfern.mods.Crop
import com.hcode91.duskfern.mods.CroppedPicture
import com.hcode91.duskfern.mods.GameImage
import com.hcode91.duskfern.mods.ImageMods
import com.hcode91.duskfern.mods.PixelRows
import com.hcode91.duskfern.mods.UnsupportedGameException
import com.hcode91.duskfern.ui.NavKey
import com.hcode91.duskfern.ui.OnNavKey
import com.hcode91.duskfern.ui.theme.Dusk
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val ImageColumns = 4

/** A folder of the game with pictures in it. */
class ImageFolder(val label: String, val images: List<GameImage>)

/**
 * The game's folders of pictures. Those with a full and a small picture of each level come first, as
 * they are what most people want to change, and the engine's own pictures last.
 */
fun imageFolders(images: List<GameImage>): List<ImageFolder> {
    val groups = images.groupBy { it.isEngine to it.folder }
    val names = groups.mapValues { (_, list) -> list.map { it.name.lowercase() }.toSet() }
    val levels = groups.keys.filter { key -> names.getValue(key).any { name -> ImageMods.SMALL.any { name + it in names.getValue(key) } } }
        .map { it.second.substringBeforeLast('/', "") }.toSet()
    // "Cowgirl / Textures" says no more than "Cowgirl".
    fun last(folder: String, parts: Int) = folder.split('/').let { all -> all.filter { it != "Textures" }.ifEmpty { all } }
        .takeLast(parts).joinToString(" / ").replace('_', ' ')
    val short = groups.keys.groupingBy { last(it.second, 1) }.eachCount()
    return groups.entries
        .sortedWith(compareBy({ it.key.first }, { it.key.second.substringBeforeLast('/', "") !in levels }, { it.key.second }))
        .map { (key, list) ->
            val label = last(key.second, if (short.getValue(last(key.second, 1)) > 1) 2 else 1)
            ImageFolder(if (key.first) "Engine / $label" else label, list.sortedBy { it.name.lowercase() })
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
private val previews = Dispatchers.IO.limitedParallelism(1)

private fun ImageMods.Preview.toImage(): ImageBitmap =
    Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()

private fun explain(context: android.content.Context, error: Throwable) = when (error) {
    is UnsupportedGameException -> context.getString(R.string.image_mods_unsupported, error.message.orEmpty())
    is OutOfMemoryError -> context.getString(R.string.image_mods_memory)
    else -> context.getString(R.string.image_mods_failed, error.message ?: error.javaClass.simpleName)
}

/** Lists the pictures of a game made with Unreal Engine, and replaces them with the player's own. */
@Composable
fun ImageModsScreen(game: GameItem, exportFolder: File, onClose: () -> Unit) {
    val opened by produceState<Result<ImageMods>?>(null, game.directoryPath) {
        value = withContext(Dispatchers.IO) { runCatching { ImageMods.open(File(game.directoryPath)) } }
    }
    val mods = opened?.getOrNull()
    DisposableEffect(mods) { onDispose { mods?.close() } }
    if (mods != null && mods.images.isNotEmpty()) {
        ImageModsBrowser(game.titleName, mods, exportFolder, onClose)
        return
    }
    val context = LocalContext.current
    OnNavKey { key -> if (key == NavKey.Back || key == NavKey.Menu) onClose() }
    Column(Modifier.fillMaxSize().background(Dusk.Background).clickable(enabled = false) {}.padding(horizontal = 20.dp, vertical = 12.dp)) {
        ScreenHeader(stringResource(R.string.image_mods), onBack = onClose)
        Text(
            when {
                opened == null -> stringResource(R.string.image_mods_loading)
                mods != null -> stringResource(R.string.image_mods_none)
                else -> explain(context, opened!!.exceptionOrNull()!!)
            },
            Modifier.padding(horizontal = 14.dp), color = Dusk.TextSecondary,
        )
    }
}

@Composable
private fun ImageModsBrowser(title: String, mods: ImageMods, exportFolder: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Counts the changes, so that everything that shows pictures reads them again.
    var version by remember { mutableIntStateOf(0) }
    val cache = remember(mods) { LruCache<String, ImageBitmap>(160) }
    var editing by remember { mutableStateOf<GameImage?>(null) }
    var askRestore by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun change(changes: () -> Map<GameImage, PixelRows?>, done: String) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { mods.change(changes()) } }
            message = result.fold({ done }, { explain(context, it) })
            if (result.isSuccess) {
                cache.evictAll()
                version++
            }
            busy = false
        }
    }

    val folders = remember(mods) { imageFolders(mods.images) }
    val changed = remember(mods, version) { mods.images.filter(mods::isChanged) }
    val all = listOf(ImageFolder(stringResource(R.string.image_mods_changed), changed)) + folders
    ImageModsView(
        title = title,
        folders = all,
        changed = changed.toSet(),
        message = when {
            busy -> stringResource(R.string.image_mods_saving)
            message != null -> message
            mods.beforeUpdate -> stringResource(R.string.image_mods_before_update)
            else -> null
        },
        active = editing == null && !askRestore,
        thumbnail = { image ->
            val picture by produceState(cache.get(image.path), image.path, version) {
                if (value == null || cache.get(image.path) == null) {
                    value = withContext(previews) { runCatching { mods.preview(image, 256).toImage() }.getOrNull() }
                        ?.also { cache.put(image.path, it) }
                }
            }
            picture
        },
        onOpen = { if (!busy) { message = null; editing = it } },
        onRestoreAll = { if (!busy && changed.isNotEmpty()) askRestore = true },
        onClose = { if (!busy) onClose() },
    )
    if (askRestore) {
        val done = stringResource(R.string.image_mods_restored_all)
        ConfirmDialog(
            stringResource(R.string.image_mods_restore_all_title, changed.size),
            stringResource(R.string.image_mods_restore_all_help),
            stringResource(R.string.image_mods_restore_all),
            onConfirm = { askRestore = false; change({ changed.associateWith { null } }, done) },
            onClose = { askRestore = false },
        )
    }
    editing?.let { image ->
        ImageEditor(
            image, mods, version, busy, message, exportFolder,
            onChange = ::change,
            onMessage = { message = it },
            onClose = { if (!busy) { message = null; editing = null } },
        )
    }
}

/** The folders on the left and the pictures of one of them on the right. */
@Composable
fun ImageModsView(
    title: String,
    folders: List<ImageFolder>,
    changed: Set<GameImage>,
    message: String?,
    active: Boolean,
    thumbnail: @Composable (GameImage) -> ImageBitmap?,
    onOpen: (GameImage) -> Unit,
    onRestoreAll: () -> Unit,
    onClose: () -> Unit,
    startFolder: Int = 1,
) {
    var folder by remember { mutableIntStateOf(startFolder.coerceAtMost(folders.size - 1)) }
    var inPictures by remember { mutableStateOf(false) }
    var focused by remember { mutableIntStateOf(0) }
    val images = folders[folder].images
    // One more row than there are folders: putting everything back.
    val rows = folders.size + if (changed.isEmpty()) 0 else 1
    var row by remember { mutableIntStateOf(folder) }
    val list = rememberLazyListState()
    val grid = rememberLazyGridState()
    FollowFocusedRow(list, row)
    LaunchedEffect(folder) { grid.scrollToItem(0) }
    LaunchedEffect(focused, inPictures) {
        if (inPictures) grid.animateScrollToItem((focused - ImageColumns).coerceAtLeast(0))
    }
    fun show(index: Int) {
        row = index
        focused = 0
        if (index < folders.size) folder = index
    }
    OnNavKey(enabled = active) { key ->
        val last = (images.size - 1).coerceAtLeast(0)
        if (!inPictures || images.isEmpty()) {
            when (key) {
                NavKey.Up -> show((row - 1).mod(rows))
                NavKey.Down -> show((row + 1).mod(rows))
                NavKey.Right, NavKey.Confirm -> if (row == folders.size) onRestoreAll() else if (images.isNotEmpty()) inPictures = true
                NavKey.Back, NavKey.Menu -> onClose()
                else -> Unit
            }
        } else {
            when (key) {
                NavKey.Left -> if (focused % ImageColumns == 0) inPictures = false else focused--
                NavKey.Right -> focused = (focused + 1).coerceAtMost(last)
                NavKey.Up -> if (focused >= ImageColumns) focused -= ImageColumns
                NavKey.Down -> focused = (focused + ImageColumns).coerceAtMost(last)
                NavKey.Confirm -> images.getOrNull(focused)?.let(onOpen)
                NavKey.Back -> inPictures = false
                NavKey.Menu -> onClose()
                else -> Unit
            }
        }
    }

    Row(Modifier.fillMaxSize().background(Dusk.Background).clickable(enabled = false) {}) {
        Column(Modifier.width(270.dp).fillMaxHeight().background(Dusk.Surface).padding(top = 14.dp)) {
            ScreenHeader(stringResource(R.string.image_mods), onBack = onClose)
            LazyColumn(Modifier.weight(1f), state = list) {
                itemsIndexed(folders) { i, entry ->
                    FolderRow(entry.label, entry.images.size.toString(), selected = i == folder && row < folders.size) { show(i); inPictures = false }
                }
                if (changed.isNotEmpty()) item {
                    FolderRow(stringResource(R.string.image_mods_restore_all), "", selected = row == folders.size, color = Dusk.Bad) { onRestoreAll() }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 24.dp, end = 24.dp, top = 18.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                message ?: stringResource(if (images.isEmpty()) R.string.image_mods_nothing_changed else R.string.image_mods_choose),
                Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (message != null) Dusk.Light else Dusk.TextSecondary,
            )
            LazyVerticalGrid(
                GridCells.Fixed(ImageColumns), Modifier.weight(1f), state = grid,
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(images, key = { _, image -> image.path }) { i, image ->
                    ImageTile(image, image in changed, thumbnail(image), focused = inPictures && i == focused) {
                        focused = i
                        onOpen(image)
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderRow(label: String, count: String, selected: Boolean, color: Color = Dusk.TextPrimary, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(if (selected) Dusk.SurfaceHigh else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 11.dp),
    ) {
        Text(
            label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (selected || color != Dusk.TextPrimary) color else Dusk.TextSecondary,
        )
        Text(count, style = MaterialTheme.typography.bodySmall, color = Dusk.TextMuted)
    }
}

@Composable
private fun ImageTile(image: GameImage, changed: Boolean, picture: ImageBitmap?, focused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier.clip(shape).background(Dusk.Surface)
            .border(2.dp, if (focused) Dusk.Light else Color.Transparent, shape)
            .clickable(onClick = onClick).padding(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.35f).background(Dusk.SurfaceHigh, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
            picture?.let { Image(it, null, Modifier.fillMaxSize().padding(2.dp), contentScale = ContentScale.Fit) }
            if (changed) {
                Text(
                    stringResource(R.string.image_mods_changed_badge),
                    Modifier.align(Alignment.TopEnd).padding(5.dp).background(Dusk.Light, RoundedCornerShape(50)).padding(horizontal = 9.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelMedium, color = Dusk.OnLight,
                )
            }
        }
        Text(image.name, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${image.width} × ${image.height}", style = MaterialTheme.typography.labelSmall, color = Dusk.TextMuted)
    }
}

/** Something an editor can do. */
class EditorAction(val label: String, val primary: Boolean = false, val danger: Boolean = false, val onClick: () -> Unit)

@Composable
private fun ImageEditor(
    image: GameImage,
    mods: ImageMods,
    version: Int,
    busy: Boolean,
    message: String?,
    exportFolder: File,
    onChange: (() -> Map<GameImage, PixelRows?>, String) -> Unit,
    onMessage: (String?) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chosen by remember(image) { mutableStateOf<Bitmap?>(null) }
    var crop by remember(image) { mutableStateOf(Crop()) }
    val partner = remember(image) { mods.partner(image) }
    var withPartner by remember(image) { mutableStateOf(partner != null) }
    val changed = remember(image, version) { mods.isChanged(image) }
    val current by produceState<ImageBitmap?>(null, image, version) {
        value = withContext(previews) { runCatching { mods.preview(image, 1100).toImage() }.getOrNull() }
    }
    // A change that was saved is shown as it is in the mod.
    LaunchedEffect(version) { if (version > 0) chosen = null }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        onMessage(null)
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { CroppedPicture.open(context, uri, maxOf(image.width, image.height, partner?.width ?: 0, partner?.height ?: 0)) }
            }.fold({ chosen = it; crop = Crop() }, { onMessage(explain(context, it)) })
        }
    }

    fun save(source: Bitmap) = onChange({
        // The second picture has another shape, and uses the same middle of the chosen one.
        buildMap {
            put(image, CroppedPicture(source, crop, image.width, image.height))
            partner?.takeIf { withPartner }?.let { put(it, CroppedPicture(source, crop.copy(zoom = 1f), it.width, it.height)) }
        }
    }, context.getString(R.string.image_mods_saved))

    fun export() {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    exportFolder.mkdirs()
                    val file = File(exportFolder, "${image.name}.png")
                    val whole = mods.preview(image, Int.MAX_VALUE, original = true)
                    val bitmap = Bitmap.createBitmap(whole.pixels, whole.width, whole.height, Bitmap.Config.ARGB_8888)
                    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    file.path
                }
            }
            onMessage(result.fold({ context.getString(R.string.image_mods_exported, it) }, { explain(context, it) }))
        }
    }

    val pick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val picture = chosen
    val partnerIsSmall = partner != null && partner.width.toLong() * partner.height < image.width.toLong() * image.height
    val actions = if (picture == null) listOfNotNull(
        EditorAction(stringResource(R.string.image_mods_pick), primary = true) { pick() },
        EditorAction(stringResource(R.string.image_mods_export)) { export() },
        if (changed) EditorAction(stringResource(R.string.image_mods_restore), danger = true) {
            onChange({ mapOf(image to null) }, context.getString(R.string.image_mods_restored))
        } else null,
    ) else listOfNotNull(
        EditorAction(stringResource(R.string.image_mods_use), primary = true) { save(picture) },
        partner?.let {
            val label = stringResource(if (partnerIsSmall) R.string.image_mods_with_small else R.string.image_mods_with_full)
            EditorAction((if (withPartner) "☑  " else "☐  ") + label) { withPartner = !withPartner }
        },
        EditorAction(stringResource(R.string.image_mods_pick_other)) { pick() },
        EditorAction(stringResource(R.string.cancel)) { chosen = null },
    )
    ImageEditorView(
        image = image,
        current = current,
        chosen = remember(picture) { picture?.asImageBitmap() },
        crop = crop,
        onCrop = { crop = it },
        message = if (busy) stringResource(R.string.image_mods_saving) else message,
        actions = if (busy) emptyList() else actions,
        onBack = { if (picture != null && !busy) chosen = null else onClose() },
    )
}

/** One picture, large, with what can be done with it beside it. */
@Composable
fun ImageEditorView(
    image: GameImage,
    current: ImageBitmap?,
    chosen: ImageBitmap?,
    crop: Crop,
    onCrop: (Crop) -> Unit,
    message: String?,
    actions: List<EditorAction>,
    onBack: () -> Unit,
) {
    var row by remember(actions.size) { mutableIntStateOf(0) }
    OnNavKey { key ->
        when (key) {
            NavKey.Up -> if (actions.isNotEmpty()) row = (row - 1).mod(actions.size)
            NavKey.Down -> if (actions.isNotEmpty()) row = (row + 1).mod(actions.size)
            NavKey.Confirm -> actions.getOrNull(row)?.onClick?.invoke()
            NavKey.Back, NavKey.Menu -> onBack()
            else -> Unit
        }
    }
    Row(Modifier.fillMaxSize().background(Dusk.Background).clickable(enabled = false) {}) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().padding(18.dp), contentAlignment = Alignment.Center) {
            // The frame has the shape of the game's picture.
            val shape = image.width.toFloat() / image.height
            val frame = if (maxWidth / maxHeight > shape) Modifier.height(maxHeight).width(maxHeight * shape) else Modifier.width(maxWidth).height(maxWidth / shape)
            Box(frame.background(Dusk.SurfaceHigh).clipToBounds()) {
                if (chosen != null) {
                    CropFrame(chosen, crop, onCrop)
                } else {
                    current?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
                }
            }
        }
        Column(
            Modifier.width(300.dp).fillMaxHeight().background(Dusk.Surface).padding(top = 14.dp, end = 20.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ScreenHeader(image.name, onBack = onBack)
            Column(Modifier.weight(1f).padding(start = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${image.width} × ${image.height}", style = MaterialTheme.typography.bodyMedium, color = Dusk.TextSecondary)
                val help = message ?: if (chosen != null) stringResource(R.string.image_mods_crop_help) else null
                help?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = if (message != null) Dusk.Light else Dusk.TextSecondary) }
                Spacer(Modifier.size(4.dp))
                EditorActions(actions, row) { row = it }
            }
        }
    }
}

/** The buttons of an editor, one below the other. */
@Composable
fun EditorActions(actions: List<EditorAction>, focused: Int, onFocus: (Int) -> Unit) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(actions) { i, action ->
            Text(
                action.label,
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(if (action.primary) Dusk.Light else Dusk.SurfaceHigh)
                    .border(2.dp, if (i == focused) Dusk.TextPrimary.copy(alpha = 0.7f) else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable { onFocus(i); action.onClick() }.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.titleSmall,
                color = when { action.primary -> Dusk.OnLight; action.danger -> Dusk.Bad; else -> Dusk.TextPrimary },
            )
        }
    }
}

/** Shows the part of the chosen picture that will be used; it is moved with one finger and zoomed with two. */
@Composable
private fun CropFrame(picture: ImageBitmap, crop: Crop, onCrop: (Crop) -> Unit) {
    val latest = androidx.compose.runtime.rememberUpdatedState(crop)
    Canvas(
        Modifier.fillMaxSize().pointerInput(picture) {
            detectTransformGestures { _, pan, zoom, _ ->
                val width = size.width.toFloat()
                val height = size.height.toFloat()
                val zoomed = latest.value.copy(zoom = latest.value.zoom * zoom).inside(picture.width, picture.height, width, height)
                val scale = zoomed.scale(picture.width, picture.height, width, height)
                onCrop(
                    zoomed.copy(
                        centerX = zoomed.centerX - pan.x / scale / picture.width,
                        centerY = zoomed.centerY - pan.y / scale / picture.height,
                    ).inside(picture.width, picture.height, width, height),
                )
            }
        },
    ) {
        val used = crop.inside(picture.width, picture.height, size.width, size.height)
        val scale = used.scale(picture.width, picture.height, size.width, size.height)
        drawImage(
            picture,
            dstOffset = IntOffset(
                (size.width / 2 - used.centerX * picture.width * scale).roundToInt(),
                (size.height / 2 - used.centerY * picture.height * scale).roundToInt(),
            ),
            dstSize = IntSize((picture.width * scale).roundToInt(), (picture.height * scale).roundToInt()),
            filterQuality = FilterQuality.Medium,
        )
    }
}
